package com.krish.advancegamespace

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.View
import android.widget.LinearLayout
import android.widget.Switch
import android.widget.TextView

// Shared look for the app and the floating panel.
object Ui {
    const val ACCENT = 0xFF3D8BFF.toInt()
    const val PURPLE = 0xFF9B6BFF.toInt()
    const val PINK = 0xFFFF5C8A.toInt()
    const val GREEN = 0xFF2EE59D.toInt()
    const val ORANGE = 0xFFFFA940.toInt()
    const val CYAN = 0xFF36D1FF.toInt()
    const val CARD = 0xFF161B24.toInt()
    const val CARD_ALT = 0xFF212833.toInt()
    const val TRACK = 0xFF343B47.toInt()
    const val TEXT = 0xFFF5F7FA.toInt()
    const val SUB = 0xFF9AA4B2.toInt()
    const val STROKE = 0x33FFFFFF

    fun dp(c: Context, v: Int): Int = (v * c.resources.displayMetrics.density).toInt()

    fun bg(c: Context, color: Int, radiusDp: Int, strokeColor: Int = 0): GradientDrawable =
        GradientDrawable().apply {
            setColor(color)
            cornerRadius = dp(c, radiusDp).toFloat()
            if (strokeColor != 0) setStroke(dp(c, 1), strokeColor)
        }

    fun grad(c: Context, from: Int, to: Int, radiusDp: Int, strokeColor: Int = 0): GradientDrawable =
        GradientDrawable(GradientDrawable.Orientation.TL_BR, intArrayOf(from, to)).apply {
            cornerRadius = dp(c, radiusDp).toFloat()
            if (strokeColor != 0) setStroke(dp(c, 1), strokeColor)
        }

    // Darker version of a color (for gradient ends).
    fun dim(color: Int, f: Float = 0.3f): Int = Color.rgb(
        (((color shr 16) and 0xFF) * f).toInt(),
        (((color shr 8) and 0xFF) * f).toInt(),
        ((color and 0xFF) * f).toInt()
    )

    fun withAlpha(color: Int, a: Int): Int = (color and 0x00FFFFFF) or (a shl 24)

    fun column(c: Context): LinearLayout = LinearLayout(c).apply { orientation = LinearLayout.VERTICAL }

    fun row(c: Context): LinearLayout = LinearLayout(c).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
    }

    fun text(c: Context, s: String, size: Float, color: Int, bold: Boolean = false): TextView =
        TextView(c).apply {
            text = s
            textSize = size
            setTextColor(color)
            if (bold) setTypeface(null, Typeface.BOLD)
        }

    fun label(c: Context, s: String): TextView =
        text(c, s.uppercase(), 11f, CYAN, true).apply { setPadding(dp(c, 4), dp(c, 18), 0, dp(c, 8)) }

    fun card(c: Context): LinearLayout = column(c).apply {
        background = bg(c, CARD, 18, STROKE)
        setPadding(dp(c, 14), dp(c, 12), dp(c, 14), dp(c, 14))
    }

    fun stack(parent: LinearLayout, v: View, c: Context, gapDp: Int = 12) {
        parent.addView(v, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT
        ).apply { bottomMargin = dp(c, gapDp) })
    }

    fun textCol(c: Context, title: String, sub: String): LinearLayout = column(c).apply {
        addView(text(c, title, 14f, TEXT, true))
        addView(text(c, sub, 11f, SUB))
    }

    fun chip(c: Context, label: String, onClick: () -> Unit): TextView =
        text(c, label, 10f, Color.WHITE, true).apply {
            gravity = Gravity.CENTER
            setPadding(dp(c, 10), dp(c, 4), dp(c, 10), dp(c, 4))
            background = grad(c, PURPLE, ACCENT, 10)
            tag = "auto"
            setOnClickListener { onClick() }
        }

    fun iconButton(c: Context, glyph: String, onClick: () -> Unit): TextView =
        text(c, glyph, 16f, Color.WHITE, true).apply {
            gravity = Gravity.CENTER
            background = bg(c, withAlpha(Color.BLACK, 0x55), 18)
            minWidth = dp(c, 36)
            minHeight = dp(c, 36)
            setOnClickListener { onClick() }
        }

    fun button(c: Context, label: String, onClick: () -> Unit): TextView =
        text(c, label, 14f, Color.WHITE, true).apply {
            gravity = Gravity.CENTER
            background = grad(c, ACCENT, PURPLE, 12)
            setPadding(dp(c, 12), dp(c, 12), dp(c, 12), dp(c, 12))
            setOnClickListener { onClick() }
        }

    fun switchView(c: Context, onChange: (Boolean) -> Unit): Switch = Switch(c).apply {
        thumbTintList = ColorStateList.valueOf(Color.WHITE)
        trackTintList = ColorStateList(
            arrayOf(intArrayOf(android.R.attr.state_checked), intArrayOf()),
            intArrayOf(ACCENT, TRACK)
        )
        setOnCheckedChangeListener { _, on -> onChange(on) }
    }

    fun grid(c: Context, parent: LinearLayout, tiles: List<Tile>) {
        val r = row(c)
        for (t in tiles) {
            r.addView(t.view, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                setMargins(dp(c, 3), 0, dp(c, 3), 0)
            })
        }
        stack(parent, r, c, 8)
    }
}

