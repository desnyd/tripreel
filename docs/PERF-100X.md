# tripreel 能力提升 100× 方案（第一性原理 · 证据版）

> 2026-12-08。基于 HEAD=77c247e 真实代码三路剖析（导出管线 / 网络与AI / App与数据层），全部结论带 file:line。
> 原则：不增加资源、不牺牲功能/正确性/稳定性/可维护性。**先充分探索，未改任何代码。**

## 实施状态（2026-12-08，HEAD=8935e10，266 测 0 败）

| 项 | 落点 | commit |
|---|---|---|
| P0-3 主线程IO清扫（Keystore 缓存/备份IO/双probe消除） | CachingApiKeyStore、SettingsScreen、MediaProbe/MediaAssignScreen | 7bd98de |
| P0-2 高德响应缓存（SHA-256 量化键+TTL 分级+Room amap_cache v6+节流分道） | core:amap AmapCache、OkHttpAMapClient、RoomAmapCache | 7bd98de |
| P1-2 定向写（updateStop/upsertStop/setStartDate/appendDay，改一站不再全删重插）+ P1-3 天气同城去重 + P2-2 杂项 | TripRepository/Daos/EditorScreen/WeatherService | 6a53f1a |
| P0-1 合成 pts（**实现裁决**：Surface 通道公开 API 拿不到输入戳，改输出侧重写 pts=序号×帧长；帧循环删墙钟节拍与跳帧，抓帧慢=导出慢的自然背压，时长恒=帧数/fps） | FilmEncoder.drainEncoder、FilmEngine.runFrameLoop | c17ddc0 |
| P1-1 fullyRendered 闸 + 已走线指纹跳重发 + P1-4 AI配文2道并发/预览抽帧挪IO/decodeScaled LruCache | FilmEngine、MediaAssignScreen、MediaBitmap | fc8adf5 |
| P2-1 静态场景背景复用（相机+已走线+载具位姿全等跳 GL 捕获；**内存版**，磁盘场景缓存裁决不做=复杂度>收益）+ pickTrimCandidate 除歧 | FilmEngine.runFrameLoop、FilmTimelineFactory | 8935e10 |

**砍掉项（复核后不做）**：DevicePhotoScanner 增量扫描（现状本就是单条 MediaStore 列查询，剖析高估）；磁盘场景缓存；MapLibre fadeDuration(0)（v11 无此 API）；完整 invalidation-Flow 重构与 FootprintScreen per-trip flow（风险大收益边际，押后）；ByteBuffer/I420 快路（1080p 软转每帧 >30ms 吃掉收益）。

---

---

## 0. 结论速览

「100×」不可能均匀地落在单次操作上——有四条物理墙（LLM 推理、高德配额、GL 读回、硬件编码器吞吐）。
但系统的真实成本结构显示：**用户反复经历的循环（微调后重导、重测、重开、重抄、重扫）里 90% 以上的工作是在重复计算已经算过的东西**。
所以诚实的 100× 分布是：

| 回路 | 现状 | 方案后 | 倍率 |
|---|---|---|---|
| 重复操作的高德调用（重测/重进编辑器/重导出/重抄同一笔记） | 39–68 次全串行 ≈21–37s | 缓存命中 ≈0–5 次 ≈0s | **∞（归零）** |
| 微调后重导影片（改字幕/换图/删场景，占实际使用大多数） | 每次全片重渲 ~114s | 只渲变化场景 ~5–10s | **10–20×** |
| 首次导出（3天12站典型片） | 114s（墙钟 sleep 地板） | ~30–45s | **2.5–4×（物理上限）** |
| 编辑器改一个站 | 30–80ms（全删重插+双全量读） | ~10ms | 3–8× |
| 重进挑照片页 | 全日期范围重扫+逐张双 probe | 增量扫描 | **~100×** |
| 首次 AI 起草 | 60–180s（模型推理）+21–37s（高德） | 高德去重省 ~20%；LLM 不动 | 1.2×（模型为墙） |

