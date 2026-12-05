package org.koitharu.kotatsu.account.ui

import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.view.View
import android.view.inputmethod.EditorInfo
import androidx.core.graphics.Insets
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.isVisible
import androidx.core.view.updatePadding
import androidx.lifecycle.lifecycleScope
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import org.koitharu.kotatsu.R
import org.koitharu.kotatsu.account.MangoAccount
import org.koitharu.kotatsu.core.ui.BaseActivity
import org.koitharu.kotatsu.databinding.ActivityMangoLoginBinding
import org.koitharu.kotatsu.main.ui.MainActivity
import java.io.IOException
import java.security.MessageDigest
import java.security.SecureRandom
import javax.inject.Inject

/** Mango: sign in or create an account; the saved progress comes back right after. */
@AndroidEntryPoint
class MangoLoginActivity : BaseActivity<ActivityMangoLoginBinding>() {

	@Inject
	lateinit var account: MangoAccount

	private var isRegister = false

	override fun onCreate(savedInstanceState: Bundle?) {
		super.onCreate(savedInstanceState)
		setContentView(ActivityMangoLoginBinding.inflate(layoutInflater))
		viewBinding.buttonSignIn.setOnClickListener { submit() }
		viewBinding.buttonSwitch.setOnClickListener {
			isRegister = !isRegister
			updateMode()
		}
		viewBinding.editPassword.setOnEditorActionListener { _, action, _ ->
			if (action == EditorInfo.IME_ACTION_DONE) {
				submit()
				true
			} else {
				false
			}
		}
		viewBinding.buttonGoogle.setOnClickListener { startBrowserSignIn("google") }
		viewBinding.buttonDiscord.setOnClickListener { startBrowserSignIn("discord") }
		updateMode()
		handleReturn(intent)
	}

	override fun onNewIntent(intent: Intent) {
		super.onNewIntent(intent)
		setIntent(intent)
		handleReturn(intent)
	}

	/** Opens the provider's page in the browser; the server sends the person back with a one-time code. */
	private fun startBrowserSignIn(provider: String) {
		val bytes = ByteArray(32).also { SecureRandom().nextBytes(it) }
		val verifier = bytes.joinToString("") { "%02x".format(it) }
		getSharedPreferences(OAUTH_PREFS, MODE_PRIVATE).edit().putString(KEY_VERIFIER, verifier).apply()
		val challenge = MessageDigest.getInstance("SHA-256").digest(verifier.toByteArray())
			.joinToString("") { "%02x".format(it) }
		val uri = Uri.parse("https://mango-accounts.adhm60160.workers.dev/auth/$provider/start").buildUpon()
			.appendQueryParameter("challenge", challenge).build()
		try {
			startActivity(Intent(Intent.ACTION_VIEW, uri))
		} catch (e: Exception) {
			showError(getString(R.string.error_occurred))
		}
	}

	private fun handleReturn(intent: Intent?) {
		val data = intent?.data ?: return
		if (data.scheme != "koma" || data.host != "oauth") return
		intent.data = null
		val prefs = getSharedPreferences(OAUTH_PREFS, MODE_PRIVATE)
		val verifier = prefs.getString(KEY_VERIFIER, null)
		prefs.edit().remove(KEY_VERIFIER).apply()
		val code = data.getQueryParameter("code")
		if (code.isNullOrEmpty() || verifier.isNullOrEmpty()) {
			showError(getString(R.string.mango_sign_in_cancelled))
			return
		}
		complete { account.signInWithCode(code, verifier) }
	}

	override fun onApplyWindowInsets(v: View, insets: WindowInsetsCompat): WindowInsetsCompat {
		val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.ime())
		viewBinding.scrollView.updatePadding(left = bars.left, top = bars.top, right = bars.right, bottom = bars.bottom)
		return WindowInsetsCompat.Builder(insets)
			.setInsets(WindowInsetsCompat.Type.systemBars(), Insets.NONE)
			.build()
	}

	private fun updateMode() {
		val title = if (isRegister) R.string.mango_create_account else R.string.mango_sign_in
		viewBinding.textViewTitle.setText(title)
		viewBinding.buttonSignIn.setText(title)
		viewBinding.buttonSwitch.setText(if (isRegister) R.string.mango_have_account else R.string.mango_no_account)
		viewBinding.textViewError.isVisible = false
	}

	private fun submit() {
		val username = viewBinding.editUsername.text?.toString()?.trim().orEmpty()
		val password = viewBinding.editPassword.text?.toString().orEmpty()
		viewBinding.layoutUsername.error = if (username.length < 3) getString(R.string.mango_username_invalid) else null
		viewBinding.layoutPassword.error = if (password.length < 6) getString(R.string.mango_password_invalid) else null
		if (username.length < 3 || password.length < 6) return
		complete { if (isRegister) account.register(username, password) else account.signIn(username, password) }
	}

	private fun complete(auth: suspend () -> Unit) {
		setBusy(true)
		lifecycleScope.launch {
			try {
				auth()
				// the progress saved with this account comes back to this phone
				runCatching { account.restoreProgress() }.onFailure { if (it is CancellationException) throw it }
				startActivity(Intent(this@MangoLoginActivity, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_CLEAR_TASK or Intent.FLAG_ACTIVITY_NEW_TASK))
				finish()
			} catch (e: CancellationException) {
				throw e
			} catch (e: MangoAccount.ServerException) {
				showError(e.message ?: getString(R.string.error_occurred))
			} catch (e: IOException) {
				showError(getString(R.string.mango_network_error))
			} catch (e: Exception) {
				showError(e.message ?: getString(R.string.error_occurred))
			} finally {
				setBusy(false)
			}
		}
	}

	private fun showError(message: String) {
		viewBinding.textViewError.text = message
		viewBinding.textViewError.isVisible = true
	}

	private companion object {
		const val OAUTH_PREFS = "koma_oauth"
		const val KEY_VERIFIER = "verifier"
	}

	private fun setBusy(busy: Boolean) {
		viewBinding.progressBar.visibility = if (busy) View.VISIBLE else View.INVISIBLE
		viewBinding.buttonSignIn.isEnabled = !busy
		viewBinding.buttonSwitch.isEnabled = !busy
		viewBinding.buttonGoogle.isEnabled = !busy
		viewBinding.buttonDiscord.isEnabled = !busy
	}
}
