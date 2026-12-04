package com.amit.emopal.data.identity

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Rect
import androidx.core.graphics.scale
import com.google.mediapipe.framework.image.BitmapImageBuilder
import com.google.mediapipe.framework.image.MPImage
import com.google.mediapipe.tasks.core.BaseOptions
import com.google.mediapipe.tasks.vision.core.RunningMode
import com.google.mediapipe.tasks.vision.facelandmarker.FaceLandmarker
import dagger.hilt.android.qualifiers.ApplicationContext
import java.nio.ByteBuffer
import java.nio.ByteOrder
import javax.inject.Inject
import javax.inject.Singleton
import org.tensorflow.lite.Interpreter

/**
 * One MediaPipe [FaceLandmarker] (reused — see [com.amit.emopal.data.perception.MediaPipeCabinPerception]
 * for why a second detection model isn't worth bundling) plus one raw TFLite [Interpreter] for
 * `face_embedder.tflite`. Both are expensive to load (file I/O, native delegate setup), so this is
 * a singleton shared by every enrollment and every live-match attempt rather than one per call.
 *
 * ### Why a raw [Interpreter] and not MediaPipe's own `ImageEmbedder` task
 *
 * `ImageEmbedder` refuses to load a model with no TFLite Model Metadata attached, and
 * `face_embedder.tflite` (MobileFaceNet — see `assets/face_embedder.NOTICE.md` for provenance)
 * carries none. The raw interpreter only needs the tensor shapes, which are fixed and known:
 * `[1,112,112,3]` float32 in, `[1,192]` float32 out, normalised `(pixel - 128) / 128` per channel —
 * the same preprocessing this exact model is conventionally used with elsewhere.
 */
@Singleton
class FaceEmbeddingEngine @Inject constructor(@ApplicationContext context: Context) {

    private val landmarker: FaceLandmarker by lazy {
        FaceLandmarker.createFromOptions(
            context,
            FaceLandmarker.FaceLandmarkerOptions.builder()
                .setBaseOptions(BaseOptions.builder().setModelAssetPath(LANDMARKER_ASSET).build())
                .setRunningMode(RunningMode.IMAGE)
                .setNumFaces(MAX_FACES_TO_DISTINGUISH)
                .build()
        )
    }

    private val interpreter: Interpreter by lazy {
        Interpreter(loadModelFile(context, EMBEDDER_ASSET))
    }

    /** Null means "run the one-shot landmarker and tell me what it found" — used by both the
     *  enrollment path (which needs the face count to reject bad samples) and the live-match path
     *  (which already knows a face is there, it just needs the vector). */
    data class DetectedFace(val crop: Bitmap, val faceCount: Int)

    /** Finds faces in [bitmap] via the one-shot landmarker and crops the single largest one with a
     *  margin. [DetectedFace.faceCount] lets the caller decide what "not exactly one face" means
     *  for its own use case. Returns `null` only when zero faces are found. */
    fun detectAndCrop(bitmap: Bitmap): DetectedFace? {
        val result = landmarker.detect(BitmapImageBuilder(bitmap).build())
        val allLandmarks = result.faceLandmarks()
        if (allLandmarks.isEmpty()) return null
        val largest = allLandmarks.maxBy { landmarks ->
            val xs = landmarks.map { it.x() }
            val ys = landmarks.map { it.y() }
            (xs.max() - xs.min()) * (ys.max() - ys.min())
        }
        val crop = cropWithMargin(bitmap, largest.map { it.x() to it.y() })
        return DetectedFace(crop, allLandmarks.size)
    }

    /** [bitmap] must already be a cropped, roughly-square face — see [detectAndCrop]. */
    fun embed(bitmap: Bitmap): FloatArray {
        val resized = bitmap.scale(MODEL_INPUT_SIZE, MODEL_INPUT_SIZE)
        val input = ByteBuffer
            .allocateDirect(MODEL_INPUT_SIZE * MODEL_INPUT_SIZE * 3 * Float.SIZE_BYTES)
            .order(ByteOrder.nativeOrder())
        for (y in 0 until MODEL_INPUT_SIZE) {
            for (x in 0 until MODEL_INPUT_SIZE) {
                val pixel = resized.getPixel(x, y)
                input.putFloat((((pixel shr 16) and 0xFF) - 128f) / 128f) // R
                input.putFloat((((pixel shr 8) and 0xFF) - 128f) / 128f) // G
                input.putFloat(((pixel and 0xFF) - 128f) / 128f) // B
            }
        }
        input.rewind()
        val output = Array(1) { FloatArray(EMBEDDING_SIZE) }
        interpreter.run(input, output)
        return output[0]
    }

    private fun cropWithMargin(bitmap: Bitmap, normalizedPoints: List<Pair<Float, Float>>): Bitmap {
        val minX = normalizedPoints.minOf { it.first }
        val maxX = normalizedPoints.maxOf { it.first }
        val minY = normalizedPoints.minOf { it.second }
        val maxY = normalizedPoints.maxOf { it.second }
        val marginX = (maxX - minX) * FACE_CROP_MARGIN
        val marginY = (maxY - minY) * FACE_CROP_MARGIN
        val rect = Rect(
            ((minX - marginX) * bitmap.width).toInt().coerceIn(0, bitmap.width),
            ((minY - marginY) * bitmap.height).toInt().coerceIn(0, bitmap.height),
            ((maxX + marginX) * bitmap.width).toInt().coerceIn(0, bitmap.width),
            ((maxY + marginY) * bitmap.height).toInt().coerceIn(0, bitmap.height)
        )
        return Bitmap.createBitmap(
            bitmap, rect.left, rect.top,
            (rect.right - rect.left).coerceAtLeast(1), (rect.bottom - rect.top).coerceAtLeast(1)
        )
    }

    private companion object {
        const val LANDMARKER_ASSET = "face_landmarker.task"
        const val EMBEDDER_ASSET = "face_embedder.tflite"
        const val MAX_FACES_TO_DISTINGUISH = 2
        const val MODEL_INPUT_SIZE = 112
        const val EMBEDDING_SIZE = 192
        const val FACE_CROP_MARGIN = 0.4f
    }
}

/** [Interpreter]'s `MappedByteBuffer` constructor needs the asset's exact byte range inside the
 *  APK — `AssetManager.openFd` is the standard way to get that without extracting the file. */
private fun loadModelFile(context: Context, assetName: String): java.nio.MappedByteBuffer =
    context.assets.openFd(assetName).use { fd ->
        java.io.FileInputStream(fd.fileDescriptor).channel.use { channel ->
            channel.map(java.nio.channels.FileChannel.MapMode.READ_ONLY, fd.startOffset, fd.declaredLength)
        }
    }