**总钥匙只有一把：把「Surface 输入 pts=送帧墙钟」这条隐含约束换成合成 pts。**
它一倒，墙钟 sleep、跳帧防慢放、亮屏依赖、逐帧 vsync 依赖全部失去存在理由，静态帧复用/跨导出场景缓存才有意义。

---

## 1. 第一性原理：这个系统的真实成本结构

四条物理墙（不可突破，方案绕着走）：

1. **LLM 推理速度**：起草 read 超时 5min（Providers.kt:27-32），思考型模型 60–180s。prompt 才 1.2–1.5K 字符（ItineraryPrompts 实测），慢在输出与思考，代码无能为力。
2. **高德配额**：免费 key QPS 限制 → 全局 400ms 串行闸（OkHttpAMapClient.kt:33,173-180）是**正当的**，不该拆穿。可拆的是：把 39–68 次调用变成 0 次（缓存），以及 staticmap/weather 不该和 direction 挤同一条道（高德配额按服务独立计）。
3. **GL 读回**：`TextureView.bitmap` 每帧 1080×1920×4≈8.3MB（FilmEngine.kt:495-497，MapView 按输出尺寸挂载 :374），受 vsync 限 ≤60Hz，导出必须亮屏（FilmStudioScreen.kt:290-291）。capture 无法变快，只能**不做**。
4. **硬件编码器**：1080p30 AVC/HEVC 硬编 2–5× 实时——**编码器从来不是瓶颈**，瓶颈是喂帧节拍。

一条被误当天条的「墙」——**导出=影片时长，不是物理定律，是实现选择**：

- 节拍=纯墙钟 sleep：`sleepMs=((start+(i+1)*frameNs)-System.nanoTime())/1e6`（FilmEngine.kt:264-265）——这是「60s 影片导 60s」的唯一原因。
- 为什么必须 sleep？Surface 输入通道的 pts 由系统按送帧墙钟打戳（FilmEncoder.kt:14-17 文档自述；encodeFrame:66-74 从未设 pts，drainEncoder:82-109 直接用 codec 给的 info.presentationTimeUs）。送快了 pts 就压缩 → 成片快放。
- 于是有了跳帧防慢放（FilmEngine.kt:231-232）和亮屏依赖（渲染回调依赖 Choreographer）。
- **结论：墙钟 sleep、跳帧、亮屏、vsync 依赖是同一个根（Surface pts）的四个症状。** 换 ByteBuffer+I420+合成 pts 一次全消。ADR-0007:23-24 早已把「静态帧去重、全路线瓦片预热」列为计划——本方案是它的落地与延伸。

内容侧的事实（3天12站每站1图9地面段，实测算式，pace=1.0）：

- 总时长 ≈113.6s=3408 帧@30fps。
- **相机在动的帧只有 Lead 场景 45.6s=40.1%**（cameraAt 逐场景判定：Intro/Outro/DayCard/Showcase 恒定，Travel 相机完全不动只长已走线——FilmTimeline.kt:165-195）。
- 相机静止帧 59.9%，其中：Travel 23.8%（已走线在长——把这条线从 MapLibre 层挪到叠加层即可背景缓存）、Showcase 27.5%（背景静止，kenBurns/字幕是前景）、Intro+DayCard+Outro 8.6%（整帧逐像素相同）。
- 「静止相机+瓦片稳定后逐像素相同」成立：style 无 transition 无 symbol layer（TripMapView.kt:41-51）、无 animateCamera（grep 全仓）、logo/attribution 已关（FilmEngine.kt:401-403）。**但有两个前置缺陷**：没设 fadeDuration(0)（瓦片换入 300ms 淡入会产生不同中间帧）；帧回调的 fullyRendered 被忽略（FilmEngine.kt:488-490，没有「瓦片已完全渲染」闸门）。

---

## 2. 方案（P0 → P2，每项：证据 → 改动 → 收益 → 验证 → 风险）

### P0-1 合成 pts 导出通道（总钥匙）

