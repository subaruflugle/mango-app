package org.koitharu.kotatsu.extensions.runtime

import android.content.Context
import dagger.hilt.android.qualifiers.ApplicationContext
import org.koitharu.kotatsu.extensions.data.ExtensionsRepository
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import javax.inject.Inject
import javax.inject.Singleton

/** Updates the extensions kept inside the app by themselves when their repository offers a newer version. */
@Singleton
class ExtensionsAutoUpdater @Inject constructor(
	@ApplicationContext private val context: Context,
	private val repository: ExtensionsRepository,
	private val runtime: ExtensionsRuntime,
) {

	private var lastRun = 0L
	private val mutex = Mutex()

	/** Returns true when something was updated. At most once in a few hours, and never twice at the same time. */
	suspend fun run(): Boolean = mutex.withLock {
		runLocked()
	}

	private suspend fun runLocked(): Boolean {
		val now = System.currentTimeMillis()
		if (now - lastRun < MIN_INTERVAL) return false
		lastRun = now
		val mine = PrivateExtensions.all(context).associate {
			it.packageName to (PrivateExtensions.version(context, it.packageName) ?: 0L)
		}
		if (mine.isEmpty()) return false
		var changed = false
		for (repo in repository.loadAll()) {
			for (ext in repo.extensions) {
				val have = mine[ext.pkg] ?: continue
				if (ext.versionCode > have) {
					val ok = runCatching { runtime.installApk(repository.downloadApk(ext)) }.isSuccess
					if (ok) changed = true
				}
			}
		}
		return changed
	}

	private companion object {
		const val MIN_INTERVAL = 3L * 60 * 60 * 1000
	}
}
