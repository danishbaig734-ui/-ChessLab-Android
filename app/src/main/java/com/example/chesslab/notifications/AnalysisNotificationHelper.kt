package com.example.chesslab.notifications

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import com.example.MainActivity
import com.example.R

/**
 * Posts ongoing progress, completion, and failure notifications for Stockfish game analysis.
 * All calls degrade gracefully when notifications are disabled or permission is denied.
 */
object AnalysisNotificationHelper {
    const val CHANNEL_ID = "chesslab_analysis_progress"
    const val NOTIFICATION_ID = 4201

    private fun ensureChannel(context: Context) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        val manager = context.getSystemService(NotificationManager::class.java) ?: return
        if (manager.getNotificationChannel(CHANNEL_ID) != null) return
        val channel = NotificationChannel(
            CHANNEL_ID,
            context.getString(R.string.notification_channel_analysis_name),
            NotificationManager.IMPORTANCE_LOW
        ).apply {
            description = context.getString(R.string.notification_channel_analysis_desc)
            setShowBadge(false)
            enableLights(false)
            enableVibration(false)
        }
        manager.createNotificationChannel(channel)
    }

    fun hasNotificationPermission(context: Context): Boolean {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            val granted = ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.POST_NOTIFICATIONS
            ) == PackageManager.PERMISSION_GRANTED
            if (!granted) return false
        }
        return runCatching {
            NotificationManagerCompat.from(context).areNotificationsEnabled()
        }.getOrDefault(false)
    }

    private fun buildContentIntent(context: Context): PendingIntent? {
        val intent = Intent(context, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        val flags = PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        return runCatching {
            PendingIntent.getActivity(context, 0, intent, flags)
        }.getOrNull()
    }

    fun showProgress(
        context: Context,
        matchup: String,
        completed: Int,
        total: Int
    ) {
        runCatching {
            ensureChannel(context)
            if (!hasNotificationPermission(context)) return
            val safeTotal = total.coerceAtLeast(0)
            val safeCompleted = completed.coerceIn(0, safeTotal.coerceAtLeast(completed.coerceAtLeast(0)))
            val body = if (safeTotal > 0) {
                context.getString(
                    R.string.notification_analysis_progress_body,
                    matchup,
                    safeCompleted,
                    safeTotal
                )
            } else {
                matchup
            }
            val notification = NotificationCompat.Builder(context, CHANNEL_ID)
                .setSmallIcon(R.drawable.ic_stat_chesslab)
                .setContentTitle(context.getString(R.string.notification_analysis_in_progress_title))
                .setContentText(body)
                .setSubText(
                    if (safeTotal > 0) {
                        "${((safeCompleted * 100f) / safeTotal).toInt().coerceIn(0, 100)}%"
                    } else null
                )
                .setOngoing(true)
                .setOnlyAlertOnce(true)
                .setSilent(true)
                .setCategory(NotificationCompat.CATEGORY_PROGRESS)
                .setPriority(NotificationCompat.PRIORITY_LOW)
                .setProgress(safeTotal, safeCompleted, safeTotal <= 0)
                .setContentIntent(buildContentIntent(context))
                .build()
            NotificationManagerCompat.from(context).notify(NOTIFICATION_ID, notification)
        }
    }

    fun showCompleted(
        context: Context,
        matchup: String,
        total: Int
    ) {
        runCatching {
            ensureChannel(context)
            if (!hasNotificationPermission(context)) return
            val notification = NotificationCompat.Builder(context, CHANNEL_ID)
                .setSmallIcon(R.drawable.ic_stat_chesslab)
                .setContentTitle(context.getString(R.string.notification_analysis_complete_title))
                .setContentText(
                    context.getString(
                        R.string.notification_analysis_complete_body,
                        matchup,
                        total,
                        total
                    )
                )
                .setOngoing(false)
                .setAutoCancel(true)
                .setSilent(true)
                .setPriority(NotificationCompat.PRIORITY_LOW)
                .setProgress(0, 0, false)
                .setContentIntent(buildContentIntent(context))
                .build()
            NotificationManagerCompat.from(context).notify(NOTIFICATION_ID, notification)
        }
    }

    fun showFailed(
        context: Context,
        matchup: String,
        reason: String?
    ) {
        runCatching {
            ensureChannel(context)
            if (!hasNotificationPermission(context)) return
            val body = if (!reason.isNullOrBlank()) {
                "$matchup · $reason"
            } else {
                matchup
            }
            val notification = NotificationCompat.Builder(context, CHANNEL_ID)
                .setSmallIcon(R.drawable.ic_stat_chesslab)
                .setContentTitle(context.getString(R.string.notification_analysis_failed_title))
                .setContentText(body)
                .setStyle(NotificationCompat.BigTextStyle().bigText(body))
                .setOngoing(false)
                .setAutoCancel(true)
                .setPriority(NotificationCompat.PRIORITY_LOW)
                .setProgress(0, 0, false)
                .setContentIntent(buildContentIntent(context))
                .build()
            NotificationManagerCompat.from(context).notify(NOTIFICATION_ID, notification)
        }
    }

    fun cancel(context: Context) {
        runCatching {
            NotificationManagerCompat.from(context).cancel(NOTIFICATION_ID)
        }
    }
}
