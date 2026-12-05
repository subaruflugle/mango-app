package org.koitharu.kotatsu.core.ads

import android.app.Activity
import android.content.Context
import android.view.View
import android.widget.FrameLayout
import org.koitharu.kotatsu.account.MangoAccount

/**
 * Mango: banners are gone (no AdMob, no Start.io). What is left is the sponsor page that opens when a free
 * account starts a download; Pro accounts do not see it.
 */
object MangoAds {

	/** The admin can switch the download page on for himself to check it (Pro users never see it). */
	@Volatile
	var adminTest = false

	val showsAds: Boolean
		get() = !MangoAccount.isProNow || adminTest

	@Volatile
	var admobStatus = "-"
		private set

	@Volatile
	var startioStatus = "-"
		private set

	fun init(context: Context) {
		adminTest = context.getSharedPreferences("mango_account", Context.MODE_PRIVATE).getBoolean("admin_test_ads", false)
	}

	fun wantsBanner(activity: Activity): Boolean = false

	fun wantsTopBanner(activity: Activity): Boolean = false

	class Frames(val root: View, val top: FrameLayout?, val bottom: FrameLayout?)

	fun wrap(activity: Activity, content: View, withTop: Boolean, withBottom: Boolean): Frames =
		Frames(content, null, null)

	fun showBanner(activity: Activity, container: FrameLayout) = hide(container)

	fun showTopBanner(activity: Activity, container: FrameLayout) = hide(container)

	fun destroy(container: FrameLayout) = hide(container)

	private fun hide(container: FrameLayout) {
		container.removeAllViews()
		container.visibility = View.GONE
	}
}
