package com.example

// Triggering fresh deployment 2
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.lifecycle.lifecycleScope
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.waitForUpOrCancellation
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.text.drawText
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier


import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.ui.draw.clip

import com.example.ui.arranger.SettingsScreen



import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.viewmodel.compose.viewModel
import android.media.midi.MidiManager
import android.media.midi.MidiReceiver
import android.media.midi.MidiDevice
import android.content.Context
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import com.example.ui.theme.MyApplicationTheme
import kotlinx.coroutines.launch
import android.Manifest
import android.content.pm.PackageManager
import androidx.core.app.ActivityCompat


enum class VelocityCurve {
    NORMAL, SOFT, HARD, FIXED
}

enum class StyleLoudnessMode(val shortLabel: String, val displayName: String) {
    OFF("Off", "Desativado (Original .STY)"),
    AVERAGE("Average", "Average (Global 0.62 - Padrão Ao Vivo)"),
    FIXED("Fixed", "Fixed (Nivelamento por Canal 9-16)")
}

enum class RightHandHarmonyEffectMode(val shortLabel: String, val fullTitle: String, val descriptionPt: String) {
    OFF("Off", "Sem Efeito", "Toca apenas as notas normais da mão direita."),
    DUET("Dueto (1 Voz)", "Dueto (1 Voz Abaixo)", "Adiciona 1 voz do acorde atual (3 a 5 semitons abaixo da melodia)."),
    TRIO("Trio (2 Vozes)", "Trio (2 Vozes Abaixo)", "Adiciona 2 vozes do acorde atual (3..5 e 6..9 semitons abaixo da melodia)."),
    BLOCK_4WAY("Block (4 Vozes)", "Block Chord / 4-Way Close (3 Vozes Abaixo)", "Preenche as 3 notas do acorde imediatamente abaixo da melodia na mesma oitava (estilo Big Band Brass / Piano Block Chords)."),
    OCTAVE("Oitava (-12)", "Octave Doubling (-12 Semitons)", "Dobra automaticamente cada nota da melodia 1 oitava (12 semitons) abaixo."),
    STRUM_RH("Strum RH", "Right-Hand Strum (Dedilhado Automático)", "Dispara as vozes de harmonia do acorde com atraso progressivo de 18ms entre cada nota (efeito dedilhado na mão direita)."),
    ECHO_REPEAT("Echo BPM", "Echo / Repeat Sincronizado ao BPM", "Repete a nota tocada em subdivisões do BPM atual (1/8 ou 1/16) com decaimento natural de velocity (70%, 50%, 30%)."),
    TRILL("Trill", "Trill (Trinado Automático)", "Alterna rapidamente entre a nota tocada e a próxima nota do acorde quando você segura a tecla.")
}

enum class ThreeAdjacentNotesMode(val shortLabel: String) {
    FILL_AND_ENDING("3-Adj: C=Fill / F=End"),
    ALL_FILL("3-Adj: Qualquer=Fill"),
    ALL_BREAK("3-Adj: Qualquer=Break"),
    OFF("3-Adj: OFF")
}

enum class ArrangerEngineType(
    val engineId: Int,
    val shortLabel: String,
    val brandTag: String,
    val fullTitle: String,
    val badgeColorHex: Long,
    val descriptionPt: String
) {
    YAMAHA(
        engineId = 1,
        shortLabel = "YAMAHA",
        brandTag = "SFF1 / SFF2 / CASM",
        fullTitle = "Motor Yamaha (PSR-S750 / Tyros / Genos / OMB 11)",
        badgeColorHex = 0xFF00ACC1,
        descriptionPt = "Motor original Yamaha CASM (Ctab/Ctb2) com NTR/NTT nativo, MegaVoice Filter e Humanizador de 5 Eixos."
    ),
    KORG_PA(
        engineId = 2,
        shortLabel = "KORG Pa",
        brandTag = "Pa5X / Pa4X / CV1..CV6",
        fullTitle = "Motor Korg Pa-Series (Pa5X / Pa4X / Pa1000 / .STI)",
        badgeColorHex = 0xFFFF6D00,
        descriptionPt = "Motor Korg Pa profissional com Parallel Bass NTT (0x06000cdd), CV1..CV6, Wrap-Around Point, BassToLowest (0x0400067f), Close Voicing e Guitar Mode 6 Cordas."
    ),
    KETRON_SD(
        engineId = 3,
        shortLabel = "KETRON",
        brandTag = "SD9 / Audya / .KPAT",
        fullTitle = "Motor Ketron (SD9 / SD90 / Audya .KPAT)",
        badgeColorHex = 0xFF2E7D32,
        descriptionPt = "Motor Ketron com 38 tabelas cromáticas NTT12, Riff & Groove Mode, Live Guitar 6-Cordas e BassToLowest."
    ),
    ROLAND_G8(
        engineId = 4,
        shortLabel = "ROLAND",
        brandTag = "G-70 / E-80 / .STL",
        fullTitle = "Motor Roland (G-70 / E-80 / EA-7 / BK-9 .STL)",
        badgeColorHex = 0xFF8E24AA,
        descriptionPt = "Motor Roland com adaptação harmônica MAJ/MIN/7TH, Intelligent Chord Voicing e Slash Bass Inversion."
    )
}

enum class KorgNttMode(val modeId: Int, val shortLabel: String, val descriptionPt: String) {
    AUTO_PARALLEL(
        modeId = 0,
        shortLabel = "Parallel (Padrão Korg)",
        descriptionPt = "Preserva o desenho melódico do riff e adapta cirurgicamente 3ª, 5ª e 7ª (0x06000cdd)."
    ),
    RIFF_FORCE(
        modeId = 1,
        shortLabel = "Parallel Riff / Groove",
        descriptionPt = "Mantém linhas e frases paralelas com adaptação cromática de 12 semitons."
    ),
    FIXED_CLOSE(
        modeId = 2,
        shortLabel = "Fixed / Close Voicing",
        descriptionPt = "Condução de vozes fechada (Voice Leading mínimo em torno do centro harmônico)."
    ),
    CHORD_ROOT_FIFTH(
        modeId = 3,
        shortLabel = "Root + 5th Chord",
        descriptionPt = "Prioriza Tônica e Quinta nos ataques harmônicos em tríades."
    )
}

