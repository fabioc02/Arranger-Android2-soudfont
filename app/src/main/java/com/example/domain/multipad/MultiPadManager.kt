package com.example.domain.multipad

import android.content.Context
import android.content.SharedPreferences
import android.media.AudioAttributes
import android.media.MediaPlayer
import android.net.Uri
import android.provider.OpenableColumns
import androidx.compose.runtime.mutableStateListOf
import com.example.MidiState
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream

data class AudioMultiPadSlot(
    val index: Int,
    val name: String = "Pad ${index + 1}",
    val filePath: String? = null,
    val isLoop: Boolean = false,
    val volume: Float = 1.0f,
    val isPlaying: Boolean = false
) {
    val hasAudio: Boolean
        get() = !filePath.isNullOrBlank() && File(filePath).exists()

    fun toJson(): JSONObject = JSONObject().apply {
        put("index", index)
        put("name", name)
        if (filePath != null) put("filePath", filePath)
        put("isLoop", isLoop)
        put("volume", volume.toDouble())
    }

    companion object {
        fun fromJson(obj: JSONObject, fallbackIndex: Int): AudioMultiPadSlot {
            val idx = obj.optInt("index", fallbackIndex).coerceIn(0, 5)
            val path = obj.optString("filePath", "").takeIf { it.isNotBlank() }
            return AudioMultiPadSlot(
                index = idx,
                name = obj.optString("name", "Pad ${idx + 1}"),
                filePath = path,
                isLoop = obj.optBoolean("isLoop", false),
                volume = obj.optDouble("volume", 1.0).toFloat().coerceIn(0.0f, 1.0f),
                isPlaying = false
            )
        }
    }
}

/**
 * 6 Audio Multi Pads Manager (WAV, MP3, OGG, M4A, FLAC).
 * Pre-prepares MediaPlayer instances per pad for instant zero-lag triggering of
 * samples, vinhetas, loops, and effects during live performance.
 */
object MultiPadManager {
    private const val PREFS_NAME = "audio_multipads_prefs_v1"
    const val PAD_COUNT = 6

    private var prefs: SharedPreferences? = null
    private val players = arrayOfNulls<MediaPlayer>(PAD_COUNT)

    val pads = mutableStateListOf<AudioMultiPadSlot>().apply {
        for (i in 0 until PAD_COUNT) {
            add(AudioMultiPadSlot(index = i, name = "Pad ${i + 1}"))
        }
    }

    fun init(context: Context) {
        if (prefs == null) {
            prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            loadFromPrefs()
            prepareAllLoadedPads()
        }
    }

