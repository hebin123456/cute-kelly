package com.quitkelly.app.ui.vm

import android.net.Uri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.quitkelly.app.AppContainer
import com.quitkelly.app.ai.AiMessage
import com.quitkelly.app.ai.Prompts
import com.quitkelly.app.data.AgentEntity
import com.quitkelly.app.data.AttachmentStore
import com.quitkelly.app.data.BuiltInAgents
import com.quitkelly.app.data.ChatMessageEntity
import com.quitkelly.app.data.ChatSessionEntity
import com.quitkelly.app.data.PendingAttachment
import com.quitkelly.app.util.CallAudio
import com.quitkelly.app.util.formatNewsTime
import java.time.LocalDate
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** 尚未与智能体对话时展示的默认推荐提问。 */
val DEFAULT_QUICK_PROMPTS = listOf(
    "用三句话总结今天最重要的财经信息",
    "今天有哪些利好和利空？",
    "对 A 股影响最大的三件事是什么？",
    "帮我梳理今天的投资主线"
)

data class ChatUiState(
    val messages: List<ChatMessageEntity> = emptyList(),
    val sessions: List<ChatSessionEntity> = emptyList(),
    val agents: List<AgentEntity> = emptyList(),
    val currentAgentId: String = BuiltInAgents.DEFAULT_ID,
    val currentSessionId: String? = null,
    val streamingText: String = "",
    val isStreaming: Boolean = false,
    val error: String? = null,
    val hasApiKey: Boolean = true,
    val pendingAttachments: List<PendingAttachment> = emptyList(),
    val importingAttachment: Boolean = false,
    val voiceMode: Boolean = false,
    val autoSpeak: Boolean = true,
    val listening: Boolean = false,
    val voicePartialText: String = "",
    val voiceError: String? = null,
    /** 语音识别致命错误（网络/服务/权限），为真时停止通话自动重听，避免反复闪错。 */
    val voiceErrorFatal: Boolean = false,
    val callActive: Boolean = false,
    val callStatus: String = "",
    val callPhase: CallPhase = CallPhase.IDLE,
    val callElapsedSeconds: Long = 0L,
    val callMuted: Boolean = false,
    val callSpeakerOn: Boolean = false,
    val callSummaryStatus: String? = null,
    val ringStyle: Int = 0,
    /** 本次通话的对话轮次（role to text），用于通话界面滚动展示。 */
    val callDialogue: List<Pair<String, String>> = emptyList(),
    /** 朗读中是否允许说话打断（barge-in）。 */
    val bargeInArmed: Boolean = false,
    /** 根据对话动态生成的推荐提问；首屏或新会话时用默认值。 */
    val quickPrompts: List<String> = DEFAULT_QUICK_PROMPTS,
    /** 本轮可撤回的用户消息 id（最近一条自己发的消息）。 */
    val undoableUserMessageId: Long? = null,
    /** 回复过程中输入并排队等待发送的消息。 */
    val queuedMessages: List<String> = emptyList(),
    /** 回复被用户主动中止（停止生成/插话）时的提示。 */
    val generationStopped: Boolean = false
)

/** 通话阶段：拨号 → 接通中 → 通话中。 */
enum class CallPhase { IDLE, DIALING, CONNECTING, IN_CALL }

@OptIn(ExperimentalCoroutinesApi::class)
class ChatViewModel(private val container: AppContainer) : ViewModel() {

    private val _state = MutableStateFlow(ChatUiState())
    val state: StateFlow<ChatUiState> = _state.asStateFlow()

    /** 语音听写（输入框直接语音输入）的最终结果，一次性事件；UI 收到后回填输入框。 */
    private val _dictationResult = MutableStateFlow<String?>(null)
    val dictationResult: StateFlow<String?> = _dictationResult.asStateFlow()

    private val currentSessionId = MutableStateFlow<String?>(null)

    /** 本次通话的对话记录（用户与智能体轮次），挂断时用于生成小结。 */
    private val callTranscript = mutableListOf<Pair<String, String>>()

    /** 当前正在进行的生成任务，用于停止生成/插话时取消。 */
    private var generationJob: Job? = null

    /** 本轮正在进行的模型请求对应的会话 id，供插话/停止后落库使用。 */
    private var generationSessionId: String? = null

    /** 被中止时已经生成的正文（用于把半成品落库）。 */
    private var partialAnswer = StringBuilder()

    /** 当前正在朗读的文本（归一化），用于 barge-in 时区分用户插话与 TTS 回声。 */
    private var speakingText = ""
    private fun normalizeForMatch(text: String): String =
        text.replace(Regex("[，。！？、；：,.!?;:\\s#*\\-`|]"), "")