data class VoicePreset(
    val name: String,
    val r1BankMsb: Int, val r1BankLsb: Int, val r1Program: Int,
    val r1Volume: Int = 100, val r1Pan: Int = 64, val r1Reverb: Int = 40, val r1Chorus: Int = 0, val r1Cutoff: Int = 64, val r1Resonance: Int = 64,
    val r1Attack: Int = 64, val r1Decay: Int = 64, val r1Release: Int = 64, val r1VibratoRate: Int = 64, val r1VibratoDepth: Int = 64, val r1VibratoDelay: Int = 64, val r1Variation: Int = 0,
    val r2BankMsb: Int, val r2BankLsb: Int, val r2Program: Int,
    val r2Volume: Int = 100, val r2Pan: Int = 64, val r2Reverb: Int = 40, val r2Chorus: Int = 0, val r2Cutoff: Int = 64, val r2Resonance: Int = 64,
    val r2Attack: Int = 64, val r2Decay: Int = 64, val r2Release: Int = 64, val r2VibratoRate: Int = 64, val r2VibratoDepth: Int = 64, val r2VibratoDelay: Int = 64, val r2Variation: Int = 0,
    val l1BankMsb: Int = 104, val l1BankLsb: Int = 0, val l1Program: Int = 0,
    val l1Volume: Int = 100, val l1Pan: Int = 64, val l1Reverb: Int = 40, val l1Chorus: Int = 0, val l1Cutoff: Int = 64, val l1Resonance: Int = 64,
    val l1Attack: Int = 64, val l1Decay: Int = 64, val l1Release: Int = 64, val l1VibratoRate: Int = 64, val l1VibratoDepth: Int = 64, val l1VibratoDelay: Int = 64, val l1Variation: Int = 0
)

val gmCategories = listOf("Piano", "Chromatic Perc", "Organ", "Guitar", "Bass", "Strings", "Ensemble", "Brass", "Reed", "Pipe", "Synth Lead", "Synth Pad", "Synth FX", "Ethnic", "Percussive", "Sound FX")

val defaultVoicePresets = listOf(
    VoicePreset("Piano Grand", 
        104, 0, 0, r1Reverb = 60, r1Chorus = 0, r1Attack = 64, r1Release = 64, 
        r2BankMsb = 104, r2BankLsb = 0, r2Program = 0, r2Volume = 0, // Layer 2 muted
        l1BankMsb = 104, l1BankLsb = 0, l1Program = 32, l1Volume = 60), // Acoustic Bass on Left
    VoicePreset("Cinematic", 
        104, 0, 48, r1Volume = 110, r1Reverb = 100, r1Chorus = 60, r1Attack = 80, r1Release = 80, r1Variation = 64,
        r2BankMsb = 104, r2BankLsb = 0, r2Program = 49, r2Volume = 90, r2Reverb = 110, r2Chorus = 60, r2Attack = 90, r2Release = 90, r2Variation = 64,
        l1BankMsb = 104, l1BankLsb = 0, l1Program = 48, l1Volume = 80, l1Reverb = 110, l1Attack = 90, l1Release = 90),
    VoicePreset("Rock Guitar", 
        104, 0, 30, r1Volume = 110, r1Reverb = 40, r1Chorus = 20, r1Cutoff = 80, r1Variation = 80,
        r2BankMsb = 104, r2BankLsb = 0, r2Program = 29, r2Volume = 80, r2Reverb = 40, r2Cutoff = 70,
        l1BankMsb = 104, l1BankLsb = 0, l1Program = 33, l1Volume = 90), // Fingered Bass
    VoicePreset("Gospel Organ", 
        104, 0, 16, r1Volume = 100, r1Reverb = 50, r1Chorus = 80, r1Release = 50, r1Variation = 90,
        r2BankMsb = 104, r2BankLsb = 0, r2Program = 17, r2Volume = 100, r2Reverb = 50, r2Chorus = 90, r2Variation = 90,
        l1BankMsb = 104, l1BankLsb = 0, l1Program = 16, l1Volume = 80, l1Reverb = 50, l1Chorus = 80)
)

object MidiState {
    var isArrangerMode by mutableStateOf(false)
    @Volatile var isMainArrangerPlaying: Boolean = false
    var stopMainArrangerEngine: (() -> Unit)? = null
    var currentTab = "arranger"
    var arrangerViewSubMode by mutableStateOf("arranger") // "arranger" = Style Browser | "songbook" = Lyrics & Chords Lead Sheet
    var splitPoint by mutableStateOf(54)
    var isLeftSplitEnabled by mutableStateOf(false)
    var isLeftVoiceHoldEnabled by mutableStateOf(false)
    var keyboardTranspose by mutableStateOf(0)

    // Parallel Multi-Engine Arranger Selector (1 = YAMAHA, 2 = KORG Pa, 3 = KETRON SD, 4 = ROLAND G8)
    var activeArrangerEngine by mutableStateOf(ArrangerEngineType.YAMAHA)

    // Korg Pa Exclusive Rules & Parameters (Todos ativáveis/desativáveis na UI mantendo 100% da documentação Korg Pa)
    var korgWrapAroundEnabled by mutableStateOf(true) // Ativa/Desativa o Wrap-Around Point da Korg (0..11)
    var korgWrapAroundKey by mutableStateOf(7) // 0..11 (default 7 = G, Korg standard bass wrap-around point)
    var korgBassToLowest by mutableStateOf(false) // Desativado por padrão para que inversões na mesma região mudem sempre a tônica do baixo
    var korgNttTablesEnabled by mutableStateOf(true) // Ativa/Desativa consulta às tabelas cromáticas kAllNttAndKorgTables
    var korgNttMode by mutableStateOf(KorgNttMode.AUTO_PARALLEL)
    var korgCloseVoicingEnabled by mutableStateOf(true) // Ativado por padrão: Voice Leading próximo em Acc 1..5
    var korgOctaveBassEnabled by mutableStateOf(false) // Sub-octave bass reinforcement
    var korgFullCv6Enabled by mutableStateOf(true) // CV1..CV6 harmonic variation engine
    var korgMidMeasureRetriggerEnabled by mutableStateOf(true) // Korg SetChord instant chord retrigger

