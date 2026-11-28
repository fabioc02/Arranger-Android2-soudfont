package com.example

import com.example.domain.audio.NativeAudioBridge
import com.example.domain.soundfont.model.SoundFontType
import com.example.domain.soundfont.repository.OnDemandSoundFontRepository
import com.example.ui.arranger.parseNordInspectionJson
import org.junit.Assert.*
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.File

class ClaviaNordDecoderTest {

    private fun writeBE16(out: ByteArray, offset: Int, value: Int) {
        out[offset] = ((value ushr 8) and 0xFF).toByte()
        out[offset + 1] = (value and 0xFF).toByte()
    }

    private fun writeBE32(out: ByteArray, offset: Int, value: Int) {
        out[offset] = ((value ushr 24) and 0xFF).toByte()
        out[offset + 1] = ((value ushr 16) and 0xFF).toByte()
        out[offset + 2] = ((value ushr 8) and 0xFF).toByte()
        out[offset + 3] = (value and 0xFF).toByte()
    }

    @Test
    fun `inspects Clavia Nord CBIN NSMP4 container and extracts map zones and stk metadata`() {
        val tempFile = File.createTempFile("White_Grand_Test", ".nsmp4")
        tempFile.deleteOnExit()

        val bos = ByteArrayOutputStream()

        // 1. CBIN header + NSMP inner header (0x00 .. 0x3B = 60 bytes)
        val prefix = ByteArray(0x3C)
        "CBIN".toByteArray(Charsets.ISO_8859_1).copyInto(prefix, 0x00)
        "nsmp".toByteArray(Charsets.ISO_8859_1).copyInto(prefix, 0x08)
        "NSMP".toByteArray(Charsets.ISO_8859_1).copyInto(prefix, 0x2C)
        bos.write(prefix)

        // 2. "hdr " chunk (12-byte header + 0x528 payload)
        val hdrPayload = ByteArray(0x528)
        writeBE16(hdrPayload, 0x506, 4096)  // Attack raw
        writeBE16(hdrPayload, 0x50A, 16384) // Decay raw
        writeBE16(hdrPayload, 0x50E, 8192)  // Release raw
        val hdrHeader = ByteArray(12)
        "hdr ".toByteArray(Charsets.ISO_8859_1).copyInto(hdrHeader, 0)
        writeBE32(hdrHeader, 4, hdrPayload.size)
        bos.write(hdrHeader)
        bos.write(hdrPayload)

        // 3. "map " chunk (12-byte header + 0x526 + 2 * 16 bytes for 2 keyzones)
        val mapPayload = ByteArray(0x526 + 32)
        // Zone 0: C1 (24) .. B3 (59), Root C2 (36), FineTune +5c, StrokeId 0
        val z0 = 0x526
        mapPayload[z0 + 0x02] = 24
        mapPayload[z0 + 0x03] = 59
        mapPayload[z0 + 0x04] = 36
        mapPayload[z0 + 0x05] = 5
        writeBE16(mapPayload, z0 + 0x0E, 0)
        // Zone 1: C4 (60) .. G8 (103), Root C4 (60), FineTune -3c, StrokeId 1
        val z1 = 0x526 + 16
        mapPayload[z1 + 0x02] = 60
        mapPayload[z1 + 0x03] = 103
        mapPayload[z1 + 0x04] = 60
        mapPayload[z1 + 0x05] = (-3).toByte()
        writeBE16(mapPayload, z1 + 0x0E, 1)

        val mapHeader = ByteArray(12)
        "map ".toByteArray(Charsets.ISO_8859_1).copyInto(mapHeader, 0)
        writeBE32(mapHeader, 4, mapPayload.size)
        bos.write(mapHeader)
        bos.write(mapPayload)

        // 4. "stk " chunk (12-byte header + 0x180 payload)
        val stkPayload = ByteArray(0x180)
        writeBE16(stkPayload, 0x02, 0)     // strokeId = 0
        writeBE32(stkPayload, 0x06, 70004) // 35002 frames * 2 channels
        writeBE32(stkPayload, 0x0A, 10000) // loopStart
        writeBE32(stkPayload, 0x12, 30000) // loopEnd
        stkPayload[0x1A] = 2               // stereo (2 channels)
        writeBE16(stkPayload, 0x26, 35002) // native Clavia 35002 Hz

        val stkHeader = ByteArray(12)
        "stk ".toByteArray(Charsets.ISO_8859_1).copyInto(stkHeader, 0)
        writeBE32(stkHeader, 4, stkPayload.size)
        bos.write(stkHeader)
        bos.write(stkPayload)

        tempFile.writeBytes(bos.toByteArray())

        // Verify metadata registration in OnDemandSoundFontRepository
        val repo = OnDemandSoundFontRepository()
        val meta = repo.registerSoundFont(tempFile)
        assertNotNull(meta)
        assertEquals(SoundFontType.NORD, meta!!.type)

        // Verify JSON inspection & parser
        val json = NativeAudioBridge.inspectNordFile(tempFile.absolutePath)
        val info = parseNordInspectionJson(json)
        assertTrue("Nord inspection should be valid: $json", info.valid)
        assertEquals("NSMP4", info.format)
        assertEquals("CBIN", info.outerMagic)
        assertEquals("NSMP", info.innerMagic)
        assertEquals(35002, info.sampleRate)
        assertEquals(2, info.channels)
        assertEquals(1, info.strokeCount)
        assertEquals(2, info.zoneCount)
        assertTrue(info.hasLoop)
        assertEquals(24, info.zones[0].keyLow)
        assertEquals(59, info.zones[0].keyHigh)
        assertEquals(36, info.zones[0].rootKey)
        assertEquals(60, info.zones[1].keyLow)
        assertEquals(103, info.zones[1].keyHigh)
        assertEquals(1, info.zones[1].strokeId)
    }