    init {
        viewModelScope.launch {
            container.database.chatSessionDao().allFlow().collect { sessions ->
                _state.update { it.copy(sessions = sessions) }
            }
        }
        viewModelScope.launch {
            container.database.agentDao().allFlow().collect { agents ->
                _state.update { it.copy(agents = agents) }
            }
        }
        viewModelScope.launch {
            val agentDao = container.database.agentDao()
            BuiltInAgents.ensure(agentDao)
            val savedId = container.settings.snapshot().currentAgentId
            val savedAgentId = if (agentDao.byId(savedId) != null) {
                savedId
            } else {
                BuiltInAgents.DEFAULT_ID
            }
            val latest = container.database.chatSessionDao().latestForAgent(savedAgentId)
            val id = latest?.id ?: createSessionInternal(savedAgentId)
            currentSessionId.value = id
            _state.update {
                it.copy(
                    currentSessionId = id,
                    currentAgentId = savedAgentId
                )
            }
        }
        viewModelScope.launch {
            currentSessionId
                .filterNotNull()
                .flatMapLatest { id -> container.database.chatDao().messagesFlow(id) }
                .collect { messages ->
                    _state.update { it.copy(messages = messages) }
                }
        }
        viewModelScope.launch {
            _state.update { it.copy(hasApiKey = container.secretStore.apiKey().isNotBlank()) }
        }
        viewModelScope.launch {
            container.speechInput.state.collect { voice ->
                _state.update {
                    it.copy(
                        listening = voice.listening,
                        voicePartialText = voice.partialText,
                        voiceError = voice.error,
                        voiceErrorFatal = voice.errorFatal
                    )
                }
                val s = _state.value
                // Barge-in：朗读期间用户开口（识别到非回声的文字），立即停止朗读转入聆听
                if (s.callActive && s.callPhase == CallPhase.IN_CALL && !s.callMuted &&
                    s.bargeInArmed && voice.partialText.length >= 2 &&
                    !isEchoOfSpeech(voice.partialText)
                ) {
                    container.speechPlayer.stop()
                    speakingText = ""
                    _state.update {
                        it.copy(
                            bargeInArmed = false,
                            callStatus = "正在聆听…",
                            voicePartialText = ""
                        )
                    }
                    // 识别会话继续，用户说完会通过 onResult 自动发送；这里不再重启识别
                }
                // 通话中识别失败（没听清/超时）时，稍后自动重新聆听，保持通话连续；
                // 网络/服务等致命错误不再重试，避免错误提示无限闪现
                if (_state.value.callActive && _state.value.callPhase == CallPhase.IN_CALL &&
                    !_state.value.callMuted && !_state.value.bargeInArmed &&
                    voice.error != null && !voice.errorFatal && !container.speechInput.isActive) {
                    scheduleRelisten(delayMs = 900)
                }
            }
        }
        // 通话中：AI 回复朗读完成后自动进入下一次聆听，形成连续对话
        container.speechPlayer.onFinished = {
            val s = _state.value
            if (s.callActive && s.callPhase == CallPhase.IN_CALL &&
                !s.callMuted && !s.isStreaming && !s.voiceErrorFatal) {
                if (s.bargeInArmed) {
                    // 朗读时已开启识别（barge-in）：正常读完说明用户没插话，
                    // 清掉标记；若识别仍在监听则复用，否则重新聆听。
                    speakingText = ""
                    _state.update { it.copy(bargeInArmed = false) }
                    if (!container.speechInput.isActive) scheduleRelisten(delayMs = 350)
                } else {
                    scheduleRelisten(delayMs = 350)
                }
            }
        }
    }

    /** 判断识别到的文字是否只是当前 TTS 朗读内容的回声（前若干字重合）。 */
    private fun isEchoOfSpeech(partial: String): Boolean {
        if (speakingText.isBlank()) return false
        val p = normalizeForMatch(partial)
        if (p.length < 3) return false
        val sample = p.take(minOf(6, p.length))
        return speakingText.contains(sample)
    }

    /** 通话中延迟后重新开始聆听（带防重入）。 */
    private fun scheduleRelisten(delayMs: Long) {
        viewModelScope.launch {
            delay(delayMs)
            val s = _state.value
            if (s.callActive && !s.callMuted && s.callPhase == CallPhase.IN_CALL &&
                !s.isStreaming && !container.speechInput.isActive) {
                container.speechInput.clearError()
                _state.update {
                    it.copy(callStatus = "正在聆听…", voiceError = null, voiceErrorFatal = false)
                }
                container.speechInput.start { text -> send(text) }
            }
        }
    }

    fun toggleVoiceMode() {
        val next = !_state.value.voiceMode
        if (!next) container.speechInput.stop()
        _state.update { it.copy(voiceMode = next) }
    }

