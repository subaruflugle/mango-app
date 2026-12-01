package org.koitharu.kotatsu.account

import android.content.Context
import android.util.Base64
import androidx.core.content.edit
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import org.koitharu.kotatsu.BuildConfig
import org.koitharu.kotatsu.backups.data.BackupRepository
import org.koitharu.kotatsu.backups.domain.BackupSection
import org.koitharu.kotatsu.core.network.BaseHttpClient
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Mango: the user's account on the Mango server. Signing in brings back the saved progress (history, favourites,
 * bookmarks); it is saved again from time to time. The account also carries Pro, which the admin grants and which
 * removes the ads.
 */
@Singleton
class MangoAccount @Inject constructor(
	@ApplicationContext context: Context,
	@BaseHttpClient private val client: OkHttpClient,
	private val backupRepository: BackupRepository,
) {

	private val prefs = context.getSharedPreferences("mango_account", Context.MODE_PRIVATE)
	private val syncMutex = Mutex()

	data class User(
		val username: String,
		val isAdmin: Boolean,
		val isPro: Boolean,
		val proPlan: String?,
		val proUntil: Long?,
	)

	init {
		isProNow = user?.isPro == true && (user?.isAdmin == true || (user?.proUntil ?: 0L) > System.currentTimeMillis())
	}

	val isSignedIn: Boolean
		get() = !prefs.getString(KEY_TOKEN, null).isNullOrEmpty()

	val user: User?
		get() {
			val name = prefs.getString(KEY_USERNAME, null) ?: return null
			return User(
				username = name,
				isAdmin = prefs.getBoolean(KEY_ADMIN, false),
				isPro = prefs.getBoolean(KEY_PRO, false),
				proPlan = prefs.getString(KEY_PLAN, null),
				proUntil = prefs.getLong(KEY_UNTIL, 0L).takeIf { it > 0 },
			)
		}

	suspend fun signIn(username: String, password: String) = authenticate("login", username, password)

	suspend fun register(username: String, password: String) = authenticate("register", username, password)

	private suspend fun authenticate(path: String, username: String, password: String) {
		val body = JSONObject().put("username", username.trim()).put("password", password)
		val json = call("POST", "/api/$path", body, auth = false)
		prefs.edit { putString(KEY_TOKEN, json.getString("token")) }
		saveUser(json.getJSONObject("user"))
		prefs.edit { putLong(KEY_LAST_UPLOAD, 0L) }
	}

	/** Reads Pro and the rest again from the server; quietly keeps what is known when offline. */
	suspend fun refresh() {
		if (!isSignedIn) return
		try {
			saveUser(call("GET", "/api/me").getJSONObject("user"))
		} catch (e: UnauthorizedException) {
			clear()
		} catch (_: IOException) {
		}
	}

	suspend fun signOut() {
		runCatching { uploadProgress(force = true) }
		runCatching { call("POST", "/api/logout", JSONObject()) }
		clear()
	}

	/** Brings back what was saved on the server, if anything. */
	suspend fun restoreProgress(): Boolean = syncMutex.withLock {
		val json = call("GET", "/api/progress")
		val data = json.optString("data").takeIf { json.has("data") && !json.isNull("data") && it.isNotEmpty() }
			?: return false
		val bytes = Base64.decode(data, Base64.NO_WRAP)
		withContext(Dispatchers.IO) {
			ZipInputStream(ByteArrayInputStream(bytes)).use {
				backupRepository.restoreBackup(it, RESTORED, null)
			}
		}
		true
	}

	/** Saves the progress to the server, at most every few minutes unless [force]. */
	suspend fun uploadProgress(force: Boolean = false) = syncMutex.withLock {
		if (!isSignedIn) return@withLock
		val last = prefs.getLong(KEY_LAST_UPLOAD, 0L)
		if (!force && System.currentTimeMillis() - last < UPLOAD_INTERVAL) return@withLock
		val bytes = withContext(Dispatchers.IO) {
			val out = ByteArrayOutputStream()
			ZipOutputStream(out).use { backupRepository.createBackup(it, null) }
			out.toByteArray()
		}
		call("PUT", "/api/progress", JSONObject().put("data", Base64.encodeToString(bytes, Base64.NO_WRAP)))
		prefs.edit { putLong(KEY_LAST_UPLOAD, System.currentTimeMillis()) }
	}

	// --- community groups and the assistant ---

	data class Group(
		val id: String,
		val name: String,
		val description: String,
		val ownerName: String,
		val count: Int,
		val last: Long,
		val isMine: Boolean,
	)

	data class GroupList(val groups: List<Group>, val canCreate: Boolean, val limit: Int, val owned: Int)

	data class Message(val seq: Long, val name: String, val badge: String?, val text: String, val time: Long, val isMine: Boolean)

	private fun parseGroup(o: JSONObject) = Group(
		id = o.getString("id"),
		name = o.optString("name"),
		description = o.optString("description"),
		ownerName = o.optString("ownerName"),
		count = o.optInt("count"),
		last = o.optLong("last"),
		isMine = o.optBoolean("mine"),
	)

	suspend fun groups(): GroupList {
		val json = call("GET", "/api/groups")
		val arr = json.optJSONArray("groups") ?: org.json.JSONArray()
		return GroupList(
			groups = List(arr.length()) { parseGroup(arr.getJSONObject(it)) },
			canCreate = json.optBoolean("canCreate"),
			limit = json.optInt("limit", 1),
			owned = json.optInt("owned"),
		)
	}

	suspend fun createGroup(name: String, description: String): Group =
		parseGroup(call("POST", "/api/groups", JSONObject().put("name", name).put("description", description)).getJSONObject("group"))

	suspend fun deleteGroup(id: String) {
		call("DELETE", "/api/groups/$id")
	}

	suspend fun messages(groupId: String, after: Long?): List<Message> {
		val q = if (after != null) "?after=$after" else ""
		val arr = call("GET", "/api/groups/$groupId/messages$q").optJSONArray("messages") ?: return emptyList()
		val me = prefs.getString(KEY_USERNAME, null)?.lowercase()
		return List(arr.length()) {
			val o = arr.getJSONObject(it)
			Message(
				seq = o.getLong("seq"),
				name = o.optString("name"),
				badge = o.optString("badge").takeIf { b -> !o.isNull("badge") && b.isNotEmpty() },
				text = o.optString("text"),
				time = o.optLong("t"),
				isMine = o.optString("u") == me,
			)
		}
	}

	suspend fun sendMessage(groupId: String, text: String) {
		call("POST", "/api/groups/$groupId/messages", JSONObject().put("text", text))
	}

	suspend fun deleteMessage(groupId: String, seq: Long) {
		call("DELETE", "/api/groups/$groupId/messages/$seq")
	}

	/** [history] is pairs of (fromUser, text), oldest first; returns the assistant's answer. */
	suspend fun askAssistant(history: List<Pair<Boolean, String>>): String {
		val arr = org.json.JSONArray()
		history.forEach { (fromUser, text) ->
			arr.put(JSONObject().put("role", if (fromUser) "user" else "model").put("text", text))
		}
		return call("POST", "/api/ai", JSONObject().put("messages", arr)).getString("text")
	}

	// --- comment colours ---

	/** Ties the name shown under this user's comments to the account, so it can be coloured by plan. */
	suspend fun claimBadge(display: String) {
		if (!isSignedIn || display.isBlank() || prefs.getString(KEY_BADGE, null) == display) return
		val ok = call("POST", "/api/badge", JSONObject().put("display", display)).optBoolean("ok")
		if (ok) prefs.edit { putString(KEY_BADGE, display) }
	}

	/** Comment author name to "admin", "yearly" or "monthly"; names without one are left out. */
	suspend fun fetchBadges(names: Collection<String>): Map<String, String> {
		val list = names.filter { it.isNotBlank() }.distinct().take(100)
		if (list.isEmpty()) return emptyMap()
		val json = call("POST", "/api/badges", JSONObject().put("names", org.json.JSONArray(list)), auth = false)
		val obj = json.optJSONObject("badges") ?: return emptyMap()
		val result = HashMap<String, String>(obj.length())
		obj.keys().forEach { result[it] = obj.getString(it) }
		badgeCache.putAll(result)
		return result
	}

	// --- admin ---

	suspend fun findUsers(query: String): List<User> {
		val json = call("GET", "/api/admin/users?q=" + java.net.URLEncoder.encode(query.trim(), "UTF-8"))
		val arr = json.getJSONArray("users")
		return List(arr.length()) { parseUser(arr.getJSONObject(it)) }
	}

	/** [plan]: monthly, yearly or none. */
	suspend fun grantPro(username: String, plan: String): User =
		parseUser(call("POST", "/api/admin/pro", JSONObject().put("username", username).put("plan", plan)).getJSONObject("user"))

	// --- plumbing ---

	internal suspend fun call(method: String, path: String, body: JSONObject? = null, auth: Boolean = true): JSONObject =
		withContext(Dispatchers.IO) {
			val base = BuildConfig.MANGO_SERVER_URL.trimEnd('/')
			if (base.isEmpty()) throw IOException("Server not set up")
			val builder = Request.Builder().url(base + path)
			if (auth) builder.header("Authorization", "Bearer " + prefs.getString(KEY_TOKEN, "").orEmpty())
			val requestBody = body?.toString()?.toRequestBody("application/json; charset=utf-8".toMediaType())
			builder.method(method, if (method == "GET") null else requestBody)
			client.newCall(builder.build()).execute().use { response ->
				val text = response.body.string()
				val json = runCatching { JSONObject(text) }.getOrNull() ?: JSONObject()
				if (response.code == 401 && auth) throw UnauthorizedException(json.optString("error"))
				if (!response.isSuccessful) {
					throw ServerException(json.optString("error").ifEmpty { "HTTP ${response.code}" })
				}
				json
			}
		}

	private fun saveUser(json: JSONObject) {
		val u = parseUser(json)
		prefs.edit {
			putString(KEY_USERNAME, u.username)
			putBoolean(KEY_ADMIN, u.isAdmin)
			putBoolean(KEY_PRO, u.isPro)
			putString(KEY_PLAN, u.proPlan)
			putLong(KEY_UNTIL, u.proUntil ?: 0L)
		}
		isProNow = u.isPro
	}

	private fun parseUser(json: JSONObject) = User(
		username = json.optString("username"),
		isAdmin = json.optBoolean("isAdmin"),
		isPro = json.optBoolean("pro"),
		proPlan = json.optString("proPlan").takeIf { !json.isNull("proPlan") && it.isNotEmpty() },
		proUntil = json.optLong("proUntil").takeIf { !json.isNull("proUntil") && it > 0 },
	)

	private fun clear() {
		prefs.edit { clear() }
		isProNow = false
	}

	class ServerException(message: String) : IOException(message)

	class UnauthorizedException(message: String) : IOException(message)

	companion object {

		/** Comment colours already known, by author name. */
		val badgeCache = java.util.concurrent.ConcurrentHashMap<String, String>()

		/** The account's username without needing an instance; the community name follows it. */
		fun username(context: Context): String? =
			context.getSharedPreferences("mango_account", Context.MODE_PRIVATE).getString(KEY_USERNAME, null)

		/** Pro right now: no ads anywhere. */
		@Volatile
		var isProNow: Boolean = false
			private set

		private val RESTORED = setOf(
			BackupSection.HISTORY,
			BackupSection.CATEGORIES,
			BackupSection.FAVOURITES,
			BackupSection.BOOKMARKS,
		)
		private const val UPLOAD_INTERVAL = 10 * 60 * 1000L
		private const val KEY_TOKEN = "token"
		private const val KEY_USERNAME = "username"
		private const val KEY_ADMIN = "admin"
		private const val KEY_PRO = "pro"
		private const val KEY_PLAN = "plan"
		private const val KEY_UNTIL = "until"
		private const val KEY_LAST_UPLOAD = "last_upload"
		private const val KEY_BADGE = "badge"
	}
}
