package com.krnl.launcher.ui.lumia

import android.content.Context
import android.view.MotionEvent
import android.view.VelocityTracker
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewGroup
import android.widget.OverScroller
import kotlin.math.abs

class MetroPagerView(context: Context) : ViewGroup(context) {

    var userScrollEnabled: Boolean = true
        set(value) {
            field = value
            if (!value && (dragging || (width > 0 && scrollX != currentPage * width))) {
                dragging = false
                activePointerId = -1
                velocityTracker?.recycle()
                velocityTracker = null
                setPage(currentPage, animate = true)
            }
        }
    var currentPage: Int = 0
        private set
    var onPageChanged: ((Int) -> Unit)? = null
    var onPagerScrolling: ((Boolean) -> Unit)? = null

    private var pagingActive = false
    private var lastSettledPage = 0
    private fun setPagingActive(active: Boolean) {
        if (pagingActive == active) return
        pagingActive = active
        onPagerScrolling?.invoke(active)
        if (!active && lastSettledPage != currentPage) {
            lastSettledPage = currentPage
            onPageChanged?.invoke(currentPage)
        }
    }

    private val scroller = OverScroller(context, MetroEase)
    private val touchSlop = ViewConfiguration.get(context).scaledTouchSlop
    private val minFlingVelocity = ViewConfiguration.get(context).scaledMinimumFlingVelocity * 2
    private var velocityTracker: VelocityTracker? = null
    private var dragging = false
    private var downX = 0f
    private var downY = 0f
    private var lastX = 0f
    private var activePointerId = -1

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val w = MeasureSpec.getSize(widthMeasureSpec)
        val h = MeasureSpec.getSize(heightMeasureSpec)
        setMeasuredDimension(w, h)
        val cw = MeasureSpec.makeMeasureSpec(w, MeasureSpec.EXACTLY)
        val ch = MeasureSpec.makeMeasureSpec(h, MeasureSpec.EXACTLY)
        for (i in 0 until childCount) {
            getChildAt(i).measure(cw, ch)
        }
    }

    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        val w = r - l
        val h = b - t
        for (i in 0 until childCount) {
            getChildAt(i).layout(i * w, 0, (i + 1) * w, h)
        }
        if (changed && !dragging && scroller.isFinished) {
            scrollTo(currentPage * w, 0)
        }
    }

    fun setPage(page: Int, animate: Boolean) {
        val target = page.coerceIn(0, (childCount - 1).coerceAtLeast(0))
        currentPage = target
        val targetX = target * width
        if (animate && width > 0) {
            val dx = targetX - scrollX
            if (dx != 0) {
                scroller.abortAnimation()
                setPagingActive(true)
                scroller.startScroll(scrollX, 0, dx, 0, 280)
                postInvalidateOnAnimation()
            } else {
                setPagingActive(false)
                if (lastSettledPage != currentPage) {
                    lastSettledPage = currentPage
                    onPageChanged?.invoke(currentPage)
                }
            }
        } else {
            scroller.abortAnimation()
            scrollTo(targetX, 0)
            setPagingActive(false)
            if (lastSettledPage != currentPage) {
                lastSettledPage = currentPage
                onPageChanged?.invoke(currentPage)
            }
        }
    }

    override fun computeScroll() {
        if (scroller.computeScrollOffset()) {
            scrollTo(scroller.currX, 0)
            postInvalidateOnAnimation()
        } else if (!dragging && pagingActive) {
            setPagingActive(false)
        }
    }

    override fun onInterceptTouchEvent(ev: MotionEvent): Boolean {
        if (!userScrollEnabled || childCount < 2) return false
        when (ev.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                activePointerId = ev.getPointerId(0)
                downX = ev.x
                downY = ev.y
                lastX = ev.x
                dragging = !scroller.isFinished
                if (dragging) scroller.abortAnimation()
                velocityTracker?.recycle()
                velocityTracker = VelocityTracker.obtain().also { it.addMovement(ev) }
            }
            MotionEvent.ACTION_MOVE -> {
                val idx = ev.findPointerIndex(activePointerId)
                if (idx < 0) return false
                val x = ev.getX(idx)
                val y = ev.getY(idx)
                val dx = x - downX
                val dy = y - downY
                if (abs(dx) > touchSlop && abs(dx) > abs(dy) * 1.15f) {
                    val canDragLeft = currentPage == 0 && dx < 0
                    val canDragRight = currentPage == 1 && dx > 0
                    if (canDragLeft || canDragRight || scrollX % width.coerceAtLeast(1) != 0) {
                        dragging = true
                        setPagingActive(true)
                        lastX = x
                        velocityTracker?.addMovement(ev)
                        return true
                    }
                }
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                dragging = false
                activePointerId = -1
                velocityTracker?.recycle()
                velocityTracker = null
            }
        }
        return dragging
    }

    override fun onTouchEvent(ev: MotionEvent): Boolean {
        if (!userScrollEnabled || childCount < 2) return false
        if (velocityTracker == null) velocityTracker = VelocityTracker.obtain()
        velocityTracker?.addMovement(ev)

        when (ev.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                if (!scroller.isFinished) scroller.abortAnimation()
                activePointerId = ev.getPointerId(0)
                lastX = ev.x
                downX = ev.x
                return true
            }
            MotionEvent.ACTION_MOVE -> {
                val idx = ev.findPointerIndex(activePointerId)
                if (idx < 0) return true
                val x = ev.getX(idx)
                val dx = lastX - x
                lastX = x
                val maxScroll = (childCount - 1) * width
                val next = (scrollX + dx.toInt()).coerceIn(0, maxScroll)
                scrollTo(next, 0)
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                val vt = velocityTracker
                vt?.computeCurrentVelocity(1000)
                val vx = vt?.xVelocity ?: 0f
                val w = width.coerceAtLeast(1)
                val target = when {
                    vx < -minFlingVelocity -> 1
                    vx > minFlingVelocity -> 0
                    scrollX > w / 2 -> 1
                    else -> 0
                }
                setPage(target, animate = true)
                dragging = false
                activePointerId = -1
                vt?.recycle()
                velocityTracker = null
            }
        }
        return true
    }

    fun findPageView(index: Int): View? = if (index in 0 until childCount) getChildAt(index) else null
}
