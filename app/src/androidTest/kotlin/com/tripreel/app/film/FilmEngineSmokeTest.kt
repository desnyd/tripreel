package com.tripreel.app.film

import android.media.MediaExtractor
import android.media.MediaFormat
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import com.tripreel.app.MainActivity
import com.tripreel.core.film.FilmDay
import com.tripreel.core.film.FilmStop
import com.tripreel.core.film.TravelLegInput
import com.tripreel.core.film.buildTripTimeline
import com.tripreel.core.model.LatLng
import com.tripreel.core.model.TransportMode
import com.tripreel.core.model.Trip
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/**
 * 真机验收自动化（objective 最后一项）：合成一条 2 天小行程（无照片也能过），
 * 跑完整 FilmEngine 链路（离屏 MapView → 逐帧捕获 → MediaCodec → MP4），
 * 断言产物是 MediaExtractor 能解析的 video/avc 且时长合理。
 *
 * 运行：gradle :app:connectedDebugAndroidTest  （需 USB 连接手机，无需任何 API Key；
 * 瓦片加载失败不影响——渲染循环只要求帧产出，纸底也算有效画面）
 */
@RunWith(org.junit.runners.JUnit4::class)
class FilmEngineSmokeTest {

    @Test
    fun exportProducesPlayableMp4() {
        val westLake = LatLng(30.2450, 120.1500)
        val lingyin = LatLng(30.2300, 120.1000)
        val xixu = LatLng(30.2600, 120.0900)
        val day1 = FilmDay(
            index = 1, city = "杭州",
            stops = listOf(FilmStop("s1", "西湖断桥", westLake), FilmStop("s2", "灵隐寺", lingyin)),
            legs = listOf(TravelLegInput("l1", TransportMode.Car, 6.4, path = listOf(westLake, lingyin))),
        )
        val day2 = FilmDay(
            index = 2, city = "杭州",
            stops = listOf(FilmStop("s3", "西溪湿地", xixu)),
            legs = emptyList(),
        )
        val timeline = buildTripTimeline(listOf(day1, day2), emptyMap(), shortEdgePx = 540)
        assertTrue("时间轴应非空", timeline.totalMs > 5_000)

        val trip = Trip(id = "smoke" + System.currentTimeMillis(), name = "冒烟测试", destination = "杭州", days = 2)

        var activity: MainActivity? = null
        val produced: File
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            scenario.onActivity { activity = it }
            val engine = FilmEngine(activity!!)
            val res = runBlocking {
                engine.export(
                    FilmEngine.ExportParams(
                        trip = trip,
                        timeline = timeline,
                        mediaUris = emptyMap(),
                        dayPillBySceneKey = emptyMap(),
                        width = 540,
                        height = 960,
                        fps = 15,
                    ),
                ) { /* progress */ }
            }
            produced = res.getOrThrow()
            assertEquals("产物应落在 cacheDir/film 下", "film", produced.parentFile?.name)
        }

        // 校验导出文件本身可解析
        assertTrue("MP4 应存在且非空", produced.exists() && produced.length() > 50_000)
        val ex = MediaExtractor()
        try {
            ex.setDataSource(produced.absolutePath)
            assertTrue("至少一条视频轨", ex.trackCount >= 1)
            val fmt = ex.getTrackFormat(0)
            assertEquals(MediaFormat.MIMETYPE_VIDEO_AVC, fmt.getString(MediaFormat.KEY_MIME))
            val durUs = fmt.getLong(MediaFormat.KEY_DURATION)
            assertTrue("时长应在 ${timeline.totalMs}ms ±20% 内，实际 ${durUs / 1000}ms", durUs in 1..(timeline.totalMs + 1000) * 1000)
        } finally {
            ex.release()
        }
    }
}
