package com.garickbox.gc.feature.mode2

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.Matrix
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import android.util.Size
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageProxy
import androidx.camera.core.resolutionselector.ResolutionSelector
import androidx.camera.core.resolutionselector.ResolutionStrategy
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import com.garickbox.gc.core.model.GazeSample
import com.garickbox.gc.core.model.GazeStatusSnapshot
import com.garickbox.gc.core.model.GazeTrackerState
import com.google.mediapipe.framework.image.BitmapImageBuilder
import com.google.mediapipe.tasks.components.containers.NormalizedLandmark
import com.google.mediapipe.tasks.core.BaseOptions
import com.google.mediapipe.tasks.core.Delegate
import com.google.mediapipe.tasks.vision.core.RunningMode
import com.google.mediapipe.tasks.vision.facelandmarker.FaceLandmarker
import com.google.mediapipe.tasks.vision.facelandmarker.FaceLandmarkerResult
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.ArrayDeque
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Shared singleton on-device eye & face-expression tracker using CameraX + MediaPipe Face Landmarker.
 *
 * v0.3.0 stabilization upgrades:
 *  - BOTH irisX and irisY are normalized by EYE WIDTH (never open-eyelid height, which explodes on blink/squint)
 *  - Head roll compensation rotates eye-corner frame before computing iris offset
 *  - Extracts native ARKit blendshapes (cheekPuff, mouthLeft/Right, jawOpen, browInnerUp) at zero extra CV cost
 *  - Tracks inter-ocular eyeSpan (distance proxy) and rolling gaze stability score (0..1)
 *  - Pre-blink freeze (blink > 0.34f) switches smoothly to the open eye before lid drop corrupts Y
 */
class MediaPipeGazeTracker private constructor(appContext: Context) : LifecycleOwner {

    private val context = appContext.applicationContext
    private val mainHandler = Handler(Looper.getMainLooper())
    private val lifecycleRegistry = LifecycleRegistry(this)
    override val lifecycle: Lifecycle get() = lifecycleRegistry

    private val listeners = ConcurrentHashMap<String, (GazeSample) -> Unit>()
    private var analysisExecutor: ExecutorService? = null
    private var cameraProvider: ProcessCameraProvider? = null
    private var faceLandmarker: FaceLandmarker? = null

    private val recentGaze = ArrayDeque<Pair<Float, Float>>(STABILITY_WINDOW + 2)

    @Volatile
    private var isRunning = false

    @Volatile
    private var lastFrameTimestampMs = 0L

    private val _status = MutableStateFlow(GazeStatusSnapshot())
    val status: StateFlow<GazeStatusSnapshot> = _status.asStateFlow()

    private val _latestSample = MutableStateFlow<GazeSample?>(null)
    val latestSample: StateFlow<GazeSample?> = _latestSample.asStateFlow()

    init {
        mainHandler.post { lifecycleRegistry.currentState = Lifecycle.State.CREATED }
    }

    fun acquire(ownerId: String, onSample: (GazeSample) -> Unit) {
        listeners[ownerId] = onSample
        mainHandler.post {
            if (!isRunning) {
                startInternal()
            }
        }
    }

    fun release(ownerId: String) {
        listeners.remove(ownerId)
        mainHandler.post {
            if (listeners.isEmpty() && isRunning) {
                stopInternal()
            }
        }
    }

