package org.koitharu.kotatsu.community

import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.view.Menu
import android.view.MenuItem
import android.view.View
import android.widget.Toast
import androidx.core.graphics.Insets
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.isVisible
import androidx.core.view.updatePadding
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import androidx.recyclerview.widget.LinearLayoutManager
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import org.koitharu.kotatsu.R
import org.koitharu.kotatsu.account.MangoAccount
import org.koitharu.kotatsu.core.ui.BaseActivity
import org.koitharu.kotatsu.databinding.ActivityMangoChatBinding
import javax.inject.Inject

/** Mango: a private chat with one user. */
@AndroidEntryPoint
class DmChatActivity : BaseActivity<ActivityMangoChatBinding>() {

	@Inject
	lateinit var account: MangoAccount

	private lateinit var other: String
	private var lastSeq: Long? = null
	@Inject
	lateinit var coil: coil3.ImageLoader

	private val adapter = ChatAdapter(null, null) { coil }

	override fun onCreate(savedInstanceState: Bundle?) {
		super.onCreate(savedInstanceState)
		other = intent.getStringExtra(EXTRA_USER)?.lowercase() ?: run {
			finish()
			return
		}
		setContentView(ActivityMangoChatBinding.inflate(layoutInflater))
		setDisplayHomeAsUp(isEnabled = true, showUpAsClose = false)
		title = intent.getStringExtra(EXTRA_NAME) ?: other
		viewBinding.recyclerView.layoutManager = LinearLayoutManager(this).apply { stackFromEnd = true }
		viewBinding.recyclerView.adapter = adapter
		viewBinding.buttonSend.setOnClickListener { send() }
		viewBinding.progressBar.isVisible = true
		lifecycleScope.launch {
			repeatOnLifecycle(Lifecycle.State.STARTED) {
				while (true) {
					refresh()
					delay(3000)
				}
			}
		}
	}

	override fun onCreateOptionsMenu(menu: Menu): Boolean {
		menu.add(0, MENU_PROFILE, 0, R.string.mango_profile)
			.setIcon(R.drawable.ic_mango_person)
			.setShowAsAction(MenuItem.SHOW_AS_ACTION_IF_ROOM)
		return super.onCreateOptionsMenu(menu)
	}

	override fun onOptionsItemSelected(item: MenuItem): Boolean {
		if (item.itemId == MENU_PROFILE) {
			startActivity(ProfileActivity.intent(this, other))
			return true
		}
		return super.onOptionsItemSelected(item)
	}

	override fun onApplyWindowInsets(v: View, insets: WindowInsetsCompat): WindowInsetsCompat {
		val types = WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.ime()
		val bars = insets.getInsets(types)
		viewBinding.appbar.updatePadding(left = bars.left, top = bars.top, right = bars.right)
		viewBinding.recyclerView.updatePadding(left = bars.left, right = bars.right)
		viewBinding.inputBar.updatePadding(left = bars.left + PAD, right = bars.right + PAD, bottom = bars.bottom + PAD)
		return WindowInsetsCompat.Builder(insets).setInsets(types, Insets.NONE).build()
	}

	private suspend fun refresh() {
		try {
			val (list, user) = account.dmMessages(other, lastSeq)
			user?.let {
				title = it.shownName
				supportActionBar?.subtitle = "@" + it.username
			}
			if (list.isNotEmpty()) {
				lastSeq = list.last().seq
				val me = account.username?.lowercase()
				val atBottom = !viewBinding.recyclerView.canScrollVertically(1)
				adapter.add(
					list.map {
						ChatAdapter.ChatItem(
							it.seq, null, null, it.text, it.time, it.from == me,
							username = it.from, avatarUrl = MangoAccount.avatarUrl(it.from, it.avatarV),
						)
					},
				)
				if (atBottom || list.any { it.from == me }) {
					viewBinding.recyclerView.scrollToPosition(adapter.itemCount - 1)
				}
			} else if (lastSeq == null) {
				lastSeq = 0
			}
			viewBinding.textViewEmpty.isVisible = adapter.itemCount == 0
			viewBinding.textViewEmpty.setText(R.string.mango_dm_empty)
		} catch (e: CancellationException) {
			throw e
		} catch (e: MangoAccount.ServerException) {
			toast(e.message)
			if (e.message == "No such user") finish()
		} catch (_: Exception) {
		} finally {
			viewBinding.progressBar.isVisible = false
		}
	}

	private fun send() {
		val text = viewBinding.editMessage.text?.toString().orEmpty().trim()
		if (text.isEmpty()) return
		viewBinding.buttonSend.isEnabled = false
		lifecycleScope.launch {
			try {
				account.dmSend(other, text)
				viewBinding.editMessage.text = null
				refresh()
			} catch (e: CancellationException) {
				throw e
			} catch (e: Exception) {
				toast(e.message)
			} finally {
				viewBinding.buttonSend.isEnabled = true
			}
		}
	}

	private fun toast(text: String?) {
		Toast.makeText(this, text ?: getString(R.string.error_occurred), Toast.LENGTH_SHORT).show()
	}

	companion object {

		private const val EXTRA_USER = "user"
		private const val EXTRA_NAME = "name"
		private const val MENU_PROFILE = 7101
		private const val PAD = 16

		fun intent(context: Context, username: String, name: String?) =
			Intent(context, DmChatActivity::class.java)
				.putExtra(EXTRA_USER, username)
				.putExtra(EXTRA_NAME, name)
	}
}
