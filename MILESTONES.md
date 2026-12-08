# MILESTONES

## M0 建仓与地基 ✅（2026-11-23）
- [x] 仓库骨架：settings 多模块 + 纸感主题占位 + 领域模型 core:model
- [x] 设计文档：GLOSSARY + ADR-0001..0007
- [x] 构建环境复用（不新装 SDK，见 ADR-0006）
- [x] `:app:assembleDebug` 绿（2026-11-23，7m05s，首构建全量下载走华为镜像）
- [x] git init + 首提交；robocopy 同步到 `<??????>\tripreel`

## M1 行前助手（核心闭环）✅（2026-11-23，commit 5e940dd/ba16587）
1. [x] **数据层**：Room 实体（Trip/Day/Stop/Leg/Media/Packing）+ TripRepository + 单测
2. [x] **高德接入**：POI 搜索/地理编码/驾车步行路径/天气；GCJ02↔WGS84 边界转换 + 单测（公交路线未接，规划兜底=驾车/步行+估算表）
3. [x] **AI 起草**：LlmProvider 抽象四实现；严格 JSON → POI 校验硬闸（未命中进未校验名单）→ 高德实测里程覆盖 AI 估计
4. [x] **编辑**：地图双视图 ✅（编号站+实测折线）；日内 **长按拖拽重排** ✅（reorderable 库，同日边界 clamp，松手持久化；↑↓ 保留）/ 删除 / ＋站（高德POI搜索校验或手动无坐标）/ 段交通方式点击循环切换 ✅
5. [x] **行程体检**：规则引擎（长日 ≤750km 且 ≤8h、每 2h 驾驶休息 15min、海拔阶梯、节假日核验钩子），红黄绿挂编辑屏
6. [x] **抄作业导入**：粘贴文本 → AI 提取 POI 候选 → 高德校验 → 勾选成程（截图 OCR 走 vision 模型可选）
7. [x] **打包清单**：按目的地/海拔/天数 AI 生成 + 勾选
8. [x] **路书导出**：确定性单文件 HTML（amapuri:// 站点+导航按钮、实测/约口径分标）+ 门票预估侧
9. [x] **设置**：BYO Key 四家 provider + 每功能回落选择 + 高德 Key（Key 存 AndroidKeyStore AES-GCM）

## M2 行后影片（差异化核心）✅ 代码完成（2026-11-23，commit 41c6c5f）
1. [x] **媒体导入**：SAF 多选 + 持久化 URI 权限 + EXIF 时间/坐标读取 + **手动上传兜底**（读不到进未归类池，可手动挂站）
2. [x] **吸附**：MediaMatcher 纯函数（3km 半径 + 时间窗 ±60min 最近站），未匹配入未归类池，点行可复核改挂
3. [x] **视觉文案**：开关默认开；CAPTION provider 未配 Key 时静默跳过
4. [x] **轨迹**：GPX 解析 + 速度→载具分档（>250 飞机 / 150–250 高铁）✅；编辑器「导入GPX」按各段里程占比拆入 Leg.actual（GpxAssign 时间序+共享切点单测），影片/地图 actual 优先、planned 保留；App 内录制在 v1.5
5. [x] **虚拟时钟**：buildTripTimeline/cameraAt/vehicleAt/traveledPathAt 纯函数，9 个 JVM 单测锁运镜定律（zoom 恒载具占短边 52%、bearing=0、pitch=42）
6. [x] **渲染导出**：MapLibre textureMode 离屏 MapView + TextureView.getBitmap 逐帧 → FilmOverlay 同帧叠加（载具/字幕/日卡/媒体窗）→ MediaCodec H.264 Surface 输入 + MediaMuxer；9:16 1080×1920 默认 / 16:9 可选；BGM 本地音乐 decode→循环裁切淡出→AAC→remux（失败保无声）
7. [x] **影片工作室**：预览与导出共用 FilmTimeline+FilmOverlay（虚拟时钟同构），播放/拖条/比例切换/BGM 选择，导出后系统分享
   - 三级降级中"软编/帧序列"未做（MediaCodec 失败当前直接报错），真机验证后再补

**验收状态**：assembleDebug 绿；**180 个单元/纯函数测试全绿**（--rerun-tasks 强制重跑验证，2026-11-24）；BGM 音量滑块（默认 70%）已通 FilmEngine→BgmMixer 链路；**真机导出 MP4 验收通过（2026-11-24 用户回报「导出成了」，成片入相册 Movies/tripreel）**。release 正式签名包已交付（apksigner 验签 CN=TripReel）。