    private fun startInternal() {
        if (ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED) {
            _status.value = GazeStatusSnapshot(
                state = GazeTrackerState.ERROR,
                message = "Нет разрешения на камеру",
            )
            return
        }

        isRunning = true
        synchronized(recentGaze) { recentGaze.clear() }
        _status.value = GazeStatusSnapshot(
            state = GazeTrackerState.STARTING,
            message = "Запуск камеры и нейросети…",
        )
        lifecycleRegistry.currentState = Lifecycle.State.RESUMED

        val executor = Executors.newSingleThreadExecutor()
        analysisExecutor = executor

        val landmarkerReady = runCatching {
            val modelExists = runCatching {
                context.assets.open("face_landmarker.task").use { it.available() > 0 }
            }.getOrDefault(false)
            if (!modelExists) {
                error("Файл face_landmarker.task отсутствует в assets/")
            }
            val baseOptions = BaseOptions.builder()
                .setDelegate(Delegate.CPU)
                .setModelAssetPath("face_landmarker.task")
                .build()
            val options = FaceLandmarker.FaceLandmarkerOptions.builder()
                .setBaseOptions(baseOptions)
                .setRunningMode(RunningMode.LIVE_STREAM)
                .setNumFaces(1)
                .setMinFaceDetectionConfidence(0.45f)
                .setMinFacePresenceConfidence(0.45f)
                .setMinTrackingConfidence(0.45f)
                .setOutputFaceBlendshapes(true)
                .setOutputFacialTransformationMatrixes(true)
                .setResultListener { result, _ -> handleResult(result) }
                .setErrorListener { err ->
                    Log.w(TAG, "MediaPipe error: ${err.message}")
                    _status.value = GazeStatusSnapshot(
                        state = GazeTrackerState.ERROR,
                        message = "Ошибка трекера: ${err.message}",
                    )
                }
                .build()
            faceLandmarker = FaceLandmarker.createFromOptions(context, options)
        }.onFailure { e ->
            Log.e(TAG, "Failed to init FaceLandmarker", e)
            _status.value = GazeStatusSnapshot(
                state = GazeTrackerState.ERROR,
                message = e.message ?: "Ошибка загрузки MediaPipe",
            )
        }.isSuccess

        if (!landmarkerReady) {
            stopInternal()
            return
        }

        val future = ProcessCameraProvider.getInstance(context)
        future.addListener({
            if (!isRunning) return@addListener
            runCatching {
                val provider = future.get()
                cameraProvider = provider

                val resSelector = ResolutionSelector.Builder()
                    .setResolutionStrategy(
                        ResolutionStrategy(
                            Size(640, 480),
                            ResolutionStrategy.FALLBACK_RULE_CLOSEST_HIGHER_THEN_LOWER,
                        ),
                    )
                    .build()

                val analysis = ImageAnalysis.Builder()
                    .setResolutionSelector(resSelector)
                    .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
                    .setOutputImageFormat(ImageAnalysis.OUTPUT_IMAGE_FORMAT_RGBA_8888)
                    .build()

                analysis.setAnalyzer(executor) { imageProxy ->
                    analyzeFrame(imageProxy)
                }

                provider.unbindAll()
                provider.bindToLifecycle(
                    this,
                    CameraSelector.DEFAULT_FRONT_CAMERA,
                    analysis,
                )
                _status.value = GazeStatusSnapshot(
                    state = GazeTrackerState.NO_FACE,
                    message = "Ищу лицо и глаза…",
                )
            }.onFailure { e ->
                Log.e(TAG, "CameraX bind failed", e)
                _status.value = GazeStatusSnapshot(
                    state = GazeTrackerState.ERROR,
                    message = "Камера недоступна: ${e.javaClass.simpleName}",
                )
                stopInternal()
            }
        }, ContextCompat.getMainExecutor(context))
    }

    private fun stopInternal() {
        isRunning = false
        runCatching { cameraProvider?.unbindAll() }
        cameraProvider = null
        runCatching { faceLandmarker?.close() }
        faceLandmarker = null
        runCatching { analysisExecutor?.shutdownNow() }
        analysisExecutor = null
        synchronized(recentGaze) { recentGaze.clear() }
        val setCreated: () -> Unit = {
            if (lifecycleRegistry.currentState.isAtLeast(Lifecycle.State.STARTED)) {
                lifecycleRegistry.currentState = Lifecycle.State.CREATED
            }
        }
        mainHandler.post(setCreated)
        _status.value = GazeStatusSnapshot(
            state = GazeTrackerState.IDLE,
            message = "Камера остановлена",
        )
    }

