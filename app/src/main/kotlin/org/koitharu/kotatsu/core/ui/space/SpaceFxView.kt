package org.koitharu.kotatsu.core.ui.space

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RadialGradient
import android.graphics.RectF
import android.graphics.Shader
import android.os.SystemClock
import android.provider.Settings
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.animation.DecelerateInterpolator
import androidx.fragment.app.DialogFragment
import androidx.fragment.app.Fragment
import androidx.fragment.app.FragmentManager
import java.util.Random
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sin

/**
 * Live stars and planets that fly out of every tap and sweep across the screen when the page changes.
 * It sits over the content, never takes a touch, and costs nothing while nothing is moving.
 */
class SpaceFxView(context: Context) : View(context) {

	private enum class Kind { SPARKLE, DOT, PLANET, STREAK }

	private class P(
		val kind: Kind,
		var x: Float,
		var y: Float,
		val vx: Float,
		val vy: Float,
		val size: Float,
		val life: Float,
		val color: Int,
		val spin: Float,
		val ring: Boolean = false,
		val delay: Float = 0f,
		val grow: Float = 0f,
	) {
		var age = -delay
		var px = x
		var py = y
		var shader: Shader? = null
	}

	private val density = resources.displayMetrics.density
	private val rnd = Random()
	private val items = ArrayList<P>(96)
	private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
	private val ringPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
	private val path = Path()
	private val oval = RectF()
	private var last = 0L

	private val animationsOn: Boolean
		get() = runCatching {
			Settings.Global.getFloat(context.contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f) > 0f
		}.getOrDefault(true)

	init {
		isClickable = false
		isFocusable = false
		importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
		setWillNotDraw(false)
	}

	override fun onTouchEvent(event: MotionEvent?): Boolean = false

	private fun dp(v: Float) = v * density

	private fun pickSparkle(): Int = when (rnd.nextInt(4)) {
		0 -> 0xFFBFD7FF.toInt()
		1 -> 0xFFFFE9B0.toInt()
		2 -> 0xFFFFD6E8.toInt()
		else -> 0xFFFFFFFF.toInt()
	}

	private val planetColors = intArrayOf(
		0xFFE8A24A.toInt(), 0xFF5B8DEF.toInt(), 0xFFB07CE8.toInt(), 0xFFE0624D.toInt(), 0xFF4FC3A1.toInt(), 0xFFF2D06B.toInt(),
	)

	private fun makePlanet(x: Float, y: Float, vx: Float, vy: Float, r: Float, life: Float, delay: Float = 0f, grow: Float = 0f): P {
		val c = planetColors[rnd.nextInt(planetColors.size)]
		val p = P(Kind.PLANET, x, y, vx, vy, r, life, c, (rnd.nextFloat() - 0.5f) * 40f, rnd.nextInt(5) < 2, delay, grow)
		val dark = (c and 0xFF000000.toInt()) or (((c shr 16 and 0xFF) / 4) shl 16) or (((c shr 8 and 0xFF) / 4) shl 8) or (c and 0xFF) / 4
		p.shader = RadialGradient(-r * 0.35f, -r * 0.35f, r * 1.7f, intArrayOf(0xFFFFFFFF.toInt(), c, dark), floatArrayOf(0f, 0.45f, 1f), Shader.TileMode.CLAMP)
		return p
	}

	/** A tap: sparkles and dots in every direction, with two tiny planets drifting out. */
	fun burst(x: Float, y: Float) {
		if (!animationsOn || !SpaceFx.enabled(context, SpaceFx.KEY_TAP)) return
		repeat(11) {
			val a = rnd.nextFloat() * 2f * PI.toFloat()
			val s = dp(80f + rnd.nextFloat() * 190f)
			items += P(Kind.SPARKLE, x, y, cos(a) * s, sin(a) * s, dp(3.5f + rnd.nextFloat() * 5f), 0.55f + rnd.nextFloat() * 0.4f, pickSparkle(), (rnd.nextFloat() - 0.5f) * 360f)
		}
		repeat(6) {
			val a = rnd.nextFloat() * 2f * PI.toFloat()
			val s = dp(40f + rnd.nextFloat() * 120f)
			items += P(Kind.DOT, x, y, cos(a) * s, sin(a) * s, dp(1.2f + rnd.nextFloat() * 1.6f), 0.6f + rnd.nextFloat() * 0.5f, pickSparkle(), 0f)
		}
		repeat(2) {
			val a = rnd.nextFloat() * 2f * PI.toFloat()
			val s = dp(35f + rnd.nextFloat() * 70f)
			items += makePlanet(x, y, cos(a) * s, sin(a) * s, dp(4f + rnd.nextFloat() * 4f), 0.75f + rnd.nextFloat() * 0.4f)
		}
		kick()
	}

