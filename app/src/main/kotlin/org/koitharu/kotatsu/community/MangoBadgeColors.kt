package org.koitharu.kotatsu.community

import android.widget.TextView
import org.koitharu.kotatsu.R

/** Mango: the admin in red, yearly Pro in gold, monthly Pro in green. */
object MangoBadgeColors {

	fun of(badge: String?): Int? = when (badge) {
		"admin" -> 0xFFE53935.toInt()
		"yearly" -> 0xFFFFC107.toInt()
		"monthly" -> 0xFF43A047.toInt()
		else -> null
	}

	/** The verified mark shown next to a name, like on WhatsApp. */
	fun verifiedIcon(badge: String?): Int = when (badge) {
		"admin" -> R.drawable.ic_mango_verified_red
		"yearly" -> R.drawable.ic_mango_verified_yellow
		"monthly" -> R.drawable.ic_mango_verified_green
		else -> 0
	}

	fun setVerified(view: TextView, badge: String?) {
		view.setCompoundDrawablesRelativeWithIntrinsicBounds(0, 0, verifiedIcon(badge), 0)
	}
}
