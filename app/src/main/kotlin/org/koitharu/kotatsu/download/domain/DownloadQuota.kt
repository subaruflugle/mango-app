package org.koitharu.kotatsu.download.domain

import android.content.Context
import androidx.core.content.edit
import java.time.LocalDate

/**
 * Mango: how many chapters can be downloaded in a day. 70 for everyone, twice that on a monthly plan,
 * ten times on a yearly one. The count starts over at midnight (device time).
 */
object DownloadQuota {

	const val BASE = 70
	private const val UNLIMITED = Int.MAX_VALUE

	fun limit(context: Context): Int {
		val account = context.getSharedPreferences("mango_account", Context.MODE_PRIVATE)
		if (account.getBoolean("admin", false)) return UNLIMITED
		val pro = account.getBoolean("pro", false) && account.getLong("until", 0L) > System.currentTimeMillis()
		if (!pro) return BASE
		return when (account.getString("plan", null)) {
			"yearly" -> BASE * 10
			"monthly" -> BASE * 2
			else -> BASE
		}
	}

	fun used(context: Context): Int {
		val prefs = context.getSharedPreferences("koma_download_quota", Context.MODE_PRIVATE)
		return if (prefs.getString("day", null) == LocalDate.now().toString()) prefs.getInt("count", 0) else 0
	}

	fun remaining(context: Context): Int {
		val limit = limit(context)
		return if (limit == UNLIMITED) UNLIMITED else (limit - used(context)).coerceAtLeast(0)
	}

	@Synchronized
	fun add(context: Context, chapters: Int) {
		if (chapters <= 0) return
		val prefs = context.getSharedPreferences("koma_download_quota", Context.MODE_PRIVATE)
		val today = LocalDate.now().toString()
		val count = if (prefs.getString("day", null) == today) prefs.getInt("count", 0) else 0
		prefs.edit {
			putString("day", today)
			putInt("count", count + chapters)
		}
	}
}
