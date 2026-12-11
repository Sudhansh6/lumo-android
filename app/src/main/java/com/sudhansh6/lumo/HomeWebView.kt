package com.sudhansh6.lumo

import android.content.Context
import android.view.MotionEvent
import android.view.ViewConfiguration
import android.webkit.WebView
import kotlin.math.abs
import org.json.JSONObject

/** True while the visible section has height and text; otherwise Chromium lost its transparent surface. */
private const val PAINTED_JS = "(function(){var s=document.querySelector('section.page:not([hidden])');" +
    "return s&&s.getBoundingClientRect().height>0&&!!document.body.textContent.trim()?1:0})()"

/** Keeps Home's DOM, open thread and scroll through data updates and attachment/size changes. */
internal class HomeWebView(context: Context, private val nativeFocusSwipes: Boolean = false) : WebView(context) {
    var onReturn: (() -> Unit)? = null
    var allowBlankFocusContact: () -> Boolean = { false }
    private val contactRetention = HomeTouchRetention()
    var shown: String? = null
    var ready = false
    @Volatile var hRows: List<HRow> = emptyList()

    private data class SwipePacket(val phase: Int, val x: Float, val y: Float)
    private val touchSlop = ViewConfiguration.get(context).scaledTouchSlop
    private var activeTouch = -1
    private var downX = 0f
    private var downY = 0f
    private var horizontal = false
    private var queuedMove: SwipePacket? = null
    private val sendMove = Runnable { flushMove() }

    /**
     * Observe foreground Home input without consuming it. Compose still owns launcher pulls; Chromium
     * still owns its taps, rows and vertical scroll. Android's physical touch stream is consistent even
     * when WebView does not expose a usable DOM pointer stream for the gesture.
     */
    override fun dispatchTouchEvent(event: MotionEvent): Boolean {
        val eligible = nativeFocusSwipes && ready && width > 0 && height > 0
        if (eligible) observeSwipe(event)
        val down = event.actionMasked == MotionEvent.ACTION_DOWN
        val terminal = event.actionMasked == MotionEvent.ACTION_UP || event.actionMasked == MotionEvent.ACTION_CANCEL
        val handled = super.dispatchTouchEvent(event)
        // AndroidView interop otherwise drops MOVE/UP after WebView declines empty content on DOWN.
        // Preserve the original event sequence without synthesizing a click or cancelling native pulls.
        return contactRetention.dispatch(down, terminal, down && !handled && eligible && allowBlankFocusContact(), handled)
    }

    private fun observeSwipe(event: MotionEvent) {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                stopTracking()
                activeTouch = event.getPointerId(0)
                downX = event.x
                downY = event.y
            }
            MotionEvent.ACTION_MOVE -> {
                val index = if (activeTouch < 0) -1 else event.findPointerIndex(activeTouch)
                if (index < 0) return
                val x = event.getX(index)
                val y = event.getY(index)
                if (!horizontal) {
                    val dx = abs(x - downX)
                    val dy = abs(y - downY)
                    if (maxOf(dx, dy) < touchSlop) return
                    if (dx <= 1.35f * dy) { stopTracking(); return }
                    horizontal = true
                    sendSwipe(SwipePacket(0, downX, downY))
                }
                if (queuedMove == null) postOnAnimation(sendMove)
                queuedMove = SwipePacket(1, x, y)
            }
            MotionEvent.ACTION_UP -> if (horizontal && event.getPointerId(0) == activeTouch) {
                flushMove()
                sendSwipe(SwipePacket(2, event.x, event.y))
                stopTracking(cancel = false)
            } else stopTracking()
            MotionEvent.ACTION_CANCEL, MotionEvent.ACTION_POINTER_DOWN, MotionEvent.ACTION_POINTER_UP -> stopTracking()
        }
    }

    private fun flushMove() {
        removeCallbacks(sendMove)
        queuedMove?.let(::sendSwipe)
        queuedMove = null
    }

    private fun stopTracking(cancel: Boolean = true) {
        removeCallbacks(sendMove)
        queuedMove = null
        if (cancel && horizontal && ready && width > 0 && height > 0) sendSwipe(SwipePacket(3, 0f, 0f))
        activeTouch = -1
        horizontal = false
    }

    private fun sendSwipe(packet: SwipePacket) {
        if (!packet.x.isFinite() || !packet.y.isFinite()) return
        // The viewport's CSS width/height come from Chromium, not physical display density or zoom assumptions.
        val fx = packet.x / width
        val fy = packet.y / height
        evaluateJavascript("window.lumoNativeSwipe&&window.lumoNativeSwipe(${packet.phase},$fx,$fy)", null)
    }

    /** A window point in CSS px, or null when it isn't on this WebView. */
    fun toPage(x: Float, y: Float): Pair<Float, Float>? {
        if (!isAttachedToWindow || !isShown) return null
        val at = IntArray(2).also(::getLocationInWindow)
        val lx = x - at[0]
        val ly = y - at[1]
        if (lx < 0f || ly < 0f || lx >= width || ly >= height) return null
        val density = resources.displayMetrics.density
        return lx / density to (ly + scrollY) / density
    }

    override fun onAttachedToWindow() { super.onAttachedToWindow(); onReturn?.invoke() }
    override fun onDetachedFromWindow() {
        contactRetention.reset()
        stopTracking()
        super.onDetachedFromWindow()
    }
    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        if (oldh > 0 && h > oldh) onReturn?.invoke()
    }

    fun show(page: String) {
        stopTracking()
        shown = page
        ready = false
        hRows = emptyList()
        GenUiPage.load(this, page)
    }

    /** Data never navigates: patch after initial load, keeping the open thread and row positions. */
    fun update(page: String, content: String?) {
        if (!ready || shown == null || content == null) { show(page); return }
        shown = page
        evaluateJavascript("window.lumoPatch?window.lumoPatch(${JSONObject.quote(content)}):0") { done ->
            if (shown == page) {
                if (done == "1") GenUiPage.committed(page) else show(page)
            }
        }
    }

    /** Repaint only after load completion, never racing an in-flight navigation. */
    fun ensurePainted() {
        val page = shown ?: return
        if (!ready) return
        evaluateJavascript(PAINTED_JS) { painted ->
            if (painted != "1" && shown == page) {
                LumoLog.record(LogEvent.GENUI_OPEN_FAILED, code = 1)
                show(page)
            }
        }
    }
}
