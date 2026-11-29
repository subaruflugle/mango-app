// Adapted from https://github.com/mihonapp/mihon
// Copyright The Mihon Open Source Project, Apache License 2.0
package eu.kanade.tachiyomi.network

import android.content.Context
import android.webkit.WebSettings
import okhttp3.OkHttpClient

/**
 * Mango: what Mihon / Tachiyomi extensions get as their network. Same public members as Mihon's, so extensions
 * built against extensions-lib find what they call; underneath it is Mango's own HTTP client, which already
 * shares the WebView cookies and reports Cloudflare challenges so the usual "solve captcha" screen appears.
 */
class NetworkHelper(
	private val context: Context,
	baseClient: OkHttpClient,
) {

	val cookieJar = AndroidCookieJar()

	val client: OkHttpClient = baseClient

	/**
	 * @deprecated Since extension-lib 1.5
	 */
	@Deprecated("The regular client handles Cloudflare by default")
	@Suppress("UNUSED")
	val cloudflareClient: OkHttpClient get() = client

	private val userAgent: String by lazy {
		runCatching { WebSettings.getDefaultUserAgent(context) }.getOrNull()
			?: System.getProperty("http.agent")
			?: DEFAULT_USER_AGENT
	}

	fun defaultUserAgentProvider(): String = userAgent

	private companion object {
		const val DEFAULT_USER_AGENT =
			"Mozilla/5.0 (Linux; Android 14; Mobile) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0 Mobile Safari/537.36"
	}
}
