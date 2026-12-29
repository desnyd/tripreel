package com.tripreel.app.tracker

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.os.Build
import android.os.Bundle
import android.os.IBinder
import android.util.Log
import androidx.core.app.NotificationCompat
import com.tripreel.core.model.LatLng
import com.tripreel.core.track.GpxParser
import com.tripreel.core.track.GpxWriter
import com.tripreel.core.track.Track
import com.tripreel.core.track.TrackFilter
import com.tripreel.core.track.TrackLog
import com.tripreel.core.track.TrackPoint
import java.io.File
import java.io.FileOutputStream
import kotlinx.coroutines.flow.MutableStateFlow

/**
 * App 内轨迹录制：前台服务采定位，每个点立刻追加到磁盘（每个行程一个文件）。
 * 文件一直留到用户「写入行程」或「丢弃」：进程被杀、手机重启、误关弹窗都不丢轨迹，
 * 再次开始录制会接着同一个文件写。
 */
object TrackRecorder {

    data class RecState(
        val recording: Boolean = false,
        val tripId: String? = null,
        val points: Int = 0,
        val km: Double = 0.0,
    )

    val state = MutableStateFlow(RecState())

    fun start(context: Context, tripId: String) {
        val i = Intent(context, TrackRecorderService::class.java).putExtra(TrackRecorderService.EXTRA_TRIP_ID, tripId)
        context.startForegroundService(i)
    }

    fun stop(context: Context) {
        context.stopService(Intent(context, TrackRecorderService::class.java))
        state.value = RecState()
    }

    /** 该行程录下、还没处理的轨迹；没有或不足两点返回 null。读文件，请在 IO 线程调。 */
    fun load(context: Context, tripId: String): Track? {
        val f = logFile(context, tripId).takeIf { it.exists() } ?: return null
        val points = TrackLog.decode(f.readText())
        if (points.size < 2) return null
        return GpxParser.parse(GpxWriter.toGpx("App 内录制", points))
    }

    fun discard(context: Context, tripId: String) {
        logFile(context, tripId).delete()
    }

    /** 放 noBackup 目录：行踪不进系统云备份。 */
    internal fun logFile(context: Context, tripId: String): File =
        File(File(context.noBackupFilesDir, "tracks").apply { mkdirs() }, "$tripId.log")
}

class TrackRecorderService : Service(), LocationListener {

    companion object {
        const val EXTRA_TRIP_ID = "trip_id"
        const val CHANNEL_ID = "track_rec"
        const val NOTIF_ID = 42
    }

    private var manager: LocationManager? = null
    private var out: FileOutputStream? = null
    private var filter = TrackFilter()

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val tripId = intent?.getStringExtra(EXTRA_TRIP_ID)
        if (tripId == null) { stopSelf(); return START_NOT_STICKY }
        buildChannel()
        try {
            if (Build.VERSION.SDK_INT >= 29) {
                startForeground(NOTIF_ID, buildNotification(0, 0.0), ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION)
            } else {
                startForeground(NOTIF_ID, buildNotification(0, 0.0))
            }
        } catch (e: Exception) {
            // 被系统杀掉后在后台重启时，新系统不允许直接拿定位：已录的点都在盘上，等用户回来点「继续录制」
            Log.w("TrackRecorder", "后台重启录制被系统拒绝", e)
            stopSelf()
            return START_NOT_STICKY
        }
        if (out != null) return START_REDELIVER_INTENT // 已经在录

        val file = TrackRecorder.logFile(this, tripId)
        filter = TrackFilter()
        if (file.exists()) {
            // 上次被杀时可能只写了半行：截掉它，否则新点会和残行粘在一起
            val whole = file.readText().let { it.substring(0, it.lastIndexOf('\n') + 1) }
            file.writeText(whole)
            filter.restore(TrackLog.decode(whole))
        }
        out = FileOutputStream(file, true)
        TrackRecorder.state.value = TrackRecorder.RecState(true, tripId, filter.count, filter.km)

        val lm = getSystemService(Context.LOCATION_SERVICE) as LocationManager
        manager = lm
        listOf(LocationManager.GPS_PROVIDER, LocationManager.NETWORK_PROVIDER).filter { it in lm.allProviders }.forEach { p ->
            try {
                lm.requestLocationUpdates(p, 3000L, 3f, this)
            } catch (e: SecurityException) {
                Log.w("TrackRecorder", "没有 $p 定位权限", e)
            }
        }
        return START_REDELIVER_INTENT // 被杀后带着行程 ID 重启，接着录
    }

    override fun onDestroy() {
        manager?.removeUpdates(this)
        manager = null
        out?.close()
        out = null
        TrackRecorder.state.value = TrackRecorder.RecState()
        super.onDestroy()
    }

    override fun onLocationChanged(location: Location) {
        if (location.accuracy > 60f) return
        val file = out ?: return
        val p = TrackPoint(
            coord = LatLng(location.latitude, location.longitude),
            eleM = if (location.hasAltitude()) location.altitude else null,
            epochMs = location.time,
        )
        if (!filter.accept(p, fromGps = location.provider == LocationManager.GPS_PROVIDER)) return
        file.write(TrackLog.encode(p).toByteArray())
        TrackRecorder.state.value = TrackRecorder.state.value.copy(points = filter.count, km = filter.km)
        if (filter.count % 10 == 0) updateNotification(filter.count, filter.km)
    }

    // Android 10 及以下这几个回调没有默认实现，用户在录制中开关 GPS 会直接崩
    override fun onProviderEnabled(provider: String) = Unit
    override fun onProviderDisabled(provider: String) = Unit

    @Deprecated("仅旧系统回调")
    override fun onStatusChanged(provider: String?, status: Int, extras: Bundle?) = Unit

    private fun buildNotification(n: Int, km: Double): Notification {
        val text = if (n == 0) "正在等待定位…" else "$n 个点 · ${"%.1f".format(km)} km"
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.ic_menu_mylocation)
            .setContentTitle("tripreel 正在记录轨迹")
            .setContentText(text)
            .setOngoing(true)
            .build()
    }

    private fun updateNotification(n: Int, km: Double) {
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        nm.notify(NOTIF_ID, buildNotification(n, km))
    }

    private fun buildChannel() {
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        if (nm.getNotificationChannel(CHANNEL_ID) == null) {
            nm.createNotificationChannel(
                NotificationChannel(CHANNEL_ID, "轨迹录制", NotificationManager.IMPORTANCE_LOW),
            )
        }
    }
}
