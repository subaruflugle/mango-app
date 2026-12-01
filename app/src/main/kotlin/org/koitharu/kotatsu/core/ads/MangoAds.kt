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

	/** The admin can switch ads on for himself to check them (Pro users never see any). */
	@Volatile
	var adminTest = false

	val showsAds: Boolean
		get() = !MangoAccount.isProNow || adminTest

	/** What happened to the last banners, for the admin's check. */
	@Volatile
	var admobStatus = "-"
		private set

	@Volatile
	var startioStatus = "-"
		private set

	fun init(context: Context) {
		adminTest = context.getSharedPreferences("mango_account", Context.MODE_PRIVATE).getBoolean("admin_test_ads", false)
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
		if (!showsAds) {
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
				override fun onAdLoaded() {
					admobStatus = "loaded"
				}

				override fun onAdFailedToLoad(error: LoadAdError) {
					admobStatus = "failed: code ${error.code} ${error.message}"
					if (activity.isFinishing || activity.isDestroyed) return
					adView.destroy()
					container.removeAllViews()
					// Mango: nothing from AdMob (a new account often has no ads yet), so Start.io fills the place
					addStartioBanner(activity, container, bottom = true)
				}
			}
			container.addView(adView, centered())
			admobStatus = "requested"
			adView.loadAd(AdRequest.Builder().build())
		}.onFailure {
			container.removeAllViews()
			setShown(container, false)
		}
	}

	/** Small Start.io banner in [container] (once). */
	fun showTopBanner(activity: Activity, container: FrameLayout) {
		if (!showsAds) {
			container.removeAllViews()
			setShown(container, false)
			return
		}
		setShown(container, true)
		if (container.childCount > 0) return
		addStartioBanner(activity, container, bottom = false)
	}

	/** Start.io banner with a listener (made by reflection, so SDK updates cannot break the build). */
	private fun addStartioBanner(activity: Activity, container: FrameLayout, bottom: Boolean) {
		runCatching {
			val listenerClass = Class.forName("com.startapp.sdk.ads.banner.BannerListener")
			val listener = java.lang.reflect.Proxy.newProxyInstance(
				listenerClass.classLoader,
				arrayOf(listenerClass),
			) { proxy, method, args ->
				when (method.name) {
					"onReceiveAd" -> {
						startioStatus = (if (bottom) "bottom" else "top") + ": loaded"
						activity.runOnUiThread { setShown(container, true) }
					}

					"onFailedToReceiveAd" -> {
						val reason = runCatching {
							(args?.firstOrNull() as? Banner)?.javaClass?.getMethod("getErrorMessage")?.invoke(args[0])
						}.getOrNull()
						startioStatus = (if (bottom) "bottom" else "top") + ": no ad ${reason ?: ""}"
						activity.runOnUiThread {
							if (!activity.isFinishing && !activity.isDestroyed) {
								container.removeAllViews()
								setShown(container, false)
							}
						}
					}

					"toString" -> return@newProxyInstance "MangoBannerListener"
					"hashCode" -> return@newProxyInstance System.identityHashCode(proxy)
					"equals" -> return@newProxyInstance proxy === args?.firstOrNull()
				}
				null
			}
			val banner = runCatching {
				Banner::class.java.getConstructor(Activity::class.java, listenerClass).newInstance(activity, listener)
			}.getOrElse {
				Banner(activity).also { b ->
					runCatching { b.javaClass.getMethod("setBannerListener", listenerClass).invoke(b, listener) }
				}
			}
			setShown(container, true)
			container.addView(banner, centered())
			startioStatus = (if (bottom) "bottom" else "top") + ": requested"
			runCatching { banner.javaClass.getMethod("loadAd").invoke(banner) }
		}.onFailure {
			startioStatus = "error: $it"
			container.removeAllViews()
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
