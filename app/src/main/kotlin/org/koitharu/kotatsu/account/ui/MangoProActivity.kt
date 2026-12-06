package org.koitharu.kotatsu.account.ui

import android.content.ActivityNotFoundException
import android.content.Intent
import android.os.Bundle
import android.text.InputType
import android.widget.LinearLayout
import android.widget.Toast
import androidx.core.view.isVisible
import com.google.android.material.textfield.TextInputEditText
import com.google.android.material.textfield.TextInputLayout
import kotlin.coroutines.cancellation.CancellationException
import android.view.View
import androidx.core.graphics.Insets
import androidx.core.net.toUri
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.updatePadding
import androidx.lifecycle.lifecycleScope
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.launch
import org.koitharu.kotatsu.R
import org.koitharu.kotatsu.account.MangoAccount
import org.koitharu.kotatsu.core.ui.BaseActivity
import org.koitharu.kotatsu.databinding.ActivityMangoProBinding
import java.text.DateFormat
import java.util.Date
import javax.inject.Inject

/** Mango: the account, its Pro status, and how to get Pro (from the admin on Telegram). */
@AndroidEntryPoint
class MangoProActivity : BaseActivity<ActivityMangoProBinding>() {

	@Inject
	lateinit var account: MangoAccount

	override fun onCreate(savedInstanceState: Bundle?) {
		super.onCreate(savedInstanceState)
		setContentView(ActivityMangoProBinding.inflate(layoutInflater))
		setDisplayHomeAsUp(isEnabled = true, showUpAsClose = false)
		setTitle(R.string.mango_account_pro)
		viewBinding.cardMonthly.setOnClickListener { contactAdmin() }
		viewBinding.cardYearly.setOnClickListener { contactAdmin() }
		viewBinding.buttonSignOut.setOnClickListener { confirmSignOut() }
		viewBinding.buttonRename.setOnClickListener { renameDialog() }
		viewBinding.buttonReset.setOnClickListener { resetDialog() }
		viewBinding.buttonDelete.setOnClickListener { deleteDialog() }
		bind()
		lifecycleScope.launch {
			account.refresh()
			bind()
		}
	}

