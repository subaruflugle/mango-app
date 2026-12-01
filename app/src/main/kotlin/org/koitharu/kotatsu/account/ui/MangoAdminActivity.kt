package org.koitharu.kotatsu.account.ui

import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.widget.Toast
import androidx.core.graphics.Insets
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.isVisible
import androidx.core.view.updatePadding
import androidx.core.widget.doAfterTextChanged
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import org.koitharu.kotatsu.R
import org.koitharu.kotatsu.account.MangoAccount
import org.koitharu.kotatsu.core.ui.BaseActivity
import org.koitharu.kotatsu.databinding.ActivityMangoAdminBinding
import java.text.DateFormat
import java.util.Date
import javax.inject.Inject

/** Mango: admin only. Find a user and give or take away Pro, monthly or yearly. */
@AndroidEntryPoint
class MangoAdminActivity : BaseActivity<ActivityMangoAdminBinding>() {

	@Inject
	lateinit var account: MangoAccount

	private val adapter = UsersAdapter()
	private var searchJob: Job? = null

	override fun onCreate(savedInstanceState: Bundle?) {
		super.onCreate(savedInstanceState)
		if (account.user?.isAdmin != true) {
			finish()
			return
		}
		setContentView(ActivityMangoAdminBinding.inflate(layoutInflater))
		setDisplayHomeAsUp(isEnabled = true, showUpAsClose = false)
		setTitle(R.string.mango_admin_panel)
		viewBinding.recyclerView.adapter = adapter
		viewBinding.editSearch.doAfterTextChanged { search(delayMs = 400) }
		viewBinding.editSearch.setOnEditorActionListener { _, action, _ ->
			if (action == EditorInfo.IME_ACTION_SEARCH) {
				search(delayMs = 0)
				true
			} else {
				false
			}
		}
		search(delayMs = 0)
	}

	override fun onCreateOptionsMenu(menu: android.view.Menu): Boolean {
		menu.add(0, MENU_TEST_ADS, 0, R.string.mango_admin_test_ads).apply {
			isCheckable = true
			isChecked = org.koitharu.kotatsu.core.ads.MangoAds.adminTest
		}
		menu.add(0, MENU_ADS_STATUS, 0, R.string.mango_admin_ads_status)
		menu.add(0, MENU_MAINTENANCE, 0, R.string.mango_admin_maintenance)
		return super.onCreateOptionsMenu(menu)
	}

	override fun onOptionsItemSelected(item: android.view.MenuItem): Boolean = when (item.itemId) {
		MENU_TEST_ADS -> {
			val on = !item.isChecked
			item.isChecked = on
			org.koitharu.kotatsu.core.ads.MangoAds.adminTest = on
			getSharedPreferences("mango_account", MODE_PRIVATE).edit().putBoolean("admin_test_ads", on).apply()
			true
		}

		MENU_ADS_STATUS -> {
			val ads = org.koitharu.kotatsu.core.ads.MangoAds
			MaterialAlertDialogBuilder(this)
				.setTitle(R.string.mango_admin_ads_status)
				.setMessage("AdMob: ${ads.admobStatus}\nStart.io: ${ads.startioStatus}\nShows ads: ${ads.showsAds}")
				.setPositiveButton(android.R.string.ok, null)
				.show()
			true
		}

		MENU_MAINTENANCE -> {
			showMaintenanceDialog()
			true
		}

		else -> super.onOptionsItemSelected(item)
	}

	/** Closes the app for every user until turned off again, e.g. while a new version is being made. */
	private fun showMaintenanceDialog() {
		lifecycleScope.launch {
			val state = account.maintenance()
			val on = state?.first == true
			val pad = resources.getDimensionPixelOffset(R.dimen.screen_padding)
			val layout = com.google.android.material.textfield.TextInputLayout(this@MangoAdminActivity).apply {
				hint = getString(R.string.mango_admin_maintenance_message)
			}
			val edit = com.google.android.material.textfield.TextInputEditText(layout.context).apply {
				setText(state?.second ?: getString(R.string.mango_maintenance_default))
				maxLines = 5
			}
			layout.addView(edit)
			val box = android.widget.FrameLayout(this@MangoAdminActivity).apply {
				setPadding(pad, pad / 2, pad, 0)
				addView(layout)
			}
			MaterialAlertDialogBuilder(this@MangoAdminActivity)
				.setTitle(R.string.mango_admin_maintenance)
				.setMessage(if (on) R.string.mango_admin_maintenance_is_on else R.string.mango_admin_maintenance_is_off)
				.setView(box)
				.setPositiveButton(R.string.mango_admin_maintenance_turn_on) { _, _ ->
					setMaintenance(true, edit.text?.toString().orEmpty().trim())
				}
				.setNeutralButton(R.string.mango_admin_maintenance_turn_off) { _, _ ->
					setMaintenance(false, "")
				}
				.setNegativeButton(android.R.string.cancel, null)
				.show()
		}
	}

