package org.koitharu.kotatsu.core.ui

import android.content.Context
import android.content.Intent
import android.content.res.Configuration
import android.os.Build
import android.os.Bundle
import android.view.KeyEvent
import android.view.View
import android.widget.Toast
import androidx.activity.enableEdgeToEdge
import androidx.annotation.CallSuper
import androidx.appcompat.app.AppCompatActivity
import androidx.appcompat.app.AppCompatDelegate
import androidx.appcompat.view.ActionMode
import androidx.appcompat.widget.Toolbar
import androidx.core.app.ActivityCompat
import androidx.core.view.OnApplyWindowInsetsListener
import androidx.core.view.ViewCompat
import androidx.fragment.app.FragmentManager
import androidx.viewbinding.ViewBinding
import dagger.hilt.android.EntryPointAccessors
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOf
import org.koitharu.kotatsu.BuildConfig
import org.koitharu.kotatsu.R
import org.koitharu.kotatsu.core.exceptions.resolve.ExceptionResolver
import org.koitharu.kotatsu.core.nav.AppRouter
import org.koitharu.kotatsu.core.ui.util.ActionModeDelegate
import org.koitharu.kotatsu.core.util.ext.isWebViewUnavailable
import org.koitharu.kotatsu.main.ui.protect.ScreenshotPolicyHelper
import androidx.appcompat.R as appcompatR

private var spaceLaunched = false

