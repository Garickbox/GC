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
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Shared singleton on-device eye & head tracker using CameraX (HD 1280x720) + MediaPipe Face Landmarker.
 *
 * v0.4.0 upgrades:
 *  - HD 1280x720 camera stream with ~24 fps cap for crisp eyes & cool battery usage
 *  - Smart Dynamic Face ROI Crop-Zoom:
 *      * Full frame while hunting for a face
 *      * Once locked, crops ONLY the smoothed face bounding box (+38% margin) before MediaPipe
 *      * Gives ~3x-4x more effective pixels per eye with zero extra neural-net cost
 *      * Back-projects ALL landmarks into full-frame [0..1] coords using result.timestampMs()
 *      * Automatically widens/resets to full frame if face is lost or touches crop edge
 *  - Live eyeNoiseNorm & headNoiseDeg telemetry for real-time noise diagnostics
 *  - Thread-safe stability window & native Face Blendshapes
 */
class MediaPipeGazeTracker private constructor(appContext: Context) : LifecycleOwner {

    private data class CropRect(
        val left: Float,
        val top: Float,
        val width: Float,
        val height: Float,
    ) {
        val right: Float get() = left + width
        val bottom: Float get() = top + height
        val zoomFactor: Float get() = (1f / max(width, height).coerceAtLeast(0.25f)).coerceIn(1f, 4f)
        val isCropped: Boolean get() = width < 0.96f || height < 0.96f

        companion object {
            val FULL = CropRect(0f, 0f, 1f, 1f)
        }
    }

    private val context = appContext.applicationContext
    private val mainHandler = Handler(Looper.getMainLooper())
    private val lifecycleRegistry = LifecycleRegistry(this)
    override val lifecycle: Lifecycle get() = lifecycleRegistry

    private val listeners = ConcurrentHashMap<String, (GazeSample) -> Unit>()
    private val sentCrops = ConcurrentHashMap<Long, CropRect>()

    private var analysisExecutor: ExecutorService? = null
    private var cameraProvider: ProcessCameraProvider? = null
    private var faceLandmarker: FaceLandmarker? = null

    private val recentGaze = ArrayDeque<Pair<Float, Float>>(STABILITY_WINDOW + 2)
    private val recentHead = ArrayDeque<Pair<Float, Float>>(STABILITY_WINDOW + 2)

    @Volatile
    private var isRunning = false

    @Volatile
    private var faceCropEnabled = true

    @Volatile
    private var currentCrop: CropRect = CropRect.FULL

    @Volatile
    private var targetCrop: CropRect = CropRect.FULL

    @Volatile
    private var missedCroppedFrames = 0

    @Volatile
    private var lastFrameTimestampMs = 0L

    @Volatile
    private var lastAnalyzedAtMs = 0L

    private val _status = MutableStateFlow(GazeStatusSnapshot())
    val status: StateFlow<GazeStatusSnapshot> = _status.asStateFlow()

    private val _latestSample = MutableStateFlow<GazeSample?>(null)
    val latestSample: StateFlow<GazeSample?> = _latestSample.asStateFlow()

    init {
        val setCreated: () -> Unit = { lifecycleRegistry.currentState = Lifecycle.State.CREATED }
        mainHandler.post(setCreated)
    }

    fun setFaceCropEnabled(enabled: Boolean) {
        faceCropEnabled = enabled
        if (!enabled) {
            currentCrop = CropRect.FULL
            targetCrop = CropRect.FULL
            missedCroppedFrames = 0
        }
    }

    fun acquire(ownerId: String, onSample: (GazeSample) -> Unit) {
        listeners[ownerId] = onSample
        val maybeStart: () -> Unit = {
            if (!isRunning) startInternal()
        }
        mainHandler.post(maybeStart)
    }