    /** 进入语音通话：模拟真实拨号流程（拨号音 → 接通中 → 问候 → 开始聆听）。 */
    fun startCall() {
        if (_state.value.isStreaming || _state.value.callActive) return
        if (container.secretStore.apiKey().isBlank()) {
            _state.update {
                it.copy(
                    error = "请先配置 DeepSeek API Key 再拨打电话",
                    hasApiKey = false
                )
            }
            return
        }
        container.speechPlayer.stop()
        container.speechInput.stop()
        container.speechInput.clearError()

        callTranscript.clear()
        callTimerJob?.cancel()
        _state.update {
            it.copy(
                callActive = true,
                callDialogue = emptyList(),
                voiceMode = true,
                autoSpeak = true,
                callPhase = CallPhase.DIALING,
                callStatus = "正在拨打…",
                callElapsedSeconds = 0L,
                callMuted = false,
                callSpeakerOn = false,
                callSummaryStatus = null,
                ringStyle = _state.value.ringStyle
            )
        }
        container.callAudio.enterCallMode()
        container.callAudio.playDialTone()

        callTimerJob = viewModelScope.launch {
            // 拨号音
            delay(1300)
            if (!_state.value.callActive) return@launch
            container.callAudio.playRingBack(_state.value.ringStyle)
            _state.update {
                it.copy(callPhase = CallPhase.CONNECTING, callStatus = "正在接通…")
            }
            // 等待接通
            delay(1700)
            if (!_state.value.callActive) return@launch
            container.callAudio.stopTone()
            container.callAudio.playConnectedBeep()
            _state.update {
                it.copy(callPhase = CallPhase.IN_CALL, callStatus = "正在聆听…")
            }
            // 智能体问候语，读完自动进入聆听
            val name = _state.value.agents.firstOrNull { it.id == _state.value.currentAgentId }?.name
                ?: "凯小丽"
            container.speechPlayer.speak("call:greeting", "您好，我是$name，请讲。")
            // 启动通话计时
            startCallTimer()
        }
    }

    /** 挂断通话：停止一切通话资源并复位；有对话时异步生成小结存入记忆库。 */
    fun endCall() {
        val hadConversation = callTranscript.isNotEmpty()
        callTimerJob?.cancel()
        container.callAudio.release()
        container.speechInput.stop()
        container.speechPlayer.stop()
        speakingText = ""
        _state.update {
            it.copy(
                callActive = false,
                callPhase = CallPhase.IDLE,
                voiceMode = false,
                listening = false,
                voicePartialText = "",
                voiceError = null,
                voiceErrorFatal = false,
                callStatus = "",
                callMuted = false,
                callSpeakerOn = false,
                bargeInArmed = false,
                callSummaryStatus = if (hadConversation) "正在生成通话小结…" else null
            )
        }
        if (hadConversation) {
            generateCallSummary()
        }
    }

    /** 切换来电铃声样式并即时试听。 */
    fun cycleRingStyle() {
        val next = (_state.value.ringStyle + 1) % CallAudio.RING_STYLE_COUNT
        _state.update { it.copy(ringStyle = next) }
        container.callAudio.previewRing(next)
    }

    /** 根据本次通话内容生成小结并存入记忆库。 */
    private fun generateCallSummary() {
        viewModelScope.launch {
            val transcriptSnapshot = callTranscript.toList()
            val agentName = _state.value.agents.firstOrNull { it.id == _state.value.currentAgentId }?.name
                ?: "凯小丽"
            val apiKey = container.secretStore.apiKey()
            if (apiKey.isBlank()) {
                _state.update { it.copy(callSummaryStatus = "通话小结未生成：未配置 API Key") }
                return@launch
            }
            val dialogue = buildString {
                transcriptSnapshot.forEachIndexed { index, (role, content) ->
                    append(if (role == "user") "我" else agentName)
                    append("：").append(content.take(600)).appendLine()
                }
            }
            _state.update { it.copy(callSummaryStatus = "正在生成通话小结…") }
            val summaryResult = runCatching {
                container.deepSeekClient.complete(
                    apiKey = apiKey,
                    model = container.settings.snapshot().model,
                    messages = listOf(
                        AiMessage(
                            "system",
                            "你是会议纪要助手。请把下面这段语音通话整理成简洁的中文小结：先用一句话概括主题，再分条列出关键结论、待办事项（如有）和需要记住的重要信息（数字、日期、姓名、决定）。不要编造原文没有的内容。控制在 300 字以内。"
                        ),
                        AiMessage("user", dialogue)
                    ),
                    temperature = 0.2,
                    disableThinking = true
                )
            }
            val summary = summaryResult.getOrElse {
                "（自动生成小结失败：${it.message ?: "未知错误"}）"
            }
            val saved = container.memoryRepository.addCallSummary(agentName, summary, dialogue)
            val status = if (saved.isSuccess) {
                "通话小结已存入记忆库"
            } else {
                "小结已生成，但存入记忆库失败：${saved.exceptionOrNull()?.message ?: "未知错误"}"
            }
            _state.update { it.copy(callSummaryStatus = status) }
        }
    }

    fun dismissCallSummaryStatus() {
        _state.update { it.copy(callSummaryStatus = null) }
    }

