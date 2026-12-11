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

	/**
	 * The filters laid out as the source made them, in its order, with its headers and groups, to be drawn as Mihon
	 * draws them. Every choice is a tag with the same keys [apply] reads.
	 */
	fun describe(filters: FilterList, source: TachiyomiMangaSource): List<FilterNode> {
		val out = ArrayList<FilterNode>()
		fun select(name: String, values: Array<*>, def: Int, key: (Int) -> String): FilterNode.Select =
			FilterNode.Select(
				title = name,
				labels = values.map { it.toString() },
				tags = values.indices.map { MangaTag(title = "$name: ${values[it]}", key = key(it), source = source) },
				default = def.coerceIn(0, (values.size - 1).coerceAtLeast(0)),
			)
		filters.forEachIndexed { fi, filter ->
			when (filter) {
				is Filter.Header -> out += FilterNode.Header(filter.name)
				is Filter.Separator -> out += FilterNode.Separator
				is Filter.CheckBox -> out += FilterNode.Check(MangaTag(filter.name, "c:$fi", source))
				is Filter.TriState -> out += FilterNode.Tri(MangaTag(filter.name, "c:$fi", source))
				is Filter.Select<*> -> out += select(filter.name, filter.values, filter.state) { "s:$fi:$it" }
				is Filter.Sort -> out += FilterNode.Sort(
					title = filter.name,
					labels = filter.values.toList(),
					desc = filter.values.indices.map { MangaTag("${filter.name}: ${filter.values[it]} ↓", "o:$fi:$it:d", source) },
					asc = filter.values.indices.map { MangaTag("${filter.name}: ${filter.values[it]} ↑", "o:$fi:$it:a", source) },
				)

				is Filter.Text -> out += FilterNode.Text(filter.name, fi, source)
				is Filter.Group<*> -> {
					val children = ArrayList<FilterNode>()
					filter.state.forEachIndexed { ii, item ->
						when (item) {
							is Filter.CheckBox -> children += FilterNode.Check(MangaTag(item.name, "g:$fi:$ii", source))
							is Filter.TriState -> children += FilterNode.Tri(MangaTag(item.name, "g:$fi:$ii", source))
							is Filter.Select<*> -> children += select(item.name, item.values, item.state) { "gs:$fi:$ii:$it" }
							else -> Unit
						}
					}
					if (children.isNotEmpty()) out += FilterNode.Group(filter.name, children)
				}

				else -> Unit
			}
		}
		return out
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
			val p = if (key.startsWith("t:")) key.split(':', limit = 3) else key.split(':')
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
				"t" -> if (isInclude && target is Filter.Text) {
					target.state = p.getOrElse(2) { "" }
					applied = true
				}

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

	private val KEY = Regex("^(g|gs|c|s|o|t):\\d.*")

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

/** One thing in a source's filter list, ready to be drawn. */
sealed interface FilterNode {
	data class Header(val title: String) : FilterNode
	data object Separator : FilterNode
	data class Group(val title: String, val children: List<FilterNode>) : FilterNode
	data class Check(val tag: MangaTag) : FilterNode
	data class Tri(val tag: MangaTag) : FilterNode
	data class Select(val title: String, val labels: List<String>, val tags: List<MangaTag>, val default: Int) : FilterNode
	data class Sort(val title: String, val labels: List<String>, val desc: List<MangaTag>, val asc: List<MangaTag>) : FilterNode
	data class Text(val title: String, val index: Int, val source: TachiyomiMangaSource) : FilterNode
}
