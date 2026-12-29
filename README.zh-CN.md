# TripReel（中文）

**行前是助手，行后是导演。**

一款本地优先的安卓旅行伴侣：行前，它是认真的行程规划器（AI 起草 + 地图实测校验 + 行程体检）；行后，把照片/视频挂回地点，地图镜头、路线、载具与字幕沿时间线自动合成一段干净的旅行影片。

🌍 English version: [README.md](README.md)

- 平台：Android，Kotlin + Jetpack Compose 原生，`minSdk 26`
- 数据：**本地优先——无账号、无后端、无埋点**（[ADR-0001](docs/adr/0001-local-first.md)）
- 地图：高德 Web 服务管数据 + MapLibre GL 管画面（[ADR-0002](docs/adr/0002-dual-engine-map.md)）
- AI：自带 Key（BYO）——DeepSeek / OpenAI / Claude / 任意 OpenAI 兼容端点含局域网本地模型（[ADR-0004](docs/adr/0004-ai-provider-abstraction.md)）。**不配任何 AI，全部功能照常可用。**
- 影片：虚拟时钟时间轴 + Travel-Story 镜头语法 + 端侧 MediaCodec 导出（[ADR-0003](docs/adr/0003-virtual-clock-timeline.md)、[ADR-0007](docs/adr/0007-ondevice-export.md)）

## 它凭什么不一样

**影片是招牌功能。** 旅行结束后把照片/视频挂到站点上（EXIF GPS 自动吸附，或手动上传——手动兜底是硬性保证，不是无奈之选）。TripReel 全程在手机本地渲染一部 9:16（或 16:9）纪录片质感影片：

- **虚拟时钟**——`cameraAt() / vehicleAt() / traveledPathAt()` 是关于时间的纯函数。预览所见与导出成片**逐帧一致**，不存在第二套渲染器会跑偏。
- **Travel-Story 镜头语法**——载具徽标恒占视口短边约 52%、方位角锁定、俯仰 42°；单段 >150km 自动拉出概览、>800km 切地球投影；日卡、媒体窗 Ken Burns 缓推、描边字幕、片头片尾节拍，全盘采纳参考项目的运镜定律。
- **真实路线、真实载具**——驾车/步行/公交实测路线、GPX 导入、App 内录轨迹、或按站序重建的「旅程回放」；载具按速度分档推断（飞机/高铁/汽车/骑行/步行/轮渡）。
- **导出前场景微调**——删场景、站内换图排序、逐条改字幕；节奏三档（紧凑/标准/从容）。
- **干净 MP4，无水印**——H.264 或 H.265（约省四成），默认 1080p/30fps 自动降 720p 兜底，30–90 秒目标时长，直出相册，一键分享微信。
- **内置配乐，零版权风险**——三首 BGM（轻快/温情/大气）由代码实时**合成**，非下载素材；另可选端侧 TTS 旁白逐条读字幕。
- **年度总结影片**——把一整年的所有旅程合成一部回顾片（功能已冻结，入口在设置页）。

**规划器拒绝说谎。** AI 草案按严格 JSON 解析，每个站点必须通过**高德 POI 强制校验硬闸**——自报里程与坐标一律不信（路书调研实测虚报最高 112%）；未校验站点在界面上持续可见地标注，直到补全。

**没有 AI 也全功能。** 手动编排建程、离线标点切词导入、规则模板打包清单、完整影片管线——不配 Key、不注册，什么都不拦。

## 功能一览

### 行前
- **AI 行程起草**——严格 JSON + POI 硬闸 + 节奏规则；或**手动编排**走同一条完整管线
- **路线实测**——高德驾车/步行/公交换乘（公交需城市名，失败自动回落估算并标注「约」）
- **行程体检**——长日强度（>750km 或 >8h 预警）、每 2h 驾驶建议休息、海拔阶梯与睡眠海拔告警、**闭馆日与营业时间**（高德 POI 营业时间解析，支持跨午夜/全角符号）、节假日核验
- **抄作业导入**——粘贴攻略文本 / 分享截图（视觉 OCR）/ 其他 App 系统分享面板直达 / 离线标点切词兜底；抽出的每个点仍要过 POI 硬闸
- **每日天气回填** · **打包清单**（AI 或按天气/海拔/自驾的规则模板）
- **导出**——单文件 HTML 路书（离线可看、内嵌静态地图、`amapuri://` 深链一键唤起高德导航）+ 纸感海报图
- **支出台账**——按笔选参与人、四种分账方式（均摊/精确金额/权重/仅垫付人）、AA 结算最小转账+结算记录可撤销、多币种折算、**小票拍照识别**（AI）、CSV 导出、类别环形图、预算 vs 实际
- **足迹地图**——行程点亮过的城市/省份统计 + 分享卡片（功能已冻结，入口在设置页）
- **出发日期与排期**——设出发日、每天排日期自动天气、拖拽重排站点（长按把手）

