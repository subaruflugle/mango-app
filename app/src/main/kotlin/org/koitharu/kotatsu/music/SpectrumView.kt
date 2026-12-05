package org.koitharu.kotatsu.music

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.os.SystemClock
import android.util.AttributeSet
import android.view.View
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Koma: the song screen's frequency display, drawn as stars and planets that move with the rhythm.
 * Five looks; [style] picks one.
 */
class SpectrumView @JvmOverloads constructor(context: Context, attrs: AttributeSet? = null) : View(context, attrs) {

	var style = 0
		set(value) {
			field = value
			invalidate()
		}

	var playing = false

	private val d = resources.displayMetrics.density
	private val raw = FloatArray(BANDS)
	private val bands = FloatArray(BANDS)
	private val orbitAngle = FloatArray(6) { it * 1.1f }
	private var lastFeed = 0L
	private var last = 0L
	private var t = 0f
	private var bass = 0f
	private var mid = 0f
	private var high = 0f
	private var bassAvg = 0.2f
	private var beat = 0f
	private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
	private val path = Path()
	private val rect = RectF()
	private val hsv = FloatArray(3)

	/** Magnitudes of [BANDS] bands, 0..1. */
	fun feed(values: FloatArray) {
		System.arraycopy(values, 0, raw, 0, min(values.size, BANDS))
		lastFeed = SystemClock.uptimeMillis()
	}

	override fun onDraw(canvas: Canvas) {
		val now = SystemClock.uptimeMillis()
		val dt = if (last == 0L) 0.016f else ((now - last) / 1000f).coerceAtMost(0.05f)
		last = now
		t += dt
		step(now, dt)
		when (style) {
			0 -> starColumns(canvas)
			1 -> ringedPlanet(canvas)
			2 -> orbits(canvas, dt)
			3 -> galaxy(canvas)
			else -> starWave(canvas)
		}
		postInvalidateOnAnimation()
	}

	private fun step(now: Long, dt: Float) {
		if (!playing) {
			for (i in 0 until BANDS) raw[i] = 0.04f + 0.02f * sin(t * 1.3f + i)
		} else if (now - lastFeed > 300) {
			// no real data (no permission, or the device gave none): a made-up rhythm keeps it alive
			val pulse = 0.55f + 0.45f * abs(sin(t * 2.3f))
			for (i in 0 until BANDS) {
				val fall = 1f - i / BANDS.toFloat() * 0.65f
				raw[i] = (0.25f + 0.35f * abs(sin(t * (1.4f + i * 0.17f) + i))) * pulse * fall
			}
		}
		for (i in 0 until BANDS) {
			val k = if (raw[i] > bands[i]) 0.6f else 0.14f
			bands[i] += (raw[i] - bands[i]) * k
		}
		bass = avg(0, 4)
		mid = avg(4, 14)
		high = avg(14, BANDS)
		if (bass > bassAvg * 1.25f + 0.05f) beat = 1f
		bassAvg += (bass - bassAvg) * 0.05f
		beat = (beat - dt * 3f).coerceAtLeast(0f)
	}

	private fun avg(from: Int, to: Int): Float {
		var sum = 0f
		for (i in from until to) sum += bands[i]
		return sum / (to - from)
	}

	private fun color(hue: Float, alpha: Int = 255, sat: Float = 0.42f): Int {
		hsv[0] = ((hue % 360f) + 360f) % 360f
		hsv[1] = sat
		hsv[2] = 1f
		return Color.HSVToColor(alpha.coerceIn(0, 255), hsv)
	}

	private fun star(canvas: Canvas, cx: Float, cy: Float, r: Float, rot: Float = 0f) {
		path.reset()
		for (i in 0 until 10) {
			val a = rot + i * PI.toFloat() / 5f - PI.toFloat() / 2f
			val rad = if (i % 2 == 0) r else r * 0.45f
			val x = cx + cos(a) * rad
			val y = cy + sin(a) * rad
			if (i == 0) path.moveTo(x, y) else path.lineTo(x, y)
		}
		path.close()
		canvas.drawPath(path, paint)
	}

