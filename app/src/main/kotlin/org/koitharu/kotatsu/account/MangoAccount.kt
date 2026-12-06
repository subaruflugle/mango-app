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
	private val mangaDatabase: org.koitharu.kotatsu.core.db.MangaDatabase,
) {

	private val prefs = context.getSharedPreferences("mango_account", Context.MODE_PRIVATE)

	/** Whose reading data is on this phone; kept apart so signing out does not forget it. */
	private val ownerPrefs = context.getSharedPreferences("mango_data_owner", Context.MODE_PRIVATE)
	private val syncMutex = Mutex()

	data class User(
		val username: String,
		val isAdmin: Boolean,
		val isPro: Boolean,
		val proPlan: String?,
		val proUntil: Long?,
		val isOauth: Boolean = false,
	)

	init {
		// data already on the phone belongs to whoever is signed in now
		if (ownerPrefs.getString(KEY_OWNER, null) == null) {
			prefs.getString(KEY_USERNAME, null)?.let { ownerPrefs.edit { putString(KEY_OWNER, it.lowercase()) } }
		}
		isAdminNow = user?.isAdmin == true
		ownerNow = user?.username?.lowercase().orEmpty()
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
				isOauth = prefs.getBoolean(KEY_OAUTH, false),
			)
		}

	suspend fun signIn(username: String, password: String) = authenticate("login", username, password)

	suspend fun register(username: String, password: String) = authenticate("register", username, password)

	/** Finishes a sign-in made in the browser (Google or Discord): trades the one-time code for a session. */
	suspend fun signInWithCode(code: String, verifier: String) =
		finishSignIn(call("POST", "/api/oauth/exchange", JSONObject().put("code", code).put("verifier", verifier), auth = false))

	private suspend fun authenticate(path: String, username: String, password: String) {
		val body = JSONObject().put("username", username.trim()).put("password", password)
		finishSignIn(call("POST", "/api/$path", body, auth = false))
	}

	private fun finishSignIn(json: JSONObject) {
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

	/** Changes the username; the session stays valid because the server moves everything over. */
	suspend fun renameAccount(username: String) {
		saveUser(call("POST", "/api/account/rename", JSONObject().put("username", username.trim())).getJSONObject("user"))
	}

	/** Deletes this account for good. Accounts made with Google or Discord confirm instead of giving a password. */
	suspend fun deleteAccount(password: String?, confirm: Boolean) {
		val body = JSONObject()
		if (confirm) body.put("confirm", "DELETE") else body.put("password", password.orEmpty())
		call("POST", "/api/account/delete", body)
		// the next account to sign in here must not inherit this one's data
		ownerPrefs.edit { putString(KEY_OWNER, "") }
		clear()
	}

	/** Admin only: removes somebody else's account. */
	suspend fun adminDeleteUser(username: String) {
		call("POST", "/api/admin/delete", JSONObject().put("username", username))
	}

	/** Throws away what this account saved on the server and on the phone, so it starts again from nothing. */
	suspend fun resetSavedData() {
		call("DELETE", "/api/progress")
		wipeLocalData()
	}

	suspend fun signOut() {
		// once everything is safely on the server, nothing of this account stays on the phone for the next one
		val saved = runCatching { uploadProgress(force = true) }.isSuccess
		runCatching { call("POST", "/api/logout", JSONObject()) }
		if (saved) {
			runCatching { wipeLocalData() }
			ownerPrefs.edit { remove(KEY_OWNER) }
		}
		clear()
	}

	/** Brings back what was saved on the server, if anything. */
	suspend fun restoreProgress(): Boolean = syncMutex.withLock {
		handOverLocalData()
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

	/**
	 * History, library and bookmarks belong to the account that made them. When somebody else signs in on this
	 * phone they start clean (their own data then comes back from the server) instead of inheriting, and
	 * uploading, the previous account's. The very first sign-in keeps what the phone already has.
	 */
	private suspend fun handOverLocalData() {
		val me = prefs.getString(KEY_USERNAME, null)?.lowercase() ?: return
		val owner = ownerPrefs.getString(KEY_OWNER, null)
		if (owner != null && owner != me) {
			wipeLocalData()
		}
		ownerPrefs.edit { putString(KEY_OWNER, me) }
	}

	/** Empties what belongs to an account on this phone: history, library, bookmarks and the chosen sources. */
	private suspend fun wipeLocalData() = withContext(Dispatchers.IO) {
		val db = mangaDatabase.openHelper.writableDatabase
		db.beginTransaction()
		try {
			for (table in arrayOf("history", "favourites", "favourite_categories", "bookmarks")) {
				db.execSQL("DELETE FROM $table")
			}
			db.execSQL("UPDATE sources SET enabled = 0, pinned = 0, used_at = 0")
			db.setTransactionSuccessful()
		} finally {
			db.endTransaction()
		}
		mangaDatabase.invalidationTracker.refreshVersionsAsync()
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

	data class Message(
		val seq: Long,
		val name: String,
		val badge: String?,
		val text: String,
		val time: Long,
		val isMine: Boolean,
		val username: String = "",
		val avatarV: Long = 0,
	)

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
				username = o.optString("u"),
				avatarV = o.optLong("av"),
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
		return call("POST", "/api/ai", JSONObject().put("messages", arr), slow = true).getString("text")
	}

	// --- profiles, following, private messages, notifications ---

	data class Stats(val manga: Int, val chapters: Int, val favourites: Int, val recent: List<String>)

	data class Profile(
		val username: String,
		val display: String?,
		val bio: String?,
		val badge: String?,
		val followers: Int,
		val following: Int,
		val isFollowing: Boolean,
		val isMe: Boolean,
		val stats: Stats?,
		val created: Long,
		val avatarV: Long = 0,
		val coverV: Long = 0,
	) {
		val avatarUrl: String? get() = imageUrl("avatar", avatarV)
		val coverUrl: String? get() = imageUrl("cover", coverV)

		private fun imageUrl(kind: String, version: Long): String? =
			if (version <= 0) null else "${BuildConfig.MANGO_SERVER_URL.trimEnd('/')}/api/img/$kind/$username?v=$version"

		val shownName: String get() = display?.takeIf { it.isNotBlank() } ?: username
	}

	data class Conversation(
		val username: String,
		val display: String?,
		val badge: String?,
		val last: Long,
		val lastText: String,
		val unread: Int,
	) {
		val shownName: String get() = display?.takeIf { it.isNotBlank() } ?: username
	}

	data class DirectMessage(val seq: Long, val from: String, val text: String, val time: Long, val avatarV: Long = 0)

	data class Notification(val type: String, val from: String, val fromName: String, val text: String?, val time: Long)

	private fun JSONObject.str(key: String): String? = optString(key).takeIf { !isNull(key) && it.isNotEmpty() }

	private fun parseProfile(o: JSONObject): Profile {
		val st = o.optJSONObject("stats")
		val recent = st?.optJSONArray("recent")
		return Profile(
			username = o.optString("username"),
			display = o.str("display"),
			bio = o.str("bio"),
			badge = o.str("badge"),
			followers = o.optInt("followers"),
			following = o.optInt("following"),
			isFollowing = o.optBoolean("isFollowing"),
			isMe = o.optBoolean("isMe"),
			stats = st?.let {
				Stats(
					manga = it.optInt("manga"),
					chapters = it.optInt("chapters"),
					favourites = it.optInt("favourites"),
					recent = List(recent?.length() ?: 0) { i -> recent!!.optString(i) },
				)
			},
			created = o.optLong("created"),
			avatarV = o.optLong("avatarV"),
			coverV = o.optLong("coverV"),
		)
	}

	/** Sets the profile picture or the cover ([kind] is "avatar" or "cover"). [jpeg] is a small JPEG. */
	suspend fun uploadImage(kind: String, jpeg: ByteArray): Profile = parseProfile(
		withContext(Dispatchers.IO) {
			val base = BuildConfig.MANGO_SERVER_URL.trimEnd('/')
			val request = Request.Builder().url("$base/api/profile/image/$kind").header("X-Koma", "1")
				.header("Authorization", "Bearer " + prefs.getString(KEY_TOKEN, "").orEmpty())
				.put(jpeg.toRequestBody("image/jpeg".toMediaType())).build()
			client.newCall(request).execute().use { response ->
				val json = runCatching { JSONObject(response.body.string()) }.getOrNull() ?: JSONObject()
				if (!response.isSuccessful) throw ServerException(json.optString("error").ifEmpty { "HTTP ${response.code}" })
				json
			}
		}.getJSONObject("profile"),
	)

	suspend fun deleteImage(kind: String): Profile =
		parseProfile(call("DELETE", "/api/profile/image/$kind").getJSONObject("profile"))

	private fun enc(s: String) = java.net.URLEncoder.encode(s, "UTF-8")

	suspend fun profile(username: String): Profile =
		parseProfile(call("GET", "/api/users/" + enc(username.lowercase())).getJSONObject("profile"))

	suspend fun editProfile(display: String, bio: String): Profile {
		val p = parseProfile(
			call("POST", "/api/profile", JSONObject().put("display", display).put("bio", bio)).getJSONObject("profile"),
		)
		prefs.edit { putString(KEY_DISPLAY, p.display) }
		return p
	}

	/** The name shown on this account: the display name from settings, or else the username. */
	val displayName: String?
		get() = prefs.getString(KEY_DISPLAY, null)?.takeIf { it.isNotBlank() } ?: prefs.getString(KEY_USERNAME, null)

	suspend fun follow(username: String, on: Boolean): Profile = parseProfile(
		call(if (on) "POST" else "DELETE", "/api/users/" + enc(username.lowercase()) + "/follow", JSONObject())
			.getJSONObject("profile"),
	)

	/** The account behind a comment author name, if that name is tied to one. */
	suspend fun whois(display: String): String? =
		call("GET", "/api/whois?display=" + enc(display)).str("username")

	suspend fun conversations(): List<Conversation> {
		val arr = call("GET", "/api/dm").optJSONArray("conversations") ?: return emptyList()
		return List(arr.length()) {
			val o = arr.getJSONObject(it)
			Conversation(
				username = o.optString("username"),
				display = o.str("display"),
				badge = o.str("badge"),
				last = o.optLong("last"),
				lastText = o.optString("lastText"),
				unread = o.optInt("unread"),
			)
		}
	}

	suspend fun dmMessages(username: String, after: Long?): Pair<List<DirectMessage>, Conversation?> {
		val q = if (after != null) "?after=$after" else ""
		val json = call("GET", "/api/dm/" + enc(username.lowercase()) + q)
		val arr = json.optJSONArray("messages")
		val list = List(arr?.length() ?: 0) {
			val o = arr!!.getJSONObject(it)
			DirectMessage(o.getLong("seq"), o.optString("u"), o.optString("text"), o.optLong("t"), o.optLong("av"))
		}
		val u = json.optJSONObject("user")?.let {
			Conversation(it.optString("username"), it.str("display"), it.str("badge"), 0, "", 0)
		}
		return list to u
	}

	suspend fun dmSend(username: String, text: String) {
		call("POST", "/api/dm/" + enc(username.lowercase()), JSONObject().put("text", text))
	}

	suspend fun notifications(after: Long): List<Notification> {
		val arr = call("GET", "/api/notifications?after=$after").optJSONArray("notifications") ?: return emptyList()
		return List(arr.length()) {
			val o = arr.getJSONObject(it)
			Notification(o.optString("type"), o.optString("from"), o.optString("fromName"), o.str("text"), o.optLong("t"))
		}
	}

	suspend fun uploadStats(manga: Int, chapters: Int, favourites: Int, recent: List<String>) {
		if (!isSignedIn) return
		call(
			"PUT", "/api/stats",
			JSONObject().put("manga", manga).put("chapters", chapters).put("favourites", favourites)
				.put("recent", org.json.JSONArray(recent)),
		)
	}

	/** Puts the reading progress on the profile, at most every few minutes. */
	suspend fun uploadMyStats() {
		if (!isSignedIn) return
		val last = prefs.getLong(KEY_LAST_STATS, 0L)
		if (System.currentTimeMillis() - last < UPLOAD_INTERVAL) return
		val stats = withContext(Dispatchers.IO) {
			val db = mangaDatabase.openHelper.readableDatabase
			fun count(sql: String): Int = runCatching {
				db.query(sql).use { c -> if (c.moveToFirst()) c.getInt(0) else 0 }
			}.getOrDefault(0)
			val recent = runCatching {
				db.query(
					"SELECT m.title FROM history h JOIN manga m ON m.manga_id = h.manga_id " +
						"WHERE h.deleted_at = 0 ORDER BY h.updated_at DESC LIMIT 8",
				).use { c ->
					val list = ArrayList<String>()
					while (c.moveToNext()) list.add(c.getString(0))
					list
				}
			}.getOrDefault(emptyList())
			Stats(
				manga = count("SELECT COUNT(*) FROM history WHERE deleted_at = 0"),
				chapters = count("SELECT IFNULL(SUM(CAST(percent * chapters AS INTEGER)), 0) FROM history WHERE deleted_at = 0"),
				favourites = count("SELECT COUNT(DISTINCT manga_id) FROM favourites WHERE deleted_at = 0"),
				recent = recent,
			)
		}
		uploadStats(stats.manga, stats.chapters, stats.favourites, stats.recent)
		prefs.edit { putLong(KEY_LAST_STATS, System.currentTimeMillis()) }
	}

	/** Whether the app is closed for an update, and the message to show; null when the server cannot be reached. */
	suspend fun maintenance(): Pair<Boolean, String?>? = runCatching {
		val json = call("GET", "/api/status", auth = false)
		json.optBoolean("maintenance") to json.str("message")
	}.getOrNull()

	suspend fun setMaintenance(on: Boolean, message: String) {
		call("POST", "/api/admin/maintenance", JSONObject().put("on", on).put("message", message))
	}

	val username: String?
		get() = prefs.getString(KEY_USERNAME, null)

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

	class Quota(val limit: Int?, val used: Int, val granted: Int)

	/** The day's download count kept on the server; [use] chapters are taken from it (the answer says how many fit). */
	suspend fun downloadQuota(use: Int = 0): Quota {
		val json = if (use > 0) call("POST", "/api/quota", JSONObject().put("use", use)) else call("GET", "/api/quota")
		return Quota(
			limit = json.optInt("limit").takeIf { !json.isNull("limit") && it > 0 },
			used = json.optInt("used"),
			granted = json.optInt("granted"),
		)
	}

	/** [plan]: monthly, yearly or none. */
	suspend fun grantPro(username: String, plan: String): User =
		parseUser(call("POST", "/api/admin/pro", JSONObject().put("username", username).put("plan", plan)).getJSONObject("user"))

	// --- plumbing ---

	internal suspend fun call(
		method: String,
		path: String,
		body: JSONObject? = null,
		auth: Boolean = true,
		slow: Boolean = false,
	): JSONObject =
		withContext(Dispatchers.IO) {
			val base = BuildConfig.MANGO_SERVER_URL.trimEnd('/')
			if (base.isEmpty()) throw IOException("Server not set up")
			val builder = Request.Builder().url(base + path).header("X-Koma", "1")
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
			putBoolean(KEY_OAUTH, u.isOauth)
			putLong(KEY_UNTIL, u.proUntil ?: 0L)
			putString(KEY_DISPLAY, json.optString("display").takeIf { !json.isNull("display") && it.isNotEmpty() })
		}
		isProNow = u.isPro
		isAdminNow = u.isAdmin
		ownerNow = u.username.lowercase()
	}

	private fun parseUser(json: JSONObject) = User(
		username = json.optString("username"),
		isAdmin = json.optBoolean("isAdmin"),
		isPro = json.optBoolean("pro"),
		proPlan = json.optString("proPlan").takeIf { !json.isNull("proPlan") && it.isNotEmpty() },
		proUntil = json.optLong("proUntil").takeIf { !json.isNull("proUntil") && it > 0 },
		isOauth = json.optBoolean("oauth"),
	)

	private fun clear() {
		prefs.edit { clear() }
		isProNow = false
		isAdminNow = false
		ownerNow = ""
	}

	class ServerException(message: String) : IOException(message)

	class UnauthorizedException(message: String) : IOException(message)

	companion object {
		/** The address of somebody's profile picture; null when they have none. */
		fun avatarUrl(username: String, version: Long): String? =
			if (version <= 0 || username.isBlank()) null
			else "${BuildConfig.MANGO_SERVER_URL.trimEnd('/')}/api/img/avatar/$username?v=$version"


		/** Comment colours already known, by author name. */
		val badgeCache = java.util.concurrent.ConcurrentHashMap<String, String>()

		/** The account's username without needing an instance; the community name follows it. */
		fun username(context: Context): String? =
			context.getSharedPreferences("mango_account", Context.MODE_PRIVATE).getString(KEY_USERNAME, null)

		/** Who is signed in, lowercased; empty when nobody is. Downloads are shown only to the account that made them. */
		@Volatile
		var ownerNow: String = ""
			private set

		/** The admin is signed in: adult sources are theirs to switch on, nobody else's. */
		@Volatile
		var isAdminNow: Boolean = false
			private set

		/** Pro right now: no ads anywhere. */
		@Volatile
		var isProNow: Boolean = false
			private set

		private val RESTORED = setOf(
			BackupSection.HISTORY,
			BackupSection.CATEGORIES,
			BackupSection.FAVOURITES,
			BackupSection.BOOKMARKS,
			BackupSection.SOURCES,
		)
		private const val UPLOAD_INTERVAL = 10 * 60 * 1000L
		private const val KEY_TOKEN = "token"
		private const val KEY_USERNAME = "username"
		private const val KEY_ADMIN = "admin"
		private const val KEY_PRO = "pro"
		private const val KEY_PLAN = "plan"
		private const val KEY_OAUTH = "oauth"
		private const val KEY_OWNER = "owner"
		private const val KEY_UNTIL = "until"
		private const val KEY_LAST_UPLOAD = "last_upload"
		private const val KEY_BADGE = "badge"
		private const val KEY_DISPLAY = "display"
		private const val KEY_LAST_STATS = "last_stats"
	}
}
