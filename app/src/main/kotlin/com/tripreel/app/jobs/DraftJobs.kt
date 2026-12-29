package com.tripreel.app.jobs

import com.tripreel.app.analytics.FunnelEvent
import com.tripreel.app.di.AppContainer
import com.tripreel.app.notify.Notifier
import com.tripreel.core.ai.brief.TripBrief
import com.tripreel.core.data.pipeline.ItineraryDraftService
import com.tripreel.core.model.newId
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

/**
 * 把失败翻译成用户能行动的话（纯函数，可单测）。
 * 原则：先说「是谁的问题」（Key / 额度 / 网络 / 模型输出），再给下一步，不把 HTTP 状态码甩给人。
 */
data class FriendlyError(
    val title: String,
    val hint: String,
    /** 值得引导去设置（Key 无效、额度、换模型）。 */
    val offerSettings: Boolean,
    /** 值得引导改用手动编排（AI 一时不可用）。网络问题重试即可，不劝人放弃 AI。 */
    val offerManual: Boolean,
) {
    companion object {
        private val AUTH_CODE = Regex("\\b40[13]\\b")
        private val AUTH_WORDS = listOf("unauthorized", "invalid api key", "incorrect api key")
        private val QUOTA_WORDS = listOf("429", "quota", "配额", "rate limit", "限流")
        private val NETWORK_WORDS = listOf("timeout", "timed out", "abort", "unable to resolve", "failed to connect", "connect", "超时", "断开")

        fun from(stage: String, message: String): FriendlyError {
            val m = message.lowercase()
            return when {
                stage == "LLM" && (AUTH_CODE.containsMatchIn(m) || AUTH_WORDS.any { it in m }) ->
                    FriendlyError("AI Key 无效或已过期", "去设置里检查 Key 是否填对、账户是否欠费。", offerSettings = true, offerManual = true)
                stage == "LLM" && QUOTA_WORDS.any { it in m } ->
                    FriendlyError("AI 额度用尽或被限流", "过一会儿再试，或在设置里换一个模型。", offerSettings = true, offerManual = true)
                stage == "LLM" && NETWORK_WORDS.any { it in m } ->
                    FriendlyError("网络不稳，没连上 AI", "检查网络后重试。思考型模型回得慢，也可以换个更快的模型。", offerSettings = true, offerManual = false)
                stage == "LLM" ->
                    FriendlyError("AI 调用失败", message.take(100), offerSettings = true, offerManual = true)
                stage == "PARSE" ->
                    FriendlyError("AI 没按约定格式回答", "重试一次通常就好；反复失败请在设置里换个模型。", offerSettings = true, offerManual = true)
                else ->
                    FriendlyError("保存行程时出错", message.take(100), offerSettings = false, offerManual = false)
            }
        }
    }
}

/**
 * 后台生成行程：生命周期挂在应用上而不是新建页——点「生成」后用户立刻回首页，
 * 完成/失败由首页任务卡呈现（App 在后台则发系统通知）。一次只跑一个。
 * 入库发生在管线最后一步，所以取消或进程被杀都不会留下半成品行程。
 */
class DraftJobs(private val container: AppContainer) {

    sealed interface State {
        data class Running(val title: String, val stage: String, val startedAtMs: Long) : State
        data class Done(val tripId: String, val title: String, val note: String, val hasIssues: Boolean) : State
        data class Failed(val title: String, val error: FriendlyError, val brief: TripBrief) : State
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val _state = MutableStateFlow<State?>(null)
    val state: StateFlow<State?> = _state.asStateFlow()
    private var job: Job? = null

    /** 返回 null = 已开始；否则是不能开始的原因（直接展示给用户）。 */
    fun start(brief: TripBrief): String? {
        if (_state.value is State.Running) return "已经有一个行程在生成，请等它完成或先取消"
        val service = container.draftServiceOrNull() ?: return "还没有配置 AI Key——去设置填 Key，或用「手动编排」自己排"
        val title = titleOf(brief)
        val startedAt = System.currentTimeMillis()
        _state.value = State.Running(title, "准备请求…", startedAt)
        container.funnel.hit(FunnelEvent.Confirmed)
        // 要等一会儿才好：此刻告诉用户「好了会通知你」，通知权限的授权理由最充分
        container.askNotificationPermission()

        job = scope.launch {
            val outcome = try {
                service.generate(
                    ItineraryDraftService.requestFrom(newId("t"), brief),
                    onStage = { stage -> (_state.value as? State.Running)?.let { _state.value = it.copy(stage = stage) } },
                )
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                ItineraryDraftService.Outcome.Failed("STORE", "${e.javaClass.simpleName}: ${e.message?.take(120)}")
            }
            if (outcome is ItineraryDraftService.Outcome.Success) container.funnel.hit(FunnelEvent.DraftOk)
            notifyIfBackground(outcome, title)
            _state.value = when (outcome) {
                is ItineraryDraftService.Outcome.Success -> State.Done(
                    tripId = outcome.tripId,
                    title = title,
                    note = noteOf(outcome),
                    hasIssues = container.amapConfigured() && outcome.unresolved.isNotEmpty(),
                )
                is ItineraryDraftService.Outcome.Failed ->
                    State.Failed(title, FriendlyError.from(outcome.stage, outcome.message), brief)
            }
        }
        return null
    }

    /** 取消 = 没有入库，不留痕迹。 */
    fun cancel() {
        job?.cancel()
        _state.value = null
    }

    /** 用户看过结果后清掉任务卡；运行中的不可清。 */
    fun dismiss() {
        if (_state.value !is State.Running) _state.value = null
    }

    private fun noteOf(ok: ItineraryDraftService.Outcome.Success): String = when {
        !container.amapConfigured() -> "文字版已生成（里程为 AI 估算，配高德 Key 后可核对路线）"
        ok.unresolved.isEmpty() -> "已核对 ${ok.summary.measuredPlanned} 段路线"
        else -> {
            val (suspect, missing) = ok.unresolved.partition { it.foundAs != null }
            listOfNotNull(
                missing.takeIf { it.isNotEmpty() }?.let { "${it.size} 个地点没在高德找到：${it.joinToString("、") { s -> s.name }.take(60)}" },
                suspect.takeIf { it.isNotEmpty() }?.let { "${it.size} 个地点可能找错了：${it.joinToString("、") { s -> s.name }.take(60)}" },
            ).joinToString("；") + "。进去点开带标记的地点确认或重新搜索"
        }
    }

    private fun notifyIfBackground(outcome: ItineraryDraftService.Outcome, title: String) {
        if (container.inForeground || !container.remindersEnabled()) return
        when (outcome) {
            is ItineraryDraftService.Outcome.Success ->
                Notifier.post(container.appCtx, NOTIFY_ID, "行程生成好了", "「$title」已生成，点开看看、拖拽调整。", outcome.tripId)
            is ItineraryDraftService.Outcome.Failed ->
                Notifier.post(container.appCtx, NOTIFY_ID, "行程生成失败", FriendlyError.from(outcome.stage, outcome.message).title + "，点开重试。", null)
        }
    }

    private fun titleOf(b: TripBrief): String {
        val route = listOf(b.origin) + b.via.map { it.name } + listOf(b.destination)
        return route.filter { it.isNotBlank() }.joinToString("→") + " · ${b.days}天"
    }

    private companion object {
        const val NOTIFY_ID = 7100
    }
}
