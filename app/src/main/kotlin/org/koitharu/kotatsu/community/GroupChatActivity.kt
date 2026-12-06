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
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import org.koitharu.kotatsu.R
import org.koitharu.kotatsu.account.MangoAccount
import org.koitharu.kotatsu.core.ui.BaseActivity
import org.koitharu.kotatsu.databinding.ActivityMangoChatBinding
import javax.inject.Inject

/** Mango: one group chat. New messages are fetched every few seconds while it is open. */
@AndroidEntryPoint
class GroupChatActivity : BaseActivity<ActivityMangoChatBinding>() {

	@Inject
	lateinit var account: MangoAccount

	private lateinit var groupId: String
	private var isOwner = false
	private var lastSeq: Long? = null
	@Inject
	lateinit var coil: coil3.ImageLoader

	private val adapter = ChatAdapter(::onMessageLongClick, { item ->
		item.username?.takeIf { it.isNotEmpty() }?.let { startActivity(ProfileActivity.intent(this, it)) }
	}) { coil }

	override fun onCreate(savedInstanceState: Bundle?) {
		super.onCreate(savedInstanceState)
		groupId = intent.getStringExtra(EXTRA_ID) ?: run {
			finish()
			return
		}
		isOwner = intent.getBooleanExtra(EXTRA_MINE, false)
		setContentView(ActivityMangoChatBinding.inflate(layoutInflater))
		setDisplayHomeAsUp(isEnabled = true, showUpAsClose = false)
		title = intent.getStringExtra(EXTRA_NAME)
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
		if (isOwner || account.user?.isAdmin == true) {
			menu.add(0, R.id.action_delete, 0, R.string.mango_group_delete)
				.setIcon(R.drawable.ic_delete)
				.setShowAsAction(MenuItem.SHOW_AS_ACTION_IF_ROOM)
		}
		return super.onCreateOptionsMenu(menu)
	}

	override fun onOptionsItemSelected(item: MenuItem): Boolean {
		if (item.itemId == R.id.action_delete) {
			MaterialAlertDialogBuilder(this)
				.setTitle(R.string.mango_group_delete)
				.setMessage(R.string.mango_group_delete_confirm)
				.setPositiveButton(R.string.mango_group_delete) { _, _ ->
					lifecycleScope.launch {
						runCatching { account.deleteGroup(groupId) }
							.onSuccess { finish() }
							.onFailure { toast(it.message) }
					}
				}
				.setNegativeButton(android.R.string.cancel, null)
				.show()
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
			val list = account.messages(groupId, lastSeq)
			if (list.isNotEmpty()) {
				lastSeq = list.last().seq
				val atBottom = !viewBinding.recyclerView.canScrollVertically(1)
				adapter.add(list.map { it.toItem() })
				if (atBottom || list.any { it.isMine }) {
					viewBinding.recyclerView.scrollToPosition(adapter.itemCount - 1)
				}
			} else if (lastSeq == null) {
				lastSeq = 0
			}
			viewBinding.textViewEmpty.isVisible = adapter.itemCount == 0
			viewBinding.textViewEmpty.setText(R.string.mango_chat_empty)
		} catch (e: CancellationException) {
			throw e
		} catch (e: MangoAccount.ServerException) {
			toast(e.message)
			if (e.message == "No such group") finish()
		} catch (_: Exception) {
			// offline: try again on the next round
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
				account.sendMessage(groupId, text)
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

	private fun onMessageLongClick(item: ChatAdapter.ChatItem) {
		if (!item.isMine && !isOwner && account.user?.isAdmin != true) return
		MaterialAlertDialogBuilder(this)
			.setMessage(R.string.mango_chat_delete_message)
			.setPositiveButton(R.string.mango_group_delete) { _, _ ->
				lifecycleScope.launch {
					runCatching { account.deleteMessage(groupId, item.id) }
						.onSuccess { adapter.remove(item) }
						.onFailure { toast(it.message) }
				}
			}
			.setNegativeButton(android.R.string.cancel, null)
			.show()
	}

	private fun MangoAccount.Message.toItem() = ChatAdapter.ChatItem(
		id = seq,
		name = if (isMine) null else name,
		badge = badge,
		text = text,
		time = time,
		isMine = isMine,
		username = username,
		avatarUrl = MangoAccount.avatarUrl(username, avatarV),
	)

	private fun toast(text: String?) {
		Toast.makeText(this, text ?: getString(R.string.error_occurred), Toast.LENGTH_SHORT).show()
	}

	companion object {

		private const val EXTRA_ID = "group_id"
		private const val EXTRA_NAME = "group_name"
		private const val EXTRA_MINE = "group_mine"
		private const val PAD = 16

		fun intent(context: Context, id: String, name: String, isMine: Boolean) =
			Intent(context, GroupChatActivity::class.java)
				.putExtra(EXTRA_ID, id)
				.putExtra(EXTRA_NAME, name)
				.putExtra(EXTRA_MINE, isMine)
	}
}