	/** A page change: a rush of star streaks out of the middle and two planets sweeping past. */
	fun warp() {
		if (!animationsOn || !SpaceFx.enabled(context, SpaceFx.KEY_TRANSITION) || width == 0 || height == 0) return
		val cx = width / 2f
		val cy = height / 2f
		val reach = max(width, height) * 0.75f
		repeat(34) {
			val a = rnd.nextFloat() * 2f * PI.toFloat()
			val s = reach / (0.42f + rnd.nextFloat() * 0.25f)
			items += P(Kind.STREAK, cx, cy, cos(a) * s, sin(a) * s, dp(0.9f + rnd.nextFloat() * 1.4f), 0.42f + rnd.nextFloat() * 0.2f, pickSparkle(), 0f, delay = rnd.nextFloat() * 0.1f)
		}
		val dir = if (rnd.nextBoolean()) 1f else -1f
		val y1 = height * (0.18f + rnd.nextFloat() * 0.2f)
		val y2 = height * (0.6f + rnd.nextFloat() * 0.25f)
		items += makePlanet(if (dir > 0) -dp(40f) else width + dp(40f), y1, dir * width * 1.5f, dp(60f), dp(26f + rnd.nextFloat() * 14f), 0.7f, grow = 0.25f)
		items += makePlanet(if (dir > 0) width + dp(30f) else -dp(30f), y2, -dir * width * 1.2f, -dp(40f), dp(12f + rnd.nextFloat() * 10f), 0.7f, delay = 0.08f, grow = 0.2f)
		kick()
	}

	private fun kick() {
		last = SystemClock.uptimeMillis()
		postInvalidateOnAnimation()
	}

	override fun onDraw(canvas: Canvas) {
		if (items.isEmpty()) return
		val now = SystemClock.uptimeMillis()
		val dt = min((now - last) / 1000f, 0.05f)
		last = now
		val it = items.iterator()
		while (it.hasNext()) {
			val p = it.next()
			p.age += dt
			if (p.age >= p.life) {
				it.remove()
				continue
			}
			if (p.age < 0f) continue
			p.px = p.x
			p.py = p.y
			val drag = if (p.kind == Kind.SPARKLE || p.kind == Kind.DOT) 0.5f.pow(dt * 6f) else 1f
			p.x += p.vx * dt
			p.y += p.vy * dt + if (p.kind == Kind.SPARKLE || p.kind == Kind.DOT) dp(30f) * dt * p.age else 0f
			if (p.kind == Kind.SPARKLE || p.kind == Kind.DOT) {
				// velocities are immutable, so slow the motion by pulling the position back toward the last one
				p.x = p.px + (p.x - p.px) * drag
				p.y = p.py + (p.y - p.py) * drag
			}
			val k = p.age / p.life
			val alpha = when (p.kind) {
				Kind.PLANET -> if (p.grow > 0f) sin(k * PI.toFloat()) else (1f - k).pow(0.7f)
				Kind.STREAK -> sin(k * PI.toFloat()).coerceIn(0f, 1f)
				else -> (1f - k).pow(0.8f)
			}
			paint.color = p.color
			paint.alpha = (alpha * 255).toInt().coerceIn(0, 255)
			when (p.kind) {
				Kind.SPARKLE -> {
					val tw = 0.75f + 0.25f * sin(p.age * 26f + p.spin)
					drawSparkle(canvas, p.x, p.y, p.size * tw * (1f - k * 0.4f), p.spin + p.age * p.spin * 0.6f)
				}
				Kind.DOT -> canvas.drawCircle(p.x, p.y, p.size * (1f - k * 0.5f), paint)
				Kind.STREAK -> {
					paint.style = Paint.Style.STROKE
					paint.strokeWidth = p.size
					paint.strokeCap = Paint.Cap.ROUND
					val tail = 0.5f
					canvas.drawLine(p.x - p.vx * dt * 6f * tail, p.y - p.vy * dt * 6f * tail, p.x, p.y, paint)
					paint.style = Paint.Style.FILL
				}
				Kind.PLANET -> drawPlanet(canvas, p, alpha, k)
			}
		}
		if (items.isNotEmpty()) postInvalidateOnAnimation()
	}

