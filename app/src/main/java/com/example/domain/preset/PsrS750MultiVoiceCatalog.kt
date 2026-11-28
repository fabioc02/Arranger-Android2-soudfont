package com.example.domain.preset

import com.example.domain.midi_core.MidiDispatcher

/**
 * Configuração oficial de cadeia de efeitos XG / DSP do Yamaha PSR-S750 (Data List pp. 42–47 & 83–86):
 * - Reverb Type: F0 43 10 4C 02 01 00 msb lsb F7
 * - Chorus Type: F0 43 10 4C 02 01 20 msb lsb F7
 * - DSP1 (Variation): F0 43 10 4C 02 01 40 msb lsb F7 + Connection (02 01 5A) + Part (02 01 5B)
 * - DSP2 (Insertion 1): F0 43 10 4C 03 00 00 msb lsb F7 + Part (03 00 0C)
 */
data class MultiVoiceDspConfig(
    val reverbName: String,
    val reverbMsb: Int,
    val reverbLsb: Int,
    val chorusName: String,
    val chorusMsb: Int,
    val chorusLsb: Int,
    val dsp1Name: String,
    val dsp1Msb: Int,
    val dsp1Lsb: Int,
    val dsp1TargetChannel: Int = 0, // 0=V1(R1), 1=V2(R2), 2=V3(Left), 3=V4(R3), 127=System
    val dsp2Name: String? = null,
    val dsp2Msb: Int = 0,
    val dsp2Lsb: Int = 0,
    val dsp2TargetChannel: Int = 1
) {
    val summaryLabel: String
        get() = buildString {
            append(reverbName)
            append(" • ")
            append(chorusName)
            append(" • ")
            append(dsp1Name)
            if (!dsp2Name.isNullOrBlank()) {
                append(" + ")
                append(dsp2Name)
            }
        }
}

/**
 * Catálogo Oficial de 36 MultiVoices Exclusivos para o Banco de Vozes e DSPs do Yamaha PSR-S750:
 * - Banco 1 (#1..#12, IDs 201..212): Forró, Piseiro, Xote & Brega Funk
 * - Banco 2 (#13..#24, IDs 213..224): Arrocha, Seresta, Sertanejo & Balada
 * - Banco 3 (#25..#36, IDs 225..236): Gospel/Worship, Samba/Pagode, Pop/Rock & Bossa/Jazz
 *
 * Todos os endereços (MSB / LSB / PC 0-based = Prg-1) e códigos SysEx de Reverb/Chorus/DSP1/DSP2
 * foram extraídos diretamente do Data List oficial do Yamaha PSR-S750/S950.
 */
object PsrS750MultiVoiceCatalog {

    val styleCategories: List<String> = listOf(
        "Todos",
        "Forró",
        "Piseiro",
        "Arrocha",
        "Sertanejo",
        "Gospel",
        "Samba/Pagode",
        "Pop/Rock",
        "Balada",
        "Jazz/Bossa"
    )

    fun sendXgDspSysEx(dsp: MultiVoiceDspConfig) {
        // 1. XG System Reverb Type (02 01 00 msb lsb)
        MidiDispatcher.sendSysEx(
            byteArrayOf(
                0xF0.toByte(), 0x43, 0x10, 0x4C, 0x02, 0x01, 0x00,
                (dsp.reverbMsb and 0x7F).toByte(),
                (dsp.reverbLsb and 0x7F).toByte(),
                0xF7.toByte()
            )
        )
        // 2. XG System Chorus Type (02 01 20 msb lsb)
        MidiDispatcher.sendSysEx(
            byteArrayOf(
                0xF0.toByte(), 0x43, 0x10, 0x4C, 0x02, 0x01, 0x20,
                (dsp.chorusMsb and 0x7F).toByte(),
                (dsp.chorusLsb and 0x7F).toByte(),
                0xF7.toByte()
            )
        )
        // 3. XG DSP1 Variation Type (02 01 40 msb lsb)
        MidiDispatcher.sendSysEx(
            byteArrayOf(
                0xF0.toByte(), 0x43, 0x10, 0x4C, 0x02, 0x01, 0x40,
                (dsp.dsp1Msb and 0x7F).toByte(),
                (dsp.dsp1Lsb and 0x7F).toByte(),
                0xF7.toByte()
            )
        )
        // 4. XG DSP1 Connection: 0x00 = Insertion (canal dedicado), 0x01 = System (envio CC94 global)
        val isSystem = dsp.dsp1TargetChannel >= 16
        val connByte: Byte = if (isSystem) 0x01 else 0x00
        MidiDispatcher.sendSysEx(
            byteArrayOf(
                0xF0.toByte(), 0x43, 0x10, 0x4C, 0x02, 0x01, 0x5A,
                connByte,
                0xF7.toByte()
            )
        )
        if (!isSystem) {
            MidiDispatcher.sendSysEx(
                byteArrayOf(
                    0xF0.toByte(), 0x43, 0x10, 0x4C, 0x02, 0x01, 0x5B,
                    (dsp.dsp1TargetChannel and 0x0F).toByte(),
                    0xF7.toByte()
                )
            )
        }
        // 5. Opcional: XG DSP2 Insertion Block 1 (03 00 00 msb lsb + 03 00 0C part)
        if (!dsp.dsp2Name.isNullOrBlank() && (dsp.dsp2Msb > 0 || dsp.dsp2Lsb > 0)) {
            MidiDispatcher.sendSysEx(
                byteArrayOf(
                    0xF0.toByte(), 0x43, 0x10, 0x4C, 0x03, 0x00, 0x00,
                    (dsp.dsp2Msb and 0x7F).toByte(),
                    (dsp.dsp2Lsb and 0x7F).toByte(),
                    0xF7.toByte()
                )
            )
            MidiDispatcher.sendSysEx(
                byteArrayOf(
                    0xF0.toByte(), 0x43, 0x10, 0x4C, 0x03, 0x00, 0x0C,
                    (dsp.dsp2TargetChannel and 0x0F).toByte(),
                    0xF7.toByte()
                )
            )
        }
    }

