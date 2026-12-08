package com.quitkelly.app.util

import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

data class VoiceInputState(
    val listening: Boolean = false,
    val partialText: String = "",
    val error: String? = null,
    /** 网络/服务/权限等错误：重试无意义，通话侧应停止自动重听。 */
    val errorFatal: Boolean = false
)

/**
 * 封装系统语音识别（中文），把说话内容转成文字。
 * 需要在主线程创建与调用；调用方负责 RECORD_AUDIO 权限。
 */
class SpeechInput(context: Context) {

    private val appContext = context.applicationContext
    private val _state = MutableStateFlow(VoiceInputState())
    val state: StateFlow<VoiceInputState> = _state.asStateFlow()

    private var recognizer: SpeechRecognizer? = null
    private var onResult: ((String) -> Unit)? = null
    /** 本地监听标志，比 state/listening 更及时，用于防止重复 start 触发 ERROR_CLIENT(5)。 */
    private var running = false
    /** 会话代号：每次 start 递增，回调里只接受当前代号，忽略被停止的旧会话迟到的回调。 */
    private var generation = 0

    /** 识别引擎模式：不同设备可用的引擎不同（系统默认 / 在线 / 离线），自动探测哪种可用。 */
    private enum class EngineMode { DEFAULT, ONLINE, OFFLINE }
    /** 探测顺序；某模式识别成功后会被提到最前，下次优先使用，避免每次都重新探测。 */
    private val engineModes = mutableListOf(EngineMode.DEFAULT, EngineMode.ONLINE, EngineMode.OFFLINE)
    private var engineModeIndex = 0
    private val engineMode: EngineMode get() = engineModes[engineModeIndex]
    private val mainHandler = android.os.Handler(android.os.Looper.getMainLooper())

    val available: Boolean
        get() = runCatching { SpeechRecognizer.isRecognitionAvailable(appContext) }
            .getOrDefault(false)

    /** 是否有一个识别会话正在进行。比 state.listening 更可靠：
     *  用户说完(onEndOfSpeech)到出结果(onResults)之间仍算“进行中”，
     *  调用方据此判断是否真的需要重新聆听，避免在出结果前误重启丢掉话音。 */
    val isActive: Boolean get() = running

    fun start(onResult: (String) -> Unit) {
        // 防重入：若已有识别会话正在进行，只替换结果回调，**绝不重启**。
        // 重启会 generation++ 并把正在处理的 onResults 当作旧会话丢弃，
        // 这正是“说半天没有输入”的根因——用户说的话在出结果前被打断。
        // 通话 barge-in / 朗读完成 / 错误重听都可能与用户说话重叠，必须复用会话。
        if (running) {
            this.onResult = onResult
            return
        }
        startInternal(onResult)
    }