// Pill selector with one highlighted option.
class Segmented(c: Context, options: List<Pair<String, String>>, private val onPick: (String) -> Unit) : LinearLayout(c) {
    private val pills = LinkedHashMap<String, TextView>()

    init {
        orientation = LinearLayout.HORIZONTAL
        background = Ui.bg(c, Ui.CARD_ALT, 12)
        val pad = Ui.dp(c, 3)
        setPadding(pad, pad, pad, pad)
        for ((v, label) in options) {
            val t = Ui.text(c, label, 12f, Ui.SUB, true)
            t.gravity = Gravity.CENTER
            t.setPadding(0, Ui.dp(c, 9), 0, Ui.dp(c, 9))
            t.setOnClickListener { onPick(v) }
            pills[v] = t
            addView(t, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        }
    }

    fun select(v: String?) {
        for ((k, t) in pills) {
            val on = k == v
            t.setTextColor(if (on) Color.WHITE else Ui.SUB)
            t.background = if (on) Ui.grad(context, Ui.ACCENT, Ui.PURPLE, 9) else null
        }
    }
}

// Colored action tile; can show an on/off state.
class Tile(private val c: Context, title: String, sub: String, private val color: Int, onTap: () -> Unit) {
    val view: LinearLayout = Ui.column(c)
    private val t: TextView = Ui.text(c, title, 13f, Ui.TEXT, true)
    private val s: TextView = Ui.text(c, sub, 10f, Ui.SUB)

    init {
        view.gravity = Gravity.CENTER
        view.setPadding(Ui.dp(c, 6), Ui.dp(c, 14), Ui.dp(c, 6), Ui.dp(c, 14))
        t.gravity = Gravity.CENTER
        s.gravity = Gravity.CENTER
        view.addView(t, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))
        view.addView(s, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))
        view.setOnClickListener { onTap() }
        set(false)
    }

    fun set(on: Boolean) {
        view.background = if (on) Ui.grad(c, color, Ui.dim(color, 0.55f), 14)
        else Ui.bg(c, Ui.CARD_ALT, 14, Ui.withAlpha(color, 0x88))
        t.setTextColor(if (on) Color.WHITE else Ui.TEXT)
        s.setTextColor(if (on) Ui.withAlpha(Color.WHITE, 0xCC) else Ui.SUB)
    }
}

// Underlined tabs.
class Tabs(c: Context, names: List<String>, private val onSelect: (Int) -> Unit) {
    val view: LinearLayout = Ui.row(c)
    private val labels = ArrayList<TextView>()
    private val lines = ArrayList<View>()

    init {
        for ((i, n) in names.withIndex()) {
            val col = Ui.column(c)
            val t = Ui.text(c, n, 14f, Ui.SUB, true)
            t.gravity = Gravity.CENTER
            t.setPadding(0, Ui.dp(c, 10), 0, Ui.dp(c, 6))
            val line = View(c)
            col.addView(t, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))
            col.addView(line, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, Ui.dp(c, 3)))
            col.setOnClickListener { select(i); onSelect(i) }
            view.addView(col, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
            labels.add(t)
            lines.add(line)
        }
        select(0)
    }

    fun select(i: Int) {
        for (k in labels.indices) {
            labels[k].setTextColor(if (k == i) Color.WHITE else Ui.SUB)
            lines[k].background = if (k == i) Ui.grad(labels[k].context, Ui.ACCENT, Ui.PURPLE, 2) else null
        }
    }
}

// Live stat card: label, big value and a mini graph in the stat's color.
class Stat(c: Context, label: String, private val color: Int, max: Float, autoMin: Float = 0f) {
    val view: LinearLayout = Ui.column(c)
    private val value: TextView = Ui.text(c, "-", 22f, color, true)
    private val graph: GraphView = GraphView(c, color, max, autoMin)

    init {
        view.background = Ui.grad(c, Ui.CARD_ALT, Ui.dim(color, 0.45f), 16, Ui.withAlpha(color, 0x77))
        view.setPadding(Ui.dp(c, 9), Ui.dp(c, 8), Ui.dp(c, 9), Ui.dp(c, 8))
        view.addView(Ui.text(c, label, 11f, Ui.withAlpha(Color.WHITE, 0xAA), true))
        view.addView(value, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))
        view.addView(graph, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, Ui.dp(c, 26)))
    }

    fun load(list: List<Float>) = graph.load(list)

    fun set(v: Int?, shown: String) {
        value.text = shown
        if (v != null) graph.push(v.toFloat())
    }
}
