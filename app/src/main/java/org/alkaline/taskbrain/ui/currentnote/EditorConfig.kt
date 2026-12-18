package org.alkaline.taskbrain.ui.currentnote

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/**
 * Centralized configuration for the editor components.
 * Consolidates all styling constants used across the currentnote package.
 */
object EditorConfig {
    // ============================================
    // Typography
    // ============================================

    /** Default font size for editor text */
    val FontSize = 16.sp

    /**
     * Fixed line height for every editor row (web: 1.5rem line-height). Without it each row's
     * height follows the fonts it renders — a checkbox glyph's fallback font made task lines
     * taller than plain lines and band summaries, so toggling a band shifted the rows below.
     */
    val LineHeight = 24.sp
    val LineHeightStyle = androidx.compose.ui.text.style.LineHeightStyle(
        alignment = androidx.compose.ui.text.style.LineHeightStyle.Alignment.Center,
        trim = androidx.compose.ui.text.style.LineHeightStyle.Trim.None,
    )

    // ============================================
    // Padding
    // ============================================

    /** Default horizontal padding inside the editor */
    val HorizontalPadding = 8.dp

    /** Default vertical padding inside the editor */
    val VerticalPadding = 8.dp

    /** Default gutter start padding */
    val GutterStartPadding = 4.dp

    /**
     * Gap between the gutter and the start of every editor row's content (web: the content
     * column's 0.25rem padding). Lines, band summary rows and completed-occurrence rows all start
     * after it so they stay aligned; a line reports it as part of its leading width so taps and
     * selection handles map to the right character.
     */
    val ContentStartGap = 4.dp

    /** Default gutter end padding */
    val GutterEndPadding = 8.dp

    // ============================================
    // Gutter
    // ============================================

    /** Width of the line number gutter */
    val GutterWidth: Dp = 21.dp

    /** Fallback height used for an unmeasured gutter line and as the conversion
     *  base for resolving y-positions inside a multi-note view. Both the visual
     *  gutter and the gutter→view-line resolver must read this through the
     *  current Density (`toPx()`) so they agree on every device. */
    val DefaultLineHeight: Dp = 24.dp

    /** Height of an add-line ("+") row; its circled "+" overhangs it. Fixed so the gutter can inset its top by it. Web: AddLineButton.module.css. */
    val AddLineRowHeight: Dp = 8.dp

    /** Height of the separator between notes in a multi-note view (matches NoteSeparator's 6.dp vertical padding × 2) */
    val NoteSeparatorHeight: Dp = 12.dp

    /** Top (and bottom) padding around the notes rendered inside a `view` directive.
     *  Single source of truth: `ViewDirectiveContent` pads its content by this, and
     *  the gutter/hit-test top-align the embedded notes by the same value (rather than
     *  centering) so gutter boxes line up with the rendered lines. */
    val ViewContentVerticalPadding: Dp = 4.dp

    /** Background color for the gutter */
    val GutterBackgroundColor = Color(0xFFE0E0E0) // Light gray

    /** Color for gutter border lines */
    /** The line between gutter boxes; never dimmed with its box. Web: --color-gutter-border. */
    val GutterLineColor = Color(0xFF757575)
    /** Its width: 1dp (web's 1px border), not 1 physical pixel, which is a hairline on a phone. */
    val GutterLineWidth = 1.dp

    /** Color for selected lines in the gutter */
    val GutterSelectionColor = Color(0xFF90CAF9) // Light blue

    /** Dark stripe color for the "not loaded yet" diagonal hatch shown in a view
     *  line's gutter while its embedded editors are still measuring. */
    val GutterLoadingHatchColor = Color(0xFFBDBDBD) // Medium gray

    /**
     * A completed-occurrence row's gutter: stripes of [GutterBackgroundColor] alternating with no
     * fill, each this wide measured across the stripe, running top-left to bottom-right. The same
     * spec as web's .ghostGutter (3px).
     */
    val GhostStripeWidth = 3.dp

    // ============================================
    // Selection
    // ============================================

    /** Standard selection highlight color */
    val SelectionColor = Color(0xFF338FFF).copy(alpha = 0.3f)

    /** Lighter selection color for newline characters */
    val NewlineSelectionColor = Color(0xFF338FFF).copy(alpha = 0.15f)

    // ============================================
    // Selection Handles
    // ============================================

    /** Width and height of the selection handle */
    val HandleSize: Dp = 22.dp

    /** Color of the selection handle */
    val HandleColor: Color = Color(0xFF2196F3)

    // ============================================
    // Gesture Recognition
    // ============================================

    /** Estimated character width for hit testing (in pixels) */
    const val EstimatedCharWidthPx = 20f

    /** Touch target radius (in dp) within which a touch activates cursor drag */
    const val CursorDragRadiusDp = 24f
}

