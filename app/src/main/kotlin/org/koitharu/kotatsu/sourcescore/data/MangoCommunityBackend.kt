package org.koitharu.kotatsu.sourcescore.data

import kotlinx.serialization.encodeToString
import org.json.JSONObject
import org.koitharu.kotatsu.account.MangoAccount
import java.security.MessageDigest
import java.util.Locale
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Mango: ratings and comments live on the app's own server, under the user's account.
 *
 * A work is known by an id made from its title, so the same manga shares its ratings and comments
 * whichever source it was opened from.
 */
@Singleton
class MangoCommunityBackend @Inject constructor(
	private val account: dagger.Lazy<MangoAccount>,
) {

	private suspend fun call(method: String, path: String, body: JSONObject? = null): JSONObject = try {
		account.get().call(method, path, body)
	} catch (e: MangoAccount.UnauthorizedException) {
		throw CommunityApiException(401, ApiErrorDto(error = ApiErrorDto.UNAUTHORIZED))
	} catch (e: MangoAccount.ServerException) {
		val message = e.message.orEmpty()
		val code = when {
			message.startsWith("Too short") -> ApiErrorDto.TOO_SHORT
			message.startsWith("Slow down") -> ApiErrorDto.RATE_LIMITED
			message.startsWith("No such") -> ApiErrorDto.NOT_FOUND
			else -> "internal_error"
		}
		throw CommunityApiException(400, ApiErrorDto(error = code, min = 2, retryAfterSeconds = 2))
	}

	fun workIdOf(title: String): String {
		val normalized = title.lowercase(Locale.ROOT)
			.filter { it.isLetterOrDigit() }
			.ifEmpty { title.trim() }
		val digest = MessageDigest.getInstance("SHA-1").digest(normalized.toByteArray())
		return "w" + digest.take(8).joinToString("") { "%02x".format(it) }
	}

	/** Tells the server what this work is called, so it can be listed. Never fails the caller. */
	suspend fun announce(fingerprint: FingerprintDto): String {
		val id = workIdOf(fingerprint.title)
		runCatching {
			call(
				"POST", "/api/works/resolve",
				JSONObject().put("id", id).put("title", fingerprint.title).put("cover", fingerprint.coverUrl)
					.put("source", fingerprint.source).put("key", fingerprint.key),
			)
		}
		return id
	}

	private fun text(o: JSONObject) = o.toString()

	suspend fun rating(workId: String): RatingResponse =
		communityJson.decodeFromString(text(call("GET", "/api/works/$workId/rating")))

	suspend fun setRating(workId: String, value: Int): RatingResponse =
		communityJson.decodeFromString(text(call("PUT", "/api/works/$workId/rating", JSONObject().put("value", value))))

	suspend fun clearRating(workId: String): RatingResponse =
		communityJson.decodeFromString(text(call("DELETE", "/api/works/$workId/rating", JSONObject())))

	suspend fun comments(workId: String, chapterId: Long?, sort: String, limit: Int, offset: Int): CommentPageDto {
		val q = buildString {
			append("?sort=").append(sort).append("&limit=").append(limit).append("&offset=").append(offset)
			chapterId?.let { append("&chapter=").append(it) }
		}
		return communityJson.decodeFromString(text(call("GET", "/api/works/$workId/comments$q")))
	}

	suspend fun post(workId: String, body: String, parentId: String?, chapterId: Long?, spoiler: Boolean): CommentDto {
		val o = JSONObject().put("body", body).put("is_spoiler", spoiler).put("lang", Locale.getDefault().language)
		parentId?.let { o.put("parent_id", it) }
		chapterId?.let { o.put("chapter", it) }
		return communityJson.decodeFromString(text(call("POST", "/api/works/$workId/comments", o)))
	}

	suspend fun edit(commentId: String, body: String): CommentDto =
		communityJson.decodeFromString(text(call("PATCH", "/api/comments/$commentId", JSONObject().put("body", body))))

	suspend fun delete(commentId: String) {
		call("DELETE", "/api/comments/$commentId", JSONObject())
	}

	suspend fun vote(commentId: String, value: Int): CommentDto =
		communityJson.decodeFromString(text(call("PUT", "/api/comments/$commentId/vote", JSONObject().put("value", value))))

	/** The best rated works, for the "top rated" section. */
	suspend fun top(sort: String): List<TopWork> {
		val arr = call("GET", "/api/top?sort=$sort").optJSONArray("works") ?: return emptyList()
		return List(arr.length()) {
			val o = arr.getJSONObject(it)
			TopWork(
				workId = o.optString("work_id"),
				title = o.optString("title"),
				cover = o.optString("cover").takeIf { c -> c.isNotEmpty() && c != "null" },
				count = o.optInt("count"),
				average = o.optDouble("average"),
			)
		}
	}

	data class TopWork(val workId: String, val title: String, val cover: String?, val count: Int, val average: Double)
}
