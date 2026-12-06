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
		setupSections()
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

	/** Sections at the top of the panel: users and maintenance. */
	private fun setupSections() {
		val tabs = viewBinding.tabs
		tabs.addTab(tabs.newTab().setText(R.string.mango_admin_tab_users))
		tabs.addTab(tabs.newTab().setText(R.string.mango_admin_maintenance))
		tabs.addOnTabSelectedListener(object : com.google.android.material.tabs.TabLayout.OnTabSelectedListener {
			override fun onTabSelected(tab: com.google.android.material.tabs.TabLayout.Tab) = showSection(tab.position)
			override fun onTabUnselected(tab: com.google.android.material.tabs.TabLayout.Tab) = Unit
			override fun onTabReselected(tab: com.google.android.material.tabs.TabLayout.Tab) = showSection(tab.position)
		})
		viewBinding.buttonMaintenanceOn.setOnClickListener {
			setMaintenance(true, viewBinding.editMaintenance.text?.toString().orEmpty().trim())
		}
		viewBinding.buttonMaintenanceOff.setOnClickListener { setMaintenance(false, "") }
	}

	private fun showSection(position: Int) {
		viewBinding.panelUsers.isVisible = position == 0
		viewBinding.panelMaintenance.isVisible = position == 1
		when (position) {
			1 -> loadMaintenance()
		}
	}

	private fun loadMaintenance() {
		lifecycleScope.launch {
			viewBinding.progressBar.isVisible = true
			val state = account.maintenance()
			viewBinding.progressBar.isVisible = false
			showMaintenanceState(state?.first == true)
			if (viewBinding.editMaintenance.text.isNullOrEmpty()) {
				viewBinding.editMaintenance.setText(
					state?.second?.takeIf { it.isNotBlank() } ?: getString(R.string.mango_maintenance_default),
				)
			}
		}
	}

	private fun showMaintenanceState(on: Boolean) {
		viewBinding.textMaintenanceState.setText(
			if (on) R.string.mango_admin_maintenance_is_on else R.string.mango_admin_maintenance_is_off,
		)
		viewBinding.textMaintenanceState.setTextColor(if (on) 0xFFE53935.toInt() else 0xFF43A047.toInt())
	}

	private fun setMaintenance(on: Boolean, message: String) {
		lifecycleScope.launch {
			runCatching { account.setMaintenance(on, message) }
				.onSuccess {
					showMaintenanceState(on)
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
		viewBinding.panelMaintenance.updatePadding(left = bars.left, right = bars.right, bottom = bars.bottom)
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
		val plans = arrayOf("monthly", "yearly", "none", "delete")
		val titles = arrayOf(
			getString(R.string.mango_pro_monthly),
			getString(R.string.mango_pro_yearly),
			getString(R.string.mango_pro_remove),
			getString(R.string.koma_admin_delete_user),
		)
		MaterialAlertDialogBuilder(this)
			.setTitle(user.username)
			.setItems(titles) { _, which ->
				if (plans[which] == "delete") confirmDelete(user) else grant(user.username, plans[which])
			}
			.setNegativeButton(android.R.string.cancel, null)
			.show()
	}

	private fun confirmDelete(user: MangoAccount.User) {
		MaterialAlertDialogBuilder(this)
			.setTitle(R.string.koma_admin_delete_user)
			.setMessage(getString(R.string.koma_admin_delete_confirm, user.username))
			.setNegativeButton(android.R.string.cancel, null)
			.setPositiveButton(R.string.koma_delete_confirm) { _, _ ->
				lifecycleScope.launch {
					viewBinding.progressBar.isVisible = true
					try {
						account.adminDeleteUser(user.username)
						adapter.items = adapter.items.filterNot { it.username.equals(user.username, true) }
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
}
