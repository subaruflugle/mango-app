package org.koitharu.kotatsu.account

import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.net.ConnectivityManager
import android.os.Build
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import org.koitharu.kotatsu.BuildConfig
import java.net.InetAddress
import java.security.MessageDigest

/**
 * Mango: what has to be true for the app to run. Signed with Mango's own key, the newest version, and ads not blocked.
 */
object MangoGuard {

	/** Release builds stop at once when they are not signed with Mango's key, i.e. the APK was changed. */
	fun verifySignature(context: Context) {
		if (BuildConfig.DEBUG || BuildConfig.MANGO_CERT_SHA256.isEmpty()) return
		val digests = signingDigests(context)
		if (digests.isNotEmpty() && BuildConfig.MANGO_CERT_SHA256.lowercase() !in digests) {
			throw SecurityException("This copy has been modified")
		}
	}

	@SuppressLint("PackageManagerGetSignatures")
	@Suppress("DEPRECATION")
	private fun signingDigests(context: Context): Set<String> = runCatching {
		val pm = context.packageManager
		val signatures = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
			val info = pm.getPackageInfo(context.packageName, PackageManager.GET_SIGNING_CERTIFICATES).signingInfo
			if (info == null) emptyArray() else if (info.hasMultipleSigners()) info.apkContentsSigners else info.signingCertificateHistory
		} else {
			pm.getPackageInfo(context.packageName, PackageManager.GET_SIGNATURES).signatures
		}
		signatures.orEmpty().mapTo(HashSet()) { sig ->
			MessageDigest.getInstance("SHA-256").digest(sig.toByteArray()).joinToString("") { "%02x".format(it) }
		}
	}.getOrDefault(emptySet())

	data class Update(val versionName: String, val apkUrl: String, val pageUrl: String)

	/** A newer release on GitHub, or null (also when GitHub cannot be reached). */
	suspend fun findUpdate(client: OkHttpClient): Update? = withContext(Dispatchers.IO) {
		runCatching {
			val request = Request.Builder()
				.url("https://api.github.com/repos/${BuildConfig.MANGO_REPO}/releases/latest")
				.header("Accept", "application/vnd.github+json")
				.build()
			client.newCall(request).execute().use { response ->
				if (!response.isSuccessful) return@runCatching null
				val json = JSONObject(response.body.string())
				val name = json.getString("tag_name").removePrefix("v")
				// newer than this copy, or this copy's own release was removed: the app has to move to the newest one
				if (versionCode(name) <= BuildConfig.VERSION_CODE && releaseExists(client, BuildConfig.VERSION_NAME)) {
					return@runCatching null
				}
				val assets = json.optJSONArray("assets")
				var apk: String? = null
				for (i in 0 until (assets?.length() ?: 0)) {
					val a = assets!!.getJSONObject(i)
					val n = a.optString("name")
					if (!n.endsWith(".apk")) continue
					if (apk == null || n.contains(abiTag())) apk = a.optString("browser_download_url")
				}
				val page = json.optString("html_url")
				Update(name, apk ?: page, page)
			}
		}.getOrNull()
	}

	/** Part of the file name of the build made for this phone: the 64-bit one, the 32-bit one, or the universal one. */
	fun abiTag(): String = when {
		Build.SUPPORTED_64_BIT_ABIS.any { it == "arm64-v8a" } -> "arm64-v8a"
		Build.SUPPORTED_32_BIT_ABIS.any { it == "armeabi-v7a" } -> "armeabi-v7a"
		else -> "universal"
	}

	/** True when the release tagged with this version still exists; also true when it cannot be told (offline, rate limit). */
	private fun releaseExists(client: OkHttpClient, version: String): Boolean {
		val tag = if (version.startsWith("v")) version else "v$version"
		return runCatching {
			val request = Request.Builder()
				.url("https://api.github.com/repos/${BuildConfig.MANGO_REPO}/releases/tags/$tag")
				.header("Accept", "application/vnd.github+json")
				.build()
			client.newCall(request).execute().use { it.code != 404 }
		}.getOrDefault(true)
	}

	/** Same numbering as the build: 200000 + major * 10000 + minor * 100 + patch. */
	fun versionCode(name: String): Int {
		val p = name.split('.').map { it.filter(Char::isDigit).toIntOrNull() ?: 0 }
		return 200000 + p.getOrElse(0) { 0 } * 10000 + p.getOrElse(1) { 0 } * 100 + p.getOrElse(2) { 0 }
	}
}