    private fun preparePadPlayer(padIndex: Int) {
        if (padIndex !in 0 until PAD_COUNT) return
        val slot = pads[padIndex]
        try {
            players[padIndex]?.release()
        } catch (_: Throwable) {
        }
        players[padIndex] = null

        val path = slot.filePath ?: return
        val file = File(path)
        if (!file.exists()) return

        try {
            val mp = MediaPlayer()
            mp.setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_MEDIA)
                    .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
                    .build()
            )
            mp.setDataSource(file.absolutePath)
            mp.isLooping = slot.isLoop
            mp.setVolume(slot.volume, slot.volume)
            mp.setOnCompletionListener {
                if (!pads[padIndex].isLoop) {
                    pads[padIndex] = pads[padIndex].copy(isPlaying = false)
                }
            }
            mp.prepare()
            players[padIndex] = mp
        } catch (_: Throwable) {
            players[padIndex] = null
        }
    }

    private fun prepareAllLoadedPads() {
        for (i in 0 until PAD_COUNT) {
            preparePadPlayer(i)
        }
    }

    fun triggerPad(context: Context, padIndex: Int) {
        init(context)
        if (padIndex !in 0 until PAD_COUNT) return
        val slot = pads[padIndex]
        if (!slot.hasAudio) return

        MidiState.oboeAudioBackend.maximizeSystemVolume(context)

        var mp = players[padIndex]
        if (mp == null) {
            preparePadPlayer(padIndex)
            mp = players[padIndex] ?: return
        }

        try {
            if (slot.isPlaying && slot.isLoop) {
                // In loop mode, tapping an active pad stops it cleanly
                stopPad(padIndex)
                return
            }
            mp.isLooping = slot.isLoop
            mp.setVolume(slot.volume, slot.volume)
            if (mp.isPlaying) {
                mp.seekTo(0)
            } else {
                mp.seekTo(0)
                mp.start()
            }
            pads[padIndex] = slot.copy(isPlaying = true)
        } catch (_: Throwable) {
            preparePadPlayer(padIndex)
            try {
                players[padIndex]?.start()
                pads[padIndex] = slot.copy(isPlaying = true)
            } catch (_: Throwable) {
            }
        }
    }

    fun stopPad(padIndex: Int) {
        if (padIndex !in 0 until PAD_COUNT) return
        val slot = pads[padIndex]
        val mp = players[padIndex]
        try {
            if (mp != null && mp.isPlaying) {
                mp.pause()
                mp.seekTo(0)
            }
        } catch (_: Throwable) {
        }
        pads[padIndex] = slot.copy(isPlaying = false)
    }

    fun stopAllPads() {
        for (i in 0 until PAD_COUNT) {
            stopPad(i)
        }
    }

    fun toggleLoop(context: Context, padIndex: Int) {
        init(context)
        if (padIndex !in 0 until PAD_COUNT) return
        val slot = pads[padIndex]
        val nextLoop = !slot.isLoop
        pads[padIndex] = slot.copy(isLoop = nextLoop)
        try {
            players[padIndex]?.isLooping = nextLoop
        } catch (_: Throwable) {
        }
        saveToPrefs()
    }

    fun setPadVolume(context: Context, padIndex: Int, volume: Float) {
        init(context)
        if (padIndex !in 0 until PAD_COUNT) return
        val v = volume.coerceIn(0.0f, 1.0f)
        val slot = pads[padIndex]
        pads[padIndex] = slot.copy(volume = v)
        try {
            players[padIndex]?.setVolume(v, v)
        } catch (_: Throwable) {
        }
        saveToPrefs()
    }

    fun clearPad(context: Context, padIndex: Int) {
        init(context)
        if (padIndex !in 0 until PAD_COUNT) return
        stopPad(padIndex)
        val oldPath = pads[padIndex].filePath
        try {
            players[padIndex]?.release()
        } catch (_: Throwable) {
        }
        players[padIndex] = null
        if (!oldPath.isNullOrBlank()) {
            try {
                val f = File(oldPath)
                if (f.exists() && f.parentFile?.name == "multipads") {
                    f.delete()
                }
            } catch (_: Throwable) {
            }
        }
        pads[padIndex] = AudioMultiPadSlot(index = padIndex, name = "Pad ${padIndex + 1}")
        saveToPrefs()
    }

    fun importAudioToPad(context: Context, padIndex: Int, uri: Uri): Boolean {
        init(context)
        if (padIndex !in 0 until PAD_COUNT) return false
        return try {
            var fileName = "pad_${padIndex + 1}.wav"
            context.contentResolver.query(uri, null, null, null, null)?.use { cursor ->
                val nameIndex = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                if (nameIndex >= 0 && cursor.moveToFirst()) {
                    val queried = cursor.getString(nameIndex)
                    if (!queried.isNullOrBlank()) {
                        fileName = queried
                    }
                }
            }
            val ext = fileName.substringAfterLast('.', "wav").lowercase()
            val cleanTitle = fileName.substringBeforeLast('.').take(18).ifBlank { "Pad ${padIndex + 1}" }

            val dir = File(context.filesDir, "multipads")
            if (!dir.exists()) dir.mkdirs()
            val destFile = File(dir, "pad_${padIndex + 1}_${System.currentTimeMillis()}.$ext")

            context.contentResolver.openInputStream(uri)?.use { input ->
                FileOutputStream(destFile).use { output ->
                    input.copyTo(output, bufferSize = 65536)
                }
            } ?: return false

            stopPad(padIndex)
            val prevSlot = pads[padIndex]
            pads[padIndex] = prevSlot.copy(
                name = cleanTitle,
                filePath = destFile.absolutePath,
                isPlaying = false
            )
            preparePadPlayer(padIndex)
            saveToPrefs()
            true
        } catch (e: Throwable) {
            false
        }
    }

    private fun saveToPrefs() {
        val p = prefs ?: return
        try {
            val arr = JSONArray()
            for (i in 0 until PAD_COUNT) {
                arr.put(pads[i].toJson())
            }
            p.edit().putString("pads_json", arr.toString()).apply()
        } catch (_: Throwable) {
        }
    }

    private fun loadFromPrefs() {
        val p = prefs ?: return
        val raw = p.getString("pads_json", null) ?: return
        try {
            val arr = JSONArray(raw)
            for (i in 0 until minOf(PAD_COUNT, arr.length())) {
                val obj = arr.optJSONObject(i) ?: continue
                pads[i] = AudioMultiPadSlot.fromJson(obj, i)
            }
        } catch (_: Throwable) {
        }
    }
}
