package com.example.domain.preset

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.example.MidiState
import com.example.domain.models.VoiceEngine
import com.example.domain.soundfont.model.SoundFontVoice
import com.example.domain.soundfont.model.SoundOutputEngine

/**
 * Modos de Camada (Sub-Voice Mode) unificados entre One Man Band 10 e One Man Band 11.0:
 * - 0: Desligado (Off)
 * - 1: Normal Upper (Right Hand Polifônico)
 * - 2: Harmonia Automática Dueto/Trio (Close / Wide Harmony na Mão Direita baseada no acorde da Mão Esquerda)
 * - 3: Mão Esquerda Lower (Left Hand Polifônico / 2-Hands)
 * - 4: Solo Monofônico / Bass Split (Toca a nota mais grave do acorde da Mão Esquerda)
 */
enum class MultiVoiceLayerMode(val modeId: Int, val shortLabel: String, val fullLabel: String, val descriptionPt: String) {
    OFF(0, "0: Off", "Mode 0: Desligado (Off)", "Desativa completamente esta camada do MultiVoice."),
    NORMAL_UPPER(1, "1: Upper RH", "Mode 1: Normal Upper (Mão Direita)", "Toca polifonicamente na mão direita acima do ponto de Split."),
    HARMONY_DUET(2, "2: Harmonia Dueto", "Mode 2: Harmonia Automática Dueto/Trio", "Gera automaticamente 2ª e 3ª vozes de harmonia na mão direita seguindo o acorde da mão esquerda!"),
    LEFT_LOWER(3, "3: Lower LH", "Mode 3: Mão Esquerda Lower (Polifônico)", "Toca o acorde/pad completo na mão esquerda abaixo do ponto de Split."),
    BASS_SPLIT(4, "4: Bass Split", "Mode 4: Solo Monofônico / Bass Split", "Toca apenas a nota mais grave (fundamental/baixo) pressionada na mão esquerda.");

    companion object {
        fun fromModeId(id: Int): MultiVoiceLayerMode = values().firstOrNull { it.modeId == id } ?: NORMAL_UPPER
    }
}

enum class MultiVoiceBankEdition(val code: String, val label: String) {
    PSR_S750("PSR_S750", "PSR-S750 + DSP (36)"),
    OMB11("OMB11", "OMB 11 (42)"),
    OMB10("OMB10", "OMB 10 (48)"),
    ALL("ALL", "Todos (126)")
}

data class MultiVoiceLayerSpec(
    val slot: Int,          // 1 = V1 (CH_RIGHT1), 2 = V2 (CH_RIGHT2), 3 = V3 (CH_LEFT), 4 = V4 (CH_RIGHT3)
    val patch: Int,         // GM Program 0..127
    val patchName: String,
    val volume: Int,        // 0..127
    val bankMsb: Int = 0,
    val bankLsb: Int = 0,
    val pan: Int = -1,      // -1 = center (64)
    val reverb: Int = -1,   // -1 = default (40)
    val chorus: Int = -1,   // -1 = default (0)
    val dsp: Int = -1,      // -1 = default (0); 0..127 = CC#94 Variation/DSP Send
    val modulation: Int = 0,// CC#1 Modulation (ex: 100 no Hammond Organ #15)
    val octave: Int = 0,    // -2 .. +2 oitavas
    val flag: Int = 1,      // 1 = RH (Right Hand), -1 = LH (Left Hand Polyphonic), 0 = Split/LH (Bass Monophonic)
    val omb11ModeId: Int = -1 // Se >= 0, usa o mode_id oficial do OMB 11 (0..5)
) {
    val program: Int get() = patch

    /**
     * Converte o flag/omb11ModeId para o MultiVoiceLayerMode (0..4) exibido no Endereçador de Camadas.
     */
    val effectiveLayerMode: MultiVoiceLayerMode
        get() = when (omb11ModeId) {
            0 -> MultiVoiceLayerMode.OFF
            1 -> MultiVoiceLayerMode.NORMAL_UPPER
            2, 3 -> MultiVoiceLayerMode.HARMONY_DUET
            4 -> MultiVoiceLayerMode.LEFT_LOWER
            5 -> MultiVoiceLayerMode.BASS_SPLIT
            else -> when {
                flag > 0 -> MultiVoiceLayerMode.NORMAL_UPPER
                flag < 0 -> MultiVoiceLayerMode.LEFT_LOWER
                else -> MultiVoiceLayerMode.BASS_SPLIT
            }
        }

    /**
     * Modo de roteamento interno no GlobalMidiRouter:
     * 0 = Right Hand (RH)
     * 1 = Left Hand (LH - Acorde/Pad polifônico abaixo do Split)
     * 2 = Split/LH (Nota mais grave monofônica da mão esquerda)
     * 3 = Off
     */
    val routingAssignment: Int
        get() = when (effectiveLayerMode) {
            MultiVoiceLayerMode.OFF -> 3
            MultiVoiceLayerMode.NORMAL_UPPER, MultiVoiceLayerMode.HARMONY_DUET -> 0
            MultiVoiceLayerMode.LEFT_LOWER -> 1
            MultiVoiceLayerMode.BASS_SPLIT -> 2
        }
}

data class MultiVoicePreset(
    val id: Int,
    val displayIndex: Int,
    val edition: String, // "PSR_S750" (36 Presets com DSP), "OMB11" (42 Presets) ou "OMB10" (48 Presets)
    val name: String,
    val closeHarmony: Boolean = false,
    val wideHarmony: Boolean = false,
    val styleTag: String = "",
    val dspConfig: MultiVoiceDspConfig? = null,
    val voices: List<MultiVoiceLayerSpec>
) {
    val bankNumber: Int get() = ((displayIndex - 1) / 12) + 1
    val slotInBank: Int get() = ((displayIndex - 1) % 12) + 1
}

/**
 * Catálogo Unificado dos 90 MultiVoices Oficiais:
 * - One Man Band 11.0 (`multivoices_omb11_completo.json`): 42 Presets Oficiais (IDs 1..42)
 * - One Man Band 10.0 (`multivoices_omb10.json`): 48 Presets Oficiais (IDs 101..148, exibidos como #1..#48 na aba OMB 10)
 * Inclui Endereçador de SoundFont (.sf2 / .sfz) por Camada (V1..V4) e seletor de Modo/Harmonia por Camada.
 */
object MultiVoicePresetBank {

    var activeEdition by mutableStateOf(MultiVoiceBankEdition.PSR_S750)
    var selectedStyleFilter by mutableStateOf("Todos")
    var selectedPresetId by mutableStateOf<Int?>(null)

    // Endereçamento manual de SoundFont (.sf2/.sfz) salvo por (presetId, slot 1..4)
    val presetLayerSf2Bindings = mutableStateMapOf<String, SoundFontVoice>()

    // Endereçamento manual de Voz Yamaha PSR-S750 (MSB/LSB/PC do Data List) salvo por (presetId, slot 1..4)
    val presetLayerYamahaBindings = mutableStateMapOf<String, com.example.YamahaVoice>()

    // Override de Modo (0..4) salvo por (presetId, slot 1..4)
    val presetLayerModeOverrides = mutableStateMapOf<String, Int>()

    // Override global por slot (1..4) para quando o usuário endereça um .SF2 ou Voz Yamaha diretamente na camada atual
    val currentSlotSf2Override = mutableStateMapOf<Int, SoundFontVoice?>()
    val currentSlotYamahaOverride = mutableStateMapOf<Int, com.example.YamahaVoice?>()

    // Combinações personalizadas criadas pelo usuário (Yamaha PSR-S750 + SoundFont + Harmonia OMB)
    val customUserPresets = androidx.compose.runtime.mutableStateListOf<MultiVoicePreset>()

