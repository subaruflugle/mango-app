package org.koitharu.kotatsu.music

import android.Manifest
import android.content.pm.PackageManager
import android.content.res.ColorStateList
import android.graphics.Typeface
import android.media.audiofx.Visualizer
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.widget.HorizontalScrollView
import android.widget.ImageButton
import android.widget.LinearLayout
import android.widget.SeekBar
import android.widget.TextView
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.content.ContextCompat
import androidx.core.graphics.Insets
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.updatePadding
import androidx.core.widget.ImageViewCompat
import com.google.android.material.chip.Chip
import com.google.android.material.chip.ChipGroup
import com.google.android.material.color.MaterialColors
import com.google.android.material.slider.Slider
import dagger.hilt.android.AndroidEntryPoint
import org.koitharu.kotatsu.R
import org.koitharu.kotatsu.core.ui.BaseActivity
import org.koitharu.kotatsu.databinding.ActivityKomaPlayerBinding

/** Koma: the song screen: the frequency display, the controls, repeat, favourites, playlists and the volume (to 300%). */
@AndroidEntryPoint
class MusicPlayerActivity : BaseActivity<ActivityKomaPlayerBinding>() {

	private lateinit var spectrum: SpectrumView
	private lateinit var titleView: TextView
	private lateinit var artistView: TextView
	private lateinit var timeView: TextView
	private lateinit var durationView: TextView
	private lateinit var seek: SeekBar
	private lateinit var playButton: ImageButton
	private lateinit var repeatButton: ImageButton
	private lateinit var favButton: ImageButton
	private lateinit var volumeLabel: TextView
	private var visualizer: Visualizer? = null
	private var dragging = false
	private val ui = Handler(Looper.getMainLooper())
	private val onChanged: () -> Unit = { refresh() }
	private val ticker = object : Runnable {
		override fun run() {
			progress()
			ui.postDelayed(this, 300)
		}
	}
	private val micPermission = registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
		if (granted) startVisualizer()
	}

	override fun onCreate(savedInstanceState: Bundle?) {
		super.onCreate(savedInstanceState)
		setContentView(ActivityKomaPlayerBinding.inflate(layoutInflater))
		setDisplayHomeAsUp(isEnabled = true, showUpAsClose = false)
		title = "المشغل"
		build(viewBinding.body)
		MusicPlayer.session(this)
	}

	override fun onApplyWindowInsets(v: View, insets: WindowInsetsCompat): WindowInsetsCompat {
		val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars())
		viewBinding.appbar.updatePadding(left = bars.left, top = bars.top, right = bars.right)
		viewBinding.body.updatePadding(left = bars.left, right = bars.right, bottom = bars.bottom)
		return WindowInsetsCompat.Builder(insets).setInsets(WindowInsetsCompat.Type.systemBars(), Insets.NONE).build()
	}

	override fun onStart() {
		super.onStart()
		MusicPlayer.addListener(onChanged)
		refresh()
		ui.post(ticker)
		if (ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) {
			startVisualizer()
		} else if (!getSharedPreferences("koma_music", MODE_PRIVATE).getBoolean("mic_asked", false)) {
			getSharedPreferences("koma_music", MODE_PRIVATE).edit().putBoolean("mic_asked", true).apply()
			micPermission.launch(Manifest.permission.RECORD_AUDIO)
		}
	}

	override fun onStop() {
		super.onStop()
		MusicPlayer.removeListener(onChanged)
		ui.removeCallbacks(ticker)
		stopVisualizer()
	}

	private fun startVisualizer() {
		stopVisualizer()
		visualizer = runCatching {
			Visualizer(MusicPlayer.session(this)).apply {
				setEnabled(false)
				setCaptureSize(Visualizer.getCaptureSizeRange()[1].coerceAtMost(1024))
				setDataCaptureListener(
					object : Visualizer.OnDataCaptureListener {
						override fun onWaveFormDataCapture(v: Visualizer?, waveform: ByteArray?, samplingRate: Int) = Unit

						override fun onFftDataCapture(v: Visualizer?, fft: ByteArray?, samplingRate: Int) {
							if (fft != null) spectrum.feed(SpectrumView.bandsOf(fft))
						}
					},
					Visualizer.getMaxCaptureRate() / 2,
					false,
					true,
				)
				setEnabled(true)
			}
		}.getOrNull()
	}

	private fun stopVisualizer() {
		visualizer?.let {
			runCatching {
				it.setEnabled(false)
				it.release()
			}
		}
		visualizer = null
	}

	private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

	private fun tint(view: ImageButton, attr: Int = com.google.android.material.R.attr.colorOnSurface) {
		ImageViewCompat.setImageTintList(view, ColorStateList.valueOf(MaterialColors.getColor(view, attr)))
	}

	private fun iconButton(icon: Int, label: String, size: Int = 48, onClick: () -> Unit): ImageButton {
		val button = ImageButton(this)
		button.setImageResource(icon)
		button.contentDescription = label
		val value = TypedValue()
		theme.resolveAttribute(android.R.attr.selectableItemBackgroundBorderless, value, true)
		button.setBackgroundResource(value.resourceId)
		button.layoutParams = LinearLayout.LayoutParams(dp(size), dp(size))
		button.setOnClickListener { onClick() }
		button.post { tint(button) }
		return button
	}

	private fun build(body: LinearLayout) {
		spectrum = SpectrumView(this)
		spectrum.style = MusicStore.style(this)
		body.addView(spectrum, LinearLayout.LayoutParams(-1, 0, 1f))

		titleView = TextView(this).apply {
			textSize = 20f
			typeface = Typeface.DEFAULT_BOLD
			gravity = Gravity.CENTER
			maxLines = 2
			setPadding(dp(16), dp(4), dp(16), 0)
		}
		artistView = TextView(this).apply {
			textSize = 14f
			alpha = 0.7f
			gravity = Gravity.CENTER
			maxLines = 1
			setPadding(dp(16), 0, dp(16), dp(4))
		}
		body.addView(titleView, LinearLayout.LayoutParams(-1, -2))
		body.addView(artistView, LinearLayout.LayoutParams(-1, -2))

		seek = SeekBar(this)
		seek.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
			override fun onProgressChanged(bar: SeekBar?, value: Int, fromUser: Boolean) {
				if (fromUser) timeView.text = MusicDialogs.time(value.toLong())
			}

			override fun onStartTrackingTouch(bar: SeekBar?) {
				dragging = true
			}

			override fun onStopTrackingTouch(bar: SeekBar?) {
				dragging = false
				MusicPlayer.seekTo(seek.progress)
			}
		})
		body.addView(seek, LinearLayout.LayoutParams(-1, -2).apply { setMargins(dp(8), 0, dp(8), 0) })

		val times = LinearLayout(this)
		timeView = TextView(this).apply { textSize = 12f; text = "0:00" }
		durationView = TextView(this).apply { textSize = 12f; text = "0:00"; gravity = Gravity.END }
		times.setPadding(dp(20), 0, dp(20), 0)
		times.addView(timeView, LinearLayout.LayoutParams(0, -2, 1f))
		times.addView(durationView, LinearLayout.LayoutParams(0, -2, 1f))
		body.addView(times, LinearLayout.LayoutParams(-1, -2))

		val controls = LinearLayout(this)
		controls.gravity = Gravity.CENTER
		repeatButton = iconButton(R.drawable.ic_koma_repeat, "تكرار") {
			val next = (MusicStore.repeat(this) + 1) % 3
			MusicStore.setRepeat(this, next)
			refresh()
		}
		favButton = iconButton(R.drawable.ic_koma_heart_outline, "المفضلة") {
			MusicPlayer.current?.let {
				MusicStore.toggleFavorite(this, it.id)
				refresh()
			}
		}
		playButton = iconButton(R.drawable.ic_koma_play, "تشغيل", 64) { MusicPlayer.toggle() }
		controls.addView(repeatButton)
		controls.addView(iconButton(R.drawable.ic_koma_prev, "السابق", 56) { MusicPlayer.previous() })
		controls.addView(playButton)
		controls.addView(iconButton(R.drawable.ic_koma_next, "التالي", 56) { MusicPlayer.next() })
		controls.addView(favButton)
		controls.addView(iconButton(R.drawable.ic_koma_playlist_add, "أضف إلى قائمة") {
			MusicPlayer.current?.let { MusicDialogs.addToPlaylist(this, it) }
		})
		body.addView(controls, LinearLayout.LayoutParams(-1, -2))

		val volume = LinearLayout(this)
		volume.gravity = Gravity.CENTER_VERTICAL
		volume.setPadding(dp(16), 0, dp(16), 0)
		volume.addView(
			ImageButton(this).apply {
				setImageResource(R.drawable.ic_koma_volume)
				background = null
				post { tint(this) }
			},
			LinearLayout.LayoutParams(dp(32), dp(32)),
		)
		val slider = Slider(this)
		slider.valueFrom = 0f
		slider.valueTo = 300f
		slider.stepSize = 5f
		slider.value = MusicStore.gain(this).toFloat()
		volumeLabel = TextView(this).apply { textSize = 14f; gravity = Gravity.END; minWidth = dp(64) }
		volumeLabel.text = volumeText(MusicStore.gain(this))
		slider.addOnChangeListener { _, value, fromUser ->
			if (fromUser) {
				MusicStore.setGain(this, value.toInt())
				MusicPlayer.applyGain()
			}
			volumeLabel.text = volumeText(value.toInt())
		}
		volume.addView(slider, LinearLayout.LayoutParams(0, -2, 1f))
		volume.addView(volumeLabel)
		body.addView(volume, LinearLayout.LayoutParams(-1, -2))

		val group = ChipGroup(this)
		group.isSingleSelection = true
		group.isSelectionRequired = true
		group.setPadding(dp(12), 0, dp(12), dp(8))
		val names = listOf("نجوم", "كوكب", "مدارات", "مجرة", "موجة")
		val current = MusicStore.style(this)
		names.forEachIndexed { index, name ->
			val chip = Chip(this)
			chip.text = name
			chip.isCheckable = true
			chip.id = View.generateViewId()
			chip.isChecked = index == current
			chip.setOnCheckedChangeListener { _, checked ->
				if (checked) {
					MusicStore.setStyle(this, index)
					spectrum.style = index
				}
			}
			group.addView(chip)
		}
		val scroll = HorizontalScrollView(this)
		scroll.isHorizontalScrollBarEnabled = false
		scroll.addView(group)
		body.addView(scroll, LinearLayout.LayoutParams(-1, -2))
	}

	private fun volumeText(percent: Int) = if (percent > 100) "$percent% 🔊" else "$percent%"

	private fun refresh() {
		val song = MusicPlayer.current
		titleView.text = song?.title ?: "اختار أغنية من القائمة"
		artistView.text = song?.artist.orEmpty()
		playButton.setImageResource(if (MusicPlayer.isPlaying) R.drawable.ic_koma_pause else R.drawable.ic_koma_play)
		spectrum.playing = MusicPlayer.isPlaying
		repeatButton.setImageResource(
			when (MusicStore.repeat(this)) {
				MusicStore.REPEAT_ONE -> R.drawable.ic_koma_repeat_one
				MusicStore.REPEAT_ALL -> R.drawable.ic_koma_repeat
				else -> R.drawable.ic_koma_repeat_off
			},
		)
		val fav = song != null && song.id in MusicStore.favorites(this)
		favButton.setImageResource(if (fav) R.drawable.ic_koma_heart else R.drawable.ic_koma_heart_outline)
		tint(favButton, if (fav) com.google.android.material.R.attr.colorPrimary else com.google.android.material.R.attr.colorOnSurface)
		durationView.text = MusicDialogs.time((song?.duration ?: 0L))
		seek.max = (MusicPlayer.duration.takeIf { it > 0 } ?: song?.duration?.toInt() ?: 0)
		progress()
	}

	private fun progress() {
		if (dragging) return
		seek.progress = MusicPlayer.position
		timeView.text = MusicDialogs.time(MusicPlayer.position.toLong())
		spectrum.playing = MusicPlayer.isPlaying
		if (seek.max <= 0 && MusicPlayer.duration > 0) seek.max = MusicPlayer.duration
	}
}
