package com.amit.emopal.presentation.components

import android.annotation.SuppressLint
import android.content.Intent
import android.graphics.Bitmap
import android.net.Uri
import android.util.Log
import android.view.ViewGroup
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.compose.foundation.Image
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import com.amit.emopal.core.decodeUprightBitmap
import com.amit.emopal.domain.model.NearbyPlaceResult
import com.amit.emopal.domain.model.ScreenCard
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * The floating card EMO puts up above its face — see [ScreenCard]. One card at a time: a new one
 * replaces the old, and the ✕ in the corner (or Back, or "close it") takes it down. Everything
 * here is display only; the decision to show a card at all was made in
 * [com.amit.emopal.domain.usecase.ExecuteCommandUseCase], parked-only.
 */
@Composable
fun ScreenCardPanel(
    card: ScreenCard,
    onClose: () -> Unit,
    onNavigate: (String) -> Unit,
    modifier: Modifier = Modifier
) {
    Surface(
        modifier = modifier,
        shape = RoundedCornerShape(24.dp),
        tonalElevation = 3.dp,
        shadowElevation = 12.dp
    ) {
        // Sized by what it shows: a video or photo card is as tall as the picture, not a fixed
        // window with empty space around it. Only the web page — which has no height of its own
        // — fills whatever room the caller allows (see HomeScreen's max height).
        Column(Modifier.fillMaxWidth()) {
            Row(
                modifier = Modifier.fillMaxWidth().padding(start = 16.dp, end = 4.dp, top = 4.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = card.title(),
                    style = MaterialTheme.typography.titleMedium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f)
                )
                IconButton(onClick = onClose) {
                    Icon(Icons.Default.Close, contentDescription = "Close")
                }
            }
            Box(if (card is ScreenCard.WebResults) Modifier.fillMaxSize() else Modifier.fillMaxWidth()) {
                when (card) {
                    is ScreenCard.Photo -> PhotoContent(card.uri)
                    is ScreenCard.Places -> PlacesContent(card.results)
                    is ScreenCard.Route -> RouteContent(card, onNavigate)
                    is ScreenCard.WebResults -> WebResultsContent(card)
                    is ScreenCard.Video -> VideoContent(card.videoId)
                }
            }
        }
    }
}

private fun ScreenCard.title(): String = when (this) {
    is ScreenCard.Photo -> "Photo"
    is ScreenCard.Places -> "${query.replaceFirstChar { it.uppercase() }} nearby · ${results.size}"
    is ScreenCard.Route -> destination.replaceFirstChar { it.uppercase() }
    is ScreenCard.WebResults -> query
    is ScreenCard.Video -> query
}

@Composable
private fun PhotoContent(uri: String) {
    val context = LocalContext.current
    var bitmap by remember(uri) { mutableStateOf<Bitmap?>(null) }
    var failed by remember(uri) { mutableStateOf(false) }
    LaunchedEffect(uri) {
        val decoded = withContext(Dispatchers.IO) {
            runCatching { decodeUprightBitmap(context, Uri.parse(uri), maxDimension = 1600) }.getOrNull()
        }
        if (decoded != null) bitmap = decoded else failed = true
    }
    Box(
        Modifier.fillMaxWidth().padding(start = 12.dp, end = 12.dp, bottom = 12.dp),
        contentAlignment = Alignment.Center
    ) {
        val loaded = bitmap
        when {
            // The photo's own shape, as large as fits — a portrait selfie gets a tall card, a
            // landscape shot a short one.
            loaded != null -> Image(
                bitmap = loaded.asImageBitmap(),
                contentDescription = "The photo EMO took",
                contentScale = ContentScale.Fit,
                modifier = Modifier
                    .aspectRatio(loaded.width.toFloat() / loaded.height)
                    .clip(RoundedCornerShape(16.dp))
            )
            failed -> Text(
                "Couldn't load that photo.",
                style = MaterialTheme.typography.bodyMedium,
                modifier = Modifier.padding(vertical = 24.dp)
            )
            else -> CircularProgressIndicator(Modifier.padding(vertical = 24.dp))
        }
    }
}

