package app.organicmaps.widget

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Typeface
import android.util.AttributeSet
import android.view.Gravity
import androidx.appcompat.widget.AppCompatRadioButton
import androidx.core.content.ContextCompat
import androidx.core.widget.CompoundButtonCompat
import app.organicmaps.R

class RoutingToolbarButton @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0,
) : AppCompatRadioButton(context, attrs, defStyleAttr) {
    private var label = ""
    private var isBest = false
    private val labelSize = resources.getDimension(R.dimen.text_size_body_4)
    private val iconSize = resources.getDimension(R.dimen.routing_toolbar_icon_size)
    private val labelPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { textAlign = Paint.Align.CENTER }

    init {
        setBackgroundResource(R.drawable.routing_toolbar_button)
        buttonTintList = ContextCompat.getColorStateList(context, R.color.routing_toolbar_icon_tint)
        setPadding(0, 0, 0, 0)
        compoundDrawablePadding = 0
        gravity = Gravity.CENTER
    }

    /** Tells below the icon how long it takes to get there that way, and whether no other way is faster. */
    fun setLabel(text: String, isBest: Boolean) {
        label = text
        this.isBest = isBest
        contentDescription = text
        invalidate()
    }

    // RadioButton draws the button drawable at the start edge; on a stretched (weight=1) cell
    // inside the routing pill, translate horizontally so the icon stays centered.
    override fun onDraw(canvas: Canvas) {
        val drawable = CompoundButtonCompat.getButtonDrawable(this) ?: return super.onDraw(canvas)
        val shift = ((width - drawable.intrinsicWidth) / 2).coerceAtLeast(0)
        val dx = if (layoutDirection == LAYOUT_DIRECTION_RTL) -shift else shift
        // All icons are at the same height, whether there is a label or not.
        val up = labelSize / 2
        canvas.save()
        canvas.translate(dx.toFloat(), -up)
        super.onDraw(canvas)
        canvas.restore()

        labelPaint.color = if (isBest) ContextCompat.getColor(context, R.color.hvv_fastest) else currentTextColor
        labelPaint.typeface = if (isBest) Typeface.DEFAULT_BOLD else Typeface.DEFAULT
        labelPaint.textSize = labelSize
        val room = width * LABEL_WIDTH
        val length = labelPaint.measureText(label)
        if (length > room) labelPaint.textSize = labelSize * room / length
        canvas.drawText(label, width / 2f, (height + iconSize) / 2 - up + labelSize, labelPaint)
    }

    private companion object {
        /** How much of the button's width a label may take. */
        const val LABEL_WIDTH = 0.94f
    }
}
