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
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.max

/**
 * Shared singleton on-device eye & head tracker using CameraX + MediaPipe Face Landmarker.
 * Uses reference-counted listeners so CalibrationScreen and GazeControlSource seamlessly
 * share one front-camera stream without ever double-opening hardware or crashing the app.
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
        mainHandler.post {
            if (lifecycleRegistry.currentState.isAtLeast(Lifecycle.State.STARTED)) {
                lifecycleRegistry.currentState = Lifecycle.State.CREATED
            }
        }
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
        if (result.faceBlendshapes().isPresent) {
            val list = result.faceBlendshapes().get()
            if (list.isNotEmpty()) {
                for (cat in list[0]) {
                    when (cat.categoryName()) {
                        "eyeBlinkLeft" -> leftBlink = cat.score()
                        "eyeBlinkRight" -> rightBlink = cat.score()
                    }
                }
            }
        }

        val leftEye = computeIrisRatio(lm, outerIdx = 33, innerIdx = 133, topIdx = 159, bottomIdx = 145, irisIdx = 468)
        val rightEye = computeIrisRatio(lm, outerIdx = 263, innerIdx = 362, topIdx = 386, bottomIdx = 374, irisIdx = 473)

        val leftClosing = leftBlink > 0.38f
        val rightClosing = rightBlink > 0.38f
        val (irisX, irisY) = when {
            leftClosing && !rightClosing -> rightEye
            rightClosing && !leftClosing -> leftEye
            else -> Pair((leftEye.first + rightEye.first) * 0.5f, (leftEye.second + rightEye.second) * 0.5f)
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
            val eyeMidX = (lm[33].x() + lm[263].x()) * 0.5f
            val eyeMidY = (lm[33].y() + lm[263].y()) * 0.5f
            val faceW = abs(lm[263].x() - lm[33].x()).coerceAtLeast(0.05f)
            yaw = ((nose.x() - eyeMidX) / faceW).coerceIn(-1f, 1f)
            pitch = ((nose.y() - eyeMidY) / faceW).coerceIn(-1f, 1f)
        }

        val sample = GazeSample(
            irisX = irisX,
            irisY = irisY,
            headYaw = yaw,
            headPitch = pitch,
            leftBlinkScore = leftBlink,
            rightBlinkScore = rightBlink,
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
        )
        listeners.values.forEach { cb ->
            runCatching { cb(sample) }
        }
    }

    private fun computeIrisRatio(
        lm: List<NormalizedLandmark>,
        outerIdx: Int,
        innerIdx: Int,
        topIdx: Int,
        bottomIdx: Int,
        irisIdx: Int,
    ): Pair<Float, Float> {
        val a = lm[outerIdx]
        val b = lm[innerIdx]
        val t = lm[topIdx]
        val bt = lm[bottomIdx]
        val iris = lm[irisIdx]

        val minX = minOf(a.x(), b.x())
        val maxX = maxOf(a.x(), b.x())
        val w = (maxX - minX).coerceAtLeast(0.005f)
        val cx = (minX + maxX) * 0.5f

        val minY = minOf(t.y(), bt.y())
        val maxY = maxOf(t.y(), bt.y())
        val h = (maxY - minY).coerceAtLeast(0.004f)
        val cy = (minY + maxY) * 0.5f

        val rx = ((iris.x() - cx) / (w * 0.5f)).coerceIn(-1.5f, 1.5f)
        val ry = ((iris.y() - cy) / (h * 0.5f)).coerceIn(-1.5f, 1.5f)
        return rx to ry
    }

    companion object {
        private const val TAG = "MediaPipeGaze"

        @Volatile
        private var instance: MediaPipeGazeTracker? = null

        fun shared(context: Context): MediaPipeGazeTracker =
            instance ?: synchronized(this) {
                instance ?: MediaPipeGazeTracker(context).also { instance = it }
            }
    }
}
