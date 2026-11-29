package org.koitharu.kotatsu.extensions.runtime

import org.koitharu.kotatsu.parsers.model.MangaSource

/**
 * Mango: a source that comes from an installed Mihon / Tachiyomi extension, saved as "tachiyomi:<source id>" so
 * history, favourites and downloads keep pointing at it.
 */
data class TachiyomiMangaSource(val sourceId: Long) : MangaSource {

	override val name: String
		get() = PREFIX + sourceId

	companion object {

		const val PREFIX = "tachiyomi:"

		fun fromName(name: String): TachiyomiMangaSource? =
			name.takeIf { it.startsWith(PREFIX) }?.removePrefix(PREFIX)?.toLongOrNull()?.let(::TachiyomiMangaSource)
	}
}
