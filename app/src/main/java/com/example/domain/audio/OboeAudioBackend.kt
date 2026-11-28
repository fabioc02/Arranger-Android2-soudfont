package com.example.domain.audio

import android.content.Context

/**
 * Audio backend that utilizes Google Oboe for ultra-low latency C++ audio streaming.
 * Uses EXCLUSIVE single-engine dispatch: if Oboe C++ succeeds, AudioTrack is NOT started
 * to prevent dual-engine audio collisions and buffer underruns.
 */
class OboeAudioBackend(
    private val fallbackBackend: AudioTrackBackend = AudioTrackBackend()
) : AudioBackend {
    private val tag = "OboeAudioBackend"
    @Volatile
    private var usingNative = false

    private fun logI(msg: String) {
        try {
            android.util.Log.i(tag, msg)
        } catch (_: Throwable) {
            println("[$tag] $msg")
        }
    }

    override fun setRenderer(renderer: AudioRenderer) {
        fallbackBackend.setRenderer(renderer)
    }

    fun attachContext(context: Context) {
        fallbackBackend.attachContext(context)
    }

    override fun start(sampleRate: Int, framesPerBuffer: Int) {
        if (NativeAudioBridge.isLoaded) {
            val started = NativeAudioBridge.init(sampleRate, framesPerBuffer)
            if (started) {
                usingNative = true
                fallbackBackend.stop()
                logI("Started native C++ Oboe ultra-low latency engine (exclusive pipeline)")
                return
            }
        }
        usingNative = false
        logI("Starting fallback AudioTrack backend for SoundFont synthesis")
        fallbackBackend.start(sampleRate, framesPerBuffer)
    }

    override fun stop() {
        if (usingNative) {
            NativeAudioBridge.stop()
            usingNative = false
        }
        fallbackBackend.stop()
    }

    val isNativeActive: Boolean
        get() = usingNative

    fun verifyNativeRunning(): Boolean = usingNative && NativeAudioBridge.isRunning()

    val connectedUsbDeviceName: String?
        get() = fallbackBackend.connectedUsbDeviceName

    val activeAudioDeviceDescription: String
        get() = fallbackBackend.activeAudioDeviceDescription

    val isUsbInterfaceConnected: Boolean
        get() = fallbackBackend.isUsbInterfaceConnected

    val isWiredHeadphonesConnected: Boolean
        get() = fallbackBackend.isWiredHeadphonesConnected

    fun maximizeSystemVolume(context: Context) {
        val am = context.getSystemService(Context.AUDIO_SERVICE) as? android.media.AudioManager ?: return
        fallbackBackend.maximizeSystemVolume(am)
    }
}