    // Ketron SD Exclusive Rules & Parameters (Isolados do motor Korg Pa)
    var ketronRiffModeEnabled by mutableStateOf(true) // true = Riff/Parallel (NTT 2), false = Chord (NTT 1)
    var ketronBassToLowest by mutableStateOf(false) // Ketron Slash-Chord Bass Inversion (opcional na UI)

    // Roland G8 Exclusive Rules & Parameters (Isolados dos motores Korg Pa e Ketron SD)
    var rolandBassInversionEnabled by mutableStateOf(false) // Roland Bass Inversion (BassToLowest opcional na UI)
    var rolandCloseVoicingEnabled by mutableStateOf(true) // Roland Adaptive Close Voicing

    /**
     * Ativa ou desativa o Local Control (CC#122 = 0 para Local OFF, 127 para Local ON) no Yamaha PSR-S750
     * diretamente pela interface do app (ideal quando a tela do teclado físico está quebrada) e reenvia
     * todos os timbres de Mão Direita/Esquerda e Ritmo para que o teclado responda limpa e imediatamente.
     */
    fun setLocalControlOff(enabled: Boolean) {
        com.example.domain.midi.GlobalMidiRouter.releaseAllLiveNotesAndSustain()
        safetyManager.panicMidi()
        for (ch in 0..15) {
            sendRawControlChange(ch, 64, 0, 0L)
            sendRawControlChange(ch, 66, 0, 0L)
            sendRawControlChange(ch, 123, 0, 0L)
        }
        MidiRhythmState.isLocalControlOff = enabled
        val ccVal = if (enabled) 0 else 127
        for (ch in 0..15) {
            sendControlChange(ch, 122, ccVal)
        }
        com.example.domain.models.VoiceEngine.sendAllToDevice()
    }

    // One Man Band 10 & 11.0 (jmseq.dll) / Yamaha SFF1 & SFF2 Engine Options
    var chordFingeringMode by mutableStateOf(com.example.domain.models.ChordFingeringMode.FULL_FINGERED)
    var chordFixationPedalActive by mutableStateOf(false)
    var minorChordPedalActive by mutableStateOf(false)
    var enableCloseHarmony by mutableStateOf(false)
    var enableWideHarmony by mutableStateOf(false)
    var enableVocalHarmony3 by mutableStateOf(false)
    var rightHandEffectMode by mutableStateOf(RightHandHarmonyEffectMode.OFF)
    var rightHandStrumDelayMs by mutableStateOf(18) // 12ms a 25ms
    var rightHandEchoSubdivision by mutableStateOf(8) // 4 = 1/4, 8 = 1/8, 12 = 1/12 triplet, 16 = 1/16
    var harmonyVolumePercent by mutableStateOf(75)
    var styleLoudnessNormalization by mutableStateOf(true)
    var styleLoudnessMode by mutableStateOf(StyleLoudnessMode.AVERAGE)
    var antiWhistleFilterEnabled by mutableStateOf(true)
    var threeAdjacentTriggerMode by mutableStateOf(ThreeAdjacentNotesMode.OFF)
    var confirmRestartProtected by mutableStateOf(false)

    // Fade In / Fade Out Linear de 6 Segundos (CC#11 Expression nos canais 9..16)
    var fadeDirection by mutableStateOf(0) // 0 = Inativo, 1 = Fade In (0->1), -1 = Fade Out (1->0 + Auto Stop)
    var fadeGain by mutableStateOf(1.0f)

    // One Man Band 11.0 Live Performance Controls (jmseq.dll)
    var fillHoldToRepeatActive by mutableStateOf(false)
    var touchSensitiveVariations by mutableStateOf(false)
    var barloopActive by mutableStateOf(false)
    var syncStopEnabled by mutableStateOf(false)
    var syncStartArmed by mutableStateOf(false)
    var blockTempoLocked by mutableStateOf(false)

    // One Man Band 11.0 5-Axis Humanizer (SmfEditHumanize 0..10) & Left-Hand Bass Walk / Mid-Measure Retrigger
    var humanizer5AxisEnabled by mutableStateOf(false)
    var leftHandBassWalkRetriggerEnabled by mutableStateOf(true)
    var humanizeBassVariety by mutableStateOf(0)
    var humanizeBassPatchSwitchEnabled by mutableStateOf(false)
    var humanizePitchVariety by mutableStateOf(0)
    var humanizeVelocityVariety by mutableStateOf(2)
    var humanizeNoteStartVariety by mutableStateOf(0)
    var humanizeNoteLengthVariety by mutableStateOf(0)

    // One Man Band 11.0 MultiVoice Routing (0 = Right, 1 = Left, 2 = Bass/Split, 3 = Off)
    var voice1Assignment by mutableStateOf(0)
    var voice2Assignment by mutableStateOf(0)
    var voice3Assignment by mutableStateOf(1)
    var voice4Assignment by mutableStateOf(0)

    // One Man Band 10 & 11.0 Per-Layer Harmony & Routing Mode (0=Off, 1=Normal RH, 2=Harmonia Dueto/Trio RH, 3=Left Poly, 4=Bass Split Mono, 5=Sustained/Octave)
    var voice1ModeId by mutableStateOf(1)
    var voice2ModeId by mutableStateOf(1)
    var voice3ModeId by mutableStateOf(3)
    var voice4ModeId by mutableStateOf(1)

    // Controle de Fonte de Áudio SoundFont (.sf2) vs Auto-Mapeamento GM de Teste
    var autoMapMultiVoiceSf2Enabled by mutableStateOf(true)

    // Modo Ajuda / Guia de Tutoriais Interativos (?) e Painel Superior Ativo
    var tutorialHelpModeEnabled by mutableStateOf(true)
    var activeTopPanelMode by mutableStateOf("none") // "none" | "style_browser" | "songbook"

    fun midiNoteName(note: Int): String {
        val names = arrayOf("C", "C#", "D", "D#", "E", "F", "F#", "G", "G#", "A", "A#", "B")
        val clamped = note.coerceIn(0, 127)
        val octave = (clamped / 12) - 2
        return "${names[clamped % 12]}$octave"
    }
    var velocityCurve by mutableStateOf(VelocityCurve.NORMAL)
    var fixedVelocity by mutableStateOf(100)

