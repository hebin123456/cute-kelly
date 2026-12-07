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

    val available: Boolean
        get() = runCatching { SpeechRecognizer.isRecognitionAvailable(appContext) }
            .getOrDefault(false)

    fun start(onResult: (String) -> Unit) {
        this.onResult = onResult
        _state.value = VoiceInputState(listening = true)
        // 每次启动都解绑旧 listener 再重设，避免系统识别服务在多次 start 后回调错乱
        recognizer?.setRecognitionListener(null)

        val recognizer = recognizer ?: SpeechRecognizer.createSpeechRecognizer(appContext).also {
            recognizer = it
        }
        recognizer.setRecognitionListener(object : RecognitionListener {
            override fun onReadyForSpeech(params: Bundle?) {
                _state.value = VoiceInputState(listening = true)
            }

            override fun onBeginningOfSpeech() = Unit

            override fun onRmsChanged(rmsdB: Float) = Unit

            override fun onBufferReceived(buffer: ByteArray?) = Unit

            override fun onEndOfSpeech() {
                _state.value = _state.value.copy(listening = false)
            }

            override fun onError(error: Int) {
                // 可重试错误（没听清/超时）fatal=false；服务不可用类 fatal=true，避免通话里无限重听
                val (message, fatal) = when (error) {
                    SpeechRecognizer.ERROR_NO_MATCH -> "没有听清，请再说一次" to false
                    SpeechRecognizer.ERROR_SPEECH_TIMEOUT -> "没有检测到语音" to false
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
                val text = results
                    ?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                    ?.firstOrNull()
                    .orEmpty()
                    .trim()
                _state.value = VoiceInputState()
                if (text.isNotEmpty()) onResult?.invoke(text)
            }

            override fun onPartialResults(partialResults: Bundle?) {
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
        } catch (t: Throwable) {
            _state.value = VoiceInputState(error = "无法启动语音识别：${t.message ?: "未知错误"}")
        }
    }

    fun stop() {
        recognizer?.stopListening()
        _state.value = _state.value.copy(listening = false)
    }

    fun clearError() {
        _state.value = _state.value.copy(error = null)
    }

    fun destroy() {
        recognizer?.destroy()
        recognizer = null
        onResult = null
    }
}
