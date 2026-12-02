package org.koitharu.kotatsu.core.ui.space

import android.animation.ValueAnimator
import android.graphics.Canvas
import android.graphics.ColorFilter
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.RadialGradient
import android.graphics.LinearGradient
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.drawable.Animatable
import android.graphics.drawable.Drawable
import android.view.animation.LinearInterpolator
import org.koitharu.kotatsu.R
import java.util.Random
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin

/**
 * Animated pictures for the empty screens: planets and stars that really move.
 * Everything is drawn with gradients, so there is no image file and the scene stays sharp at any size.
 */
class SpaceDrawable(private val kind: Kind) : Drawable(), Animatable {

	enum class Kind { SATURN, STAR, COMET, EARTH, SYSTEM }

	private class Star(val x: Float, val y: Float, val r: Float, val phase: Float, val speed: Int, val tint: Int)

	private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
	private val rect = RectF()
	private val path = Path()
	private var t = 0f
	private var running = false

	private val stars: List<Star> = run {
		val rnd = Random(kind.ordinal * 7919L + 13)
		List(30) {
			val a = rnd.nextFloat() * 2f * PI.toFloat()
			val d = sqrt01(rnd.nextFloat()) * 46f
			Star(
				50f + cos(a) * d,
				50f + sin(a) * d,
				0.3f + rnd.nextFloat() * 0.7f,
				rnd.nextFloat(),
				1 + rnd.nextInt(3),
				when (rnd.nextInt(4)) {
					0 -> 0xFFBFD7FF.toInt()
					1 -> 0xFFFFE9B0.toInt()
					else -> 0xFFFFFFFF.toInt()
				},
			)
		}
	}

	private val animator = ValueAnimator.ofFloat(0f, 1f).apply {
		duration = 32_000L
		repeatCount = ValueAnimator.INFINITE
		interpolator = LinearInterpolator()
		addUpdateListener {
			t = it.animatedValue as Float
			invalidateSelf()
		}
	}

	override fun start() {
		if (!running) {
			running = true
			animator.start()
		}
	}

	override fun stop() {
		if (running) {
			running = false
			animator.cancel()
		}
	}

	override fun isRunning() = running

	override fun setVisible(visible: Boolean, restart: Boolean): Boolean {
		val changed = super.setVisible(visible, restart)
		if (visible) start() else stop()
		return changed
	}

	override fun setAlpha(alpha: Int) = Unit

	override fun setColorFilter(colorFilter: ColorFilter?) = Unit

	@Deprecated("Deprecated in Java")
	override fun getOpacity() = PixelFormat.TRANSLUCENT

	override fun draw(canvas: Canvas) {
		val b = bounds
		val size = min(b.width(), b.height()).toFloat()
		if (size <= 0f) return
		val u = size / 100f
		canvas.save()
		canvas.translate(b.left + (b.width() - size) / 2f, b.top + (b.height() - size) / 2f)
		canvas.scale(u, u)
		// a round window onto the night sky, so the scene reads in both light and dark themes
		canvas.save()
		path.reset()
		path.addCircle(50f, 50f, 49f, Path.Direction.CW)
		canvas.clipPath(path)
		paint.shader = RadialGradient(
			40f, 36f, 80f,
			intArrayOf(0xFF1B2A4E.toInt(), 0xFF0B1228.toInt(), 0xFF03050E.toInt()),
			floatArrayOf(0f, 0.55f, 1f),
			Shader.TileMode.CLAMP,
		)
		canvas.drawCircle(50f, 50f, 49f, paint)
		paint.shader = null
		drawStars(canvas)
		when (kind) {
			Kind.SATURN -> drawSaturnScene(canvas)
			Kind.STAR -> drawStarScene(canvas)
			Kind.COMET -> drawCometScene(canvas)
			Kind.EARTH -> drawEarthScene(canvas)
			Kind.SYSTEM -> drawSystemScene(canvas)
		}
		canvas.restore()
		// thin rim
		paint.style = Paint.Style.STROKE
		paint.strokeWidth = 0.8f
		paint.color = 0x55FFFFFF
		canvas.drawCircle(50f, 50f, 49f, paint)
		paint.style = Paint.Style.FILL
		canvas.restore()
	}

	// --- pieces ---

	private fun turn(k: Int, phase: Float = 0f) = ((t * k + phase) * 2f * PI).toFloat()

