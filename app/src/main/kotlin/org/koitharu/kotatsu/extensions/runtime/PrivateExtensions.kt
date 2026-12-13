package org.koitharu.kotatsu.extensions.runtime

import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import androidx.core.content.pm.PackageInfoCompat
import java.io.File
import java.io.IOException

/**
 * Koma: extensions live inside the app. The APK is kept in the app's own folder and its classes are loaded from
 * there, so nothing is installed on the phone and nothing shows up next to the other apps.
 */
object PrivateExtensions {

	private const val EXTENSION_FEATURE = "tachiyomi.extension"

	fun dir(context: Context): File = File(context.filesDir, "ext_apks").apply { mkdirs() }

	fun file(context: Context, pkg: String): File = File(dir(context), "$pkg.apk")

	@Suppress("DEPRECATION")
	private const val FLAGS = PackageManager.GET_CONFIGURATIONS or PackageManager.GET_META_DATA

	/** The package info of an APK file, pointed at the file so its label and icon can be read. */
	@SuppressLint("QueryPermissionsNeeded")
	fun read(context: Context, apk: File): PackageInfo? {
		val info = context.packageManager.getPackageArchiveInfo(apk.absolutePath, FLAGS) ?: return null
		info.applicationInfo?.let {
			it.sourceDir = apk.absolutePath
			it.publicSourceDir = apk.absolutePath
		}
		return info
	}

	fun isExtension(info: PackageInfo) = info.reqFeatures.orEmpty().any { it.name == EXTENSION_FEATURE }

	fun all(context: Context): List<PackageInfo> =
		dir(context).listFiles { f -> f.extension == "apk" }.orEmpty()
			.mapNotNull { runCatching { read(context, it) }.getOrNull() }
			.filter { isExtension(it) }

	fun version(context: Context, pkg: String): Long? {
		val f = file(context, pkg)
		if (!f.exists()) return null
		return read(context, f)?.let { PackageInfoCompat.getLongVersionCode(it) }
	}

	/** Moves a downloaded APK into the app's folder. Returns the package name. */
	fun install(context: Context, apk: File): String {
		val info = read(context, apk) ?: throw IOException("Not a valid extension file")
		if (!isExtension(info)) throw IOException("Not a valid extension file")
		val target = file(context, info.packageName)
		if (target.exists()) {
			target.setWritable(true)
			target.delete()
		}
		apk.copyTo(target, overwrite = true)
		// Android only loads code from a file that cannot be written
		target.setReadOnly()
		apk.delete()
		return info.packageName
	}

	fun remove(context: Context, pkg: String): Boolean {
		val f = file(context, pkg)
		if (!f.exists()) return false
		f.setWritable(true)
		return f.delete()
	}
}
