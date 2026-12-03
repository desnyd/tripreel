# ADR-0007 端侧渲染导出链（MapLibre 离屏 + MediaCodec）

日期：2026-11-23 · 状态：已采纳（Travel-Story WebCodecs 方案的 Android 映射）

## 决定
影片导出全程在设备端完成，链路：

1. **驱动**：按虚拟时钟步进 t（33.3ms @30fps），每帧调 MapLibre 强制渲染（`Map.render()`/queueEvent 同步化），
   `PixelCapture`/`getPixelMap` 取地图帧到 Bitmap。
2. **合成**：Canvas 叠加层画路线进度线、载具图标、日卡、字幕（与预览共用同一绘制代码，ADR-0003）。
3. **编码**：`MediaCodec` H.264（`COLOR_FormatSurface` 零拷贝：合成结果 draw 到 codec input Surface），
   `MediaMuxer` 封 MP4（faststart）。参数对齐 Travel-Story：按面积缩放 16Mbps、2s 关键帧、
   9:16=1080x1920 / 16:9=1920x1080，30fps。
4. **音频**：BGM 用 MediaExtractor→解码→重采样→AAC 编码，按真实 PTS 与视频轨 mux。
5. **背压**：codec input buffer 队列等待即自然背压（虚拟时钟下渲染慢只会让导出更慢，成片不受影响）。

## 三级降级
- **HW**：硬件编码器（排障：个别机型 Surface 输入色偏）
- **SW**：`c2.android.avc.encoder`（=WebCodecs prefer-software 的等价物）
- **帧序列**：逐帧 JPEG + muxer（或提示用户用外部工具合成）——永远给出可用产物

## 优化
- 静态帧去重：cameraAt/画面不变时复用上一编码帧（对应 Travel-Story ≥150ms 复用策略）。
- 瓦片 prewarm：导出前把时间轴全路线瓦片预热到 MapLibre 缓存，避免导出中空白瓦片。
- 媒体帧（照片 Ken Burns / 视频抽帧）不进地图，直接进合成层。

## 备选（被否）
- 服务器渲染：违背 ADR-0001 本地优先 + 有成本。
- MediaRecorder 屏幕捕获实时录：掉帧即成片事故，只配作调试预览旁路，不是导出通道。
- WebGL 离屏自绘（绕开 MapLibre）：等于重写地图引擎，v1 不做。