	private fun planet(canvas: Canvas, cx: Float, cy: Float, r: Float, hue: Float, ring: Boolean) {
		paint.style = Paint.Style.FILL
		paint.color = color(hue, 255, 0.55f)
		canvas.drawCircle(cx, cy, r, paint)
		paint.color = color(hue + 25f, 160, 0.25f)
		canvas.drawCircle(cx - r * 0.3f, cy - r * 0.3f, r * 0.55f, paint)
		if (ring) {
			canvas.save()
			canvas.rotate(-22f, cx, cy)
			paint.style = Paint.Style.STROKE
			paint.strokeWidth = r * 0.16f
			paint.color = color(hue + 40f, 210, 0.3f)
			rect.set(cx - r * 1.9f, cy - r * 0.55f, cx + r * 1.9f, cy + r * 0.55f)
			canvas.drawOval(rect, paint)
			canvas.restore()
			paint.style = Paint.Style.FILL
		}
	}

	/** Columns made of stars: the louder the band, the taller the column. */
	private fun starColumns(canvas: Canvas) {
		val w = width.toFloat()
		val h = height.toFloat()
		val cols = 24
		val colW = (w - 24 * d) / cols
		val maxStars = 14
		val gap = (h - 24 * d) / maxStars
		paint.style = Paint.Style.FILL
		for (c in 0 until cols) {
			val v = bands[c * BANDS / cols]
			val count = (v * maxStars).roundToInt().coerceIn(1, maxStars)
			val x = 12 * d + colW * c + colW / 2f
			for (s in 0 until count) {
				val y = h - 12 * d - gap * (s + 0.5f)
				val top = s == count - 1
				paint.color = color(c * 11f + s * 6f + t * 30f, if (top) 255 else 190)
				star(canvas, x, y, (if (top) colW * 0.55f else colW * 0.38f).coerceAtMost(14 * d), t * (if (c % 2 == 0) 1f else -1f))
			}
		}
	}

	/** A ringed planet that swells with the bass, with a halo of stars whose rays follow the spectrum. */
	private fun ringedPlanet(canvas: Canvas) {
		val cx = width / 2f
		val cy = height / 2f
		val base = min(width, height) * 0.17f
		val r = base * (1f + 0.14f * bass + 0.12f * beat)
		val n = 64
		for (i in 0 until n) {
			val k = if (i < n / 2) i else n - 1 - i
			val v = bands[(k * BANDS / (n / 2)).coerceAtMost(BANDS - 1)]
			val a = i * 2f * PI.toFloat() / n + t * 0.15f
			val inner = r * 1.3f
			val outer = inner + r * 0.25f + v * r * 1.6f
			paint.style = Paint.Style.STROKE
			paint.strokeWidth = 1.5f * d
			paint.color = color(i * 5.6f + t * 25f, 120)
			canvas.drawLine(cx + cos(a) * inner, cy + sin(a) * inner, cx + cos(a) * outer, cy + sin(a) * outer, paint)
			paint.style = Paint.Style.FILL
			paint.color = color(i * 5.6f + t * 25f, 255)
			star(canvas, cx + cos(a) * outer, cy + sin(a) * outer, 3f * d + v * 7f * d, a)
		}
		planet(canvas, cx, cy, r, 200f + t * 12f, true)
	}

	/** Planets circling on orbits; each orbit follows its own part of the spectrum. */
	private fun orbits(canvas: Canvas, dt: Float) {
		val cx = width / 2f
		val cy = height / 2f
		val dim = min(width, height)
		paint.style = Paint.Style.FILL
		paint.color = color(50f, 255, 0.5f)
		star(canvas, cx, cy, dim * 0.05f * (1f + 0.5f * bass + 0.3f * beat), t)
		for (j in 0 until 6) {
			val v = bands[j * 5]
			val a = dim * (0.14f + j * 0.075f)
			val b = a * 0.5f
			orbitAngle[j] += dt * (0.5f + j * 0.12f) * (1f + v * 3.5f)
			paint.style = Paint.Style.STROKE
			paint.strokeWidth = 1f * d
			paint.color = color(j * 55f, 70)
			rect.set(cx - a, cy - b, cx + a, cy + b)
			canvas.drawOval(rect, paint)
			val x = cx + a * cos(orbitAngle[j])
			val y = cy + b * sin(orbitAngle[j])
			planet(canvas, x, y, 4f * d + v * 11f * d, j * 55f + 20f, j % 2 == 0)
		}
	}

