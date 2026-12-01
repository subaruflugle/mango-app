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

	/** Screens with the small Start.io banner on top (AdMob stays at the bottom). */
	private val TOP_SCREENS = BANNER_SCREENS + setOf("MainActivity", "DownloadsActivity")

	fun wantsBanner(activity: Activity): Boolean = activity.javaClass.simpleName in BANNER_SCREENS

	fun wantsTopBanner(activity: Activity): Boolean = activity.javaClass.simpleName in TOP_SCREENS

	class Frames(val root: View, val top: FrameLayout?, val bottom: FrameLayout?)

	/**
	 * Puts [content] between an (empty) Start.io frame on top and an AdMob frame at the bottom;
	 * each frame takes its edge's inset while it is shown, so the content does not leave room for the bars twice.
	 */
	fun wrap(activity: Activity, content: View, withTop: Boolean, withBottom: Boolean): Frames {
		val wrapper = LinearLayout(activity)
		wrapper.orientation = LinearLayout.VERTICAL
		val top = if (withTop) FrameLayout(activity).apply { visibility = View.GONE } else null
		val bottom = if (withBottom) FrameLayout(activity).apply { visibility = View.GONE } else null
		top?.let { wrapper.addView(it, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)) }
		wrapper.addView(content, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
		bottom?.let { wrapper.addView(it, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)) }
		ViewCompat.setOnApplyWindowInsetsListener(wrapper) { _, insets ->
			val types = WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout()
			val bars = insets.getInsets(types)
			val topShown = top?.visibility == View.VISIBLE
			val bottomShown = bottom?.visibility == View.VISIBLE
			top?.updatePadding(top = if (topShown) bars.top else 0)
			bottom?.updatePadding(bottom = if (bottomShown) bars.bottom else 0)
			val inner = WindowInsetsCompat.Builder(insets)
				.setInsets(
					types,
					Insets.of(bars.left, if (topShown) 0 else bars.top, bars.right, if (bottomShown) 0 else bars.bottom),
				)
				.build()
			ViewCompat.dispatchApplyWindowInsets(content, inner)
			WindowInsetsCompat.CONSUMED
		}
		return Frames(wrapper, top, bottom)
	}

	/** AdMob banner as wide as the screen in [container] (once); the frame hides itself if there is no ad. */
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
					setShown(container, false)
				}
			}
			container.addView(adView, centered())
			adView.loadAd(AdRequest.Builder().build())
		}.onFailure {
			container.removeAllViews()
			setShown(container, false)
		}
	}

	/** Small Start.io banner in [container] (once). */
	fun showTopBanner(activity: Activity, container: FrameLayout) {
		if (MangoAccount.isProNow) {
			container.removeAllViews()
			setShown(container, false)
			return
		}
		setShown(container, true)
		if (container.childCount > 0) return
		runCatching {
			container.addView(Banner(activity), centered())
		}.onFailure {
			setShown(container, false)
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
