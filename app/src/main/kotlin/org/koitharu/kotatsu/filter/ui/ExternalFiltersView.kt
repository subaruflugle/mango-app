package org.koitharu.kotatsu.filter.ui

import android.content.Context
import android.graphics.Typeface
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.widget.AdapterView
import android.widget.ArrayAdapter
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.Spinner
import android.widget.TextView
import com.google.android.material.checkbox.MaterialCheckBox
import org.koitharu.kotatsu.extensions.runtime.FilterNode
import org.koitharu.kotatsu.parsers.model.MangaTag

/**
 * Mango: the filters of a Mihon-style source drawn the way Mihon draws them: its headers, separators, groups that
 * open and close, check boxes, three-state boxes, selects, sort and text fields, all in the source's own order.
 * What is chosen is held as tags, which the list turns back into the source's filter list.
 */
class ExternalFiltersView(context: Context) : LinearLayout(context) {

	var onChange: ((Set<MangaTag>, Set<MangaTag>) -> Unit)? = null
	var onReset: (() -> Unit)? = null

	private var nodes: List<FilterNode> = emptyList()
	private var error: String? = null
	private var include: Set<MangaTag> = emptySet()
	private var exclude: Set<MangaTag> = emptySet()
	private val open = HashSet<String>()
	private var rendering = false

	init {
		orientation = VERTICAL
	}

	fun setNodes(value: List<FilterNode>) {
		nodes = value
		error = null
		render()
	}

	fun setError(message: String) {
		error = message
		render()
	}

	fun setSelection(inc: Set<MangaTag>, exc: Set<MangaTag>) {
		if (inc == include && exc == exclude) return
		include = inc
		exclude = exc
		render()
	}

	private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

	private fun commit(inc: Set<MangaTag>, exc: Set<MangaTag>) {
		include = inc
		exclude = exc
		onChange?.invoke(inc, exc)
		render()
	}

	private fun render() {
		rendering = true
		try {
			build()
		} finally {
			rendering = false
		}
	}

	private fun build() {
		removeAllViews()
		error?.let { addView(label(it, bold = false)) }
		if (nodes.isEmpty() && error == null) {
			addView(label("فلاتر المصدر بتظهر بعد ما تفتح قايمته", bold = false))
			return
		}
		addView(
			TextView(context).apply {
				text = "إعادة ضبط الفلاتر"
				setPadding(dp(8), dp(10), dp(8), dp(10))
				isClickable = true
				setOnClickListener { onReset?.invoke() }
			},
		)
		nodes.forEach { addNode(this, it) }
	}

	private fun label(text: String, bold: Boolean) = TextView(context).apply {
		this.text = text
		setPadding(dp(8), dp(12), dp(8), dp(4))
		if (bold) setTypeface(typeface, Typeface.BOLD)
	}

