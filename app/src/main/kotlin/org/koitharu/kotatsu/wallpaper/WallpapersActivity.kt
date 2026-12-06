package org.koitharu.kotatsu.wallpaper

import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.core.graphics.Insets
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.isVisible
import androidx.core.view.updatePadding
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.RecyclerView
import coil3.ImageLoader
import coil3.request.ImageRequest
import coil3.request.target
import dagger.hilt.android.AndroidEntryPoint
import org.koitharu.kotatsu.R
import org.koitharu.kotatsu.core.ui.BaseActivity
import org.koitharu.kotatsu.databinding.ActivityWallpapersBinding
import org.koitharu.kotatsu.databinding.ItemWallpaperBinding
import javax.inject.Inject

/** Koma: "Wallpapers" in the appearance settings: no wallpaper, then wallpaper 1, 2, 3... Picking one applies it at once. */
@AndroidEntryPoint
class WallpapersActivity : BaseActivity<ActivityWallpapersBinding>() {

	@Inject
	lateinit var coil: ImageLoader

	private val adapter = Adapter()

	override fun onCreate(savedInstanceState: Bundle?) {
		super.onCreate(savedInstanceState)
		setContentView(ActivityWallpapersBinding.inflate(layoutInflater))
		setDisplayHomeAsUp(isEnabled = true, showUpAsClose = false)
		setTitle(R.string.koma_wallpapers)
		viewBinding.recyclerView.layoutManager = GridLayoutManager(this, 2)
		viewBinding.recyclerView.adapter = adapter
	}

	override fun onApplyWindowInsets(v: View, insets: WindowInsetsCompat): WindowInsetsCompat {
		val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars())
		viewBinding.appbar.updatePadding(left = bars.left, right = bars.right)
		viewBinding.recyclerView.updatePadding(left = bars.left, right = bars.right, bottom = bars.bottom)
		return WindowInsetsCompat.Builder(insets)
			.setInsets(WindowInsetsCompat.Type.systemBars(), Insets.NONE)
			.build()
	}

	private fun pick(number: Int) {
		Wallpapers.choose(this, number)
		Wallpapers.apply(this)
		adapter.notifyDataSetChanged()
	}

	private inner class Adapter : RecyclerView.Adapter<Holder>() {

		override fun getItemCount() = Wallpapers.COUNT + 1

		override fun onCreateViewHolder(parent: ViewGroup, viewType: Int) =
			Holder(ItemWallpaperBinding.inflate(LayoutInflater.from(parent.context), parent, false))

		override fun onBindViewHolder(holder: Holder, position: Int) = holder.bind(position)
	}

	private inner class Holder(private val b: ItemWallpaperBinding) : RecyclerView.ViewHolder(b.root) {

		fun bind(number: Int) {
			val none = number == 0
			b.imageViewNone.isVisible = none
			b.imageViewPreview.isVisible = !none
			if (none) {
				b.imageViewPreview.setImageDrawable(null)
				b.textViewName.setText(R.string.koma_wallpaper_none)
			} else {
				coil.enqueue(
					ImageRequest.Builder(b.root.context).data(Wallpapers.assetUri(number)).target(b.imageViewPreview).build(),
				)
				b.textViewName.text = getString(R.string.koma_wallpaper_n, number)
			}
			val selected = Wallpapers.chosen(this@WallpapersActivity) == number
			b.imageViewCheck.isVisible = selected
			b.card.isChecked = selected
			b.card.strokeWidth = if (selected) (3 * resources.displayMetrics.density).toInt() else 0
			b.root.setOnClickListener { pick(number) }
		}
	}
}
