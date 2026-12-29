package com.tripreel.app.notify

import android.Manifest
import android.app.AlarmManager
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import com.tripreel.app.MainActivity
import java.util.Calendar

/**
 * 系统通知：只发「应用里本来就有的价值」——出发前天气穿衣、出发当天、行后成片、后台生成完成。
 * 没有通知权限（Android 13+ 默认未授权）就静默跳过：通知是增强项，不该报错也不该反复弹授权。
 */
object Notifier {
    private const val CHANNEL = "tripreel_reminders"
    const val EXTRA_TRIP_ID = "tripreel.openTrip"
    /** editor | film：点通知后直达行程编辑还是影片工作室。 */
    const val EXTRA_TARGET = "tripreel.openTarget"
    private const val ALARM_REQUEST = 7001

    fun canPost(ctx: Context): Boolean =
        Build.VERSION.SDK_INT < 33 ||
            ContextCompat.checkSelfPermission(ctx, Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED

    fun post(ctx: Context, id: Int, title: String, text: String, tripId: String?, target: String = "editor") {
        if (!canPost(ctx)) return
        val nm = ctx.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        if (Build.VERSION.SDK_INT >= 26 && nm.getNotificationChannel(CHANNEL) == null) {
            nm.createNotificationChannel(NotificationChannel(CHANNEL, "行程提醒", NotificationManager.IMPORTANCE_DEFAULT))
        }
        val open = Intent(ctx, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP
            if (tripId != null) {
                putExtra(EXTRA_TRIP_ID, tripId)
                putExtra(EXTRA_TARGET, target)
            }
        }
        val pending = PendingIntent.getActivity(ctx, id, open, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        val notification = NotificationCompat.Builder(ctx, CHANNEL)
            .setSmallIcon(android.R.drawable.ic_dialog_map)
            .setContentTitle(title)
            .setContentText(text)
            .setStyle(NotificationCompat.BigTextStyle().bigText(text))
            .setContentIntent(pending)
            .setAutoCancel(true)
            .build()
        // 权限在检查与发送之间被撤销会抛 SecurityException：吞掉，提醒丢一条无妨
        runCatching { nm.notify(id, notification) }
    }

    /**
     * 每天上午约 9:30 检查一次提醒。用不精确闹钟（省电、不需要精确闹钟权限，系统可顺延）。
     * 同一个 PendingIntent 反复调用是幂等的，所以每次启动和开机都可以放心调。
     */
    fun scheduleDailyCheck(ctx: Context) {
        val alarms = ctx.getSystemService(Context.ALARM_SERVICE) as AlarmManager
        val pending = PendingIntent.getBroadcast(
            ctx, ALARM_REQUEST,
            Intent(ctx, ReminderReceiver::class.java).setAction(ReminderReceiver.ACTION_CHECK),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val first = Calendar.getInstance().apply {
            set(Calendar.HOUR_OF_DAY, 9); set(Calendar.MINUTE, 30); set(Calendar.SECOND, 0); set(Calendar.MILLISECOND, 0)
            if (timeInMillis <= System.currentTimeMillis()) add(Calendar.DAY_OF_YEAR, 1)
        }.timeInMillis
        alarms.setInexactRepeating(AlarmManager.RTC, first, AlarmManager.INTERVAL_DAY, pending)
    }
}