    /** 通话计时（每秒更新）。 */
    private var callTimerJob: kotlinx.coroutines.Job? = null
    private fun startCallTimer() {
        callTimerJob = viewModelScope.launch {
            while (_state.value.callActive && _state.value.callPhase == CallPhase.IN_CALL) {
                delay(1000)
                _state.update { it.copy(callElapsedSeconds = it.callElapsedSeconds + 1) }
            }
        }
    }

    /** 通话中静音：停止识别；取消静音时恢复聆听。 */
    fun toggleMute() {
        val next = !_state.value.callMuted
        if (next) {
            container.speechInput.stop()
        } else if (_state.value.callActive && _state.value.callPhase == CallPhase.IN_CALL) {
            scheduleRelisten(delayMs = 200)
        }
        _state.update { it.copy(callMuted = next) }
    }

    /** 切换免提/听筒。 */
    fun toggleSpeaker() {
        val next = !_state.value.callSpeakerOn
        container.callAudio.setSpeaker(next)
        _state.update { it.copy(callSpeakerOn = next) }
    }

    fun toggleAutoSpeak() {
        _state.update { it.copy(autoSpeak = !it.autoSpeak) }
    }

    /** 开始语音输入，识别成功后自动发送。权限由 UI 层申请后调用此方法。 */
    fun startVoiceInput() {
        if (_state.value.isStreaming) return
        container.speechInput.clearError()
        container.speechInput.start { text -> send(text) }
    }

    /**
     * 输入框直接语音输入（听写）：识别结果只回填输入框，不自动发送，方便用户先确认/再编辑。
     * 权限由 UI 层申请后调用。
     */
    fun startDictation() {
        if (_state.value.isStreaming || _state.value.callActive) return
        container.speechInput.clearError()
        _dictationResult.value = null
        container.speechInput.start { text -> _dictationResult.value = text }
    }

    /** UI 消费掉听写结果，避免重复回填。 */
    fun consumeDictation() {
        _dictationResult.value = null
    }

    fun stopVoiceInput() {
        container.speechInput.stop()
    }

    fun dismissVoiceError() {
        container.speechInput.clearError()
    }

    fun refreshKeyState() {
        _state.update { it.copy(hasApiKey = container.secretStore.apiKey().isNotBlank()) }
    }

    fun newSession() {
        if (_state.value.isStreaming) return
        viewModelScope.launch {
            val id = createSessionInternal(_state.value.currentAgentId)
            currentSessionId.value = id
            _state.update {
                it.copy(
                    currentSessionId = id,
                    messages = emptyList(),
                    pendingAttachments = emptyList(),
                    error = null,
                    quickPrompts = DEFAULT_QUICK_PROMPTS,
                    undoableUserMessageId = null,
                    queuedMessages = emptyList(),
                    generationStopped = false
                )
            }
        }
    }

    fun selectSession(id: String) {
        if (_state.value.isStreaming || id == _state.value.currentSessionId) return
        val agentId = _state.value.sessions.firstOrNull { it.id == id }?.agentId
            ?: _state.value.currentAgentId
        currentSessionId.value = id
        _state.update {
            it.copy(
                currentSessionId = id,
                currentAgentId = agentId,
                messages = emptyList(),
                pendingAttachments = emptyList(),
                error = null,
                quickPrompts = DEFAULT_QUICK_PROMPTS,
                undoableUserMessageId = null,
                queuedMessages = emptyList(),
                generationStopped = false
            )
        }
    }

    fun selectAgent(agentId: String) {
        if (_state.value.isStreaming) return
        if (agentId == _state.value.currentAgentId) return
        if (_state.value.agents.none { it.id == agentId }) return
        viewModelScope.launch {
            switchAgent(agentId)
        }
    }

    fun saveAgent(
        id: String?,
        emoji: String,
        name: String,
        description: String,
        systemPrompt: String
    ) {
        val trimmedName = name.trim().take(20)
        val trimmedPrompt = systemPrompt.trim().take(2000)
        if (trimmedName.isBlank() || trimmedPrompt.isBlank()) return
        val trimmedEmoji = emoji.trim().take(4).ifBlank { "🤖" }
        val trimmedDescription = description.trim().take(60)
        viewModelScope.launch {
            val dao = container.database.agentDao()
            val existing = id?.let { dao.byId(it) }
            if (existing?.isBuiltIn == true) return@launch
            val now = System.currentTimeMillis()
            val agent = if (existing != null) {
                existing.copy(
                    emoji = trimmedEmoji,
                    name = trimmedName,
                    description = trimmedDescription,
                    systemPrompt = trimmedPrompt,
                    updatedAt = now
                )
            } else {
                AgentEntity(
                    id = UUID.randomUUID().toString(),
                    name = trimmedName,
                    emoji = trimmedEmoji,
                    description = trimmedDescription,
                    systemPrompt = trimmedPrompt,
                    isBuiltIn = false,
                    sortOrder = 100,
                    createdAt = now,
                    updatedAt = now
                )
            }
            dao.upsert(agent)
            if (existing == null) {
                switchAgent(agent.id)
            }
        }
    }