    val omb11Presets: List<MultiVoicePreset> = listOf(
        // ================= OMB 11.0 — BANCO 1 (#1..#12) =================
        MultiVoicePreset(1, 1, "OMB11", "Organ Guitar", voices = listOf(
            MultiVoiceLayerSpec(1, 18, "Rock Organ", 127, octave = 1, omb11ModeId = 4),
            MultiVoiceLayerSpec(2, 26, "Electric Guitar (jazz)", 80, octave = 0, omb11ModeId = 1),
            MultiVoiceLayerSpec(3, 16, "Drawbar Organ", 110, octave = 2, omb11ModeId = 5)
        )),
        MultiVoicePreset(2, 2, "OMB11", "Strings", voices = listOf(
            MultiVoiceLayerSpec(1, 48, "String Ensemble 1", 127, octave = 0, omb11ModeId = 1),
            MultiVoiceLayerSpec(2, 49, "String Ensemble 2", 127, octave = 0, omb11ModeId = 1),
            MultiVoiceLayerSpec(3, 48, "String Ensemble 1", 100, octave = 1, omb11ModeId = 5)
        )),
        MultiVoicePreset(3, 3, "OMB11", "Strings 2h", voices = listOf(
            MultiVoiceLayerSpec(1, 48, "String Ensemble 1", 110, octave = 0, omb11ModeId = 4),
            MultiVoiceLayerSpec(2, 48, "String Ensemble 1", 110, octave = 0, omb11ModeId = 1),
            MultiVoiceLayerSpec(3, 51, "SynthStrings 2", 110, octave = 2, omb11ModeId = 5)
        )),
        MultiVoicePreset(4, 4, "OMB11", "Trmlo Strings", voices = listOf(
            MultiVoiceLayerSpec(1, 44, "Tremolo Strings", 127, octave = 0, omb11ModeId = 1),
            MultiVoiceLayerSpec(2, 51, "SynthStrings 2", 127, octave = 0, omb11ModeId = 1),
            MultiVoiceLayerSpec(3, 44, "Tremolo Strings", 100, octave = 2, omb11ModeId = 5)
        )),
        MultiVoicePreset(5, 5, "OMB11", "Strings Horns", closeHarmony = true, voices = listOf(
            MultiVoiceLayerSpec(1, 48, "String Ensemble 1", 100, octave = 0, omb11ModeId = 2),
            MultiVoiceLayerSpec(2, 57, "Trombone", 100, octave = 0, omb11ModeId = 1),
            MultiVoiceLayerSpec(3, 60, "French Horn", 110, octave = 0, omb11ModeId = 5),
            MultiVoiceLayerSpec(4, 48, "String Ensemble 1", 100, octave = 2, omb11ModeId = 5)
        )),
        MultiVoicePreset(6, 6, "OMB11", "Violin", voices = listOf(
            MultiVoiceLayerSpec(1, 40, "Violin", 127, octave = 0, omb11ModeId = 1),
            MultiVoiceLayerSpec(3, 48, "String Ensemble 1", 100, octave = 2, omb11ModeId = 5)
        )),
        MultiVoicePreset(7, 7, "OMB11", "Choir2h", voices = listOf(
            MultiVoiceLayerSpec(1, 52, "Choir Aahs", 127, octave = 0, omb11ModeId = 4),
            MultiVoiceLayerSpec(2, 94, "Pad 7 (halo)", 100, octave = 0, omb11ModeId = 1),
            MultiVoiceLayerSpec(3, 50, "SynthStrings 1", 110, octave = 2, omb11ModeId = 5)
        )),
        MultiVoicePreset(8, 8, "OMB11", "Voices", voices = listOf(
            MultiVoiceLayerSpec(1, 54, "Synth Voice", 100, octave = 0, omb11ModeId = 4),
            MultiVoiceLayerSpec(2, 54, "Synth Voice", 90, octave = 1, omb11ModeId = 1),
            MultiVoiceLayerSpec(3, 20, "Reed Organ", 90, octave = 1, omb11ModeId = 5)
        )),
        MultiVoicePreset(9, 9, "OMB11", "Accord Violin", voices = listOf(
            MultiVoiceLayerSpec(1, 21, "Accordion", 110, octave = 0, omb11ModeId = 1),
            MultiVoiceLayerSpec(2, 40, "Violin", 110, octave = 0, omb11ModeId = 1),
            MultiVoiceLayerSpec(3, 21, "Accordion", 100, octave = 1, omb11ModeId = 5)
        )),
        MultiVoicePreset(10, 10, "OMB11", "Tango Acrdn", voices = listOf(
            MultiVoiceLayerSpec(1, 23, "Tango Accordion", 90, octave = 0, omb11ModeId = 1),
            MultiVoiceLayerSpec(2, 23, "Tango Accordion", 80, octave = 0, omb11ModeId = 1),
            MultiVoiceLayerSpec(3, 23, "Tango Accordion", 80, octave = 2, omb11ModeId = 5)
        )),
        MultiVoicePreset(11, 11, "OMB11", "Acrdn 2h", voices = listOf(
            MultiVoiceLayerSpec(1, 21, "Accordion", 127, octave = 0, omb11ModeId = 4),
            MultiVoiceLayerSpec(3, 21, "Accordion", 127, octave = 1, omb11ModeId = 5)
        )),
        MultiVoicePreset(12, 12, "OMB11", "Polysyn", voices = listOf(
            MultiVoiceLayerSpec(1, 90, "Pad 3 (polysynth)", 110, octave = 0, omb11ModeId = 1),
            MultiVoiceLayerSpec(2, 81, "Lead 2 (sawtooth)", 110, octave = 0, omb11ModeId = 1),
            MultiVoiceLayerSpec(3, 90, "Pad 3 (polysynth)", 100, octave = 2, omb11ModeId = 5)
        )),

        // ================= OMB 11.0 — BANCO 2 (#13..#24) =================
        MultiVoicePreset(13, 13, "OMB11", "Church Orgn", closeHarmony = true, voices = listOf(
            MultiVoiceLayerSpec(1, 19, "Church Organ", 110, octave = 0, omb11ModeId = 2),
            MultiVoiceLayerSpec(2, 19, "Church Organ", 80, octave = 0, omb11ModeId = 1),
            MultiVoiceLayerSpec(3, 19, "Church Organ", 100, octave = 1, omb11ModeId = 5)
        )),
        MultiVoicePreset(14, 14, "OMB11", "Hamnd 2h", voices = listOf(
            MultiVoiceLayerSpec(1, 16, "Drawbar Organ", 110, octave = 1, omb11ModeId = 4),
            MultiVoiceLayerSpec(3, 16, "Drawbar Organ", 100, octave = 2, omb11ModeId = 5)
        )),
        MultiVoicePreset(15, 15, "OMB11", "Hamnd", voices = listOf(
            MultiVoiceLayerSpec(1, 16, "Drawbar Organ", 127, pan = 20, chorus = 100, modulation = 100, octave = 0, omb11ModeId = 1),
            MultiVoiceLayerSpec(3, 16, "Drawbar Organ", 100, octave = 2, omb11ModeId = 5)
        )),
        MultiVoicePreset(16, 16, "OMB11", "Brass", voices = listOf(
            MultiVoiceLayerSpec(1, 61, "Brass Section", 120, octave = 0, omb11ModeId = 1),
            MultiVoiceLayerSpec(3, 50, "SynthStrings 1", 110, octave = 1, omb11ModeId = 5)
        )),
        MultiVoicePreset(17, 17, "OMB11", "Flute Bass", voices = listOf(
            MultiVoiceLayerSpec(1, 73, "Flute", 127, octave = 0, omb11ModeId = 1),
            MultiVoiceLayerSpec(2, 35, "Fretless Bass", 100, octave = -2, omb11ModeId = 1),
            MultiVoiceLayerSpec(3, 64, "Soprano Sax", 80, octave = 2, omb11ModeId = 5)
        )),
        MultiVoicePreset(18, 18, "OMB11", "Flute Duet", closeHarmony = true, voices = listOf(
            MultiVoiceLayerSpec(1, 73, "Flute", 110, octave = 0, omb11ModeId = 2),
            MultiVoiceLayerSpec(3, 48, "String Ensemble 1", 100, octave = 2, omb11ModeId = 5)
        )),
        MultiVoicePreset(19, 19, "OMB11", "Synth Brass", voices = listOf(
            MultiVoiceLayerSpec(1, 62, "Synth Brass 1", 110, octave = 0, omb11ModeId = 1),
            MultiVoiceLayerSpec(2, 81, "Lead 2 (sawtooth)", 110, octave = 0, omb11ModeId = 1),
            MultiVoiceLayerSpec(3, 63, "Synth Brass 2", 100, octave = 2, omb11ModeId = 5)
        )),
        MultiVoicePreset(20, 20, "OMB11", "Trumpet", voices = listOf(
            MultiVoiceLayerSpec(1, 56, "Trumpet", 110, octave = 0, omb11ModeId = 1),
            MultiVoiceLayerSpec(2, 57, "Trombone", 110, octave = 0, omb11ModeId = 1),
            MultiVoiceLayerSpec(3, 50, "SynthStrings 1", 100, octave = 2, omb11ModeId = 5)
        )),
        MultiVoicePreset(21, 21, "OMB11", "Clarinet Tirol", closeHarmony = true, voices = listOf(
            MultiVoiceLayerSpec(1, 71, "Clarinet", 100, pan = 35, octave = 0, omb11ModeId = 2),
            MultiVoiceLayerSpec(2, 64, "Soprano Sax", 90, octave = 0, omb11ModeId = 1),
            MultiVoiceLayerSpec(3, 48, "String Ensemble 1", 100, octave = 2, omb11ModeId = 5)
        )),
        MultiVoicePreset(22, 22, "OMB11", "Clarinet Sax", voices = listOf(
            MultiVoiceLayerSpec(1, 71, "Clarinet", 100, octave = 0, omb11ModeId = 1),
            MultiVoiceLayerSpec(2, 64, "Soprano Sax", 90, octave = 0, omb11ModeId = 1),
            MultiVoiceLayerSpec(3, 48, "String Ensemble 1", 80, octave = 2, omb11ModeId = 5)
        )),
        MultiVoicePreset(23, 23, "OMB11", "Sax", voices = listOf(
            MultiVoiceLayerSpec(1, 64, "Soprano Sax", 127, octave = 0, omb11ModeId = 1),
            MultiVoiceLayerSpec(3, 73, "Flute", 80, octave = 2, omb11ModeId = 5)
        )),
        MultiVoicePreset(24, 24, "OMB11", "Bass", voices = listOf(
            MultiVoiceLayerSpec(1, 35, "Fretless Bass", 127, octave = -1, omb11ModeId = 1),
            MultiVoiceLayerSpec(2, 33, "Electric Bass (finger)", 127, octave = -1, omb11ModeId = 1),
            MultiVoiceLayerSpec(3, 16, "Drawbar Organ", 127, octave = 1, omb11ModeId = 5)
        )),

        // ================= OMB 11.0 — BANCO 3 (#25..#36) =================
        MultiVoicePreset(25, 25, "OMB11", "Synth Bass", voices = listOf(
            MultiVoiceLayerSpec(1, 38, "Synth Bass 1", 127, octave = -1, omb11ModeId = 1),
            MultiVoiceLayerSpec(3, 73, "Flute", 70, octave = 2, omb11ModeId = 5)
        )),
        MultiVoicePreset(26, 26, "OMB11", "Bass Lead", voices = listOf(
            MultiVoiceLayerSpec(1, 87, "Lead 8 (bass + lead)", 90, octave = 0, omb11ModeId = 1),
            MultiVoiceLayerSpec(2, 87, "Lead 8 (bass + lead)", 80, octave = -1, omb11ModeId = 1),
            MultiVoiceLayerSpec(3, 18, "Rock Organ", 90, octave = 2, omb11ModeId = 5)
        )),
        MultiVoicePreset(27, 27, "OMB11", "Distort Gtar", voices = listOf(
            MultiVoiceLayerSpec(1, 30, "Distortion Guitar", 110, octave = 0, omb11ModeId = 1),
            MultiVoiceLayerSpec(2, 29, "Overdriven Guitar", 110, octave = 0, omb11ModeId = 1),
            MultiVoiceLayerSpec(3, 18, "Rock Organ", 100, octave = 2, omb11ModeId = 5)
        )),
        MultiVoicePreset(28, 28, "OMB11", "Jazz GtarPad", voices = listOf(
            MultiVoiceLayerSpec(1, 26, "Electric Guitar (jazz)", 110, octave = 0, omb11ModeId = 1),
            MultiVoiceLayerSpec(2, 89, "Pad 2 (warm)", 110, octave = 0, omb11ModeId = 1),
            MultiVoiceLayerSpec(3, 0, "Acoustic Grand Piano", 110, octave = 1, omb11ModeId = 5)
        )),
        MultiVoicePreset(29, 29, "OMB11", "Jazz GtarOct", voices = listOf(
            MultiVoiceLayerSpec(1, 26, "Electric Guitar (jazz)", 110, octave = 0, omb11ModeId = 1),
            MultiVoiceLayerSpec(2, 26, "Electric Guitar (jazz)", 110, octave = -1, omb11ModeId = 1),
            MultiVoiceLayerSpec(3, 16, "Drawbar Organ", 100, octave = 2, omb11ModeId = 5)
        )),
        MultiVoicePreset(30, 30, "OMB11", "Acoust Gtar", voices = listOf(
            MultiVoiceLayerSpec(1, 24, "Acoustic Guitar (nylon)", 127, octave = 0, omb11ModeId = 1),
            MultiVoiceLayerSpec(3, 52, "Choir Aahs", 80, octave = 2, omb11ModeId = 5)
        )),
        MultiVoicePreset(31, 31, "OMB11", "Guitar Vibes", closeHarmony = true, voices = listOf(
            MultiVoiceLayerSpec(1, 26, "Electric Guitar (jazz)", 110, octave = 0, omb11ModeId = 2),
            MultiVoiceLayerSpec(2, 11, "Vibraphone", 110, octave = 0, omb11ModeId = 1),
            MultiVoiceLayerSpec(3, 4, "Electric Piano 1", 110, octave = 1, omb11ModeId = 5)
        )),
        MultiVoicePreset(32, 32, "OMB11", "Vibes Piano", voices = listOf(
            MultiVoiceLayerSpec(1, 11, "Vibraphone", 110, octave = 0, omb11ModeId = 1),
            MultiVoiceLayerSpec(2, 0, "Acoustic Grand Piano", 110, octave = 0, omb11ModeId = 1),
            MultiVoiceLayerSpec(3, 63, "Synth Brass 2", 80, octave = 2, omb11ModeId = 5)
        )),
        MultiVoicePreset(33, 33, "OMB11", "Vibes 1h", wideHarmony = true, voices = listOf(
            MultiVoiceLayerSpec(1, 11, "Vibraphone", 100, octave = 0, omb11ModeId = 3),
            MultiVoiceLayerSpec(3, 16, "Drawbar Organ", 110, octave = 2, omb11ModeId = 5)
        )),
        MultiVoicePreset(34, 34, "OMB11", "New Age", voices = listOf(
            MultiVoiceLayerSpec(1, 88, "Pad 1 (new age)", 110, octave = 0, omb11ModeId = 1),
            MultiVoiceLayerSpec(2, 101, "FX 6 (goblins)", 110, pan = 127, octave = 0, omb11ModeId = 1),
            MultiVoiceLayerSpec(3, 101, "FX 6 (goblins)", 110, pan = 0, octave = 0, omb11ModeId = 5),
            MultiVoiceLayerSpec(4, 95, "Pad 8 (sweep)", 100, octave = 2, omb11ModeId = 5)
        )),
        MultiVoicePreset(35, 35, "OMB11", "Rhodes 1h", wideHarmony = true, voices = listOf(
            MultiVoiceLayerSpec(1, 4, "Electric Piano 1", 120, octave = 0, omb11ModeId = 3),
            MultiVoiceLayerSpec(2, 4, "Electric Piano 1", 110, octave = 1, omb11ModeId = 1),
            MultiVoiceLayerSpec(3, 0, "Acoustic Grand Piano", 110, octave = 1, omb11ModeId = 5)
        )),
        MultiVoicePreset(36, 36, "OMB11", "Piano", voices = listOf(
            MultiVoiceLayerSpec(1, 0, "Acoustic Grand Piano", 127, octave = 0, omb11ModeId = 1),
            MultiVoiceLayerSpec(3, 0, "Acoustic Grand Piano", 100, octave = 1, omb11ModeId = 5)
        )),

        // ================= OMB 11.0 — BANCO 4 (#37..#42) =================
        MultiVoicePreset(37, 37, "OMB11", "Piano Oct", voices = listOf(
            MultiVoiceLayerSpec(1, 0, "Acoustic Grand Piano", 127, octave = 0, omb11ModeId = 1),
            MultiVoiceLayerSpec(2, 0, "Acoustic Grand Piano", 100, octave = 1, omb11ModeId = 1),
            MultiVoiceLayerSpec(3, 48, "String Ensemble 1", 80, octave = 2, omb11ModeId = 5)
        )),
        MultiVoicePreset(38, 38, "OMB11", "Piano2h Oct", voices = listOf(
            MultiVoiceLayerSpec(1, 0, "Acoustic Grand Piano", 110, octave = 0, omb11ModeId = 4),
            MultiVoiceLayerSpec(2, 0, "Acoustic Grand Piano", 110, octave = 0, omb11ModeId = 1),
            MultiVoiceLayerSpec(3, 51, "SynthStrings 2", 100, octave = 1, omb11ModeId = 5)
        )),
        MultiVoicePreset(39, 39, "OMB11", "Piano2h Vib", voices = listOf(
            MultiVoiceLayerSpec(1, 0, "Acoustic Grand Piano", 110, octave = 0, omb11ModeId = 4),
            MultiVoiceLayerSpec(2, 11, "Vibraphone", 110, octave = 0, omb11ModeId = 1),
            MultiVoiceLayerSpec(3, 0, "Acoustic Grand Piano", 100, octave = 1, omb11ModeId = 5)
        )),
        MultiVoicePreset(40, 40, "OMB11", "Piano Strings", voices = listOf(
            MultiVoiceLayerSpec(1, 0, "Acoustic Grand Piano", 127, octave = 0, omb11ModeId = 1),
            MultiVoiceLayerSpec(2, 48, "String Ensemble 1", 100, octave = 0, omb11ModeId = 1),
            MultiVoiceLayerSpec(3, 48, "String Ensemble 1", 100, octave = 1, omb11ModeId = 5)
        )),
        MultiVoicePreset(41, 41, "OMB11", "Piano Bass", voices = listOf(
            MultiVoiceLayerSpec(1, 0, "Acoustic Grand Piano", 127, octave = 0, omb11ModeId = 1),
            MultiVoiceLayerSpec(2, 33, "Electric Bass (finger)", 100, octave = -1, omb11ModeId = 1),
            MultiVoiceLayerSpec(3, 48, "String Ensemble 1", 80, octave = 2, omb11ModeId = 5)
        )),
        MultiVoicePreset(42, 42, "OMB11", "Steel drums", closeHarmony = true, voices = listOf(
            MultiVoiceLayerSpec(1, 114, "Steel Drums", 110, octave = 0, omb11ModeId = 2),
            MultiVoiceLayerSpec(3, 114, "Steel Drums", 100, octave = 2, omb11ModeId = 5)
        ))
    )