	private fun drawStars(canvas: Canvas) {
		for (s in stars) {
			val tw = 0.5f + 0.5f * sin(turn(s.speed, s.phase))
			val a = (70 + 185 * tw).toInt().coerceIn(0, 255)
			paint.color = (s.tint and 0x00FFFFFF) or (a shl 24)
			canvas.drawCircle(s.x, s.y, s.r * (0.75f + 0.5f * tw), paint)
			if (s.r > 0.8f && tw > 0.6f) {
				paint.strokeWidth = 0.25f
				paint.style = Paint.Style.STROKE
				val l = 1.8f * tw
				canvas.drawLine(s.x - l, s.y, s.x + l, s.y, paint)
				canvas.drawLine(s.x, s.y - l, s.x, s.y + l, paint)
				paint.style = Paint.Style.FILL
			}
		}
	}

	/** A lit ball: bright side up and to the left, a soft shadow on the other side. */
	private fun sphere(canvas: Canvas, cx: Float, cy: Float, r: Float, light: Int, mid: Int, dark: Int) {
		paint.shader = RadialGradient(
			cx - r * 0.38f, cy - r * 0.38f, r * 1.55f,
			intArrayOf(light, mid, dark),
			floatArrayOf(0f, 0.5f, 1f),
			Shader.TileMode.CLAMP,
		)
		canvas.drawCircle(cx, cy, r, paint)
		paint.shader = null
	}

	private fun shade(canvas: Canvas, cx: Float, cy: Float, r: Float) {
		paint.shader = RadialGradient(
			cx - r * 0.5f, cy - r * 0.5f, r * 1.9f,
			intArrayOf(0x00000000, 0x00000000, 0xC8000000.toInt()),
			floatArrayOf(0f, 0.5f, 1f),
			Shader.TileMode.CLAMP,
		)
		canvas.drawCircle(cx, cy, r, paint)
		paint.shader = null
	}

	private fun glow(canvas: Canvas, cx: Float, cy: Float, r: Float, color: Int, strength: Int) {
		paint.shader = RadialGradient(
			cx, cy, r,
			intArrayOf((color and 0x00FFFFFF) or (strength shl 24), (color and 0x00FFFFFF) or ((strength / 4) shl 24), color and 0x00FFFFFF),
			floatArrayOf(0.2f, 0.55f, 1f),
			Shader.TileMode.CLAMP,
		)
		canvas.drawCircle(cx, cy, r, paint)
		paint.shader = null
	}

	/** Cloud bands or continents that slide across the disc and wrap, which looks like the planet turning. */
	private inline fun clipped(canvas: Canvas, cx: Float, cy: Float, r: Float, block: () -> Unit) {
		canvas.save()
		path.reset()
		path.addCircle(cx, cy, r, Path.Direction.CW)
		canvas.clipPath(path)
		block()
		canvas.restore()
	}

	private fun moon(canvas: Canvas, px: Float, py: Float, orbit: Float, squash: Float, angle: Float, r: Float, front: Boolean) {
		val x = px + cos(angle) * orbit
		val y = py + sin(angle) * orbit * squash
		val inFront = sin(angle) > 0f
		if (inFront != front) return
		sphere(canvas, x, y, r, 0xFFEDEDED.toInt(), 0xFF9A9A9F.toInt(), 0xFF4A4A52.toInt())
		shade(canvas, x, y, r)
	}

	// --- scenes ---