	/** A spiral galaxy turning faster and shining brighter with the music. */
	private fun galaxy(canvas: Canvas) {
		val cx = width / 2f
		val cy = height / 2f
		val maxR = min(width, height) * 0.46f * (1f + 0.05f * beat)
		paint.style = Paint.Style.FILL
		paint.color = color(40f, (60 + 150 * bass).toInt(), 0.35f)
		canvas.drawCircle(cx, cy, maxR * (0.16f + 0.1f * bass), paint)
		val total = 240
		for (k in 0 until total) {
			val arm = k % 3
			val frac = (k / 3) / (total / 3f)
			val r = frac * maxR
			val a = arm * 2f * PI.toFloat() / 3f + frac * 5.2f + t * (0.2f + mid * 0.9f)
			val jitter = (((k * 7919) % 100) - 50) / 50f * r * 0.1f
			val x = cx + cos(a) * r + jitter
			val y = cy + sin(a) * r * 0.62f + jitter * 0.6f
			val v = bands[k % BANDS]
			paint.color = color(210f + frac * 150f, (110 + 140 * v).toInt())
			if (k % 9 == 0) {
				star(canvas, x, y, 2.5f * d + v * 6f * d, a)
			} else {
				canvas.drawCircle(x, y, 1.2f * d + v * 2.6f * d, paint)
			}
		}
	}

	/** A line of stars riding a wave, with three planets that answer to bass, mids and highs. */
	private fun starWave(canvas: Canvas) {
		val w = width.toFloat()
		val h = height.toFloat()
		val cy = h / 2f
		val n = 36
		path.reset()
		for (i in 0 until n) {
			val v = bands[(i * BANDS / n).coerceAtMost(BANDS - 1)]
			val x = 14 * d + i * (w - 28 * d) / (n - 1)
			val y = cy + sin(i * 0.45f + t * 2.2f) * (0.12f + v) * h * 0.32f
			if (i == 0) path.moveTo(x, y) else path.lineTo(x, y)
		}
		paint.style = Paint.Style.STROKE
		paint.strokeWidth = 1.5f * d
		paint.color = color(t * 20f, 90)
		canvas.drawPath(path, paint)
		paint.style = Paint.Style.FILL
		for (i in 0 until n) {
			val v = bands[(i * BANDS / n).coerceAtMost(BANDS - 1)]
			val x = 14 * d + i * (w - 28 * d) / (n - 1)
			val y = cy + sin(i * 0.45f + t * 2.2f) * (0.12f + v) * h * 0.32f
			paint.color = color(i * 10f + t * 40f)
			star(canvas, x, y, 3f * d + v * 9f * d, t + i)
		}
		planet(canvas, w * 0.18f, h * 0.2f + sin(t) * 6 * d, 10f * d + bass * 22f * d, 20f, false)
		planet(canvas, w * 0.5f, h * 0.84f + sin(t * 1.2f) * 6 * d, 8f * d + mid * 22f * d, 150f, true)
		planet(canvas, w * 0.84f, h * 0.22f + sin(t * 0.8f) * 6 * d, 7f * d + high * 26f * d, 290f, false)
	}

	companion object {

		const val BANDS = 32

		/** Turns what the visualizer gives (an FFT) into [BANDS] bands on a log scale, 0..1. */
		fun bandsOf(fft: ByteArray): FloatArray {
			val n = fft.size / 2
			val out = FloatArray(BANDS)
			val top = min(n - 1, 180)
			var start = 1
			for (i in 0 until BANDS) {
				var end = (top.toDouble().pow((i + 1) / BANDS.toDouble())).roundToInt().coerceAtLeast(start + 1)
				end = end.coerceAtMost(top + 1)
				var sum = 0f
				var count = 0
				for (k in start until end) {
					if (2 * k + 1 >= fft.size) break
					sum += hypot(fft[2 * k].toFloat(), fft[2 * k + 1].toFloat())
					count++
				}
				val m = if (count > 0) sum / count else 0f
				out[i] = sqrt((m / 45f).coerceIn(0f, 1f)) * (1f + i / BANDS.toFloat() * 0.6f)
				out[i] = out[i].coerceIn(0f, 1f)
				start = end.coerceAtMost(top)
			}
			return out
		}
	}
}