    val omb10Presets: List<MultiVoicePreset> = listOf(
        // ================= OMB 10.0 — BANCO 1 (#1..#12) =================
        MultiVoicePreset(101, 1, "OMB10", "Organ Guitar (OMB10)", voices = listOf(
            MultiVoiceLayerSpec(1, 18, "Rock Organ", 90, octave = 1, flag = 1),
            MultiVoiceLayerSpec(2, 26, "Electric Guitar (jazz)", 80, octave = 0, flag = 1),
            MultiVoiceLayerSpec(3, 16, "Drawbar Organ", 110, octave = 2, flag = -1)
        )),
        MultiVoicePreset(102, 2, "OMB10", "Strings (OMB10)", voices = listOf(
            MultiVoiceLayerSpec(1, 48, "String Ensemble 1", 127, octave = 0, flag = 1),
            MultiVoiceLayerSpec(2, 49, "String Ensemble 2", 127, octave = -1, flag = 1),
            MultiVoiceLayerSpec(3, 48, "String Ensemble 1", 100, octave = 1, flag = -1)
        )),
        MultiVoicePreset(103, 3, "OMB10", "Strings 2h (OMB10)", voices = listOf(
            MultiVoiceLayerSpec(1, 48, "String Ensemble 1", 110, octave = 0, flag = 1),
            MultiVoiceLayerSpec(2, 48, "String Ensemble 1", 110, octave = -1, flag = 1),
            MultiVoiceLayerSpec(3, 51, "SynthStrings 2", 110, octave = 2, flag = -1),
            MultiVoiceLayerSpec(4, 0, "Acoustic Grand Piano", 50, octave = 0, flag = 1)
        )),
        MultiVoicePreset(104, 4, "OMB10", "Tremolo strings (OMB10)", voices = listOf(
            MultiVoiceLayerSpec(1, 44, "Tremolo Strings", 127, octave = 0, flag = 1),
            MultiVoiceLayerSpec(2, 51, "SynthStrings 2", 127, octave = 0, flag = 1),
            MultiVoiceLayerSpec(3, 44, "Tremolo Strings", 100, octave = 2, flag = -1)
        )),
        MultiVoicePreset(105, 5, "OMB10", "Strings + horns (OMB10)", voices = listOf(
            MultiVoiceLayerSpec(1, 48, "String Ensemble 1", 100, octave = 0, flag = 1),
            MultiVoiceLayerSpec(2, 57, "Trombone", 100, octave = 0, flag = 1),
            MultiVoiceLayerSpec(3, 60, "French Horn", 110, octave = 0, flag = -1),
            MultiVoiceLayerSpec(4, 48, "String Ensemble 1", 100, octave = 2, flag = -1)
        )),
        MultiVoicePreset(106, 6, "OMB10", "Violin (OMB10)", voices = listOf(
            MultiVoiceLayerSpec(1, 40, "Violin", 127, octave = 0, flag = 1),
            MultiVoiceLayerSpec(3, 48, "String Ensemble 1", 100, octave = 2, flag = -1)
        )),
        MultiVoicePreset(107, 7, "OMB10", "Choir 2h (OMB10)", voices = listOf(
            MultiVoiceLayerSpec(1, 52, "Choir Aahs", 127, octave = 0, flag = 1),
            MultiVoiceLayerSpec(2, 94, "Pad 7 (halo)", 100, octave = 0, flag = 1),
            MultiVoiceLayerSpec(3, 50, "SynthStrings 1", 110, octave = 2, flag = -1)
        )),
        MultiVoicePreset(108, 8, "OMB10", "Voices 2h (OMB10)", voices = listOf(
            MultiVoiceLayerSpec(1, 54, "Synth Voice", 100, octave = 0, flag = 1),
            MultiVoiceLayerSpec(2, 54, "Synth Voice", 90, octave = 1, flag = 1),
            MultiVoiceLayerSpec(3, 20, "Reed Organ", 90, octave = 1, flag = -1)
        )),
        MultiVoicePreset(109, 9, "OMB10", "Accordion + violin (OMB10)", voices = listOf(
            MultiVoiceLayerSpec(1, 21, "Accordion", 110, octave = 0, flag = 1),
            MultiVoiceLayerSpec(2, 40, "Violin", 110, octave = 0, flag = 1),
            MultiVoiceLayerSpec(3, 21, "Accordion", 100, octave = 1, flag = -1)
        )),
        MultiVoicePreset(110, 10, "OMB10", "Tango accordion (OMB10)", voices = listOf(
            MultiVoiceLayerSpec(1, 23, "Tango Accordion", 90, octave = 0, flag = 1),
            MultiVoiceLayerSpec(2, 23, "Tango Accordion", 80, octave = -1, flag = 1),
            MultiVoiceLayerSpec(3, 23, "Tango Accordion", 80, octave = 2, flag = -1)
        )),
        MultiVoicePreset(111, 11, "OMB10", "Accordion 2h (OMB10)", voices = listOf(
            MultiVoiceLayerSpec(1, 21, "Accordion", 127, octave = 0, flag = 1),
            MultiVoiceLayerSpec(3, 21, "Accordion", 127, octave = 1, flag = -1)
        )),
        MultiVoicePreset(112, 12, "OMB10", "Organ + guitar (OMB10)", voices = listOf(
            MultiVoiceLayerSpec(1, 18, "Rock Organ", 90, octave = 1, flag = 1),
            MultiVoiceLayerSpec(2, 26, "Electric Guitar (jazz)", 80, octave = 0, flag = 1),
            MultiVoiceLayerSpec(3, 16, "Drawbar Organ", 110, octave = 2, flag = 0)
        )),

        // ================= OMB 10.0 — BANCO 2 (#13..#24) =================
        MultiVoicePreset(113, 13, "OMB10", "Church organ (OMB10)", voices = listOf(
            MultiVoiceLayerSpec(1, 19, "Church Organ", 110, octave = 0, flag = 1),
            MultiVoiceLayerSpec(2, 19, "Church Organ", 80, octave = -1, flag = 1),
            MultiVoiceLayerSpec(3, 19, "Church Organ", 100, octave = 1, flag = -1)
        )),
        MultiVoicePreset(114, 14, "OMB10", "Hammond 2h (OMB10)", voices = listOf(
            MultiVoiceLayerSpec(1, 16, "Drawbar Organ", 110, octave = 1, flag = 1),
            MultiVoiceLayerSpec(3, 16, "Drawbar Organ", 100, octave = 2, flag = -1)
        )),
        MultiVoicePreset(115, 15, "OMB10", "Hammond organ (OMB10)", voices = listOf(
            MultiVoiceLayerSpec(1, 16, "Drawbar Organ", 127, chorus = 100, modulation = 100, octave = 0, flag = 1),
            MultiVoiceLayerSpec(3, 16, "Drawbar Organ", 100, octave = 2, flag = -1)
        )),
        MultiVoicePreset(116, 16, "OMB10", "Brass section (OMB10)", voices = listOf(
            MultiVoiceLayerSpec(1, 61, "Brass Section", 120, octave = 0, flag = 1),
            MultiVoiceLayerSpec(3, 50, "SynthStrings 1", 110, octave = 1, flag = -1)
        )),
        MultiVoicePreset(117, 17, "OMB10", "Flute + Bass (OMB10)", voices = listOf(
            MultiVoiceLayerSpec(1, 73, "Flute", 127, octave = 0, flag = 1),
            MultiVoiceLayerSpec(2, 35, "Fretless Bass", 100, octave = -2, flag = 1),
            MultiVoiceLayerSpec(3, 64, "Soprano Sax", 80, octave = 2, flag = -1)
        )),
        MultiVoicePreset(118, 18, "OMB10", "Flute duet (OMB10)", closeHarmony = true, voices = listOf(
            MultiVoiceLayerSpec(1, 73, "Flute", 110, octave = 0, flag = 1, omb11ModeId = 2),
            MultiVoiceLayerSpec(3, 48, "String Ensemble 1", 100, octave = 2, flag = -1)
        )),
        MultiVoicePreset(119, 19, "OMB10", "Synth brass (OMB10)", voices = listOf(
            MultiVoiceLayerSpec(1, 62, "Synth Brass 1", 110, octave = -1, flag = 1),
            MultiVoiceLayerSpec(2, 81, "Lead 2 (sawtooth)", 110, octave = 0, flag = 1),
            MultiVoiceLayerSpec(3, 63, "Synth Brass 2", 100, octave = 2, flag = -1),
            MultiVoiceLayerSpec(4, 0, "Acoustic Grand Piano", 100, octave = 0, flag = 0)
        )),
        MultiVoicePreset(120, 20, "OMB10", "Trumpet (OMB10)", voices = listOf(
            MultiVoiceLayerSpec(1, 56, "Trumpet", 110, octave = 0, flag = 1),
            MultiVoiceLayerSpec(2, 57, "Trombone", 110, octave = 0, flag = 1),
            MultiVoiceLayerSpec(3, 50, "SynthStrings 1", 100, octave = 2, flag = -1),
            MultiVoiceLayerSpec(4, 0, "Acoustic Grand Piano", 50, octave = 0, flag = 0)
        )),
        MultiVoicePreset(121, 21, "OMB10", "Clarinet aus Tirol (OMB10)", closeHarmony = true, voices = listOf(
            MultiVoiceLayerSpec(1, 71, "Clarinet", 100, octave = 0, flag = 1, omb11ModeId = 2),
            MultiVoiceLayerSpec(2, 64, "Soprano Sax", 90, octave = 0, flag = 1),
            MultiVoiceLayerSpec(3, 48, "String Ensemble 1", 100, octave = 2, flag = -1)
        )),
        MultiVoicePreset(122, 22, "OMB10", "Clarinet + sax (OMB10)", voices = listOf(
            MultiVoiceLayerSpec(1, 71, "Clarinet", 100, octave = 0, flag = 1),
            MultiVoiceLayerSpec(2, 64, "Soprano Sax", 90, octave = 0, flag = 1),
            MultiVoiceLayerSpec(3, 48, "String Ensemble 1", 80, octave = 2, flag = -1),
            MultiVoiceLayerSpec(4, 0, "Acoustic Grand Piano", 50, octave = 0, flag = 0)
        )),
        MultiVoicePreset(123, 23, "OMB10", "Sax (OMB10)", voices = listOf(
            MultiVoiceLayerSpec(1, 64, "Soprano Sax", 127, octave = 0, flag = 1),
            MultiVoiceLayerSpec(3, 73, "Flute", 80, octave = 2, flag = -1)
        )),
        MultiVoicePreset(124, 24, "OMB10", "Bass (OMB10)", voices = listOf(
            MultiVoiceLayerSpec(1, 35, "Fretless Bass", 127, octave = -2, flag = 1),
            MultiVoiceLayerSpec(2, 33, "Electric Bass (finger)", 127, octave = -2, flag = 1),
            MultiVoiceLayerSpec(3, 16, "Drawbar Organ", 127, octave = 1, flag = -1)
        )),

        // ================= OMB 10.0 — BANCO 3 (#25..#36) =================
        MultiVoicePreset(125, 25, "OMB10", "Synth bass (OMB10)", voices = listOf(
            MultiVoiceLayerSpec(1, 38, "Synth Bass 1", 127, octave = -2, flag = 0),
            MultiVoiceLayerSpec(2, 33, "Electric Bass (finger)", 127, octave = -2, flag = 0),
            MultiVoiceLayerSpec(3, 73, "Flute", 70, octave = 2, flag = -1)
        )),
        MultiVoicePreset(126, 26, "OMB10", "Bass & lead (OMB10)", voices = listOf(
            MultiVoiceLayerSpec(1, 87, "Lead 8 (bass + lead)", 90, octave = -1, flag = 1),
            MultiVoiceLayerSpec(2, 87, "Lead 8 (bass + lead)", 80, octave = -2, flag = 1),
            MultiVoiceLayerSpec(3, 18, "Rock Organ", 90, octave = 2, flag = -1)
        )),
        MultiVoicePreset(127, 27, "OMB10", "Distortion guitar (OMB10)", voices = listOf(
            MultiVoiceLayerSpec(1, 30, "Distortion Guitar", 110, octave = 0, flag = 1),
            MultiVoiceLayerSpec(2, 29, "Overdriven Guitar", 110, octave = 0, flag = 1),
            MultiVoiceLayerSpec(3, 18, "Rock Organ", 100, octave = 2, flag = -1)
        )),
        MultiVoicePreset(128, 28, "OMB10", "Jazz guit + pad (OMB10)", voices = listOf(
            MultiVoiceLayerSpec(1, 26, "Electric Guitar (jazz)", 110, octave = 0, flag = 1),
            MultiVoiceLayerSpec(2, 89, "Pad 2 (warm)", 110, octave = 0, flag = 1),
            MultiVoiceLayerSpec(3, 0, "Acoustic Grand Piano", 110, octave = 1, flag = -1)
        )),
        MultiVoicePreset(129, 29, "OMB10", "Jazz guit + oct (OMB10)", voices = listOf(
            MultiVoiceLayerSpec(1, 26, "Electric Guitar (jazz)", 110, octave = 0, flag = 1),
            MultiVoiceLayerSpec(2, 26, "Electric Guitar (jazz)", 110, octave = -1, flag = 1),
            MultiVoiceLayerSpec(3, 16, "Drawbar Organ", 100, octave = 2, flag = -1)
        )),
        MultiVoicePreset(130, 30, "OMB10", "Acoustic guitar (OMB10)", voices = listOf(
            MultiVoiceLayerSpec(1, 25, "Acoustic Guitar (steel)", 127, octave = 0, flag = 0),
            MultiVoiceLayerSpec(2, 25, "Acoustic Guitar (steel)", 127, octave = 0, flag = 1),
            MultiVoiceLayerSpec(3, 52, "Choir Aahs", 80, octave = 2, flag = -1)
        )),
        MultiVoicePreset(131, 31, "OMB10", "Guitar + vibes (OMB10)", voices = listOf(
            MultiVoiceLayerSpec(1, 26, "Electric Guitar (jazz)", 110, octave = -1, flag = 1),
            MultiVoiceLayerSpec(2, 11, "Vibraphone", 110, octave = 0, flag = 1),
            MultiVoiceLayerSpec(3, 4, "Electric Piano 1", 110, octave = 1, flag = 1),
            MultiVoiceLayerSpec(4, 52, "Choir Aahs", 80, octave = 2, flag = -1)
        )),
        MultiVoicePreset(132, 32, "OMB10", "Vibes + piano (OMB10)", voices = listOf(
            MultiVoiceLayerSpec(1, 11, "Vibraphone", 110, octave = 0, flag = 1),
            MultiVoiceLayerSpec(2, 0, "Acoustic Grand Piano", 110, octave = -1, flag = 1),
            MultiVoiceLayerSpec(3, 63, "Synth Brass 2", 80, octave = 2, flag = -1)
        )),
        MultiVoicePreset(133, 33, "OMB10", "Vibes 1h (OMB10)", voices = listOf(
            MultiVoiceLayerSpec(1, 11, "Vibraphone", 100, octave = 0, flag = 1),
            MultiVoiceLayerSpec(3, 16, "Drawbar Organ", 110, octave = 2, flag = -1)
        )),
        MultiVoicePreset(134, 34, "OMB10", "New age (OMB10)", voices = listOf(
            MultiVoiceLayerSpec(1, 88, "Pad 1 (new age)", 110, octave = 0, flag = 1),
            MultiVoiceLayerSpec(2, 101, "FX 6 (goblins)", 110, pan = 127, octave = 0, flag = 1),
            MultiVoiceLayerSpec(3, 101, "FX 6 (goblins)", 110, pan = 0, octave = 0, flag = -1),
            MultiVoiceLayerSpec(4, 95, "Pad 8 (sweep)", 100, octave = 2, flag = -1)
        )),
        MultiVoicePreset(135, 35, "OMB10", "Rhodes 1h (OMB10)", voices = listOf(
            MultiVoiceLayerSpec(1, 4, "Electric Piano 1", 120, octave = 0, flag = 1),
            MultiVoiceLayerSpec(2, 4, "Electric Piano 1", 110, octave = 1, flag = 1),
            MultiVoiceLayerSpec(3, 0, "Acoustic Grand Piano", 110, octave = 1, flag = -1)
        )),
        MultiVoicePreset(136, 36, "OMB10", "Piano (OMB10)", voices = listOf(
            MultiVoiceLayerSpec(1, 0, "Acoustic Grand Piano", 127, octave = 0, flag = 1),
            MultiVoiceLayerSpec(3, 0, "Acoustic Grand Piano", 100, octave = 1, flag = -1)
        )),

        // ================= OMB 10.0 — BANCO 4 (#37..#48) =================
        MultiVoicePreset(137, 37, "OMB10", "Piano + octave (OMB10)", voices = listOf(
            MultiVoiceLayerSpec(1, 0, "Acoustic Grand Piano", 127, octave = 0, flag = 1),
            MultiVoiceLayerSpec(2, 0, "Acoustic Grand Piano", 100, octave = 1, flag = 1),
            MultiVoiceLayerSpec(3, 48, "String Ensemble 1", 80, octave = 2, flag = -1)
        )),
        MultiVoicePreset(138, 38, "OMB10", "Piano 2h + oct (OMB10)", voices = listOf(
            MultiVoiceLayerSpec(1, 0, "Acoustic Grand Piano", 110, octave = 0, flag = 1),
            MultiVoiceLayerSpec(2, 0, "Acoustic Grand Piano", 110, octave = -1, flag = 1),
            MultiVoiceLayerSpec(3, 51, "SynthStrings 2", 100, octave = 1, flag = -1)
        )),
        MultiVoicePreset(139, 39, "OMB10", "Piano 2h + vibes (OMB10)", voices = listOf(
            MultiVoiceLayerSpec(1, 0, "Acoustic Grand Piano", 110, octave = 0, flag = 1),
            MultiVoiceLayerSpec(2, 11, "Vibraphone", 110, octave = 0, flag = 1),
            MultiVoiceLayerSpec(3, 0, "Acoustic Grand Piano", 100, octave = 1, flag = -1)
        )),
        MultiVoicePreset(140, 40, "OMB10", "Piano + strings (OMB10)", voices = listOf(
            MultiVoiceLayerSpec(1, 0, "Acoustic Grand Piano", 127, octave = 0, flag = 1),
            MultiVoiceLayerSpec(2, 48, "String Ensemble 1", 100, octave = 0, flag = 1),
            MultiVoiceLayerSpec(3, 48, "String Ensemble 1", 100, octave = 1, flag = -1)
        )),
        MultiVoicePreset(141, 41, "OMB10", "Piano + bass (OMB10)", voices = listOf(
            MultiVoiceLayerSpec(1, 0, "Acoustic Grand Piano", 127, octave = 0, flag = 1),
            MultiVoiceLayerSpec(2, 33, "Electric Bass (finger)", 100, octave = -1, flag = 1),
            MultiVoiceLayerSpec(3, 48, "String Ensemble 1", 80, octave = 2, flag = -1)
        )),
        MultiVoicePreset(142, 42, "OMB10", "Steel drums (OMB10)", voices = listOf(
            MultiVoiceLayerSpec(1, 114, "Steel Drums", 110, octave = 0, flag = 1),
            MultiVoiceLayerSpec(3, 114, "Steel Drums", 100, octave = 2, flag = -1)
        )),
        MultiVoicePreset(143, 43, "OMB10", "Polysynth (OMB10)", voices = listOf(
            MultiVoiceLayerSpec(1, 90, "Pad 3 (polysynth)", 110, octave = 0, flag = 1),
            MultiVoiceLayerSpec(2, 81, "Lead 2 (sawtooth)", 110, octave = 0, flag = 1),
            MultiVoiceLayerSpec(3, 90, "Pad 3 (polysynth)", 100, octave = 2, flag = -1)
        )),
        MultiVoicePreset(144, 44, "OMB10", "Generic wide harmony (OMB10)", wideHarmony = true, voices = listOf(
            MultiVoiceLayerSpec(3, 48, "String Ensemble 1", 100, octave = 2, flag = -1)
        )),
        MultiVoicePreset(145, 45, "OMB10", "Generic 2h (OMB10)", voices = listOf(
            MultiVoiceLayerSpec(3, 48, "String Ensemble 1", 100, octave = 2, flag = -1)
        )),
        MultiVoicePreset(146, 46, "OMB10", "Generic close harmony (OMB10)", closeHarmony = true, voices = listOf(
            MultiVoiceLayerSpec(3, 48, "String Ensemble 1", 100, octave = 2, flag = -1)
        )),
        MultiVoicePreset(147, 47, "OMB10", "Generic + strings (OMB10)", voices = listOf(
            MultiVoiceLayerSpec(2, 48, "String Ensemble 1", 80, octave = 0, flag = 1),
            MultiVoiceLayerSpec(3, 48, "String Ensemble 1", 100, octave = 2, flag = -1)
        )),
        MultiVoicePreset(148, 48, "OMB10", "Generic (OMB10)", voices = listOf(
            MultiVoiceLayerSpec(3, 48, "String Ensemble 1", 100, octave = 2, flag = -1)
        ))
    )