    fun deleteAgent(agent: AgentEntity) {
        if (agent.isBuiltIn) return
        viewModelScope.launch {
            container.database.agentDao().deleteCustom(agent.id)
            container.database.chatSessionDao()
                .reassignAgent(agent.id, BuiltInAgents.DEFAULT_ID)
            if (_state.value.currentAgentId == agent.id) {
                container.settings.setCurrentAgentId(BuiltInAgents.DEFAULT_ID)
                _state.update { it.copy(currentAgentId = BuiltInAgents.DEFAULT_ID) }
            }
        }
    }

    fun renameSession(id: String, title: String) {
        val trimmed = title.trim().take(30)
        if (trimmed.isBlank()) return
        viewModelScope.launch {
            val dao = container.database.chatSessionDao()
            dao.byId(id)?.let { session ->
                dao.upsert(session.copy(title = trimmed))
            }
        }
    }

    fun deleteSession(id: String) {
        if (_state.value.isStreaming) return
        viewModelScope.launch {
            val wasCurrent = _state.value.currentSessionId == id
            container.database.chatDao().clearSession(id)
            container.database.chatSessionDao().delete(id)
            if (wasCurrent) {
                val next = container.database.chatSessionDao()
                    .latestForAgent(_state.value.currentAgentId)
                val nextId = next?.id
                    ?: createSessionInternal(_state.value.currentAgentId)
                currentSessionId.value = nextId
                _state.update {
                    it.copy(
                        currentSessionId = nextId,
                        messages = emptyList(),
                        pendingAttachments = emptyList()
                    )
                }
            }
        }
    }

    fun addImages(uris: List<Uri>) {
        if (uris.isEmpty() || _state.value.importingAttachment) return
        val remaining = AttachmentStore.MAX_ATTACHMENTS - _state.value.pendingAttachments.size
        if (remaining <= 0) {
            _state.update {
                it.copy(error = "每条消息最多添加 ${AttachmentStore.MAX_ATTACHMENTS} 个附件")
            }
            return
        }
        viewModelScope.launch {
            _state.update { it.copy(importingAttachment = true, error = null) }
            val results = container.attachmentStore.importImages(uris.take(remaining))
            val imported = results.mapNotNull { it.getOrNull() }
            val failure = results.firstNotNullOfOrNull { it.exceptionOrNull()?.message }
            _state.update {
                it.copy(
                    pendingAttachments = it.pendingAttachments + imported,
                    importingAttachment = false,
                    error = failure ?: if (uris.size > remaining) {
                        "最多添加 ${AttachmentStore.MAX_ATTACHMENTS} 个附件，多余的已忽略"
                    } else {
                        null
                    }
                )
            }
        }
    }

    fun addFile(uri: Uri) {
        if (_state.value.importingAttachment) return
        if (_state.value.pendingAttachments.size >= AttachmentStore.MAX_ATTACHMENTS) {
            _state.update {
                it.copy(error = "每条消息最多添加 ${AttachmentStore.MAX_ATTACHMENTS} 个附件")
            }
            return
        }
        viewModelScope.launch {
            _state.update { it.copy(importingAttachment = true, error = null) }
            val result = container.attachmentStore.importFile(uri)
            val imported = result.getOrNull()
            val failure = result.exceptionOrNull()
            _state.update { current ->
                current.copy(
                    pendingAttachments = if (imported != null) {
                        current.pendingAttachments + imported
                    } else {
                        current.pendingAttachments
                    },
                    importingAttachment = false,
                    error = failure?.message
                )
            }
        }
    }

    fun removeAttachment(id: String) {
        _state.update { current ->
            current.copy(pendingAttachments = current.pendingAttachments.filterNot { it.id == id })
        }
    }

    /** 用户主动中止的生成方式。 */
    private enum class StopReason { NONE, USER_STOP, INTERRUPT, RECALL }
    private var stopReason = StopReason.NONE
    private var pendingInterruptText: String? = null

    /** 停止生成：取消当前请求，把已生成的部分正文落库。 */
    fun stopGeneration() {
        if (!_state.value.isStreaming) return
        stopReason = StopReason.USER_STOP
        generationJob?.cancel()
    }

    /**
     * 插话：立即中止当前回复，并把新输入作为下一条消息发送。
     * 若当前没有在回复，则等同于普通发送。
     */
    fun interruptWith(input: String) {
        val text = input.trim()
        if (text.isBlank()) return
        if (!_state.value.isStreaming) {
            send(text)
            return
        }
        pendingInterruptText = text
        stopReason = StopReason.INTERRUPT
        generationJob?.cancel()
    }

