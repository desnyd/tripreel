package com.tripreel.app.location

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.os.Bundle
import android.os.Looper
import androidx.core.content.ContextCompat
import com.tripreel.core.model.LatLng
import kotlin.coroutines.resume
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull

/** 取一次当前位置（WGS-84）。只在用户点了「我的位置」时用，不后台跟踪。 */
object Locator {
    val PERMISSIONS = arrayOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION)

    fun granted(context: Context): Boolean =
        PERMISSIONS.any { ContextCompat.checkSelfPermission(context, it) == PackageManager.PERMISSION_GRANTED }

    /** 没权限、没开定位或 15 秒内没定到，返回 null。 */
    @SuppressLint("MissingPermission")
    suspend fun current(context: Context): LatLng? {
        if (!granted(context)) return null
        val lm = context.getSystemService(LocationManager::class.java) ?: return null
        val providers = lm.getProviders(true).filter { it == LocationManager.GPS_PROVIDER || it == LocationManager.NETWORK_PROVIDER }
        // 只给了「大致位置」时，GPS 会抛 SecurityException，跳过即可
        val last = providers.mapNotNull { runCatching { lm.getLastKnownLocation(it) }.getOrNull() }.maxByOrNull { it.time }
        fun age(l: Location) = System.currentTimeMillis() - l.time
        if (last != null && age(last) < 2 * 60_000) return last.toLatLng()
        val fresh = withTimeoutOrNull(15_000) { firstFix(lm, providers) }
        return (fresh ?: last?.takeIf { age(it) < 20 * 60_000 })?.toLatLng()
    }

    @SuppressLint("MissingPermission")
    private suspend fun firstFix(lm: LocationManager, providers: List<String>): Location? = suspendCancellableCoroutine { cont ->
        val listener = object : LocationListener {
            override fun onLocationChanged(location: Location) {
                lm.removeUpdates(this)
                if (cont.isActive) cont.resume(location)
            }
            // Android 10 及以下这几个是抽象方法，不写会崩
            @Deprecated("Deprecated in Java")
            override fun onStatusChanged(provider: String?, status: Int, extras: Bundle?) = Unit
            override fun onProviderEnabled(provider: String) = Unit
            override fun onProviderDisabled(provider: String) = Unit
        }
        val started = providers.count { p -> runCatching { lm.requestLocationUpdates(p, 0L, 0f, listener, Looper.getMainLooper()) }.isSuccess }
        if (started == 0) cont.resume(null)
        cont.invokeOnCancellation { lm.removeUpdates(listener) }
    }

    private fun Location.toLatLng() = LatLng(latitude, longitude)
}
