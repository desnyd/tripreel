# ADR-0004 AI Provider 抽象与防幻觉铁律

日期：2026-11-23 · 状态：已采纳（Q5 + roadbook-skill 核心教训）

## 决定
`core:ai` 暴露单一接口（v1 实际形态，2026-12 修订回写）：

```kotlin
interface LlmProvider {
    val kind: LlmKind            // DEEPSEEK / OPENAI / ANTHROPIC / OPENAI_COMPAT_CUSTOM
    val supportsVision: Boolean
    suspend fun completeJson(
        system: String, user: String,
        imageBlocks: List<String> = emptyList(),   // base64 JPEG，vision 用
        maxTokens: Int = ..., temperature: Double = ...,
        onEvent: (String) -> Unit = {},            // 连接/流式进度人话回调
    ): String                    // 返回原始文本，调用方 sanitizeToJson 后自行解析
}
```

实现两类覆盖四 kind：`OpenAiCompatProvider`（DeepSeek/OpenAI/自定义 BaseURL 三家共用 OpenAI 兼容协议，参数化差异）+ `AnthropicProvider`。全部 OkHttp 直连 REST（SSE 流式在 postJsonSse 内处理），不引官方 SDK。密钥 Android Keystore 加密存储（BYO Key），每功能（起草/抄作业/视觉文案/打包清单/小票识别）可独立选 provider+model。

## 防幻觉铁律（不可妥协）
1. **LLM 只产文案与结构，不产数字。** 里程/时长/票价/天气一律来自高德或内置规则表，LLM 输出中的数字必须被解析器剥离或替换为工具返回值；每个保留数字带 Provenance。（AI 票价等无法实测的估价允许保留，但必须挂 `Provenance(source="ai-draft", note="AI 估价，购票前核实")`，导出层显示核实提示。）
2. **AI 起草的每个 Stop 必须过 POI 校验硬闸**（高德搜索确认存在→回填坐标），未verified不得进入路线计算；允许留在路书/编辑器但必须显式标「⚠️待定位」。
3. JSON mode + 严格 schema 解析（kotlinx-serialization），解析失败一次自动重试（附错误回喂），再失败则报给用户不硬猜。（已实现：`ItineraryDraftService.generate` 失败后带修复指令回喂重试一次。）
4. 防幻觉 prompt 规则继承旧项目（`<????>\project\web\prompt_builder_web.py` 已抢救清单）：不猜测门票、禁止 ASCII 引号混入中文、"到达前不开玩"时间逻辑。

## 后果
- 换 provider = 加一个类，UI 的"模型选择器"自动出现新选项。
- vision 能力（照片文案生成）作为 capability 标志位；无 vision 的模型自动禁用该功能而非报错。
- 费用可控性：每功能独立选"强模型/快模型"。
