package app.blinkengraphs.ui

import android.annotation.SuppressLint
import android.graphics.Color
import android.util.Base64
import android.webkit.WebView
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.key
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView

/**
 * A domain's brand logo. White is behind it because a logo should bring its own background, and most inboxes are white.
 * Android has no public API that draws an SVG file, so a WebView does. As an `<img>` it can't run scripts or load anything
 * (https://www.w3.org/TR/SVG2/conform.html#secure-static-mode); the policy and the settings say so again.
 */
// Seen and never pressed: its description is the Compose node's.
@SuppressLint("ClickableViewAccessibility")
@Composable
fun LogoPicture(svg: ByteArray, modifier: Modifier = Modifier) = key(svg) {
    AndroidView(
        { context ->
            WebView(context).apply {
                settings.apply { javaScriptEnabled = false; blockNetworkLoads = true; allowContentAccess = false; allowFileAccess = false }
                setBackgroundColor(Color.WHITE)
                isVerticalScrollBarEnabled = false
                isHorizontalScrollBarEnabled = false
                // Nothing in it answers a touch.
                setOnTouchListener { _, _ -> true }
                loadDataWithBaseURL(null, page(svg), "text/html", "utf-8", null)
            }
        },
        modifier.size(88.dp).clip(RoundedCornerShape(12.dp)).background(androidx.compose.ui.graphics.Color.White).clearAndSetSemantics { contentDescription = "The logo" },
        onRelease = WebView::destroy,
    )
}

private fun page(svg: ByteArray) = """
<!doctype html><meta name="viewport" content="width=device-width">
<meta http-equiv="Content-Security-Policy" content="default-src 'none'; img-src data:; style-src 'unsafe-inline'">
<style>html,body{margin:0;height:100%}img{display:block;width:100%;height:100%;object-fit:contain}</style>
<img alt="" src="data:image/svg+xml;base64,${Base64.encodeToString(svg, Base64.NO_WRAP)}">
""".trimIndent()
