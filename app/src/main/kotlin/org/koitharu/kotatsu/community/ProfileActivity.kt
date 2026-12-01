package org.koitharu.kotatsu.community

import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.text.InputType
import android.view.View
import android.widget.LinearLayout
import android.widget.Toast
import androidx.core.graphics.Insets
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.isVisible
import androidx.core.view.updatePadding
import androidx.lifecycle.lifecycleScope
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.textfield.TextInputEditText
import com.google.android.material.textfield.TextInputLayout
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import org.koitharu.kotatsu.R
import org.koitharu.kotatsu.account.MangoAccount
import org.koitharu.kotatsu.account.ui.MangoLoginActivity
import org.koitharu.kotatsu.core.ui.BaseActivity
import org.koitharu.kotatsu.databinding.ActivityMangoProfileBinding
import java.text.DateFormat
import java.util.Date
import javax.inject.Inject

/** Mango: someone's account (or your own): name with the verified mark, username, bio, reading progress. */
@AndroidEntryPoint
class ProfileActivity : BaseActivity<ActivityMangoProfileBinding>() {

	@Inject
	lateinit var account: MangoAccount

	private var username: String? = null
	private var profile: MangoAccount.Profile? = null

	override fun onCreate(savedInstanceState: Bundle?) {
		super.onCreate(savedInstanceState)
		setContentView(ActivityMangoProfileBinding.inflate(layoutInflater))
		setDisplayHomeAsUp(isEnabled = true, showUpAsClose = false)
		setTitle(R.string.mango_profile)
		if (!account.isSignedIn) {
			Toast.makeText(this, R.string.mango_social_sign_in, Toast.LENGTH_LONG).show()
			startActivity(Intent(this, MangoLoginActivity::class.java))
			finish()
			return
		}
		viewBinding.buttonMessage.setOnClickListener {
			profile?.let { startActivity(DmChatActivity.intent(this, it.username, it.shownName)) }
		}
		viewBinding.buttonPrimary.setOnClickListener { onPrimaryClick() }
		val byName = intent.getStringExtra(EXTRA_DISPLAY)
		if (byName != null) {
			resolve(byName)
			return
		}
		username = intent.getStringExtra(EXTRA_USERNAME) ?: account.username
		if (username == null) {
			finish()
			return
		}
		load()
	}

