package org.koitharu.kotatsu.local.data

import android.content.Context
import org.koitharu.kotatsu.account.MangoAccount

/**
 * Downloads are files on the phone, shared by whoever uses it. This remembers which account each one
 * belongs to, so every account sees only its own. A download seen while nobody is signed in belongs to everyone.
 */
class LocalOwners(context: Context) {

	private val prefs = context.getSharedPreferences("koma_local_owners", Context.MODE_PRIVATE)

	fun allows(name: String): Boolean {
		val me = MangoAccount.ownerNow
		val owner = prefs.getString(name, null)
		if (owner == null) {
			prefs.edit().putString(name, me).apply()
			return true
		}
		return owner.isEmpty() || owner == me
	}
}