    /** 把输入加入队列，等待当前回复完成后自动依次发送。 */
    fun queueMessage(input: String) {
        val text = input.trim()
        if (text.isBlank() || text.length > 2000) return
        _state.update { it.copy(queuedMessages = it.queuedMessages + text) }
    }

    fun removeQueued(index: Int) {
        _state.update { it.copy(queuedMessages = it.queuedMessages.filterIndexed { i, _ -> i != index }) }
    }

    fun clearQueue() {
        _state.update { it.copy(queuedMessages = emptyList()) }
    }

    fun dismissGenerationStopped() {
        _state.update { it.copy(generationStopped = false) }
    }

    /** 撤回最近一条自己发的消息（连同其后 AI 的回复）。 */
    fun recallMessage() {
        val uid = _state.value.undoableUserMessageId ?: return
        val sessionId = _state.value.currentSessionId ?: return
        if (_state.value.isStreaming && generationJob?.isActive == true) {
            stopReason = StopReason.RECALL
            generationJob?.cancel()
        } else {
            viewModelScope.launch {
                container.database.chatDao().deleteFrom(sessionId, uid)
                _state.update {
                    it.copy(undoableUserMessageId = null, error = null, generationStopped = false)
                }
            }
        }
    }

    fun send(input: String) {
        val text = input.trim()
        val pending = _state.value.pendingAttachments
        if ((text.isEmpty() && pending.isEmpty()) || _state.value.isStreaming) return
        if (_state.value.importingAttachment) return

        val sessionId = _state.value.currentSessionId
        if (sessionId == null) {
            _state.update { it.copy(error = "会话初始化中，请稍后再试") }
            return
        }

        val apiKey = container.secretStore.apiKey()
        if (apiKey.isBlank()) {
            _state.update {
                it.copy(error = "请先在设置中配置 DeepSeek API Key", hasApiKey = false)
            }
            return
        }

        // 新一轮生成：重置中止标记与缓冲
        stopReason = StopReason.NONE
        pendingInterruptText = null
        generationSessionId = sessionId
        partialAnswer = StringBuilder()

        generationJob = viewModelScope.launch {
            val myJob = coroutineContext[Job]
            var userMessageId: Long = -1L
            _state.update {
                it.copy(
                    isStreaming = true,
                    streamingText = "",
                    error = null,
                    hasApiKey = true,
                    generationStopped = false,
                    callStatus = if (it.callActive) "思考中…" else it.callStatus
                )
            }
            try {
                val dao = container.database.chatDao()
                val history = dao.recent(sessionId, 20).sortedBy { it.createdAt }
                val attachmentsJson = container.attachmentStore.toJson(pending)
                userMessageId = dao.insert(
                    ChatMessageEntity(
                        role = "user",
                        content = text,
                        createdAt = System.currentTimeMillis(),
                        attachmentsJson = attachmentsJson,
                        sessionId = sessionId
                    )
                )
                _state.update { it.copy(undoableUserMessageId = userMessageId) }
                if (_state.value.callActive && text.isNotBlank()) {
                    callTranscript.add("user" to text)
                    _state.update { it.copy(callDialogue = callTranscript.toList()) }
                }
                touchSession(sessionId, text, pending)
                _state.update { it.copy(pendingAttachments = emptyList()) }

                val settings = container.settings.snapshot()
                val today = LocalDate.now()
                val digest = container.database.digestDao().byDate(today.toString())
                    ?: container.database.digestDao().latest()
                val news = container.newsRepository.forDate(today)
                    .ifEmpty { container.newsRepository.recent(15) }
                val headlines = news.take(15).joinToString("\n") { item ->
                    "- ${formatNewsTime(item.publishedAt, item.timeApproximate)}【${item.source}】${item.title.take(90)}"
                }
                val imageUrls = container.attachmentStore.buildImageDataUrls(pending)
                val attachmentText = container.attachmentStore.buildTextContext(pending)

                val promptText = buildString {
                    if (text.isNotBlank()) append(text)
                    if (attachmentText.isNotBlank()) {
                        if (isNotEmpty()) appendLine().appendLine()
                        append(attachmentText.trim())
                    }
                    if (isEmpty()) append("请分析我发送的附件。")
                }

                val session = container.database.chatSessionDao().byId(sessionId)
                val agentId = session?.agentId ?: _state.value.currentAgentId
                val agent = container.database.agentDao().byId(agentId)
                    ?: container.database.agentDao().byId(BuiltInAgents.DEFAULT_ID)
                val persona = agent?.systemPrompt ?: BuiltInAgents.DEFAULT_PERSONA

                val memoryContext = runCatching {
                    container.memoryRepository.buildMemoryContext(text)
                }.getOrDefault("")

                val messages = buildList {
                    add(
                        AiMessage(
                            "system",
                            Prompts.chatSystem(
                                persona = persona,
                                date = today.toString(),
                                digestDate = digest?.date,
                                digest = digest?.content,
                                headlines = headlines,
                                memoryContext = memoryContext
                            )
                        )
                    )
                    history.forEach { message ->
                        val attachments = container.attachmentStore.fromJson(message.attachmentsJson)
                        val content = if (attachments.isEmpty()) {
                            message.content
                        } else {
                            buildString {
                                if (message.content.isNotBlank()) {
                                    append(message.content).appendLine().appendLine()
                                }
                                append("【已发送附件：")
                                append(attachments.joinToString("、") { it.name })
                                append("】")
                            }
                        }
                        add(AiMessage(message.role, content))
                    }
                    add(AiMessage("user", promptText, imageUrls))
                }

                val builder = partialAnswer
                container.deepSeekClient.stream(apiKey, settings.model, messages).collect { delta ->
                    builder.append(delta)
                    _state.update { it.copy(streamingText = visibleStreamText(builder.toString())) }
                }

                // 正常完成
                val (answer, suggestions) = parseAnswer(builder.toString())
                if (answer.isBlank()) throw IllegalStateException("模型没有返回内容")
                if (!suggestions.isNullOrEmpty()) {
                    _state.update { it.copy(quickPrompts = suggestions) }
                }
                if (_state.value.callActive) {
                    callTranscript.add("assistant" to answer)
                    _state.update { it.copy(callDialogue = callTranscript.toList()) }
                }
                val assistantId = dao.insert(
                    ChatMessageEntity(
                        role = "assistant",
                        content = answer,
                        createdAt = System.currentTimeMillis(),
                        sessionId = sessionId
                    )
                )
                container.database.chatSessionDao().byId(sessionId)?.let { session ->
                    container.database.chatSessionDao().upsert(
                        session.copy(updatedAt = System.currentTimeMillis())
                    )
                }
                _state.update { it.copy(isStreaming = false, streamingText = "") }

                if (_state.value.voiceMode && _state.value.autoSpeak) {
                    if (_state.value.callActive && !_state.value.callMuted) {
                        speakingText = normalizeForMatch(answer)
                        _state.update {
                            it.copy(callStatus = "回答中…（可直接插话）", bargeInArmed = true)
                        }
                        container.speechInput.clearError()
                        container.speechInput.start { text -> send(text) }
                    } else if (_state.value.callActive) {
                        _state.update { it.copy(callStatus = "回答中…") }
                    }
                    container.speechPlayer.speak("chat:$assistantId", answer)
                }

                // 当前回复完成后，自动发送队列中的下一条
                val nextQueued = _state.value.queuedMessages.firstOrNull()
                if (!nextQueued.isNullOrBlank()) {
                    _state.update { it.copy(queuedMessages = it.queuedMessages.drop(1)) }
                    send(nextQueued)
                }
            } catch (ce: CancellationException) {
                // 用户主动中止：在非取消上下文中完成落库与状态复位
                withContext(NonCancellable) {
                    val reason = stopReason
                    stopReason = StopReason.NONE
                    val dao = container.database.chatDao()
                    when (reason) {
                        StopReason.RECALL -> {
                            if (userMessageId > 0) dao.deleteFrom(sessionId, userMessageId)
                            _state.update {
                                it.copy(
                                    isStreaming = false,
                                    streamingText = "",
                                    undoableUserMessageId = null,
                                    generationStopped = false,
                                    bargeInArmed = false,
                                    callStatus = if (it.callActive) "正在聆听…" else it.callStatus
                                )
                            }
                        }
                        StopReason.USER_STOP, StopReason.INTERRUPT -> {
                            val (answer, _) = parseAnswer(partialAnswer.toString())
                            if (answer.isNotBlank()) {
                                val marker = if (reason == StopReason.USER_STOP) {
                                    "\n\n（已停止生成）"
                                } else {
                                    "\n\n（已插话中止）"
                                }
                                dao.insert(
                                    ChatMessageEntity(
                                        role = "assistant",
                                        content = answer + marker,
                                        createdAt = System.currentTimeMillis(),
                                        sessionId = sessionId
                                    )
                                )
                            }
                            _state.update {
                                it.copy(
                                    isStreaming = false,
                                    streamingText = "",
                                    generationStopped = reason == StopReason.USER_STOP,
                                    bargeInArmed = false,
                                    callStatus = if (it.callActive) "正在聆听…" else it.callStatus
                                )
                            }
                            if (_state.value.callActive) scheduleRelisten(delayMs = 500)
                            // 停止后当前回复已结束，继续发送排队中的下一条
                            val nextQueued = _state.value.queuedMessages.firstOrNull()
                            if (reason == StopReason.USER_STOP && !nextQueued.isNullOrBlank()) {
                                _state.update { it.copy(queuedMessages = it.queuedMessages.drop(1)) }
                                send(nextQueued)
                            }
                        }
                        StopReason.NONE -> {
                            _state.update {
                                it.copy(
                                    isStreaming = false,
                                    streamingText = "",
                                    bargeInArmed = false
                                )
                            }
                        }
                    }
                    // 插话：状态已复位，立即发送新输入
                    val next = pendingInterruptText
                    pendingInterruptText = null
                    if (reason == StopReason.INTERRUPT && !next.isNullOrBlank()) {
                        send(next)
                    }
                }
            } catch (t: Throwable) {
                _state.update {
                    it.copy(
                        isStreaming = false,
                        streamingText = "",
                        error = t.message ?: "请求失败，请稍后重试"
                    )
                }
                if (_state.value.callActive) scheduleRelisten(delayMs = 1200)
            } finally {
                // 插话/排队已经启动了新一轮 send，不要覆盖新的 job 引用
                if (generationJob === myJob) generationJob = null
            }
        }
    }

