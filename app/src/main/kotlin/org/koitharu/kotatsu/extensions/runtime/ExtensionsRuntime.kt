package org.koitharu.kotatsu.extensions.runtime

import android.annotation.SuppressLint
import android.app.Application
import android.content.Context
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.graphics.drawable.Drawable
import android.util.Log
import java.io.File
import androidx.core.content.pm.PackageInfoCompat
import dagger.hilt.android.qualifiers.ApplicationContext
import eu.kanade.tachiyomi.network.JavaScriptEngine
import eu.kanade.tachiyomi.network.NetworkHelper
import eu.kanade.tachiyomi.source.CatalogueSource
import eu.kanade.tachiyomi.source.Source
import eu.kanade.tachiyomi.source.SourceFactory
import kotlinx.serialization.json.Json
import okhttp3.OkHttpClient
import org.koitharu.kotatsu.core.network.BaseHttpClient
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.addSingleton
import uy.kohesive.injekt.api.addSingletonFactory
import javax.inject.Inject
import javax.inject.Singleton

/** An installed Mihon / Tachiyomi extension and the sources it brings. */
data class InstalledExtension(
	val pkg: String,
	val name: String,
	val versionName: String,
	val versionCode: Long,
	val sources: List<CatalogueSource>,
	val error: String?,
)

/**
 * Mango: runs Mihon / Tachiyomi extensions. Finds the installed extension apps, loads their sources with a class
 * loader of their own (Mango provides the extensions-lib classes they were built against) and keeps them.
 * Adult (NSFW) extensions are not loaded.
 */