    fun applyTouchVelocityCurve(rawVelocity: Int): Int {
        val v = rawVelocity.coerceIn(1, 127)
        return when (velocityCurve) {
            VelocityCurve.NORMAL -> v
            VelocityCurve.SOFT -> {
                // Curva Soft (Mais fácil atingir fortíssimo com toque leve)
                val norm = kotlin.math.sqrt(v / 127.0)
                (norm * 127.0).toInt().coerceIn(1, 127)
            }
            VelocityCurve.HARD -> {
                // Curva Hard (Exige toque mais firme para atingir fortíssimo)
                val norm = (v / 127.0) * (v / 127.0)
                (16 + norm * 111.0).toInt().coerceIn(1, 127)
            }
            VelocityCurve.FIXED -> fixedVelocity.coerceIn(1, 127)
        }
    }
    var midiSchedulerMode by mutableStateOf(com.example.domain.midi.MidiSchedulerMode.AUTO)
    var soundOutputEngine by mutableStateOf(com.example.domain.soundfont.model.SoundOutputEngine.YAMAHA_HARDWARE)
    var connectedMidiDeviceName by mutableStateOf<String?>(null)
    val soundFontRepository = com.example.domain.soundfont.repository.OnDemandSoundFontRepository()
    val soundFontSynth = com.example.domain.soundfont.synth.SoundFontSynthEngine(soundFontRepository)
    val audioTrackBackend = com.example.domain.audio.AudioTrackBackend()
    val oboeAudioBackend = com.example.domain.audio.OboeAudioBackend(audioTrackBackend)
    var voiceManager: com.example.domain.arranger.VoiceManager? = null

    var polyphonyMode by mutableStateOf(128)

    fun setPolyphony(voices: Int) {
        val target = if (voices >= 128) 128 else 64
        polyphonyMode = target
        soundFontSynth.setPolyphony(target)
        com.example.domain.audio.NativeAudioBridge.setMaxPolyphony(target)
    }

    var requestTabSwitch: ((String) -> Unit)? = null

    fun openSynthForChannel(channel: Int) {
        com.example.domain.soundfont.synth.SoundFontSynthParamsManager.activeSelectedChannel = channel.coerceIn(0, 15)
        requestTabSwitch?.invoke("nord")
    }

    fun ensureSoundFontAudioActive(context: android.content.Context) {
        oboeAudioBackend.attachContext(context)
        oboeAudioBackend.maximizeSystemVolume(context)
        oboeAudioBackend.setRenderer(object : com.example.domain.audio.AudioRenderer {
            override fun render(buffer: FloatArray, frameCount: Int) {
                soundFontSynth.render(buffer, 0, frameCount)
            }
        })
        oboeAudioBackend.start(48000, 192)
    }

    fun setSoundOutput(engine: com.example.domain.soundfont.model.SoundOutputEngine, context: android.content.Context? = null) {
        // Silencia imediatamente notas e pedais de sustain em AMBOS os geradores (hardware + SF2) antes da troca
        com.example.domain.midi.GlobalMidiRouter.releaseAllLiveNotesAndSustain()
        safetyManager.panicMidi()
        for (ch in 0..15) {
            sendRawControlChange(ch, 64, 0, 0L)
            sendRawControlChange(ch, 66, 0, 0L)
            sendRawControlChange(ch, 123, 0, 0L)
            sendRawControlChange(ch, 120, 0, 0L)
        }
        soundFontSynth.panic()
        com.example.domain.audio.NativeAudioBridge.allNotesOff(-1)

        soundOutputEngine = engine
        if (engine != com.example.domain.soundfont.model.SoundOutputEngine.YAMAHA_HARDWARE) {
            // Limpa zonas nativas C++ de qualquer canal sem SoundFont atribuído para garantir 0% de vazamento
            for (ch in 0..15) {
                if (!com.example.domain.midi_core.MidiDispatcher.hasExplicitSoundFont(ch)) {
                    soundFontSynth.setChannelVoice(ch, null)
                    com.example.domain.audio.NativeAudioBridge.clearChannelZones(ch)
                }
            }
            context?.let {
                oboeAudioBackend.attachContext(it)
                oboeAudioBackend.maximizeSystemVolume(it)
            }
            oboeAudioBackend.setRenderer(object : com.example.domain.audio.AudioRenderer {
                override fun render(buffer: FloatArray, frameCount: Int) {
                    soundFontSynth.render(buffer, 0, frameCount)
                }
            })
            oboeAudioBackend.start(48000, 192)
        }
        MidiRhythmState.resetLastVoiceAppliedKey()
        com.example.domain.models.VoiceEngine.sendAllToDevice()
    }

    val midiInputPorts = java.util.concurrent.CopyOnWriteArrayList<android.media.midi.MidiInputPort>()
    private val buffer3 = object : ThreadLocal<ByteArray>() { override fun initialValue() = ByteArray(3) }
    private val buffer2 = object : ThreadLocal<ByteArray>() { override fun initialValue() = ByteArray(2) }

    val safetyManager = com.example.domain.midi.MidiSafetyManager(
        sendNoteOff = { ch, note, vel, ts ->
            sendRawNoteOff(ch, note, vel, ts)
        },
        sendControlChange = { ch, ctrl, value, ts ->
            sendRawControlChange(ch, ctrl, value, ts)
        }
    )

    fun panicMidi(timestampNs: Long = System.nanoTime()) {
        safetyManager.panicMidi(timestampNs)
    }
    
        val midiListeners = java.util.concurrent.CopyOnWriteArrayList<(status: Int, data1: Int, data2: Int) -> Unit>()
    val timestampedMidiListeners = java.util.concurrent.CopyOnWriteArrayList<(status: Int, data1: Int, data2: Int, timestampNs: Long) -> Unit>()
    val rawMidiListeners = java.util.concurrent.CopyOnWriteArrayList<(ByteArray) -> Unit>()
    val programChangeListeners = java.util.concurrent.CopyOnWriteArrayList<(channel: Int, bankMsb: Int, bankLsb: Int, program: Int) -> Unit>()
    
    val liveDrumParams = androidx.compose.runtime.mutableStateMapOf<Int, com.example.DrumKeyParams>()