    val psrS750Presets: List<MultiVoicePreset>
        get() = PsrS750MultiVoiceCatalog.presets

    val presets: List<MultiVoicePreset>
        get() = when (activeEdition) {
            MultiVoiceBankEdition.PSR_S750 -> psrS750Presets
            MultiVoiceBankEdition.OMB11 -> omb11Presets
            MultiVoiceBankEdition.OMB10 -> omb10Presets
            MultiVoiceBankEdition.ALL -> psrS750Presets + omb11Presets + omb10Presets
        }

    val all90Presets: List<MultiVoicePreset> = omb11Presets + omb10Presets
    val allBuiltInPresets: List<MultiVoicePreset> get() = psrS750Presets + omb11Presets + omb10Presets
    val allPresets: List<MultiVoicePreset> get() = allBuiltInPresets + customUserPresets

    private fun isMelodicSoundFont(v: SoundFontVoice): Boolean {
        return v.bank != 128 && !v.category.equals("Drums", ignoreCase = true) && !v.category.contains("Bateria", ignoreCase = true)
    }

    fun findBestMatchingSoundFont(patch: Int, patchName: String, available: List<SoundFontVoice>): SoundFontVoice? {
        val melodicVoices = available.filter { isMelodicSoundFont(it) }
        if (melodicVoices.isEmpty()) return null

        // 1. Correspondência exata de Program Change GM
        melodicVoices.firstOrNull { it.program == patch && it.bank == 0 }?.let { return it }
        melodicVoices.firstOrNull { it.program == patch }?.let { return it }

        // 2. Correspondência por palavras-chave do timbre
        val keywords: List<String> = when (patch) {
            0, 1, 2, 3 -> listOf("grand", "piano", "acoustic", "concert")
            4, 5 -> listOf("rhodes", "ep", "electric piano", "suitcase", "wurli", "tine")
            11, 12 -> listOf("vibe", "vibraphone", "marimba", "bell")
            16, 17, 18 -> listOf("hammond", "organ", "b3", "rotary", "rock organ", "perc")
            19, 20 -> listOf("church", "pipe", "reed", "organ")
            21, 22, 23 -> listOf("accordion", "tango", "bandoneon", "musette", "sanfona", "acordeon")
            24, 25 -> listOf("acoustic guitar", "steel", "nylon", "violao", "guitar")
            26, 27 -> listOf("jazz", "clean", "guitar")
            29, 30 -> listOf("dist", "overdrive", "lead guitar", "rock", "guitar")
            32, 33, 34, 35 -> listOf("fretless", "finger", "bass", "baixo")
            38, 39 -> listOf("synth bass", "sub", "bass", "baixo")
            40, 41, 42 -> listOf("violin", "viola", "cello", "solo string", "string")
            44, 48, 49 -> listOf("string", "ensemble", "orch", "marcato", "cordas")
            50, 51 -> listOf("synth string", "synstr", "pad", "string")
            52, 53, 54 -> listOf("choir", "aah", "voice", "vocal", "vox", "coro")
            56, 57, 60 -> listOf("trumpet", "trombone", "horn", "brass", "metais")
            61, 62, 63 -> listOf("brass", "synth brass", "section", "horn", "metais")
            64, 65, 66, 67 -> listOf("sax", "soprano", "alto", "tenor", "reed")
            71 -> listOf("clarinet", "oboe", "woodwind", "sax")
            73, 74, 75 -> listOf("flute", "pan", "piccolo", "flauta")
            80, 81, 87 -> listOf("lead", "saw", "square", "synth")
            88, 89, 90, 94, 95, 101 -> listOf("pad", "warm", "new age", "halo", "sweep", "poly", "synth")
            114 -> listOf("steel drum", "kalimba", "marimba", "perc")
            else -> patchName.lowercase().split(" ", "(", ")", "+").filter { it.length >= 3 }
        }

        for (kw in keywords) {
            melodicVoices.firstOrNull { it.name.contains(kw, ignoreCase = true) }?.let { return it }
            melodicVoices.firstOrNull { it.category.contains(kw, ignoreCase = true) }?.let { return it }
        }
        return melodicVoices.firstOrNull()
    }