    /** 真正启动一次识别会话（调用前须确保未在 running）。 */
    private fun startInternal(onResult: (String) -> Unit) {
        val myGen = ++generation
        this.onResult = onResult
        _state.value = VoiceInputState(listening = true)
        // 每次启动都解绑旧 listener 再重设，避免系统识别服务在多次 start 后回调错乱
        recognizer?.setRecognitionListener(null)

        val recognizer = recognizer ?: SpeechRecognizer.createSpeechRecognizer(appContext).also {
            recognizer = it
        }
        recognizer.setRecognitionListener(object : RecognitionListener {
            // 旧会话（已 start 了新一次）的迟到回调一律忽略，防止状态串台
            private fun stale() = myGen != generation

            override fun onReadyForSpeech(params: Bundle?) {
                if (stale()) return
                _state.value = VoiceInputState(listening = true)
            }

            override fun onBeginningOfSpeech() = Unit

            override fun onRmsChanged(rmsdB: Float) = Unit

            override fun onBufferReceived(buffer: ByteArray?) = Unit

            override fun onEndOfSpeech() {
                // 不清除 listening：会话仍在进行，马上会来 onResults/onError。
                // 若此处置 false，调用方会误判“没在听”而重启识别，丢掉用户刚说的话。
            }

            override fun onError(error: Int) {
                if (stale()) return
                running = false
                // 引擎相关错误先尝试在线/离线自动回退，避免设备缺离线包或有网无 GMS 时直接卡死
                if (fallbackEngine(error)) return
                // 可重试错误（没听清/超时/客户端冲突）fatal=false；服务不可用类 fatal=true，避免通话里无限重听
                val (message, fatal) = when (error) {
                    SpeechRecognizer.ERROR_NO_MATCH -> "没有听清，请再说一次" to false
                    SpeechRecognizer.ERROR_SPEECH_TIMEOUT -> "没有检测到语音" to false
                    // ERROR_CLIENT(5)：识别被重复启动/停止，多为瞬时冲突，自动重听即可
                    SpeechRecognizer.ERROR_CLIENT -> "语音识别重启中，请稍候…" to false
                    SpeechRecognizer.ERROR_RECOGNIZER_BUSY -> "语音识别繁忙，正在重试…" to false
                    SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS ->
                        "需要麦克风权限才能语音输入" to true
                    SpeechRecognizer.ERROR_NETWORK, SpeechRecognizer.ERROR_NETWORK_TIMEOUT ->
                        "语音识别服务不可用，请检查网络或系统语音设置" to true
                    SpeechRecognizer.ERROR_SERVER -> "语音识别服务暂时不可用" to true
                    SpeechRecognizer.ERROR_LANGUAGE_NOT_SUPPORTED ->
                        "当前设备没有可用的中文语音识别引擎，请检查系统语音设置" to true
                    else -> "语音识别失败（代码 $error）" to false
                }
                _state.value = VoiceInputState(error = message, errorFatal = fatal)
            }

            override fun onResults(results: Bundle?) {
                if (stale()) return
                running = false
                val text = results
                    ?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                    ?.firstOrNull()
                    .orEmpty()
                    .trim()
                if (text.isNotEmpty()) {
                    // 识别成功：把当前引擎模式提到探测顺序最前，下次直接用它
                    val successMode = engineMode
                    if (engineModeIndex > 0) {
                        engineModes.removeAt(engineModeIndex)
                        engineModes.add(0, successMode)
                    }
                    engineModeIndex = 0
                    _state.value = VoiceInputState()
                    onResult?.invoke(text)
                } else {
                    // 识别到但内容为空：当作可重试的“没听清”，让通话侧自动重新聆听，
                    // 而不是静默结束导致“说半天没反应”。
                    _state.value = VoiceInputState(error = "没有听清，请再说一次", errorFatal = false)
                }
            }

            override fun onPartialResults(partialResults: Bundle?) {
                if (stale()) return
                val text = partialResults
                    ?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                    ?.firstOrNull()
                    .orEmpty()
                _state.value = _state.value.copy(partialText = text)
            }

            override fun onEvent(eventType: Int, params: Bundle?) = Unit
        })

        val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
            putExtra(
                RecognizerIntent.EXTRA_LANGUAGE_MODEL,
                RecognizerIntent.LANGUAGE_MODEL_FREE_FORM
            )
            // 必须用标准 BCP-47 格式 zh-CN（连字符）。zh_CN 非合法 locale，
            // 会导致引擎回退到系统默认语言（英文设备就只识别英文）。
            putExtra(RecognizerIntent.EXTRA_LANGUAGE, "zh-CN")
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_PREFERENCE, "zh-CN")
            putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
            putExtra(RecognizerIntent.EXTRA_PROMPT, "请说话…")
            // 不写死离线：不同设备可用引擎不同。默认让系统自选，报错后再自动回退离线/在线。
            when (engineMode) {
                EngineMode.OFFLINE -> putExtra(RecognizerIntent.EXTRA_PREFER_OFFLINE, true)
                EngineMode.ONLINE -> putExtra(RecognizerIntent.EXTRA_PREFER_OFFLINE, false)
                EngineMode.DEFAULT -> Unit
            }
        }
        try {
            recognizer.startListening(intent)
            running = true
        } catch (t: Throwable) {
            running = false
            _state.value = VoiceInputState(error = "无法启动语音识别：${t.message ?: "未知错误"}")
        }
    }

    /**
     * 识别引擎回退：引擎相关错误（无离线中文包 / 在线不可达 / 服务异常）说明当前模式不可用，
     * 按探测顺序切换到下一个模式延时重启，直到某种模式可用或全部试完。
     * 返回 true 表示已安排回退，调用方不应再把该错误当作致命错误上报。
     */
    private fun fallbackEngine(error: Int): Boolean {
        val engineError = when (error) {
            SpeechRecognizer.ERROR_LANGUAGE_NOT_SUPPORTED,
            SpeechRecognizer.ERROR_SERVER,
            SpeechRecognizer.ERROR_NETWORK,
            SpeechRecognizer.ERROR_NETWORK_TIMEOUT -> true
            else -> false
        }
        // 非引擎错误、或已试完所有模式 → 交回调用方按普通错误处理
        if (!engineError || engineModeIndex >= engineModes.lastIndex) return false
        engineModeIndex++
        running = false
        val cb = onResult ?: return false
        _state.value = VoiceInputState(error = "正在切换语音识别引擎…", errorFatal = false)
        mainHandler.postDelayed({
            if (!running) startInternal(cb)
        }, 250)
        return true
    }

    fun stop() {
        generation++
        running = false
        recognizer?.stopListening()
        _state.value = _state.value.copy(listening = false)
    }

    fun clearError() {
        _state.value = _state.value.copy(error = null)
    }

    fun destroy() {
        generation++
        running = false
        recognizer?.destroy()
        recognizer = null
        onResult = null
    }
}