    fun dispatchMidi(status: Int, data1: Int, data2: Int, timestampNs: Long = 0L) {
        val effectiveTimestamp = if (timestampNs != 0L) timestampNs else System.nanoTime()
        for (listener in timestampedMidiListeners) {
            try {
                listener(status, data1, data2, effectiveTimestamp)
            } catch (e: Exception) {
                e.printStackTrace()
            }
        }
        for (listener in midiListeners) {
            try {
                listener(status, data1, data2)
            } catch (e: Exception) {
                e.printStackTrace()
            }
        }
    }

    
    fun applyVelocityCurve(velocity: Int): Int {
        if (velocity == 0) return 0
        return when (velocityCurve) {
            VelocityCurve.NORMAL -> velocity
            VelocityCurve.SOFT -> (Math.pow(velocity / 127.0, 0.5) * 127).toInt().coerceIn(1, 127)
            VelocityCurve.HARD -> (Math.pow(velocity / 127.0, 2.0) * 127).toInt().coerceIn(1, 127)
            VelocityCurve.FIXED -> fixedVelocity.coerceIn(1, 127)
        }
    }
    
    fun sendProgramChangeRaw(channel: Int, program: Int, timestampNs: Long = System.nanoTime()) {
        val ports = midiInputPorts
        if (ports.isEmpty()) return
        val buffer = buffer2.get()!!
        val timestamp: Long = timestampNs
        ports.forEach { port ->
            try {
                buffer[0] = (0xC0 or (channel and 0x0F)).toByte()
                buffer[1] = (program and 0x7F).toByte()
                port.send(buffer, 0, 2, 0)
            } catch (e: Exception) {}
        }
    }

    fun sendProgramChange(channel: Int, bankMsb: Int, bankLsb: Int, program: Int, timestampNs: Long = System.nanoTime()) {
        programChangeListeners.forEach {
            try { it(channel, bankMsb, bankLsb, program) } catch (e: Exception) {}
        }
        val ports = midiInputPorts
        if (ports.isEmpty()) return
        
        val buffer = buffer3.get()!!
        val timestamp: Long = timestampNs
        
        ports.forEach { port ->
            try {
                // CC0 Bank MSB
                buffer[0] = (0xB0 or (channel and 0x0F)).toByte()
                buffer[1] = 0x00.toByte()
                buffer[2] = (bankMsb and 0x7F).toByte()
                port.send(buffer, 0, 3, 0)
                
                // CC32 Bank LSB
                buffer[0] = (0xB0 or (channel and 0x0F)).toByte()
                buffer[1] = 0x20.toByte()
                buffer[2] = (bankLsb and 0x7F).toByte()
                port.send(buffer, 0, 3, 0)
                
                // Program Change
                buffer[0] = (0xC0 or (channel and 0x0F)).toByte()
                buffer[1] = (program and 0x7F).toByte()
                port.send(buffer, 0, 2, 0)
            } catch (e: Exception) {
                e.printStackTrace()
            }
        }
    }

    fun sendControlChange(channel: Int, control: Int, value: Int, timestampNs: Long = System.nanoTime()) {
        safetyManager.registerChannelUsed(channel)
        sendRawControlChange(channel, control, value, timestampNs)
    }

    private fun sendRawControlChange(channel: Int, control: Int, value: Int, timestampNs: Long = System.nanoTime()) {
        val ports = midiInputPorts
        if (ports.isEmpty()) return
        val buffer = buffer3.get()!!
        buffer[0] = (0xB0 or (channel and 0x0F)).toByte()
        buffer[1] = (control and 0x7F).toByte()
        buffer[2] = (value and 0x7F).toByte()
        ports.forEach { port ->
            try {
                port.send(buffer, 0, 3, 0)
            } catch (e: Exception) {
                e.printStackTrace()
            }
        }
    }

    fun sendChannelPressure(channel: Int, pressure: Int, timestampNs: Long = System.nanoTime()) {
        val ports = midiInputPorts
        if (ports.isEmpty()) return
        
        val buffer = buffer2.get()!!
        val timestamp: Long = timestampNs
        
        ports.forEach { port ->
            try {
                buffer[0] = (0xD0 or (channel and 0x0F)).toByte()
                buffer[1] = (pressure and 0x7F).toByte()
                port.send(buffer, 0, 2, 0)
            } catch (e: Exception) {
                e.printStackTrace()
            }
        }
    }

    fun sendPitchBend(channel: Int, lsb: Int, msb: Int, timestampNs: Long = System.nanoTime()) {
        // Never send Pitch Bend to drum channels (Ch 9/10 or drum-flagged tracks)
        if (channel == 8 || channel == 9 || soundFontSynth.isChannelDrum(channel)) return
        val ports = midiInputPorts
        if (ports.isEmpty()) return
        
        val buffer = buffer3.get()!!
        val timestamp: Long = timestampNs
        
        ports.forEach { port ->
            try {
                buffer[0] = (0xE0 or (channel and 0x0F)).toByte()
                buffer[1] = (lsb and 0x7F).toByte()
                buffer[2] = (msb and 0x7F).toByte()
                port.send(buffer, 0, 3, 0)
            } catch (e: Exception) {
                e.printStackTrace()
            }
        }
    }

    fun sendSysEx(data: ByteArray, timestampNs: Long = System.nanoTime()) {
        val ports = midiInputPorts
        if (ports.isEmpty()) return
        ports.forEach { port ->
            try {
                port.send(data, 0, data.size, 0)
            } catch (e: Exception) {
                e.printStackTrace()
            }
        }
    }

    // Yamaha PSR-S750 Hardware Drum Channels (Channels 9 & 10 / 0-indexed 8 & 9)
    // Envio MIDI 100% limpo (3 bytes por golpe) sem NRPN 0x14 de filtro abafando o kit!
    private val hardwareDrumRrStep = Array(2) { ByteArray(128) }
    private val hardwareChannelRrEnabled = BooleanArray(18) { false }

    fun setHardwareChannelRoundRobin(channel: Int, enabled: Boolean) {
        if (channel in hardwareChannelRrEnabled.indices) {
            hardwareChannelRrEnabled[channel] = enabled
        }
    }

    fun resetHardwareDrumRoundRobin() {
        for (i in hardwareDrumRrStep.indices) {
            hardwareDrumRrStep[i].fill(0)
        }
    }

