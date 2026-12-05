package org.koitharu.kotatsu.music

import android.content.ContentUris
import android.content.Context
import android.net.Uri
import android.provider.MediaStore
import androidx.core.content.edit
import org.json.JSONArray
import org.json.JSONObject

/** Koma: one song from the phone's music. */
class Song(val id: Long, val title: String, val artist: String, val duration: Long) {

	val uri: Uri
		get() = ContentUris.withAppendedId(MediaStore.Audio.Media.EXTERNAL_CONTENT_URI, id)
}

/** Koma: what the music player keeps: the phone's songs, favourites, playlists and its few settings. */
object MusicStore {

	const val REPEAT_OFF = 0
	const val REPEAT_ALL = 1
	const val REPEAT_ONE = 2

	private fun prefs(context: Context) = context.getSharedPreferences("koma_music", Context.MODE_PRIVATE)

	fun songs(context: Context): List<Song> {
		val out = ArrayList<Song>()
		val columns = arrayOf(
			MediaStore.Audio.Media._ID,
			MediaStore.Audio.Media.TITLE,
			MediaStore.Audio.Media.ARTIST,
			MediaStore.Audio.Media.DURATION,
		)
		val selection = "${MediaStore.Audio.Media.IS_MUSIC} != 0 AND ${MediaStore.Audio.Media.DURATION} > 20000"
		context.contentResolver.query(
			MediaStore.Audio.Media.EXTERNAL_CONTENT_URI,
			columns,
			selection,
			null,
			"${MediaStore.Audio.Media.TITLE} COLLATE NOCASE ASC",
		)?.use { cursor ->
			while (cursor.moveToNext()) {
				val artist = cursor.getString(2)?.takeIf { it.isNotBlank() && it != "<unknown>" }.orEmpty()
				out += Song(cursor.getLong(0), cursor.getString(1)?.takeIf { it.isNotBlank() } ?: "؟", artist, cursor.getLong(3))
			}
		}
		return out
	}

	fun favorites(context: Context): Set<Long> =
		prefs(context).getStringSet("favorites", emptySet()).orEmpty().mapNotNull { it.toLongOrNull() }.toSet()

	/** Returns true when the song is a favourite after the call. */
	fun toggleFavorite(context: Context, id: Long): Boolean {
		val set = favorites(context).toMutableSet()
		val now = if (id in set) {
			set.remove(id)
			false
		} else {
			set.add(id)
			true
		}
		prefs(context).edit { putStringSet("favorites", set.map { it.toString() }.toSet()) }
		return now
	}

	fun playlists(context: Context): LinkedHashMap<String, MutableList<Long>> {
		val out = LinkedHashMap<String, MutableList<Long>>()
		val json = runCatching { JSONObject(prefs(context).getString("playlists", "{}").orEmpty()) }.getOrDefault(JSONObject())
		for (name in json.keys()) {
			val arr = json.optJSONArray(name) ?: continue
			out[name] = MutableList(arr.length()) { arr.getLong(it) }
		}
		return out
	}

	private fun save(context: Context, map: Map<String, List<Long>>) {
		val json = JSONObject()
		for ((name, ids) in map) json.put(name, JSONArray(ids))
		prefs(context).edit { putString("playlists", json.toString()) }
	}

	fun createPlaylist(context: Context, name: String): Boolean {
		val clean = name.trim().take(40)
		if (clean.isEmpty()) return false
		val map = playlists(context)
		if (clean in map) return false
		map[clean] = mutableListOf()
		save(context, map)
		return true
	}

	fun deletePlaylist(context: Context, name: String) {
		val map = playlists(context)
		map.remove(name)
		save(context, map)
	}

	fun addToPlaylist(context: Context, name: String, songId: Long) {
		val map = playlists(context)
		val list = map[name] ?: return
		if (songId !in list) list.add(songId)
		save(context, map)
	}

	fun removeFromPlaylist(context: Context, name: String, songId: Long) {
		val map = playlists(context)
		map[name]?.remove(songId)
		save(context, map)
	}

	fun repeat(context: Context): Int = prefs(context).getInt("repeat", REPEAT_ALL)

	fun setRepeat(context: Context, mode: Int) = prefs(context).edit { putInt("repeat", mode) }

	/** Volume in percent, 0..300 (above 100 it is boosted). */
	fun gain(context: Context): Int = prefs(context).getInt("gain", 100).coerceIn(0, 300)

	fun setGain(context: Context, percent: Int) = prefs(context).edit { putInt("gain", percent.coerceIn(0, 300)) }

	fun style(context: Context): Int = prefs(context).getInt("style", 0)

	fun setStyle(context: Context, style: Int) = prefs(context).edit { putInt("style", style) }
}
