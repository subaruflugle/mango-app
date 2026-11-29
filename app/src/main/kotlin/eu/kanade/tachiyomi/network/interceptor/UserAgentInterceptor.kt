// Adapted from https://github.com/mihonapp/mihon
// Copyright The Mihon Open Source Project, Apache License 2.0
package eu.kanade.tachiyomi.network.interceptor

import okhttp3.Interceptor
import okhttp3.Response

class UserAgentInterceptor(
	private val defaultUserAgentProvider: () -> String,
) : Interceptor {

	override fun intercept(chain: Interceptor.Chain): Response {
		val originalRequest = chain.request()
		return if (originalRequest.header("User-Agent").isNullOrEmpty()) {
			chain.proceed(
				originalRequest.newBuilder()
					.removeHeader("User-Agent")
					.addHeader("User-Agent", defaultUserAgentProvider())
					.build(),
			)
		} else {
			chain.proceed(originalRequest)
		}
	}
}
