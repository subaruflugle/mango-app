package org.koitharu.kotatsu.community

import android.Manifest
import android.app.PendingIntent
import android.content.Context
import android.content.pm.PackageManager
import androidx.core.app.NotificationChannelCompat
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import androidx.core.content.edit
import androidx.hilt.work.HiltWorker
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.NetworkType
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import dagger.assisted.Assisted
import dagger.assisted.AssistedInject
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.koitharu.kotatsu.R
import org.koitharu.kotatsu.account.MangoAccount
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import javax.inject.Singleton

/** Mango: tells the user when someone follows them or sends a private message. */
@Singleton
class MangoSocialNotifier @Inject constructor(
	@ApplicationContext private val context: Context,
	private val account: MangoAccount,
) {

	private val prefs = context.getSharedPreferences("mango_account", Context.MODE_PRIVATE)
	private val mutex = Mutex()


	suspend fun poll() = mutex.withLock {
		if (!account.isSignedIn) return@withLock
		val cursor = prefs.getLong(KEY_CURSOR, 0L)
		val list = runCatching { account.notifications(cursor) }.getOrNull() ?: return@withLock
		if (list.isEmpty()) {
			// first look found nothing: remember that, so the first real message is not taken for old news
			if (cursor == 0L) prefs.edit { putLong(KEY_CURSOR, 1L) }
			return@withLock
		}
		prefs.edit { putLong(KEY_CURSOR, list.maxOf { it.time }) }
		if (cursor == 0L) return@withLock // first run: old news is not news
		list.takeLast(6).forEach { show(it) }
	}

	fun schedule() {
		val request = PeriodicWorkRequestBuilder<Worker>(15, TimeUnit.MINUTES)
			.setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
			.build()
		WorkManager.getInstance(context).enqueueUniquePeriodicWork(WORK_TAG, ExistingPeriodicWorkPolicy.KEEP, request)
	}

	private fun show(n: MangoAccount.Notification) {
		if (ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) !=
			PackageManager.PERMISSION_GRANTED
		) return
		val manager = NotificationManagerCompat.from(context)
		manager.createNotificationChannel(
			NotificationChannelCompat.Builder(CHANNEL_ID, NotificationManagerCompat.IMPORTANCE_DEFAULT)
				.setName(context.getString(R.string.mango_social_channel))
				.setShowBadge(true)
				.build(),
		)
		val isDm = n.type == "dm"
		val title = if (isDm) {
			context.getString(R.string.mango_notify_dm, n.fromName)
		} else {
			context.getString(R.string.mango_notify_follow, n.fromName)
		}
		val intent = if (isDm) {
			DmChatActivity.intent(context, n.from, n.fromName)
		} else {
			ProfileActivity.intent(context, n.from)
		}.addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)
		val id = if (isDm) n.from.hashCode() else (n.from + "f").hashCode()
		val notification = NotificationCompat.Builder(context, CHANNEL_ID)
			.setSmallIcon(R.drawable.ic_stat_comment)
			.setContentTitle(title)
			.setContentText(n.text ?: context.getString(R.string.mango_notify_follow_text))
			.setStyle(NotificationCompat.BigTextStyle().bigText(n.text ?: context.getString(R.string.mango_notify_follow_text)))
			.setContentIntent(
				PendingIntent.getActivity(context, id, intent, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE),
			)
			.setAutoCancel(true)
			.build()
		runCatching { manager.notify(TAG, id, notification) }
	}

	@HiltWorker
	class Worker @AssistedInject constructor(
		@Assisted appContext: Context,
		@Assisted params: WorkerParameters,
		private val notifier: MangoSocialNotifier,
	) : CoroutineWorker(appContext, params) {

		override suspend fun doWork(): Result {
			notifier.poll()
			return Result.success()
		}
	}

	private companion object {
		const val TAG = "mango_social"
		const val WORK_TAG = "mango_social_poll"
		const val CHANNEL_ID = "mango_social"
		const val KEY_CURSOR = "notify_cursor"
	}
}
