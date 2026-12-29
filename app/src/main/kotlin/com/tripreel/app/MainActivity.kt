package com.tripreel.app

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.core.content.ContextCompat
import com.tripreel.app.analytics.FunnelEvent
import com.tripreel.app.notify.Notifier
import com.tripreel.app.ui.AppRoot
import com.tripreel.app.ui.OpenTrip
import com.tripreel.app.ui.SharedContent
import com.tripreel.app.ui.theme.TripReelTheme

class MainActivity : ComponentActivity() {
    /** 外部分享进来的内容（文本/图片），AppRoot 消费后置空 */
    private var share by mutableStateOf<SharedContent?>(null)

    /** 点系统通知进来要直达的行程（编辑器/影片工作室），AppRoot 消费后置空 */
    private var openTrip by mutableStateOf<OpenTrip?>(null)

    private val container get() = (application as TripReelApp).container

    // 拒绝也不再追问：通知是增强项，不值得反复打扰
    private val notificationPermission =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        com.tripreel.app.ui.theme.ThemePrefs.load(getSharedPreferences("tripreel_ui", MODE_PRIVATE))
        // 重建（含进程被回收后恢复）时 intent 还是原来那个：导航栈已自行恢复，别再跳一次
        if (savedInstanceState == null) {
            share = parseShare(intent)
            openTrip = parseOpenTrip(intent)
        }
        // 通知权限只问一次，且在「有价值的时刻」（第一次点生成行程）问，不是启动就弹
        container.askNotificationPermission = {
            val prefs = getSharedPreferences("tripreel_ui", MODE_PRIVATE)
            val needed = Build.VERSION.SDK_INT >= 33 &&
                ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
            if (needed && !prefs.getBoolean("asked_notif", false)) {
                prefs.edit().putBoolean("asked_notif", true).apply()
                notificationPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
            }
        }
        setContent {
            val dark = com.tripreel.app.ui.theme.ThemePrefs
                .isDark(com.tripreel.app.ui.theme.ThemePrefs.mode, androidx.compose.foundation.isSystemInDarkTheme())
            TripReelTheme(dark = dark) {
                AppRoot(
                    container = container,
                    share = share,
                    onShareConsumed = { share = null },
                    openTrip = openTrip,
                    onOpenTripConsumed = { openTrip = null },
                )
            }
        }
    }

    // 前台标志：后台生成完成时只有 App 不在前台才发系统通知
    override fun onStart() { super.onStart(); container.inForeground = true }
    override fun onStop() { super.onStop(); container.inForeground = false }

    // singleTask：App 存活时再分享/点通知走这里，不重建 Activity
    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        // 新 intent 不是分享时，不能把还没消费的上一次分享冲掉
        parseShare(intent)?.let { share = it }
        parseOpenTrip(intent)?.let { openTrip = it }
    }

    /** 通知 Intent → 直达目标。同一个 Intent 只消费一次（Activity 重建时 intent 还在，别重复跳）。 */
    private fun parseOpenTrip(i: Intent?): OpenTrip? {
        val tripId = i?.getStringExtra(Notifier.EXTRA_TRIP_ID) ?: return null
        val film = i.getStringExtra(Notifier.EXTRA_TARGET) == "film"
        i.removeExtra(Notifier.EXTRA_TRIP_ID)
        container.funnel.hit(FunnelEvent.ReminderTapped)
        return OpenTrip(tripId, film)
    }

    companion object {
        /** 解析 SEND / SEND_MULTIPLE；非分享 Intent 返回 null */
        fun parseShare(i: Intent?): SharedContent? {
            if (i == null) return null
            return when (i.action) {
                Intent.ACTION_SEND -> when {
                    i.type == "text/plain" ->
                        i.getStringExtra(Intent.EXTRA_TEXT)
                            ?.takeIf { it.isNotBlank() }
                            ?.let { SharedContent(it, emptyList()) }
                    i.type?.startsWith("image/") == true -> {
                        @Suppress("DEPRECATION")
                        i.getParcelableExtra<android.net.Uri>(Intent.EXTRA_STREAM)
                            ?.let { SharedContent(null, listOf(it)) }
                    }
                    else -> null
                }
                Intent.ACTION_SEND_MULTIPLE -> {
                    if (i.type?.startsWith("image/") != true) return null
                    @Suppress("DEPRECATION")
                    val uris = i.getParcelableArrayListExtra<android.net.Uri>(Intent.EXTRA_STREAM)
                    uris?.takeIf { it.isNotEmpty() }
                        ?.let { SharedContent(null, it.take(4)) } // 抄作业截图上限 4 张
                }
                else -> null
            }
        }
    }
}