    fun slotToChannel(slotNumber: Int): Int = when (slotNumber) {
        1 -> VoiceEngine.CH_RIGHT1
        2 -> VoiceEngine.CH_RIGHT2
        3 -> VoiceEngine.CH_LEFT
        else -> VoiceEngine.CH_RIGHT3
    }

    fun getLayerManualSoundFont(slotNumber: Int): SoundFontVoice? {
        val pid = selectedPresetId
        if (pid != null) {
            presetLayerSf2Bindings["${pid}_${slotNumber}"]?.let { return it }
        }
        return currentSlotSf2Override[slotNumber]
    }

    fun getLayerManualYamahaVoice(slotNumber: Int): com.example.YamahaVoice? {
        val pid = selectedPresetId
        if (pid != null) {
            presetLayerYamahaBindings["${pid}_${slotNumber}"]?.let { return it }
        }
        return currentSlotYamahaOverride[slotNumber]
    }

    fun getLayerAutoYamahaVoice(slotNumber: Int): com.example.YamahaVoice? {
        val pid = selectedPresetId ?: return null
        val preset = allPresets.firstOrNull { it.id == pid } ?: return null
        val spec = preset.voices.firstOrNull { it.slot == slotNumber } ?: return null
        if (spec.bankMsb > 0 || spec.bankLsb > 0) {
            return com.example.InstrumentDatabase.instruments.firstOrNull {
                it.msb == spec.bankMsb && it.lsb == spec.bankLsb && it.pc == spec.patch
            } ?: com.example.YamahaVoice(spec.patchName, spec.bankMsb, spec.bankLsb, spec.patch)
        }
        return com.example.InstrumentDatabase.findBestYamahaVoiceForGm(spec.patch, spec.patchName)
    }