@Singleton
class ExtensionsRuntime @Inject constructor(
	@ApplicationContext private val context: Context,
	@BaseHttpClient private val httpClient: OkHttpClient,
) {

	private val loaded = HashMap<String, InstalledExtension>()

	init {
		setUpInjekt()
		instance = this
	}

	/** A source already loaded, without looking at the installed apps (safe on the main thread). */
	@Synchronized
	fun cachedSource(id: Long): CatalogueSource? =
		loaded.values.firstNotNullOfOrNull { ext -> ext.sources.firstOrNull { it.id == id } }

	/** Installed extensions, loading the ones that are new or changed since the last call. */
	@Synchronized
	fun installed(): List<InstalledExtension> {
		val packages = findExtensionPackages()
		val present = packages.mapTo(HashSet()) { it.packageName }
		loaded.keys.retainAll(present)
		for (info in packages) {
			val code = PackageInfoCompat.getLongVersionCode(info)
			val current = loaded[info.packageName]
			if (current == null || current.versionCode != code) {
				loaded[info.packageName] = load(info, code)
			}
		}
		return loaded.values.sortedBy { it.name.lowercase() }
	}

	@Synchronized
	fun findSource(id: Long): CatalogueSource? {
		loaded.values.forEach { ext -> ext.sources.firstOrNull { it.id == id }?.let { return it } }
		return installed().firstNotNullOfOrNull { ext -> ext.sources.firstOrNull { it.id == id } }
	}

	@Synchronized
	fun findExtension(sourceId: Long): InstalledExtension? =
		loaded.values.firstOrNull { ext -> ext.sources.any { it.id == sourceId } }

	fun loadIcon(pkg: String): Drawable? = runCatching {
		val f = PrivateExtensions.file(context, pkg)
		if (f.exists()) {
			PrivateExtensions.read(context, f)?.applicationInfo?.loadIcon(context.packageManager)
		} else {
			context.packageManager.getApplicationIcon(pkg)
		}
	}.getOrNull()

	/** Takes a downloaded extension APK into the app. */
	@Synchronized
	fun installApk(apk: File) {
		val pkg = PrivateExtensions.install(context, apk)
		loaded.remove(pkg)
	}

	/** Removes an extension kept inside the app. False when it is an app installed on the phone. */
	@Synchronized
	fun removeApk(pkg: String): Boolean {
		val removed = PrivateExtensions.remove(context, pkg)
		if (removed) loaded.remove(pkg)
		return removed
	}

	@SuppressLint("QueryPermissionsNeeded")
	private fun findExtensionPackages(): List<PackageInfo> {
		@Suppress("DEPRECATION")
		val flags = PackageManager.GET_CONFIGURATIONS or PackageManager.GET_META_DATA
		val own = PrivateExtensions.all(context)
		val ownNames = own.mapTo(HashSet()) { it.packageName }
		val system = context.packageManager.getInstalledPackages(flags).filter { info ->
			info.packageName !in ownNames && info.reqFeatures.orEmpty().any { it.name == EXTENSION_FEATURE }
		}
		return own + system
	}

	private fun load(info: PackageInfo, versionCode: Long): InstalledExtension {
		val pm = context.packageManager
		val appInfo = info.applicationInfo
		val name = appInfo?.loadLabel(pm)?.toString()?.removePrefix("Tachiyomi: ")?.trim() ?: info.packageName
		val versionName = info.versionName.orEmpty()
		fun failed(reason: String) = InstalledExtension(info.packageName, name, versionName, versionCode, emptyList(), reason)

		val metaData = appInfo?.metaData ?: return failed("No metadata")
		val libVersion = metaData.getFloat(METADATA_EXTENSION_LIB).takeUnless { it == 0f }?.toString()?.toDouble()
			?: versionName.substringBeforeLast('.').toDoubleOrNull()
		if (libVersion == null || libVersion < LIB_VERSION_MIN || libVersion > LIB_VERSION_MAX) {
			return failed("Unsupported extension version $libVersion")
		}
		if (metaData.getInt(METADATA_NSFW) == 1 ) {
			return failed("Adult content")
		}
		val classNames = metaData.getString(METADATA_SOURCE_CLASS)
		if (classNames.isNullOrBlank()) return failed("No source class")
		return try {
			val classLoader = DelegateLastPathClassLoader(appInfo.sourceDir, null, context.classLoader)
			val sources = classNames.split(";")
				.map { it.trim() }
				.filter { it.isNotEmpty() }
				.map { if (it.startsWith(".")) info.packageName + it else it }
				.flatMap { className ->
					when (val obj = Class.forName(className, false, classLoader).getDeclaredConstructor().newInstance()) {
						is Source -> listOf(obj)
						is SourceFactory -> obj.createSources()
						else -> emptyList()
					}
				}
				.filterIsInstance<CatalogueSource>()
			InstalledExtension(info.packageName, name, versionName, versionCode, sources, null)
		} catch (e: Throwable) {
			Log.e(TAG, "Cannot load extension ${info.packageName}", e)
			failed(e.message ?: e.javaClass.simpleName)
		}
	}

	private fun setUpInjekt() {
		if (isInjektReady) return
		isInjektReady = true
		val app = context.applicationContext as Application
		Injekt.addSingleton<Application>(app)
		Injekt.addSingleton<Context>(app)
		Injekt.addSingletonFactory {
			Json {
				ignoreUnknownKeys = true
				explicitNulls = false
			}
		}
		Injekt.addSingletonFactory { NetworkHelper(app, httpClient) }
		Injekt.addSingletonFactory { JavaScriptEngine(app) }
	}

	companion object {

		/** For places that only have a source name and no injection, like titles. */
		@Volatile
		var instance: ExtensionsRuntime? = null
			private set

		private const val TAG = "ExtensionsRuntime"
		private const val EXTENSION_FEATURE = "tachiyomi.extension"
		private const val METADATA_SOURCE_CLASS = "tachiyomi.extension.class"
		private const val METADATA_NSFW = "tachiyomi.extension.nsfw"
		private const val METADATA_EXTENSION_LIB = "tachiyomix.extensionLib"
		private const val LIB_VERSION_MIN = 1.4
		private const val LIB_VERSION_MAX = 1.6

		@Volatile
		private var isInjektReady = false
	}
}
