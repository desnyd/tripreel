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
import android.os.IBinder
import androidx.core.app.NotificationCompat
import com.tripreel.core.domain.geo.Geo
import com.tripreel.core.model.LatLng
import com.tripreel.core.track.GpxWriter
import com.tripreel.core.track.TrackPoint
import java.io.File
import java.util.Collections
import kotlinx.coroutines.flow.MutableStateFlow

/**
 * App 内轨迹录制（v1.5）：前台服务采 GPS/网络定位 → 停止时写 GPX →
 * 走与「导入GPX」完全相同的 GpxParser→GpxAssign 管线入 Leg.actual。
 */
object TrackRecorder {

    data class RecState(
        val recording: Boolean = false,
        val tripId: String? = null,
        val points: Int = 0,
        val km: Double = 0.0,
    )

    val state = MutableStateFlow(RecState())

    /** 录制中的点（服务与导出共享；停止导出后清空）。 */
    internal val points: MutableList<TrackPoint> = Collections.synchronizedList(mutableListOf())

    fun start(context: Context, tripId: String) {
        val i = Intent(context, TrackRecorderService::class.java).apply { putExtra("cmd", "start"); putExtra("trip_id", tripId) }
        if (Build.VERSION.SDK_INT >= 26) context.startForegroundService(i) else context.startService(i)
    }

    /** 停止并导出 GPX 文件；点太少返回 null（GPS 没定位）。 */
    fun stopAndExport(context: Context): File? {
        val snapshot = synchronized(points) { points.toList() }
        context.stopService(Intent(context, TrackRecorderService::class.java))
        if (snapshot.size < 2) {
            synchronized(points) { points.clear() }
            state.value = RecState()
            return null
        }
        val tripId = state.value.tripId ?: "track"
        val dir = File(context.cacheDir, "tracks").apply { mkdirs() }
        val file = File(dir, "rec-$tripId-${System.currentTimeMillis()}.gpx")
        file.writeText(GpxWriter.toGpx("tripreel 录制 $tripId", snapshot))
        synchronized(points) { points.clear() }
        state.value = RecState()
        return file
    }
}

class TrackRecorderService : Service(), LocationListener {

    companion object {
        const val CHANNEL_ID = "track_rec"
        const val NOTIF_ID = 42
    }

    private var manager: LocationManager? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.getStringExtra("cmd") != "start") return START_NOT_STICKY
        val tripId = intent.getStringExtra("trip_id") ?: "track"
        buildChannel()
        if (Build.VERSION.SDK_INT >= 29) {
            startForeground(NOTIF_ID, buildNotification(0, 0.0), ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION)
        } else {
            startForeground(NOTIF_ID, buildNotification(0, 0.0))
        }
        TrackRecorder.state.value = TrackRecorder.RecState(recording = true, tripId = tripId)
        val lm = getSystemService(Context.LOCATION_SERVICE) as LocationManager
        manager = lm
        val providers = listOf(LocationManager.GPS_PROVIDER, LocationManager.NETWORK_PROVIDER)
        providers.forEach { p ->
            if (lm.allProviders.contains(p)) {
                runCatching { lm.requestLocationUpdates(p, 3000L, 3f, this) }
            }
        }
        return START_STICKY
    }

    override fun onDestroy() {
        manager?.removeUpdates(this)
        manager = null
        super.onDestroy()
    }

    override fun onLocationChanged(location: Location) {
        if (location.accuracy > 60f) return
        val p = TrackPoint(
            coord = LatLng(location.latitude, location.longitude),
            eleM = if (location.hasAltitude()) location.altitude else null,
            epochMs = location.time,
        )
        var km = 0.0
        var n = 0
        synchronized(TrackRecorder.points) {
            val last = TrackRecorder.points.lastOrNull()
            if (last != null) {
                val d = Geo.haversineKm(last.coord, p.coord)
                if (d < 0.002) return  // 2m 内抖动丢弃
            }
            TrackRecorder.points += p
            n = TrackRecorder.points.size
            km = TrackRecorder.points.zipWithNext().sumOf { (a, b) -> Geo.haversineKm(a.coord, b.coord) }
        }
        TrackRecorder.state.value = TrackRecorder.state.value.copy(points = n, km = km)
        if (n % 10 == 0) updateNotification(n, km)
    }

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
        if (Build.VERSION.SDK_INT < 26) return
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        if (nm.getNotificationChannel(CHANNEL_ID) == null) {
            nm.createNotificationChannel(
                NotificationChannel(CHANNEL_ID, "轨迹录制", NotificationManager.IMPORTANCE_LOW),
            )
        }
    }
}
