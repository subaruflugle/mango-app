package org.koitharu.kotatsu.core.ads

import android.app.Activity
import android.content.Context
import android.view.ViewGroup
import android.widget.FrameLayout
import com.google.android.gms.ads.AdRequest
import com.google.android.gms.ads.AdSize
import com.google.android.gms.ads.AdView
import com.google.android.gms.ads.MobileAds
import org.koitharu.kotatsu.BuildConfig
import java.util.concurrent.atomic.AtomicBoolean

/** Mango: AdMob banners, shown under History, Sources and Downloads. */
object MangoAds {

	private val isStarted = AtomicBoolean(false)

	fun init(context: Context) {
		if (!isStarted.compareAndSet(false, true)) return
		Thread {
			runCatching { MobileAds.initialize(context.applicationContext) }
		}.start()
	}

	/** Puts a banner as wide as the screen into [container] (once) and loads it. */
	fun showBanner(activity: Activity, container: FrameLayout) {
		if (org.koitharu.kotatsu.account.MangoAccount.isProNow) {
			// Pro: no ads
			destroy(container)
			container.visibility = android.view.View.GONE
			return
		}
		if (container.childCount > 0) return
		runCatching {
			val adView = AdView(activity)
			adView.adUnitId = BuildConfig.ADMOB_BANNER_ID
			adView.setAdSize(bannerSize(activity))
			container.addView(
				adView,
				FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, android.view.Gravity.CENTER),
			)
			adView.loadAd(AdRequest.Builder().build())
		}
	}

	fun destroy(container: FrameLayout) {
		(container.getChildAt(0) as? AdView)?.destroy()
		container.removeAllViews()
	}

	private fun bannerSize(activity: Activity): AdSize {
		val metrics = activity.resources.displayMetrics
		val widthDp = (metrics.widthPixels / metrics.density).toInt()
		return AdSize.getCurrentOrientationAnchoredAdaptiveBannerAdSize(activity, widthDp)
	}
}
