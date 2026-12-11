// Adapted from https://github.com/mihonapp/mihon
// Copyright The Mihon Open Source Project, Apache License 2.0
package eu.kanade.tachiyomi.network

import android.content.Context
import android.webkit.WebSettings
import eu.kanade.tachiyomi.network.interceptor.CloudflareInterceptor
import eu.kanade.tachiyomi.network.interceptor.UncaughtExceptionInterceptor
import eu.kanade.tachiyomi.network.interceptor.UserAgentInterceptor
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

	private val solvedAgents = context.getSharedPreferences("mango_cf_agents", Context.MODE_PRIVATE)

	/**
	 * Laid out like Mihon's: the uncaught-exception and user-agent interceptors first, Cloudflare last, since
	 * newer extensions check for them by name before they make any request.
	 */
	val client: OkHttpClient = baseClient.newBuilder().apply {
		// A dispatcher of its own: page images are fetched from inside a call of Mango's client, and sharing its
		// per-host slots left those inner calls waiting for slots the outer calls held, until they timed out.
		dispatcher(okhttp3.Dispatcher().apply { maxRequests = 64; maxRequestsPerHost = 10 })
		connectTimeout(30, java.util.concurrent.TimeUnit.SECONDS)
		readTimeout(30, java.util.concurrent.TimeUnit.SECONDS)
		callTimeout(3, java.util.concurrent.TimeUnit.MINUTES)
		retryOnConnectionFailure(true)
		val mango = interceptors().toList()
		interceptors().clear()
		addInterceptor(UncaughtExceptionInterceptor())
		addInterceptor(UserAgentInterceptor(::defaultUserAgentProvider) { host -> solvedAgents.getString(host, null) })
		addInterceptor(WeakNetworkRetryInterceptor())
		mango.filterNot { it.javaClass.simpleName in REPLACED }.forEach(::addInterceptor)
		addInterceptor(CloudflareInterceptor(context, cookieJar, ::defaultUserAgentProvider))
		networkInterceptors().removeAll { it.javaClass.simpleName in NOT_ALLOWED }
	}.build()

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
		val REPLACED = setOf("CloudFlareInterceptor", "GZipInterceptor", "CommonHeadersInterceptor")
		val NOT_ALLOWED = setOf("IgnoreGzipInterceptor", "BrotliInterceptor")

		const val DEFAULT_USER_AGENT =
			"Mozilla/5.0 (Linux; Android 14; Mobile) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0 Mobile Safari/537.36"
	}
}

/**
 * Mango: on a weak connection a request often dies half way (a timeout, a reset, the server cutting the stream), and
 * the source just fails. Reads (GET and HEAD) are tried again twice, after a short wait, when that is what happened,
 * and once more when a server answers 502, 503 or 504. Anything else, Cloudflare and too-many-requests answers
 * included, goes through untouched.
 */
private class WeakNetworkRetryInterceptor : okhttp3.Interceptor {

	override fun intercept(chain: okhttp3.Interceptor.Chain): okhttp3.Response {
		val request = chain.request()
		if (request.method != "GET" && request.method != "HEAD") return chain.proceed(request)
		var attempt = 0
		while (true) {
			try {
				val response = chain.proceed(request)
				if (response.code in 502..504 && attempt < 1 && !chain.call().isCanceled()) {
					response.close()
					attempt++
					pause(attempt)
					continue
				}
				return response
			} catch (e: java.io.IOException) {
				// a timeout already cost its whole wait, so it is tried again once; a reset is cheap, so twice
				val limit = if (e is java.net.SocketTimeoutException) 1 else 2
				if (attempt >= limit || chain.call().isCanceled() || !isTransient(e)) throw e
				attempt++
				pause(attempt)
			}
		}
	}

	private fun isTransient(e: java.io.IOException) = e is java.net.SocketTimeoutException ||
		e is java.net.SocketException ||
		e is java.io.EOFException ||
		e is java.net.ProtocolException ||
		e.javaClass.simpleName == "StreamResetException" ||
		(e.message?.contains("unexpected end of stream", ignoreCase = true) == true)

	private fun pause(attempt: Int) {
		try {
			Thread.sleep(700L * attempt)
		} catch (_: InterruptedException) {
			Thread.currentThread().interrupt()
		}
	}
}