    fun sendNoteOn(channel: Int, note: Int, velocity: Int, timestampNs: Long = System.nanoTime()) {
        val isHardwareDrumCh = (channel == 8 || channel == 9)
        if (isHardwareDrumCh && velocity > 0) {
            val key = note and 0x7F
            // Hi-Hat Choke Group on PSR-S750 XG (Closed 42 / Pedal 44 chokes Open 46)
            if (key == 42 || key == 44) {
                safetyManager.onNoteOff(channel, 46)
                sendRawNoteOff(channel, 46, 0, timestampNs)
            }
        }
        safetyManager.onNoteOn(channel, note, velocity)
        sendRawNoteOn(channel, note, velocity, timestampNs)
    }

    private fun sendRawNoteOn(channel: Int, note: Int, velocity: Int, timestampNs: Long = System.nanoTime()) {
        val ports = midiInputPorts
        if (ports.isEmpty()) return
        val buffer = buffer3.get()!!
        buffer[0] = (0x90 or (channel and 0x0F)).toByte()
        buffer[1] = (note and 0x7F).toByte()
        buffer[2] = (velocity and 0x7F).toByte()
        ports.forEach { port ->
            try {
                port.send(buffer, 0, 3, 0)
            } catch (e: Exception) {
                e.printStackTrace()
            }
        }
    }

    fun sendNoteOff(channel: Int, note: Int, velocity: Int, timestampNs: Long = System.nanoTime()) {
        safetyManager.onNoteOff(channel, note)
        sendRawNoteOff(channel, note, velocity, timestampNs)
    }

    private fun sendRawNoteOff(channel: Int, note: Int, velocity: Int, timestampNs: Long = System.nanoTime()) {
        val ports = midiInputPorts
        if (ports.isEmpty()) return
        val buffer = buffer3.get()!!
        buffer[0] = (0x80 or (channel and 0x0F)).toByte()
        buffer[1] = (note and 0x7F).toByte()
        buffer[2] = (velocity and 0x7F).toByte()
        ports.forEach { port ->
            try {
                port.send(buffer, 0, 3, 0)
            } catch (e: Exception) {
                e.printStackTrace()
            }
        }
    }
}

var pendingSharedUrl by mutableStateOf("")

class MainActivity : ComponentActivity() {
    private var midiManager: MidiManager? = null
    private val midiDevices = mutableListOf<android.media.midi.MidiDevice>()
    private val midiPorts = mutableListOf<android.media.midi.MidiOutputPort>()
    private val midiReceivers = mutableListOf<android.media.midi.MidiReceiver>()
    private val openedDeviceIds = java.util.concurrent.ConcurrentHashMap.newKeySet<Int>()

    
    override fun onNewIntent(intent: android.content.Intent) {
        super.onNewIntent(intent)
        handleIntent(intent)
    }