    /** 队列里的下一条（供 UI 展示数量用）。 */
    fun queuedCount(): Int = _state.value.queuedMessages.size

    fun clearChat() {
        if (_state.value.isStreaming) return
        val sessionId = _state.value.currentSessionId ?: return
        viewModelScope.launch {
            container.database.chatDao().clearSession(sessionId)
            container.database.chatSessionDao().byId(sessionId)?.let { session ->
                container.database.chatSessionDao().upsert(
                    session.copy(title = DEFAULT_TITLE, updatedAt = System.currentTimeMillis())
                )
            }
            _state.update {
                it.copy(
                    error = null,
                    pendingAttachments = emptyList(),
                    quickPrompts = DEFAULT_QUICK_PROMPTS,
                    undoableUserMessageId = null,
                    queuedMessages = emptyList(),
                    generationStopped = false
                )
            }
        }
    }

    fun dismissError() {
        _state.update { it.copy(error = null) }
    }

    private suspend fun switchAgent(agentId: String) {
        container.settings.setCurrentAgentId(agentId)
        val latest = container.database.chatSessionDao().latestForAgent(agentId)
        val id = latest?.id ?: createSessionInternal(agentId)
        currentSessionId.value = id
        _state.update {
            it.copy(
                currentAgentId = agentId,
                currentSessionId = id,
                messages = emptyList(),
                pendingAttachments = emptyList(),
                error = null,
                quickPrompts = DEFAULT_QUICK_PROMPTS,
                undoableUserMessageId = null,
                queuedMessages = emptyList(),
                generationStopped = false
            )
        }
    }

