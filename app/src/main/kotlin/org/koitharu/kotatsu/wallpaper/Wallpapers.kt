package org.koitharu.kotatsu.wallpaper

import android.app.Activity
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.ColorFilter
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.Drawable
import android.util.TypedValue
import androidx.core.content.edit
import androidx.core.graphics.ColorUtils
import com.google.android.material.color.MaterialColors
import kotlin.math.max

/**
 * Koma: picture backgrounds for the whole app. 0 means none. The picture is the window background, so every screen
 * that lets the window show through (the toolbars and lists already do) gets it, and a scrim in the theme's own
 * colours keeps text readable and the look of the app unchanged.
 */
object Wallpapers {

	const val COUNT = 12
	private const val PREFS = "koma_wallpaper"
	private const val KEY = "chosen"

	fun chosen(context: Context): Int =
		context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getInt(KEY, 0).takeIf { it in 0..COUNT } ?: 0

	fun choose(context: Context, number: Int) {
		context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit { putInt(KEY, number) }
	}

	fun assetPath(number: Int) = "wallpapers/wp_$number.webp"

	fun assetUri(number: Int) = "file:///android_asset/" + assetPath(number)

	private var cachedNumber = -1
	private var cachedBitmap: Bitmap? = null

	@Synchronized
	private fun bitmap(context: Context, number: Int): Bitmap? {
		if (cachedNumber == number && cachedBitmap != null) return cachedBitmap
		val bmp = runCatching {
			val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
			context.assets.open(assetPath(number)).use { BitmapFactory.decodeStream(it, null, bounds) }
			val target = 720
			var sample = 1
			while (bounds.outWidth / (sample * 2) >= target) sample *= 2
			context.assets.open(assetPath(number)).use {
				BitmapFactory.decodeStream(it, null, BitmapFactory.Options().apply { inSampleSize = sample })
			}
		}.getOrNull()
		cachedNumber = number
		cachedBitmap = bmp
		return bmp
	}

	/** Puts the chosen picture behind [activity], or takes it away again when the person picked "none". */
	fun apply(activity: Activity) {
		val window = activity.window ?: return
		val decor = window.decorView
		val translucent = TypedValue().let {
			activity.theme.resolveAttribute(android.R.attr.windowIsTranslucent, it, true) && it.data != 0
		}
		if (translucent) return
		val number = chosen(activity)
		val applied = decor.getTag(TAG_ID) as? Int
		if (number == 0) {
			if (applied != null) {
				window.setBackgroundDrawable(
					ColorDrawable(MaterialColors.getColor(activity, android.R.attr.colorBackground, 0xFF000000.toInt())),
				)
				decor.setTag(TAG_ID, null)
			}
			return
		}
		if (applied == number) return
		val bmp = bitmap(activity, number) ?: return
		val base = MaterialColors.getColor(activity, android.R.attr.colorBackground, 0xFF000000.toInt())
		val primary = MaterialColors.getColor(activity, androidx.appcompat.R.attr.colorPrimary, 0xFFFFFFFF.toInt())
		val dark = ColorUtils.calculateLuminance(base) < 0.5
		val scrim = ColorUtils.setAlphaComponent(base, if (dark) 150 else 215)
		val tint = ColorUtils.setAlphaComponent(primary, 22)
		window.setBackgroundDrawable(WallpaperDrawable(bmp, base, scrim, tint))
		decor.setTag(TAG_ID, number)
	}

	// View.setTag needs a resource-style id (high byte >= 0x01), this one is private to us
	private const val TAG_ID = 0x7f0f_ffff

	private class WallpaperDrawable(
		private val bitmap: Bitmap,
		private val base: Int,
		private val scrim: Int,
		private val tint: Int,
	) : Drawable() {

		private val paint = Paint(Paint.FILTER_BITMAP_FLAG or Paint.ANTI_ALIAS_FLAG)
		private val matrix = Matrix()

		override fun onBoundsChange(bounds: android.graphics.Rect) {
			val scale = max(bounds.width().toFloat() / bitmap.width, bounds.height().toFloat() / bitmap.height)
			matrix.setScale(scale, scale)
			matrix.postTranslate(
				bounds.left + (bounds.width() - bitmap.width * scale) / 2f,
				bounds.top + (bounds.height() - bitmap.height * scale) / 2f,
			)
		}

		override fun draw(canvas: Canvas) {
			canvas.drawColor(base)
			canvas.drawBitmap(bitmap, matrix, paint)
			canvas.drawColor(scrim)
			canvas.drawColor(tint)
		}

		override fun setAlpha(alpha: Int) = Unit
		override fun setColorFilter(colorFilter: ColorFilter?) = Unit

		@Deprecated("Deprecated in Java")
		override fun getOpacity() = PixelFormat.OPAQUE
	}
}
