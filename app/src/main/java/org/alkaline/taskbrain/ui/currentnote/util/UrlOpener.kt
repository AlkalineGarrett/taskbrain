package org.alkaline.taskbrain.ui.currentnote.util

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.util.Log
import android.widget.Toast
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.style.TextDecoration

/** Link color — matches DirectiveOverlayText's DirectiveLinkColor and web's --color-link. */
val LinkColor = Color(0xFF1976D2)

private val LinkSpanStyle = SpanStyle(color = LinkColor, textDecoration = TextDecoration.Underline)

/**
 * Builds an [AnnotatedString] from [text] with each URL span underlined/colored
 * as a link. [spans] are offsets into [text] (the rendered display text). Returns
 * a plain [AnnotatedString] when there are no links.
 */
fun buildLinkedText(text: String, spans: List<UrlSpan>): AnnotatedString {
    if (spans.isEmpty()) return AnnotatedString(text)
    return buildAnnotatedString {
        append(text)
        for (s in spans) {
            val start = s.start.coerceIn(0, text.length)
            val end = s.end.coerceIn(start, text.length)
            if (start < end) addStyle(LinkSpanStyle, start, end)
        }
    }
}

/**
 * Opens [url] in the user's default browser via an ACTION_VIEW intent. Surfaces a
 * toast if no app can handle it rather than failing silently (alpha-stage stance).
 */
fun openUrlInBrowser(context: Context, url: String) {
    val intent = Intent(Intent.ACTION_VIEW, Uri.parse(url)).apply {
        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    }
    try {
        context.startActivity(intent)
    } catch (e: ActivityNotFoundException) {
        Log.w("UrlOpener", "No app available to open $url", e)
        Toast.makeText(context, "No app found to open link", Toast.LENGTH_SHORT).show()
    }
}