- **证据**：FilmEncoder.kt:14-17（pts=送帧墙钟自述）、:53-59（KEY_COLOR_Format=Surface + createInputSurface）、:82-109（直接用 codec 时间戳）；FilmEngine.kt:231-232/264-265（跳帧+sleep）。
- **改动**：新增 ByteBuffer 输入路径——`lockCanvas` 得到的 ARGB Bitmap → I420（libyuv，~5–10ms/帧）→ `queueInputBuffer(pts=i*33333µs)`。pts 严格单调由帧号保证（MediaMuxer 不排序，坏 pts=坏文件）。**保留 Surface 路径为回退**：新路径任何初始化失败 → 自动落回现路径（现有 HEVC→H.264→720p 回退链之上再加一层）。删节拍 sleep 与跳帧逻辑（仅新路径）。色空间补 KEY_COLOR_RANGE/KEY_COLOR_STANDARD（否则就是 ADR-0007:18 色偏问题的反向版）。
- **收益**：导出时间从「=影片时长」变为「=Σ每帧真实开销」；静态帧不再被 33ms 地板拖着；亮屏依赖取消（息屏可导出）。单这一项：114s → ~70–90s（capture 帧仍受 vsync 限）。
- **验证**：①单测：pts 单调、总时长=timeline.totalMs±1帧（MediaMetadataRetriever 读 METADATA_KEY_DURATION）；②真机 A/B 同 trip 导出，logcat 分阶段计时（capture/convert/encode 计数）；③成片与现路径逐帧抽样像素对比（前 100 帧 SSIM>0.99）+ 色卡目检；④回退链测试（强制 ByteBuffer 失败注入）。
- **风险**：I420 转换 CPU；个别机型 ByteBuffer 路径行为差异 → 回退链兜底。**这是唯一动导出主链的项，单独提交单独真机验收。**

### P0-2 高德响应缓存（重复操作归零）

- **证据**：全进程零缓存（OkHttpAMapClient.kt:30 裸 OkHttpClient，全仓 grep 无 Cache/拦截器）；幂等键矩阵见附录 A；city_pins 已示范「解析一次即缓存」范式（FootprintService.kt:26-32 + Entities.kt:112-120）可直接推广。
- **改动**：Room v5→v6 加 `amap_cache(key TEXT PK, body TEXT, fetchedAt)` 表（手写迁移，MIG_1_2 范式现成 TripDatabase.kt:53-62）；`get()` 前置查缓存、成功后写缓存；TTL 分级：place/geocode/staticmap 30 天、walking 永久、driving/transit 12h、weather 30min。键=端点+量化参数（坐标 4 位小数≈11m，现 gcjParam :147-150 全精度，量化即成键）。
- **收益**：重测/重进编辑器/重导出/重抄同一笔记/重开足迹——高德调用 39–68 → 0–5，串行 21–37s → ~0。**首次起草也省 ~20%**（同城天气 5→1 去重、hotel 重试当场命中）。
- **验证**：计数 FakeAMap 单测（第二次 measureTrip HTTP=0）；真机 logcat 请求计数前后对比；缓存中毒测试（改坐标 4 位内命中=预期，改城市名不命中）。
- **风险**：路况类数据过期 → TTL 兜底；缓存表体积（每次响应 <50KB，千次 <50MB，加 LRU 上限）。

### P0-3 主线程 IO 清扫（稳定性优先于速度）

- **证据**：AppContainer 构造主线程 Keystore 解密+prefs 读写（AppContainer.kt:37-67）；**每个高德请求解密一次 key**（:69,74 keyProvider）；MainActivity.kt:22 ThemePrefs 阻塞读；AppRoot.kt:51 onboarded 主线程读；备份导出/导入整文件主线程读写（SettingsScreen.kt:121,143-147）；相册导入逐张 EXIF 在 Main（MediaAssignScreen.kt:189-207）。
- **改动**：解密后的 key 内存缓存（AppContainer 里 `by lazy` + 写入时失效）；启动 prefs 挪 IO 预载；备份 withContext(IO)；导入循环 withContext(IO)。
- **收益**：首帧路径去 IO（ANR 风险消除）；每请求省一次 AES-GCM+Keystore IPC（~1–3ms×68 次/行程）。
- **验证**：`adb shell am start -W` TotalTime 前后；StrictMode 主线程磁盘/网络告警清零截图。
- **风险**：低。key 内存驻留与现 Keystore 设计一致性——进程内明文 key 本来就随请求走内存，无新增暴露面。