	private fun drawSparkle(canvas: Canvas, x: Float, y: Float, r: Float, angle: Float) {
		if (r <= 0f) return
		path.reset()
		val inner = r * 0.28f
		for (i in 0 until 8) {
			val a = (angle + i * 45f) * PI.toFloat() / 180f
			val rad = if (i % 2 == 0) r else inner
			val px = x + cos(a) * rad
			val py = y + sin(a) * rad
			if (i == 0) path.moveTo(px, py) else path.lineTo(px, py)
		}
		path.close()
		paint.style = Paint.Style.FILL
		canvas.drawPath(path, paint)
	}

	private fun drawPlanet(canvas: Canvas, p: P, alpha: Float, k: Float) {
		val r = p.size * (1f + p.grow * k)
		canvas.save()
		canvas.translate(p.x, p.y)
		canvas.rotate(p.spin * p.age)
		paint.style = Paint.Style.FILL
		paint.shader = p.shader
		paint.color = 0xFFFFFFFF.toInt()
		paint.alpha = (alpha * 255).toInt().coerceIn(0, 255)
		canvas.drawCircle(0f, 0f, r, paint)
		paint.shader = null
		if (p.ring) {
			ringPaint.color = 0xFFF5E9C8.toInt()
			ringPaint.alpha = (alpha * 200).toInt().coerceIn(0, 255)
			ringPaint.strokeWidth = max(1f, r * 0.14f)
			canvas.rotate(-22f)
			oval.set(-r * 1.75f, -r * 0.5f, r * 1.75f, r * 0.5f)
			canvas.drawOval(oval, ringPaint)
		}
		canvas.restore()
	}

	/** Reads taps (down and up close together, hardly any movement) and fires a burst for each. */
	class TapSpy(context: Context) {
		private val slop = ViewConfiguration.get(context).scaledTouchSlop
		private var downX = 0f
		private var downY = 0f
		private var downAt = 0L
		private var valid = false

		fun feed(e: MotionEvent, fx: SpaceFxView?) {
			when (e.actionMasked) {
				MotionEvent.ACTION_DOWN -> {
					downX = e.x; downY = e.y; downAt = e.eventTime; valid = true
				}
				MotionEvent.ACTION_POINTER_DOWN, MotionEvent.ACTION_CANCEL -> valid = false
				MotionEvent.ACTION_MOVE -> if (valid && (kotlin.math.abs(e.x - downX) > slop || kotlin.math.abs(e.y - downY) > slop)) valid = false
				MotionEvent.ACTION_UP -> {
					if (valid && e.eventTime - downAt < 600) fx?.burst(e.x, e.y)
					valid = false
				}
			}
		}
	}
}

/** Page changes inside one screen: the new page fades and grows in, and the stars rush past. */
object SpaceFx {

	private var lastWarp = 0L

	const val KEY_TAP = "koma_tap_fx"
	const val KEY_TRANSITION = "koma_transition_fx"

	/** The two switches in Settings, Appearance. Both are on until the reader turns them off. */
	fun enabled(context: Context, key: String): Boolean =
		androidx.preference.PreferenceManager.getDefaultSharedPreferences(context).getBoolean(key, true)

	/** Called by the screen when it is shown again or opened; ignores the very first start of the app. */
	fun warpOnce(fx: SpaceFxView?) {
		val now = SystemClock.uptimeMillis()
		if (now - lastWarp < 700) return
		lastWarp = now
		fx?.warp()
	}

	fun fragmentCallbacks(fxProvider: () -> SpaceFxView?, calmUntil: () -> Long): FragmentManager.FragmentLifecycleCallbacks =
		object : FragmentManager.FragmentLifecycleCallbacks() {
			override fun onFragmentViewCreated(fm: FragmentManager, f: Fragment, v: View, savedInstanceState: android.os.Bundle?) {
				if (f is DialogFragment || f.parentFragment != null) return
				if (SystemClock.uptimeMillis() < calmUntil()) return
				if (!enabled(v.context, KEY_TRANSITION)) return
				v.alpha = 0f
				v.scaleX = 0.95f
				v.scaleY = 0.95f
				v.animate().alpha(1f).scaleX(1f).scaleY(1f).setDuration(280).setInterpolator(DecelerateInterpolator()).start()
				warpOnce(fxProvider())
			}
		}
}