    @Test
    fun `saves and inspects Nord Stage 4 NS4P XML program preset`() {
        val tempFile = File.createTempFile("Forro_Stage4", ".ns4p")
        tempFile.deleteOnExit()

        NativeAudioBridge.setParam("p_timbre", 3f)
        NativeAudioBridge.setParam("s_aa", 0.15f)
        NativeAudioBridge.setParam("s_freq", 0.82f)

        val saved = NativeAudioBridge.saveNordProgram(
            tempFile.absolutePath,
            "White Grand Stage 4",
            "Grand"
        )
        assertTrue(saved)

        val json = NativeAudioBridge.inspectNordFile(tempFile.absolutePath)
        val info = parseNordInspectionJson(json)
        assertTrue(info.valid)
        assertEquals("NS4P", info.format)
        assertEquals("White Grand Stage 4", info.instrumentName)
        assertEquals("Grand", info.category)
    }

    @Test
    fun `validates official NSMP4 map layout and all 920 Nord Stage 4 parameters across 24 modules`() {
        // 1. Validate official 920 parameter catalog & module counts (Section 10)
        val catalog = com.example.ui.arranger.NordStageParameterCatalog.allParameters
        val byModule = com.example.ui.arranger.NordStageParameterCatalog.parametersByModule
        assertEquals("Expected exact 920 parameters from Section 10", 920, catalog.size)
        assertEquals(1, byModule["Drawbars"]?.size)
        assertEquals(55, byModule["common"]?.size)
        assertEquals(31, byModule["organ"]?.size)
        assertEquals(5, byModule["organA"]?.size)
        assertEquals(30, byModule["organADrawbars"]?.size)
        assertEquals(5, byModule["organAVibPerc"]?.size)
        assertEquals(59, byModule["organFx"]?.size)
        assertEquals(17, byModule["piano"]?.size)
        assertEquals(14, byModule["pianoA"]?.size)
        assertEquals(59, byModule["pianoAFx"]?.size)
        assertEquals(33, byModule["synth"]?.size)
        assertEquals(50, byModule["synthA"]?.size)
        assertEquals(59, byModule["synthAFx"]?.size)
        assertEquals(57, byModule["synthASound"]?.size)

        // 2. Validate official .nsmp4 map (+0x00 keyA, +0x01 keyB, +0x02 rootKey, +0x08 strokeId, +0x0E fineTune, +0x0F gainDb)
        val tempFile = File.createTempFile("Official_NSMP4_Layout", ".nsmp4")
        tempFile.deleteOnExit()
        val bos = ByteArrayOutputStream()
        val prefix = ByteArray(0x3C)
        "CBIN".toByteArray(Charsets.ISO_8859_1).copyInto(prefix, 0x00)
        "nsmp".toByteArray(Charsets.ISO_8859_1).copyInto(prefix, 0x08)
        "NSMP".toByteArray(Charsets.ISO_8859_1).copyInto(prefix, 0x2C)
        bos.write(prefix)

        val mapPayload = ByteArray(0x526 + 16)
        mapPayload[0x525] = 1
        val z0 = 0x526
        mapPayload[z0 + 0x00] = 36 // keyA
        mapPayload[z0 + 0x01] = 72 // keyB
        mapPayload[z0 + 0x02] = 48 // rootKey
        writeBE32(mapPayload, z0 + 0x08, 7) // strokeId = 7
        mapPayload[z0 + 0x0E] = (-4).toByte() // fineTuneCents = -4
        mapPayload[z0 + 0x0F] = (-2).toByte() // gainDb = -2 dB
        val mapHeader = ByteArray(12)
        "map ".toByteArray(Charsets.ISO_8859_1).copyInto(mapHeader, 0)
        writeBE32(mapHeader, 4, mapPayload.size)
        bos.write(mapHeader)
        bos.write(mapPayload)

        val stkPayload = ByteArray(0x80)
        writeBE32(stkPayload, 0x00, 7) // strokeId = 7
        writeBE16(stkPayload, 0x06, 44100) // sampleRate = 44100 Hz
        stkPayload[0x08] = 2 // stereo flag (2 = Stereo in Mode 2)
        val stkHeader = ByteArray(12)
        "stk ".toByteArray(Charsets.ISO_8859_1).copyInto(stkHeader, 0)
        writeBE32(stkHeader, 4, stkPayload.size)
        bos.write(stkHeader)
        bos.write(stkPayload)
        tempFile.writeBytes(bos.toByteArray())

        val info = parseNordInspectionJson(NativeAudioBridge.inspectNordFile(tempFile.absolutePath))
        assertTrue(info.valid)
        assertEquals(44100, info.sampleRate)
        assertEquals(2, info.channels)
        assertEquals(1, info.zoneCount)
        assertEquals(36, info.zones[0].keyLow)
        assertEquals(72, info.zones[0].keyHigh)
        assertEquals(48, info.zones[0].rootKey)
        assertEquals(7, info.zones[0].strokeId)
        assertEquals(-4, info.zones[0].fineTuneCents)
    }

