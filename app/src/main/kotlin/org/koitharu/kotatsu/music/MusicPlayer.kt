package org.koitharu.kotatsu.music

import android.content.Context
import android.media.AudioAttributes
import android.media.MediaPlayer
import android.media.audiofx.LoudnessEnhancer
import android.os.PowerManager
import java.util.concurrent.CopyOnWriteArraySet
import kotlin.math.log10

/** Koma: the one player of the app. Volume goes up to 300%: above 100% the sound is boosted with a loudness enhancer. */
object MusicPlayer {

	private var player: MediaPlayer? = null
	private var enhancer: LoudnessEnhancer? = null
	private var app: Context? = null
	private val listeners = CopyOnWriteArraySet<() -> Unit>()

	var queue: List<Song> = emptyList()
		private set
	var index = -1
		private set
	var preparing = false
		private set
	private var prepared = false

	val current: Song?
		get() = queue.getOrNull(index)

	val isPlaying: Boolean
		get() = prepared && runCatching { player?.isPlaying == true }.getOrDefault(false)

	val position: Int
		get() = if (prepared) runCatching { player?.currentPosition ?: 0 }.getOrDefault(0) else 0

	val duration: Int
		get() = if (prepared) runCatching { player?.duration ?: 0 }.getOrDefault(0) else 0

	fun addListener(listener: () -> Unit) {
		listeners.add(listener)
	}

	fun removeListener(listener: () -> Unit) {
		listeners.remove(listener)
	}

	private fun changed() = listeners.forEach { it() }

	private fun ensure(context: Context): MediaPlayer {
		app = context.applicationContext
		player?.let { return it }
		val mp = MediaPlayer()
		mp.setOnPreparedListener {
			preparing = false
			prepared = true
			applyGain()
			it.start()
			changed()
		}
		mp.setOnCompletionListener { onComplete() }
		mp.setOnErrorListener { _, _, _ ->
			preparing = false
			prepared = false
			changed()
			true
		}
		player = mp
		enhancer = runCatching { LoudnessEnhancer(mp.audioSessionId).also { it.setEnabled(true) } }.getOrNull()
		return mp
	}

	/** The audio session the visualizer listens to. */
	fun session(context: Context): Int = ensure(context).audioSessionId

	fun play(context: Context, songs: List<Song>, start: Int) {
		if (songs.isEmpty()) return
		queue = songs
		index = start.coerceIn(0, songs.lastIndex)
		load(context)
	}

	private fun load(context: Context? = null) {
		val ctx = context?.applicationContext ?: app ?: return
		val song = current ?: return
		val mp = ensure(ctx)
		prepared = false
		runCatching {
			mp.reset()
			mp.setAudioAttributes(
				AudioAttributes.Builder()
					.setUsage(AudioAttributes.USAGE_MEDIA)
					.setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
					.build(),
			)
			mp.setWakeMode(ctx, PowerManager.PARTIAL_WAKE_LOCK)
			mp.setDataSource(ctx, song.uri)
			preparing = true
			mp.prepareAsync()
		}.onFailure {
			preparing = false
		}
		changed()
	}

	fun toggle() {
		val mp = player ?: return
		if (preparing) return
		if (!prepared) {
			load()
			return
		}
		if (mp.isPlaying) mp.pause() else mp.start()
		changed()
	}

	fun next() {
		if (queue.isEmpty()) return
		index = (index + 1) % queue.size
		load()
	}

	fun previous() {
		if (queue.isEmpty()) return
		if (position > 3000) {
			seekTo(0)
			return
		}
		index = (index - 1 + queue.size) % queue.size
		load()
	}

	fun seekTo(ms: Int) {
		if (prepared) runCatching { player?.seekTo(ms) }
	}

	private fun onComplete() {
		val ctx = app ?: return
		when (MusicStore.repeat(ctx)) {
			MusicStore.REPEAT_ONE -> {
				player?.seekTo(0)
				player?.start()
			}

			MusicStore.REPEAT_ALL -> next()
			else -> if (index < queue.lastIndex) next() else changed()
		}
	}

	/** Applies the saved volume: up to 100% it is the player's volume, above it the sound is boosted (3x at 300%). */
	fun applyGain() {
		val ctx = app ?: return
		val percent = MusicStore.gain(ctx)
		val mp = player ?: return
		val volume = (percent.coerceAtMost(100) / 100f)
		runCatching { mp.setVolume(volume, volume) }
		val boost = if (percent > 100) (2000 * log10(percent / 100.0)).toInt() else 0
		runCatching {
			enhancer?.setTargetGain(boost)
			enhancer?.setEnabled(boost > 0)
		}
	}
}
