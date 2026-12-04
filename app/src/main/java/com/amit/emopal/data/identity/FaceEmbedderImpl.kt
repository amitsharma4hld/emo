package com.amit.emopal.data.identity

import android.content.Context
import android.graphics.Bitmap
import android.net.Uri
import android.util.Log
import com.amit.emopal.core.DispatcherProvider
import com.amit.emopal.core.decodeUprightBitmap
import com.amit.emopal.domain.identity.FaceEmbedding
import com.amit.emopal.domain.ports.FaceEmbedder
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.File
import java.io.FileOutputStream
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.withContext

/**
 * Turns one enrollment photo into one embedding. The photo itself is never kept — only the crop
 * written here (for [FaceEmbedder.Outcome.Success.croppedImagePath], a throwaway temp file the
 * caller decides whether to promote to a member's permanent thumbnail) and the embedding vector
 * persist past this call. See [FaceEmbeddingEngine] for why detection and embedding are two
 * separate models, and `assets/face_embedder.NOTICE.md` for what `face_embedder.tflite` actually is.
 */
@Singleton
class FaceEmbedderImpl @Inject constructor(
    @ApplicationContext private val context: Context,
    private val engine: FaceEmbeddingEngine,
    private val dispatchers: DispatcherProvider
) : FaceEmbedder {

    override suspend fun embed(imageUri: String): FaceEmbedder.Outcome = withContext(dispatchers.default) {
        val bitmap = decodeUprightBitmap(context, Uri.parse(imageUri), maxDimension = DECODE_MAX_DIMENSION)
            ?: return@withContext FaceEmbedder.Outcome.NoFaceDetected

        val detected = engine.detectAndCrop(bitmap) ?: return@withContext FaceEmbedder.Outcome.NoFaceDetected
        if (detected.faceCount > 1) return@withContext FaceEmbedder.Outcome.MultipleFacesDetected

        val vector = engine.embed(detected.crop)
        val cropPath = runCatching { writeTempCrop(detected.crop) }.getOrElse { error ->
            Log.w(TAG, "Failed to persist enrollment crop", error)
            return@withContext FaceEmbedder.Outcome.NoFaceDetected
        }
        FaceEmbedder.Outcome.Success(FaceEmbedding(vector), cropPath)
    }

    /** Written under the app's own cache dir, not `filesDir` — this is a throwaway intermediate
     *  (the caller either promotes it to a member's thumbnail, by copying it, or it's just left for
     *  the OS to reclaim from cache), not the member's permanent photo. See
     *  [com.amit.emopal.domain.ports.CabinMemberRepository] for that promotion step. */
    private fun writeTempCrop(bitmap: Bitmap): String {
        val dir = File(context.cacheDir, "face_crops").apply { mkdirs() }
        val file = File(dir, "${UUID.randomUUID()}.jpg")
        FileOutputStream(file).use { out -> bitmap.compress(Bitmap.CompressFormat.JPEG, 90, out) }
        return file.absolutePath
    }

    private companion object {
        const val TAG = "FaceEmbedderImpl"
        const val DECODE_MAX_DIMENSION = 1024
    }
}