    @Test
    fun `decodes Nord Wave 2 NSMP3 container with 0x307 map table and 16-bit chunk version header`() {
        val tempFile = File.createTempFile("Wave2_Lead_Test", ".nsmp3")
        tempFile.deleteOnExit()
        val bos = ByteArrayOutputStream()

        val prefix = ByteArray(0x3C)
        "CBIN".toByteArray(Charsets.ISO_8859_1).copyInto(prefix, 0x00)
        "nsmp".toByteArray(Charsets.ISO_8859_1).copyInto(prefix, 0x08)
        "NSMP".toByteArray(Charsets.ISO_8859_1).copyInto(prefix, 0x2C)
        bos.write(prefix)

        // NSMP3 map chunk uses table offset 0x307 and 16-bit chunkVersion (< 0x15) in upper 16 bits of offset+4
        val mapPayload = ByteArray(0x307 + 16)
        mapPayload[0x306] = 1
        val z0 = 0x307
        mapPayload[z0 + 0x00] = 48 // keyLow C3
        mapPayload[z0 + 0x01] = 84 // keyHigh C6
        mapPayload[z0 + 0x02] = 60 // rootKey C4
        writeBE32(mapPayload, z0 + 0x08, 3) // strokeId = 3
        mapPayload[z0 + 0x0E] = 2 // fineTune +2c
        mapPayload[z0 + 0x0F] = (-1).toByte() // gain -1 dB

        val mapHeader = ByteArray(12)
        "map ".toByteArray(Charsets.ISO_8859_1).copyInto(mapHeader, 0)
        writeBE16(mapHeader, 4, 0x0010) // 16-bit chunkVersion 0x10 (< 0x15 -> NSMP3)
        writeBE32(mapHeader, 8, mapPayload.size)
        bos.write(mapHeader)
        bos.write(mapPayload)

        val stkPayload = ByteArray(0x80)
        writeBE32(stkPayload, 0x00, 3) // strokeId = 3
        writeBE16(stkPayload, 0x06, 35002)
        stkPayload[0x08] = 1 // Mono
        val stkHeader = ByteArray(12)
        "stk ".toByteArray(Charsets.ISO_8859_1).copyInto(stkHeader, 0)
        writeBE16(stkHeader, 4, 0x0010)
        writeBE32(stkHeader, 8, stkPayload.size)
        bos.write(stkHeader)
        bos.write(stkPayload)

        tempFile.writeBytes(bos.toByteArray())

        val info = parseNordInspectionJson(NativeAudioBridge.inspectNordFile(tempFile.absolutePath))
        assertTrue(info.valid)
        assertEquals("NSMP3", info.format)
        assertFalse("One-shot NSMP3 stroke must not force a loop", info.hasLoop)
        assertEquals(1, info.zoneCount)
        assertEquals(48, info.zones[0].keyLow)
        assertEquals(84, info.zones[0].keyHigh)
        assertEquals(60, info.zones[0].rootKey)
        assertEquals(3, info.zones[0].strokeId)
    }
}
