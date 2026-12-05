package org.koitharu.kotatsu.music

import android.content.Context
import android.text.InputType
import android.widget.EditText
import android.widget.Toast
import com.google.android.material.dialog.MaterialAlertDialogBuilder

/** Koma: the small dialogs the music screens share. */
object MusicDialogs {

	fun newPlaylist(context: Context, onDone: (String) -> Unit) {
		val input = EditText(context)
		input.inputType = InputType.TYPE_CLASS_TEXT
		input.hint = "اسم القائمة"
		MaterialAlertDialogBuilder(context)
			.setTitle("قائمة جديدة")
			.setView(input)
			.setPositiveButton("إنشاء") { _, _ ->
				val name = input.text.toString().trim()
				if (MusicStore.createPlaylist(context, name)) {
					onDone(name.take(40))
				} else {
					Toast.makeText(context, "الاسم فاضي أو موجود قبل كده", Toast.LENGTH_SHORT).show()
				}
			}
			.setNegativeButton("إلغاء", null)
			.show()
	}

	fun addToPlaylist(context: Context, song: Song, onDone: () -> Unit = {}) {
		val names = MusicStore.playlists(context).keys.toList()
		val items = (names + "＋ قائمة جديدة").toTypedArray()
		MaterialAlertDialogBuilder(context)
			.setTitle("أضف إلى قائمة")
			.setItems(items) { _, which ->
				if (which < names.size) {
					MusicStore.addToPlaylist(context, names[which], song.id)
					Toast.makeText(context, "اتضافت إلى ${names[which]}", Toast.LENGTH_SHORT).show()
					onDone()
				} else {
					newPlaylist(context) { name ->
						MusicStore.addToPlaylist(context, name, song.id)
						Toast.makeText(context, "اتضافت إلى $name", Toast.LENGTH_SHORT).show()
						onDone()
					}
				}
			}
			.show()
	}

	fun time(ms: Long): String {
		val s = (ms / 1000).coerceAtLeast(0)
		return "%d:%02d".format(s / 60, s % 60)
	}
}
