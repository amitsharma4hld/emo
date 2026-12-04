package com.amit.emopal.data.local

import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * Room stores `ByteArray` as a BLOB natively, so a face embedding's `FloatArray` just needs a flat
 * byte encoding to live in [CabinMemberEmbeddingEntity.vector] — no `@TypeConverter` required.
 */
fun FloatArray.toByteArray(): ByteArray =
    ByteBuffer.allocate(size * Float.SIZE_BYTES).order(ByteOrder.LITTLE_ENDIAN).also { buffer ->
        forEach { buffer.putFloat(it) }
    }.array()

fun ByteArray.toFloatArray(): FloatArray {
    val buffer = ByteBuffer.wrap(this).order(ByteOrder.LITTLE_ENDIAN)
    return FloatArray(size / Float.SIZE_BYTES) { buffer.float }
}