	private fun addNode(parent: LinearLayout, node: FilterNode) {
		when (node) {
			is FilterNode.Header -> parent.addView(label(node.title, bold = true))
			is FilterNode.Separator -> parent.addView(
				View(context).apply { setBackgroundColor(0x33888888) },
				LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(1)).apply { setMargins(dp(8), dp(8), dp(8), dp(8)) },
			)

			is FilterNode.Check -> parent.addView(
				MaterialCheckBox(context).apply {
					text = node.tag.title
					isChecked = node.tag in include
					setOnCheckedChangeListener { _, checked ->
						commit(if (checked) include + node.tag else include - node.tag, exclude - node.tag)
					}
				},
			)

			is FilterNode.Tri -> parent.addView(
				TextView(context).apply {
					val inc = node.tag in include
					val exc = node.tag in exclude
					text = (if (inc) "✔  " else if (exc) "✖  " else "☐  ") + node.tag.title
					textSize = 16f
					setPadding(dp(14), dp(10), dp(8), dp(10))
					isClickable = true
					setOnClickListener {
						when {
							inc -> commit(include - node.tag, exclude + node.tag)
							exc -> commit(include - node.tag, exclude - node.tag)
							else -> commit(include + node.tag, exclude - node.tag)
						}
					}
				},
			)

			is FilterNode.Group -> {
				val isOpen = node.title in open
				parent.addView(
					TextView(context).apply {
						text = (if (isOpen) "▾  " else "◂  ") + node.title
						setTypeface(typeface, Typeface.BOLD)
						setPadding(dp(8), dp(12), dp(8), dp(8))
						isClickable = true
						setOnClickListener {
							if (!open.add(node.title)) open.remove(node.title)
							render()
						}
					},
				)
				if (isOpen) {
					val box = LinearLayout(context).apply { orientation = VERTICAL }
					node.children.forEach { addNode(box, it) }
					parent.addView(box)
				}
			}

			is FilterNode.Select -> {
				parent.addView(label(node.title, bold = false))
				val current = node.tags.indexOfFirst { it in include }.takeIf { it >= 0 } ?: node.default
				parent.addView(
					Spinner(context).apply {
						adapter = ArrayAdapter(context, android.R.layout.simple_spinner_dropdown_item, node.labels)
						setSelection(current, false)
						onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
							override fun onItemSelected(p: AdapterView<*>?, v: View?, position: Int, id: Long) {
								if (position == current) return
								val cleared = include - node.tags.toSet()
								commit(if (position == node.default) cleared else cleared + node.tags[position], exclude)
							}

							override fun onNothingSelected(p: AdapterView<*>?) = Unit
						}
					},
				)
			}

			is FilterNode.Sort -> {
				parent.addView(label(node.title, bold = false))
				val all = (node.desc + node.asc).toSet()
				val chosenDesc = node.desc.indexOfFirst { it in include }
				val chosenAsc = node.asc.indexOfFirst { it in include }
				val current = if (chosenDesc >= 0) chosenDesc + 1 else if (chosenAsc >= 0) chosenAsc + 1 else 0
				val ascending = chosenAsc >= 0
				val row = LinearLayout(context).apply { orientation = HORIZONTAL }
				row.addView(
					Spinner(context).apply {
						adapter = ArrayAdapter(context, android.R.layout.simple_spinner_dropdown_item, listOf("الافتراضي") + node.labels)
						setSelection(current, false)
						onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
							override fun onItemSelected(p: AdapterView<*>?, v: View?, position: Int, id: Long) {
								if (position == current) return
								val cleared = include - all
								commit(
									if (position == 0) cleared else cleared + (if (ascending) node.asc else node.desc)[position - 1],
									exclude,
								)
							}

							override fun onNothingSelected(p: AdapterView<*>?) = Unit
						}
					},
					LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f),
				)
				if (current > 0) {
					row.addView(
						TextView(context).apply {
							text = if (ascending) "تصاعدي ↑" else "تنازلي ↓"
							setPadding(dp(12), dp(10), dp(12), dp(10))
							isClickable = true
							setOnClickListener {
								val cleared = include - all
								commit(cleared + (if (ascending) node.desc else node.asc)[current - 1], exclude)
							}
						},
					)
				}
				parent.addView(row)
			}

			is FilterNode.Text -> {
				val prefix = "t:${node.index}:"
				val existing = include.firstOrNull { it.key.startsWith(prefix) }
				parent.addView(label(node.title, bold = false))
				parent.addView(
					EditText(context).apply {
						setText(existing?.title.orEmpty())
						setSingleLine()
						imeOptions = EditorInfo.IME_ACTION_DONE
						fun save() {
							if (rendering) return
							val text = text.toString().trim()
							val cleared = include.filterTo(HashSet()) { !it.key.startsWith(prefix) }
							val next = if (text.isEmpty()) cleared else cleared + MangaTag(text, prefix + text, node.source)
							if (next != include) commit(next, exclude)
						}
						setOnEditorActionListener { _, action, _ ->
							if (action == EditorInfo.IME_ACTION_DONE) { save(); true } else false
						}
						setOnFocusChangeListener { _, hasFocus -> if (!hasFocus) save() }
					},
				)
			}
		}
	}
}