### P1-1 静态背景缓存 + 已走线挪出 MapLibre（capture 次数 3408→1368）

- **前置**（缺了缓存键就不成立）：MapLibreMapOptions 加 fadeDuration(0)；renderFrame 等 fullyRendered=true 才允许入缓存（回调参数现被忽略，FilmEngine.kt:488-490）；预热从「只片头一个相机位」（:198-199）扩为按场景相机位队列预热（ADR-0007:24 原计划）。
- **改动**：①已走线从 MapLibre GeoJSON source（FilmEngine.kt:528-540 每帧 setGeoJson 全量重解析）挪到叠加层：用 projection 把 PolylineOps 点转屏幕坐标直接 Canvas.drawPath——顺带消灭每帧「全点 wgs84ToGcj02 + GeoJSON 重建」；②OffscreenStage 加背景缓存：键=(center,zoom,bearing,pitch,size,styleVersion)，命中→drawBitmap 缓存背景，未命中→真 capture；③缓存容量=场景数×1 帧（~30 帧×8.3MB≈250MB 太大 → 缓存 I420 或 565，或按场景即时消费不驻留：**Lead 结束即弃**，实际驻留 2–3 帧）。
- **收益**：真 capture 从 3408 帧降到 Lead 1368 帧（40%）；叠加 P0-1 后导出 ≈1368×25ms + 2040×6ms ≈ **46s → 与 P0-1 合并看 2.5–4×**。
- **验证**：capture 计数器（预期=Lead 帧数±容差）；缓存命中帧与真 capture 帧像素 diff（同场景抽 10 帧逐像素相等）；淡入关闭后视觉回归。
- **风险**：中。瓦片未加载完就入缓存=整片糊帧 → fullyRendered 闸 + 空帧保险丝保留（:244-250 现成）。

### P1-2 编辑器写循环（全删重插 → 定向更新）

- **证据**：saveAggregate=3×DELETE+3×INSERT 全量重插+polyline JSON 重序列化（Daos.kt:61-69）；EditorScreen 全部 10 处 mutation 都是 loadAggregate→改→saveAggregate→reloadKey++→再 loadAggregate（:683-696 等，双全量读 8 查询/次改动）；FootprintScreen 任一行程变动→全部行程×4 查询重载（FootprintScreen.kt:80-82）。
- **改动**：DAO 加 updateStop/deleteStop/insertStopRearrange（单表单行/小事务）；mutation 走定向更新，仅拖拽重排/删天走 replaceTripChildren；reloadKey 模式改 Room invalidation 驱动的单查询 Flow；Footprint 改 per-trip flow + 聚合 memo。
- **收益**：改一站 30–80ms → ~10ms；写放大 O(全行程)→O(1)。
- **验证**：FakeDAO 调用日志单测（saveStop 只触 stops 表）；Room 迁移测试（v6 含 P0-2 表，一并测）。
- **风险**：低-中。两条写路径并存的一致性 → 定向路径失败即整路径回退 saveAggregate（runCatching 兜底）。

### P1-3 网络循环去重与分道

- **证据**：天气逐天发同城重复（PipelineServices.kt:249-262，5 天同城=5 次）；抄作业 30 POI 串行 12–24s 纯节流（:197-205）；路书逐天 staticmap（EditorScreen.kt:1084-1117）；实测循环内夹 DB 写（RouteMeasureService.kt:37-57）。
- **改动**：天气按城市去重+TTL（配合 P0-2 自动归零）；staticmap/weather 独立节流道（高德配额按服务独立；保守给 200ms 底）；抄作业 POI 解析并发 2 道（闸内排队但流水线化，失败语义不变）；实测循环 DB 写攒批。
- **收益**：首次起草高德段 -20~35%；抄作业 30 POI 12–24s → 6–12s（缓存命中 → 0）。
- **验证**：请求计数+时序 logcat；QPS 退避率不升（RETRYABLE 命中计数）。
- **风险**：分道后总 QPS 上升触全局限流 → 各道独立退避 + 总闸 600ms 兜底。

