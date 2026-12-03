package com.tripreel.app

import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.tripreel.app.ui.AppRoot
import com.tripreel.app.ui.SharedContent
import com.tripreel.app.ui.theme.TripReelTheme

class MainActivity : ComponentActivity() {
    /** 外部分享进来的内容（文本/图片），AppRoot 消费后置空 */
    private var share by mutableStateOf<SharedContent?>(null)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        com.tripreel.app.ui.theme.ThemePrefs.load(getSharedPreferences("tripreel_ui", MODE_PRIVATE))
        share = parseShare(intent)
        setContent {
            val dark = com.tripreel.app.ui.theme.ThemePrefs
                .isDark(com.tripreel.app.ui.theme.ThemePrefs.mode, androidx.compose.foundation.isSystemInDarkTheme())
            TripReelTheme(dark = dark) {
                AppRoot(
                    container = (application as TripReelApp).container,
                    share = share,
                    onShareConsumed = { share = null },
                )
            }
        }
    }

    // singleTask：App 存活时再分享走这里，不重建 Activity
    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        share = parseShare(intent)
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
