package org.koitharu.kotatsu.extensions.runtime

import eu.kanade.tachiyomi.source.model.Filter
import eu.kanade.tachiyomi.source.model.FilterList
import org.koitharu.kotatsu.parsers.model.MangaListFilter
import org.koitharu.kotatsu.parsers.model.MangaTag

/**
 * Mango: shows the filters of a Mihon / Tachiyomi source (genres, selects, sort) as tags in Mango's filter sheet,
 * and turns the chosen tags back into the source's filter list.
 *
 * Tag keys point at the filter by its position: "g:<filter>:<item>" an item of a group, "c:<filter>" a check box
 * or tri-state, "s:<filter>:<option>" an option of a select, "o:<filter>:<option>:<a|d>" a sort order.
 */
internal object TachiyomiFilters {

	fun toTags(filters: FilterList, source: TachiyomiMangaSource): Set<MangaTag> {
		val tags = LinkedHashSet<MangaTag>()
		filters.forEachIndexed { fi, filter ->
			when (filter) {
				is Filter.Group<*> -> filter.state.forEachIndexed { ii, item ->
					if (item is Filter.CheckBox || item is Filter.TriState) {
						tags += MangaTag(title = (item as Filter<*>).name, key = "g:$fi:$ii", source = source)
					} else if (item is Filter.Select<*>) {
						item.values.forEachIndexed { oi, v ->
							if (oi > 0) tags += MangaTag("${item.name}: $v", "gs:$fi:$ii:$oi", source)
						}
					}
				}

				is Filter.CheckBox, is Filter.TriState ->
					tags += MangaTag(title = filter.name, key = "c:$fi", source = source)

				is Filter.Select<*> -> filter.values.forEachIndexed { oi, v ->
					// the first option is usually "any"
					if (oi > 0) tags += MangaTag(title = "${filter.name}: $v", key = "s:$fi:$oi", source = source)
				}

				is Filter.Sort -> filter.values.forEachIndexed { oi, v ->
					tags += MangaTag(title = "${filter.name}: $v ↓", key = "o:$fi:$oi:d", source = source)
					tags += MangaTag(title = "${filter.name}: $v ↑", key = "o:$fi:$oi:a", source = source)
				}

				else -> Unit
			}
		}
		return tags
	}

	/** Sets the states of [filters] from the tags chosen in [filter]; returns false when no tag applies. */
	fun apply(filters: FilterList, filter: MangaListFilter): Boolean {
		var applied = false
		// genre tags from a title's details carry the genre name; they are found by name among the filters
		val byName by lazy { toTags(filters, TachiyomiMangaSource(0)).associateBy { it.title.lowercase() } }
		fun keyOf(tag: MangaTag) = if (tag.key.matches(KEY)) tag.key else byName[tag.title.lowercase()]?.key
		val include = filter.tags.mapNotNull(::keyOf)
		val exclude = filter.tagsExclude.mapNotNull(::keyOf)
		fun mark(key: String, isInclude: Boolean) {
			val p = key.split(':')
			val target = p.getOrNull(1)?.toIntOrNull()?.let { filters.getOrNull(it) } ?: return
			when (p[0]) {
				"g" -> {
					val item = (target as? Filter.Group<*>)?.state?.getOrNull(p[2].toInt()) ?: return
					applied = setState(item, isInclude) || applied
				}

				"gs" -> {
					val item = (target as? Filter.Group<*>)?.state?.getOrNull(p[2].toInt()) as? Filter.Select<*> ?: return
					if (isInclude) {
						item.state = p[3].toInt()
						applied = true
					}
				}

				"c" -> applied = setState(target, isInclude) || applied
				"s" -> if (isInclude && target is Filter.Select<*>) {
					target.state = p[2].toInt()
					applied = true
				}

				"o" -> if (isInclude && target is Filter.Sort) {
					target.state = Filter.Sort.Selection(p[2].toInt(), p[3] == "a")
					applied = true
				}
			}
		}
		include.forEach { mark(it, true) }
		exclude.forEach { mark(it, false) }
		return applied
	}

	private val KEY = Regex("^(g|gs|c|s|o):\\d.*")

	private fun setState(item: Any?, isInclude: Boolean): Boolean = when (item) {
		is Filter.TriState -> {
			item.state = if (isInclude) Filter.TriState.STATE_INCLUDE else Filter.TriState.STATE_EXCLUDE
			true
		}

		is Filter.CheckBox -> {
			item.state = isInclude
			isInclude
		}

		else -> false
	}
}
