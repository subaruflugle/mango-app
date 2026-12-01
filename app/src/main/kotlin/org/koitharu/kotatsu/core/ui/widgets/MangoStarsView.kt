package org.koitharu.kotatsu.core.ui.widgets

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.os.SystemClock
import android.view.View
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin
import kotlin.random.Random

/**
 * Mango: small stars that drift slowly and twinkle over the whole screen.
 * It is drawn above the content, faint, and never takes touches.
 */
class MangoStarsView(context: Context) : View(context) {

	private class Star(
		var x: Float,
		var y: Float,
		val size: Float,
		val speed: Float,
		val phase: Float,
		val twinkle: Float,
		val sparkle: Boolean,
	)

	private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
	private val sparklePath = Path()
	private val density = resources.displayMetrics.density
	private val stars = ArrayList<Star>()
	private var lastFrame = 0L
	private var color = 0xFFFFFFFF.toInt()

	init {
		isClickable = false
		isFocusable = false
		importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
		setWillNotDraw(false)
	}

	fun setStarColor(value: Int) {
		color = value
		invalidate()
	}

	override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
		super.onSizeChanged(w, h, oldw, oldh)
		stars.clear()
		if (w == 0 || h == 0) return
		val count = (w * h / (density * density * 9000f)).toInt().coerceIn(24, 70)
		repeat(count) {
			stars += Star(
				x = Random.nextFloat() * w,
				y = Random.nextFloat() * h,
				size = (0.6f + Random.nextFloat() * 1.6f) * density,
				speed = (2f + Random.nextFloat() * 8f) * density,
				phase = Random.nextFloat() * 2f * PI.toFloat(),
				twinkle = 0.6f + Random.nextFloat() * 1.8f,
				sparkle = Random.nextFloat() < 0.18f,
			)
		}
	}

	override fun onDraw(canvas: Canvas) {
		super.onDraw(canvas)
		val now = SystemClock.uptimeMillis()
		val dt = if (lastFrame == 0L) 0f else ((now - lastFrame).coerceAtMost(100L) / 1000f)
		lastFrame = now
		val t = now / 1000f
		val h = height.toFloat()
		val w = width.toFloat()
		for (s in stars) {
			s.y -= s.speed * dt
			s.x += s.speed * 0.25f * dt
			if (s.y < -4 * density) {
				s.y = h + 4 * density
				s.x = Random.nextFloat() * w
			}
			if (s.x > w + 4 * density) s.x = -4 * density
			val glow = (sin(t * s.twinkle + s.phase) + 1f) / 2f
			val alpha = (25 + 110 * glow).toInt()
			paint.color = color
			paint.alpha = alpha
			if (s.sparkle) {
				drawSparkle(canvas, s.x, s.y, s.size * (2.2f + glow * 1.5f))
			} else {
				canvas.drawCircle(s.x, s.y, s.size * (0.7f + glow * 0.5f), paint)
			}
		}
		if (isShown) postInvalidateDelayed(FRAME_MS)
	}

	private fun drawSparkle(canvas: Canvas, cx: Float, cy: Float, r: Float) {
		sparklePath.reset()
		val inner = r * 0.28f
		for (i in 0 until 8) {
			val angle = i * PI.toFloat() / 4f - PI.toFloat() / 2f
			val rr = if (i % 2 == 0) r else inner
			val px = cx + cos(angle) * rr
			val py = cy + sin(angle) * rr
			if (i == 0) sparklePath.moveTo(px, py) else sparklePath.lineTo(px, py)
		}
		sparklePath.close()
		canvas.drawPath(sparklePath, paint)
	}

	override fun onAttachedToWindow() {
		super.onAttachedToWindow()
		lastFrame = 0L
		invalidate()
	}

	override fun onVisibilityChanged(changedView: View, visibility: Int) {
		super.onVisibilityChanged(changedView, visibility)
		if (visibility == VISIBLE) {
			lastFrame = 0L
			invalidate()
		}
	}

	private companion object {
		const val FRAME_MS = 33L
	}
}