	override fun onApplyWindowInsets(v: View, insets: WindowInsetsCompat): WindowInsetsCompat {
		val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars())
		viewBinding.appbar.updatePadding(left = bars.left, right = bars.right)
		viewBinding.scrollView.updatePadding(left = bars.left, right = bars.right, bottom = bars.bottom)
		return WindowInsetsCompat.Builder(insets)
			.setInsets(WindowInsetsCompat.Type.systemBars(), Insets.NONE)
			.build()
	}

	private fun bind() {
		val user = account.user
		viewBinding.textViewUser.text = user?.username.orEmpty()
		// the admin account keeps its name and cannot be deleted
		viewBinding.buttonRename.isVisible = user != null && !user.isAdmin
		viewBinding.buttonDelete.isVisible = user != null && !user.isAdmin
		viewBinding.textViewStatus.text = when {
			user == null -> ""
			user.isAdmin -> getString(R.string.mango_admin)
			user.isPro && user.proUntil != null -> getString(
				R.string.mango_pro_active_until,
				DateFormat.getDateInstance(DateFormat.LONG).format(Date(user.proUntil)),
			)

			else -> getString(R.string.mango_pro_free)
		}
		if (user != null && !user.isAdmin) {
			lifecycleScope.launch {
				val quota = try {
					account.downloadQuota()
				} catch (e: java.io.IOException) {
					return@launch
				}
				val limit = quota.limit ?: return@launch
				viewBinding.textViewStatus.append("\nالتحميل النهاردة: ${quota.used.coerceAtMost(limit)} من $limit فصل")
			}
		}
	}

	private fun resetDialog() {
		MaterialAlertDialogBuilder(this)
			.setTitle(R.string.koma_reset_data)
			.setMessage(R.string.koma_reset_message)
			.setNegativeButton(android.R.string.cancel, null)
			.setPositiveButton(R.string.koma_delete_confirm) { _, _ ->
				lifecycleScope.launch {
					try {
						account.resetSavedData()
						Toast.makeText(this@MangoProActivity, R.string.koma_reset_done, Toast.LENGTH_SHORT).show()
					} catch (e: CancellationException) {
						throw e
					} catch (e: Exception) {
						Toast.makeText(this@MangoProActivity, e.message ?: getString(R.string.error_occurred), Toast.LENGTH_LONG).show()
					}
				}
			}
			.show()
	}

	private fun renameDialog() {
		val pad = resources.getDimensionPixelOffset(R.dimen.screen_padding)
		val layout = TextInputLayout(this).apply { hint = getString(R.string.koma_new_username) }
		val edit = TextInputEditText(layout.context).apply {
			inputType = InputType.TYPE_CLASS_TEXT
			maxLines = 1
			setText(account.user?.username.orEmpty())
		}
		layout.addView(edit)
		val box = LinearLayout(this).apply {
			setPadding(pad, pad / 2, pad, 0)
			addView(layout, LinearLayout.LayoutParams(-1, -2))
		}
		MaterialAlertDialogBuilder(this)
			.setTitle(R.string.koma_rename_account)
			.setMessage(R.string.koma_rename_hint)
			.setView(box)
			.setNegativeButton(android.R.string.cancel, null)
			.setPositiveButton(R.string.save) { _, _ ->
				val name = edit.text?.toString().orEmpty().trim()
				lifecycleScope.launch {
					try {
						account.renameAccount(name)
						Toast.makeText(this@MangoProActivity, R.string.koma_rename_done, Toast.LENGTH_SHORT).show()
						bind()
					} catch (e: CancellationException) {
						throw e
					} catch (e: Exception) {
						Toast.makeText(this@MangoProActivity, e.message ?: getString(R.string.error_occurred), Toast.LENGTH_LONG).show()
					}
				}
			}
			.show()
	}

	private fun deleteDialog() {
		val oauth = account.user?.isOauth == true
		val pad = resources.getDimensionPixelOffset(R.dimen.screen_padding)
		val layout = TextInputLayout(this).apply { hint = getString(R.string.koma_delete_password) }
		val edit = TextInputEditText(layout.context).apply {
			inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
			maxLines = 1
		}
		layout.addView(edit)
		val box = LinearLayout(this).apply {
			setPadding(pad, pad / 2, pad, 0)
			addView(layout, LinearLayout.LayoutParams(-1, -2))
		}
		MaterialAlertDialogBuilder(this)
			.setTitle(R.string.koma_delete_account)
			.setMessage(if (oauth) R.string.koma_delete_message_oauth else R.string.koma_delete_message)
			.apply { if (!oauth) setView(box) }
			.setNegativeButton(android.R.string.cancel, null)
			.setPositiveButton(R.string.koma_delete_confirm) { _, _ ->
				lifecycleScope.launch {
					try {
						account.deleteAccount(edit.text?.toString().orEmpty(), confirm = oauth)
						startActivity(
							Intent(this@MangoProActivity, MangoLoginActivity::class.java)
								.addFlags(Intent.FLAG_ACTIVITY_CLEAR_TASK or Intent.FLAG_ACTIVITY_NEW_TASK),
						)
						finish()
					} catch (e: CancellationException) {
						throw e
					} catch (e: Exception) {
						Toast.makeText(this@MangoProActivity, e.message ?: getString(R.string.error_occurred), Toast.LENGTH_LONG).show()
					}
				}
			}
			.show()
	}

	private fun contactAdmin() {
		try {
			startActivity(Intent(Intent.ACTION_VIEW, TELEGRAM.toUri()))
		} catch (_: ActivityNotFoundException) {
		}
	}

	private fun confirmSignOut() {
		MaterialAlertDialogBuilder(this)
			.setTitle(R.string.mango_sign_out)
			.setMessage(R.string.mango_sign_out_confirm)
			.setNegativeButton(android.R.string.cancel, null)
			.setPositiveButton(R.string.mango_sign_out) { _, _ ->
				lifecycleScope.launch {
					account.signOut()
					startActivity(
						Intent(this@MangoProActivity, MangoLoginActivity::class.java)
							.addFlags(Intent.FLAG_ACTIVITY_CLEAR_TASK or Intent.FLAG_ACTIVITY_NEW_TASK),
					)
					finish()
				}
			}.show()
	}

	private companion object {
		const val TELEGRAM = "https://t.me/MotgerNot"
	}
}