    private suspend fun createSessionInternal(
        agentId: String = BuiltInAgents.DEFAULT_ID
    ): String {
        val id = UUID.randomUUID().toString()
        val now = System.currentTimeMillis()
        container.database.chatSessionDao().upsert(
            ChatSessionEntity(
                id = id,
                title = DEFAULT_TITLE,
                createdAt = now,
                updatedAt = now,
                agentId = agentId
            )
        )
        return id
    }

    private suspend fun touchSession(
        sessionId: String,
        text: String,
        attachments: List<PendingAttachment>
    ) {
        val dao = container.database.chatSessionDao()
        val session = dao.byId(sessionId) ?: return
        val title = if (session.title == DEFAULT_TITLE) {
            val fromText = text.trim().replace(Regex("\\s+"), " ").take(20)
            val fromAttachment = attachments.firstOrNull()?.name
                ?.substringBeforeLast('.')
                ?.take(20)
                .orEmpty()
            fromText.ifBlank { fromAttachment }.ifBlank { DEFAULT_TITLE }
        } else {
            session.title
        }
        dao.upsert(session.copy(title = title, updatedAt = System.currentTimeMillis()))
    }

    companion object {
        private const val DEFAULT_TITLE = "新对话"
        private val RECOMMEND_REGEX = Regex(
            """<推荐[^>]*>\s*([\s\S]*?)\s*</推荐[^>]*>""",
            RegexOption.IGNORE_CASE
        )

        /**
         * 从模型回复中剥离 <推荐提问> 块。
         * @return Pair(正文, 解析出的推荐问题列表)；没有标记块时问题列表为 null。
         */
        fun parseAnswer(raw: String): Pair<String, List<String>?> {
            val match = RECOMMEND_REGEX.find(raw) ?: return raw.trim() to null
            val body = raw.replaceRange(match.range, "").trim()
            val prompts = match.groupValues[1]
                .lines()
                .map { it.trim() }
                .map { line -> line.replace(Regex("""^\s*(?:\d+[.、)]|[-•*])\s*"""), "").trim() }
                .filter { it.length in 2..60 }
                .distinct()
                .take(4)
            return body to prompts.ifEmpty { null }
        }

        /** 流式输出时隐藏尚未闭合的推荐标记，避免标记块裸露在屏幕上。 */
        fun visibleStreamText(raw: String): String {
            val idx = raw.indexOf("<推荐")
            return (if (idx >= 0) raw.substring(0, idx) else raw).trim()
        }

        fun factory(container: AppContainer): ViewModelProvider.Factory = viewModelFactory {
            initializer { ChatViewModel(container) }
        }
    }
}