	private fun setMaintenance(on: Boolean, message: String) {
		lifecycleScope.launch {
			runCatching { account.setMaintenance(on, message) }
				.onSuccess {
					Toast.makeText(
						this@MangoAdminActivity,
						if (on) R.string.mango_admin_maintenance_is_on else R.string.mango_admin_maintenance_is_off,
						Toast.LENGTH_SHORT,
					).show()
				}
				.onFailure { Toast.makeText(this@MangoAdminActivity, it.message, Toast.LENGTH_SHORT).show() }
		}
	}

	override fun onApplyWindowInsets(v: View, insets: WindowInsetsCompat): WindowInsetsCompat {
		val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars())
		viewBinding.appbar.updatePadding(left = bars.left, right = bars.right)
		viewBinding.recyclerView.updatePadding(left = bars.left, right = bars.right, bottom = bars.bottom)
		return WindowInsetsCompat.Builder(insets)
			.setInsets(WindowInsetsCompat.Type.systemBars(), Insets.NONE)
			.build()
	}

	private fun search(delayMs: Long) {
		searchJob?.cancel()
		searchJob = lifecycleScope.launch {
			delay(delayMs)
			viewBinding.progressBar.isVisible = true
			try {
				val users = account.findUsers(viewBinding.editSearch.text?.toString().orEmpty())
					.filterNot { it.isAdmin }
				adapter.items = users
				viewBinding.textViewEmpty.isVisible = users.isEmpty()
			} catch (e: CancellationException) {
				throw e
			} catch (e: Exception) {
				Toast.makeText(this@MangoAdminActivity, e.message ?: getString(R.string.error_occurred), Toast.LENGTH_LONG).show()
			} finally {
				viewBinding.progressBar.isVisible = false
			}
		}
	}

	private fun showGrantDialog(user: MangoAccount.User) {
		val plans = arrayOf("monthly", "yearly", "none")
		val titles = arrayOf(
			getString(R.string.mango_pro_monthly),
			getString(R.string.mango_pro_yearly),
			getString(R.string.mango_pro_remove),
		)
		MaterialAlertDialogBuilder(this)
			.setTitle(user.username)
			.setItems(titles) { _, which -> grant(user.username, plans[which]) }
			.setNegativeButton(android.R.string.cancel, null)
			.show()
	}

	private fun grant(username: String, plan: String) {
		lifecycleScope.launch {
			viewBinding.progressBar.isVisible = true
			try {
				val updated = account.grantPro(username, plan)
				adapter.items = adapter.items.map { if (it.username.equals(username, true)) updated else it }
				Toast.makeText(this@MangoAdminActivity, R.string.mango_admin_done, Toast.LENGTH_SHORT).show()
			} catch (e: CancellationException) {
				throw e
			} catch (e: Exception) {
				Toast.makeText(this@MangoAdminActivity, e.message ?: getString(R.string.error_occurred), Toast.LENGTH_LONG).show()
			} finally {
				viewBinding.progressBar.isVisible = false
			}
		}
	}

	private fun statusOf(user: MangoAccount.User): String = if (user.isPro && user.proUntil != null) {
		val plan = if (user.proPlan == "yearly") R.string.mango_pro_yearly else R.string.mango_pro_monthly
		getString(plan) + " · " + getString(
			R.string.mango_pro_active_until,
			DateFormat.getDateInstance(DateFormat.MEDIUM).format(Date(user.proUntil)),
		)
	} else {
		getString(R.string.mango_pro_free)
	}

	private inner class UsersAdapter : RecyclerView.Adapter<Holder>() {

		var items: List<MangoAccount.User> = emptyList()
			set(value) {
				field = value
				@Suppress("NotifyDataSetChanged")
				notifyDataSetChanged()
			}

		override fun onCreateViewHolder(parent: ViewGroup, viewType: Int) = Holder(
			LayoutInflater.from(parent.context).inflate(android.R.layout.simple_list_item_2, parent, false),
		)

		override fun getItemCount() = items.size

		override fun onBindViewHolder(holder: Holder, position: Int) {
			val user = items[position]
			holder.title.text = user.username
			holder.summary.text = statusOf(user)
			holder.itemView.setOnClickListener { showGrantDialog(user) }
		}
	}

	private class Holder(view: View) : RecyclerView.ViewHolder(view) {
		val title: android.widget.TextView = view.findViewById(android.R.id.text1)
		val summary: android.widget.TextView = view.findViewById(android.R.id.text2)

		init {
			val pad = (16 * view.resources.displayMetrics.density).toInt()
			view.setPadding(pad, pad / 2, pad, pad / 2)
			view.setBackgroundResource(
				view.context.obtainStyledAttributes(intArrayOf(android.R.attr.selectableItemBackground)).run {
					getResourceId(0, 0).also { recycle() }
				},
			)
		}
	}

	private companion object {
		const val MENU_TEST_ADS = 7001
		const val MENU_ADS_STATUS = 7002
		const val MENU_MAINTENANCE = 7003
	}
}