	private fun drawSaturnScene(canvas: Canvas) {
		val cx = 50f
		val cy = 52f
		val r = 15.5f
		val tilt = -20f + 3f * sin(turn(1))
		val ringBands = floatArrayOf(1.55f, 1.8f, 2.05f, 2.3f)
		val ringColors = intArrayOf(0x99D9C28F.toInt(), 0xCCE8D5A5.toInt(), 0x88B59E6A.toInt(), 0x66CDB98A.toInt())
		val ang = turn(1)

		// far half of the ring and the far side of the moon
		canvas.save()
		canvas.rotate(tilt, cx, cy)
		canvas.save()
		canvas.clipRect(0f, 0f, 100f, cy)
		ringPass(canvas, cx, cy, r, ringBands, ringColors)
		canvas.restore()
		canvas.restore()
		moon(canvas, cx, cy, 40f, 0.28f, ang, 2.4f, front = false)

		// planet with bands that drift
		glow(canvas, cx, cy, r * 1.5f, 0xFFE9CF8C.toInt(), 60)
		sphere(canvas, cx, cy, r, 0xFFFBEBB8.toInt(), 0xFFD8B56B.toInt(), 0xFF7E6230.toInt())
		clipped(canvas, cx, cy, r) {
			val drift = sin(turn(1)) * 1.2f
			for (i in -4..4) {
				val y = cy + i * 3.4f + drift
				paint.color = if (i % 2 == 0) 0x33935F26 else 0x22FFF2C7
				rect.set(cx - r, y - 0.9f, cx + r, y + 0.9f)
				canvas.drawRect(rect, paint)
			}
		}
		shade(canvas, cx, cy, r)

		// near half of the ring in front of the planet
		canvas.save()
		canvas.rotate(tilt, cx, cy)
		canvas.save()
		canvas.clipRect(0f, cy, 100f, 100f)
		ringPass(canvas, cx, cy, r, ringBands, ringColors)
		canvas.restore()
		canvas.restore()
		moon(canvas, cx, cy, 40f, 0.28f, ang, 2.4f, front = true)
	}

	private fun ringPass(canvas: Canvas, cx: Float, cy: Float, r: Float, bands: FloatArray, colors: IntArray) {
		paint.style = Paint.Style.STROKE
		for (i in bands.indices) {
			val w = r * bands[i]
			paint.strokeWidth = 1.9f
			paint.color = colors[i]
			rect.set(cx - w, cy - w * 0.3f, cx + w, cy + w * 0.3f)
			canvas.drawOval(rect, paint)
		}
		paint.style = Paint.Style.FILL
	}

	private fun starShape(cx: Float, cy: Float, outer: Float, inner: Float, rotation: Float) {
		path.reset()
		for (i in 0 until 10) {
			val rad = if (i % 2 == 0) outer else inner
			val a = rotation + i * (PI.toFloat() / 5f) - PI.toFloat() / 2f
			val x = cx + cos(a) * rad
			val y = cy + sin(a) * rad
			if (i == 0) path.moveTo(x, y) else path.lineTo(x, y)
		}
		path.close()
	}

	private fun drawStarScene(canvas: Canvas) {
		val pulse = 1f + 0.07f * sin(turn(8))
		val cx = 50f
		val cy = 50f
		glow(canvas, cx, cy, 40f * pulse, 0xFFFFC53D.toInt(), 150)
		// rays
		paint.style = Paint.Style.STROKE
		paint.strokeCap = Paint.Cap.ROUND
		for (i in 0 until 8) {
			val a = turn(1) * 0.5f + i * (PI.toFloat() / 4f)
			val len = if (i % 2 == 0) 30f else 21f
			paint.strokeWidth = if (i % 2 == 0) 1.2f else 0.8f
			paint.shader = LinearGradient(
				cx, cy, cx + cos(a) * len * pulse, cy + sin(a) * len * pulse,
				0xCCFFE9A8.toInt(), 0x00FFE9A8, Shader.TileMode.CLAMP,
			)
			canvas.drawLine(cx, cy, cx + cos(a) * len * pulse, cy + sin(a) * len * pulse, paint)
		}
		paint.shader = null
		paint.style = Paint.Style.FILL
		// the star, gently rocking
		starShape(cx, cy, 19f * pulse, 8.2f * pulse, 0.08f * sin(turn(2)))
		paint.shader = LinearGradient(cx - 18f, cy - 18f, cx + 18f, cy + 20f, 0xFFFFF3B8.toInt(), 0xFFF29A0A.toInt(), Shader.TileMode.CLAMP)
		canvas.drawPath(path, paint)
		paint.shader = null
		paint.style = Paint.Style.STROKE
		paint.strokeWidth = 0.9f
		paint.strokeJoin = Paint.Join.ROUND
		paint.color = 0xAAFFFFFF.toInt()
		canvas.drawPath(path, paint)
		paint.style = Paint.Style.FILL
		// three little stars circling it
		for (i in 0 until 3) {
			val a = turn(1, i / 3f)
			val x = cx + cos(a) * 36f
			val y = cy + sin(a) * 36f * 0.62f
			starShape(x, y, 3.4f, 1.5f, turn(3, i / 3f))
			paint.color = 0xFFFFF0B0.toInt()
			canvas.drawPath(path, paint)
		}
	}

