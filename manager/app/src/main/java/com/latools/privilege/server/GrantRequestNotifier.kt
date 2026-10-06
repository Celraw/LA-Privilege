package com.latools.privilege.server

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.os.Build
import androidx.core.app.NotificationCompat
import com.latools.privilege.R
import com.latools.privilege.grant.PendingGrantRequests
import com.latools.privilege.ui.grantrequest.GrantRequestActivity

/**
 * Raises the authorization prompt while the hub is in the background.
 *
 * A background app is not allowed to start activities: modern Android drops the
 * call outright and OEM builds such as MIUI enforce that even harder, so
 * prompting with `startActivity` alone leaves the request queued and invisible.
 * A full-screen intent notification is the supported way to surface UI from the
 * background - the same mechanism alarms and incoming calls use, which is also
 * why restrictive OEM builds let it through.
 */
internal object GrantRequestNotifier {

    private const val CHANNEL_ID = "grant_requests"
    private const val NOTIFICATION_ID = 0x9A1

    /**
     * Raise the prompt. Safe to call while we are already visible: the system
     * then keeps the notification instead of launching the activity, so the
     * user is never interrupted twice.
     */
    fun notify(context: Context, label: String) {
        val manager = context.getSystemService(NotificationManager::class.java) ?: return
        ensureChannel(context, manager)

        val pending = pendingIntent(context)
        val builder = NotificationCompat.Builder(context, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_launcher_monochrome)
            .setContentTitle(context.getString(R.string.grant_request_title))
            .setContentText(context.getString(R.string.grant_request_notification, label))
            .setPriority(NotificationCompat.PRIORITY_MAX)
            .setCategory(NotificationCompat.CATEGORY_CALL)
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
            .setAutoCancel(true)
            .setContentIntent(pending)

        // Android 14+ hands out the full-screen-intent capability per app. When
        // we do not have it, fall back to a plain high-priority notification so
        // the request is at least never silently lost.
        if (canUseFullScreenIntent(manager)) {
            builder.setFullScreenIntent(pending, true)
        }

        runCatching { manager.notify(NOTIFICATION_ID, builder.build()) }
    }

    /** The request has been answered, so the prompt no longer applies. */
    fun cancel(context: Context) {
        runCatching {
            context.getSystemService(NotificationManager::class.java)?.cancel(NOTIFICATION_ID)
        }
    }

    private fun canUseFullScreenIntent(manager: NotificationManager): Boolean =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            manager.canUseFullScreenIntent()
        } else {
            true
        }

    private fun pendingIntent(context: Context): PendingIntent {
        val request = PendingGrantRequests.requests.value.firstOrNull()
        val intent = if (request == null) {
            android.content.Intent()
        } else {
            GrantRequestActivity.createIntent(context, request.uid, request.launchToken)
        }
        return PendingIntent.getActivity(
            context,
            0,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
    }

    private fun ensureChannel(context: Context, manager: NotificationManager) {
        if (manager.getNotificationChannel(CHANNEL_ID) != null) return
        val channel = NotificationChannel(
            CHANNEL_ID,
            context.getString(R.string.grant_request_channel),
            NotificationManager.IMPORTANCE_HIGH,
        ).apply {
            description = context.getString(R.string.grant_request_channel_desc)
            lockscreenVisibility = Notification.VISIBILITY_PUBLIC
            setShowBadge(true)
        }
        manager.createNotificationChannel(channel)
    }
}
