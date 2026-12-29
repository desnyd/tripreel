package com.tripreel.app.web

import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import android.util.Log
import android.widget.Toast
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/** 通知栏下拉里的快捷开关。 */
class WebAccessTile : TileService() {
    private var watching: Job? = null

    override fun onStartListening() {
        watching?.cancel()
        watching = CoroutineScope(Dispatchers.Main).launch {
            WebAccess.state.collect {
                qsTile?.apply {
                    state = if (WebAccess.running) Tile.STATE_ACTIVE else Tile.STATE_INACTIVE
                    updateTile()
                }
            }
        }
    }

    override fun onStopListening() {
        watching?.cancel()
    }

    override fun onClick() {
        if (WebAccess.running) { WebAccess.stop(this); return }
        // 锁屏时先解锁：别人拿到手机也不能替你打开
        if (isLocked) unlockAndRun(::open) else open()
    }

    private fun open() {
        try {
            WebAccess.start(this)
        } catch (e: IllegalStateException) {
            Log.w("WebAccess", "快捷开关启动被系统拒绝", e)
            Toast.makeText(this, "请打开 tripreel，在「在电脑上看」里开启", Toast.LENGTH_LONG).show()
        }
    }
}
