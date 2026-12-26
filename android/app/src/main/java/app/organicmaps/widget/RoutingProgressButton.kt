package app.organicmaps.widget

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.util.AttributeSet
import androidx.appcompat.widget.AppCompatButton
import androidx.core.content.ContextCompat
import androidx.core.graphics.ColorUtils
import app.organicmaps.R

class RoutingProgressButton @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = android.R.attr.buttonStyle,
) : AppCompatButton(context, attrs, defStyleAttr) {

    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        // The text on it says what the user waits for, so it has to stay readable.
        color = ColorUtils.setAlphaComponent(ContextCompat.getColor(context, R.color.button_accent_normal), 0x55)
    }

    init {
        clipToOutline = true
    }

    var buildProgress: Int = 0
        set(value) {
            val clamped = value.coerceIn(0, 100)
            if (clamped == field) return
            field = clamped
            invalidate()
        }

    override fun onDraw(canvas: Canvas) {
        if (buildProgress > 0) {
            val fillWidth = width * buildProgress / 100f
            if (layoutDirection == LAYOUT_DIRECTION_RTL) {
                canvas.drawRect(width - fillWidth, 0f, width.toFloat(), height.toFloat(), fillPaint)
            } else {
                canvas.drawRect(0f, 0f, fillWidth, height.toFloat(), fillPaint)
            }
        }
        super.onDraw(canvas)
    }
}