	override fun onApplyWindowInsets(v: View, insets: WindowInsetsCompat): WindowInsetsCompat {
		val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars())
		viewBinding.appbar.updatePadding(left = bars.left, top = bars.top, right = bars.right)
		viewBinding.scrollView.updatePadding(left = bars.left, right = bars.right, bottom = bars.bottom)
		return WindowInsetsCompat.Builder(insets).setInsets(WindowInsetsCompat.Type.systemBars(), Insets.NONE).build()
	}

	private fun resolve(display: String) {
		viewBinding.progressBar.isVisible = true
		lifecycleScope.launch {
			val found = runCatching { account.whois(display) }.getOrNull()
			if (found == null) {
				toast(getString(R.string.mango_profile_not_found))
				finish()
				return@launch
			}
			username = found
			load()
		}
	}

	private fun load() {
		val name = username ?: return
		viewBinding.progressBar.isVisible = true
		lifecycleScope.launch {
			try {
				show(account.profile(name))
			} catch (e: CancellationException) {
				throw e
			} catch (e: Exception) {
				toast(e.message)
			} finally {
				viewBinding.progressBar.isVisible = false
			}
		}
	}

	private fun show(p: MangoAccount.Profile) {
		profile = p
		val b = viewBinding
		b.content.visibility = View.VISIBLE
		b.textViewAvatar.text = p.shownName.trim().take(1).uppercase()
		MangoBadgeColors.of(p.badge)?.let { b.textViewAvatar.setTextColor(it) }
		b.textViewName.text = p.shownName
		MangoBadgeColors.setVerified(b.textViewName, p.badge)
		b.textViewUsername.text = "@" + p.username
		b.textViewBio.isVisible = !p.bio.isNullOrBlank() || p.isMe
		b.textViewBio.text = p.bio ?: getString(R.string.mango_profile_no_bio)
		b.textViewFollow.text = getString(R.string.mango_profile_follow_counts, p.followers, p.following)
		b.buttonMessage.isVisible = !p.isMe
		when {
			p.isMe -> {
				b.buttonPrimary.setText(R.string.mango_profile_edit)
				b.buttonPrimary.setIconResource(R.drawable.ic_edit)
			}

			p.isFollowing -> {
				b.buttonPrimary.setText(R.string.mango_profile_unfollow)
				b.buttonPrimary.icon = null
			}

			else -> {
				b.buttonPrimary.setText(R.string.mango_profile_follow)
				b.buttonPrimary.setIconResource(R.drawable.ic_add)
			}
		}
		b.textViewStats.text = buildString {
			val st = p.stats
			if (st == null) {
				append(getString(R.string.mango_profile_no_stats))
			} else {
				append(getString(R.string.mango_profile_stats, st.manga, st.chapters, st.favourites))
				if (st.recent.isNotEmpty()) {
					append("\n\n").append(getString(R.string.mango_profile_recent)).append('\n')
					st.recent.forEach { append("• ").append(it).append('\n') }
				}
			}
			if (p.created > 0) {
				append("\n").append(
					getString(R.string.mango_profile_joined, DateFormat.getDateInstance().format(Date(p.created))),
				)
			}
		}.trim()
	}

	private fun onPrimaryClick() {
		val p = profile ?: return
		if (p.isMe) {
			editProfile(p)
			return
		}
		viewBinding.buttonPrimary.isEnabled = false
		lifecycleScope.launch {
			try {
				show(account.follow(p.username, !p.isFollowing))
			} catch (e: CancellationException) {
				throw e
			} catch (e: Exception) {
				toast(e.message)
			} finally {
				viewBinding.buttonPrimary.isEnabled = true
			}
		}
	}

	private fun editProfile(p: MangoAccount.Profile) {
		val pad = resources.getDimensionPixelOffset(R.dimen.screen_padding)
		val nameLayout = TextInputLayout(this).apply { hint = getString(R.string.mango_profile_display_name) }
		val nameEdit = TextInputEditText(nameLayout.context).apply {
			inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_WORDS
			maxLines = 1
			setText(p.display.orEmpty())
		}
		nameLayout.addView(nameEdit)
		val bioLayout = TextInputLayout(this).apply { hint = getString(R.string.mango_profile_bio) }
		val bioEdit = TextInputEditText(bioLayout.context).apply {
			inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
			maxLines = 5
			setText(p.bio.orEmpty())
		}
		bioLayout.addView(bioEdit)
		val box = LinearLayout(this).apply {
			orientation = LinearLayout.VERTICAL
			setPadding(pad, pad / 2, pad, 0)
			addView(nameLayout)
			addView(bioLayout)
		}
		MaterialAlertDialogBuilder(this)
			.setTitle(R.string.mango_profile_edit)
			.setView(box)
			.setPositiveButton(R.string.save) { _, _ ->
				lifecycleScope.launch {
					try {
						show(
							account.editProfile(
								nameEdit.text?.toString().orEmpty().trim(),
								bioEdit.text?.toString().orEmpty().trim(),
							),
						)
					} catch (e: CancellationException) {
						throw e
					} catch (e: Exception) {
						toast(e.message)
					}
				}
			}
			.setNegativeButton(android.R.string.cancel, null)
			.show()
	}

	private fun toast(text: String?) {
		Toast.makeText(this, text ?: getString(R.string.error_occurred), Toast.LENGTH_SHORT).show()
	}

	companion object {

		private const val EXTRA_USERNAME = "username"
		private const val EXTRA_DISPLAY = "display"

		/** Opens the account behind a name shown under comments. */
		fun byName(context: Context, display: String) =
			Intent(context, ProfileActivity::class.java).putExtra(EXTRA_DISPLAY, display)

		fun intent(context: Context, username: String?) =
			Intent(context, ProfileActivity::class.java).putExtra(EXTRA_USERNAME, username)
	}
}
