package com.tripreel.app

import android.app.Application
import android.os.Build
import android.util.Log
import com.tripreel.app.di.AppContainer
import java.io.File
import java.io.PrintWriter
import java.io.StringWriter

class TripReelApp : Application() {
    val container: AppContainer by lazy { AppContainer(this) }

    override fun onCreate() {
        super.onCreate()
        installCrashLog()
        container.migrateLegacyTripSettings()
        container.sweepBookingImages()
        // 每日提醒闹钟（幂等）。真正发不发由触发时的「提醒开关 + 通知权限」决定，这里只负责排上
        runCatching { com.tripreel.app.notify.Notifier.scheduleDailyCheck(this) }
    }

    /** 自用调试版：未捕获异常先落盘（filesDir/debug/crash.log），再交还系统默认处理。
     *  设置页「导出诊断信息」会把这份日志带出去，闪退不用再靠截图。 */
    private fun installCrashLog() {
        val prev = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, e ->
            runCatching {
                val dir = File(filesDir, "debug").apply { mkdirs() }
                File(dir, "crash.log").appendText(buildString {
                    appendLine("===== crash @ ${java.time.LocalDateTime.now()} | ${Build.MANUFACTURER} ${Build.MODEL} | Android API ${Build.VERSION.SDK_INT} | v${BuildConfig.VERSION_NAME} =====")
                    appendLine("thread: ${thread.name}")
                    val sw = StringWriter()
                    e.printStackTrace(PrintWriter(sw))
                    appendLine(sw.toString())
                })
            }
            Log.e("TripReel", "uncaught exception", e)
            prev?.uncaughtException(thread, e)
        }
    }

    companion object {
        /** 诊断信息汇总（设置页导出用）：崩溃日志 + 运行环境。不含任何 Key 明文。 */
        fun diagnostics(ctx: android.content.Context): String = buildString {
            appendLine("TripReel v${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE})")
            appendLine("设备: ${Build.MANUFACTURER} ${Build.MODEL} · Android API ${Build.VERSION.SDK_INT}")
            appendLine("时间: ${java.time.LocalDateTime.now()}")
            val crash = File(ctx.filesDir, "debug/crash.log")
            if (crash.exists()) {
                val text = crash.readText()
                appendLine()
                appendLine("---- crash.log（末尾 6000 字符） ----")
                appendLine(text.takeLast(6000))
            } else {
                appendLine()
                appendLine("（无崩溃记录）")
            }
            val exp = File(ctx.filesDir, "debug/export.log")
            if (exp.exists()) {
                appendLine()
                appendLine("---- export.log（导出成败记录，末尾 3000 字符） ----")
                appendLine(exp.readText().takeLast(3000))
            }
        }
    }
}