    val presets: List<MultiVoicePreset> = listOf(
        // =====================================================================
        // BANCO 1 — FORRÓ, PISEIRO, XOTE & BREGA FUNK (#1..#12, IDs 201..212)
        // =====================================================================
        MultiVoicePreset(
            id = 201, displayIndex = 1, edition = "PSR_S750",
            name = "Sanfona Forró Pé-de-Serra",
            styleTag = "Forró",
            dspConfig = MultiVoiceDspConfig(
                reverbName = "STAGE1", reverbMsb = 3, reverbLsb = 16,
                chorusName = "SYMPHONIC1", chorusMsb = 68, chorusLsb = 16,
                dsp1Name = "COMP MELODY", dsp1Msb = 105, dsp1Lsb = 16, dsp1TargetChannel = 0,
                dsp2Name = "CHORUS1", dsp2Msb = 66, dsp2Lsb = 17, dsp2TargetChannel = 1
            ),
            voices = listOf(
                MultiVoiceLayerSpec(1, 21, "FrenchMusette", 124, bankMsb = 0, bankLsb = 119, pan = 58, reverb = 36, chorus = 24, dsp = 72, octave = 0, omb11ModeId = 1),
                MultiVoiceLayerSpec(2, 21, "MasterAccord", 92, bankMsb = 0, bankLsb = 118, pan = 70, reverb = 32, chorus = 30, dsp = 56, octave = 0, omb11ModeId = 1),
                MultiVoiceLayerSpec(3, 33, "ElectricBass (Cool!)", 118, bankMsb = 0, bankLsb = 114, pan = 64, reverb = 8, chorus = 0, dsp = 0, octave = 0, omb11ModeId = 5)
            )
        ),
        MultiVoicePreset(
            id = 202, displayIndex = 2, edition = "PSR_S750",
            name = "Sanfona Piseiro + Club Lead",
            styleTag = "Piseiro",
            dspConfig = MultiVoiceDspConfig(
                reverbName = "PLATE1", reverbMsb = 4, reverbLsb = 16,
                chorusName = "CHORUS1", chorusMsb = 66, chorusLsb = 17,
                dsp1Name = "TEMPO DELAY1", dsp1Msb = 21, dsp1Lsb = 0, dsp1TargetChannel = 1,
                dsp2Name = "COMP MED", dsp2Msb = 83, dsp2Lsb = 16, dsp2TargetChannel = 0
            ),
            voices = listOf(
                MultiVoiceLayerSpec(1, 21, "MasterAccord", 122, bankMsb = 0, bankLsb = 118, pan = 60, reverb = 34, chorus = 20, dsp = 68, octave = 0, omb11ModeId = 1),
                MultiVoiceLayerSpec(2, 62, "ClubLead", 88, bankMsb = 104, bankLsb = 3, pan = 70, reverb = 42, chorus = 38, dsp = 64, octave = 0, omb11ModeId = 1),
                MultiVoiceLayerSpec(3, 39, "SubBass", 124, bankMsb = 0, bankLsb = 114, pan = 64, reverb = 0, chorus = 0, dsp = 0, octave = -1, omb11ModeId = 5)
            )
        ),
        MultiVoicePreset(
            id = 203, displayIndex = 3, edition = "PSR_S750",
            name = "Sanfona Dueto Forró (Harmonia)",
            styleTag = "Forró",
            closeHarmony = true,
            dspConfig = MultiVoiceDspConfig(
                reverbName = "BALLAD HALL", reverbMsb = 1, reverbLsb = 19,
                chorusName = "CHORUS2", chorusMsb = 66, chorusLsb = 8,
                dsp1Name = "HM ENHANCE1", dsp1Msb = 81, dsp1Lsb = 16, dsp1TargetChannel = 0
            ),
            voices = listOf(
                MultiVoiceLayerSpec(1, 21, "JazzAccordion", 118, bankMsb = 0, bankLsb = 120, pan = 64, reverb = 38, chorus = 26, dsp = 74, octave = 0, omb11ModeId = 2),
                MultiVoiceLayerSpec(2, 21, "FrenchMusette", 84, bankMsb = 0, bankLsb = 119, pan = 56, reverb = 34, chorus = 22, dsp = 40, octave = 0, omb11ModeId = 1),
                MultiVoiceLayerSpec(3, 49, "Strings (Live!)", 96, bankMsb = 0, bankLsb = 117, pan = 64, reverb = 54, chorus = 28, dsp = 0, octave = 1, omb11ModeId = 4)
            )
        ),
        MultiVoicePreset(
            id = 204, displayIndex = 4, edition = "PSR_S750",
            name = "Piseiro Saw Hook + Sub Bass",
            styleTag = "Piseiro",
            dspConfig = MultiVoiceDspConfig(
                reverbName = "STAGE1", reverbMsb = 3, reverbLsb = 16,
                chorusName = "ENS DETUNE1", chorusMsb = 87, chorusLsb = 0,
                dsp1Name = "TEMPO CROSS1", dsp1Msb = 22, dsp1Lsb = 0, dsp1TargetChannel = 0,
                dsp2Name = "SYMPHONIC1", dsp2Msb = 68, dsp2Lsb = 16, dsp2TargetChannel = 1
            ),
            voices = listOf(
                MultiVoiceLayerSpec(1, 81, "DetunedSawOct", 122, bankMsb = 104, bankLsb = 8, pan = 58, reverb = 38, chorus = 48, dsp = 70, octave = 0, omb11ModeId = 1),
                MultiVoiceLayerSpec(2, 81, "DancyHook", 98, bankMsb = 104, bankLsb = 9, pan = 70, reverb = 42, chorus = 54, dsp = 60, octave = 0, omb11ModeId = 1),
                MultiVoiceLayerSpec(3, 39, "TightBass", 126, bankMsb = 104, bankLsb = 3, pan = 64, reverb = 0, chorus = 0, dsp = 0, octave = -1, omb11ModeId = 5)
            )
        ),
        MultiVoicePreset(
            id = 205, displayIndex = 5, edition = "PSR_S750",
            name = "Piseiro Brassy Lead + Steirisch",
            styleTag = "Piseiro",
            dspConfig = MultiVoiceDspConfig(
                reverbName = "PLATE1", reverbMsb = 4, reverbLsb = 16,
                chorusName = "CHORUS1", chorusMsb = 66, chorusLsb = 17,
                dsp1Name = "DELAY LCR1", dsp1Msb = 5, dsp1Lsb = 16, dsp1TargetChannel = 0
            ),
            voices = listOf(
                MultiVoiceLayerSpec(1, 62, "BrassyLead", 120, bankMsb = 104, bankLsb = 5, pan = 64, reverb = 36, chorus = 32, dsp = 66, octave = 0, omb11ModeId = 1),
                MultiVoiceLayerSpec(2, 21, "Steirisch", 94, bankMsb = 0, bankLsb = 117, pan = 58, reverb = 30, chorus = 18, dsp = 36, octave = 0, omb11ModeId = 1),
                MultiVoiceLayerSpec(3, 38, "KickBass", 124, bankMsb = 104, bankLsb = 1, pan = 64, reverb = 0, chorus = 0, dsp = 0, octave = -1, omb11ModeId = 5)
            )
        ),
        MultiVoicePreset(
            id = 206, displayIndex = 6, edition = "PSR_S750",
            name = "Forró Eletrônico Hyper Brass",
            styleTag = "Forró",
            dspConfig = MultiVoiceDspConfig(
                reverbName = "STAGE1", reverbMsb = 3, reverbLsb = 16,
                chorusName = "CHORUS1", chorusMsb = 66, chorusLsb = 17,
                dsp1Name = "COMP MELODY", dsp1Msb = 105, dsp1Lsb = 16, dsp1TargetChannel = 0
            ),
            voices = listOf(
                MultiVoiceLayerSpec(1, 62, "HyperBrass (Live!)", 124, bankMsb = 0, bankLsb = 118, pan = 60, reverb = 40, chorus = 24, dsp = 76, octave = 0, omb11ModeId = 1),
                MultiVoiceLayerSpec(2, 63, "FatSynthBrass", 96, bankMsb = 0, bankLsb = 116, pan = 68, reverb = 38, chorus = 34, dsp = 48, octave = 0, omb11ModeId = 1),
                MultiVoiceLayerSpec(3, 33, "ElectricBass (Cool!)", 120, bankMsb = 0, bankLsb = 114, pan = 64, reverb = 6, chorus = 0, dsp = 0, octave = 0, omb11ModeId = 5)
            )
        ),
        MultiVoicePreset(
            id = 207, displayIndex = 7, edition = "PSR_S750",
            name = "Forró Romântico Piano + Strings",
            styleTag = "Forró",
            dspConfig = MultiVoiceDspConfig(
                reverbName = "BALLAD HALL", reverbMsb = 1, reverbLsb = 19,
                chorusName = "SYMPHONIC1", chorusMsb = 68, chorusLsb = 16,
                dsp1Name = "DELAY LCR1", dsp1Msb = 5, dsp1Lsb = 16, dsp1TargetChannel = 0
            ),
            voices = listOf(
                MultiVoiceLayerSpec(1, 0, "GrandPiano (Live!)", 124, bankMsb = 0, bankLsb = 113, pan = 64, reverb = 46, chorus = 16, dsp = 40, octave = 0, omb11ModeId = 1),
                MultiVoiceLayerSpec(2, 49, "Strings (Live!)", 96, bankMsb = 0, bankLsb = 117, pan = 64, reverb = 58, chorus = 36, dsp = 24, octave = 0, omb11ModeId = 1),
                MultiVoiceLayerSpec(3, 0, "WarmGrand (Live!)", 104, bankMsb = 0, bankLsb = 114, pan = 64, reverb = 44, chorus = 12, dsp = 0, octave = 1, omb11ModeId = 4)
            )
        ),
        MultiVoicePreset(
            id = 208, displayIndex = 8, edition = "PSR_S750",
            name = "Xote Musette + Bandoneon Pad",
            styleTag = "Forró",
            dspConfig = MultiVoiceDspConfig(
                reverbName = "BASIC HALL", reverbMsb = 1, reverbLsb = 21,
                chorusName = "CHORUS2", chorusMsb = 66, chorusLsb = 8,
                dsp1Name = "HM ENHANCE1", dsp1Msb = 81, dsp1Lsb = 16, dsp1TargetChannel = 0
            ),
            voices = listOf(
                MultiVoiceLayerSpec(1, 21, "Musette", 122, bankMsb = 0, bankLsb = 112, pan = 60, reverb = 38, chorus = 24, dsp = 64, octave = 0, omb11ModeId = 1),
                MultiVoiceLayerSpec(2, 23, "Bandoneon", 86, bankMsb = 0, bankLsb = 113, pan = 68, reverb = 34, chorus = 20, dsp = 30, octave = 0, omb11ModeId = 1),
                MultiVoiceLayerSpec(3, 89, "NeoWarmPad", 94, bankMsb = 0, bankLsb = 115, pan = 64, reverb = 58, chorus = 32, dsp = 0, octave = 1, omb11ModeId = 4)
            )
        ),
        MultiVoicePreset(
            id = 209, displayIndex = 9, edition = "PSR_S750",
            name = "Gaita Sweet! + Sanfona Nordestina",
            styleTag = "Forró",
            dspConfig = MultiVoiceDspConfig(
                reverbName = "STAGE1", reverbMsb = 3, reverbLsb = 16,
                chorusName = "CHORUS1", chorusMsb = 66, chorusLsb = 17,
                dsp1Name = "AMP2 CLEAN", dsp1Msb = 98, dsp1Lsb = 35, dsp1TargetChannel = 0
            ),
            voices = listOf(
                MultiVoiceLayerSpec(1, 22, "Harmonica (Sweet!)", 124, bankMsb = 0, bankLsb = 112, pan = 64, reverb = 42, chorus = 18, dsp = 62, octave = 0, omb11ModeId = 1),
                MultiVoiceLayerSpec(2, 21, "FrenchMusette", 88, bankMsb = 0, bankLsb = 119, pan = 56, reverb = 34, chorus = 22, dsp = 24, octave = 0, omb11ModeId = 1),
                MultiVoiceLayerSpec(3, 1, "SteelGuitar (S.Art!)", 102, bankMsb = 8, bankLsb = 32, pan = 70, reverb = 32, chorus = 12, dsp = 0, octave = 1, omb11ModeId = 4)
            )
        ),
        MultiVoicePreset(
            id = 210, displayIndex = 10, edition = "PSR_S750",
            name = "Piseiro Chorus Saw + Fat Hook",
            styleTag = "Piseiro",
            dspConfig = MultiVoiceDspConfig(
                reverbName = "PLATE1", reverbMsb = 4, reverbLsb = 16,
                chorusName = "ENS DETUNE1", chorusMsb = 87, chorusLsb = 0,
                dsp1Name = "TEMPO DELAY1", dsp1Msb = 21, dsp1Lsb = 0, dsp1TargetChannel = 0
            ),
            voices = listOf(
                MultiVoiceLayerSpec(1, 81, "ChorusSawLead", 122, bankMsb = 104, bankLsb = 10, pan = 58, reverb = 36, chorus = 44, dsp = 72, octave = 0, omb11ModeId = 1),
                MultiVoiceLayerSpec(2, 51, "FatSawHook", 98, bankMsb = 104, bankLsb = 7, pan = 70, reverb = 38, chorus = 48, dsp = 58, octave = 0, omb11ModeId = 1),
                MultiVoiceLayerSpec(3, 39, "SubBass", 124, bankMsb = 0, bankLsb = 114, pan = 64, reverb = 0, chorus = 0, dsp = 0, octave = -1, omb11ModeId = 5)
            )
        ),
        MultiVoicePreset(
            id = 211, displayIndex = 11, edition = "PSR_S750",
            name = "Forró Sax Tenor + Pop Brass",
            styleTag = "Forró",
            dspConfig = MultiVoiceDspConfig(
                reverbName = "STAGE1", reverbMsb = 3, reverbLsb = 16,
                chorusName = "CHORUS1", chorusMsb = 66, chorusLsb = 17,
                dsp1Name = "COMP MELODY", dsp1Msb = 105, dsp1Lsb = 16, dsp1TargetChannel = 0
            ),
            voices = listOf(
                MultiVoiceLayerSpec(1, 66, "PopTenor (Sweet!)", 124, bankMsb = 0, bankLsb = 127, pan = 62, reverb = 44, chorus = 18, dsp = 74, octave = 0, omb11ModeId = 1),
                MultiVoiceLayerSpec(2, 62, "PopBrass (Live!)", 92, bankMsb = 0, bankLsb = 117, pan = 68, reverb = 38, chorus = 22, dsp = 44, octave = 0, omb11ModeId = 1),
                MultiVoiceLayerSpec(3, 62, "OctaveBrass (Live!)", 100, bankMsb = 0, bankLsb = 116, pan = 64, reverb = 36, chorus = 18, dsp = 0, octave = 1, omb11ModeId = 4)
            )
        ),
        MultiVoicePreset(
            id = 212, displayIndex = 12, edition = "PSR_S750",
            name = "Brega Funk / Piseiro Punch + Bell",
            styleTag = "Piseiro",
            dspConfig = MultiVoiceDspConfig(
                reverbName = "PLATE1", reverbMsb = 4, reverbLsb = 16,
                chorusName = "TEMPO CROSS1", chorusMsb = 22, chorusLsb = 0,
                dsp1Name = "DELAY LCR1", dsp1Msb = 5, dsp1Lsb = 16, dsp1TargetChannel = 0
            ),
            voices = listOf(
                MultiVoiceLayerSpec(1, 81, "PunchLead", 120, bankMsb = 104, bankLsb = 7, pan = 60, reverb = 34, chorus = 40, dsp = 70, octave = 0, omb11ModeId = 1),
                MultiVoiceLayerSpec(2, 120, "MagicBell (S.Art!)", 86, bankMsb = 8, bankLsb = 32, pan = 72, reverb = 52, chorus = 46, dsp = 56, octave = 1, omb11ModeId = 1),
                MultiVoiceLayerSpec(3, 39, "TightBass", 126, bankMsb = 104, bankLsb = 3, pan = 64, reverb = 0, chorus = 0, dsp = 0, octave = -1, omb11ModeId = 5)
            )
        ),

        // =====================================================================
        // BANCO 2 — ARROCHA, SERESTA, SERTANEJO & BALADA (#13..#24, IDs 213..224)
        // =====================================================================
        MultiVoicePreset(
            id = 213, displayIndex = 13, edition = "PSR_S750",
            name = "Arrocha Sax Romântico + Strings",
            styleTag = "Arrocha",
            dspConfig = MultiVoiceDspConfig(
                reverbName = "BALLAD HALL", reverbMsb = 1, reverbLsb = 19,
                chorusName = "SYMPHONIC1", chorusMsb = 68, chorusLsb = 16,
                dsp1Name = "DELAY LCR1", dsp1Msb = 5, dsp1Lsb = 16, dsp1TargetChannel = 0
            ),
            voices = listOf(
                MultiVoiceLayerSpec(1, 66, "BalladTenor (Sweet!)", 125, bankMsb = 0, bankLsb = 126, pan = 64, reverb = 54, chorus = 22, dsp = 68, octave = 0, omb11ModeId = 1),
                MultiVoiceLayerSpec(2, 49, "Strings (Live!)", 84, bankMsb = 0, bankLsb = 117, pan = 64, reverb = 62, chorus = 38, dsp = 24, octave = 0, omb11ModeId = 1),
                MultiVoiceLayerSpec(3, 89, "NeoWarmPad", 94, bankMsb = 0, bankLsb = 115, pan = 64, reverb = 64, chorus = 34, dsp = 0, octave = 1, omb11ModeId = 4)
            )
        ),
        MultiVoicePreset(
            id = 214, displayIndex = 14, edition = "PSR_S750",
            name = "Arrocha Guitarra Clean Chorus",
            styleTag = "Arrocha",
            dspConfig = MultiVoiceDspConfig(
                reverbName = "BALLAD HALL", reverbMsb = 1, reverbLsb = 19,
                chorusName = "CHORUS1", chorusMsb = 66, chorusLsb = 17,
                dsp1Name = "AMP2 CLEAN", dsp1Msb = 98, dsp1Lsb = 35, dsp1TargetChannel = 0,
                dsp2Name = "TEMPO DELAY1", dsp2Msb = 21, dsp2Lsb = 0, dsp2TargetChannel = 1
            ),
            voices = listOf(
                MultiVoiceLayerSpec(1, 3, "CleanSolid (S.Art!)", 124, bankMsb = 8, bankLsb = 34, pan = 58, reverb = 46, chorus = 48, dsp = 74, octave = 0, omb11ModeId = 1),
                MultiVoiceLayerSpec(2, 27, "ChorusSolid (Cool!)", 92, bankMsb = 0, bankLsb = 107, pan = 70, reverb = 48, chorus = 56, dsp = 64, octave = 0, omb11ModeId = 1),
                MultiVoiceLayerSpec(3, 0, "WarmGrand (Live!)", 102, bankMsb = 0, bankLsb = 114, pan = 64, reverb = 44, chorus = 16, dsp = 0, octave = 1, omb11ModeId = 4)
            )
        ),
        MultiVoicePreset(
            id = 215, displayIndex = 15, edition = "PSR_S750",
            name = "Seresta Violão Nylon + Heaven",
            styleTag = "Arrocha",
            dspConfig = MultiVoiceDspConfig(
                reverbName = "BALLAD HALL", reverbMsb = 1, reverbLsb = 19,
                chorusName = "CELESTE1", chorusMsb = 66, chorusLsb = 0,
                dsp1Name = "TEMPO DELAY1", dsp1Msb = 21, dsp1Lsb = 0, dsp1TargetChannel = 0
            ),
            voices = listOf(
                MultiVoiceLayerSpec(1, 0, "ConcertGuitar (S.Art!)", 125, bankMsb = 8, bankLsb = 32, pan = 60, reverb = 50, chorus = 24, dsp = 54, octave = 0, omb11ModeId = 1),
                MultiVoiceLayerSpec(2, 88, "SweetHeaven", 82, bankMsb = 0, bankLsb = 118, pan = 68, reverb = 66, chorus = 44, dsp = 38, octave = 0, omb11ModeId = 1),
                MultiVoiceLayerSpec(3, 50, "ButterStrings", 96, bankMsb = 104, bankLsb = 2, pan = 64, reverb = 60, chorus = 32, dsp = 0, octave = 1, omb11ModeId = 4)
            )
        ),
        MultiVoicePreset(
            id = 216, displayIndex = 16, edition = "PSR_S750",
            name = "Arrocha Metais Dueto (Harmonia)",
            styleTag = "Arrocha",
            closeHarmony = true,
            dspConfig = MultiVoiceDspConfig(
                reverbName = "STAGE1", reverbMsb = 3, reverbLsb = 16,
                chorusName = "CHORUS1", chorusMsb = 66, chorusLsb = 17,
                dsp1Name = "COMP MELODY", dsp1Msb = 105, dsp1Lsb = 16, dsp1TargetChannel = 0
            ),
            voices = listOf(
                MultiVoiceLayerSpec(1, 56, "GoldenTrumpet (Sweet!)", 118, bankMsb = 0, bankLsb = 122, pan = 60, reverb = 44, chorus = 18, dsp = 72, octave = 0, omb11ModeId = 2),
                MultiVoiceLayerSpec(2, 66, "SaxSection (Live!)", 96, bankMsb = 0, bankLsb = 116, pan = 68, reverb = 42, chorus = 24, dsp = 48, octave = 0, omb11ModeId = 1),
                MultiVoiceLayerSpec(3, 62, "PopBrass (Live!)", 98, bankMsb = 0, bankLsb = 117, pan = 64, reverb = 40, chorus = 20, dsp = 0, octave = 1, omb11ModeId = 4)
            )
        ),
        MultiVoicePreset(
            id = 217, displayIndex = 17, edition = "PSR_S750",
            name = "Sertanejo Sanfona + Violão 12c",
            styleTag = "Sertanejo",
            dspConfig = MultiVoiceDspConfig(
                reverbName = "BASIC HALL", reverbMsb = 1, reverbLsb = 21,
                chorusName = "CHORUS2", chorusMsb = 66, chorusLsb = 8,
                dsp1Name = "HM ENHANCE1", dsp1Msb = 81, dsp1Lsb = 16, dsp1TargetChannel = 0
            ),
            voices = listOf(
                MultiVoiceLayerSpec(1, 21, "MasterAccord", 122, bankMsb = 0, bankLsb = 118, pan = 58, reverb = 38, chorus = 22, dsp = 68, octave = 0, omb11ModeId = 1),
                MultiVoiceLayerSpec(2, 25, "12StringGtr (Live!)", 96, bankMsb = 0, bankLsb = 113, pan = 70, reverb = 40, chorus = 32, dsp = 36, octave = 0, omb11ModeId = 1),
                MultiVoiceLayerSpec(3, 1, "SteelGuitar (S.Art!)", 100, bankMsb = 8, bankLsb = 32, pan = 64, reverb = 36, chorus = 18, dsp = 0, octave = 1, omb11ModeId = 4)
            )
        ),
        MultiVoicePreset(
            id = 218, displayIndex = 18, edition = "PSR_S750",
            name = "Sertanejo Raiz Viola + Steirisch",
            styleTag = "Sertanejo",
            closeHarmony = true,
            dspConfig = MultiVoiceDspConfig(
                reverbName = "STAGE1", reverbMsb = 3, reverbLsb = 16,
                chorusName = "CHORUS1", chorusMsb = 66, chorusLsb = 17,
                dsp1Name = "AMP2 CLEAN", dsp1Msb = 98, dsp1Lsb = 35, dsp1TargetChannel = 0
            ),
            voices = listOf(
                MultiVoiceLayerSpec(1, 1, "SteelGuitar (S.Art!)", 122, bankMsb = 8, bankLsb = 32, pan = 60, reverb = 40, chorus = 26, dsp = 64, octave = 0, omb11ModeId = 2),
                MultiVoiceLayerSpec(2, 21, "Steirisch", 92, bankMsb = 0, bankLsb = 117, pan = 68, reverb = 34, chorus = 20, dsp = 30, octave = 0, omb11ModeId = 1),
                MultiVoiceLayerSpec(3, 33, "ElectricBass (Cool!)", 118, bankMsb = 0, bankLsb = 114, pan = 64, reverb = 8, chorus = 0, dsp = 0, octave = 0, omb11ModeId = 5)
            )
        ),
        MultiVoicePreset(
            id = 219, displayIndex = 19, edition = "PSR_S750",
            name = "Sertanejo Universitário Guitar Solo",
            styleTag = "Sertanejo",
            dspConfig = MultiVoiceDspConfig(
                reverbName = "STAGE1", reverbMsb = 3, reverbLsb = 16,
                chorusName = "CHORUS1", chorusMsb = 66, chorusLsb = 17,
                dsp1Name = "V_DIST CRUNC", dsp1Msb = 98, dsp1Lsb = 18, dsp1TargetChannel = 0,
                dsp2Name = "DELAY LCR1", dsp2Msb = 5, dsp2Lsb = 16, dsp2TargetChannel = 1
            ),
            voices = listOf(
                MultiVoiceLayerSpec(1, 5, "GuitarHero (S.Art!)", 122, bankMsb = 8, bankLsb = 32, pan = 62, reverb = 44, chorus = 24, dsp = 82, octave = 0, omb11ModeId = 1),
                MultiVoiceLayerSpec(2, 3, "WarmSolid (S.Art!)", 84, bankMsb = 8, bankLsb = 33, pan = 68, reverb = 42, chorus = 28, dsp = 56, octave = 0, omb11ModeId = 1),
                MultiVoiceLayerSpec(3, 49, "Strings (Live!)", 94, bankMsb = 0, bankLsb = 117, pan = 64, reverb = 54, chorus = 28, dsp = 0, octave = 1, omb11ModeId = 4)
            )
        ),
        MultiVoicePreset(
            id = 220, displayIndex = 20, edition = "PSR_S750",
            name = "Sertanejo Pedal Steel + Strings",
            styleTag = "Sertanejo",
            dspConfig = MultiVoiceDspConfig(
                reverbName = "BALLAD HALL", reverbMsb = 1, reverbLsb = 19,
                chorusName = "SYMPHONIC1", chorusMsb = 68, chorusLsb = 16,
                dsp1Name = "DELAY LCR1", dsp1Msb = 5, dsp1Lsb = 16, dsp1TargetChannel = 0
            ),
            voices = listOf(
                MultiVoiceLayerSpec(1, 3, "PedalSteel (S.Art!)", 124, bankMsb = 8, bankLsb = 36, pan = 62, reverb = 54, chorus = 30, dsp = 68, octave = 0, omb11ModeId = 1),
                MultiVoiceLayerSpec(2, 49, "ConcertStrings (S.Art!)", 90, bankMsb = 8, bankLsb = 32, pan = 66, reverb = 62, chorus = 36, dsp = 24, octave = 0, omb11ModeId = 1),
                MultiVoiceLayerSpec(3, 0, "WarmGrand (Live!)", 100, bankMsb = 0, bankLsb = 114, pan = 64, reverb = 48, chorus = 16, dsp = 0, octave = 1, omb11ModeId = 4)
            )
        ),
        MultiVoicePreset(
            id = 221, displayIndex = 21, edition = "PSR_S750",
            name = "Balada Romântica SweetDX + Strings",
            styleTag = "Balada",
            dspConfig = MultiVoiceDspConfig(
                reverbName = "BALLAD HALL", reverbMsb = 1, reverbLsb = 19,
                chorusName = "CHORUS1", chorusMsb = 66, chorusLsb = 17,
                dsp1Name = "SYMPHONIC1", dsp1Msb = 68, dsp1Lsb = 16, dsp1TargetChannel = 0
            ),
            voices = listOf(
                MultiVoiceLayerSpec(1, 5, "SweetDX (Cool!)", 122, bankMsb = 104, bankLsb = 0, pan = 60, reverb = 54, chorus = 48, dsp = 72, octave = 0, omb11ModeId = 1),
                MultiVoiceLayerSpec(2, 50, "ButterStrings", 96, bankMsb = 104, bankLsb = 2, pan = 68, reverb = 62, chorus = 42, dsp = 30, octave = 0, omb11ModeId = 1),
                MultiVoiceLayerSpec(3, 5, "BalladDX (Cool!)", 96, bankMsb = 0, bankLsb = 124, pan = 64, reverb = 52, chorus = 36, dsp = 0, octave = 1, omb11ModeId = 4)
            )
        ),
        MultiVoicePreset(
            id = 222, displayIndex = 22, edition = "PSR_S750",
            name = "Balada Warm Grand + Sax Alto",
            styleTag = "Balada",
            dspConfig = MultiVoiceDspConfig(
                reverbName = "PIANO HALL", reverbMsb = 1, reverbLsb = 20,
                chorusName = "CHORUS2", chorusMsb = 66, chorusLsb = 8,
                dsp1Name = "DELAY LCR1", dsp1Msb = 5, dsp1Lsb = 16, dsp1TargetChannel = 1
            ),
            voices = listOf(
                MultiVoiceLayerSpec(1, 0, "WarmGrand (Live!)", 122, bankMsb = 0, bankLsb = 114, pan = 60, reverb = 52, chorus = 16, dsp = 24, octave = 0, omb11ModeId = 1),
                MultiVoiceLayerSpec(2, 65, "AltoSax (Sweet!)", 102, bankMsb = 0, bankLsb = 114, pan = 68, reverb = 56, chorus = 20, dsp = 68, octave = 0, omb11ModeId = 1),
                MultiVoiceLayerSpec(3, 89, "NeoWarmPad", 92, bankMsb = 0, bankLsb = 115, pan = 64, reverb = 64, chorus = 34, dsp = 0, octave = 1, omb11ModeId = 4)
            )
        ),
        MultiVoicePreset(
            id = 223, displayIndex = 23, edition = "PSR_S750",
            name = "Seresta Bandoneon & Violino",
            styleTag = "Balada",
            dspConfig = MultiVoiceDspConfig(
                reverbName = "BALLAD HALL", reverbMsb = 1, reverbLsb = 19,
                chorusName = "SYMPHONIC1", chorusMsb = 68, chorusLsb = 16,
                dsp1Name = "HM ENHANCE1", dsp1Msb = 81, dsp1Lsb = 16, dsp1TargetChannel = 0
            ),
            voices = listOf(
                MultiVoiceLayerSpec(1, 23, "Bandoneon", 120, bankMsb = 0, bankLsb = 113, pan = 58, reverb = 48, chorus = 24, dsp = 62, octave = 0, omb11ModeId = 1),
                MultiVoiceLayerSpec(2, 40, "Violin (Sweet!)", 104, bankMsb = 0, bankLsb = 113, pan = 70, reverb = 56, chorus = 28, dsp = 40, octave = 0, omb11ModeId = 1),
                MultiVoiceLayerSpec(3, 0, "ConcertGuitar (S.Art!)", 96, bankMsb = 8, bankLsb = 32, pan = 64, reverb = 44, chorus = 14, dsp = 0, octave = 1, omb11ModeId = 4)
            )
        ),
        MultiVoicePreset(
            id = 224, displayIndex = 24, edition = "PSR_S750",
            name = "Arrocha Suitcase EP + Choir",
            styleTag = "Arrocha",
            dspConfig = MultiVoiceDspConfig(
                reverbName = "RICH PLATE", reverbMsb = 4, reverbLsb = 1,
                chorusName = "EP PHASER1", chorusMsb = 72, chorusLsb = 17,
                dsp1Name = "EP TREMOLO", dsp1Msb = 70, dsp1Lsb = 18, dsp1TargetChannel = 0
            ),
            voices = listOf(
                MultiVoiceLayerSpec(1, 4, "SuitcaseEP (Cool!)", 124, bankMsb = 0, bankLsb = 118, pan = 64, reverb = 50, chorus = 48, dsp = 74, octave = 0, omb11ModeId = 1),
                MultiVoiceLayerSpec(2, 52, "GospelVoices (Live!)", 84, bankMsb = 0, bankLsb = 116, pan = 64, reverb = 64, chorus = 32, dsp = 20, octave = 0, omb11ModeId = 1),
                MultiVoiceLayerSpec(3, 88, "DreamHeaven", 92, bankMsb = 0, bankLsb = 121, pan = 64, reverb = 68, chorus = 40, dsp = 0, octave = 1, omb11ModeId = 4)
            )
        ),

        // =====================================================================
        // BANCO 3 — GOSPEL, WORSHIP, SAMBA/PAGODE, POP/ROCK & JAZZ (#25..#36, IDs 225..236)
        // =====================================================================
        MultiVoicePreset(
            id = 225, displayIndex = 25, edition = "PSR_S750",
            name = "Worship Grand Piano + Shimmer",
            styleTag = "Gospel",
            dspConfig = MultiVoiceDspConfig(
                reverbName = "ATMO HALL", reverbMsb = 1, reverbLsb = 23,
                chorusName = "SYMPHONIC1", chorusMsb = 68, chorusLsb = 16,
                dsp1Name = "TEMPO CROSS1", dsp1Msb = 22, dsp1Lsb = 0, dsp1TargetChannel = 1,
                dsp2Name = "COMP MED", dsp2Msb = 83, dsp2Lsb = 16, dsp2TargetChannel = 0
            ),
            voices = listOf(
                MultiVoiceLayerSpec(1, 0, "GrandPiano (Live!)", 126, bankMsb = 0, bankLsb = 113, pan = 64, reverb = 62, chorus = 20, dsp = 52, octave = 0, omb11ModeId = 1),
                MultiVoiceLayerSpec(2, 88, "AmbientPad", 94, bankMsb = 104, bankLsb = 0, pan = 64, reverb = 82, chorus = 48, dsp = 74, octave = 0, omb11ModeId = 1),
                MultiVoiceLayerSpec(3, 88, "DreamHeaven", 96, bankMsb = 0, bankLsb = 121, pan = 64, reverb = 84, chorus = 44, dsp = 0, octave = 1, omb11ModeId = 4),
                MultiVoiceLayerSpec(4, 120, "MagicBell (S.Art!)", 66, bankMsb = 8, bankLsb = 32, pan = 70, reverb = 78, chorus = 46, dsp = 44, octave = 1, omb11ModeId = 1)
            )
        ),
        MultiVoicePreset(
            id = 226, displayIndex = 26, edition = "PSR_S750",
            name = "Gospel Adoração Piano + Pad + Str",
            styleTag = "Gospel",
            dspConfig = MultiVoiceDspConfig(
                reverbName = "ATMO HALL", reverbMsb = 1, reverbLsb = 23,
                chorusName = "SYMPHONIC1", chorusMsb = 68, chorusLsb = 16,
                dsp1Name = "DELAY LCR1", dsp1Msb = 5, dsp1Lsb = 16, dsp1TargetChannel = 0
            ),
            voices = listOf(
                MultiVoiceLayerSpec(1, 2, "BalladStack", 124, bankMsb = 0, bankLsb = 114, pan = 64, reverb = 64, chorus = 32, dsp = 56, octave = 0, omb11ModeId = 1),
                MultiVoiceLayerSpec(2, 49, "ConcertStrings (S.Art!)", 96, bankMsb = 8, bankLsb = 32, pan = 64, reverb = 74, chorus = 40, dsp = 30, octave = 0, omb11ModeId = 1),
                MultiVoiceLayerSpec(3, 89, "NeoWarmPad", 100, bankMsb = 0, bankLsb = 115, pan = 64, reverb = 78, chorus = 42, dsp = 0, octave = 1, omb11ModeId = 4),
                MultiVoiceLayerSpec(4, 5, "SparkleStack (Cool!)", 72, bankMsb = 0, bankLsb = 121, pan = 68, reverb = 68, chorus = 46, dsp = 36, octave = 0, omb11ModeId = 1)
            )
        ),
        MultiVoicePreset(
            id = 227, displayIndex = 27, edition = "PSR_S750",
            name = "Gospel Hammond B3 Rotary",
            styleTag = "Gospel",
            dspConfig = MultiVoiceDspConfig(
                reverbName = "STAGE1", reverbMsb = 3, reverbLsb = 16,
                chorusName = "ROTARY SP5", chorusMsb = 66, chorusLsb = 18,
                dsp1Name = "DUAL ROT BRT", dsp1Msb = 99, dsp1Lsb = 16, dsp1TargetChannel = 0,
                dsp2Name = "OVERDRIVE", dsp2Msb = 74, dsp2Lsb = 0, dsp2TargetChannel = 1
            ),
            voices = listOf(
                MultiVoiceLayerSpec(1, 16, "GospelOrgan", 126, bankMsb = 0, bankLsb = 119, pan = 60, reverb = 44, chorus = 56, dsp = 96, modulation = 90, octave = 0, omb11ModeId = 1),
                MultiVoiceLayerSpec(2, 113, "JazzRotary (S.Art!)", 94, bankMsb = 8, bankLsb = 32, pan = 68, reverb = 40, chorus = 48, dsp = 72, octave = 0, omb11ModeId = 1),
                MultiVoiceLayerSpec(3, 16, "CurvedBars (Cool!)", 106, bankMsb = 0, bankLsb = 121, pan = 64, reverb = 38, chorus = 36, dsp = 0, octave = 1, omb11ModeId = 4)
            )
        ),
        MultiVoicePreset(
            id = 228, displayIndex = 28, edition = "PSR_S750",
            name = "Gospel Coral Live! + Grand Piano",
            styleTag = "Gospel",
            dspConfig = MultiVoiceDspConfig(
                reverbName = "HALL L", reverbMsb = 1, reverbLsb = 7,
                chorusName = "SYMPHONIC1", chorusMsb = 68, chorusLsb = 16,
                dsp1Name = "COMP MELODY", dsp1Msb = 105, dsp1Lsb = 16, dsp1TargetChannel = 0
            ),
            voices = listOf(
                MultiVoiceLayerSpec(1, 0, "WarmGrand (Live!)", 122, bankMsb = 0, bankLsb = 114, pan = 64, reverb = 58, chorus = 22, dsp = 54, octave = 0, omb11ModeId = 1),
                MultiVoiceLayerSpec(2, 52, "GospelVoices (Live!)", 104, bankMsb = 0, bankLsb = 116, pan = 64, reverb = 72, chorus = 38, dsp = 32, octave = 0, omb11ModeId = 1),
                MultiVoiceLayerSpec(3, 48, "StudioStrings (S.Art!)", 98, bankMsb = 8, bankLsb = 32, pan = 64, reverb = 68, chorus = 34, dsp = 0, octave = 1, omb11ModeId = 4)
            )
        ),
        MultiVoicePreset(
            id = 229, displayIndex = 29, edition = "PSR_S750",
            name = "Worship Galaxy EP + Ambient Pad",
            styleTag = "Gospel",
            dspConfig = MultiVoiceDspConfig(
                reverbName = "ATMO HALL", reverbMsb = 1, reverbLsb = 23,
                chorusName = "EP PHASER1", chorusMsb = 72, chorusLsb = 17,
                dsp1Name = "TEMPO DELAY1", dsp1Msb = 21, dsp1Lsb = 0, dsp1TargetChannel = 0
            ),
            voices = listOf(
                MultiVoiceLayerSpec(1, 4, "GalaxyEP (Cool!)", 124, bankMsb = 0, bankLsb = 114, pan = 64, reverb = 62, chorus = 54, dsp = 76, octave = 0, omb11ModeId = 1),
                MultiVoiceLayerSpec(2, 88, "AmbientPad", 94, bankMsb = 104, bankLsb = 0, pan = 64, reverb = 80, chorus = 48, dsp = 36, octave = 0, omb11ModeId = 1),
                MultiVoiceLayerSpec(3, 50, "BrightPopPad", 92, bankMsb = 104, bankLsb = 3, pan = 64, reverb = 72, chorus = 40, dsp = 0, octave = 1, omb11ModeId = 4)
            )
        ),
        MultiVoicePreset(
            id = 230, displayIndex = 30, edition = "PSR_S750",
            name = "Gospel Metais + Órgão Pentecostal",
            styleTag = "Gospel",
            dspConfig = MultiVoiceDspConfig(
                reverbName = "STAGE1", reverbMsb = 3, reverbLsb = 16,
                chorusName = "CHORUS1", chorusMsb = 66, chorusLsb = 17,
                dsp1Name = "COMP MELODY", dsp1Msb = 105, dsp1Lsb = 16, dsp1TargetChannel = 0,
                dsp2Name = "ROTARY SP1", dsp2Msb = 69, dsp2Lsb = 16, dsp2TargetChannel = 2
            ),
            voices = listOf(
                MultiVoiceLayerSpec(1, 56, "BigBandBrass (S.Art!)", 124, bankMsb = 8, bankLsb = 37, pan = 60, reverb = 46, chorus = 24, dsp = 76, octave = 0, omb11ModeId = 1),
                MultiVoiceLayerSpec(2, 62, "PopBrass (Live!)", 100, bankMsb = 0, bankLsb = 117, pan = 68, reverb = 44, chorus = 26, dsp = 48, octave = 0, omb11ModeId = 1),
                MultiVoiceLayerSpec(3, 18, "RotorOrgan (Cool!)", 108, bankMsb = 0, bankLsb = 117, pan = 64, reverb = 40, chorus = 38, dsp = 72, octave = 1, omb11ModeId = 4)
            )
        ),
        MultiVoicePreset(
            id = 231, displayIndex = 31, edition = "PSR_S750",
            name = "Worship Guitarra Clean + Delay",
            styleTag = "Gospel",
            dspConfig = MultiVoiceDspConfig(
                reverbName = "ATMO HALL", reverbMsb = 1, reverbLsb = 23,
                chorusName = "TEMPO CROSS1", chorusMsb = 22, chorusLsb = 0,
                dsp1Name = "AMP2 CLEAN", dsp1Msb = 98, dsp1Lsb = 35, dsp1TargetChannel = 0,
                dsp2Name = "TEMPO DELAY1", dsp2Msb = 21, dsp2Lsb = 0, dsp2TargetChannel = 1
            ),
            voices = listOf(
                MultiVoiceLayerSpec(1, 3, "CleanElectric (S.Art!)", 124, bankMsb = 8, bankLsb = 35, pan = 62, reverb = 66, chorus = 52, dsp = 82, octave = 0, omb11ModeId = 1),
                MultiVoiceLayerSpec(2, 88, "AmbientPad", 88, bankMsb = 104, bankLsb = 0, pan = 66, reverb = 82, chorus = 48, dsp = 60, octave = 0, omb11ModeId = 1),
                MultiVoiceLayerSpec(3, 101, "Skydiver", 84, bankMsb = 0, bankLsb = 112, pan = 64, reverb = 78, chorus = 44, dsp = 0, octave = 1, omb11ModeId = 4)
            )
        ),
        MultiVoicePreset(
            id = 232, displayIndex = 32, edition = "PSR_S750",
            name = "Samba/Pagode Violão + Flauta",
            styleTag = "Samba/Pagode",
            dspConfig = MultiVoiceDspConfig(
                reverbName = "BASIC HALL", reverbMsb = 1, reverbLsb = 21,
                chorusName = "CHORUS2", chorusMsb = 66, chorusLsb = 8,
                dsp1Name = "HM ENHANCE1", dsp1Msb = 81, dsp1Lsb = 16, dsp1TargetChannel = 0
            ),
            voices = listOf(
                MultiVoiceLayerSpec(1, 0, "NylonGuitar (S.Art!)", 124, bankMsb = 8, bankLsb = 34, pan = 58, reverb = 42, chorus = 18, dsp = 60, octave = 0, omb11ModeId = 1),
                MultiVoiceLayerSpec(2, 73, "Flute (Sweet!)", 98, bankMsb = 0, bankLsb = 114, pan = 70, reverb = 48, chorus = 22, dsp = 36, octave = 0, omb11ModeId = 1),
                MultiVoiceLayerSpec(3, 33, "ElectricBass (Cool!)", 120, bankMsb = 0, bankLsb = 114, pan = 64, reverb = 8, chorus = 0, dsp = 0, octave = 0, omb11ModeId = 5)
            )
        ),
        MultiVoicePreset(
            id = 233, displayIndex = 33, edition = "PSR_S750",
            name = "Pagode Romântico DX + Soprano Sax",
            styleTag = "Samba/Pagode",
            dspConfig = MultiVoiceDspConfig(
                reverbName = "BALLAD HALL", reverbMsb = 1, reverbLsb = 19,
                chorusName = "CHORUS1", chorusMsb = 66, chorusLsb = 17,
                dsp1Name = "DELAY LCR1", dsp1Msb = 5, dsp1Lsb = 16, dsp1TargetChannel = 1
            ),
            voices = listOf(
                MultiVoiceLayerSpec(1, 5, "DX Dynamics (Cool!)", 122, bankMsb = 0, bankLsb = 123, pan = 58, reverb = 48, chorus = 42, dsp = 34, octave = 0, omb11ModeId = 1),
                MultiVoiceLayerSpec(2, 64, "SopranoSax (Sweet!)", 104, bankMsb = 0, bankLsb = 113, pan = 70, reverb = 54, chorus = 22, dsp = 68, octave = 0, omb11ModeId = 1),
                MultiVoiceLayerSpec(3, 50, "ButterStrings", 94, bankMsb = 104, bankLsb = 2, pan = 64, reverb = 58, chorus = 32, dsp = 0, octave = 1, omb11ModeId = 4)
            )
        ),
        MultiVoicePreset(
            id = 234, displayIndex = 34, edition = "PSR_S750",
            name = "Pop/Rock Octave Piano + Pop Pad",
            styleTag = "Pop/Rock",
            dspConfig = MultiVoiceDspConfig(
                reverbName = "PLATE1", reverbMsb = 4, reverbLsb = 16,
                chorusName = "CHORUS1", chorusMsb = 66, chorusLsb = 17,
                dsp1Name = "COMP MELODY", dsp1Msb = 105, dsp1Lsb = 16, dsp1TargetChannel = 0
            ),
            voices = listOf(
                MultiVoiceLayerSpec(1, 3, "OctavePiano1 (Live!)", 124, bankMsb = 0, bankLsb = 113, pan = 64, reverb = 44, chorus = 20, dsp = 72, octave = 0, omb11ModeId = 1),
                MultiVoiceLayerSpec(2, 50, "BrightPopPad", 94, bankMsb = 104, bankLsb = 3, pan = 64, reverb = 52, chorus = 38, dsp = 36, octave = 0, omb11ModeId = 1),
                MultiVoiceLayerSpec(3, 36, "SlapBass", 120, bankMsb = 0, bankLsb = 112, pan = 64, reverb = 6, chorus = 0, dsp = 0, octave = 0, omb11ModeId = 5)
            )
        ),
        MultiVoicePreset(
            id = 235, displayIndex = 35, edition = "PSR_S750",
            name = "Rock Solo Guitar + Rock Organ",
            styleTag = "Pop/Rock",
            dspConfig = MultiVoiceDspConfig(
                reverbName = "STAGE1", reverbMsb = 3, reverbLsb = 16,
                chorusName = "CHORUS1", chorusMsb = 66, chorusLsb = 17,
                dsp1Name = "MLT DS SOLO", dsp1Msb = 95, dsp1Lsb = 32, dsp1TargetChannel = 0,
                dsp2Name = "ROTARY SP1", dsp2Msb = 69, dsp2Lsb = 16, dsp2TargetChannel = 1
            ),
            voices = listOf(
                MultiVoiceLayerSpec(1, 4, "HeavyRock (S.Art!)", 124, bankMsb = 8, bankLsb = 32, pan = 60, reverb = 42, chorus = 24, dsp = 92, octave = 0, omb11ModeId = 1),
                MultiVoiceLayerSpec(2, 113, "RockRotary (S.Art!)", 96, bankMsb = 8, bankLsb = 33, pan = 68, reverb = 38, chorus = 36, dsp = 76, octave = 0, omb11ModeId = 1),
                MultiVoiceLayerSpec(3, 39, "SubBass", 122, bankMsb = 0, bankLsb = 114, pan = 64, reverb = 0, chorus = 0, dsp = 0, octave = -1, omb11ModeId = 5)
            )
        ),
        MultiVoicePreset(
            id = 236, displayIndex = 36, edition = "PSR_S750",
            name = "Bossa/Jazz Tremolo EP + Sax S.Art!",
            styleTag = "Jazz/Bossa",
            dspConfig = MultiVoiceDspConfig(
                reverbName = "PIANO HALL", reverbMsb = 1, reverbLsb = 20,
                chorusName = "CHORUS2", chorusMsb = 66, chorusLsb = 8,
                dsp1Name = "EP TREMOLO", dsp1Msb = 70, dsp1Lsb = 18, dsp1TargetChannel = 0,
                dsp2Name = "DELAY LCR1", dsp2Msb = 5, dsp2Lsb = 16, dsp2TargetChannel = 1
            ),
            voices = listOf(
                MultiVoiceLayerSpec(1, 4, "TremoloEP (Cool!)", 122, bankMsb = 0, bankLsb = 113, pan = 58, reverb = 48, chorus = 32, dsp = 76, octave = 0, omb11ModeId = 1),
                MultiVoiceLayerSpec(2, 82, "Saxophone (S.Art!)", 100, bankMsb = 8, bankLsb = 32, pan = 70, reverb = 52, chorus = 20, dsp = 56, octave = 0, omb11ModeId = 1),
                MultiVoiceLayerSpec(3, 26, "JazzGuitar (Cool!)", 98, bankMsb = 0, bankLsb = 115, pan = 64, reverb = 40, chorus = 18, dsp = 0, octave = 1, omb11ModeId = 4)
            )
        )
    )
}
