// Adapted from https://github.com/mihonapp/mihon
// Copyright The Mihon Open Source Project, Apache License 2.0
package eu.kanade.tachiyomi.network.interceptor

import android.annotation.SuppressLint
import android.content.Context
import android.os.Handler
import android.os.Looper
import android.webkit.JavascriptInterface
import android.webkit.RenderProcessGoneDetail
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import eu.kanade.tachiyomi.network.AndroidCookieJar
import okhttp3.HttpUrl
import okhttp3.Interceptor
import okhttp3.Request
import okhttp3.Response
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import org.koitharu.kotatsu.core.network.CloudFlareInterceptor as MangoCloudFlareInterceptor

/**
 * What extensions look for in their client (by this class name).
 *
 * Like Mihon's: a response flagged `cf-mitigated: challenge` is solved in a hidden WebView and the request is
 * repeated, with no screen shown. When the challenge needs a person (or cannot be solved), it falls back to
 * Mango's own check, which opens the usual "solve captcha" screen.
 */
class CloudflareInterceptor(
	private val context: Context,
	private val cookies: AndroidCookieJar,
	private val defaultUserAgent: () -> String,
) : Interceptor {

	private val delegate = MangoCloudFlareInterceptor()
	private val main = Handler(Looper.getMainLooper())
	private val locks = ConcurrentHashMap<String, Any>()

	private val listenerScript = """
		addEventListener("message", function(e) {
			var d = e.data;
			if (d && d.source === "cloudflare-challenge") { mihon.postMessage(d.event); }
		});
	""".trimIndent()

	private fun isChallenge(response: Response): Boolean =
		response.header("cf-mitigated") == "challenge" && response.header("Server") in SERVER_CHECK

	override fun intercept(chain: Interceptor.Chain): Response {
		val request = chain.request()
		val lock = locks.computeIfAbsent(request.url.host) { Any() }
		val before = clearance(request.url)
		val response = chain.proceed(request)
		if (!isChallenge(response)) {
			return passToMango(response, chain, request)
		}
		response.close()
		synchronized(lock) {
			// another request may have solved it while this one waited
			val now = clearance(request.url)
			// Mango: no automatic solving in a hidden WebView: it kept lists loading for a long time. Only a clearance
			// that is already there (from the captcha screen) is used.
			val solved = !now.isNullOrBlank() && now != before
			if (solved) {
				val retry = chain.proceed(request)
				if (!isChallenge(retry)) return retry
				retry.close()
			}
		}
		// needs a person: Mango's captcha screen
		return delegate.intercept(chain)
	}

	private fun passToMango(response: Response, chain: Interceptor.Chain, request: Request): Response {
		val protectedPage = org.koitharu.kotatsu.parsers.network.CloudFlareHelper.checkResponseForProtection(response)
		if (protectedPage == org.koitharu.kotatsu.parsers.network.CloudFlareHelper.PROTECTION_NOT_DETECTED) return response
		response.close()
		return delegate.intercept(chain)
	}

	private fun clearance(url: HttpUrl): String? = cookies.get(url).firstOrNull { it.name == "cf_clearance" }?.value

	@SuppressLint("SetJavaScriptEnabled")
	private fun solve(request: Request, oldClearance: String?): Boolean {
		val latch = CountDownLatch(1)
		var webView: WebView? = null
		val st = object {
			@Volatile var challengeFound = false
			@Volatile var bypassed = false
			@Volatile var failed = false
			@Volatile var gone = false
		}
		val challengeUrl = if (request.method == "GET") {
			request.url.toString()
		} else {
			request.url.newBuilder().encodedPath("/").query(null).fragment(null).build().toString()
		}
		val headers = HashMap<String, String>().also { map ->
			request.headers.names().forEach { n ->
				if (!n.equals("user-agent", true) && !n.equals("cookie", true)) request.header(n)?.let { map[n] = it }
			}
		}
		cookies.remove(request.url, listOf("cf_clearance"), 0)
		main.post {
			try {
				val view = WebView(context).also { webView = it }
				view.settings.apply {
					javaScriptEnabled = true
					domStorageEnabled = true
					databaseEnabled = true
					useWideViewPort = true
					loadWithOverviewMode = true
					cacheMode = WebSettings.LOAD_DEFAULT
					userAgentString = request.header("User-Agent")?.takeIf { it.isNotBlank() } ?: defaultUserAgent()
				}
				view.addJavascriptInterface(
					object {
						@Suppress("unused")
						@JavascriptInterface
						fun postMessage(event: String) {
							when (event) {
								"interactiveBegin" -> latch.countDown()
								"fail" -> { st.failed = true; latch.countDown() }
							}
						}
					},
					"mihon",
				)
				view.webViewClient = object : WebViewClient() {
					override fun onPageFinished(v: WebView, url: String) {
						val now = clearance(request.url)
						if (!st.failed && !now.isNullOrBlank() && now != oldClearance) {
							st.bypassed = true
							latch.countDown()
						}
						if (url == challengeUrl) {
							if (!st.challengeFound) latch.countDown() else v.evaluateJavascript(listenerScript, null)
						}
					}

					override fun onReceivedHttpError(v: WebView?, r: WebResourceRequest?, e: WebResourceResponse?) {
						if (r?.isForMainFrame == true) {
							if (e?.responseHeaders?.get("cf-mitigated") == "challenge") st.challengeFound = true else latch.countDown()
						}
					}

					override fun onRenderProcessGone(v: WebView, detail: RenderProcessGoneDetail): Boolean {
						st.gone = true
						latch.countDown()
						return true
					}
				}
				view.loadUrl(challengeUrl, headers)
			} catch (e: Throwable) {
				latch.countDown()
			}
		}
		try {
			latch.await(30, TimeUnit.SECONDS)
		} catch (e: InterruptedException) {
			throw IOException(e)
		}
		main.post {
			webView?.run {
				if (!st.gone) {
					runCatching { removeJavascriptInterface("mihon") }
					runCatching { stopLoading() }
				}
				runCatching { destroy() }
			}
		}
		if (!st.bypassed) cookies.remove(request.url, listOf("cf_clearance"), 0)
		return st.bypassed
	}

	private companion object {
		val SERVER_CHECK = arrayOf("cloudflare-nginx", "cloudflare")
	}
}
