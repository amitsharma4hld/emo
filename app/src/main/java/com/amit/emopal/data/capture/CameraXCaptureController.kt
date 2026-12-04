package com.amit.emopal.data.capture

import android.Manifest
import android.content.ContentValues
import android.content.Context
import android.content.pm.PackageManager
import android.media.MediaActionSound
import android.provider.MediaStore
import androidx.camera.core.ImageCapture
import androidx.camera.core.ImageCaptureException
import androidx.camera.video.Recorder
import androidx.camera.video.Recording
import androidx.core.content.ContextCompat
import com.amit.emopal.data.perception.MediaPipeCabinPerception
import com.amit.emopal.domain.ports.CaptureController
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.util.concurrent.Executors
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.coroutines.resume

/**
 * Explicit capture only, on its own [ImageCapture] use case — shares the camera session with
 * [com.amit.emopal.data.perception.MediaPipeCabinPerception]'s continuous face tracking (CameraX
 * requires concurrent use cases to be bound together), but is a distinct use case object that only
 * [takePhoto] ever calls `takePicture()` on.
 *
 * Keeping capture and analysis as different CameraX use cases is not just tidiness. It means the
 * continuous face tracking physically cannot produce a stored file — the only code path that
 * writes an image is this one, and it only runs when someone asked out loud.
 *
 * Do not silence the shutter sound, and keep the recording indicator visible. Passengers in the
 * back have not agreed to be filmed by a toy on the dashboard, and in several jurisdictions a
 * silent shutter is illegal. Announce it in the pet's own voice before the capture, not after —
 * the visible 3-2-1 via [countdown] is the other half of that: nobody should be surprised a photo
 * just got taken of them.
 */
@Singleton
class CameraXCaptureController @Inject constructor(
    @ApplicationContext private val context: Context,
    // The concrete type, not the [com.amit.emopal.domain.ports.CabinPerception] port — this needs
    // [MediaPipeCabinPerception.ensureCameraBound]/[MediaPipeCabinPerception.releaseCameraIfIdle],
    // the camera-only half of that class's lifecycle, without pulling CameraX session-sharing
    // details into the domain port that the rest of the app depends on.
    private val cabin: MediaPipeCabinPerception
) : CaptureController {

    private val executor = Executors.newSingleThreadExecutor()
    private val mutex = Mutex()
    private var imageCapture: ImageCapture? = null
    private var recorder: Recorder? = null
    private var recording: Recording? = null
    /** Loaded once, up front — [MediaActionSound] has audible latency decoding the clip on its
     *  first play otherwise, which would land the click late, on top of "1" instead of after it. */
    private val shutterSound = MediaActionSound().apply { load(MediaActionSound.SHUTTER_CLICK) }
    private val _countdown = MutableStateFlow<Int?>(null)
    @Volatile private var lastSavedPhotoUri: String? = null

    fun attach(imageCapture: ImageCapture, recorder: Recorder? = null) {
        this.imageCapture = imageCapture
        if (recorder != null) this.recorder = recorder
    }

    fun detach() {
        imageCapture = null
    }

    override fun countdown(): Flow<Int?> = _countdown.asStateFlow()

    override fun lastPhotoUri(): String? = lastSavedPhotoUri

    override suspend fun takePhoto(): Result<String> = mutex.withLock {
        if (!hasCameraPermission()) {
            return@withLock Result.failure(SecurityException("Camera permission not granted"))
        }

        // If the cabin camera isn't already running (most of the drive, outside an occupant scan
        // or an active "watch me"), bring it up just long enough for this one shot, then let it go
        // back to how it was — see the shutter-sound/visible-indicator note above.
        val startedForThisShot = imageCapture == null
        if (startedForThisShot) cabin.ensureCameraBound()
        try {
            val capture = imageCapture
                ?: return@withLock Result.failure(IllegalStateException("No camera available on this device"))

            runCountdown()
            shutterSound.play(MediaActionSound.SHUTTER_CLICK)

            val options = ImageCapture.OutputFileOptions
                .Builder(context.contentResolver, MediaStore.Images.Media.EXTERNAL_CONTENT_URI, photoValues())
                .build()

            suspendCancellableCoroutine { cont ->
                capture.takePicture(options, executor, object : ImageCapture.OnImageSavedCallback {
                    override fun onImageSaved(output: ImageCapture.OutputFileResults) {
                        cont.resume(Result.success(output.savedUri?.toString().orEmpty()))
                    }
                    override fun onError(exception: ImageCaptureException) {
                        cont.resume(Result.failure(exception))
                    }
                })
            }.onSuccess { uri -> lastSavedPhotoUri = uri }
        } finally {
            // Covers the cancellation-mid-countdown case; the normal path already clears this at
            // the end of [runCountdown] so the number disappears right as the shutter fires.
            _countdown.value = null
            if (startedForThisShot) cabin.releaseCameraIfIdle()
        }
    }

    /** Visible on screen via [countdown] — see `HomeViewModel`'s collector. Runs after the camera
     *  is confirmed bound, so the count never lands with nothing there to actually capture. */
    private suspend fun runCountdown() {
        for (n in COUNTDOWN_START downTo 1) {
            _countdown.value = n
            delay(COUNTDOWN_TICK_MS)
        }
        _countdown.value = null
    }

    private fun hasCameraPermission() =
        ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED

    override suspend fun recordClip(seconds: Int): Result<String> {
        // Left as the one deliberate stub: VideoCapture needs a bound lifecycle and an audio
        // decision (recording cabin audio raises consent questions photos don't). Wire it in
        // presentation/drive where the lifecycle lives, and gate it on an explicit toggle.
        return Result.failure(NotImplementedError("Bind VideoCapture in DriveModeScreen"))
    }

    private fun photoValues() = ContentValues().apply {
        put(MediaStore.Images.Media.DISPLAY_NAME, "EmoPal_${System.currentTimeMillis()}.jpg")
        put(MediaStore.Images.Media.MIME_TYPE, "image/jpeg")
        put(MediaStore.Images.Media.RELATIVE_PATH, "Pictures/EmoPal")
    }

    private companion object {
        const val COUNTDOWN_START = 3
        const val COUNTDOWN_TICK_MS = 1000L
    }
}
