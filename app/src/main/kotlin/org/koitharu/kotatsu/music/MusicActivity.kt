package org.koitharu.kotatsu.music

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.ColorStateList
import android.os.Build
import android.os.Bundle
import android.util.TypedValue
import android.view.Gravity
import android.view.Menu
import android.view.MenuItem
import android.view.View
import android.view.ViewGroup
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.content.ContextCompat
import androidx.core.graphics.Insets
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.isVisible
import androidx.core.view.updatePadding
import androidx.core.widget.ImageViewCompat
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.color.MaterialColors
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.tabs.TabLayout
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.koitharu.kotatsu.R
import org.koitharu.kotatsu.core.ui.BaseActivity
import org.koitharu.kotatsu.databinding.ActivityMangoListBinding

/** Koma: the music library: all the songs on the phone, the favourites and the playlists. */
@AndroidEntryPoint
class MusicActivity : BaseActivity<ActivityMangoListBinding>() {

	private class PlaylistRow(val name: String, val count: Int)

	private val adapter = Adapter()
	private var all: List<Song> = emptyList()
	private var tab = 0
	private var openPlaylist: String? = null
	private var granted = false
	private val back = object : OnBackPressedCallback(false) {
		override fun handleOnBackPressed() {
			openPlaylist = null
			render()
		}
	}
	private val permission = registerForActivityResult(ActivityResultContracts.RequestPermission()) { ok ->
		granted = ok
		if (ok) load() else render()
	}

	override fun onCreate(savedInstanceState: Bundle?) {
		super.onCreate(savedInstanceState)
		setContentView(ActivityMangoListBinding.inflate(layoutInflater))
		setDisplayHomeAsUp(isEnabled = true, showUpAsClose = false)
		title = "المشغل الموسيقي"
		onBackPressedDispatcher.addCallback(this, back)
		viewBinding.recyclerView.adapter = adapter
		val tabs = TabLayout(this)
		listOf("كل الأغاني", "المفضلة", "القوائم").forEach { tabs.addTab(tabs.newTab().setText(it)) }
		tabs.addOnTabSelectedListener(object : TabLayout.OnTabSelectedListener {
			override fun onTabSelected(t: TabLayout.Tab) {
				tab = t.position
				openPlaylist = null
				render()
			}

			override fun onTabUnselected(t: TabLayout.Tab) = Unit

			override fun onTabReselected(t: TabLayout.Tab) = Unit
		})
		viewBinding.appbar.addView(tabs)
		val needed = if (Build.VERSION.SDK_INT >= 33) Manifest.permission.READ_MEDIA_AUDIO else Manifest.permission.READ_EXTERNAL_STORAGE
		granted = ContextCompat.checkSelfPermission(this, needed) == PackageManager.PERMISSION_GRANTED
		if (granted) load() else permission.launch(needed)
	}

	override fun onResume() {
		super.onResume()
		if (granted) render()
	}

	override fun onCreateOptionsMenu(menu: Menu): Boolean {
		menu.add(0, MENU_NEW, 0, "قائمة جديدة").setShowAsAction(MenuItem.SHOW_AS_ACTION_NEVER)
		menu.add(0, MENU_NOW, 1, "التشغيل الحالي").setShowAsAction(MenuItem.SHOW_AS_ACTION_NEVER)
		return super.onCreateOptionsMenu(menu)
	}

	override fun onOptionsItemSelected(item: MenuItem): Boolean = when (item.itemId) {
		MENU_NEW -> {
			MusicDialogs.newPlaylist(this) { tab = 2; render() }
			true
		}

		MENU_NOW -> {
			startActivity(Intent(this, MusicPlayerActivity::class.java))
			true
		}

		else -> super.onOptionsItemSelected(item)
	}