	private fun drawCometScene(canvas: Canvas) {
		// a blue-green ice giant turning below
		val cx = 40f
		val cy = 62f
		val r = 18f
		glow(canvas, cx, cy, r * 1.6f, 0xFF5AA7FF.toInt(), 70)
		sphere(canvas, cx, cy, r, 0xFFBFE4FF.toInt(), 0xFF3F7FD9.toInt(), 0xFF142A66.toInt())
		clipped(canvas, cx, cy, r) {
			val drift = turn(1)
			for (i in -4..4) {
				val y = cy + i * 4.2f
				val wob = sin(drift + i) * 1.4f
				paint.color = if (i % 2 == 0) 0x40FFFFFF else 0x25103A8F
				rect.set(cx - r + wob, y - 1.1f, cx + r + wob, y + 1.1f)
				canvas.drawRect(rect, paint)
			}
		}
		shade(canvas, cx, cy, r)
		// a comet crossing the sky now and then
		val p = (t * 4f) % 1f
		if (p < 0.7f) {
			val q = p / 0.7f
			val hx = 100f - q * 100f
			val hy = 4f + q * 62f
			val fade = (1f - abs(q - 0.5f) * 1.2f).coerceIn(0f, 1f)
			val tx = hx + 38f
			val ty = hy - 25f
			paint.style = Paint.Style.STROKE
			paint.strokeCap = Paint.Cap.ROUND
			paint.strokeWidth = 2.8f
			paint.shader = LinearGradient(
				hx, hy, tx, ty,
				(0xFFFFFFFF.toInt() and 0x00FFFFFF) or ((230 * fade).toInt() shl 24),
				0x00A8D8FF, Shader.TileMode.CLAMP,
			)
			canvas.drawLine(hx, hy, tx, ty, paint)
			paint.strokeWidth = 1.1f
			canvas.drawLine(hx, hy - 1.2f, tx, ty - 6f, paint)
			paint.shader = null
			paint.style = Paint.Style.FILL
			glow(canvas, hx, hy, 7f, 0xFFD6F0FF.toInt(), (230 * fade).toInt())
			paint.color = (0xFFFFFFFF.toInt() and 0x00FFFFFF) or ((255 * fade).toInt() shl 24)
			canvas.drawCircle(hx, hy, 1.8f, paint)
		}
	}

	private fun drawEarthScene(canvas: Canvas) {
		val cx = 50f
		val cy = 50f
		val r = 19f
		val moonAngle = turn(1)
		moon(canvas, cx, cy, 36f, 0.32f, moonAngle, 4.6f, front = false)
		glow(canvas, cx, cy, r * 1.45f, 0xFF59B7FF.toInt(), 120)
		sphere(canvas, cx, cy, r, 0xFF8FD3FF.toInt(), 0xFF1F6FD0.toInt(), 0xFF08224F.toInt())
		clipped(canvas, cx, cy, r) {
			// continents slide across the disc, narrowing toward the edge
			val lands = arrayOf(
				floatArrayOf(0.00f, -6f, 0.55f, 0.40f),
				floatArrayOf(0.17f, 4f, 0.50f, 0.30f),
				floatArrayOf(0.38f, -2f, 0.65f, 0.28f),
				floatArrayOf(0.60f, 8f, 0.45f, 0.30f),
				floatArrayOf(0.82f, -9f, 0.40f, 0.26f),
			)
			for (l in lands) {
				val a = turn(1, l[0])
				val c = cos(a)
				if (c <= 0.05f) continue
				val x = cx + sin(a) * r * 0.92f
				val w = r * l[2] * c
				val h = r * l[3]
				paint.color = 0xFF3F9D4F.toInt()
				rect.set(x - w / 2f, cy + l[1] - h / 2f, x + w / 2f, cy + l[1] + h / 2f)
				canvas.drawOval(rect, paint)
				paint.color = 0x558A5A2B
				rect.set(x - w / 4f, cy + l[1] - h / 5f, x + w / 4f, cy + l[1] + h / 5f)
				canvas.drawOval(rect, paint)
			}
			// clouds move a little faster than the ground
			for (i in 0 until 6) {
				val a = turn(2, i / 6f)
				val c = cos(a)
				if (c <= 0.05f) continue
				val x = cx + sin(a) * r * 0.95f
				val y = cy + ((i * 37) % 26 - 13).toFloat()
				paint.color = 0x88FFFFFF.toInt()
				rect.set(x - r * 0.42f * c, y - 1.6f, x + r * 0.42f * c, y + 1.6f)
				canvas.drawOval(rect, paint)
			}
			// polar caps
			paint.color = 0xCCFFFFFF.toInt()
			rect.set(cx - 7f, cy - r - 2f, cx + 7f, cy - r + 4f)
			canvas.drawOval(rect, paint)
			rect.set(cx - 6f, cy + r - 4f, cx + 6f, cy + r + 2f)
			canvas.drawOval(rect, paint)
		}
		shade(canvas, cx, cy, r)
		moon(canvas, cx, cy, 36f, 0.32f, moonAngle, 4.6f, front = true)
	}