### P1-4 照片导入与预览解码

- **证据**：每次点「自动挑照片」全日期范围重扫（DevicePhotoScanner.kt:50-53，无 DATE_MODIFIED 增量）；手动导入每张 **probe 两次**（MediaAssignScreen.kt:196 probe + :199 toMediaRef 内部再 probe，MediaProbe.kt:36）；AI 配文串行逐张视觉 LLM（:87-100）；预览视频帧每 tick 主线程 `getFrameAtTime(OPTION_CLOSEST)` 最贵模式（MediaFrames.kt:57 + FilmStudioScreen.kt:715-727）；MediaBitmap.decodeScaled 3 次 openInputStream 无 LruCache（MediaBitmap.kt:20-34）。
- **改动**：MediaStore 增量（记住每 URI 的 DATE_MODIFIED，未变则复用上次 MediaRef 存 Room）；toMediaRef 接收已 probe 结果（签名改）；配文并发 2 道；预览抽帧挪 IO + 顺序解码窗口；缩略图 LruCache。
- **收益**：重进挑照片页 ~100×（增量命中）；导入 EXIF 减半；配文 2×；预览掉帧消除。
- **验证**：单测（增量逻辑：改一张照片只重 probe 一张）；预览帧率 logcat（目标 ≥24fps）。
- **风险**：低。增量失效边界（用户改日期/删照片）→ 提供「强制重扫」按钮兜底。

### P2-1 跨导出场景缓存（微调迭代 10–20×）

- **证据**：FilmTimelineFactory.prepare 对同一 trip 确定（无 Random/时钟，排序稳定 days.index/stops.order/media.takenAt）；改字幕/换图只动单场景前景，相机不变；删场景平移后续 startMs → **缓存键必须用「相机状态+场景内容哈希」，禁用场景 index**；已知非确定点：pickTrimCandidate 的 maxByOrNull 在 HashMap entries 上并列取者不定（FilmTimelineFactory.kt:131-140，改 sortedBy 即除）。
- **改动**：磁盘场景缓存（filesDir/scene_cache，键=hash(cameraState+sceneContent+shortEdgePx+pace)→该场景 I420 帧序列或背景帧）；导出=拼接场景（编码器统一重编保 GOP 连续，不拼字节——Surface/ByteBuffer 均无重复帧标志，FilmEncoder 全文件无 BUFFER_FLAG_*）。
- **收益**：微调后重导只 capture 变化场景（Lead 未变也免渲）→ 114s → 5–10s。
- **验证**：改一条字幕重导，capture 计数应≈0–1 场景帧数；缓存版本键含 styleVersion/编码器参数，改分辨率自动失效。
- **风险**：磁盘占用（每场景 ~2–8MB，LRU 500MB 上限）；缓存投毒（键含全部渲染参数即免疫）。

### P2-2 杂项减法（「这工作不该存在」清单，见 §3）

每帧 `Matrix()` 分配且 s 恒 1（FilmEngine.kt:254-255）、每帧 8.3MB Bitmap 无复用（:495）、sliceAt 线性扫每帧 4 次（FilmTimeline.kt:155-163，场景表前缀和即 O(log n)）、每帧 360 次 haversine（vehicleAt/bearingAt 各重建 DoubleArray(120)）、每帧字符串拼接「已行驶 X 公里」（FilmEngine.kt:318-320）、FilmStudioScreen 30Hz 屏级 tMs 整屏重组（:92,656-667 → tMs 挪进叠加层裸 View 直绘）、importMedia 逐条 countByUri（TripRepository.kt:152-155 → IN 查询）、MILESTONES.md:36「CONTINUOUS+60fps」与代码矛盾（文档陈旧，以代码为准）。

---

## 3. 「某些工作本身是否还有存在的必要」——减法清单

