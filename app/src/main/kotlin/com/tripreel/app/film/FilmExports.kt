package com.tripreel.app.film

import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.lifecycle.lifecycleScope
import java.io.File
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * 影片导出任务：挂在 Activity 上而不是影片页上，导出时可以回去看行程。一次只跑一个。
 * 渲染要用屏幕上的窗口，所以 Activity 没了任务也就停了；切到后台则暂停，回来接着导（见 FilmEngine）。
 */
class FilmExports {

    sealed interface State {
        /** 哪部片子：行程 ID 或 `year-2026`，影片页据此判断是不是自己的任务。 */
        val key: String

        data class Running(override val key: String, val progress: Float) : State
        data class Done(override val key: String, val file: File, val inGallery: Boolean) : State
        data class Failed(override val key: String, val message: String) : State
    }

    private val _state = MutableStateFlow<State?>(null)
    val state: StateFlow<State?> = _state.asStateFlow()
    private var job: Job? = null

    fun start(activity: ComponentActivity, key: String, params: suspend () -> FilmEngine.ExportParams) {
        if (_state.value is State.Running) return
        _state.value = State.Running(key, 0f)
        job = activity.lifecycleScope.launch {
            // 逐帧渲染依赖屏幕刷新节拍，息屏会停：导出期间保持常亮
            activity.window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
            try {
                val file = FilmEngine(activity).export(params()) { _state.value = State.Running(key, it) }.getOrThrow()
                val saved = withContext(Dispatchers.IO) { saveFilmToGallery(activity, file) }
                _state.value = State.Done(key, file, saved)
            } catch (e: CancellationException) {
                _state.value = State.Failed(key, "已取消，没有生成影片")
                throw e
            } catch (e: Exception) {
                _state.value = State.Failed(key, e.message ?: "导出失败")
            } finally {
                activity.window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
            }
        }
    }

    fun cancel() { job?.cancel() }

    fun dismiss() { if (_state.value !is State.Running) _state.value = null }
}