## M2.5 真机联调加固 ✅（2026-11-24，用户实测驱动）
- [x] **AI 链路**：SSE 流式起草（根治思考型模型静默期被网关掐断 connection abort）；断连阶段人话诊断（DNS/连接/首字节/流式进度+最后阶段持续秒数）；失败可重试；测试连接按钮（AI 四家+高德）
- [x] **高德**：CUQPS 10021 全局限流 400ms + 退避重试；`[]` 空数组脏字段宽容反序列化（Lenient.kt）；**无 Key 文字版模式**（AI 照常起草、估算里程、补 Key 后一键升级地图版）
- [x] **导出防护**：MapLibre.getInstance 主线程修复（崩溃根因）；画面捕获改 TextureView.getBitmap（getViewContent 走 legacy drawing cache 硬件加速下恒 null=全白片根因）；离屏 MapView 必须边界内参与绘制才有 surface（translationX 移出屏幕=「地图初始化超时」根因，改挂 decorView index 0）；空帧保险丝（连续 15 帧抓不到=早停报错不出白片）；瓦片预热（片头概览停 1.5s）；导出时卸载预览（单 GL 上下文）；主线程 post 异常捕获（闪退→可见「地图渲染异常」文案）；WHEN_DIRTY 竞态改 CONTINUOUS+60fps；墙钟咬合防慢放；FLAG_KEEP_SCREEN_ON 防息屏卡帧；可取消；1080p 失败自动降 720p 重试；3 天缓存清理；BGM 混音失败保无声
- [x] **成片入相册**：导出成功自动存 MediaStore Movies/tripreel（29+ IS_PENDING 免权限；26–28 拷贝+媒体扫描），UI 显示保存结果，失败可分享转存
- [x] **预览**：tick 局部时钟修复（读参数快照导致时钟冻结片头）
- [x] **媒体**：EXIF/视频旋转角转正（照片窗+抽帧+AI 喂图三处）
- [x] **编辑闭环**：站点 ✎ 编辑（名称/类型/时间/门票/备注）；未校验站「搜索高德定位」一键补坐标转正（Q7 硬闸闭环）
- [x] **路书**：逐天高德静态地图 base64 嵌入（离线可看，不暴露 Key）
- [x] **数据**：行程 JSON 备份/恢复（换 ID 永不覆盖）；崩溃日志落盘+设置页导出诊断
- [x] **影片**：照片 Ken Burns 缓推；BGM 1.5s 淡入；每站最多 3 条媒体守 30–90s 预算

## M3 特色功能与 UX 改版 ✅（2026-11-24，用户实测驱动第二批）
- [x] **自动挑照片**（重点特色）：MediaStore 按行程日期区间（±1 天）扫本机照片/视频 → AutoPick 两遍策略（坐标 5km 内最近站、照片压视频同站取最大；无坐标按拍摄时间归日补给缺照站）→ 一键挂站复用 AI 配文；权限 API33+ READ_MEDIA_IMAGES/VIDEO 分档
- [x] **旅程回放**：无 GPX 也能出片——按天站序交错拼站间实测路线成合成轨迹，预览确认后写入 Leg.actual
- [x] **App 内录轨迹**：前台服务定位（3s/3m 采样、精度/抖动过滤）→ 停止导出 GPX → 复用导入链路；通知栏进度
- [x] **支出台账**：expenses 表（Room v3 手写迁移）；金额「分」整数；类别/日期/垫付人/挂站/备注；总额+类别汇总+人均；AA=同行人净额贪心最小转账方案（ExpenseSplit 纯函数 6 单测）；进备份 JSON
- [x] **足迹屏**：city_pins 表（Room v2 手写迁移）+ 高德 geocodeCity（地理编码优先 POI 兜底，一城一次缓存）；N城N省统计+地图光点+按省分组；纸感足迹卡 1080×1440 分享图导出
- [x] **出发日期补填**：编辑器 DatePicker（UTC 午夜毫秒→LocalDate 用 ZoneOffset.UTC）重排每日 date+自动天气
- [x] **首启向导**：HorizontalPager 三页（行前可定制/行后一键成片/本地优先）
- [x] **UX 改版「玻璃晨光」**：冷调米白底+纯白卡+大圆角+无衬线粗标题；首页全宽渐变英雄卡（AI 起草=第一卖点最重视觉位）；备份移设置；长按删行程；行前/行后动作分组；纸感只保留在影片与路书
- [x] **影片节奏**：pace 芯片（紧凑 0.65 默认/标准/从容）全场景等比缩放；媒体窗 260ms 淡入淡出；修 elapsed 双扣 MEDIA_LEAD_MS（Ken Burns 静止+视频冻帧根因）
- [x] **矢量载具徽标**：VehicleSprites 纯 Canvas 十种交通工具（车头朝 heading 旋转+圆片不转+微浮律动），替换过大 emoji
- [x] **省空间导出**：H.265 可选芯片（试建编码器探测可用性，码率×0.6 省约四成），失败自动回退 H.264→720p
- [x] **分享到微信**：导出完成直达微信 ShareVideoUI（系统 Intent，无 SDK），失败回落系统分享面板