    private fun analyzeFrame(imageProxy: ImageProxy) {
        val landmarker = faceLandmarker
        if (!isRunning || landmarker == null) {
            imageProxy.close()
            return
        }
        try {
            val rawBitmap = imageProxy.toBitmap()
            val rot = imageProxy.imageInfo.rotationDegrees
            val bitmap = if (rot != 0) {
                val m = Matrix().apply { postRotate(rot.toFloat()) }
                Bitmap.createBitmap(rawBitmap, 0, 0, rawBitmap.width, rawBitmap.height, m, true)
            } else {
                rawBitmap
            }
            val nowMs = max(SystemClock.uptimeMillis(), lastFrameTimestampMs + 1L)
            lastFrameTimestampMs = nowMs
            val mpImage = BitmapImageBuilder(bitmap).build()
            landmarker.detectAsync(mpImage, nowMs)
        } catch (t: Throwable) {
            Log.w(TAG, "Frame analysis skipped: ${t.message}")
        } finally {
            imageProxy.close()
        }
    }

    private fun handleResult(result: FaceLandmarkerResult) {
        val faces = result.faceLandmarks()
        if (faces.isEmpty()) {
            synchronized(recentGaze) { recentGaze.clear() }
            _status.value = GazeStatusSnapshot(
                state = GazeTrackerState.NO_FACE,
                message = "Лицо не найдено — посмотри в камеру",
            )
            return
        }
        val lm = faces[0]
        if (lm.size <= 473) return

        var leftBlink = 0f
        var rightBlink = 0f
        var jawOpen = 0f
        var cheekPuff = 0f
        var mouthLeft = 0f
        var mouthRight = 0f
        var browInnerUp = 0f
        if (result.faceBlendshapes().isPresent) {
            val list = result.faceBlendshapes().get()
            if (list.isNotEmpty()) {
                for (cat in list[0]) {
                    when (cat.categoryName()) {
                        "eyeBlinkLeft" -> leftBlink = cat.score()
                        "eyeBlinkRight" -> rightBlink = cat.score()
                        "jawOpen" -> jawOpen = cat.score()
                        "cheekPuff" -> cheekPuff = cat.score()
                        "mouthLeft" -> mouthLeft = cat.score()
                        "mouthRight" -> mouthRight = cat.score()
                        "browInnerUp" -> browInnerUp = cat.score()
                    }
                }
            }
        }

        // Inter-ocular outer distance (proxy for distance to front camera)
        val lOut = lm[33]
        val rOut = lm[263]
        val eyeSpan = hypot(rOut.x() - lOut.x(), rOut.y() - lOut.y()).coerceIn(0.05f, 0.9f)

        // Head roll in image plane for roll-invariant iris coordinate frame
        val rollRad = atan2((rOut.y() - lOut.y()).toDouble(), (rOut.x() - lOut.x()).toDouble())
        val cosR = cos(-rollRad).toFloat()
        val sinR = sin(-rollRad).toFloat()

        val leftEye = computeIrisRatioWidthNorm(lm, outerIdx = 33, innerIdx = 133, irisIdx = 468, cosR = cosR, sinR = sinR)
        val rightEye = computeIrisRatioWidthNorm(lm, outerIdx = 263, innerIdx = 362, irisIdx = 473, cosR = cosR, sinR = sinR)

        // Pre-blink freeze: switch to the open eye before eyelid drop bends irisY
        val leftClosing = leftBlink > PRE_BLINK_THRESHOLD
        val rightClosing = rightBlink > PRE_BLINK_THRESHOLD
        val (irisX, irisY) = when {
            leftClosing && !rightClosing -> rightEye
            rightClosing && !leftClosing -> leftEye
            else -> Pair(
                (leftEye.first + rightEye.first) * 0.5f,
                (leftEye.second + rightEye.second) * 0.5f,
            )
        }

        var yaw = 0f
        var pitch = 0f
        if (result.facialTransformationMatrixes().isPresent) {
            val mats = result.facialTransformationMatrixes().get()
            if (mats.isNotEmpty() && mats[0].size >= 16) {
                val m = mats[0]
                yaw = atan2(m[8].toDouble(), m[10].toDouble()).toFloat().coerceIn(-1f, 1f)
                pitch = atan2(-m[9].toDouble(), m[10].toDouble()).toFloat().coerceIn(-1f, 1f)
            }
        } else {
            val nose = lm[1]
            val eyeMidX = (lOut.x() + rOut.x()) * 0.5f
            val eyeMidY = (lOut.y() + rOut.y()) * 0.5f
            val faceW = abs(rOut.x() - lOut.x()).coerceAtLeast(0.05f)
            yaw = ((nose.x() - eyeMidX) / faceW).coerceIn(-1f, 1f)
            pitch = ((nose.y() - eyeMidY) / faceW).coerceIn(-1f, 1f)
        }

        val stability = updateStability(irisX, irisY)

        val sample = GazeSample(
            irisX = irisX,
            irisY = irisY,
            leftIrisX = leftEye.first,
            leftIrisY = leftEye.second,
            rightIrisX = rightEye.first,
            rightIrisY = rightEye.second,
            headYaw = yaw,
            headPitch = pitch,
            headRoll = rollRad.toFloat().coerceIn(-1f, 1f),
            eyeSpan = eyeSpan,
            leftBlinkScore = leftBlink,
            rightBlinkScore = rightBlink,
            jawOpenScore = jawOpen,
            cheekPuffScore = cheekPuff,
            mouthLeftScore = mouthLeft,
            mouthRightScore = mouthRight,
            browInnerUpScore = browInnerUp,
            leftEyeClosed = leftBlink > 0.55f,
            rightEyeClosed = rightBlink > 0.55f,
            timestampNs = System.nanoTime(),
        )
        _latestSample.value = sample
        _status.value = GazeStatusSnapshot(
            state = GazeTrackerState.TRACKING,
            message = "Глаза отслеживаются",
            leftBlink = leftBlink,
            rightBlink = rightBlink,
            eyeSpan = eyeSpan,
            stability = stability,
        )
        listeners.values.forEach { cb ->
            runCatching { cb(sample) }
        }
    }