    fun getLayerMode(slotNumber: Int): MultiVoiceLayerMode {
        val pid = selectedPresetId
        if (pid != null) {
            presetLayerModeOverrides["${pid}_${slotNumber}"]?.let { return MultiVoiceLayerMode.fromModeId(it) }
            val preset = allPresets.firstOrNull { it.id == pid }
            val spec = preset?.voices?.firstOrNull { it.slot == slotNumber }
            if (spec != null) {
                return spec.effectiveLayerMode
            }
        }
        val modeId = when (slotNumber) {
            1 -> MidiState.voice1ModeId
            2 -> MidiState.voice2ModeId
            3 -> MidiState.voice3ModeId
            else -> MidiState.voice4ModeId
        }
        return MultiVoiceLayerMode.fromModeId(modeId)
    }

    /**
     * Endereça manualmente uma voz oficial do Data List do Yamaha PSR-S750 (MSB/LSB/PC)
     * para uma das 4 camadas (V1..V4) do MultiVoice atual, aplicando todos os parâmetros de
     * Harmonia, Oitava, Volume, Pan, Reverb, Chorus e DSP.
     */
    fun bindYamahaVoiceToLayer(slotNumber: Int, voice: com.example.YamahaVoice?) {
        val chIndex = slotToChannel(slotNumber)
        val chState = VoiceEngine.channels.getOrNull(chIndex) ?: return
        val pid = selectedPresetId
        if (pid != null) {
            val key = "${pid}_${slotNumber}"
            if (voice != null) {
                presetLayerYamahaBindings[key] = voice
            } else {
                presetLayerYamahaBindings.remove(key)
            }
        }
        currentSlotYamahaOverride[slotNumber] = voice

        if (voice != null) {
            chState.isEnabled = true
            chState.msb = voice.msb
            chState.lsb = voice.lsb
            chState.pc = voice.pc
            chState.voiceName = voice.name
            if (MidiState.soundOutputEngine == SoundOutputEngine.YAMAHA_HARDWARE) {
                chState.isSoundFontMode = false
                chState.soundFontVoice = null
                MidiState.soundFontSynth.setChannelVoice(chIndex, null)
                MidiState.voiceManager?.setMapping(chIndex, voice.toDomainVoice())
            } else {
                MidiState.voiceManager?.channelRemap?.put(chIndex, voice.toDomainVoice())
            }
            MidiState.sendProgramChange(chIndex, voice.msb, voice.lsb, voice.pc)
            MidiState.sendControlChange(chIndex, 7, chState.volume)
            MidiState.sendControlChange(chIndex, 10, chState.pan)
            MidiState.sendControlChange(chIndex, 91, chState.reverb)
            MidiState.sendControlChange(chIndex, 93, chState.chorus)
            MidiState.sendControlChange(chIndex, 94, chState.dsp)
        } else if (pid != null) {
            allPresets.firstOrNull { it.id == pid }?.let { applyPreset(it) }
        }
    }

    /**
     * Salva a combinação atual das 4 camadas (V1..V4) com seus timbres Yamaha PSR-S750, SoundFonts,
     * Modos de Harmonia, Volumes, Oitavas e Efeitos como um novo MultiVoice do usuário.
     */
    fun saveCurrentLayersAsCustomCombination(customName: String): MultiVoicePreset {
        val nextId = (500 + customUserPresets.size + 1)
        val newVoices = mutableListOf<MultiVoiceLayerSpec>()
        for (slot in 1..4) {
            val chIdx = slotToChannel(slot)
            val ve = VoiceEngine.channels[chIdx]
            val mode = getLayerMode(slot)
            if (mode == MultiVoiceLayerMode.OFF && !ve.isEnabled) continue
            val omb11Mode = when (mode) {
                MultiVoiceLayerMode.OFF -> 0
                MultiVoiceLayerMode.NORMAL_UPPER -> 1
                MultiVoiceLayerMode.HARMONY_DUET -> 2
                MultiVoiceLayerMode.LEFT_LOWER -> 4
                MultiVoiceLayerMode.BASS_SPLIT -> 5
            }
            val flagVal = when (mode) {
                MultiVoiceLayerMode.LEFT_LOWER -> -1
                MultiVoiceLayerMode.BASS_SPLIT -> 0
                else -> 1
            }
            newVoices.add(
                MultiVoiceLayerSpec(
                    slot = slot,
                    patch = ve.pc.coerceIn(0, 127),
                    patchName = ve.voiceName,
                    volume = ve.volume.coerceIn(0, 127),
                    bankMsb = ve.msb.coerceAtLeast(0),
                    bankLsb = ve.lsb.coerceAtLeast(0),
                    pan = ve.pan.coerceIn(0, 127),
                    reverb = ve.reverb.coerceIn(0, 127),
                    chorus = ve.chorus.coerceIn(0, 127),
                    dsp = ve.dsp.coerceIn(0, 127),
                    modulation = 0,
                    octave = ve.octaveShift.coerceIn(-2, 2),
                    flag = flagVal,
                    omb11ModeId = omb11Mode
                )
            )
            getLayerManualYamahaVoice(slot)?.let { yv ->
                presetLayerYamahaBindings["${nextId}_${slot}"] = yv
            } ?: com.example.InstrumentDatabase.instruments.firstOrNull {
                it.msb == ve.msb && it.lsb == ve.lsb && it.pc == ve.pc
            }?.let { yv ->
                presetLayerYamahaBindings["${nextId}_${slot}"] = yv
            }
            getLayerManualSoundFont(slot)?.let { sf ->
                presetLayerSf2Bindings["${nextId}_${slot}"] = sf
            }
            presetLayerModeOverrides["${nextId}_${slot}"] = mode.modeId
        }
        val activeParent = selectedPresetId?.let { pid -> allPresets.firstOrNull { it.id == pid } }
        val created = MultiVoicePreset(
            id = nextId,
            displayIndex = customUserPresets.size + 1,
            edition = activeEdition.code,
            name = customName.ifBlank { "Combo PSR #${customUserPresets.size + 1}" },
            closeHarmony = MidiState.enableCloseHarmony,
            wideHarmony = MidiState.enableWideHarmony,
            styleTag = activeParent?.styleTag ?: "Custom",
            dspConfig = activeParent?.dspConfig,
            voices = newVoices
        )
        customUserPresets.add(created)
        selectedPresetId = created.id
        return created
    }

