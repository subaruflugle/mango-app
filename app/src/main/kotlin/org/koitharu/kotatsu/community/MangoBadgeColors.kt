package org.koitharu.kotatsu.community

/** Mango: the admin in red, yearly Pro in gold, monthly Pro in green. */
object MangoBadgeColors {

	fun of(badge: String?): Int? = when (badge) {
		"admin" -> 0xFFE53935.toInt()
		"yearly" -> 0xFFFFC107.toInt()
		"monthly" -> 0xFF43A047.toInt()
		else -> null
	}
}