## M4 十项增强 ✅（2026-11-25，「亮点显性化」批次）
- [x] **首页仪表盘**：行程卡状态条（体检分/素材数/台账待转/预算）+行前倒计时/进行中徽章+行后「N 张照片等你成片」一键进影片
- [x] **示例旅程**：空态一键载入大理丽江 3 日真实 POI 样例（体验全流程不花钱）
- [x] **路书海报**：纸感 1080 长图（体检分+静态地图+逐天日程）分享图直出
- [x] **预算 vs 实际**：台账设预算（prefs），进度条+余/超支预警
- [x] **内置 BGM 库**：BgmSynth 纯代码合成三首免版权（轻快/温情/大气，和弦进行+琶音+打击，WAV 缓存 filesDir）
- [x] **TTS 旁白**：系统中文引擎逐字幕合成→按场景时戳叠轨混流（无引擎人话提示，保无声）
- [x] **年度总结影片**：首页「年度」入口，按年聚合全部行程成一部回顾片（YearFilmFactory 合成聚合复用同一条渲染管线）
- [x] **营业时间体检**：高德 extensions=all 抓 business.open_time（Room v4）；闭馆日=红、到达不在营业窗口=黄（BusinessHours 宽容解析，解析不出不告警）
- [x] **深色模式**：设置页三档（跟随系统/浅色/深色）；影院夜色只换 UI，影片/路书色板不变
- [x] **R8 压缩**：release minify+资源收缩+arm-only ABI：**55.8MB → 21.3MB**
- 同批：分享收口（小红书/相册文本+截图直达抄作业）、公交实测（高德 transit 替代失真估算）、场景微调（删场景/换图/改字幕）、站拖拽重排

## M5 100× 性能轮 ✅（2026-12-08，方案 docs/PERF-100X.md，266 测 0 败）
- [x] **合成 pts**：成片时长恒=帧数/fps，删墙钟节拍与跳帧（抓帧慢=导出慢的自然背压）（c17ddc0）
- [x] **高德响应缓存**：SHA-256 量化键+TTL 分级（walking 永久/driving|transit 12h/weather 30min/POI 30天）+Room v6 amap_cache+节流分道（配额 400ms/图片 200ms）（7bd98de）
- [x] **主线程 IO 清扫**：Keystore 解密缓存装饰、备份读写挪 IO、照片双 probe 消除（7bd98de）
- [x] **定向写**：改一站不再全删重插（updateStop/upsertStop/setStartDate/appendDay）；天气同城去重；导入 uri 去重一次 IN（6a53f1a）
- [x] **渲染与 IO**：fullyRendered 闸、已走线指纹跳重发、AI 配文 2 道并发、预览抽帧挪 IO、照片解码 LruCache（fc8adf5）
- [x] **静态场景背景复用**：相机+已走线+载具位姿全等跳 GL 捕获（展示场景 ~78 帧/站全命中）（8935e10）
- 砍掉（复核后）：相册增量扫描（本就单查询）、磁盘场景缓存、fadeDuration（v11 无 API）、invalidation-Flow 重构（押后）

## v1.5
- planned-vs-actual 双线动画；编码器降级链（软编/帧序列）；SSE 推广到 Anthropic 与抄作业/配文；轨迹统计卡（累计爬升/海拔剖面）；瓦片源切换（天地图/style URL）+ 暗色霓虹影片主题（依赖暗色瓦片，ADR-0002）
## v2
- 离线区域下载；PDF/长图路书