	override fun onApplyWindowInsets(v: View, insets: WindowInsetsCompat): WindowInsetsCompat {
		val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars())
		val pad = resources.getDimensionPixelOffset(R.dimen.list_spacing_normal)
		viewBinding.appbar.updatePadding(left = bars.left, top = bars.top, right = bars.right)
		viewBinding.recyclerView.updatePadding(left = bars.left + pad, right = bars.right + pad, bottom = bars.bottom + pad)
		return WindowInsetsCompat.Builder(insets).setInsets(WindowInsetsCompat.Type.systemBars(), Insets.NONE).build()
	}

	private fun load() {
		lifecycleScope.launch {
			all = withContext(Dispatchers.IO) { runCatching { MusicStore.songs(this@MusicActivity) }.getOrDefault(emptyList()) }
			render()
		}
	}

	private fun render() {
		back.isEnabled = openPlaylist != null
		val favorites = MusicStore.favorites(this)
		val items: List<Any> = when {
			tab == 0 -> all
			tab == 1 -> all.filter { it.id in favorites }
			openPlaylist != null -> MusicStore.playlists(this)[openPlaylist].orEmpty().mapNotNull { id -> all.find { it.id == id } }
			else -> MusicStore.playlists(this).map { PlaylistRow(it.key, it.value.size) }
		}
		title = openPlaylist ?: "المشغل الموسيقي"
		adapter.submit(items, favorites)
		viewBinding.textViewEmpty.isVisible = items.isEmpty()
		viewBinding.textViewEmpty.text = when {
			!granted -> "اسمح للتطبيق بالوصول للموسيقى من إعدادات الموبايل"
			tab == 1 -> "ضيف أغاني للمفضلة بالقلب"
			tab == 2 && openPlaylist == null -> "مفيش قوائم. من القائمة (⋮) اعمل قائمة جديدة"
			else -> "مفيش أغاني"
		}
	}

	private fun play(songs: List<Song>, song: Song) {
		MusicPlayer.play(this, songs, songs.indexOf(song).coerceAtLeast(0))
		startActivity(Intent(this, MusicPlayerActivity::class.java))
	}

	private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

	private inner class Adapter : RecyclerView.Adapter<Adapter.Holder>() {

		private var items: List<Any> = emptyList()
		private var favorites: Set<Long> = emptySet()

		fun submit(list: List<Any>, favs: Set<Long>) {
			items = list
			favorites = favs
			notifyDataSetChanged()
		}

		inner class Holder(val row: LinearLayout, val icon: ImageView, val title: TextView, val sub: TextView, val heart: ImageButton, val more: ImageButton) :
			RecyclerView.ViewHolder(row)

		private fun button(icon: Int): ImageButton {
			val b = ImageButton(this@MusicActivity)
			b.setImageResource(icon)
			val value = TypedValue()
			theme.resolveAttribute(android.R.attr.selectableItemBackgroundBorderless, value, true)
			b.setBackgroundResource(value.resourceId)
			b.layoutParams = LinearLayout.LayoutParams(dp(44), dp(44))
			return b
		}

		override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): Holder {
			val row = LinearLayout(this@MusicActivity)
			row.orientation = LinearLayout.HORIZONTAL
			row.gravity = Gravity.CENTER_VERTICAL
			row.setPadding(dp(8), dp(6), dp(4), dp(6))
			val value = TypedValue()
			theme.resolveAttribute(android.R.attr.selectableItemBackground, value, true)
			row.setBackgroundResource(value.resourceId)
			row.layoutParams = RecyclerView.LayoutParams(-1, -2)
			val icon = ImageView(this@MusicActivity)
			icon.setImageResource(R.drawable.ic_koma_note)
			row.addView(icon, LinearLayout.LayoutParams(dp(36), dp(36)).apply { marginEnd = dp(12) })
			val texts = LinearLayout(this@MusicActivity)
			texts.orientation = LinearLayout.VERTICAL
			val title = TextView(this@MusicActivity).apply { textSize = 16f; maxLines = 1; ellipsize = android.text.TextUtils.TruncateAt.END }
			val sub = TextView(this@MusicActivity).apply { textSize = 12f; alpha = 0.7f; maxLines = 1 }
			texts.addView(title)
			texts.addView(sub)
			row.addView(texts, LinearLayout.LayoutParams(0, -2, 1f))
			val heart = button(R.drawable.ic_koma_heart_outline)
			val more = button(R.drawable.ic_koma_more)
			row.addView(heart)
			row.addView(more)
			val onSurface = MaterialColors.getColor(row, com.google.android.material.R.attr.colorOnSurface)
			ImageViewCompat.setImageTintList(icon, ColorStateList.valueOf(onSurface))
			ImageViewCompat.setImageTintList(more, ColorStateList.valueOf(onSurface))
			return Holder(row, icon, title, sub, heart, more)
		}

		override fun getItemCount() = items.size

		override fun onBindViewHolder(holder: Holder, position: Int) {
			val item = items[position]
			val onSurface = MaterialColors.getColor(holder.row, com.google.android.material.R.attr.colorOnSurface)
			val primary = MaterialColors.getColor(holder.row, com.google.android.material.R.attr.colorPrimary)
			if (item is PlaylistRow) {
				holder.title.text = item.name
				holder.sub.text = "${item.count} أغنية"
				holder.heart.isVisible = false
				holder.more.setImageResource(R.drawable.ic_koma_more)
				holder.row.setOnClickListener {
					openPlaylist = item.name
					render()
				}
				holder.row.setOnLongClickListener {
					askDelete(item.name)
					true
				}
				holder.more.setOnClickListener { askDelete(item.name) }
				return
			}
			val song = item as Song
			val songs = items.filterIsInstance<Song>()
			val fav = song.id in favorites
			holder.title.text = song.title
			holder.sub.text = listOf(song.artist, MusicDialogs.time(song.duration)).filter { it.isNotEmpty() }.joinToString(" · ")
			holder.heart.isVisible = true
			holder.heart.setImageResource(if (fav) R.drawable.ic_koma_heart else R.drawable.ic_koma_heart_outline)
			ImageViewCompat.setImageTintList(holder.heart, ColorStateList.valueOf(if (fav) primary else onSurface))
			holder.heart.setOnClickListener {
				MusicStore.toggleFavorite(this@MusicActivity, song.id)
				render()
			}
			holder.row.setOnClickListener { play(songs, song) }
			holder.row.setOnLongClickListener {
				MusicDialogs.addToPlaylist(this@MusicActivity, song)
				true
			}
			holder.more.setOnClickListener {
				val inPlaylist = openPlaylist
				val labels = if (inPlaylist != null) arrayOf("أضف إلى قائمة", "إزالة من القائمة") else arrayOf("أضف إلى قائمة")
				MaterialAlertDialogBuilder(this@MusicActivity)
					.setTitle(song.title)
					.setItems(labels) { _, which ->
						if (which == 0) {
							MusicDialogs.addToPlaylist(this@MusicActivity, song)
						} else if (inPlaylist != null) {
							MusicStore.removeFromPlaylist(this@MusicActivity, inPlaylist, song.id)
							render()
						}
					}
					.show()
			}
		}
	}

	private fun askDelete(name: String) {
		MaterialAlertDialogBuilder(this)
			.setTitle("حذف القائمة \"$name\"؟")
			.setPositiveButton("حذف") { _, _ ->
				MusicStore.deletePlaylist(this, name)
				render()
			}
			.setNegativeButton("إلغاء", null)
			.show()
	}

	private companion object {

		const val MENU_NEW = 1
		const val MENU_NOW = 2
	}
}
