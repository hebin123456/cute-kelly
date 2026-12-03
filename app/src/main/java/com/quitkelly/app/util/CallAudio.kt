package com.quitkelly.app.util

import android.content.Context
import android.media.AudioManager
import android.media.ToneGenerator

/**
 * 通话音效与音频路由：拨号音、回铃音、接通提示音，以及免提/听筒切换。
 * 全部使用系统能力，不新增音频资源文件。
 */
class CallAudio(context: Context) {

    private val appContext = context.applicationContext
    private val audioManager = appContext.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
    private var tone: ToneGenerator? = null

    private fun playTone(toneType: Int, durationMs: Int) {
        runCatching {
            tone?.release()
            tone = ToneGenerator(AudioManager.STREAM_VOICE_CALL, 55).apply {
                startTone(toneType, durationMs)
            }
        }
    }

    /** 拨号音 */
    fun playDialTone() = playTone(ToneGenerator.TONE_SUP_DIAL, 1500)

    /** 回铃音（等待对方接听） */
    fun playRingBack() = playTone(ToneGenerator.TONE_SUP_RINGTONE, 1800)

    /** 接通提示音（一声短促 beep） */
    fun playConnectedBeep() = playTone(ToneGenerator.TONE_PROP_BEEP, 350)

    fun stopTone() {
        runCatching { tone?.stopTone() }
    }

    /** 进入通话音频模式 */
    fun enterCallMode() {
        runCatching { audioManager?.mode = AudioManager.MODE_IN_CALL }
    }

    /** 切换免提（true=扬声器，false=听筒） */
    fun setSpeaker(on: Boolean) {
        runCatching {
            if (audioManager?.mode != AudioManager.MODE_IN_CALL) {
                audioManager?.mode = AudioManager.MODE_IN_CALL
            }
            audioManager?.isSpeakerphoneOn = on
        }
    }

    /** 挂断后释放音效并恢复系统音频状态 */
    fun release() {
        runCatching { tone?.release() }
        tone = null
        runCatching {
            audioManager?.isSpeakerphoneOn = false
            audioManager?.mode = AudioManager.MODE_NORMAL
        }
    }
}
