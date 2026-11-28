package com.example.domain.soundfont.repository

import com.example.domain.soundfont.model.SoundFontMetadata
import com.example.domain.soundfont.model.SoundFontPreset
import com.example.domain.soundfont.model.SoundFontVoice

/**
 * Built-in starter SoundFonts disabled per user request.
 * All SoundFonts are supplied and imported directly by the user (.sf2 / .sfz).
 */
object StarterSoundFontLibrary {
    const val STARTER_PREFIX = "starter_lib://"

    fun getAllStarterVoices(): List<SoundFontVoice> = emptyList()
    fun getStarterMetadata(filePath: String): SoundFontMetadata? = null
    fun getStarterPreset(filePath: String, bank: Int, program: Int): SoundFontPreset? = null
}
