package org.koitharu.kotatsu.core.ads

import android.app.Activity
import android.content.Context
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.LinearLayout
import androidx.core.graphics.Insets
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.updatePadding
import com.google.android.gms.ads.AdListener
import com.google.android.gms.ads.AdRequest
import com.google.android.gms.ads.AdSize
import com.google.android.gms.ads.AdView
import com.google.android.gms.ads.LoadAdError
import com.google.android.gms.ads.MobileAds
import com.startapp.sdk.ads.banner.Banner
import com.startapp.sdk.adsbase.StartAppAd
import com.startapp.sdk.adsbase.StartAppSDK
import org.koitharu.kotatsu.BuildConfig
import org.koitharu.kotatsu.account.MangoAccount
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Mango: banners at the bottom of the screens. AdMob first; when it has nothing to show, Start.io takes its place.
 * Nobody with Pro sees any.
 */
object MangoAds {

	private val isStarted = AtomicBoolean(false)

	/** Screens that get a banner under their content (the main screen places its own above the bottom bar). */
	private val BANNER_SCREENS = setOf(
		"ExtensionsActivity",
		"InstalledSourcesActivity",
		"SourcesCatalogActivity",
		"MangaListActivity",
		"SearchActivity",
		"FavouriteCategoriesActivity",
		"MangaDirectoriesActivity",
		"StatsActivity",
		"AlternativesActivity",
		"FragmentContainerActivity",
	)

	fun init(context: Context) {
		if (!isStarted.compareAndSet(false, true)) return
		val app = context.applicationContext
		runCatching {
			StartAppSDK.init(app, BuildConfig.STARTIO_APP_ID, false)
			StartAppAd.disableSplash()
			StartAppAd.disableAutoInterstitial()
		}
		Thread {
			runCatching { MobileAds.initialize(app) }
		}.start()
	}

	fun wantsBanner(activity: Activity): Boolean = activity.javaClass.simpleName in BANNER_SCREENS

	/** Puts [content] above an (empty) banner frame; the frame takes the bottom inset while it is shown. */
	fun wrapWithBanner(activity: Activity, content: View): Pair<View, FrameLayout> {
		val wrapper = LinearLayout(activity)
		wrapper.orientation = LinearLayout.VERTICAL
		val banner = FrameLayout(activity)
		banner.visibility = View.GONE
		wrapper.addView(content, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
		wrapper.addView(banner, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
		ViewCompat.setOnApplyWindowInsetsListener(wrapper) { _, insets ->
			if (banner.visibility == View.VISIBLE) {
				val types = WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout()
				val bars = insets.getInsets(types)
				banner.updatePadding(bottom = bars.bottom)
				val inner = WindowInsetsCompat.Builder(insets)
					.setInsets(types, Insets.of(bars.left, bars.top, bars.right, 0))
					.build()
				ViewCompat.dispatchApplyWindowInsets(content, inner)
			} else {
				ViewCompat.dispatchApplyWindowInsets(content, insets)
			}
			WindowInsetsCompat.CONSUMED
		}
		return wrapper to banner
	}

	/** Puts a banner as wide as the screen into [container] (once) and loads it. */
	fun showBanner(activity: Activity, container: FrameLayout) {
		if (MangoAccount.isProNow) {
			// Pro: no ads
			destroy(container)
			setShown(container, false)
			return
		}
		setShown(container, true)
		if (container.childCount > 0) return
		runCatching {
			val adView = AdView(activity)
			adView.adUnitId = BuildConfig.ADMOB_BANNER_ID
			adView.setAdSize(bannerSize(activity))
			adView.adListener = object : AdListener() {
				override fun onAdFailedToLoad(error: LoadAdError) {
					if (activity.isFinishing || activity.isDestroyed) return
					adView.destroy()
					container.removeAllViews()
					showStartIo(activity, container)
				}
			}
			container.addView(adView, centered())
			adView.loadAd(AdRequest.Builder().build())
		}.onFailure {
			container.removeAllViews()
			showStartIo(activity, container)
		}
	}

	private fun showStartIo(activity: Activity, container: FrameLayout) {
		runCatching {
			container.addView(Banner(activity), centered())
		}
	}

	private fun setShown(container: FrameLayout, shown: Boolean) {
		val visibility = if (shown) View.VISIBLE else View.GONE
		if (container.visibility != visibility) {
			container.visibility = visibility
			(container.parent as? View)?.let(ViewCompat::requestApplyInsets)
		}
	}

	fun destroy(container: FrameLayout) {
		(container.getChildAt(0) as? AdView)?.destroy()
		container.removeAllViews()
	}

	private fun centered() = FrameLayout.LayoutParams(
		ViewGroup.LayoutParams.WRAP_CONTENT,
		ViewGroup.LayoutParams.WRAP_CONTENT,
		Gravity.CENTER,
	)

	private fun bannerSize(activity: Activity): AdSize {
		val metrics = activity.resources.displayMetrics
		val widthDp = (metrics.widthPixels / metrics.density).toInt()
		return AdSize.getCurrentOrientationAnchoredAdaptiveBannerAdSize(activity, widthDp)
	}
}
