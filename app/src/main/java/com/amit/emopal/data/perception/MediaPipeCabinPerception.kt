package com.amit.emopal.data.perception

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Matrix
import androidx.camera.core.Camera
import androidx.camera.core.CameraSelector
import androidx.camera.core.CameraState
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageProxy
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.Observer
import androidx.lifecycle.ProcessLifecycleOwner
import androidx.camera.core.ImageCapture
import com.amit.emopal.core.Clock
import com.amit.emopal.core.isCoverScreen
import com.amit.emopal.data.capture.CameraXCaptureController
import com.amit.emopal.domain.perception.CabinSnapshot
import com.amit.emopal.domain.perception.FaceSignal
import com.amit.emopal.domain.perception.OccupantZone
import com.amit.emopal.domain.ports.CabinPerception
import com.google.mediapipe.framework.MediaPipeException
import com.google.mediapipe.framework.image.BitmapImageBuilder
import com.google.mediapipe.tasks.core.BaseOptions
import com.google.mediapipe.tasks.vision.core.RunningMode
import com.google.mediapipe.tasks.vision.facelandmarker.FaceLandmarker
import com.google.mediapipe.tasks.vision.facelandmarker.FaceLandmarkerResult
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.concurrent.Executors
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.math.abs
import kotlin.math.atan2

/**
 * CameraX camera (front unfolded, back once folded onto the cover screen — see
 * [bestAvailableSelector]) → MediaPipe Face Landmarker → a handful of floats.
 *
 * ### Why Face Landmarker and not ML Kit Face Detection
 *
 * ML Kit gives smile and eye-open probabilities and head Euler angles, which covers attention
 * monitoring. What it can't give you is a tongue. Face Landmarker returns 52 ARKit-style blendshape
 * scores per face, and `tongueOut` is one of them — that's the mimicry feature, for free, on-device.
 *
 * Caveat worth testing before you build UI on it: `tongueOut` is the least reliable score in the
 * set and is near zero on many devices. [tongueScore] falls back to a jaw-open + mouth-shape
 * heuristic so the feature degrades instead of silently never firing.
 *
 * ### Frames never leave this class
 *
 * Analysis runs in `STRATEGY_KEEP_ONLY_LATEST`, the ImageProxy is closed immediately, and only
 * [FaceSignal] escapes. Nothing here writes an image to disk or a network socket — that's the
 * separate, explicitly-invoked capture path.
 *
 * Runs at [ANALYSIS_FPS], not 30. Face tracking at full frame rate on a phone that's also holding
 * a WebSocket open and charging on a hot dashboard will thermally throttle within twenty minutes.
 */
