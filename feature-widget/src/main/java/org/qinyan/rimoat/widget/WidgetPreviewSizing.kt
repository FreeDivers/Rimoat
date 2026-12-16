package org.qinyan.rimoat.widget

import androidx.compose.ui.unit.DpSize

/**
 * Canvas size for the configuration preview.
 *
 * Launcher allocations can include title strips outside the widget content view.
 * Every preview uses the same layout buckets as the responsive widget host.
 */
@androidx.annotation.VisibleForTesting
fun previewCanvasSize(options: DpSize): DpSize =
    canonicalPreviewSize(options.width.value.toInt(), options.height.value.toInt())
