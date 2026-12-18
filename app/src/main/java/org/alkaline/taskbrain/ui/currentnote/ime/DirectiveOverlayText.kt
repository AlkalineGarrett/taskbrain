package org.alkaline.taskbrain.ui.currentnote.ime

import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.text.BasicText
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.unit.dp
import org.alkaline.taskbrain.dsl.directives.DirectiveDisplayRange
import org.alkaline.taskbrain.dsl.directives.DisplayTextResult
import org.alkaline.taskbrain.dsl.directives.mapDisplayToSourceOffset
import org.alkaline.taskbrain.dsl.directives.mapSourceToDisplayOffset
import org.alkaline.taskbrain.ui.currentnote.util.LinkDetection
import org.alkaline.taskbrain.ui.currentnote.util.SymbolOverlay
import org.alkaline.taskbrain.ui.currentnote.util.drawSymbolOverlays
import org.alkaline.taskbrain.ui.currentnote.util.hasVisibleBadges
import org.alkaline.taskbrain.ui.currentnote.util.openUrlInBrowser

private val DirectiveErrorColor = Color(0xFFF44336)
private val DirectiveWarningColor = Color(0xFFFF9800)
private val DirectiveSuccessColor = Color(0xFF4CAF50)
private val DirectiveLinkColor = Color(0xFF1976D2)

private object DirectiveBoxStyle {
    val strokeWidth = 1.dp
    val dashLength = 4.dp
    val gapLength = 2.dp
    val cornerRadius = 3.dp
    val padding = 2.dp
}

/**
 * The dashed box around a directive whose text occupies [bounds] (a character bounding box, which
 * in Compose spans the whole line). Padded horizontally; vertically it stays inside the line,
 * inset by half the stroke so the whole dash is visible.
 */
internal fun directiveBoxRect(bounds: androidx.compose.ui.geometry.Rect, padding: Float, strokeWidth: Float) =
    androidx.compose.ui.geometry.Rect(
        bounds.left - padding, bounds.top + strokeWidth / 2, bounds.right + padding, bounds.bottom - strokeWidth / 2,
    )

private val EmptyDirectiveTapWidth = 16.dp
// Match the View directive's gear (Material Settings) sizing so all
// gear affordances look the same across directive types.
private val DirectiveLinkGearWidth = ViewEditButtonSize

/**
 * Pre-computed geometry for a single directive's overlay box. Built once per
 * (displayResult, textLayoutResult) pair so the draw pass and the tap-target
 * pass don't both call into `getPathForRange` / `getCursorRect`.
 */
private sealed class DirectiveBoxGeometry {
    abstract val range: DirectiveDisplayRange

    data class NonEmpty(
        override val range: DirectiveDisplayRange,
        val bounds: Rect,
    ) : DirectiveBoxGeometry()

    data class EmptyPlaceholder(
        override val range: DirectiveDisplayRange,
        val cursorRect: Rect,
    ) : DirectiveBoxGeometry()
}

private fun computeDirectiveBoxes(
    displayResult: DisplayTextResult,
    layout: TextLayoutResult,
): List<DirectiveBoxGeometry> {
    val textLength = displayResult.displayText.length
    return displayResult.directiveDisplayRanges.mapNotNull { range ->
        if (range.isAlarm) return@mapNotNull null
        val start = range.displayRange.first.coerceIn(0, textLength)
        val end = (range.displayRange.last + 1).coerceIn(0, textLength)
        when {
            start < end -> DirectiveBoxGeometry.NonEmpty(
                range,
                layout.getPathForRange(start, end).getBounds(),
            )
            range.displayText.isEmpty() -> {
                val cursorRect = try {
                    layout.getCursorRect(start)
                } catch (_: Exception) {
                    Rect(0f, 0f, 2f, layout.size.height.toFloat())
                }
                DirectiveBoxGeometry.EmptyPlaceholder(range, cursorRect)
            }
            else -> null
        }
    }
}

private fun DirectiveDisplayRange.boxColor(): Color = when {
    hasError -> DirectiveErrorColor
    hasWarning -> DirectiveWarningColor
    isLink -> DirectiveLinkColor
    else -> DirectiveSuccessColor
}

