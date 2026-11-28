package com.example.domain.midi_core

import android.content.Context
import android.content.SharedPreferences
import com.example.domain.chord.NoteUtils

enum class MidiAction(val displayName: String, val shortLabel: String) {
    START_STOP("Start / Stop (Alternar)", "Start/Stop"),
    START("Start (Iniciar)", "Start"),
    STOP("Stop (Parar)", "Stop"),
    MAIN_A("Main A", "Main A"),
    MAIN_B("Main B", "Main B"),
    MAIN_C("Main C", "Main C"),
    MAIN_D("Main D", "Main D"),
    FILL_A("Fill In A (Virada A)", "Fill A"),
    FILL_B("Fill In B (Virada B)", "Fill B"),
    FILL_C("Fill In C (Virada C)", "Fill C"),
    FILL_D("Fill In D (Virada D)", "Fill D"),
    BREAK("Break (Parada)", "Break"),
    AUTO_FILL("Auto Fill (Ligar/Desligar)", "Auto Fill"),
    INTRO_A("Intro A", "Intro A"),
    INTRO_B("Intro B", "Intro B"),
    INTRO_C("Intro C", "Intro C"),
    ENDING_A("Ending A", "Ending A"),
    ENDING_B("Ending B", "Ending B"),
    ENDING_C("Ending C", "Ending C")
}

class MidiMappingManager(context: Context) {
    private val prefs: SharedPreferences = context.getSharedPreferences("midi_mappings", Context.MODE_PRIVATE)
    private val mappings = mutableMapOf<String, MidiAction>()
    private val actionToTrigger = mutableMapOf<MidiAction, String>()

    var learningAction: MidiAction? = null
    var onMappingChanged: (() -> Unit)? = null

    init {
        loadMappings()
    }

    private fun loadMappings() {
        mappings.clear()
        actionToTrigger.clear()
        prefs.all.forEach { (key, value) ->
            if (value is String) {
                try {
                    val action = MidiAction.valueOf(value)
                    mappings[key] = action
                    actionToTrigger[action] = key
                } catch (e: Exception) {
                    // Ignore invalid/legacy actions
                }
            }
        }
    }

    fun startLearning(action: MidiAction) {
        learningAction = action
        onMappingChanged?.invoke()
    }

    fun cancelLearning() {
        learningAction = null
        onMappingChanged?.invoke()
    }

    fun getTriggerForAction(action: MidiAction): String? {
        return actionToTrigger[action]
    }

    fun getFormattedTriggerForAction(action: MidiAction): String? {
        val raw = actionToTrigger[action] ?: return null
        return formatTrigger(raw)
    }

    fun getMappedCount(): Int = actionToTrigger.size

    fun clearMapping(action: MidiAction) {
        val trigger = actionToTrigger.remove(action)
        if (trigger != null) {
            mappings.remove(trigger)
            prefs.edit().remove(trigger).apply()
            onMappingChanged?.invoke()
        }
    }

    fun clearAllMappings() {
        mappings.clear()
        actionToTrigger.clear()
        learningAction = null
        prefs.edit().clear().apply()
        onMappingChanged?.invoke()
    }

    fun onRawMidiMessage(msg: ByteArray): MidiAction? {
        if (msg.isEmpty()) return null

        val status = msg[0].toInt() and 0xFF

        // Ignore Clock (0xF8 = 248) and Active Sensing (0xFE = 254)
        if (status == 248 || status == 254) return null

        // Ignore Note Off and CC release (value 0 on momentary switches)
        val command = status and 0xF0
        val isNoteOff = command == 0x80 || (command == 0x90 && msg.size > 2 && (msg[2].toInt() and 0xFF) == 0)
        if (isNoteOff) return null

        val triggerSignature = buildSignature(msg) ?: return null

        val currentLearning = learningAction
        if (currentLearning != null) {
            // If this physical button/key was previously mapped to another action, remove old binding
            val previousAction = mappings.remove(triggerSignature)
            if (previousAction != null) {
                actionToTrigger.remove(previousAction)
                prefs.edit().remove(triggerSignature).apply()
            }

            // Clear old trigger for current action if it had one
            val oldTrigger = actionToTrigger.remove(currentLearning)
            if (oldTrigger != null) {
                mappings.remove(oldTrigger)
                prefs.edit().remove(oldTrigger).apply()
            }

            mappings[triggerSignature] = currentLearning
            actionToTrigger[currentLearning] = triggerSignature
            prefs.edit().putString(triggerSignature, currentLearning.name).apply()

            learningAction = null
            onMappingChanged?.invoke()
            return null // Intercepted for MIDI Learn
        }

        return mappings[triggerSignature]
    }

    private fun buildSignature(msg: ByteArray): String? {
        val status = msg[0].toInt() and 0xFF
        val command = status and 0xF0

        return when {
            command == 0x90 -> {
                // Note On: use status (channel) and note number, ignore velocity
                if (msg.size >= 2) "${status.toHexString()}_${(msg[1].toInt() and 0x7F).toHexString()}" else null
            }
            status >= 0xF8 -> {
                // Realtime (e.g. FA Start, FB Continue, FC Stop)
                status.toHexString()
            }
            status == 0xF0 -> {
                // SysEx: use full hex string
                msg.joinToString("") { (it.toInt() and 0xFF).toHexString() }
            }
            command == 0xB0 -> {
                // CC: ignore value=0 release events for footswitches/buttons if value > 0 was learned
                if (msg.size >= 3) {
                    val ccNum = msg[1].toInt() and 0x7F
                    val ccVal = msg[2].toInt() and 0x7F
                    if (ccVal == 0) return null
                    "${status.toHexString()}_${ccNum.toHexString()}_${ccVal.toHexString()}"
                } else null
            }
            command == 0xC0 -> {
                // Program Change button
                if (msg.size >= 2) "${status.toHexString()}_${(msg[1].toInt() and 0x7F).toHexString()}" else null
            }
            else -> null
        }
    }

    companion object {
        fun formatTrigger(signature: String): String {
            return try {
                if (signature == "FA") return "Botão Físico START (FA)"
                if (signature == "FC") return "Botão Físico STOP (FC)"
                if (signature.startsWith("F0")) return "Botão SysEx (${signature.take(12)}...)"

                val parts = signature.split("_")
                if (parts.size >= 2) {
                    val status = parts[0].toInt(16)
                    val cmd = status and 0xF0
                    val ch = (status and 0x0F) + 1
                    val d1 = parts[1].toInt(16)
                    when (cmd) {
                        0x90 -> {
                            val noteName = NoteUtils.NOTE_NAMES[d1 % 12] + ((d1 / 12) - 1)
                            "Tecla $noteName (Nota $d1 • Ch $ch)"
                        }
                        0xB0 -> {
                            val d2 = if (parts.size >= 3) parts[2].toInt(16) else 127
                            "Botão CC #$d1 (Val $d2 • Ch $ch)"
                        }
                        0xC0 -> "Prog Change #$d1 (Ch $ch)"
                        else -> signature
                    }
                } else {
                    signature
                }
            } catch (e: Exception) {
                signature
            }
        }
    }

    private fun Int.toHexString(): String = toString(16).padStart(2, '0').uppercase()
}