    fun release(ownerId: String) {
        listeners.remove(ownerId)
        val maybeStop: () -> Unit = {
            if (listeners.isEmpty() && isRunning) stopInternal()
        }
        mainHandler.post(maybeStop)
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
        currentCrop = CropRect.FULL
        targetCrop = CropRect.FULL
        missedCroppedFrames = 0
        sentCrops.clear()
        synchronized(recentGaze) {
            recentGaze.clear()
            recentHead.clear()
        }
        _status.value = GazeStatusSnapshot(
            state = GazeTrackerState.STARTING,
            message = "Запуск HD-камеры и нейросети…",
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

                // HD 1280x720 source so ROI crop-zoom yields crisp 3x-4x sharper eyes
                val resSelector = ResolutionSelector.Builder()
                    .setResolutionStrategy(
                        ResolutionStrategy(
                            Size(1280, 720),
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
                    message = "Ищу лицо…",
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
        sentCrops.clear()
        currentCrop = CropRect.FULL
        targetCrop = CropRect.FULL
        synchronized(recentGaze) {
            recentGaze.clear()
            recentHead.clear()
        }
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
        val uptime = SystemClock.uptimeMillis()
        if (uptime - lastAnalyzedAtMs < MIN_FRAME_INTERVAL_MS) {
            imageProxy.close()
            return
        }
        lastAnalyzedAtMs = uptime

        try {
            val rawBitmap = imageProxy.toBitmap()
            val rot = imageProxy.imageInfo.rotationDegrees
            val fullBitmap = if (rot != 0) {
                val m = Matrix().apply { postRotate(rot.toFloat()) }
                Bitmap.createBitmap(rawBitmap, 0, 0, rawBitmap.width, rawBitmap.height, m, true)
            } else {
                rawBitmap
            }

            // Smoothly chase the latest target crop box when ROI crop-zoom is enabled
            val activeCrop = if (faceCropEnabled) {
                val t = targetCrop
                val c = currentCrop
                val next = CropRect(
                    left = c.left + (t.left - c.left) * CROP_SMOOTH_ALPHA,
                    top = c.top + (t.top - c.top) * CROP_SMOOTH_ALPHA,
                    width = c.width + (t.width - c.width) * CROP_SMOOTH_ALPHA,
                    height = c.height + (t.height - c.height) * CROP_SMOOTH_ALPHA,
                )
                currentCrop = next
                next
            } else {
                currentCrop = CropRect.FULL
                targetCrop = CropRect.FULL
                CropRect.FULL
            }

            val inputBitmap = if (activeCrop.isCropped) {
                val pxL = (activeCrop.left * fullBitmap.width).toInt().coerceIn(0, fullBitmap.width - 64)
                val pxT = (activeCrop.top * fullBitmap.height).toInt().coerceIn(0, fullBitmap.height - 64)
                val pxW = (activeCrop.width * fullBitmap.width).toInt().coerceIn(64, fullBitmap.width - pxL)
                val pxH = (activeCrop.height * fullBitmap.height).toInt().coerceIn(64, fullBitmap.height - pxT)
                Bitmap.createBitmap(fullBitmap, pxL, pxT, pxW, pxH)
            } else {
                fullBitmap
            }

            val nowMs = max(uptime, lastFrameTimestampMs + 1L)
            lastFrameTimestampMs = nowMs

            // Store crop rect keyed by exact MediaPipe frame timestamp for lossless back-projection
            if (sentCrops.size > 24) {
                val cutoff = nowMs - 2000L
                sentCrops.keys.removeIf { it < cutoff }
            }
            sentCrops[nowMs] = activeCrop

            val mpImage = BitmapImageBuilder(inputBitmap).build()
            landmarker.detectAsync(mpImage, nowMs)
        } catch (t: Throwable) {
            Log.w(TAG, "Frame analysis skipped: ${t.message}")
        } finally {
            imageProxy.close()
        }
    }

    private fun handleResult(result: FaceLandmarkerResult) {
        val ts = result.timestampMs()
        val usedCrop = sentCrops.remove(ts) ?: currentCrop
        val faces = result.faceLandmarks()

        if (faces.isEmpty()) {
            if (usedCrop.isCropped) {
                missedCroppedFrames += 1
                if (missedCroppedFrames >= 2) {
                    // Lost face inside zoomed crop — immediately reset to full frame to reacquire
                    targetCrop = CropRect.FULL
                    currentCrop = CropRect.FULL
                    missedCroppedFrames = 0
                }
            }
            synchronized(recentGaze) {
                recentGaze.clear()
                recentHead.clear()
            }
            _status.value = GazeStatusSnapshot(
                state = GazeTrackerState.NO_FACE,
                message = "Лицо не найдено — посмотри в камеру",
                zoomFactor = 1f,
                isCropped = false,
            )
            return
        }

        missedCroppedFrames = 0
        val lm = faces[0]
        if (lm.size <= 473) return

        // Update next face ROI crop box in FULL-FRAME [0..1] coordinates
        if (faceCropEnabled) {
            updateTargetCrop(lm, usedCrop)
        }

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

        // Helper to back-project any landmark from cropped input back into full-frame [0..1]
        fun fx(idx: Int): Float = usedCrop.left + lm[idx].x() * usedCrop.width
        fun fy(idx: Int): Float = usedCrop.top + lm[idx].y() * usedCrop.height

        val lOutX = fx(33); val lOutY = fy(33)
        val rOutX = fx(263); val rOutY = fy(263)
        val eyeSpan = hypot(rOutX - lOutX, rOutY - lOutY).coerceIn(0.05f, 0.9f)

        // Head roll in image plane for roll-invariant iris frame (using full-frame geometry)
        val rollRad = atan2((rOutY - lOutY).toDouble(), (rOutX - lOutX).toDouble())
        val cosR = cos(-rollRad).toFloat()
        val sinR = sin(-rollRad).toFloat()

        // Iris ratios computed in cropped coords (ratios are scale-invariant and super crisp!)
        val leftEye = computeIrisRatioWidthNorm(lm, outerIdx = 33, innerIdx = 133, irisIdx = 468, cosR = cosR, sinR = sinR)
        val rightEye = computeIrisRatioWidthNorm(lm, outerIdx = 263, innerIdx = 362, irisIdx = 473, cosR = cosR, sinR = sinR)

        // Pre-blink freeze: switch to open eye before lid drop bends irisY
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
            val noseX = fx(1); val noseY = fy(1)
            val eyeMidX = (lOutX + rOutX) * 0.5f
            val eyeMidY = (lOutY + rOutY) * 0.5f
            val faceW = abs(rOutX - lOutX).coerceAtLeast(0.05f)
            yaw = ((noseX - eyeMidX) / faceW).coerceIn(-1f, 1f)
            pitch = ((noseY - eyeMidY) / faceW).coerceIn(-1f, 1f)
        }

        val (stability, eyeStd, headStdDeg) = updateStabilityAndNoise(irisX, irisY, yaw, pitch)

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
            message = if (usedCrop.isCropped) {
                "Лицо в фокусе (зум ${"%.1f".format(usedCrop.zoomFactor)}×)"
            } else {
                "Лицо поймано"
            },
            leftBlink = leftBlink,
            rightBlink = rightBlink,
            eyeSpan = eyeSpan,
            stability = stability,
            zoomFactor = usedCrop.zoomFactor,
            isCropped = usedCrop.isCropped,
            eyeNoiseNorm = eyeStd,
            headNoiseDeg = headStdDeg,
        )
        listeners.values.forEach { cb ->
            runCatching { cb(sample) }
        }
    }

    private fun updateTargetCrop(lm: List<NormalizedLandmark>, usedCrop: CropRect) {
        var minX = 1f
        var maxX = 0f
        var minY = 1f
        var maxY = 0f
        // Sample every 8th landmark for fast bounding box calculation (covers contour + chin + forehead)
        var i = 0
        while (i < 468 && i < lm.size) {
            val x = lm[i].x()
            val y = lm[i].y()
            if (x < minX) minX = x
            if (x > maxX) maxX = x
            if (y < minY) minY = y
            if (y > maxY) maxY = y
            i += 8
        }

        // If face gets dangerously close to cropped border, expand smoothly to avoid losing tracking
        val edgeClip = usedCrop.isCropped && (minX < 0.04f || maxX > 0.96f || minY < 0.04f || maxY > 0.96f)
        if (edgeClip) {
            targetCrop = CropRect.FULL
            return
        }

        val fullMinX = usedCrop.left + minX * usedCrop.width
        val fullMaxX = usedCrop.left + maxX * usedCrop.width
        val fullMinY = usedCrop.top + minY * usedCrop.height
        val fullMaxY = usedCrop.top + maxY * usedCrop.height

        val faceW = (fullMaxX - fullMinX).coerceAtLeast(0.12f)
        val faceH = (fullMaxY - fullMinY).coerceAtLeast(0.12f)
        // Square-ish ROI with comfortable 38% breathing margin around forehead/cheeks
        val side = (max(faceW, faceH) * 1.55f).coerceIn(MIN_CROP_SIDE, 1f)
        if (side >= 0.90f) {
            targetCrop = CropRect.FULL
            return
        }
        val cx = (fullMinX + fullMaxX) * 0.5f
        val cy = (fullMinY + fullMaxY) * 0.5f
        val left = (cx - side * 0.5f).coerceIn(0f, 1f - side)
        val top = (cy - side * 0.5f).coerceIn(0f, 1f - side)
        targetCrop = CropRect(left, top, side, side)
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

    private fun updateStabilityAndNoise(
        ix: Float,
        iy: Float,
        yaw: Float,
        pitch: Float,
    ): Triple<Float, Float, Float> = synchronized(recentGaze) {
        if (recentGaze.size >= STABILITY_WINDOW) recentGaze.removeFirst()
        if (recentHead.size >= STABILITY_WINDOW) recentHead.removeFirst()
        recentGaze.addLast(ix to iy)
        recentHead.addLast(yaw to pitch)
        if (recentGaze.size < 4) return@synchronized Triple(0.5f, 0f, 0f)

        val eyeStd = computeStd(recentGaze)
        val headStdRad = computeStd(recentHead)
        val headStdDeg = (headStdRad * 180.0 / PI).toFloat()
        val stability = (1f - (eyeStd / 0.14f)).coerceIn(0f, 1f)
        Triple(stability, eyeStd, headStdDeg)
    }

    private fun computeStd(window: ArrayDeque<Pair<Float, Float>>): Float {
        var sx = 0.0
        var sy = 0.0
        for ((x, y) in window) {
            sx += x; sy += y
        }
        val mx = sx / window.size
        val my = sy / window.size
        var vs = 0.0
        for ((x, y) in window) {
            val dx = x - mx
            val dy = y - my
            vs += dx * dx + dy * dy
        }
        return sqrt(vs / window.size).toFloat()
    }

    companion object {
        private const val TAG = "MediaPipeGaze"
        private const val PRE_BLINK_THRESHOLD = 0.34f
        private const val STABILITY_WINDOW = 10
        private const val MIN_FRAME_INTERVAL_MS = 38L
        private const val MIN_CROP_SIDE = 0.28f
        private const val CROP_SMOOTH_ALPHA = 0.25f

        @Volatile
        private var instance: MediaPipeGazeTracker? = null

        fun shared(context: Context): MediaPipeGazeTracker =
            instance ?: synchronized(this) {
                instance ?: MediaPipeGazeTracker(context).also { instance = it }
            }
    }
}
