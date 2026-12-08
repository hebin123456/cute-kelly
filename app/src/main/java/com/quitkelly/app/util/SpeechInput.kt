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
                        "系统不支持中文离线识别，请在系统设置中下载中文语音包" to true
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
            putExtra(RecognizerIntent.EXTRA_LANGUAGE, "zh-CN")
            putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
            putExtra(RecognizerIntent.EXTRA_PROMPT, "请说话…")
            // 国内设备大多无 GMS，在线识别会直接报 ERROR_NETWORK；优先用本地离线引擎
            putExtra(RecognizerIntent.EXTRA_PREFER_OFFLINE, true)
        }
        try {
            recognizer.startListening(intent)
            running = true
        } catch (t: Throwable) {
            running = false
            _state.value = VoiceInputState(error = "无法启动语音识别：${t.message ?: "未知错误"}")
        }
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
