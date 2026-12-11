package io.github.absprengel.popsubs

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.TimeInterpolator
import android.animation.ValueAnimator
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.view.animation.LinearInterpolator
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.view.animation.PathInterpolatorCompat

/**
 * Shows a caption as one TextView per cue inside [container], keyed by cue index, so a line that
 * stays on screen is never redrawn when another line stacks on or leaves.
 *
 * A line enters by fading in while its height grows from zero, and leaves by fading out while it
 * collapses. The lines around it therefore glide to their new places instead of jumping, and a
 * line replacing another rolls in under it. Growing and collapsing the height, rather than
 * translating the views, is what makes this work inside the overlay's wrap-content window: the
 * window resizes with the content, so nothing is ever drawn outside it and clipped.
 *
 * Animations are [ValueAnimator]s, which follow the system's animator duration scale; at "off"
 * they jump to their end state, and the end actions still run. Their clock is wall time, not
 * playback time, so a transition takes the same time at every playback speed.
 */
class CaptionLines(
    private val container: LinearLayout,
    /** Called when the container gains its first line (false) or loses its last one (true). */
    private val onEmptyChanged: (empty: Boolean) -> Unit = {},
    /**
     * Called with the opacity of the most opaque line whenever it may have changed. A caption box
     * drawn behind the lines follows it, so the box fades with a caption appearing from nothing
     * or leaving for nothing instead of showing empty, and stays solid while any line is settled.
     */
    private val onOpacityChanged: ((Float) -> Unit)? = null,
) {
    data class Line(val key: Int, val text: String)

    var durationMs: Long = AppSettings.DEFAULT_TRANSITION_MS
    var interpolator: TimeInterpolator = curve(AppSettings.DEFAULT_TRANSITION_CURVE)

    /** Applied to every line, current and future; see [setLineStyle]. */
    private var lineStyle: (TextView) -> Unit = {}

    /** Lines currently on screen and not leaving, in display order. */
    private val shown = LinkedHashMap<Int, TextView>()
    private var empty = true

    fun setLineStyle(style: (TextView) -> Unit) {
        lineStyle = style
        for (i in 0 until container.childCount) (container.getChildAt(i) as? TextView)?.let(style)
    }

    /**
     * Make [lines] the caption. With [animate] false, or a zero duration, the change is immediate
     * and any transition still running is dropped: used for seeks and status placeholders, where
     * a fade would only show a caption that no longer belongs to the position.
     */
    fun show(lines: List<Line>, animate: Boolean) {
        if (!animate || durationMs <= 0) {
            showNow(lines)
            return
        }
        val wanted = lines.mapTo(HashSet()) { it.key }
        shown.keys.filter { it !in wanted }.forEach { key -> leave(shown.remove(key)!!) }

        val next = LinkedHashMap<Int, TextView>()
        var previous: View? = null
        for (line in lines) {
            val view = shown[line.key] ?: newLine(line.text).also { view ->
                setEmpty(false)
                // After the line it follows. A line with nothing before it goes above the first
                // line staying, or else below anything still leaving, so a replaced caption rolls
                // up and out above its successor.
                val index = previous?.let { container.indexOfChild(it) + 1 }
                    ?: shown.values.firstOrNull()?.let { container.indexOfChild(it) }
                    ?: container.childCount
                container.addView(view, index, lineParams(0))
                enter(view)
            }
            next[line.key] = view
            previous = view
        }
        shown.clear()
        shown.putAll(next)
    }

    private fun showNow(lines: List<Line>) {
        for (i in 0 until container.childCount) cancelAnimation(container.getChildAt(i))
        container.removeAllViews()
        shown.clear()
        for (line in lines) {
            val view = newLine(line.text)
            container.addView(view, lineParams(ViewGroup.LayoutParams.WRAP_CONTENT))
            shown[line.key] = view
        }
        setEmpty(lines.isEmpty())
        reportOpacity()
    }

    private fun reportOpacity() {
        val report = onOpacityChanged ?: return
        report((0 until container.childCount).maxOfOrNull { container.getChildAt(it).alpha } ?: 0f)
    }

    private fun newLine(text: String): TextView {
        val view = LayoutInflater.from(container.context)
            .inflate(R.layout.caption_line, container, false) as TextView
        view.text = text
        lineStyle(view)
        return view
    }

    private fun lineParams(height: Int) =
        LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, height)

    private fun enter(view: TextView) {
        val target = naturalHeight(view)
        view.alpha = 0f
        reportOpacity()
        animate(view, from = 0f, to = 1f, fromHeight = 0, toHeight = target) {
            view.layoutParams = lineParams(ViewGroup.LayoutParams.WRAP_CONTENT)
        }
    }

    /** Fades out and collapses from wherever the line is now, so an interrupted entry reverses. */
    private fun leave(view: View) {
        cancelAnimation(view)
        animate(view, from = view.alpha, to = 0f, fromHeight = view.height, toHeight = 0) {
            container.removeView(view)
            if (container.childCount == 0 && shown.isEmpty()) setEmpty(true)
        }
    }

    private fun animate(
        view: View, from: Float, to: Float, fromHeight: Int, toHeight: Int, onEnd: () -> Unit,
    ) {
        val animator = ValueAnimator.ofFloat(0f, 1f).setDuration(durationMs)
        animator.interpolator = interpolator
        animator.addUpdateListener {
            val p = it.animatedValue as Float
            view.alpha = from + (to - from) * p
            view.layoutParams = lineParams(fromHeight + ((toHeight - fromHeight) * p).toInt())
            reportOpacity()
        }
        animator.addListener(object : AnimatorListenerAdapter() {
            private var cancelled = false
            override fun onAnimationCancel(animation: Animator) { cancelled = true }
            override fun onAnimationEnd(animation: Animator) {
                view.setTag(R.id.caption_line_animator, null)
                if (!cancelled) onEnd()
            }
        })
        view.setTag(R.id.caption_line_animator, animator)
        animator.start()
    }

    private fun cancelAnimation(view: View) {
        (view.getTag(R.id.caption_line_animator) as? Animator)?.cancel()
    }

    /** The height [view] will have once laid out, measured against the width it will get. */
    private fun naturalHeight(view: View): Int {
        val parentWidth = (container.parent as? View)?.width?.takeIf { it > 0 }
            ?: container.resources.displayMetrics.widthPixels
        val margins = (container.layoutParams as? ViewGroup.MarginLayoutParams)
            ?.let { it.leftMargin + it.rightMargin } ?: 0
        val available = parentWidth - margins - container.paddingLeft - container.paddingRight
        view.measure(
            View.MeasureSpec.makeMeasureSpec(available.coerceAtLeast(0), View.MeasureSpec.AT_MOST),
            View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED),
        )
        return view.measuredHeight
    }

    private fun setEmpty(nowEmpty: Boolean) {
        if (nowEmpty == empty) return
        empty = nowEmpty
        onEmptyChanged(nowEmpty)
    }

    companion object {
        /**
         * Transition curves, indexed as stored in [AppSettings]. The three eases are the CSS
         * `ease-in`, `ease-out` and `ease-in-out` cubic béziers (CSS Easing Functions Level 1),
         * so their names mean what they mean on the web.
         */
        fun curve(index: Int): TimeInterpolator = when (index) {
            AppSettings.CURVE_EASE_IN -> PathInterpolatorCompat.create(0.42f, 0f, 1f, 1f)
            AppSettings.CURVE_EASE_OUT -> PathInterpolatorCompat.create(0f, 0f, 0.58f, 1f)
            AppSettings.CURVE_EASE_IN_OUT -> PathInterpolatorCompat.create(0.42f, 0f, 0.58f, 1f)
            else -> LinearInterpolator()
        }
    }
}