    private fun handleIntent(intent: android.content.Intent) {
        if (intent.action == android.content.Intent.ACTION_SEND && intent.type == "text/plain") {
            val sharedText = intent.getStringExtra(android.content.Intent.EXTRA_TEXT)
            if (sharedText != null) {
                // Extract URL if there is extra text (like "Check out this video: https://...")
                val urlRegex = "https?://[a-zA-Z0-9./?=_-]+".toRegex()
                val match = urlRegex.find(sharedText)
                if (match != null) {
                    pendingSharedUrl = match.value
                    android.widget.Toast.makeText(this, "URL received! Select a pad and use 'Web Audio'.", android.widget.Toast.LENGTH_LONG).show()
                } else {
                    pendingSharedUrl = sharedText
                }
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        
        // Setup MIDI
        midiManager = getSystemService(Context.MIDI_SERVICE) as? MidiManager
        setupMidi()
        com.example.domain.midi.GlobalMidiRouter.start()
        // Force MidiRhythmState initialization so its timestampedMidiListeners recording hook is registered immediately
        MidiRhythmState.tracks
        handleIntent(intent)

        // Initialize SoundFont synthesis & DSP parameters + 48000 Hz Oboe engine
        com.example.domain.soundfont.synth.SoundFontSynthParamsManager.init(this)
        MidiState.ensureSoundFontAudioActive(this)

        // Initialize SoundFont library indexing in background and re-bind saved channel voices safely on Main thread
        lifecycleScope.launch(kotlinx.coroutines.Dispatchers.IO) {
            try {
                com.example.domain.soundfont.repository.SoundFontStorageManager.scanAll(this@MainActivity)
                com.example.domain.soundfont.synth.SoundFontSynthParamsManager.syncAllToNative()
            } catch (t: Throwable) {
                android.util.Log.e("MainActivity", "Startup SoundFont scan error: ${t.message}")
            }
            kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Main) {
                try {
                    MidiState.voiceManager?.let { vm ->
                        vm.applyLoadedMappingsToEngine()
                    }
                } catch (t: Throwable) {
                    android.util.Log.e("MainActivity", "Startup VoiceManager sync error: ${t.message}")
                }
            }
        }

        enableEdgeToEdge()
        setContent {
            MyApplicationTheme {
                var showRhythmCreator by remember { mutableStateOf(false) }
                
                var currentTab by remember { mutableStateOf("arranger") }
                var aiTabSubMode by remember { mutableStateOf("ai") } // "ai" = IA Ritmos | "midi" = Configurações MIDI
                DisposableEffect(Unit) {
                    MidiState.requestTabSwitch = { tab ->
                        if (tab == "midi") {
                            aiTabSubMode = "midi"
                            currentTab = "ai"
                        } else {
                            if (tab == "ai") aiTabSubMode = "ai"
                            currentTab = tab
                        }
                    }
                    onDispose { MidiState.requestTabSwitch = null }
                }
                LaunchedEffect(currentTab, aiTabSubMode) {
                    com.example.domain.midi.GlobalMidiRouter.releaseAllLiveNotesAndSustain()
                    MidiState.currentTab = if (currentTab == "ai" && aiTabSubMode == "midi") "midi" else currentTab
                    if (currentTab != "creator" && !MidiRhythmState.isRecording) {
                        com.example.domain.midi.GlobalMidiRouter.overrideRightHandChannel = null
                    }
                    if (currentTab == "arranger" && MidiRhythmState.isPlaying) {
                        // Mantém o ritmo do Criador tocando ao ir para a tela principal (Arranjador)
                        // para que o usuário possa testar os parâmetros dos motores de arranjo (Korg/Yamaha/Ketron/Roland)
                        // em tempo real antes de salvar o .sty. Apenas desativa a gravação armada se estiver gravando.
                        if (MidiRhythmState.isRecording) {
                            MidiRhythmState.isRecording = false
                        }
                    } else if (currentTab == "creator" && MidiState.isMainArrangerPlaying) {
                        MidiState.stopMainArrangerEngine?.invoke()
                    }
                }

                androidx.activity.compose.BackHandler(enabled = currentTab != "arranger") {
                    if (currentTab == "ai" && aiTabSubMode == "midi") {
                        aiTabSubMode = "ai"
                    } else {
                        currentTab = "arranger"
                    }
                }

                Scaffold(
                    modifier = Modifier.fillMaxSize(),
                    topBar = {
                        TabRow(
                            modifier = Modifier.statusBarsPadding(),
                            selectedTabIndex = when(currentTab) {
                                "arranger" -> 0
                                "creator" -> 1
                                "nord" -> 2
                                "ai" -> 3
                                else -> 0
                            }
                        ) {
                            Tab(
                                selected = currentTab == "arranger",
                                onClick = { currentTab = "arranger" },
                                modifier = Modifier.testTag("tab_arranger"),
                                text = { Text("Arranjador", fontSize = 11.sp, maxLines = 1, softWrap = false) },
                                icon = { Icon(Icons.Default.PlayArrow, contentDescription = "Arranjador") }
                            )
                            Tab(
                                selected = currentTab == "creator",
                                onClick = { currentTab = "creator" },
                                modifier = Modifier.testTag("tab_creator"),
                                text = { Text("Criador", fontSize = 11.sp, maxLines = 1, softWrap = false) },
                                icon = { Icon(Icons.Default.Edit, contentDescription = "Ritmos") }
                            )
                            Tab(
                                selected = currentTab == "nord",
                                onClick = { currentTab = "nord" },
                                modifier = Modifier.testTag("tab_nord"),
                                text = { Text("Leitor Nord", fontSize = 11.sp, maxLines = 1, softWrap = false) },
                                icon = { Text("🎹", fontSize = 16.sp) }
                            )
                            Tab(
                                selected = currentTab == "ai",
                                onClick = {
                                    if (currentTab == "ai" && aiTabSubMode == "midi") {
                                        aiTabSubMode = "ai"
                                    }
                                    currentTab = "ai"
                                },
                                modifier = Modifier.testTag("tab_ai_studio"),
                                text = { Text("IA Ritmos", fontSize = 11.sp, maxLines = 1, softWrap = false) },
                                icon = {
                                    Icon(
                                        painter = androidx.compose.ui.res.painterResource(id = R.drawable.ic_ai_sparkle),
                                        contentDescription = "IA Ritmos"
                                    )
                                }
                            )
                        }
                    }
                ) { innerPadding ->
                    Box(modifier = Modifier.padding(innerPadding)) {
                        when (currentTab) {
                            "arranger" -> {
                                com.example.ui.arranger.ArrangerScreen(
                                    onOpenSettings = {
                                        aiTabSubMode = "midi"
                                        currentTab = "ai"
                                    }
                                )
                            }
                            "creator" -> {
                                // Full screen creator view 
                                com.example.MidiRhythmCreatorDialog(
                                    visible = true,
                                    onDismiss = { currentTab = "arranger" }
                                )
                            }
                            "nord" -> {
                                com.example.ui.arranger.NordReaderTabScreen()
                            }
                            "ai" -> {
                                Column(modifier = Modifier.fillMaxSize()) {
                                    Surface(
                                        color = MaterialTheme.colorScheme.surfaceContainer,
                                        tonalElevation = 2.dp,
                                        modifier = Modifier.fillMaxWidth()
                                    ) {
                                        Row(
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .padding(horizontal = 12.dp, vertical = 6.dp),
                                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                                            verticalAlignment = Alignment.CenterVertically
                                        ) {
                                            FilterChip(
                                                selected = aiTabSubMode == "ai",
                                                onClick = { aiTabSubMode = "ai" },
                                                modifier = Modifier
                                                    .weight(1f)
                                                    .heightIn(min = 48.dp)
                                                    .testTag("subtab_ai_studio"),
                                                leadingIcon = {
                                                    Icon(
                                                        painter = androidx.compose.ui.res.painterResource(id = R.drawable.ic_ai_sparkle),
                                                        contentDescription = null,
                                                        modifier = Modifier.size(18.dp)
                                                    )
                                                },
                                                label = {
                                                    Text(
                                                        text = "IA Ritmos",
                                                        fontWeight = FontWeight.SemiBold,
                                                        maxLines = 1,
                                                        softWrap = false
                                                    )
                                                }
                                            )
                                            FilterChip(
                                                selected = aiTabSubMode == "midi",
                                                onClick = { aiTabSubMode = "midi" },
                                                modifier = Modifier
                                                    .weight(1f)
                                                    .heightIn(min = 48.dp)
                                                    .testTag("subtab_midi_settings"),
                                                leadingIcon = {
                                                    Icon(
                                                        imageVector = Icons.Default.Settings,
                                                        contentDescription = null,
                                                        modifier = Modifier.size(18.dp)
                                                    )
                                                },
                                                label = {
                                                    Text(
                                                        text = "Config. MIDI",
                                                        fontWeight = FontWeight.SemiBold,
                                                        maxLines = 1,
                                                        softWrap = false
                                                    )
                                                }
                                            )
                                        }
                                    }

                                    Box(modifier = Modifier.weight(1f).fillMaxWidth()) {
                                        if (aiTabSubMode == "midi") {
                                            SettingsScreen(
                                                viewModel = androidx.lifecycle.viewmodel.compose.viewModel(),
                                                onBack = { aiTabSubMode = "ai" }
                                            )
                                        } else {
                                            com.example.ui.ai.AiStyleStudioScreen(
                                                onOpenCreator = { currentTab = "creator" },
                                                onOpenArranger = { currentTab = "arranger" }
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    override fun onResume() {
        super.onResume()
    }

    override fun onPause() {
        super.onPause()
    }
    
    private fun setupMidi() {

        val handler = Handler(Looper.getMainLooper())
        midiManager?.devices?.forEach { deviceInfo ->
            openMidiDevice(deviceInfo, handler)
        }
        
        midiManager?.registerDeviceCallback(object : MidiManager.DeviceCallback() {
            override fun onDeviceAdded(device: android.media.midi.MidiDeviceInfo) {
                openMidiDevice(device, handler)
            }
            override fun onDeviceRemoved(device: android.media.midi.MidiDeviceInfo) {
                openedDeviceIds.remove(device.id)
                // Remove from midiInputPorts to prevent exceptions
                val iterator = MidiState.midiInputPorts.iterator()
                while (iterator.hasNext()) {
                    val port = iterator.next()
                    try {
                        port.close()
                    } catch (e: Exception) {
                        e.printStackTrace()
                    }
                }
                MidiState.midiInputPorts.clear()
                MidiState.connectedMidiDeviceName = null

                val portsIterator = midiPorts.iterator()
                while (portsIterator.hasNext()) {
                    val port = portsIterator.next()
                    try {
                        port.close()
                    } catch (e: Exception) {
                        e.printStackTrace()
                    }
                }
                midiPorts.clear()

                val deviceIterator = midiDevices.iterator()
                while (deviceIterator.hasNext()) {
                    val dev = deviceIterator.next()
                    if (dev.info.id == device.id) {
                        try {
                            dev.close()
                        } catch (e: Exception) {
                            e.printStackTrace()
                        }
                        deviceIterator.remove()
                    }
                }
                midiReceivers.clear()
            }
        }, handler)
    }
    
    private fun openMidiDevice(deviceInfo: android.media.midi.MidiDeviceInfo, handler: Handler) {
        if (!openedDeviceIds.add(deviceInfo.id)) {
            return
        }
        val numOutputs = deviceInfo.outputPortCount
        val numInputs = deviceInfo.inputPortCount
        if (numOutputs > 0 || numInputs > 0) {
            midiManager?.openDevice(deviceInfo, { device ->
                if (device != null) {
                    midiDevices.add(device)
                    if (numInputs > 0) {
                        for (i in 0 until numInputs) {
                            val inputPort = device.openInputPort(i)
                            if (inputPort != null) {
                                val devName = deviceInfo.properties.getString(android.media.midi.MidiDeviceInfo.PROPERTY_NAME) ?: "Yamaha PSR-S750"
                                android.util.Log.d("MIDI-OPEN", "Added inputPort from device: $devName")
                                MidiState.connectedMidiDeviceName = devName
                                MidiState.midiInputPorts.add(inputPort)
                                if (MidiRhythmState.isLocalControlOff) {
                                    for (ch in 0..15) {
                                        MidiState.sendControlChange(ch, 122, 0)
                                    }
                                }
                                com.example.domain.models.VoiceEngine.sendAllToDevice()
                                android.os.Handler(android.os.Looper.getMainLooper()).post {
                                    android.widget.Toast.makeText(this@MainActivity, "MIDI Conectado (Out): $devName", android.widget.Toast.LENGTH_SHORT).show()
                                }
                            }
                        }
                    }
                    
                    if (numOutputs > 0) {
                        for (outIndex in 0 until numOutputs) {
                        val outputPort = device.openOutputPort(outIndex)
                        if (outputPort != null) {
                        android.util.Log.d("MIDI-OPEN", "Added outputPort $outIndex from device: ${deviceInfo.properties.getString(android.media.midi.MidiDeviceInfo.PROPERTY_NAME)}")
                        val receiver = object : MidiReceiver() {
                            var runningStatus = 0
                            var inSysEx = false
                            override fun onSend(msg: ByteArray, offset: Int, count: Int, timestamp: Long) {
                                // 1. Send raw buffer only when listeners exist and not a single-byte realtime heartbeat (0xF8 Clock / 0xFE Active Sensing)
                                val rawListeners = MidiState.rawMidiListeners
                                val isSingleRealtime = count == 1 && ((msg[offset].toInt() and 0xFF) >= 0xF8)
                                if (rawListeners.isNotEmpty() && !isSingleRealtime && count > 0) {
                                    val rawMsg = msg.sliceArray(offset until offset + count)
                                    for (idx in 0 until rawListeners.size) {
                                        try { rawListeners[idx](rawMsg) } catch (_: Throwable) {}
                                    }
                                }

                                // 2. Original parser for ArrangerEngine (Notes/Chords)
                                var i = 0
                                while (i < count) {
                                    var status = msg[offset + i].toInt() and 0xFF
                                    
                                    if (inSysEx) {
                                        while (i < count && (msg[offset + i].toInt() and 0xFF) != 0xF7) {
                                            i++
                                        }
                                        if (i < count) {
                                            i++ // consume F7
                                            inSysEx = false
                                        }
                                        continue
                                    }
                                    
                                    if (status >= 0xF8) {
                                        i++
                                        continue // Ignore realtime for note processing
                                    }
                                    
                                    if (status == 0xF0) {
                                        inSysEx = true
                                        while (i < count && (msg[offset + i].toInt() and 0xFF) != 0xF7) {
                                            i++
                                        }
                                        if (i < count) {
                                            i++ // consume F7
                                            inSysEx = false
                                        }
                                        continue
                                    }
                                    
                                    if (status >= 0x80) {
                                        runningStatus = status
                                        i++
                                    } else {
                                        status = runningStatus
                                    }
                                    
                                    val command = status and 0xF0
                                    val dataLength = if (command == 0xC0 || command == 0xD0) 1 else 2
                                    
                                    if (i + dataLength <= count) {
                                        val data1 = msg[offset + i].toInt() and 0x7F
                                        val rawData2 = if (dataLength == 2) msg[offset + i + 1].toInt() and 0x7F else 0
                                        i += dataLength
                                        
                                        val data2 = if (command == 0x90 && rawData2 > 0) MidiState.applyVelocityCurve(rawData2) else rawData2
                                        
                                        if (command >= 0x80 && command < 0xF0) {
                                            MidiState.dispatchMidi(status, data1, data2, timestamp)
                                        }
                                    } else {
                                        break
                                    }
                                }
                            }
                        }
                        outputPort.connect(receiver)
                        
                        midiDevices.add(device)
                        midiPorts.add(outputPort)
                        midiReceivers.add(receiver)
                        }
                        }
                    }
                }
            }, handler)
        }
    }
}

// Triggering fresh deployment 3
// Triggering fresh deployment 4
