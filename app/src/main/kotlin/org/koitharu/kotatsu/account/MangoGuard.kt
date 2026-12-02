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
			throw SecurityException("This copy of Mango has been modified")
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

	/** A newer release, asked from Mango's own server first and from GitHub if that does not answer; null if none. */
	suspend fun findUpdate(client: OkHttpClient): Update? = withContext(Dispatchers.IO) {
		runCatching {
			val own = runCatching {
				val request = Request.Builder().url(BuildConfig.MANGO_SERVER_URL.trimEnd('/') + "/api/latest").build()
				client.newCall(request).execute().use { response ->
					if (!response.isSuccessful) return@use null
					val json = JSONObject(response.body.string())
					val name = json.getString("version")
					if (name.isEmpty()) return@use null
					Update(name, json.optString("apk"), json.optString("page"))
				}
			}.getOrNull()
			val found = own ?: run {
				val request = Request.Builder()
					.url("https://api.github.com/repos/${BuildConfig.MANGO_REPO}/releases/latest")
					.header("Accept", "application/vnd.github+json")
					.build()
				client.newCall(request).execute().use { response ->
					if (!response.isSuccessful) return@use null
					val json = JSONObject(response.body.string())
					val name = json.getString("tag_name").removePrefix("v")
					val page = json.optString("html_url")
					Update(name, page, page)
				}
			}
			found?.takeIf { versionCode(it.versionName) > BuildConfig.VERSION_CODE }
		}.getOrNull()
	}

	/** Same numbering as the build: 100000 + major * 10000 + minor * 100 + patch. */
	fun versionCode(name: String): Int {
		val p = name.split('.').map { it.filter(Char::isDigit).toIntOrNull() ?: 0 }
		return 100000 + p.getOrElse(0) { 0 } * 10000 + p.getOrElse(1) { 0 } * 100 + p.getOrElse(2) { 0 }
	}

	/**
	 * Ads are blocked when ad servers do not resolve, or resolve to nowhere, while the internet works; or when the
	 * phone uses a known ad-blocking Private DNS.
	 */
	suspend fun isAdBlocked(context: Context): Boolean = withContext(Dispatchers.IO) {
		if (usesBlockingPrivateDns(context)) return@withContext true
		if (resolve("www.google.com") == null && resolve("cloudflare.com") == null) {
			return@withContext false // offline: nothing to say
		}
		AD_HOSTS.any { host ->
			// asked twice, so one lost answer does not count
			val first = resolve(host)
			val addresses = if (first == null || isNowhere(first)) resolve(host) else first
			addresses == null || isNowhere(addresses)
		}
	}

	private fun resolve(host: String): Array<InetAddress>? =
		runCatching { InetAddress.getAllByName(host) }.getOrNull()?.takeIf { it.isNotEmpty() }

	private fun isNowhere(addresses: Array<InetAddress>) = addresses.all {
		it.isAnyLocalAddress || it.isLoopbackAddress || it.isLinkLocalAddress || it.hostAddress == "0.0.0.0"
	}

	private fun usesBlockingPrivateDns(context: Context): Boolean {
		if (Build.VERSION.SDK_INT < Build.VERSION_CODES.P) return false
		val cm = context.getSystemService(ConnectivityManager::class.java) ?: return false
		val name = runCatching { cm.getLinkProperties(cm.activeNetwork)?.privateDnsServerName }.getOrNull()
			?.lowercase() ?: return false
		return BLOCKING_DNS.any { it in name }
	}

	private val AD_HOSTS = listOf("googleads.g.doubleclick.net", "pagead2.googlesyndication.com")
	private val BLOCKING_DNS = listOf(
		"adguard", "nextdns", "adblock", "blokada", "ahadns", "mullvad", "controld", "rethink", "dns.sb",
		"noads", "ad-block", "dnsforge", "libredns", "tiar.app", "alekberg",
	)
}
