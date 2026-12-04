package com.amit.emopal.presentation.components

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.Log
import android.util.LruCache
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request

/**
 * A network image for [ScreenCardPanel] — place photos and the route map. Deliberately not an
 * image-loading library: a card shows a handful of small images once, so a plain OkHttp fetch
 * and a small in-memory cache cover it. While loading, or on failure, it's a quiet placeholder
 * block — a missing thumbnail is never worth an error message.
 */
@Composable
fun RemoteImage(
    url: String,
    contentDescription: String?,
    modifier: Modifier = Modifier,
    contentScale: ContentScale = ContentScale.Crop
) {
    var bitmap by remember(url) { mutableStateOf(RemoteImages.cached(url)) }
    LaunchedEffect(url) {
        if (bitmap == null) bitmap = RemoteImages.load(url)
    }
    val loaded = bitmap
    if (loaded != null) {
        Image(
            bitmap = loaded.asImageBitmap(),
            contentDescription = contentDescription,
            contentScale = contentScale,
            modifier = modifier
        )
    } else {
        Box(modifier.background(MaterialTheme.colorScheme.surfaceVariant))
    }
}

private object RemoteImages {
    private const val TAG = "RemoteImages"

    private val client = OkHttpClient.Builder()
        .connectTimeout(5, TimeUnit.SECONDS)
        .readTimeout(10, TimeUnit.SECONDS)
        .build()

    /** Sized in bytes — a route map at scale=2 is the largest thing here, well under 2 MB. */
    private val cache = object : LruCache<String, Bitmap>(16 * 1024 * 1024) {
        override fun sizeOf(key: String, value: Bitmap): Int = value.byteCount
    }

    fun cached(url: String): Bitmap? = cache.get(url)

    suspend fun load(url: String): Bitmap? = withContext(Dispatchers.IO) {
        runCatching {
            client.newCall(Request.Builder().url(url).build()).execute().use { response ->
                if (!response.isSuccessful) {
                    // The URL carries an API key — log the status, never the URL.
                    Log.w(TAG, "image fetch -> HTTP ${response.code}")
                    return@use null
                }
                response.body?.byteStream()?.use(BitmapFactory::decodeStream)
            }
        }.onFailure { Log.w(TAG, "image fetch failed: ${it.message}") }
            .getOrNull()
            ?.also { cache.put(url, it) }
    }
}
