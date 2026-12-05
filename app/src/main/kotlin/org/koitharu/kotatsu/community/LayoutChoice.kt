package org.koitharu.kotatsu.community

import android.content.Context

/** Koma: remembers, per screen, whether the person wants a grid or a single column. */
object LayoutChoice {

	private const val PREFS = "koma_layout"

	fun isGrid(context: Context, screen: String): Boolean =
		context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getBoolean(screen, false)

	fun set(context: Context, screen: String, grid: Boolean) {
		context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putBoolean(screen, grid).apply()
	}
}
