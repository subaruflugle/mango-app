package org.koitharu.kotatsu.local.data

import android.content.Context
import org.koitharu.kotatsu.account.MangoAccount

/**
 * Downloads are files on the phone, shared by whoever uses it. This remembers which account each one
 * belongs to, so every account sees only its own. A download seen while nobody is signed in belongs to everyone.
 */
class LocalOwners(context: Context) {

	private val prefs = context.getSharedPreferences("koma_local_owners2", Context.MODE_PRIVATE)

	fun allows(name: String): Boolean = check(name)

	/** A download in the downloads list, told apart by its work id. */
	fun allowsWork(id: String, tagOwner: String?): Boolean = check("w:$id", tagOwner)

	companion object {

		/** Marks which account started a download; the downloads list shows each account its own. */
		const val OWNER_TAG = "owner:"
	}

	private fun check(name: String, known: String? = null): Boolean {
		val me = MangoAccount.ownerNow
		val owner = known ?: prefs.getString(name, null)
		if (owner == null) {
			prefs.edit().putString(name, me).apply()
			return true
		}
		return owner.isEmpty() || owner == me
	}
}