@Composable
private fun PlacesContent(results: List<NearbyPlaceResult>) {
    val context = LocalContext.current
    LazyColumn(contentPadding = PaddingValues(bottom = 12.dp)) {
        items(results) { place ->
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable(enabled = place.mapsUrl != null) {
                        place.mapsUrl?.let { context.openExternally(it) }
                    }
                    .padding(horizontal = 16.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                val thumbnail = Modifier.size(72.dp).clip(RoundedCornerShape(12.dp))
                if (place.photoUrl != null) {
                    RemoteImage(url = place.photoUrl, contentDescription = null, modifier = thumbnail)
                } else {
                    Box(thumbnail, contentAlignment = Alignment.Center) {
                        Text("📍", style = MaterialTheme.typography.headlineSmall)
                    }
                }
                Spacer(Modifier.width(12.dp))
                Column(Modifier.weight(1f)) {
                    Text(
                        place.name,
                        style = MaterialTheme.typography.bodyLarge,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Text(
                        place.summaryLine(),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    place.address?.let {
                        Text(
                            it,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
            }
            HorizontalDivider(Modifier.padding(start = 100.dp))
        }
    }
}

/** "★ 4.3 (1.2k) · 450 m · Open now" — whichever parts this place actually has. */
private fun NearbyPlaceResult.summaryLine(): String = listOfNotNull(
    rating?.let { r -> "★ ${"%.1f".format(r)}" + (ratingCount?.let { " (${it.compact()})" } ?: "") },
    distanceMeters.compactDistance(),
    openNow?.let { if (it) "Open now" else "Closed" }
).joinToString(" · ")

/** Straight-line, so rounded like the spoken version is — "450 m", "2.3 km". */
private fun Int.compactDistance(): String =
    if (this < 1_000) "${(this / 50).coerceAtLeast(1) * 50} m" else "${"%.1f".format(this / 1000.0)} km"

private fun Int.compact(): String = if (this >= 1000) "${"%.1f".format(this / 1000.0)}k" else toString()

@Composable
private fun RouteContent(card: ScreenCard.Route, onNavigate: (String) -> Unit) {
    val estimate = card.estimate
    Column(Modifier.fillMaxWidth().padding(horizontal = 12.dp)) {
        // Static Maps renders 640x360 — the map box is that same 16:9.
        val map = Modifier.fillMaxWidth().aspectRatio(16f / 9f).clip(RoundedCornerShape(16.dp))
        if (estimate.mapImageUrl != null) {
            RemoteImage(
                url = estimate.mapImageUrl,
                contentDescription = "Route to ${card.destination}",
                modifier = map
            )
        } else {
            Box(map, contentAlignment = Alignment.Center) {
                Text("No map for this one.", style = MaterialTheme.typography.bodyMedium)
            }
        }
        Row(
            modifier = Modifier.fillMaxWidth().padding(vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(Modifier.weight(1f)) {
                Text(
                    "${"%.0f".format(estimate.distanceKm)} km · ${spokenDuration(estimate.durationMinutes)}",
                    style = MaterialTheme.typography.titleLarge,
                    fontWeight = FontWeight.SemiBold
                )
                Text(
                    "by road, in current traffic",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            Button(onClick = { onNavigate(card.destination) }) { Text("Navigate") }
        }
    }
}

private fun spokenDuration(minutes: Int): String =
    if (minutes < 60) "$minutes min" else "${minutes / 60} h ${minutes % 60} min"

@Composable
private fun WebResultsContent(card: ScreenCard.WebResults) {
    val searchUrl = "https://www.google.com/search?q=${Uri.encode(card.query)}"
    // Google's results page first; a source chip swaps the page for that source.
    var url by remember(card) { mutableStateOf(searchUrl) }
    Column(Modifier.fillMaxSize()) {
        Text(
            card.answer,
            style = MaterialTheme.typography.bodyMedium,
            maxLines = 3,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(horizontal = 16.dp)
        )
        LazyRow(
            contentPadding = PaddingValues(horizontal = 12.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            item {
                FilterChip(selected = url == searchUrl, onClick = { url = searchUrl }, label = { Text("Google") })
            }
            items(card.sources) { source ->
                FilterChip(
                    selected = url == source.url,
                    onClick = { url = source.url },
                    label = { Text(source.title, maxLines = 1, overflow = TextOverflow.Ellipsis) }
                )
            }
        }
        Spacer(Modifier.height(4.dp))
        BrowserView(
            url = url,
            modifier = Modifier.fillMaxWidth().weight(1f).padding(start = 8.dp, end = 8.dp, bottom = 8.dp)
                .clip(RoundedCornerShape(16.dp))
        )
    }
}

@Composable
private fun VideoContent(videoId: String) {
    Box(Modifier.fillMaxWidth().padding(start = 12.dp, end = 12.dp, bottom = 12.dp)) {
        YouTubePlayerView(
            videoId = videoId,
            modifier = Modifier.fillMaxWidth().aspectRatio(16f / 9f).clip(RoundedCornerShape(16.dp))
        )
    }
}

/**
 * A plain in-card browser. Links stay inside it; anything that isn't http(s) — `intent:`,
 * `tel:`, an app deep link — is handed to the system instead of failing in the WebView.
 */
@SuppressLint("SetJavaScriptEnabled")
@Composable
private fun BrowserView(url: String, modifier: Modifier = Modifier) {
    val context = LocalContext.current
    val webView = remember {
        WebView(context).apply {
            layoutParams = FILL_PARENT
            settings.javaScriptEnabled = true
            settings.domStorageEnabled = true
            webViewClient = object : WebViewClient() {
                override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
                    val scheme = request.url.scheme
                    if (scheme == "http" || scheme == "https") return false
                    context.openExternally(request.url.toString())
                    return true
                }
            }
        }
    }
    DisposableEffect(webView) { onDispose { webView.destroy() } }
    LaunchedEffect(url) { if (webView.url != url) webView.loadUrl(url) }
    AndroidView(factory = { webView }, modifier = modifier)
}

/**
 * YouTube's IFrame embed, inside a WebView. Loaded from an https base URL rather than a bare
 * `loadData`: an embed with no referring origin is refused by YouTube ("Error 153"). Destroyed
 * with the card, which is what stops the audio — closing the card must silence it.
 */
@SuppressLint("SetJavaScriptEnabled")
@Composable
private fun YouTubePlayerView(videoId: String, modifier: Modifier = Modifier) {
    val context = LocalContext.current
    val webView = remember {
        WebView(context).apply {
            settings.javaScriptEnabled = true
            settings.domStorageEnabled = true
            layoutParams = FILL_PARENT
            settings.mediaPlaybackRequiresUserGesture = false
            setBackgroundColor(android.graphics.Color.BLACK)
            webViewClient = object : WebViewClient() {
                // A tap on the YouTube logo or a suggested video would otherwise navigate the
                // tiny player away from the embed — open those in the YouTube app instead.
                override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
                    context.openExternally(request.url.toString())
                    return true
                }
            }
        }
    }
    DisposableEffect(webView) { onDispose { webView.destroy() } }
    LaunchedEffect(videoId) {
        webView.loadDataWithBaseURL(EMBED_BASE_URL, embedHtml(videoId), "text/html", "utf-8", null)
    }
    AndroidView(factory = { webView }, modifier = modifier)
}

private const val EMBED_BASE_URL = "https://emopal.app/"

/**
 * For both WebViews here. [AndroidView] otherwise leaves a view WRAP_CONTENT, and a WRAP_CONTENT
 * WebView sizes itself to its page — telling the page its viewport is 0px tall. `height:100%`
 * and `100vh` then resolve to 0: the YouTube player played audio into a 0px-tall iframe, a
 * black box (on-device 2026-10-19, measured over DevTools).
 */
private val FILL_PARENT = ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)


private fun embedHtml(videoId: String): String = """
    <!doctype html>
    <html><head><meta name="viewport" content="width=device-width, initial-scale=1">
    <style>html,body{margin:0;height:100%;background:#000}iframe{border:0;width:100%;height:100%}</style>
    </head><body>
    <iframe src="https://www.youtube.com/embed/$videoId?autoplay=1&playsinline=1&rel=0&modestbranding=1"
      allow="autoplay; encrypted-media; picture-in-picture" referrerpolicy="strict-origin-when-cross-origin"
      allowfullscreen></iframe>
    </body></html>
""".trimIndent()

private fun android.content.Context.openExternally(url: String) {
    runCatching {
        startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    }.onFailure { Log.w("ScreenCardPanel", "nothing to open $url with: ${it.message}") }
}
