package com.amit.emopal.presentation.cabinmembers

import android.content.Context
import android.net.Uri
import android.widget.Toast
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageCapture
import androidx.camera.core.ImageCaptureException
import androidx.camera.core.Preview
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import java.io.File
import java.util.UUID
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/**
 * A short-lived camera session scoped to this composable's own lifecycle — deliberately not
 * [com.amit.emopal.data.perception.MediaPipeCabinPerception]'s shared singleton. Enrollment is a
 * one-off modal the user is actively framing themselves, not EMO's consented-surprise capture
 * (see [com.amit.emopal.data.capture.CameraXCaptureController]'s countdown/shutter policy, which
 * doesn't apply here), so there's no reason to fight that session for the camera. [onCaptured]
 * receives a `file://` URI to a temp JPEG under the cache dir — [EnrollMemberViewModel] hands it
 * straight to [com.amit.emopal.domain.ports.FaceEmbedder], and nothing keeps it past that.
 */
@Composable
fun EnrollCameraCapture(onCaptured: (String) -> Unit, onCancel: () -> Unit, modifier: Modifier = Modifier) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val scope = rememberCoroutineScope()
    var imageCapture by remember { mutableStateOf<ImageCapture?>(null) }
    var isCapturing by remember { mutableStateOf(false) }

    Box(modifier.fillMaxSize().background(Color.Black)) {
        AndroidView(
            modifier = Modifier.fillMaxSize(),
            factory = { ctx ->
                PreviewView(ctx).also { previewView ->
                    val providerFuture = ProcessCameraProvider.getInstance(ctx)
                    providerFuture.addListener({
                        val provider = providerFuture.get()
                        val preview = Preview.Builder().build()
                            .apply { setSurfaceProvider(previewView.surfaceProvider) }
                        val capture = ImageCapture.Builder().build()
                        runCatching {
                            provider.unbindAll()
                            provider.bindToLifecycle(lifecycleOwner, CameraSelector.DEFAULT_FRONT_CAMERA, preview, capture)
                        }
                        imageCapture = capture
                    }, ContextCompat.getMainExecutor(ctx))
                }
            }
        )

        DisposableEffect(Unit) {
            onDispose { runCatching { ProcessCameraProvider.getInstance(context).get().unbindAll() } }
        }

        IconButton(
            onClick = onCancel,
            modifier = Modifier.align(Alignment.TopStart).statusBarsPadding().padding(12.dp)
        ) { Icon(Icons.Default.Close, contentDescription = "Cancel", tint = Color.White) }

        if (isCapturing) {
            CircularProgressIndicator(color = Color.White, modifier = Modifier.align(Alignment.Center))
        } else {
            // A plain ring-on-disc shutter shape rather than an icon — Compose's bundled icon set
            // (material-icons-core) has no camera glyph, and pulling in material-icons-extended
            // for one icon isn't worth it in an app this deliberate about dependency weight.
            Box(
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .padding(24.dp)
                    .size(72.dp)
                    .background(Color.White, CircleShape)
                    .clickable(onClick = {
                        val capture = imageCapture ?: return@clickable
                        isCapturing = true
                        scope.launch {
                            val result = runCatching { takePicture(context, capture) }
                            isCapturing = false
                            result.onSuccess(onCaptured).onFailure {
                                Toast.makeText(context, "Couldn't take that photo — try again.", Toast.LENGTH_SHORT).show()
                            }
                        }
                    })
            )
        }

        Text(
            "Look straight at the camera, just you in frame",
            color = Color.White,
            modifier = Modifier.align(Alignment.TopCenter).statusBarsPadding().padding(12.dp)
        )
    }
}

private suspend fun takePicture(context: Context, imageCapture: ImageCapture): String {
    val file = File(File(context.cacheDir, "enroll_tmp").apply { mkdirs() }, "${UUID.randomUUID()}.jpg")
    val options = ImageCapture.OutputFileOptions.Builder(file).build()
    return suspendCancellableCoroutine { cont ->
        imageCapture.takePicture(
            options,
            ContextCompat.getMainExecutor(context),
            object : ImageCapture.OnImageSavedCallback {
                override fun onImageSaved(output: ImageCapture.OutputFileResults) {
                    cont.resume(Uri.fromFile(file).toString())
                }
                override fun onError(exception: ImageCaptureException) {
                    cont.resumeWithException(exception)
                }
            }
        )
    }
}