    /**
     * Endereça manualmente um arquivo SoundFont (.sf2/.sfz) e seu Bank:Program para uma camada (1..4)
     * do MultiVoice atual, aplicando imediatamente todos os parâmetros OMB (Volume, Oitava, Pan, Reverb, Chorus, Modo)
     * sobre esse instrumento SoundFont!
     */
    fun bindSoundFontToLayer(slotNumber: Int, voice: SoundFontVoice?) {
        val chIndex = slotToChannel(slotNumber)
        val chState = VoiceEngine.channels.getOrNull(chIndex) ?: return
        val pid = selectedPresetId
        if (pid != null) {
            val key = "${pid}_${slotNumber}"
            if (voice != null) {
                presetLayerSf2Bindings[key] = voice
            } else {
                presetLayerSf2Bindings.remove(key)
            }
        }
        currentSlotSf2Override[slotNumber] = voice

        if (voice != null) {
            chState.isEnabled = true
            chState.isSoundFontMode = true
            chState.soundFontVoice = voice
            chState.msb = voice.bank.coerceIn(0, 127)
            chState.pc = voice.program.coerceIn(0, 127)
            chState.voiceName = voice.name
            MidiState.soundFontSynth.setChannelVoice(chIndex, voice)
            MidiState.voiceManager?.setSoundFontMapping(chIndex, voice)
            chState.sendVoiceConfigToDevice()
        } else {
            chState.soundFontVoice = null
            chState.isSoundFontMode = false
            MidiState.soundFontSynth.setChannelVoice(chIndex, null)
            MidiState.voiceManager?.clearSoundFontMapping(chIndex)
        }
    }

    /**
     * Altera o Modo / Efeito de Harmonia (0=Off, 1=Upper RH, 2=Harmonia Dueto/Trio, 3=Lower LH, 4=Bass Split)
     * de uma das 4 camadas (V1..V4) em tempo real.
     */
    fun setLayerMode(slotNumber: Int, mode: MultiVoiceLayerMode) {
        val chIndex = slotToChannel(slotNumber)
        val chState = VoiceEngine.channels.getOrNull(chIndex)
        val pid = selectedPresetId
        if (pid != null) {
            presetLayerModeOverrides["${pid}_${slotNumber}"] = mode.modeId
        }

        val assign = when (mode) {
            MultiVoiceLayerMode.OFF -> 3
            MultiVoiceLayerMode.NORMAL_UPPER, MultiVoiceLayerMode.HARMONY_DUET -> 0
            MultiVoiceLayerMode.LEFT_LOWER -> 1
            MultiVoiceLayerMode.BASS_SPLIT -> 2
        }

        when (slotNumber) {
            1 -> {
                MidiState.voice1ModeId = mode.modeId
                MidiState.voice1Assignment = assign
            }
            2 -> {
                MidiState.voice2ModeId = mode.modeId
                MidiState.voice2Assignment = assign
            }
            3 -> {
                MidiState.voice3ModeId = mode.modeId
                MidiState.voice3Assignment = assign
            }
            4 -> {
                MidiState.voice4ModeId = mode.modeId
                MidiState.voice4Assignment = assign
            }
        }

        if (chState != null) {
            chState.isEnabled = (mode != MultiVoiceLayerMode.OFF)
            if (mode == MultiVoiceLayerMode.OFF) {
                com.example.domain.midi_core.MidiDispatcher.sendControlChange(chIndex, 123, 0)
            }
        }

        if (mode == MultiVoiceLayerMode.HARMONY_DUET && !MidiState.enableCloseHarmony && !MidiState.enableWideHarmony) {
            MidiState.enableCloseHarmony = true
        }
        val anyHarmonyLayer = listOf(MidiState.voice1ModeId, MidiState.voice2ModeId, MidiState.voice3ModeId, MidiState.voice4ModeId).any { it == 2 }
        if (!anyHarmonyLayer) {
            com.example.domain.midi.GlobalMidiRouter.releaseAllHarmonyNotes()
        }

        MidiState.isLeftSplitEnabled = listOf(MidiState.voice1Assignment, MidiState.voice2Assignment, MidiState.voice3Assignment, MidiState.voice4Assignment).any { it == 1 || it == 2 }
    }

