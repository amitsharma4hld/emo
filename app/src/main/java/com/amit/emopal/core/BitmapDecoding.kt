package com.amit.emopal.core

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.net.Uri
import androidx.exifinterface.media.ExifInterface

/**
 * A camera (CameraX or any gallery app) writes rotation as an EXIF orientation tag rather than
 * physically rotating pixels — re-encoding every frame just to set upright pixels would be wasteful.
 * [BitmapFactory] alone ignores that tag, which is why a portrait photo decodes sideways without
 * this: it reads the tag back with [ExifInterface] and rotates/flips the decoded bitmap to match.
 * Shared by [com.amit.emopal.presentation.components.ScreenCardPanel] (showing EMO's own
 * captures back) and [com.amit.emopal.data.identity.FaceEmbedderImpl] (enrollment photos, which can
 * come from any camera app via the gallery picker and are far more likely to carry a real rotation).
 *
 * [maxDimension] downsamples during decode rather than after, via [BitmapFactory.Options.inSampleSize]
 * — a gallery photo can be 12MP+, and the face-embedding path only ever needs a face-sized crop out
 * of it, so decoding at full resolution just to immediately shrink it would be wasted memory on
 * exactly the kind of large image this path has to handle. `null` (the default) decodes at full size,
 * which is what a "show me that photo" preview of the app's own camera output actually wants.
 */
fun decodeUprightBitmap(context: Context, uri: Uri, maxDimension: Int? = null): Bitmap? {
    val orientation = context.contentResolver.openInputStream(uri)?.use { stream ->
        ExifInterface(stream).getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL)
    } ?: ExifInterface.ORIENTATION_NORMAL

    val sampleSize = maxDimension?.let { max ->
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        context.contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, bounds) }
        var sample = 1
        while (bounds.outWidth / (sample * 2) >= max && bounds.outHeight / (sample * 2) >= max) sample *= 2
        sample
    } ?: 1

    val bitmap = context.contentResolver.openInputStream(uri)?.use { stream ->
        BitmapFactory.decodeStream(stream, null, BitmapFactory.Options().apply { inSampleSize = sampleSize })
    } ?: return null

    val matrix = Matrix()
    when (orientation) {
        ExifInterface.ORIENTATION_ROTATE_90 -> matrix.postRotate(90f)
        ExifInterface.ORIENTATION_ROTATE_180 -> matrix.postRotate(180f)
        ExifInterface.ORIENTATION_ROTATE_270 -> matrix.postRotate(270f)
        ExifInterface.ORIENTATION_FLIP_HORIZONTAL -> matrix.postScale(-1f, 1f)
        ExifInterface.ORIENTATION_FLIP_VERTICAL -> matrix.postScale(1f, -1f)
        ExifInterface.ORIENTATION_TRANSPOSE -> {
            matrix.postRotate(90f)
            matrix.postScale(-1f, 1f)
        }
        ExifInterface.ORIENTATION_TRANSVERSE -> {
            matrix.postRotate(270f)
            matrix.postScale(-1f, 1f)
        }
        else -> return bitmap
    }
    return Bitmap.createBitmap(bitmap, 0, 0, bitmap.width, bitmap.height, matrix, true)
}
