package org.koitharu.kotatsu.core.ui.widgets

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.os.SystemClock
import android.view.View
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin
import kotlin.random.Random

/**
 * Mango: a light animated effect drawn over the whole screen (stars, snow, rain, fire...).
 * It is faint, never takes touches and stops drawing while hidden.
 */
class MangoEffectsView(context: Context, private val effect: Effect) : View(context) {

	enum class Effect { STARS, SNOW, RAIN, FIRE, SAKURA, BUBBLES, FIREFLIES, CONFETTI }

	private class P(
		var x: Float,
		var y: Float,
		var vx: Float,
		var vy: Float,
		var size: Float,
		var phase: Float,
		var spin: Float,
		var angle: Float,
		var life: Float,
		var color: Int,
	)

	private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
	private val path = Path()
	private val rect = RectF()
	private val d = resources.displayMetrics.density
	private val parts = ArrayList<P>()
	private var lastFrame = 0L
	private var primary = 0xFFFFFFFF.toInt()

	init {
		isClickable = false
		isFocusable = false
		importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
	}

	fun setPrimaryColor(value: Int) {
		primary = value
	}

	override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
		super.onSizeChanged(w, h, oldw, oldh)
		parts.clear()
		if (w == 0 || h == 0) return
		val area = w * h / (d * d)
		val count = when (effect) {
			Effect.STARS -> area / 9000f
			Effect.SNOW -> area / 6000f
			Effect.RAIN -> area / 4500f
			Effect.FIRE -> area / 7000f
			Effect.SAKURA -> area / 14000f
			Effect.BUBBLES -> area / 15000f
			Effect.FIREFLIES -> area / 16000f
			Effect.CONFETTI -> area / 8000f
		}.toInt().coerceIn(12, 110)
		repeat(count) { parts += spawn(w.toFloat(), h.toFloat(), anywhere = true) }
	}

	private fun rnd(a: Float, b: Float) = a + Random.nextFloat() * (b - a)

	private fun spawn(w: Float, h: Float, anywhere: Boolean): P {
		val x = rnd(0f, w)
		return when (effect) {
			Effect.STARS -> P(x, rnd(0f, h), rnd(0.5f, 2f) * d, -rnd(2f, 10f) * d, rnd(0.6f, 2.2f) * d,
				rnd(0f, 6.28f), rnd(0.6f, 2.4f), 0f, if (Random.nextFloat() < 0.18f) 1f else 0f, primary)

			Effect.SNOW -> P(x, if (anywhere) rnd(0f, h) else -10 * d, 0f, rnd(18f, 45f) * d, rnd(1.2f, 3.6f) * d,
				rnd(0f, 6.28f), rnd(0.5f, 1.5f), 0f, 1f, 0xFFFFFFFF.toInt())

			Effect.RAIN -> P(x, if (anywhere) rnd(0f, h) else -20 * d, -rnd(40f, 70f) * d, rnd(500f, 800f) * d,
				rnd(10f, 22f) * d, 0f, 0f, 0f, 1f, 0xFFA8C8FF.toInt())

			Effect.FIRE -> P(x, if (anywhere) rnd(h * 0.3f, h) else h + 5 * d, rnd(-8f, 8f) * d, -rnd(40f, 110f) * d,
				rnd(1.5f, 4f) * d, rnd(0f, 6.28f), rnd(3f, 8f), 0f, if (anywhere) rnd(0f, 1f) else 1f,
				listOf(0xFFFF5722, 0xFFFF9800, 0xFFFFC107, 0xFFF44336).random().toInt())

			Effect.SAKURA -> P(x, if (anywhere) rnd(0f, h) else -12 * d, rnd(10f, 30f) * d, rnd(25f, 55f) * d,
				rnd(4f, 7f) * d, rnd(0f, 6.28f), rnd(-90f, 90f), rnd(0f, 360f), 1f,
				listOf(0xFFF8BBD0, 0xFFF48FB1, 0xFFFCE4EC).random().toInt())

			Effect.BUBBLES -> P(x, if (anywhere) rnd(0f, h) else h + 20 * d, 0f, -rnd(20f, 50f) * d, rnd(5f, 16f) * d,
				rnd(0f, 6.28f), rnd(0.6f, 1.4f), 0f, 1f, primary)

			Effect.FIREFLIES -> P(x, rnd(0f, h), rnd(-12f, 12f) * d, rnd(-12f, 12f) * d, rnd(1.6f, 3f) * d,
				rnd(0f, 6.28f), rnd(0.8f, 2f), 0f, 1f, 0xFFE6EE9C.toInt())

			Effect.CONFETTI -> P(x, if (anywhere) rnd(0f, h) else -10 * d, rnd(-15f, 15f) * d, rnd(60f, 120f) * d,
				rnd(3f, 6f) * d, rnd(0f, 6.28f), rnd(-240f, 240f), rnd(0f, 360f), 1f,
				listOf(0xFFF44336, 0xFF2196F3, 0xFFFFEB3B, 0xFF4CAF50, 0xFFE91E63, 0xFF9C27B0, 0xFFFF9800).random().toInt())
		}
	}

	override fun onDraw(canvas: Canvas) {
		super.onDraw(canvas)
		val now = SystemClock.uptimeMillis()
		val dt = if (lastFrame == 0L) 0f else (now - lastFrame).coerceAtMost(100L) / 1000f
		lastFrame = now
		val t = now / 1000f
		val w = width.toFloat()
		val h = height.toFloat()
		val margin = 30 * d
		for (i in parts.indices) {
			var p = parts[i]
			when (effect) {
				Effect.STARS -> {
					p.x += p.vx * dt
					p.y += p.vy * dt
				}

				Effect.SNOW, Effect.SAKURA -> {
					p.x += (p.vx + sin(t * p.spin + p.phase) * 14 * d) * dt
					p.y += p.vy * dt
					p.angle += p.spin * dt
				}

				Effect.FIRE -> {
					p.x += (p.vx + sin(t * p.spin + p.phase) * 10 * d) * dt
					p.y += p.vy * dt
					p.life -= dt * 0.45f
				}

				Effect.BUBBLES -> {
					p.x += sin(t * p.spin + p.phase) * 10 * d * dt
					p.y += p.vy * dt
				}

				Effect.FIREFLIES -> {
					p.vx += rnd(-30f, 30f) * d * dt
					p.vy += rnd(-30f, 30f) * d * dt
					p.vx = p.vx.coerceIn(-18 * d, 18 * d)
					p.vy = p.vy.coerceIn(-18 * d, 18 * d)
					p.x += p.vx * dt
					p.y += p.vy * dt
					if (p.x < 0 || p.x > w) p.vx = -p.vx
					if (p.y < 0 || p.y > h) p.vy = -p.vy
				}

				else -> {
					p.x += p.vx * dt
					p.y += p.vy * dt
					p.angle += p.spin * dt
				}
			}
			val out = p.y > h + margin || p.y < -margin || p.x < -margin || p.x > w + margin ||
				(effect == Effect.FIRE && p.life <= 0f)
			if (out) {
				p = if (effect == Effect.STARS) {
					spawn(w, h, anywhere = false).also { it.y = h + 4 * d }
				} else {
					spawn(w, h, anywhere = false)
				}
				parts[i] = p
			}
			draw(canvas, p, t)
		}
		if (isShown) postInvalidateDelayed(FRAME_MS)
	}

	private fun draw(canvas: Canvas, p: P, t: Float) {
		paint.style = Paint.Style.FILL
		paint.color = p.color
		when (effect) {
			Effect.STARS -> {
				val glow = (sin(t * p.spin + p.phase) + 1f) / 2f
				paint.alpha = (25 + 110 * glow).toInt()
				if (p.life > 0f) sparkle(canvas, p.x, p.y, p.size * (2.2f + glow * 1.5f))
				else canvas.drawCircle(p.x, p.y, p.size * (0.7f + glow * 0.5f), paint)
			}

			Effect.SNOW -> {
				paint.alpha = 150
				canvas.drawCircle(p.x, p.y, p.size, paint)
			}

			Effect.RAIN -> {
				paint.alpha = 90
				paint.strokeWidth = 1.2f * d
				paint.style = Paint.Style.STROKE
				val k = p.size / p.vy
				canvas.drawLine(p.x, p.y, p.x - p.vx * k, p.y - p.size, paint)
			}

			Effect.FIRE -> {
				val flicker = (sin(t * p.spin + p.phase) + 1f) / 2f
				paint.alpha = (p.life.coerceIn(0f, 1f) * (120 + 100 * flicker)).toInt()
				canvas.drawCircle(p.x, p.y, p.size * (0.6f + p.life * 0.6f), paint)
			}

			Effect.SAKURA -> {
				paint.alpha = 170
				canvas.save()
				canvas.rotate(p.angle, p.x, p.y)
				rect.set(p.x - p.size, p.y - p.size * 0.55f, p.x + p.size, p.y + p.size * 0.55f)
				canvas.drawOval(rect, paint)
				canvas.restore()
			}

			Effect.BUBBLES -> {
				paint.style = Paint.Style.STROKE
				paint.strokeWidth = 1.2f * d
				paint.alpha = 90
				canvas.drawCircle(p.x, p.y, p.size, paint)
				paint.style = Paint.Style.FILL
				paint.alpha = 60
				canvas.drawCircle(p.x - p.size * 0.35f, p.y - p.size * 0.35f, p.size * 0.18f, paint)
			}

			Effect.FIREFLIES -> {
				val glow = (sin(t * p.spin * 2f + p.phase) + 1f) / 2f
				paint.alpha = (30 * glow).toInt()
				canvas.drawCircle(p.x, p.y, p.size * 4f, paint)
				paint.alpha = (60 + 170 * glow).toInt()
				canvas.drawCircle(p.x, p.y, p.size, paint)
			}

			Effect.CONFETTI -> {
				paint.alpha = 190
				canvas.save()
				canvas.rotate(p.angle, p.x, p.y)
				val squeeze = cos((p.angle * PI / 90.0)).toFloat()
				rect.set(p.x - p.size, p.y - p.size * 0.5f * squeeze, p.x + p.size, p.y + p.size * 0.5f * squeeze)
				canvas.drawRect(rect, paint)
				canvas.restore()
			}
		}
	}

	private fun sparkle(canvas: Canvas, cx: Float, cy: Float, r: Float) {
		path.reset()
		val inner = r * 0.28f
		for (i in 0 until 8) {
			val a = i * PI.toFloat() / 4f - PI.toFloat() / 2f
			val rr = if (i % 2 == 0) r else inner
			val px = cx + cos(a) * rr
			val py = cy + sin(a) * rr
			if (i == 0) path.moveTo(px, py) else path.lineTo(px, py)
		}
		path.close()
		canvas.drawPath(path, paint)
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

	companion object {

		const val KEY = "mango_effect"
		private const val FRAME_MS = 33L

		/** The chosen effect, or null for none. Stars by default. */
		fun chosen(context: Context): Effect? {
			val prefs = androidx.preference.PreferenceManager.getDefaultSharedPreferences(context)
			val raw = prefs.getString(KEY, null) ?: if (prefs.getBoolean("mango_stars", true)) "STARS" else "NONE"
			return Effect.entries.find { it.name == raw }
		}
	}
}