abstract class BaseActivity<B : ViewBinding> :
	AppCompatActivity(),
	OnApplyWindowInsetsListener,
	ScreenshotPolicyHelper.ContentContainer {

	private var isAmoledTheme = false

	lateinit var viewBinding: B
		private set

	protected lateinit var exceptionResolver: ExceptionResolver
		private set

	@JvmField
	val actionModeDelegate = ActionModeDelegate()

	private lateinit var entryPoint: BaseActivityEntryPoint

	override fun attachBaseContext(newBase: Context) {
		entryPoint = EntryPointAccessors.fromApplication<BaseActivityEntryPoint>(newBase.applicationContext)
		if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) {
			AppCompatDelegate.setApplicationLocales(entryPoint.settings.appLocales)
		}
		super.attachBaseContext(newBase)
	}

	/**
	 * If true (default), apply the app's color-scheme theme overlay on top of the manifest theme.
	 * Override to false for activities whose manifest theme must be preserved as-is.
	 */
	protected open val applyColorSchemeTheme: Boolean = true

	override fun onCreate(savedInstanceState: Bundle?) {
		val settings = entryPoint.settings
		isAmoledTheme = settings.isAmoledTheme
		if (applyColorSchemeTheme) {
			setTheme(settings.colorScheme.styleResId)
			// Mango: the colour picked from the palette replaces the wallpaper colours Expressive is built on
			val seed = org.koitharu.kotatsu.settings.MangoColorPicker.get(this)
			if (seed != 0 && org.koitharu.kotatsu.settings.MangoColorPicker.isSupported) {
				runCatching {
					com.google.android.material.color.DynamicColors.applyToActivityIfAvailable(
						this,
						com.google.android.material.color.DynamicColorsOptions.Builder()
							.setContentBasedSource(seed)
							.setThemeOverlay(settings.colorScheme.styleResId)
							.build(),
					)
				}
			}
			if (isAmoledTheme) {
				setTheme(R.style.ThemeOverlay_Kotatsu_Amoled)
			}
		}
		putDataToExtras(intent)
		exceptionResolver = entryPoint.exceptionResolverFactory.create(this)
		if (applyColorSchemeTheme) {
			enableEdgeToEdge()
		}
		super.onCreate(savedInstanceState)
		noScreenTransitions()
		// Mango: the label from the manifest is resolved in the system language, so it can stay English when
		// the app itself is set to Arabic; read it again in the app's language.
		runCatching {
			@Suppress("DEPRECATION")
			val labelRes = packageManager.getActivityInfo(componentName, 0).labelRes
			if (labelRes != 0) setTitle(labelRes)
		}
	}

	/** Koma: stars and planets that fly out of taps and rush by on page changes. */
	private var spaceFx: org.koitharu.kotatsu.core.ui.space.SpaceFxView? = null
	private var spaceTapSpy: org.koitharu.kotatsu.core.ui.space.SpaceFxView.TapSpy? = null
	private var spaceCalmUntil = 0L

	/** The screen-to-screen animation is part of the theme, so when the reader turned it off we cancel it here. */
	private fun noScreenTransitions() {
		if (org.koitharu.kotatsu.core.ui.space.SpaceFx.enabled(this, org.koitharu.kotatsu.core.ui.space.SpaceFx.KEY_TRANSITION)) return
		if (android.os.Build.VERSION.SDK_INT >= 34) {
			overrideActivityTransition(OVERRIDE_TRANSITION_OPEN, 0, 0)
			overrideActivityTransition(OVERRIDE_TRANSITION_CLOSE, 0, 0)
		} else {
			@Suppress("DEPRECATION")
			overridePendingTransition(0, 0)
		}
	}

	override fun finish() {
		super.finish()
		if (android.os.Build.VERSION.SDK_INT < 34 &&
			!org.koitharu.kotatsu.core.ui.space.SpaceFx.enabled(this, org.koitharu.kotatsu.core.ui.space.SpaceFx.KEY_TRANSITION)
		) {
			@Suppress("DEPRECATION")
			overridePendingTransition(0, 0)
		}
	}

	private fun addSpaceFx() {
		if (this is BaseFullscreenActivity<*>) return
		val name = javaClass.simpleName
		if (name == "ReaderActivity" || name == "ImageActivity" || name == "ColorFilterConfigActivity") return
		val content = findViewById<android.view.ViewGroup>(android.R.id.content) ?: return
		val fx = org.koitharu.kotatsu.core.ui.space.SpaceFxView(this)
		content.addView(
			fx,
			android.view.ViewGroup.LayoutParams(
				android.view.ViewGroup.LayoutParams.MATCH_PARENT,
				android.view.ViewGroup.LayoutParams.MATCH_PARENT,
			),
		)
		spaceFx = fx
		spaceTapSpy = org.koitharu.kotatsu.core.ui.space.SpaceFxView.TapSpy(this)
		supportFragmentManager.registerFragmentLifecycleCallbacks(
			org.koitharu.kotatsu.core.ui.space.SpaceFx.fragmentCallbacks({ spaceFx }, { spaceCalmUntil }),
			true,
		)
	}

	override fun dispatchTouchEvent(ev: android.view.MotionEvent): Boolean {
		spaceTapSpy?.feed(ev, spaceFx)
		return super.dispatchTouchEvent(ev)
	}

	/** Mango: twinkling stars over every screen except the reader and image viewers. */
	private fun addMangoStars() {
		if (this is BaseFullscreenActivity<*>) return
		val name = javaClass.simpleName
		if (name == "ReaderActivity" || name == "ImageActivity" || name == "ColorFilterConfigActivity") return
		val effect = org.koitharu.kotatsu.core.ui.widgets.MangoEffectsView.chosen(this) ?: return
		val content = findViewById<android.view.ViewGroup>(android.R.id.content) ?: return
		val stars = org.koitharu.kotatsu.core.ui.widgets.MangoEffectsView(this, effect)
		stars.setPrimaryColor(
			com.google.android.material.color.MaterialColors.getColor(this, androidx.appcompat.R.attr.colorPrimary, 0xFFFFFFFF.toInt()),
		)
		content.addView(
			stars,
			android.view.ViewGroup.LayoutParams(
				android.view.ViewGroup.LayoutParams.MATCH_PARENT,
				android.view.ViewGroup.LayoutParams.MATCH_PARENT,
			),
		)
	}

	/** Mango: the ad banner under this screen's content, on the screens that have one. */
	private var mangoBanner: android.widget.FrameLayout? = null
	private var mangoTopBanner: android.widget.FrameLayout? = null

	/** Koma: the chosen wallpaper goes behind every screen except the reader and image viewers. */
	private fun applyWallpaper() {
		if (this is BaseFullscreenActivity<*>) return
		val name = javaClass.simpleName
		if (name == "ReaderActivity" || name == "ImageActivity" || name == "ColorFilterConfigActivity") return
		org.koitharu.kotatsu.wallpaper.Wallpapers.apply(this)
	}

	override fun onResume() {
		super.onResume()
		applyWallpaper()
		spaceCalmUntil = android.os.SystemClock.uptimeMillis() + 900
		if (spaceLaunched) {
			spaceFx?.let { fx -> fx.post { org.koitharu.kotatsu.core.ui.space.SpaceFx.warpOnce(fx) } }
		}
		spaceLaunched = true
		mangoBanner?.let { org.koitharu.kotatsu.core.ads.MangoAds.showBanner(this, it) }
		mangoTopBanner?.let { org.koitharu.kotatsu.core.ads.MangoAds.showTopBanner(this, it) }
	}

	override fun onDestroy() {
		mangoBanner?.let { org.koitharu.kotatsu.core.ads.MangoAds.destroy(it) }
		mangoTopBanner?.removeAllViews()
		super.onDestroy()
	}

	override fun onPostCreate(savedInstanceState: Bundle?) {
		super.onPostCreate(savedInstanceState)
		applyWallpaper()
		addMangoStars()
		addSpaceFx()
		onBackPressedDispatcher.addCallback(actionModeDelegate)
	}

	override fun onNewIntent(intent: Intent) {
		putDataToExtras(intent)
		super.onNewIntent(intent)
	}

	@Deprecated("Use ViewBinding", level = DeprecationLevel.ERROR)
	override fun setContentView(layoutResID: Int) = throw UnsupportedOperationException()

	@Deprecated("Use ViewBinding", level = DeprecationLevel.ERROR)
	override fun setContentView(view: View?) = throw UnsupportedOperationException()

	protected fun setContentView(binding: B) {
		this.viewBinding = binding
		val ads = org.koitharu.kotatsu.core.ads.MangoAds
		val withTop = ads.wantsTopBanner(this)
		val withBottom = ads.wantsBanner(this)
		if (withTop || withBottom) {
			val frames = ads.wrap(this, binding.root, withTop, withBottom)
			super.setContentView(frames.root)
			mangoTopBanner = frames.top
			mangoBanner = frames.bottom
		} else {
			super.setContentView(binding.root)
		}
		ViewCompat.setOnApplyWindowInsetsListener(binding.root, this)
		val toolbar = (binding.root.findViewById<View>(R.id.toolbar) as? Toolbar)
		toolbar?.let(this::setSupportActionBar)
	}

	protected fun setDisplayHomeAsUp(isEnabled: Boolean, showUpAsClose: Boolean) {
		supportActionBar?.run {
			setDisplayHomeAsUpEnabled(isEnabled)
			if (showUpAsClose) {
				setHomeAsUpIndicator(appcompatR.drawable.abc_ic_clear_material)
			}
		}
	}

	override fun onSupportNavigateUp(): Boolean {
		val fm = supportFragmentManager
		if (fm.isStateSaved) {
			return false
		}
		if (fm.backStackEntryCount > 0) {
			fm.popBackStack()
		} else {
			dispatchNavigateUp()
		}
		return true
	}

	override fun onKeyDown(keyCode: Int, event: KeyEvent?): Boolean {
		if (BuildConfig.DEBUG) {
			if (keyCode == KeyEvent.KEYCODE_VOLUME_UP) {
				ActivityCompat.recreate(this)
				return true
			} else if (keyCode == KeyEvent.KEYCODE_VOLUME_DOWN) {
				throw RuntimeException("Test crash")
			}
		}
		return super.onKeyDown(keyCode, event)
	}

	protected fun isDarkAmoledTheme(): Boolean {
		val uiMode = resources.configuration.uiMode
		val isNight = uiMode and Configuration.UI_MODE_NIGHT_MASK == Configuration.UI_MODE_NIGHT_YES
		return isNight && isAmoledTheme
	}

	@CallSuper
	override fun onSupportActionModeStarted(mode: ActionMode) {
		super.onSupportActionModeStarted(mode)
		actionModeDelegate.onSupportActionModeStarted(mode, window)
	}

	@CallSuper
	override fun onSupportActionModeFinished(mode: ActionMode) {
		super.onSupportActionModeFinished(mode)
		actionModeDelegate.onSupportActionModeFinished(mode, window)
	}

	protected open fun dispatchNavigateUp() {
		val upIntent = parentActivityIntent
		if (upIntent != null) {
			if (!navigateUpTo(upIntent)) {
				startActivity(upIntent)
			}
		} else {
			finishAfterTransition()
		}
	}

	override fun isNsfwContent(): Flow<Boolean> = flowOf(false)

	private fun putDataToExtras(intent: Intent?) {
		intent?.putExtra(AppRouter.KEY_DATA, intent.data)
	}

	protected fun setContentViewWebViewSafe(viewBindingProducer: () -> B): Boolean {
		return try {
			setContentView(viewBindingProducer())
			true
		} catch (e: Exception) {
			if (e.isWebViewUnavailable()) {
				Toast.makeText(this, R.string.web_view_unavailable, Toast.LENGTH_LONG).show()
				finishAfterTransition()
				false
			} else {
				throw e
			}
		}
	}

	protected fun hasViewBinding() = ::viewBinding.isInitialized
}
