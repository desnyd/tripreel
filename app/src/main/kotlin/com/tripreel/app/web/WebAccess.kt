package com.tripreel.app.web

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.ConnectivityManager
import android.net.LinkProperties
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.net.wifi.WifiManager
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import android.os.SystemClock
import android.util.Log
import androidx.core.app.NotificationCompat
import com.tripreel.app.MainActivity
import com.tripreel.app.TripReelApp
import com.tripreel.core.web.WebServer
import java.net.Inet4Address
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** 「在电脑上看」的开关。手动开，闲置 [IDLE_MS] 自动关（ADR-0010）。 */
object WebAccess {
    sealed interface State {
        data object Off : State
        data object WaitingWifi : State
        data class On(val url: String) : State
        data class Failed(val reason: String) : State
    }

    const val PORT = 8686
    const val IDLE_MS = 30 * 60_000L

    val state = MutableStateFlow<State>(State.Off)
    val running get() = state.value is State.On || state.value is State.WaitingWifi

    fun start(context: Context) {
        context.startForegroundService(Intent(context, WebAccessService::class.java))
    }

    fun stop(context: Context) {
        context.stopService(Intent(context, WebAccessService::class.java))
    }
}

class WebAccessService : Service() {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var wake: PowerManager.WakeLock? = null
    private var wifi: WifiManager.WifiLock? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) { stopSelf(); return START_NOT_STICKY }
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel(CHANNEL_ID, "在电脑上看", NotificationManager.IMPORTANCE_LOW))
        try {
            val n = notification(WebAccess.State.WaitingWifi)
            if (Build.VERSION.SDK_INT >= 29) startForeground(NOTIF_ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE)
            else startForeground(NOTIF_ID, n)
        } catch (e: Exception) {
            Log.w(TAG, "系统不允许在后台启动", e)
            WebAccess.state.value = WebAccess.State.Failed("系统没让它启动，请在 App 里打开")
            stopSelf()
            return START_NOT_STICKY
        }
        if (wake != null) return START_STICKY // 已经开着
        // 锁屏后 CPU 和 WiFi 会睡，电脑就连不上了；闲置会自动关，不会一直耗电
        wake = getSystemService(PowerManager::class.java).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "tripreel:web").apply { acquire() }
        @Suppress("DEPRECATION") // 替代的低延迟模式只在亮屏时生效
        wifi = (applicationContext.getSystemService(Context.WIFI_SERVICE) as WifiManager)
            .createWifiLock(WifiManager.WIFI_MODE_FULL_HIGH_PERF, "tripreel:web").apply { acquire() }
        publish(WebAccess.State.WaitingWifi)
        scope.launch { wifiAddress().distinctUntilChanged().collectLatest { serve(it) } }
        return START_STICKY
    }

    /** 只监听 WiFi 这一个地址，不对流量和 VPN 开放。换了 WiFi 会被取消，再用新地址重来。 */
    private suspend fun serve(ip: String?) {
        if (ip == null) {
            publish(WebAccess.State.WaitingWifi)
            delay(WebAccess.IDLE_MS)
            stopSelf()
            return
        }
        // 关掉马上再开时，等上一个服务把端口让出来
        portLock.withLock {
            val container = (application as TripReelApp).container
            val server = WebServer(container.webBackend, container.webAuth, SystemClock::elapsedRealtime)
            try {
                val port = server.start(ip, WebAccess.PORT)
                currentCoroutineContext().ensureActive() // 启动途中被关掉，别再报「已打开」
                publish(WebAccess.State.On("http://$ip:$port"))
                while (SystemClock.elapsedRealtime() - server.lastActive < WebAccess.IDLE_MS) delay(30_000)
                stopSelf()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w(TAG, "网页服务启动失败", e)
                publish(WebAccess.State.Failed("没能打开：${e.message?.take(80)}"))
                stopSelf()
            } finally {
                server.stop()
            }
        }
    }

    private fun wifiAddress(): Flow<String?> = callbackFlow {
        val cm = getSystemService(ConnectivityManager::class.java)
        val callback = object : ConnectivityManager.NetworkCallback() {
            private var current: Network? = null
            override fun onLinkPropertiesChanged(network: Network, link: LinkProperties) {
                current = network
                trySend(link.linkAddresses.map { it.address }.filterIsInstance<Inet4Address>().firstOrNull()?.hostAddress)
            }
            // 切 WiFi 时新网络可能先连上，旧网络后断开，别把新地址冲掉
            override fun onLost(network: Network) {
                if (network == current) trySend(null)
            }
        }
        trySend(null)
        cm.registerNetworkCallback(NetworkRequest.Builder().addTransportType(NetworkCapabilities.TRANSPORT_WIFI).build(), callback)
        awaitClose { cm.unregisterNetworkCallback(callback) }
    }

    private fun publish(s: WebAccess.State) {
        WebAccess.state.value = s
        getSystemService(NotificationManager::class.java).notify(NOTIF_ID, notification(s))
    }

    override fun onDestroy() {
        scope.cancel()
        wake?.release()
        wifi?.release()
        // 失败原因留给页面显示
        if (WebAccess.state.value !is WebAccess.State.Failed) WebAccess.state.value = WebAccess.State.Off
        super.onDestroy()
    }

    private fun notification(s: WebAccess.State): Notification {
        val open = PendingIntent.getActivity(
            this, NOTIF_ID, Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK), PendingIntent.FLAG_IMMUTABLE,
        )
        val stop = PendingIntent.getService(
            this, NOTIF_ID, Intent(this, WebAccessService::class.java).setAction(ACTION_STOP), PendingIntent.FLAG_IMMUTABLE,
        )
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.ic_menu_share)
            .setContentTitle("电脑可以打开你的行程")
            .setContentText((s as? WebAccess.State.On)?.url ?: "正在等待 WiFi…")
            .setContentIntent(open)
            .addAction(0, "关闭", stop)
            .setOngoing(true)
            .build()
    }

    private companion object {
        const val TAG = "WebAccess"
        const val CHANNEL_ID = "web_access"
        const val NOTIF_ID = 43
        const val ACTION_STOP = "com.tripreel.app.web.STOP"
        val portLock = Mutex()
    }
}