	private fun drawSystemScene(canvas: Canvas) {
		val cx = 50f
		val cy = 50f
		val pulse = 1f + 0.05f * sin(turn(6))
		// faint orbits
		paint.style = Paint.Style.STROKE
		paint.strokeWidth = 0.35f
		paint.color = 0x30FFFFFF
		for (o in floatArrayOf(12f, 19f, 26f, 33f, 41f)) canvas.drawCircle(cx, cy, o, paint)
		paint.style = Paint.Style.FILL
		// the sun
		glow(canvas, cx, cy, 20f * pulse, 0xFFFF9D1A.toInt(), 170)
		sphere(canvas, cx, cy, 6.2f * pulse, 0xFFFFFBD6.toInt(), 0xFFFFC21F.toInt(), 0xFFE8590C.toInt())
		// planets: orbit, size, colours, turns per loop
		class P(val orbit: Float, val r: Float, val light: Int, val mid: Int, val dark: Int, val k: Int, val phase: Float)
		val planets = listOf(
			P(12f, 1.5f, 0xFFD9D4CE.toInt(), 0xFF8C8782.toInt(), 0xFF45423F.toInt(), 8, 0.1f),
			P(19f, 2.4f, 0xFFFBE3B0.toInt(), 0xFFD9A860.toInt(), 0xFF7A5A28.toInt(), 6, 0.55f),
			P(26f, 2.6f, 0xFF9BE0FF.toInt(), 0xFF2B7BD6.toInt(), 0xFF0A2E5C.toInt(), 4, 0.3f),
			P(33f, 2.2f, 0xFFFFB08A.toInt(), 0xFFD4552B.toInt(), 0xFF6A1F0E.toInt(), 3, 0.8f),
			P(41f, 4.6f, 0xFFF0DCC0.toInt(), 0xFFB9764A.toInt(), 0xFF5E341C.toInt(), 1, 0.45f),
		)
		for (p in planets) {
			val a = turn(p.k, p.phase)
			val x = cx + cos(a) * p.orbit
			val y = cy + sin(a) * p.orbit
			sphere(canvas, x, y, p.r, p.light, p.mid, p.dark)
			// the lit side always faces the sun
			val sx = cx - x
			val sy = cy - y
			val len = max(0.001f, kotlin.math.sqrt(sx * sx + sy * sy))
			paint.shader = RadialGradient(
				x + sx / len * p.r * 0.9f, y + sy / len * p.r * 0.9f, p.r * 2.2f,
				intArrayOf(0x00000000, 0x00000000, 0xB8000000.toInt()),
				floatArrayOf(0f, 0.45f, 1f),
				Shader.TileMode.CLAMP,
			)
			canvas.drawCircle(x, y, p.r, paint)
			paint.shader = null
		}
	}

	companion object {

		private fun sqrt01(v: Float) = kotlin.math.sqrt(v)

		/** The animated picture for one of the empty-screen icons, or null for any other icon. */
		fun forIcon(icon: Int): SpaceDrawable? = when (icon) {
			R.drawable.ic_empty_common -> SpaceDrawable(Kind.SATURN)
			R.drawable.ic_empty_favourites -> SpaceDrawable(Kind.STAR)
			R.drawable.ic_empty_feed -> SpaceDrawable(Kind.COMET)
			R.drawable.ic_empty_history -> SpaceDrawable(Kind.EARTH)
			R.drawable.ic_empty_local -> SpaceDrawable(Kind.SYSTEM)
			else -> null
		}
	}
}
