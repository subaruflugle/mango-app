package eu.kanade.tachiyomi.network.interceptor

import okhttp3.Interceptor
import okhttp3.Response
import org.koitharu.kotatsu.core.network.CloudFlareInterceptor as MangoCloudFlareInterceptor

/**
 * Mango: the Cloudflare check extensions look for in their client (by this class name). It hands the work to
 * Mango's own check, so a challenge opens Mango's usual "solve captcha" screen and the cookies it gets are
 * shared with the extension.
 */
class CloudflareInterceptor : Interceptor {

	private val delegate = MangoCloudFlareInterceptor()

	override fun intercept(chain: Interceptor.Chain): Response = delegate.intercept(chain)
}
