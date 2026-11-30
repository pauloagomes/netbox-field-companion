package br.com.fieldcompanion.ui.photos

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Typeface
import android.text.Layout
import android.text.StaticLayout
import android.text.TextPaint
import android.text.TextUtils
import kotlin.math.min

internal fun drawPhotoStamp(bitmap: Bitmap, lines: List<String>): Boolean {
    if (lines.isEmpty()) return false

    val shortSide = min(bitmap.width, bitmap.height)
    val padding = (shortSide * 0.012f).toInt().coerceAtLeast(1)
    val width = bitmap.width - 2 * padding
    val height = bitmap.height / 5 - 2 * padding
    if (width <= 0 || height <= 0) return false

    val text = lines.joinToString("\n")
    val paint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
        textSize = (shortSide * 0.028f).coerceAtLeast(8f)
    }

    fun layout(maxLines: Int): StaticLayout = StaticLayout.Builder.obtain(text, 0, text.length, paint, width)
        .setAlignment(Layout.Alignment.ALIGN_NORMAL)
        .setIncludePad(false)
        .setMaxLines(maxLines)
        .setEllipsize(TextUtils.TruncateAt.END)
        .build()

    val minimumTextSize = (shortSide * 0.014f).coerceAtLeast(8f)
    var stamp = layout(Int.MAX_VALUE)
    while (stamp.height > height && paint.textSize > minimumTextSize) {
        paint.textSize = (paint.textSize * 0.9f).coerceAtLeast(minimumTextSize)
        stamp = layout(Int.MAX_VALUE)
    }
    if (stamp.height > height) {
        val maxLines = (0 until stamp.lineCount).count { stamp.getLineBottom(it) <= height }
        if (maxLines == 0) return false
        stamp = layout(maxLines)
    }
    if (stamp.height > height) return false

    val top = (bitmap.height - stamp.height - 2 * padding).toFloat()
    val background = Paint().apply { color = Color.argb(184, 0, 0, 0) }
    val canvas = Canvas(bitmap)
    canvas.drawRect(0f, top, bitmap.width.toFloat(), bitmap.height.toFloat(), background)
    canvas.translate(padding.toFloat(), top + padding)
    stamp.draw(canvas)
    return true
}