    /**
     * Aplica imediatamente qualquer um dos 90 MultiVoices oficiais (42 OMB 11.0 + 48 OMB 10.0) nos canais V1..V4:
     * - Slot 1 -> CH_RIGHT1 (0) (Preserva o timbre atual do usuário nos presets Generic 144..148!)
     * - Slot 2 -> CH_RIGHT2 (1)
     * - Slot 3 -> CH_LEFT   (2)
     * - Slot 4 -> CH_RIGHT3 (3)
     * Integra automaticamente os bancos de sons Panel / Sweet! / Cool! / Live! do Data List do Yamaha PSR-S750/S950
     * e também suporta endereçamento manual de Vozes Yamaha PSR-S750 e SoundFonts (.SF2).
     */
    fun applyPreset(preset: MultiVoicePreset) {
        selectedPresetId = preset.id

        // 1. Configura os harmonizadores automáticos da mão direita
        MidiState.enableCloseHarmony = preset.closeHarmony
        MidiState.enableWideHarmony = preset.wideHarmony
        if (!preset.closeHarmony && !preset.wideHarmony) {
            MidiState.enableVocalHarmony3 = false
            com.example.domain.midi.GlobalMidiRouter.releaseAllHarmonyNotes()
        }

        val slotMap = preset.voices.associateBy { it.slot }
        val isGenericPreset = preset.id in 144..148
        val availableSf = MidiState.soundFontRepository.availableVoices
        val allowAutoMapSf = MidiState.autoMapMultiVoiceSf2Enabled &&
            MidiState.soundOutputEngine != SoundOutputEngine.YAMAHA_HARDWARE &&
            availableSf.any { isMelodicSoundFont(it) }

        val targetChannels = listOf(
            1 to VoiceEngine.CH_RIGHT1,
            2 to VoiceEngine.CH_RIGHT2,
            3 to VoiceEngine.CH_LEFT,
            4 to VoiceEngine.CH_RIGHT3
        )

        var anyLeftOrSplit = false

        for ((slotNumber, chIndex) in targetChannels) {
            val chState = VoiceEngine.channels.getOrNull(chIndex) ?: continue
            val spec = slotMap[slotNumber]

            if (spec == null) {
                if (slotNumber == 1 && isGenericPreset) {
                    // Nos presets Generic (OMB 10 #44..#48), mantém intacto o timbre V1 atual escolhido pelo músico!
                    chState.isEnabled = true
                    chState.octaveShift = 0
                    val modeId = if (preset.closeHarmony || preset.wideHarmony) 2 else 1
                    MidiState.voice1ModeId = modeId
                    MidiState.voice1Assignment = 0
                    chState.sendVoiceConfigToDevice()
                } else {
                    chState.isEnabled = false
                    chState.octaveShift = 0
                    when (slotNumber) {
                        1 -> { MidiState.voice1Assignment = 3; MidiState.voice1ModeId = 0 }
                        2 -> { MidiState.voice2Assignment = 3; MidiState.voice2ModeId = 0 }
                        3 -> { MidiState.voice3Assignment = 3; MidiState.voice3ModeId = 0 }
                        4 -> { MidiState.voice4Assignment = 3; MidiState.voice4ModeId = 0 }
                    }
                    com.example.domain.midi_core.MidiDispatcher.sendControlChange(chIndex, 123, 0)
                }
                continue
            }

            val savedModeId = presetLayerModeOverrides["${preset.id}_${slotNumber}"]
            val layerMode = if (savedModeId != null) {
                MultiVoiceLayerMode.fromModeId(savedModeId)
            } else {
                spec.effectiveLayerMode
            }
            val assign = when (layerMode) {
                MultiVoiceLayerMode.OFF -> 3
                MultiVoiceLayerMode.NORMAL_UPPER, MultiVoiceLayerMode.HARMONY_DUET -> 0
                MultiVoiceLayerMode.LEFT_LOWER -> 1
                MultiVoiceLayerMode.BASS_SPLIT -> 2
            }

            when (slotNumber) {
                1 -> { MidiState.voice1Assignment = assign; MidiState.voice1ModeId = layerMode.modeId }
                2 -> { MidiState.voice2Assignment = assign; MidiState.voice2ModeId = layerMode.modeId }
                3 -> { MidiState.voice3Assignment = assign; MidiState.voice3ModeId = layerMode.modeId }
                4 -> { MidiState.voice4Assignment = assign; MidiState.voice4ModeId = layerMode.modeId }
            }
            if (assign == 1 || assign == 2) {
                anyLeftOrSplit = true
            }
            if (layerMode == MultiVoiceLayerMode.HARMONY_DUET && !MidiState.enableCloseHarmony && !MidiState.enableWideHarmony) {
                MidiState.enableCloseHarmony = true
            }

            // Resolve a Voz Yamaha PSR-S750 correspondente do Data List (Manual ou Auto-Mapeada Sweet!/Cool!/Panel)
            val manualYamaha = presetLayerYamahaBindings["${preset.id}_${slotNumber}"] ?: currentSlotYamahaOverride[slotNumber]
            val resolvedYamaha = manualYamaha ?: if (spec.bankMsb > 0 || spec.bankLsb > 0) {
                com.example.YamahaVoice(spec.patchName, spec.bankMsb, spec.bankLsb, spec.patch)
            } else {
                com.example.InstrumentDatabase.findBestYamahaVoiceForGm(spec.patch, spec.patchName)
            }

            chState.isEnabled = (layerMode != MultiVoiceLayerMode.OFF)
            chState.msb = resolvedYamaha.msb.coerceAtLeast(0)
            chState.lsb = resolvedYamaha.lsb.coerceAtLeast(0)
            chState.pc = resolvedYamaha.pc.coerceIn(0, 127)
            chState.voiceName = resolvedYamaha.name
            chState.volume = spec.volume.coerceIn(0, 127)
            chState.pan = if (spec.pan in 0..127) spec.pan else 64
            chState.reverb = if (spec.reverb in 0..127) spec.reverb else 40
            chState.chorus = if (spec.chorus in 0..127) spec.chorus else 0
            chState.dsp = if (spec.dsp in 0..127) spec.dsp else 0
            chState.octaveShift = spec.octave.coerceIn(-2, 2)

            // Prioridade 1: SoundFont (.sf2/.sfz) endereçado manualmente pelo usuário para esta camada (quando não está em modo somente Yamaha Hardware)
            val manualSf = presetLayerSf2Bindings["${preset.id}_${slotNumber}"] ?: currentSlotSf2Override[slotNumber]
            if (manualSf != null && MidiState.soundOutputEngine != SoundOutputEngine.YAMAHA_HARDWARE) {
                chState.isSoundFontMode = true
                chState.soundFontVoice = manualSf
                chState.voiceName = "${resolvedYamaha.name} [${manualSf.name}]"
                MidiState.soundFontSynth.setChannelVoice(chIndex, manualSf)
                MidiState.voiceManager?.setSoundFontMapping(chIndex, manualSf)
            } else if (allowAutoMapSf) {
                // Prioridade 2: Auto-Mapeamento GM a partir dos SoundFonts carregados (se ativado)
                val matchedSf = findBestMatchingSoundFont(spec.patch, spec.patchName, availableSf)
                if (matchedSf != null) {
                    chState.isSoundFontMode = true
                    chState.soundFontVoice = matchedSf
                    chState.voiceName = "${resolvedYamaha.name} (${matchedSf.name})"
                    MidiState.soundFontSynth.setChannelVoice(chIndex, matchedSf)
                    MidiState.voiceManager?.setSoundFontMapping(chIndex, matchedSf)
                }
            } else {
                // Modo Yamaha PSR-S750 Hardware ou sem .SF2 automático
                chState.isSoundFontMode = false
                chState.soundFontVoice = null
                MidiState.soundFontSynth.setChannelVoice(chIndex, null)
                MidiState.voiceManager?.setMapping(chIndex, resolvedYamaha.toDomainVoice())
            }

            MidiState.voiceManager?.let { vm ->
                vm.channelRemap[chIndex] = resolvedYamaha.toDomainVoice()
                vm.setVolume(chIndex, chState.volume)
                vm.setPan(chIndex, chState.pan)
                vm.setReverb(chIndex, chState.reverb)
                vm.setChorus(chIndex, chState.chorus)
            }
            // Sempre envia o Bank Select MSB/LSB + Program Change + CCs para o hardware Yamaha PSR-S750 (importante para Modo Yamaha e Modo Híbrido!)
            MidiState.sendProgramChange(chIndex, resolvedYamaha.msb, resolvedYamaha.lsb, resolvedYamaha.pc)
            MidiState.sendControlChange(chIndex, 7, chState.volume)
            MidiState.sendControlChange(chIndex, 10, chState.pan)
            MidiState.sendControlChange(chIndex, 91, chState.reverb)
            MidiState.sendControlChange(chIndex, 93, chState.chorus)
            MidiState.sendControlChange(chIndex, 94, chState.dsp)
            chState.sendVoiceConfigToDevice()
            // Envia CC#1 (Modulation) configurado pelo MultiVoice (ex: Mod 100 no Hammond Organ #15)
            com.example.domain.midi_core.MidiDispatcher.sendControlChange(chIndex, 1, spec.modulation.coerceIn(0, 127))
        }

        // Envia a cadeia oficial de efeitos XG / DSP do Yamaha PSR-S750 (Reverb + Chorus + DSP1 + DSP2)
        preset.dspConfig?.let { dspCfg ->
            PsrS750MultiVoiceCatalog.sendXgDspSysEx(dspCfg)
        }

        MidiState.isLeftSplitEnabled = anyLeftOrSplit
    }

    /**
     * Decodificador Binário Nativo de arquivos `.voi` do One Man Band 10 / 11.0 (Seção 7 da Especificação Unificada):
     * Cada MultiVoice possui exatamente 88 bytes = 4 sub-vozes (V1..V4) × 22 bytes (11 × int16 Big-Endian `>11h`):
     *   0: mode (0=Off, 1=Normal, 2=Harmony, 3=Left, 4=BassSplit)
     *   1: octave (-2..+2)
     *   2: patch (0..127)
     *   3: bank_msb (-1..127)
     *   4: bank_lsb (-1..127)
     *   5: volume (0..127)
     *   6: reverb (-1..127)
     *   7: chorus (-1..127)
     *   8: modulation (0..127)
     *   9: pan (0..127)
     *  10: channel_offset (0..3)
     */
    fun parseVoiBinaryBytes(
        rawBytes: ByteArray,
        presetName: String = "Imported .VOI",
        presetId: Int = 900
    ): MultiVoicePreset? {
        if (rawBytes.size < 88) return null
        val buf = java.nio.ByteBuffer.wrap(rawBytes).order(java.nio.ByteOrder.BIG_ENDIAN)
        val voices = mutableListOf<MultiVoiceLayerSpec>()
        var hasHarmony = false
        var hasSplit = false

        for (slot in 1..4) {
            val mode = buf.short.toInt()
            val octave = buf.short.toInt().coerceIn(-2, 2)
            val patch = buf.short.toInt().coerceIn(0, 127)
            val bankMsb = buf.short.toInt()
            val bankLsb = buf.short.toInt()
            val volume = buf.short.toInt().coerceIn(0, 127)
            val reverb = buf.short.toInt()
            val chorus = buf.short.toInt()
            val modulation = buf.short.toInt().coerceIn(0, 127)
            val pan = buf.short.toInt().coerceIn(0, 127)
            val channelOffset = buf.short.toInt()

            if (mode in 1..4) {
                if (mode == 2) hasHarmony = true
                if (mode == 3 || mode == 4) hasSplit = true
                val flagVal = when (mode) {
                    3 -> -1
                    4 -> 0
                    else -> 1
                }
                val omb11Mode = when (mode) {
                    1 -> 1
                    2 -> 2
                    3 -> 4
                    4 -> 5
                    else -> 0
                }
                voices.add(
                    MultiVoiceLayerSpec(
                        slot = slot,
                        patch = patch,
                        patchName = "GM Patch #${patch + 1}",
                        volume = volume,
                        bankMsb = bankMsb,
                        bankLsb = bankLsb,
                        pan = pan,
                        reverb = if (reverb >= 0) reverb else 40,
                        chorus = if (chorus >= 0) chorus else 0,
                        modulation = modulation,
                        octave = octave,
                        flag = flagVal,
                        omb11ModeId = omb11Mode
                    )
                )
            }
        }

        return MultiVoicePreset(
            id = presetId,
            displayIndex = 1,
            edition = "OMB11",
            name = presetName,
            closeHarmony = hasHarmony,
            wideHarmony = false,
            voices = voices
        )
    }

    /**
     * Exporta qualquer `MultiVoicePreset` para o formato binário `.voi` de 88 bytes (4 × 22 bytes Big-Endian `>11h`).
     */
    fun exportPresetToVoiBytes(preset: MultiVoicePreset): ByteArray {
        val buf = java.nio.ByteBuffer.allocate(88).order(java.nio.ByteOrder.BIG_ENDIAN)
        val slotMap = preset.voices.associateBy { it.slot }

        for (slot in 1..4) {
            val spec = slotMap[slot]
            if (spec == null) {
                // Slot inativo (mode = 0) com valores default do OMB
                buf.putShort(0) // mode = Off
                buf.putShort(0) // octave
                buf.putShort(0) // patch
                buf.putShort(-1) // bank_msb
                buf.putShort(-1) // bank_lsb
                buf.putShort(100) // volume
                buf.putShort(-1) // reverb
                buf.putShort(-1) // chorus
                buf.putShort(0) // modulation
                buf.putShort(64) // pan
                buf.putShort((slot - 1).toShort()) // channel_offset
            } else {
                val effectiveMode = presetLayerModeOverrides["${preset.id}_${slot}"]
                    ?: spec.effectiveLayerMode.modeId
                buf.putShort(effectiveMode.toShort())
                buf.putShort(spec.octave.toShort())
                buf.putShort(spec.patch.toShort())
                buf.putShort(spec.bankMsb.toShort())
                buf.putShort(spec.bankLsb.toShort())
                buf.putShort(spec.volume.toShort())
                buf.putShort(spec.reverb.toShort())
                buf.putShort(spec.chorus.toShort())
                buf.putShort(spec.modulation.toShort())
                buf.putShort(spec.pan.toShort())
                buf.putShort((slot - 1).toShort())
            }
        }
        return buf.array()
    }
}