@Singleton
class MediaPipeCabinPerception @Inject constructor(
    @ApplicationContext private val context: Context,
    private val clock: Clock,
    // Lazy breaks the constructor cycle: the capture controller asks this class to bring the
    // camera up on demand for a photo (see [CameraXCaptureController.takePhoto]), and this class
    // hands the capture controller the ImageCapture use case bound alongside analysis every time
    // it (re)binds. Neither side needs the other before its own constructor returns.
    private val captureController: dagger.Lazy<CameraXCaptureController>
) : CabinPerception {

    private val _snapshots = MutableStateFlow(CabinSnapshot.empty(0L))
    private val executor = Executors.newSingleThreadExecutor()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    // Volatile: written from the main thread (start/stop/rebind), read from analyze()'s own
    // single-thread executor — without this, that thread isn't guaranteed to see stop()'s null
    // write promptly, widening the close()-vs-detectAsync race analyze() already guards against.
    @Volatile private var landmarker: FaceLandmarker? = null
    private var lastAnalysisAt = 0L
    private var rebindAttempts = 0
    /** True while [withCameraForLook] opened the camera and nobody else has claimed it since. */
    @Volatile private var lookOnly = false
    private var stateObserver: Pair<Camera, Observer<CameraState>>? = null

    // --- Identity side-channel — see MediaPipeCabinIdentityPerception, the only reader of
    // identityCrops(). Entirely additive: when identitySamplingEnabled is false (the default,
    // and always false unless the user opted into recognition in Settings), none of this runs and
    // CabinSnapshot/FaceSignal publish exactly as before.
    @Volatile private var identitySamplingEnabled = false
    @Volatile private var pendingIdentityFrame: Bitmap? = null
    private val _identityCrops = MutableStateFlow<List<FaceCrop>>(emptyList())

    init {
        // Coming back to the foreground re-arms a camera that's genuinely down (e.g. a real fault
        // spent all of watchForUnexpectedClose's retries). Not immediately: at onStart the camera
        // is *always* still CLOSED from the background, and CameraX reopens it by itself a moment
        // later. Rebinding right away raced that reopen — unbindAll() tore down the camera CameraX
        // was opening, three open/close cycles every time someone came back from Google Maps
        // (on-device 2026-10-19). So wait, and only step in if CameraX didn't.
        scope.launch {
            ProcessLifecycleOwner.get().lifecycle.addObserver(object : DefaultLifecycleObserver {
                override fun onStart(owner: LifecycleOwner) {
                    if (landmarker == null) return
                    scope.launch {
                        delay(FOREGROUND_REOPEN_GRACE_MS)
                        val state = stateObserver?.first?.cameraInfo?.cameraState?.value?.type
                        if (landmarker == null || (state != null && state != CameraState.Type.CLOSED)) return@launch
                        android.util.Log.d("CabinPerception", "camera still closed ${FOREGROUND_REOPEN_GRACE_MS}ms after foreground — rebinding")
                        rebindAttempts = 0
                        bind(owner)
                    }
                }
            })
        }
    }

    override fun observe(): Flow<CabinSnapshot> = _snapshots.asStateFlow()

    /** On/off switch for the [FaceCrop] side-channel — see [com.amit.emopal.domain.ports.CabinIdentityPerception].
     *  Turning it off drops whatever frame was pending and clears the last-emitted crop list, so a
     *  stale face never lingers after recognition is turned off mid-drive. */
    fun setIdentitySamplingEnabled(enabled: Boolean) {
        identitySamplingEnabled = enabled
        if (!enabled) {
            pendingIdentityFrame = null
            _identityCrops.value = emptyList()
        }
    }

    /** One entry per face in the latest analysed frame, only while [setIdentitySamplingEnabled] is
     *  on. Not part of [CabinPerception] — only [com.amit.emopal.data.identity.MediaPipeCabinIdentityPerception]
     *  reads this, the same way [com.amit.emopal.data.capture.CameraXCaptureController] reads
     *  [ensureCameraBound]/[releaseCameraIfIdle] by depending on this concrete class, not the port. */
    fun identityCrops(): Flow<List<FaceCrop>> = _identityCrops.asStateFlow()

    override suspend fun start() {
        if (landmarker != null) {
            // Someone else wants the camera now — a look in progress must not stop it after.
            lookOnly = false
            return
        }
        landmarker = withContext(Dispatchers.IO) {
            FaceLandmarker.createFromOptions(
                context,
                FaceLandmarker.FaceLandmarkerOptions.builder()
                    .setBaseOptions(BaseOptions.builder().setModelAssetPath(MODEL_ASSET).build())
                    .setRunningMode(RunningMode.LIVE_STREAM)
                    .setNumFaces(MAX_FACES)
                    .setOutputFaceBlendshapes(true)
                    .setOutputFacialTransformationMatrixes(true)
                    .setResultListener { result, _ -> publish(result) }
                    .setErrorListener { /* dropped frame; the next one will do */ }
                    .build()
            )
        }
        rebindAttempts = 0
        bind(ProcessLifecycleOwner.get())
    }

    /**
     * Bound to the process lifecycle, not a screen's — the port interface can't take a
     * [LifecycleOwner] without leaking Android into the domain, and a car companion's camera
     * should run for as long as the app process does, not just while one particular screen is
     * visible.
     *
     * The foreground service registering its camera type races this bind on cold start — on some
     * OEM builds the system silently tears the session back down a few hundred ms after it opens,
     * with no error and no call to [stop]. [watchForUnexpectedClose] is what notices and recovers,
     * since a one-off retry is cheaper than chasing the exact platform timing that causes it.
     */
    private suspend fun bind(lifecycleOwner: LifecycleOwner) {
        val provider = withContext(Dispatchers.IO) { ProcessCameraProvider.getInstance(context).get() }
        val analysis = ImageAnalysis.Builder()
            .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
            .setOutputImageFormat(ImageAnalysis.OUTPUT_IMAGE_FORMAT_RGBA_8888)
            .build()
            .apply { setAnalyzer(executor, ::analyze) }

        withContext(Dispatchers.Main) {
            // CameraX can hand back the same Camera instance across rebinds on this device, so the
            // previous observer has to be torn down explicitly — otherwise every retry stacks
            // another one on the same LiveData, and a single close fires N concurrent rebinds.
            stateObserver?.let { (camera, observer) -> camera.cameraInfo.cameraState.removeObserver(observer) }
            stateObserver = null
            provider.unbindAll()
            val selector = bestAvailableSelector(provider)
            if (selector == null) {
                captureController.get().detach()
                return@withContext
            }
            // Bound in the same call as analysis, not a separate one — CameraX replaces whatever
            // a lifecycle owner previously had bound, so a photo request and cabin analysis have
            // to share one bindToLifecycle call or each would silently kill the other's use case.
            val capture = ImageCapture.Builder().build()
            val camera = provider.bindToLifecycle(lifecycleOwner, selector, analysis, capture)
            captureController.get().attach(capture)
            watchForUnexpectedClose(camera)
        }
    }

    /**
     * Unfolded, the front/selfie lens faces the cabin same as a video call — that's the one that
     * should see the driver. Folded shut on a dashboard showing [com.amit.emopal.presentation.home.CoverHomeScreen],
     * that same lens is pressed against the inside of the closed phone, facing nothing; the rear
     * lens is what's actually looking out at the cabin, right behind the cover screen. Whichever
     * one the current fold state calls for is tried first, with the other lens as a fallback for a
     * device that simply doesn't have it — see the optional `android.hardware.camera.front`
     * feature declared in the manifest. Null only on a device with no camera at all.
     */
    private fun bestAvailableSelector(provider: ProcessCameraProvider): CameraSelector? {
        val (primary, fallback) = if (context.resources.configuration.isCoverScreen()) {
            CameraSelector.DEFAULT_BACK_CAMERA to CameraSelector.DEFAULT_FRONT_CAMERA
        } else {
            CameraSelector.DEFAULT_FRONT_CAMERA to CameraSelector.DEFAULT_BACK_CAMERA
        }
        return when {
            runCatching { provider.hasCamera(primary) }.getOrDefault(false) -> primary
            runCatching { provider.hasCamera(fallback) }.getOrDefault(false) -> fallback
            else -> null
        }
    }

    private fun watchForUnexpectedClose(camera: Camera) {
        val observer = Observer<CameraState> { state ->
            // Closed because the app went to the background is expected, not a fault — CameraX
            // reopens it on its own when the lifecycle starts again. Retrying here only spent the
            // retries in the background and then fought that reopen on the way back.
            val foreground = ProcessLifecycleOwner.get().lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)
            if (state.type == CameraState.Type.CLOSED && landmarker != null && foreground &&
                rebindAttempts < MAX_REBIND_ATTEMPTS
            ) {
                rebindAttempts++
                scope.launch {
                    delay(REBIND_BACKOFF_MS * rebindAttempts)
                    if (landmarker != null) bind(ProcessLifecycleOwner.get())
                }
            }
        }
        stateObserver = camera to observer
        camera.cameraInfo.cameraState.observeForever(observer)
    }

    fun isRunning(): Boolean = landmarker != null

    /**
     * Runs [block] with the camera up, opening it just for that if nothing else has it — and
     * closing it straight after, unless someone called [start] meanwhile. This is how "who's in
     * front of the camera" looks without holding the camera (and the status-bar camera icon) for
     * the whole time recognition is switched on. Already running: [block] just runs.
     */
    suspend fun <T> withCameraForLook(block: suspend () -> T): T {
        if (landmarker != null) return block()
        start()
        lookOnly = true
        try {
            return block()
        } finally {
            if (lookOnly) {
                lookOnly = false
                stop()
            }
        }
    }

    override suspend fun stop() {
        landmarker?.close()
        landmarker = null
        unbindCamera()
        _snapshots.value = CabinSnapshot.empty(clock.now())
    }

    /**
     * Camera only — no FaceLandmarker load. [start] pays for loading the model (creating the GPU
     * delegate, an EGL context, the lot — genuinely slow, seconds not millis) because it needs
     * live face tracking; [CameraXCaptureController.takePhoto] just needs a lens pointed at
     * something, so it calls this instead when the cabin camera is otherwise idle.
     */
    suspend fun ensureCameraBound() {
        bind(ProcessLifecycleOwner.get())
    }

    /** The photo-triggered counterpart to [ensureCameraBound] — does nothing if [start] is the
     *  reason the camera is up, since analysis still needs it. */
    suspend fun releaseCameraIfIdle() {
        if (landmarker != null) return
        unbindCamera()
    }

    private suspend fun unbindCamera() {
        val provider = withContext(Dispatchers.IO) { ProcessCameraProvider.getInstance(context).get() }
        withContext(Dispatchers.Main) {
            stateObserver?.let { (camera, observer) -> camera.cameraInfo.cameraState.removeObserver(observer) }
            stateObserver = null
            provider.unbindAll()
            captureController.get().detach()
        }
    }

    private fun analyze(image: ImageProxy) {
        val now = clock.now()
        if (now - lastAnalysisAt < ANALYSIS_INTERVAL_MS) { image.close(); return }
        lastAnalysisAt = now
        try {
            // One decode, two consumers: MediaPipe gets its MPImage view, and — only when
            // identity sampling is on — the raw bitmap is held for publish() to crop faces out of
            // once this frame's result comes back (see publishIdentityCrops for why this is a
            // single-slot cache, not matched by timestamp).
            val bitmap = image.toBitmap().uprightBy(image.imageInfo.rotationDegrees)
            if (identitySamplingEnabled) pendingIdentityFrame = bitmap
            val mpImage = BitmapImageBuilder(bitmap).build()
            try {
                landmarker?.detectAsync(mpImage, now)
            } catch (_: MediaPipeException) {
                // stop() closed the graph on the main thread between the null-check above and
                // this call — this analyzer thread and that one aren't synchronized any tighter
                // than @Volatile gives us. Same outcome as setErrorListener's dropped frame: lost,
                // not fatal, and stop()'s own unbindCamera() already means no more are coming.
            }
        } finally {
            image.close()
        }
    }

    /** ImageAnalysis hands frames over in sensor orientation — on a portrait phone's front lens
     *  that's a face lying on its side. Enrollment photos are decoded upright (decodeUprightBitmap),
     *  and on-device (2026-10-19) sideways live crops made every face embed "nearest Amit" — Ganesh
     *  included — and made the landmarker drop faces several times a second. zoneFor's left/right
     *  split assumes upright too. */
    private fun Bitmap.uprightBy(degrees: Int): Bitmap {
        if (degrees == 0) return this
        if (!loggedRotation) { loggedRotation = true; android.util.Log.d("CabinPerception", "rotating frames by $degrees") }
        return Bitmap.createBitmap(this, 0, 0, width, height, Matrix().apply { postRotate(degrees.toFloat()) }, true)
    }

    @Volatile private var loggedRotation = false

    private fun publish(result: FaceLandmarkerResult) {
        val now = clock.now()
        val faces = result.faceBlendshapes().orElse(emptyList()).mapIndexed { index, shapes ->
            val scores = shapes.associate { it.categoryName() to it.score() }
            val landmarks = result.faceLandmarks().getOrNull(index)
            val centerX = landmarks?.map { it.x() }?.average()?.toFloat() ?: 0.5f
            val faceHeight = landmarks?.let { lm ->
                (lm.maxOf { it.y() } - lm.minOf { it.y() })
            } ?: 0.3f

            val eyeOpenLeft = 1f - (scores["eyeBlinkLeft"] ?: 0f)
            val eyeOpenRight = 1f - (scores["eyeBlinkRight"] ?: 0f)

            FaceSignal(
                zone = zoneFor(centerX, faceHeight),
                trackingId = index,
                eyesOpen = minOf(eyeOpenLeft, eyeOpenRight),
                eyeOpenLeft = eyeOpenLeft,
                eyeOpenRight = eyeOpenRight,
                smile = maxOf(scores["mouthSmileLeft"] ?: 0f, scores["mouthSmileRight"] ?: 0f),
                tongueOut = tongueScore(scores),
                browFurrow = maxOf(scores["browDownLeft"] ?: 0f, scores["browDownRight"] ?: 0f),
                jawOpen = scores["jawOpen"] ?: 0f,
                headYawDegrees = yawFrom(result, index),
                headPitchDegrees = pitchFrom(result, index),
                faceHeight = faceHeight,
                timestamp = now
            )
        }
        _snapshots.value = CabinSnapshot(now, faces)
        publishIdentityCrops(now, result, faces)
    }

    /** No-op unless [identitySamplingEnabled]. An earlier version tried to match [pendingIdentityFrame]
     *  against this exact result by timestamp — but `publish()`'s `now` is a fresh [Clock.now] call,
     *  not the timestamp `analyze()` passed to `detectAsync`, so the two essentially never coincide
     *  to the millisecond, and that check silently dropped every crop. The single-slot cache is
     *  consumed as-is instead: LIVE_STREAM results arrive in order on this class's single-thread
     *  executor, so the pending bitmap is the right frame (or, at worst under heavy load, one frame
     *  stale) — plenty close enough for a face crop. */
    private fun publishIdentityCrops(now: Long, result: FaceLandmarkerResult, faces: List<FaceSignal>) {
        if (!identitySamplingEnabled) return
        val bitmap = pendingIdentityFrame ?: return
        pendingIdentityFrame = null
        _identityCrops.value = result.faceLandmarks().mapIndexedNotNull { index, landmarks ->
            if (landmarks.isEmpty()) return@mapIndexedNotNull null
            FaceCrop(
                trackingId = index,
                zone = faces.getOrNull(index)?.zone ?: OccupantZone.UNKNOWN,
                timestamp = now,
                bitmap = cropFace(bitmap, landmarks.map { it.x() to it.y() })
            )
        }
    }

    private fun cropFace(bitmap: Bitmap, normalizedPoints: List<Pair<Float, Float>>): Bitmap {
        val minX = normalizedPoints.minOf { it.first }
        val maxX = normalizedPoints.maxOf { it.first }
        val minY = normalizedPoints.minOf { it.second }
        val maxY = normalizedPoints.maxOf { it.second }
        val marginX = (maxX - minX) * FACE_CROP_MARGIN
        val marginY = (maxY - minY) * FACE_CROP_MARGIN
        val left = ((minX - marginX) * bitmap.width).toInt().coerceIn(0, bitmap.width)
        val top = ((minY - marginY) * bitmap.height).toInt().coerceIn(0, bitmap.height)
        val right = ((maxX + marginX) * bitmap.width).toInt().coerceIn(0, bitmap.width)
        val bottom = ((maxY + marginY) * bitmap.height).toInt().coerceIn(0, bitmap.height)
        return Bitmap.createBitmap(bitmap, left, top, (right - left).coerceAtLeast(1), (bottom - top).coerceAtLeast(1))
    }

    /**
     * Zone from geometry, not identity. A rear passenger's face is markedly smaller in frame; the
     * driver is on one side depending on where the mount sits. [DRIVER_SIDE_X] needs a one-time
     * calibration screen — hard-coding it guarantees it's wrong in half the cars.
     */
    private fun zoneFor(centerX: Float, faceHeight: Float): OccupantZone = when {
        faceHeight < REAR_FACE_HEIGHT -> OccupantZone.REAR
        centerX < DRIVER_SIDE_X -> OccupantZone.DRIVER
        else -> OccupantZone.FRONT_PASSENGER
    }

    private fun tongueScore(scores: Map<String, Float>): Float {
        val direct = scores["tongueOut"] ?: 0f
        if (direct > 0.05f) return direct
        // Fallback: a wide-open jaw with the mouth not smiling reads as a stuck-out tongue often
        // enough to be fun, which is all this feature needs to be.
        val jaw = scores["jawOpen"] ?: 0f
        val smile = maxOf(scores["mouthSmileLeft"] ?: 0f, scores["mouthSmileRight"] ?: 0f)
        return if (jaw > 0.55f && smile < 0.3f) (jaw - 0.55f) * 2f else 0f
    }

    private fun yawFrom(result: FaceLandmarkerResult, index: Int): Float {
        val matrix = result.facialTransformationMatrixes().orElse(emptyList()).getOrNull(index)
            ?: return 0f
        return Math.toDegrees(atan2(-matrix[8].toDouble(), matrix[10].toDouble())).toFloat()
    }

    private fun pitchFrom(result: FaceLandmarkerResult, index: Int): Float {
        val matrix = result.facialTransformationMatrixes().orElse(emptyList()).getOrNull(index)
            ?: return 0f
        return Math.toDegrees(kotlin.math.asin(matrix[9].toDouble().coerceIn(-1.0, 1.0))).toFloat()
    }

    private companion object {
        const val MODEL_ASSET = "face_landmarker.task"
        const val MAX_FACES = 4
        const val ANALYSIS_FPS = 6
        const val ANALYSIS_INTERVAL_MS = 1000L / ANALYSIS_FPS
        const val MAX_REBIND_ATTEMPTS = 3
        const val REBIND_BACKOFF_MS = 400L
        const val FOREGROUND_REOPEN_GRACE_MS = 2_000L
        const val REAR_FACE_HEIGHT = 0.18f
        const val DRIVER_SIDE_X = 0.45f
        const val FACE_CROP_MARGIN = 0.4f
    }
}

/** One face, cropped out of one analysed frame — the identity side-channel's unit, parallel to but
 *  never mixed with [FaceSignal]. [trackingId] is only stable within the frame it came from, same
 *  caveat as [FaceSignal.trackingId]; correlate by `(timestamp, trackingId)` if you need to line
 *  this up with that frame's anonymous signal, don't assume it persists across frames. */
data class FaceCrop(val trackingId: Int, val zone: OccupantZone, val timestamp: Long, val bitmap: Bitmap)