/**
 * Renders display text with directive boxes as overlays.
 * Uses a single BasicText for correct cursor positioning.
 */
@Composable
internal fun DirectiveOverlayText(
    displayResult: DisplayTextResult,
    content: String,
    lineIndex: Int,
    textStyle: TextStyle,
    isFocused: Boolean,
    hasExternalSelection: Boolean,
    displayCursor: Int,
    cursorInDirective: Boolean,
    cursorAlpha: Float,
    /** Display-space offset of the move-drag drop cursor when this line is the drop
     *  destination, else null. Pre-mapped source→display by the caller (the directive
     *  layout is over the chip-display text, so a source offset wouldn't line up). */
    dropDisplayCursor: Int?,
    onDirectiveTap: ((directiveKey: String, sourceText: String) -> Unit)?,
    onLinkTap: ((noteId: String) -> Unit)? = null,
    onTextLayout: (TextLayoutResult) -> Unit,
    onTapAtSourcePosition: (sourcePosition: Int, tapOffset: Offset) -> Unit,
    onSymbolTap: ((lineIndex: Int, charOffsetInLine: Int) -> Unit)? = null,
    symbolOverlays: List<SymbolOverlay> = emptyList()
) {
    var textLayoutResult: TextLayoutResult? by remember { mutableStateOf(null) }
    val hasOverlays = symbolOverlays.hasVisibleBadges()
    val overlayTextMeasurer = if (hasOverlays) rememberTextMeasurer() else null
    val context = LocalContext.current

    // http(s) URLs in the free text of this directive line, in DISPLAY offsets.
    // Excludes any URL that falls inside a directive's own display range — that
    // text belongs to the directive, not the surrounding prose.
    val urlSpans = remember(displayResult) {
        LinkDetection.findUrls(displayResult.displayText).filterNot { span ->
            displayResult.directiveDisplayRanges.any { d ->
                span.start <= d.displayRange.last && d.displayRange.first < span.end
            }
        }
    }

    // Layout-keyed snapshot consumed by both the draw pass and the tap-target
    // composables. Recomputes only when the layout (or directive set) changes.
    val validLayout = textLayoutResult?.takeIf {
        it.layoutInput.text.length == displayResult.displayText.length
    }
    val directiveBoxes = remember(displayResult, validLayout) {
        if (validLayout == null) emptyList() else computeDirectiveBoxes(displayResult, validLayout)
    }

    // Apply blue + underline span styling to every link directive's rendered
    // label so the link reads as a hyperlink rather than only being marked by
    // the dashed box (which is the generic directive indicator).
    val annotatedDisplayText: AnnotatedString = remember(displayResult, urlSpans, isFocused) {
        val text = displayResult.displayText
        val linkRanges = displayResult.directiveDisplayRanges.filter { it.isLink }
        // Bare URLs are styled as links only while the line is NOT focused — matching
        // when a tap actually opens them (a focused line places the cursor instead).
        // Directive link chips keep their styling regardless (they're always tappable).
        val showUrlLinks = !isFocused && urlSpans.isNotEmpty()
        if (linkRanges.isEmpty() && !showUrlLinks) AnnotatedString(text)
        else buildAnnotatedString {
            append(text)
            val linkStyle = SpanStyle(
                color = DirectiveLinkColor,
                textDecoration = TextDecoration.Underline,
            )
            for (range in linkRanges) {
                val start = range.displayRange.first.coerceIn(0, text.length)
                val end = (range.displayRange.last + 1).coerceIn(start, text.length)
                if (start < end) addStyle(linkStyle, start, end)
            }
            if (showUrlLinks) {
                for (s in urlSpans) {
                    val start = s.start.coerceIn(0, text.length)
                    val end = s.end.coerceIn(start, text.length)
                    if (start < end) addStyle(linkStyle, start, end)
                }
            }
        }
    }

    Box(modifier = Modifier.fillMaxWidth()) {
        BasicText(
            text = annotatedDisplayText,
            style = textStyle,
            onTextLayout = { layout ->
                textLayoutResult = layout
                onTextLayout(layout)
            },
            modifier = Modifier
                .fillMaxWidth()
                .pointerInput(displayResult, urlSpans, isFocused, onSymbolTap, onTapAtSourcePosition) {
                    detectTapGestures { offset ->
                        val layout = textLayoutResult ?: return@detectTapGestures
                        val displayPosition = layout.getOffsetForPosition(offset)
                        val sourcePosition = mapDisplayToSourceOffset(displayPosition, displayResult)

                        // Use display position to find a candidate alarm range, then verify
                        // against the actual bounding box. getOffsetForPosition clamps to
                        // text length, so taps in empty space to the right of the alarm
                        // emoji would otherwise resolve to it.
                        val alarmDirective = displayResult.directiveDisplayRanges.find {
                            it.isAlarm && displayPosition >= it.displayRange.first
                                && displayPosition <= it.displayRange.last + 1
                        }
                        if (alarmDirective != null && onSymbolTap != null) {
                            val alarmDisplayIdx = alarmDirective.displayRange.first
                            val alarmBounds = try {
                                if (alarmDisplayIdx < layout.layoutInput.text.length)
                                    layout.getBoundingBox(alarmDisplayIdx)
                                else null
                            } catch (_: Exception) { null }
                            val tapHitsAlarm = alarmBounds != null &&
                                offset.x >= alarmBounds.left &&
                                offset.x <= alarmBounds.right
                            if (tapHitsAlarm) {
                                onSymbolTap(lineIndex, alarmDirective.sourceRange.first)
                                return@detectTapGestures
                            }
                        }

                        val symbolIndex = findTappedSymbol(
                            content, sourcePosition,
                            getBoundingBox = { sourceIdx ->
                                val dispIdx = mapSourceToDisplayOffset(sourceIdx, displayResult)
                                if (dispIdx < layout.layoutInput.text.length) layout.getBoundingBox(dispIdx)
                                else Rect.Zero
                            },
                            tapX = offset.x
                        )
                        if (symbolIndex != null && onSymbolTap != null) {
                            onSymbolTap(lineIndex, symbolIndex)
                            return@detectTapGestures
                        }
                        // Open a bare URL only while the line isn't being edited;
                        // a focused line places the cursor instead.
                        if (!isFocused && urlSpans.isNotEmpty()) {
                            val url = LinkDetection.urlAt(urlSpans, displayPosition)
                            if (url != null) {
                                openUrlInBrowser(context, url)
                                return@detectTapGestures
                            }
                        }
                        onTapAtSourcePosition(sourcePosition, offset)
                    }
                }
                .drawWithContent {
                    drawContent()
                    val layout = validLayout ?: return@drawWithContent

                    if (isFocused && !hasExternalSelection && !cursorInDirective) {
                        val cursorPos = displayCursor.coerceIn(0, displayResult.displayText.length)
                        val cursorRect = try {
                            layout.getCursorRect(cursorPos)
                        } catch (_: Exception) {
                            Rect(0f, 0f, CursorWidth.toPx(), layout.size.height.toFloat())
                        }
                        drawLine(
                            color = CursorColor.copy(alpha = cursorAlpha),
                            start = Offset(cursorRect.left, cursorRect.top),
                            end = Offset(cursorRect.left, cursorRect.bottom),
                            strokeWidth = CursorWidth.toPx()
                        )
                    }

                    val padding = DirectiveBoxStyle.padding.toPx()
                    val strokeWidth = DirectiveBoxStyle.strokeWidth.toPx()
                    val cornerRadius = DirectiveBoxStyle.cornerRadius.toPx()
                    val dashLength = DirectiveBoxStyle.dashLength.toPx()
                    val gapLength = DirectiveBoxStyle.gapLength.toPx()
                    for (box in directiveBoxes) {
                        val boxColor = box.range.boxColor()
                        when (box) {
                            is DirectiveBoxGeometry.NonEmpty -> {
                                val rect = directiveBoxRect(box.bounds, padding, strokeWidth)
                                drawRoundRect(
                                    color = boxColor,
                                    topLeft = rect.topLeft,
                                    size = rect.size,
                                    cornerRadius = CornerRadius(cornerRadius),
                                    style = Stroke(
                                        width = strokeWidth,
                                        pathEffect = PathEffect.dashPathEffect(
                                            floatArrayOf(dashLength, gapLength)
                                        )
                                    )
                                )
                            }
                            is DirectiveBoxGeometry.EmptyPlaceholder -> {
                                val r = box.cursorRect
                                drawLine(
                                    color = boxColor,
                                    start = Offset(r.left, r.top + padding),
                                    end = Offset(r.left, r.bottom - padding),
                                    strokeWidth = strokeWidth * 1.5f,
                                    pathEffect = PathEffect.dashPathEffect(
                                        floatArrayOf(dashLength * 0.75f, gapLength)
                                    )
                                )
                            }
                        }
                    }
                }
                // Move-drag drop cursor, in display space (same modifier the plain-line
                // path uses). Draws even when the line is unfocused — the drag originates
                // on another line. getCursorRect handles empty display text.
                .drawDropCursor(
                    shouldDraw = dropDisplayCursor != null,
                    cursorPosition = dropDisplayCursor ?: 0,
                    textLength = displayResult.displayText.length,
                    textLayoutResultProvider = { textLayoutResult },
                )
                .then(
                    if (hasOverlays && overlayTextMeasurer != null) {
                        Modifier.drawSymbolOverlays(
                            content = displayResult.displayText,
                            textLayoutResult = textLayoutResult,
                            overlays = symbolOverlays,
                            textMeasurer = overlayTextMeasurer
                        )
                    } else {
                        Modifier
                    }
                )
        )

        // Invisible tap targets — alarm ranges are handled by the BasicText pointerInput above.
        Box(modifier = Modifier.matchParentSize()) {
            if (directiveBoxes.isEmpty()) return@Box
            val density = LocalDensity.current
            val padding = DirectiveBoxStyle.padding
            for (box in directiveBoxes) {
                when (box) {
                    is DirectiveBoxGeometry.NonEmpty -> {
                        val b = box.bounds
                        val isLinkBox = box.range.isLink && box.range.linkBranchId != null && onLinkTap != null
                        val tapHandler: () -> Unit = {
                            if (isLinkBox) {
                                onLinkTap!!.invoke(box.range.linkBranchId!!)
                            } else {
                                onDirectiveTap?.invoke(box.range.key, box.range.sourceText)
                            }
                        }
                        Box(
                            modifier = Modifier
                                .offset(
                                    x = with(density) { (b.left - padding.toPx()).toDp() },
                                    y = with(density) { (b.top - padding.toPx()).toDp() }
                                )
                                .size(
                                    width = with(density) { (b.width + padding.toPx() * 2).toDp() },
                                    height = with(density) { (b.height + padding.toPx() * 2).toDp() }
                                )
                                .clickable(onClick = tapHandler)
                        )
                        // For link directives, render a small gear icon
                        // immediately to the right of the bounding box. Tap
                        // opens the directive's source for editing — the
                        // primary click on the chip itself navigates.
                        if (isLinkBox) {
                            Box(
                                modifier = Modifier
                                    .offset(
                                        x = with(density) { (b.right + padding.toPx()).toDp() },
                                        y = with(density) { (b.top - padding.toPx()).toDp() }
                                    )
                                    .size(
                                        width = DirectiveLinkGearWidth,
                                        height = with(density) {
                                            (b.height + padding.toPx() * 2).toDp()
                                        }
                                    )
                                    .clickable {
                                        onDirectiveTap?.invoke(box.range.key, box.range.sourceText)
                                    },
                                contentAlignment = Alignment.Center,
                            ) {
                                Icon(
                                    imageVector = Icons.Default.Edit,
                                    contentDescription = "Edit link directive",
                                    tint = DirectiveLinkColor,
                                    modifier = Modifier.size(ViewEditIconSize),
                                )
                            }
                        }
                    }
                    is DirectiveBoxGeometry.EmptyPlaceholder -> {
                        val r = box.cursorRect
                        Box(
                            modifier = Modifier
                                .offset(
                                    x = with(density) { (r.left - EmptyDirectiveTapWidth.toPx() / 2).toDp() },
                                    y = with(density) { r.top.toDp() }
                                )
                                .size(
                                    width = EmptyDirectiveTapWidth,
                                    height = with(density) { (r.bottom - r.top).toDp() }
                                )
                                .clickable {
                                    onDirectiveTap?.invoke(box.range.key, box.range.sourceText)
                                }
                        )
                    }
                }
            }
        }
    }
}
