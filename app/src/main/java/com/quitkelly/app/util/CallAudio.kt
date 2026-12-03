package com.quitkelly.app.util

import android.content.Context
import android.media.AudioManager
import android.media.ToneGenerator
import android.os.Handler
import android.os.Looper

/**
 * 通话音效与音频路由：拨号音、来电铃声、接通提示音，以及免提/听筒切换。
 * 全部使用系统能力，不新增音频资源文件。
 */
class CallAudio(context: Context) {

    private val appContext = context.applicationContext
    private val audioManager = appContext.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
    private var tone: ToneGenerator? = null
    private val handler = Handler(Looper.getMainLooper())

    private fun generator(): ToneGenerator {
        tone?.let { return it }
        return ToneGenerator(AudioManager.STREAM_VOICE_CALL, 55).also { tone = it }
    }

    private fun playTone(toneType: Int, durationMs: Int) {
        runCatching { generator().startTone(toneType, durationMs) }
    }

    /** 拨号音 */
    fun playDialTone() = playTone(ToneGenerator.TONE_SUP_DIAL, 1500)

    /** 接通提示音（一声短促 beep） */
    fun playConnectedBeep() = playTone(ToneGenerator.TONE_PROP_BEEP, 350)

    /**
     * 来电铃声（循环），3 种节奏样式：
     * 0=经典(嘟—嘟—)，1=轻柔(短促双响)，2=急促(连续快响)。
     */
    fun playRingBack(style: Int) {
        stopRing()
        val (beepType, onMs, offMs) = ringConfig(style)
        ringRunnable = object : Runnable {
            override fun run() {
                playTone(beepType, onMs)
                handler.postDelayed(this, (onMs + offMs).toLong())
            }
        }
        ringRunnable?.run()
    }

    /** 试听铃声（仅播放一小段，不循环）。 */
    fun previewRing(style: Int) {
        val (beepType, onMs, _) = ringConfig(style)
        playTone(beepType, onMs)
    }

    private fun ringConfig(style: Int): Triple<Int, Int, Int> = when (style.coerceIn(0, 2)) {
        1 -> Triple(ToneGenerator.TONE_PROP_BEEP, 220, 900)
        2 -> Triple(ToneGenerator.TONE_SUP_RINGTONE, 700, 400)
        else -> Triple(ToneGenerator.TONE_SUP_RINGTONE, 1100, 1300)
    }

    private var ringRunnable: Runnable? = null

    fun stopRing() {
        ringRunnable?.let { handler.removeCallbacks(it) }
        ringRunnable = null
        runCatching { tone?.stopTone() }
    }

    fun stopTone() = stopRing()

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
        stopRing()
        runCatching { tone?.release() }
        tone = null
        runCatching {
            audioManager?.isSpeakerphoneOn = false
            audioManager?.mode = AudioManager.MODE_NORMAL
        }
    }

    companion object {
        const val RING_STYLE_COUNT = 3
    }
}
