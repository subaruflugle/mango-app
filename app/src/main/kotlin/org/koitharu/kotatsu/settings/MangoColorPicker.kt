package org.koitharu.kotatsu.settings

import android.content.Context
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.view.Gravity
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.GridLayout
import android.widget.ImageView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.core.content.edit
import androidx.preference.PreferenceManager
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import org.koitharu.kotatsu.R

/** Mango: the app keeps one look (Expressive); its colour is picked from a palette here. */
object MangoColorPicker {

	const val KEY = "mango_seed_color"

	val COLORS = intArrayOf(
		0xFFF44336.toInt(), 0xFFE91E63.toInt(), 0xFFFF4081.toInt(), 0xFF9C27B0.toInt(),
		0xFF673AB7.toInt(), 0xFF7C4DFF.toInt(), 0xFF3F51B5.toInt(), 0xFF2196F3.toInt(),
		0xFF03A9F4.toInt(), 0xFF00BCD4.toInt(), 0xFF009688.toInt(), 0xFF1DE9B6.toInt(),
		0xFF4CAF50.toInt(), 0xFF8BC34A.toInt(), 0xFFCDDC39.toInt(), 0xFFFFEB3B.toInt(),
		0xFFFFC107.toInt(), 0xFFFF9800.toInt(), 0xFFFF5722.toInt(), 0xFF795548.toInt(),
		0xFF9E9E9E.toInt(), 0xFF607D8B.toInt(), 0xFFB71C1C.toInt(), 0xFF880E4F.toInt(),
		0xFF4A148C.toInt(), 0xFF1A237E.toInt(), 0xFF0D47A1.toInt(), 0xFF006064.toInt(),
		0xFF1B5E20.toInt(), 0xFF827717.toInt(), 0xFFE65100.toInt(), 0xFF3E2723.toInt(),
		0xFFFFAB91.toInt(), 0xFFF8BBD0.toInt(), 0xFFB39DDB.toInt(), 0xFF90CAF9.toInt(),
		0xFF80DEEA.toInt(), 0xFFA5D6A7.toInt(), 0xFFFFF59D.toInt(), 0xFFFFCC80.toInt(),
	)

	fun get(context: Context): Int =
		PreferenceManager.getDefaultSharedPreferences(context).getInt(KEY, 0)

	val isSupported: Boolean
		get() = Build.VERSION.SDK_INT >= Build.VERSION_CODES.S

	fun show(context: Context) {
		if (!isSupported) {
			Toast.makeText(context, R.string.mango_color_unsupported, Toast.LENGTH_LONG).show()
			return
		}
		val density = context.resources.displayMetrics.density
		val size = (44 * density).toInt()
		val margin = (6 * density).toInt()
		val current = get(context)
		val grid = GridLayout(context).apply {
			columnCount = 5
			useDefaultMargins = false
			setPadding(margin * 3, margin * 2, margin * 3, 0)
		}
		var dialog: AlertDialog? = null
		fun swatch(color: Int, isDefault: Boolean): FrameLayout {
			val frame = FrameLayout(context)
			val circle = GradientDrawable().apply {
				shape = GradientDrawable.OVAL
				if (isDefault) {
					colors = intArrayOf(0xFFF44336.toInt(), 0xFFFFEB3B.toInt(), 0xFF4CAF50.toInt(), 0xFF2196F3.toInt(), 0xFF9C27B0.toInt())
					gradientType = GradientDrawable.SWEEP_GRADIENT
				} else {
					setColor(color)
				}
				if (color == current) setStroke((3 * density).toInt(), Color.WHITE)
			}
			frame.background = circle
			if (color == current) {
				frame.addView(
					ImageView(context).apply {
						setImageResource(R.drawable.ic_check)
						setColorFilter(if (Color.luminance(color) > 0.5f && !isDefault) Color.BLACK else Color.WHITE)
					},
					FrameLayout.LayoutParams(size / 2, size / 2, Gravity.CENTER),
				)
			}
			frame.setOnClickListener {
				PreferenceManager.getDefaultSharedPreferences(context).edit { putInt(KEY, color) }
				dialog?.dismiss()
			}
			frame.layoutParams = GridLayout.LayoutParams().apply {
				width = size
				height = size
				setMargins(margin, margin, margin, margin)
			}
			return frame
		}
		grid.addView(swatch(0, isDefault = true))
		COLORS.forEach { grid.addView(swatch(it, isDefault = false)) }
		val scroll = android.widget.ScrollView(context).apply {
			addView(grid, ViewGroup.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT))
		}
		dialog = MaterialAlertDialogBuilder(context)
			.setTitle(R.string.mango_color_pick)
			.setView(scroll)
			.setNegativeButton(android.R.string.cancel, null)
			.show()
	}
}