    /**
     * Normalizes BOTH horizontal and vertical iris offsets by half the EYE WIDTH (never eyelid height)
     * in a head-roll-compensated coordinate system.
     */
    private fun computeIrisRatioWidthNorm(
        lm: List<NormalizedLandmark>,
        outerIdx: Int,
        innerIdx: Int,
        irisIdx: Int,
        cosR: Float,
        sinR: Float,
    ): Pair<Float, Float> {
        val a = lm[outerIdx]
        val b = lm[innerIdx]
        val iris = lm[irisIdx]

        val cx = (a.x() + b.x()) * 0.5f
        val cy = (a.y() + b.y()) * 0.5f
        val eyeWidth = hypot(b.x() - a.x(), b.y() - a.y()).coerceAtLeast(0.01f)
        val halfW = eyeWidth * 0.5f

        val rawDx = iris.x() - cx
        val rawDy = iris.y() - cy
        val rotX = rawDx * cosR - rawDy * sinR
        val rotY = rawDx * sinR + rawDy * cosR

        val rx = (rotX / halfW).coerceIn(-1.2f, 1.2f)
        val ry = (rotY / halfW).coerceIn(-0.9f, 0.9f)
        return rx to ry
    }

    private fun updateStability(ix: Float, iy: Float): Float = synchronized(recentGaze) {
        if (recentGaze.size >= STABILITY_WINDOW) {
            recentGaze.removeFirst()
        }
        recentGaze.addLast(ix to iy)
        if (recentGaze.size < 4) return@synchronized 0.5f
        var sumX = 0.0
        var sumY = 0.0
        for ((x, y) in recentGaze) {
            sumX += x
            sumY += y
        }
        val meanX = sumX / recentGaze.size
        val meanY = sumY / recentGaze.size
        var varSum = 0.0
        for ((x, y) in recentGaze) {
            val dx = x - meanX
            val dy = y - meanY
            varSum += dx * dx + dy * dy
        }
        val std = sqrt(varSum / recentGaze.size).toFloat()
        (1f - (std / 0.14f)).coerceIn(0f, 1f)
    }

    companion object {
        private const val TAG = "MediaPipeGaze"
        private const val PRE_BLINK_THRESHOLD = 0.34f
        private const val STABILITY_WINDOW = 10

        @Volatile
        private var instance: MediaPipeGazeTracker? = null

        fun shared(context: Context): MediaPipeGazeTracker =
            instance ?: synchronized(this) {
                instance ?: MediaPipeGazeTracker(context).also { instance = it }
            }
    }
}