| 现存工作 | 判决 | 依据 |
|---|---|---|
| 导出墙钟 sleep + 跳帧防慢放 + 亮屏依赖 | **不该存在**（Surface pts 的症状群） | §1；P0-1 落地即删 |
| 每个高德请求做一次完整 Keystore 解密 | 不该存在 | AppContainer.kt:69,74 |
| 改一个站=全删重插整个行程+双全量读 | 不该存在 | Daos.kt:61-69；P1-2 |
| 同城 5 天发 5 次相同天气请求 | 不该存在 | PipelineServices.kt:249-262 |
| 每帧重建整条已走 GeoJSON + 全点坐标转换 + MapLibre 重解析 | 不该存在 | FilmEngine.kt:528-540；P1-1 |
| 每张照片 probe 两次 | 不该存在 | MediaProbe.kt:36 |
| 预览每 tick 主线程 OPTION_CLOSEST 抽帧 | 不该存在 | MediaFrames.kt:57 |
| 400ms 全局单道把 staticmap/weather 也拖进 direction 队列 | 半必要（配额真实，单道不对） | OkHttpAMapClient.kt:173-180；P1-3 |
| 全路线瓦片预热 | **该存在但从未实现**（ADR-0007:24 空头支票） | FilmEngine.kt:198-199 只热片头 |

## 4. 不能 100× 的（诚实边界）

- **首次起草的 LLM 段**（60–180s）：模型推理，代码不可为。可做的只有流式已存在、解析失败重试已存在、草稿按请求哈希复用（「重新生成」同参数直接命中）。
- **首次导出物理管线**：capture 受 vsync、编码受硬编吞吐——P0-1+P1-1 全上天花板 ~2.5–4×。100× 落在**迭代回路**（P2-1）而不是首次。
- **首次起草的高德段**：配额墙内无法并行突破，只能去重 ~20%。
- **不做的伪优化**：降分辨率/降帧率换速度（牺牲质量，违宪）；拆全局节流为无限并发（触封号风险）。

## 5. 落地顺序与真机验收协议

1. **P0-3**（纯搬运，零风险）→ 装包看启动/备份不卡。
2. **P0-2 + P1-3**（网络层）→ 同一行程「实测→改一站→再实测」，logcat 第二次 HTTP≈0。
3. **P1-2**（编辑器）→ 改站手感。
4. **P0-1**（合成 pts，单独提交）→ 同 trip 导出 A/B：时长一致（±1 帧）、像素抽样一致、时间 114s→~70s、息屏可导出。
5. **P1-1**（背景缓存+已走线挪层）→ capture 计数≈Lead 帧数、导出 ~46s、成片视觉回归。
6. **P1-4 → P2-1 → P2-2**。
每步：全量单测绿 + 真机装包复测后才进下一步（沿用现节奏）。

## 附录 A：高德幂等键矩阵

| 端点 | 幂等性 | 键 | TTL |
|---|---|---|---|
| /v3/place/text | 高 | keywords+city+types | 30d |
| /v3/geocode/geo | 是 | address+city | 30d |
| /v3/direction/walking | 完全 | origin,dest(4位小数) | ∞ |
| /v3/direction/driving | 准（strategy=10 含路况） | 同上+strategy | 12h |
| /v3/direction/transit | 准（时刻表） | 同上+city1/city2 | 12h |
| /v3/weather/weatherInfo | 日内多变 | city | 30min |
| /v3/staticmap | 完全（参数已 decimate+fmt6 量化，EditorScreen.kt:1103-1110） | center+zoom+markers+paths+size | 30d |

## 附录 B：探索勘误（自证伪记录）

- 剖析代理曾报「删掉某站唯一照片使总时长 +3400ms、预算裁剪不收敛」——**复核证伪**：FilmTimeline.kt:311-314（无媒体=Lead+2200）与 :315-326（有媒体=Lead+2600，Lead 条件相同 :318）对比，删照片净变化 **-400ms**，循环收敛（图片站每次裁 -400ms 偏慢但终止）。不立项，仅记 pickTrimCandidate 并列不定性（P2-1 顺带修）。
- MILESTONES.md:36「WHEN_DIRTY 竞态改 CONTINUOUS+60fps」为陈旧文档，代码现况=不设刷新模式（FilmEngine.kt:421-423 注释 + e032ddb 史实），P2-2 顺带改文档。