### 行后
- **照片挂载**——EXIF GPS 自动吸附最近站点 + 手动上传兜底 + **自动挑照片**（坐标半径内照片压视频、按画质/尺寸选代表图，重点特色）
- **轨迹**——GPX 导入、前台服务实时录制、旅程回放重建，三选一
- **影片工作室**——虚拟时钟实时预览、场景微调、BGM/旁白、H.265 省空间开关、可取消导出、成片自动入相册 + 直达微信分享

## 架构

```
app                     壳：导航/主题/手动 DI + 全部 v1 UI（列表/编辑/抄作业/设置/媒体/影片工作室/台账/足迹）
core:model              领域模型（纯 JVM，序列化契约）——唯一数据源真相
core:data               Room + 仓库 + KeyStore 密钥存储 + 起草/抄作业/天气服务 + 高德实测服务
core:domain             体检规则/媒体吸附匹配/路书 HTML/Geo/打包模板/BGM 合成（纯 JVM 可单测）
core:ai                 LLM Provider 抽象四实现 + prompt/DTO/草案转换（可单测）
core:amap               高德 Web 服务客户端 + GCJ02↔WGS84 + 全局节流退避 + 宽容 JSON（脏字段 [] 不炸）
core:track              GPX 解析 + 速度→载具推断 + 折线平滑/重采样（纯 JVM）
core:media              EXIF 探针（读不到=null，走手动兜底）
core:film               虚拟时钟+镜头语法（纯函数）+ 叠加层渲染器 + MediaCodec/BGM/TTS 混流 ← 皇冠模块
feature:map             MapLibre 行程总览 Composable（高德栅格样式）
```

依赖规则：`app`/`feature` → `core` 单向；纯逻辑（时间轴/规则/匹配/解析）全部留在可单测的 JVM 侧——**233+ 单元测试**。

## 构建

环境：JDK 17、Android SDK（compileSdk 34）；Gradle 由 Wrapper 自带。

1. 新建 `local.properties`（永不进仓库）：

```properties
sdk.dir=/path/to/Android/sdk

# 可选——不填则 App 全功能运行于「无 AI / 无实测」模式
amap_web_key=你的高德Web服务Key
```

可选 release 签名（缺文件自动跳过，debug 构建不受影响）：

```properties
release_store_file=/path/to/keystore
release_store_password=…
release_key_alias=…
release_key_password=…
```

2. 构建与测试：

```bash
./gradlew :app:assembleDebug          # debug APK
./gradlew test testDebugUnitTest      # 全部单元测试
```

3. 应用内设置：填高德 Web 服务 Key 与（可选）AI Key——DeepSeek / OpenAI / Anthropic / 任意 OpenAI 兼容 BaseURL（支持局域网 `http://` 本地模型网关）。Key 存 **AndroidKeyStore**（AES-256-GCM），只在本机。

## 隐私

- 无账号、无后端、无埋点。行程、媒体引用、账本全部躺在本机 Room 数据库。
- API Key 除直连你配置的提供方外，不出设备。
- 仓库零敏感信息：`local.properties`、签名库、日志全部 gitignore；构建读取时默认空值——**克隆即构建，零 Key 即全功能**。
- 地图瓦片来自高德，仅限个人自用；二次分发前请遵守高德服务条款。

## 常见报错对照（真机联调期）

| 屏幕上的报错 | 含义 | 处置 |
|---|---|---|
| 地图初始化超时 | 离屏地图 15s 没拿到渲染面 | 重试；反复出现发「导出诊断信息」 |
| 底图样式加载超时 | 高德瓦片服务不可达 | 换能开网页的 WiFi 再试 |
| 地图帧捕获失败：渲染面未就绪 | 连续 15 帧抓不到画面 | 重启 App 再导出；仍现发诊断文件 |
| 地图渲染异常：X | 主线程地图操作抛错（已不再闪退） | X 原文发开发者 |
| 导出失败…降到 720p 仍失败 | MediaCodec 硬编两次起不来 | 发两次原因原文 |
| 模型输出被 max_tokens 截断 | 网关输出预算不足 | 减少天数或网关调大上限 |
| CUQPS_HAS_EXCEEDED_THE_LIMIT | 高德 QPS 限流（已自动重试） | 偶发可忽略；持续出现稍等再实测 |
| connection abort（最后阶段「等模型首字节」） | 思考型模型静默期被网关/NAT 掐断 | 已改 SSE 流式；仍现检查网关空闲超时 |

崩溃类问题：设置页 → 底部「导出诊断信息」→ 分享文本文件（含 crash.log 尾部 + 每次导出成败的 export.log 摘要）。

## 当前状态

v1.1——真机导出验收通过；233+ 单元测试全绿；R8 压缩后 release 约 21MB。路线图见 [MILESTONES.md](MILESTONES.md)。

## 文档入口

| 文件 | 内容 |
|---|---|
| [GLOSSARY.md](GLOSSARY.md) | 领域术语表，改模型先改这里 |
| [MILESTONES.md](MILESTONES.md) | 里程碑与验收标准 |
| [docs/adr/](docs/adr/) | 架构决策记录 0001–0007 |

## 许可

Apache License 2.0 —— 见 [LICENSE](LICENSE)。
