package com.tripreel.app.notify

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import com.tripreel.app.TripReelApp
import com.tripreel.core.domain.reminder.ReminderKind
import com.tripreel.core.domain.reminder.Reminders
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import java.time.LocalDate

/**
 * 每日提醒检查；开机后重排闹钟（系统重启会清掉所有闹钟）。
 * 检查在 goAsync 协程里做：要读 Room，不能占住广播主线程。
 */
class ReminderReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent) {
        when (intent.action) {
            Intent.ACTION_BOOT_COMPLETED -> Notifier.scheduleDailyCheck(context)
            ACTION_CHECK -> {
                val pending = goAsync()
                CoroutineScope(Dispatchers.Default).launch {
                    try {
                        checkAndNotify(context.applicationContext)
                    } catch (e: Exception) {
                        // 提醒是增强项：任何失败都不该影响系统广播处理（取消不会发生在这个独立 scope 里）
                        android.util.Log.w("TripReel", "reminder check failed", e)
                    } finally {
                        pending.finish()
                    }
                }
            }
        }
    }

    companion object {
        const val ACTION_CHECK = "com.tripreel.app.CHECK_REMINDERS"
        private const val PREFS = "tripreel_reminders"
        private const val SENT_KEY = "sent"
        /** 已发集合的上限：防止无限增长（只用来去重，旧行程的提醒早已过期）。 */
        private const val MAX_SENT = 200

        suspend fun checkAndNotify(ctx: Context) {
            val container = (ctx.applicationContext as TripReelApp).container
            if (!container.remindersEnabled() || !Notifier.canPost(ctx)) return

            val prefs = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            val sent = prefs.getStringSet(SENT_KEY, emptySet()).orEmpty()
            val trips = container.repo.watchTrips().first()
            val mediaCounts = trips.associate { it.id to container.repo.mediaOnce(it.id).size }

            val due = Reminders.due(trips, { mediaCounts[it] ?: 0 }, LocalDate.now(), sent)
            if (due.isEmpty()) return
            due.forEach { r ->
                Notifier.post(
                    ctx, 8000 + (r.key.hashCode() and 0xfff), r.title, r.text, r.tripId,
                    target = if (r.kind == ReminderKind.PostTripFilm) "film" else "editor",
                )
            }
            // 先发后记：宁可极端情况下重发一次，也不要记了却没发出去
            val merged = (sent + due.map { it.key }).toList().takeLast(MAX_SENT).toSet()
            prefs.edit().putStringSet(SENT_KEY, merged).apply()
        }
    }
}
