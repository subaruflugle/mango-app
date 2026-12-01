package org.koitharu.kotatsu.community

import android.os.Bundle
import android.view.View
import android.widget.Toast
import androidx.core.graphics.Insets
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.isVisible
import androidx.core.view.updatePadding
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import org.koitharu.kotatsu.R
import org.koitharu.kotatsu.account.MangoAccount
import org.koitharu.kotatsu.core.ui.BaseActivity
import org.koitharu.kotatsu.databinding.ActivityMangoChatBinding
import javax.inject.Inject

/** Mango: the manga and manhwa assistant. The conversation lives only while the screen is open. */
@AndroidEntryPoint
class AssistantActivity : BaseActivity<ActivityMangoChatBinding>() {

	@Inject
	lateinit var account: MangoAccount

	private val adapter = ChatAdapter()
	private val history = ArrayList<Pair<Boolean, String>>()
	private var nextId = 1L

	override fun onCreate(savedInstanceState: Bundle?) {
		super.onCreate(savedInstanceState)
		setContentView(ActivityMangoChatBinding.inflate(layoutInflater))
		setDisplayHomeAsUp(isEnabled = true, showUpAsClose = false)
		setTitle(R.string.mango_assistant)
		viewBinding.recyclerView.layoutManager = LinearLayoutManager(this).apply { stackFromEnd = true }
		viewBinding.recyclerView.adapter = adapter
		viewBinding.editMessage.setHint(R.string.mango_assistant_hint)
		viewBinding.buttonSend.setOnClickListener { send() }
		adapter.add(listOf(item(getString(R.string.mango_assistant_greeting), fromUser = false)))
	}

	override fun onApplyWindowInsets(v: View, insets: WindowInsetsCompat): WindowInsetsCompat {
		val types = WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.ime()
		val bars = insets.getInsets(types)
		viewBinding.appbar.updatePadding(left = bars.left, top = bars.top, right = bars.right)
		viewBinding.recyclerView.updatePadding(left = bars.left, right = bars.right)
		viewBinding.inputBar.updatePadding(left = bars.left + 16, right = bars.right + 16, bottom = bars.bottom + 16)
		return WindowInsetsCompat.Builder(insets).setInsets(types, Insets.NONE).build()
	}

	private fun send() {
		val text = viewBinding.editMessage.text?.toString().orEmpty().trim()
		if (text.isEmpty()) return
		viewBinding.editMessage.text = null
		history.add(true to text)
		adapter.add(listOf(item(text, fromUser = true)))
		scrollDown()
		viewBinding.buttonSend.isEnabled = false
		viewBinding.progressBar.isVisible = true
		lifecycleScope.launch {
			try {
				val answer = account.askAssistant(history)
				history.add(false to answer)
				adapter.add(listOf(item(answer, fromUser = false)))
				scrollDown()
			} catch (e: CancellationException) {
				throw e
			} catch (e: Exception) {
				history.removeAt(history.lastIndex)
				Toast.makeText(this@AssistantActivity, e.message ?: getString(R.string.error_occurred), Toast.LENGTH_LONG).show()
			} finally {
				viewBinding.buttonSend.isEnabled = true
				viewBinding.progressBar.isVisible = false
			}
		}
	}

	private fun scrollDown() {
		viewBinding.recyclerView.scrollToPosition(adapter.itemCount - 1)
	}

	private fun item(text: String, fromUser: Boolean) = ChatAdapter.ChatItem(
		id = nextId++,
		name = if (fromUser) null else getString(R.string.mango_assistant),
		badge = null,
		text = text,
		time = System.currentTimeMillis(),
		isMine = fromUser,
	)
}
