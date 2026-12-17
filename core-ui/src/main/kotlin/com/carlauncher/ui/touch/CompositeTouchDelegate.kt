package com.carlauncher.ui.touch

import android.graphics.Rect
import android.view.MotionEvent
import android.view.TouchDelegate
import android.view.View
import android.view.ViewGroup
import kotlin.math.max

/**
 * QA-03: Permite expandir múltiples áreas táctiles dentro de un mismo ViewGroup
 * para garantizar el mínimo automotriz seguro (>= 56dp) en barras superiores compactas.
 */
class CompositeTouchDelegate(hostView: View) : TouchDelegate(Rect(), hostView) {

    private val delegates = mutableListOf<TouchDelegate>()
    private var currentDelegate: TouchDelegate? = null

    fun addDelegate(delegate: TouchDelegate) {
        delegates.add(delegate)
    }

    fun clearDelegates() {
        delegates.clear()
        currentDelegate = null
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                for (delegate in delegates) {
                    val copy = MotionEvent.obtain(event)
                    val handled = try {
                        delegate.onTouchEvent(copy)
                    } finally {
                        copy.recycle()
                    }
                    if (handled) {
                        currentDelegate = delegate
                        return true
                    }
                }
                return false
            }
            MotionEvent.ACTION_MOVE -> {
                val active = currentDelegate ?: return false
                return active.onTouchEvent(event)
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                val active = currentDelegate
                currentDelegate = null
                return active?.onTouchEvent(event) ?: false
            }
        }
        return false
    }

    companion object {
        fun installMinimumTouchTargets(
            parent: ViewGroup,
            targets: List<View>,
            minSizeDp: Int = 56
        ) {
            parent.post {
                val minPx = (minSizeDp * parent.resources.displayMetrics.density).toInt()
                val composite = CompositeTouchDelegate(parent)
                targets.forEach { child ->
                    if (child.visibility == View.VISIBLE) {
                        val hitRect = Rect()
                        child.getHitRect(hitRect)
                        val extraW = max(0, minPx - hitRect.width()) / 2
                        val extraH = max(0, minPx - hitRect.height()) / 2
                        if (extraW > 0 || extraH > 0) {
                            hitRect.inset(-extraW, -extraH)
                        }
                        composite.addDelegate(TouchDelegate(hitRect, child))
                    }
                }
                parent.touchDelegate = composite
            }
        }
    }
}
