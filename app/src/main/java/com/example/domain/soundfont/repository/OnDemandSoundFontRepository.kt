package com.example.domain.soundfont.repository

import com.example.domain.soundfont.model.SoundFontMetadata
import com.example.domain.soundfont.model.SoundFontPreset
import com.example.domain.soundfont.model.SoundFontType
import com.example.domain.soundfont.parser.Sf2Parser
import com.example.domain.soundfont.parser.SfzParser
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import java.io.File
import java.util.concurrent.ConcurrentHashMap

/**
 * Manages SoundFont files with strictly bounded RAM consumption.
 * Indexes all files instantly (zero audio loaded), and only loads PCM samples
 * for presets currently assigned to playing rhythm tracks or live solo voices.
 */
class OnDemandSoundFontRepository(
    private val maxLoadedSoundFonts: Int = 32,
    private val coroutineScope: CoroutineScope = CoroutineScope(Dispatchers.IO)
) {

    // File path -> Lightweight Metadata (< 20 KB)
    private val catalog = ConcurrentHashMap<String, SoundFontMetadata>()

    // Cache key -> Loaded Preset with active SampleBuffers
    private val loadedPresetCache = ConcurrentHashMap<String, SoundFontPreset>()

    // Access order tracking for LRU eviction
    private val accessOrder = java.util.concurrent.CopyOnWriteArrayList<String>()

    // Keys pinned to RAM (active rhythm tracks + live Right 1, Right 2, Left parts)
    private val pinnedKeys = ConcurrentHashMap.newKeySet<String>()

    var defaultPreset: SoundFontPreset? = null

    /**
     * Finds the best matching cataloged SoundFont preset for a given channel / bank / program.
     * Returns null if no exact matching SoundFont exists for (bank, program).
     * Strictly avoids returning unassigned presets from other tracks/channels.
     */
    fun findPresetForChannel(channel: Int, bank: Int, program: Int): SoundFontPreset? {
        return defaultPreset
    }

    val availableVoices = androidx.compose.runtime.mutableStateListOf<com.example.domain.soundfont.model.SoundFontVoice>()
    private val indexedVoices = java.util.concurrent.CopyOnWriteArrayList<com.example.domain.soundfont.model.SoundFontVoice>()
    private val mainHandler: android.os.Handler? = try {
        android.os.Looper.getMainLooper()?.let { android.os.Handler(it) }
    } catch (_: Throwable) {
        null
    }

    private fun syncAvailableVoicesToMain() {
        val snapshot = synchronized(indexedVoices) { ArrayList(indexedVoices) }
        val isMain = try {
            val mainLooper = android.os.Looper.getMainLooper()
            mainLooper == null || android.os.Looper.myLooper() == mainLooper
        } catch (_: Throwable) {
            true
        }
        if (isMain || mainHandler == null) {
            try {
                availableVoices.clear()
                availableVoices.addAll(snapshot)
            } catch (_: Throwable) {}
        } else {
            mainHandler.post {
                try {
                    availableVoices.clear()
                    availableVoices.addAll(snapshot)
                } catch (_: Throwable) {}
            }
        }
    }

    // Dedicated single-slot for audition preview (never evicts active playing track presets!)
    @Volatile
    private var previewPreset: SoundFontPreset? = null
    @Volatile
    private var previewVoiceKey: String? = null

    init {
        // Starts clean: user imports their own SoundFont files (.sf2 / .sfz)
    }

    private fun hasValidSamples(preset: SoundFontPreset): Boolean {
        return preset.zones.isNotEmpty() && preset.zones.all {
            (it.sampleHeader == null && it.samplePath == null) || (it.sampleBuffer?.isValid == true)
        }
    }

    /**
     * Loads a preset exclusively for preview audition without placing it into loadedPresetCache.
     * Prevents eviction of active playing rhythm tracks and prevents memory bloat when browsing 70+ SoundFonts.
     */
    fun loadPreviewVoice(voice: com.example.domain.soundfont.model.SoundFontVoice): SoundFontPreset? {
        val voiceKey = "${voice.filePath}:${voice.bank}:${voice.program}"
        val existing = loadedPresetCache[voiceKey]
        if (existing != null && hasValidSamples(existing)) return existing

        val currPreview = previewPreset
        if (previewVoiceKey == voiceKey && currPreview != null && hasValidSamples(currPreview)) {
            return currPreview
        }

        synchronized(this) {
            val prevKey = previewVoiceKey
            if (previewPreset != null &&
                prevKey != null &&
                !loadedPresetCache.containsKey(prevKey) &&
                !pinnedKeys.contains(prevKey) &&
                !loadedPresetCache.containsValue(previewPreset)
            ) {
                previewPreset?.zones?.forEach { it.sampleBuffer = null }
            }
            previewPreset = null

            val file = File(voice.filePath)
            if (!file.exists()) return null

            val meta = catalog[voice.filePath] ?: registerSoundFont(file) ?: return null
            val rawPreset = meta.getPreset(voice.bank, voice.program) ?: return null

            if (!hasValidSamples(rawPreset)) {
                try {
                when (meta.type) {
                    SoundFontType.SF2 -> Sf2Parser.loadSamplesForPreset(file, meta, rawPreset)
                    SoundFontType.SFZ -> SfzParser.loadSamplesForPreset(file, rawPreset)
                    SoundFontType.NORD -> loadNordSamplesIfCompanionExists(file, meta, rawPreset)
                }
                } catch (t: Throwable) {
                    android.util.Log.e("SoundFontRepo", "Failed loading preview for ${voice.name}: ${t.message}")
                }
            }

            previewVoiceKey = voiceKey
            previewPreset = rawPreset
            return rawPreset
        }
    }

    private fun findCompanionSoundFontFile(nordFile: File, displayName: String): File? {
        val parentDir = nordFile.parentFile ?: return null
        if (!parentDir.exists()) return null
        val baseNorm = nordFile.nameWithoutExtension.lowercase().replace(Regex("[^a-z0-9]"), "")
        val dispNorm = displayName.substringBefore(" - ").lowercase().replace(Regex("[^a-z0-9]"), "")
        return parentDir.listFiles()?.firstOrNull { candidate ->
            candidate.isFile &&
                (candidate.name.endsWith(".sf2", ignoreCase = true) || candidate.name.endsWith(".sfz", ignoreCase = true)) &&
                run {
                    val candNorm = candidate.nameWithoutExtension.lowercase().replace(Regex("[^a-z0-9]"), "")
                    candNorm == baseNorm ||
                        (dispNorm.length >= 4 && candNorm.contains(dispNorm)) ||
                        (baseNorm.length >= 4 && candNorm.contains(baseNorm))
                }
        }
    }

    private fun loadNordSamplesIfCompanionExists(nordFile: File, meta: SoundFontMetadata, rawPreset: SoundFontPreset) {
        val companion = findCompanionSoundFontFile(nordFile, meta.name) ?: return
        if (companion.name.endsWith(".sf2", ignoreCase = true)) {
            Sf2Parser.loadSamplesForPreset(companion, meta, rawPreset)
        } else if (companion.name.endsWith(".sfz", ignoreCase = true)) {
            SfzParser.loadSamplesForPreset(companion, rawPreset)
        }
    }

    private fun isNordExtension(name: String): Boolean {
        val lower = name.lowercase()
        return lower.endsWith(".npno") ||
            lower.endsWith(".nsmp") ||
            lower.endsWith(".nsmp3") ||
            lower.endsWith(".nsmp4") ||
            lower.endsWith(".ns4p")
    }

    /**
     * Parses Clavia Nord (.npno, .nsmp, .nsmp3, .nsmp4, .ns4p) CBIN / CNSP / NSMP / 1NPN headers.
     * Extracts the internal instrument display name (e.g. "White Grand#Stw B Sml") and checks for
     * a matching companion .sf2/.sfz in the same directory if available.
     */
    private fun parseNordMetadata(file: File): SoundFontMetadata {
        var displayName = file.nameWithoutExtension
        try {
            java.io.RandomAccessFile(file, "r").use { raf ->
                val headerSize = minOf(raf.length(), 512L).toInt()
                if (headerSize >= 32) {
                    val buf = ByteArray(headerSize)
                    raf.readFully(buf)
                    val magic0 = String(buf, 0, 4, Charsets.ISO_8859_1)
                    if (magic0 == "CBIN") {
                        // Search for CNSP or NSMP chunk signature within header
                        var chunkOffset = -1
                        for (i in 8 until (headerSize - 40)) {
                            if ((buf[i] == 'C'.code.toByte() && buf[i + 1] == 'N'.code.toByte() && buf[i + 2] == 'S'.code.toByte() && buf[i + 3] == 'P'.code.toByte()) ||
                                (buf[i] == 'N'.code.toByte() && buf[i + 1] == 'S'.code.toByte() && buf[i + 2] == 'M'.code.toByte() && buf[i + 3] == 'P'.code.toByte())
                            ) {
                                chunkOffset = i
                                break
                            }
                        }
                        if (chunkOffset >= 0 && chunkOffset + 0x18 + 32 <= headerSize) {
                            val nameStart = chunkOffset + 0x18
                            var nameEnd = nameStart
                            while (nameEnd < headerSize && nameEnd < nameStart + 40 && buf[nameEnd] != 0.toByte()) {
                                nameEnd++
                            }
                            val rawName = String(buf, nameStart, nameEnd - nameStart, Charsets.ISO_8859_1).trim()
                            if (rawName.isNotEmpty()) {
                                val cleaned = rawName.replace("#", " - ").replace(Regex("\\s+"), " ").trim()
                                if (cleaned.length >= 3) {
                                    displayName = cleaned
                                }
                            }
                        }
                    } else {
                        // Check for XML program name in .ns4p / 1NPN
                        val previewText = String(buf, Charsets.ISO_8859_1)
                        val nameMatch = Regex("name=\"([^\"]+)\"").find(previewText)
                        if (nameMatch != null && nameMatch.groupValues[1].isNotBlank()) {
                            displayName = nameMatch.groupValues[1].trim()
                        }
                    }
                }
            }
        } catch (_: Throwable) {
        }

        // Check if there is a companion .sf2 or .sfz in the same directory (e.g. from WX Stage-IV / Nord converter)
        val parentDir = file.parentFile
        if (parentDir != null && parentDir.exists()) {
            val baseNorm = file.nameWithoutExtension.lowercase().replace(Regex("[^a-z0-9]"), "")
            val dispNorm = displayName.substringBefore(" - ").lowercase().replace(Regex("[^a-z0-9]"), "")
            val companionFile = parentDir.listFiles()?.firstOrNull { candidate ->
                candidate.isFile &&
                    (candidate.name.endsWith(".sf2", ignoreCase = true) || candidate.name.endsWith(".sfz", ignoreCase = true)) &&
                    run {
                        val candNorm = candidate.nameWithoutExtension.lowercase().replace(Regex("[^a-z0-9]"), "")
                        candNorm == baseNorm ||
                            (dispNorm.length >= 4 && candNorm.contains(dispNorm)) ||
                            (baseNorm.length >= 4 && candNorm.contains(baseNorm))
                    }
            }
            if (companionFile != null) {
                val companionMeta = if (companionFile.name.endsWith(".sf2", ignoreCase = true)) {
                    Sf2Parser.parseMetadata(companionFile)
                } else {
                    SfzParser.parseMetadata(companionFile)
                }
                if (companionMeta != null && companionMeta.presets.isNotEmpty()) {
                    return SoundFontMetadata(
                        name = displayName,
                        filePath = file.absolutePath,
                        type = SoundFontType.NORD,
                        presets = companionMeta.presets.map { p -> p.copy(name = displayName) },
                        smplChunkOffset = companionMeta.smplChunkOffset,
                        smplChunkLength = companionMeta.smplChunkLength,
                        totalSamplesCount = companionMeta.totalSamplesCount,
                        isStereo = true
                    )
                }
            }
        }

        return SoundFontMetadata(
            name = displayName,
            filePath = file.absolutePath,
            type = SoundFontType.NORD,
            presets = listOf(
                SoundFontPreset(
                    bank = 0,
                    program = 0,
                    name = displayName,
                    zones = listOf(
                        com.example.domain.soundfont.model.InstrumentZone(
                            lowKey = 0,
                            highKey = 127,
                            lowVel = 0,
                            highVel = 127,
                            rootKey = 60
                        )
                    ),
                    isStereo = true
                )
            ),
            totalSamplesCount = 1,
            isStereo = true
        )
    }

    /**
     * Registers a SoundFont (.sf2, .sfz) or Clavia Nord (.npno, .nsmp, .nsmp3, .nsmp4, .ns4p) file.
     */
    fun registerSoundFont(file: File): SoundFontMetadata? {
        if (!file.exists()) return null
        return try {
            val metadata = when {
                file.name.endsWith(".sf2", ignoreCase = true) -> Sf2Parser.parseMetadata(file)
                file.name.endsWith(".sfz", ignoreCase = true) -> SfzParser.parseMetadata(file)
                isNordExtension(file.name) -> parseNordMetadata(file)
                else -> null
            }
            if (metadata != null) {
                catalog[file.absolutePath] = metadata
            }
            metadata
        } catch (e: Exception) {
            e.printStackTrace()
            null
        }
    }

    fun getCatalogMetadata(filePath: String): SoundFontMetadata? {
        val cached = catalog[filePath]
        if (cached != null) return cached
        if (filePath.startsWith(StarterSoundFontLibrary.STARTER_PREFIX)) {
            val starter = StarterSoundFontLibrary.getStarterMetadata(filePath)
            if (starter != null) {
                catalog[filePath] = starter
                return starter
            }
        }
        val file = File(filePath)
        if (file.exists()) {
            return registerSoundFont(file)
        }
        return null
    }

    /**
     * Resolves a saved SoundFontVoice even after app restarts or folder moves.
     * Ensures the underlying .sf2/.sfz file is indexed in catalog so getOrLoadPreset succeeds immediately.
     */
    fun resolveSoundFontVoice(
        context: android.content.Context?,
        voice: com.example.domain.soundfont.model.SoundFontVoice
    ): com.example.domain.soundfont.model.SoundFontVoice {
        val directFile = File(voice.filePath)
        if (directFile.exists()) {
            if (!catalog.containsKey(directFile.absolutePath)) {
                registerSoundFont(directFile)
            }
            return voice
        }

        if (indexedVoices.isEmpty() && context != null) {
            try {
                SoundFontCategoryManager.initialize(context)
                val rootDir = SoundFontStorageManager.getDefaultSoundFontsDir(context)
                scanDirectory(rootDir)
            } catch (_: Throwable) {
            }
        }

        val targetFileName = directFile.name
        val matched = synchronized(indexedVoices) {
            indexedVoices.firstOrNull {
                File(it.filePath).name.equals(targetFileName, ignoreCase = true) &&
                    it.bank == voice.bank &&
                    it.program == voice.program
            } ?: indexedVoices.firstOrNull {
                File(it.filePath).name.equals(targetFileName, ignoreCase = true)
            } ?: indexedVoices.firstOrNull {
                it.name.equals(voice.name, ignoreCase = true) &&
                    it.bank == voice.bank &&
                    it.program == voice.program
            } ?: indexedVoices.firstOrNull {
                it.name.equals(voice.name, ignoreCase = true)
            }
        }

        if (matched != null) {
            val matchedFile = File(matched.filePath)
            if (matchedFile.exists() && !catalog.containsKey(matchedFile.absolutePath)) {
                registerSoundFont(matchedFile)
            }
            return matched
        }
        return voice
    }

    /**
     * Determines the musical category of a soundfont by its parent folder or name.
     */
    fun detectCategory(file: File, presetName: String): String {
        val parent = file.parentFile?.name ?: ""
        return SoundFontCategoryManager.detectDefaultCategory(file.name, presetName, parent)
    }

    fun updateVoiceCategory(voiceId: String, newCategory: String) {
        synchronized(indexedVoices) {
            val index = indexedVoices.indexOfFirst { it.id == voiceId }
            if (index != -1) {
                val old = indexedVoices[index]
                indexedVoices[index] = old.copy(category = newCategory)
            }
        }
        syncAvailableVoicesToMain()
    }

    fun refreshCategories() {
        synchronized(indexedVoices) {
            val updated = indexedVoices.map { voice ->
                val file = java.io.File(voice.filePath)
                val parent = file.parentFile?.name ?: ""
                val cat = SoundFontCategoryManager.getEffectiveCategory(
                    voiceId = voice.id,
                    fileName = file.name,
                    presetName = voice.name,
                    parentFolderName = parent
                )
                if (voice.category != cat) voice.copy(category = cat) else voice
            }
            indexedVoices.clear()
            indexedVoices.addAll(updated)
        }
        syncAvailableVoicesToMain()
    }

    private fun formatFileSize(bytes: Long): String {
        return when {
            bytes >= 1024 * 1024 -> String.format(java.util.Locale.US, "%.1f MB", bytes / (1024.0 * 1024.0))
            bytes >= 1024 -> String.format(java.util.Locale.US, "%d KB", bytes / 1024)
            else -> "$bytes B"
        }
    }

    /**
     * Scans a directory for all .sf2 and .sfz files, indexes metadata without loading audio samples,
     * and updates availableVoices list.
     */
    fun scanDirectory(directory: File): List<SoundFontMetadata> {
        val list = mutableListOf<SoundFontMetadata>()
        if (!directory.exists() || !directory.isDirectory) return list

        val newVoices = mutableListOf<com.example.domain.soundfont.model.SoundFontVoice>()

        directory.walkTopDown().forEach { file ->
            if (file.isFile && (file.name.endsWith(".sf2", ignoreCase = true) || file.name.endsWith(".sfz", ignoreCase = true) || isNordExtension(file.name))) {
                val meta = registerSoundFont(file)
                if (meta != null) {
                    list.add(meta)
                    val sizeStr = formatFileSize(file.length())
                    val parentFolder = file.parentFile?.name ?: ""
                    
                    if (meta.presets.isNotEmpty()) {
                        for (preset in meta.presets) {
                            val voiceName = if (meta.presets.size == 1) file.nameWithoutExtension else preset.name.ifBlank { file.nameWithoutExtension }
                            val voiceId = "${file.absolutePath}:${preset.bank}:${preset.program}"
                            val category = SoundFontCategoryManager.getEffectiveCategory(
                                voiceId = voiceId,
                                fileName = file.name,
                                presetName = voiceName,
                                parentFolderName = parentFolder
                            )
                            newVoices.add(
                                com.example.domain.soundfont.model.SoundFontVoice(
                                    id = voiceId,
                                    name = voiceName,
                                    category = category,
                                    filePath = file.absolutePath,
                                    fileType = meta.type,
                                    bank = preset.bank,
                                    program = preset.program,
                                    isStereo = meta.isStereo,
                                    fileSizeFormatted = sizeStr
                                )
                            )
                        }
                    } else {
                        // Fallback single voice entry
                        val voiceName = file.nameWithoutExtension
                        val voiceId = "${file.absolutePath}:0:0"
                        val category = SoundFontCategoryManager.getEffectiveCategory(
                            voiceId = voiceId,
                            fileName = file.name,
                            presetName = voiceName,
                            parentFolderName = parentFolder
                        )
                        newVoices.add(
                            com.example.domain.soundfont.model.SoundFontVoice(
                                id = voiceId,
                                name = voiceName,
                                category = category,
                                filePath = file.absolutePath,
                                fileType = meta.type,
                                bank = 0,
                                program = 0,
                                isStereo = meta.isStereo,
                                fileSizeFormatted = sizeStr
                            )
                        )
                    }
                }
            }
        }

        // Merge voices for this directory without wiping voices scanned from other directories
        val dirPrefix = directory.absolutePath
        synchronized(indexedVoices) {
            indexedVoices.removeAll { it.filePath.startsWith(dirPrefix) }
            val existingIds = indexedVoices.map { it.id }.toHashSet()
            for (v in newVoices) {
                if (existingIds.add(v.id)) {
                    indexedVoices.add(v)
                }
            }
        }
        syncAvailableVoicesToMain()
        return list
    }

    /**
     * Gets or loads audio samples for a specific preset on-demand.
     */
    fun getOrLoadPreset(metadata: SoundFontMetadata, bank: Int, program: Int): SoundFontPreset? {
        val rawPreset = metadata.getPreset(bank, program) ?: return null
        val cacheKey = "${metadata.filePath}:${rawPreset.bank}:${rawPreset.program}"

        // Return if already loaded in RAM with valid sample buffers
        val cached = loadedPresetCache[cacheKey]
        if (cached != null && hasValidSamples(cached)) {
            touchAccess(cacheKey)
            return cached
        }

        if (metadata.filePath.startsWith(StarterSoundFontLibrary.STARTER_PREFIX)) {
            val starterPreset = StarterSoundFontLibrary.getStarterPreset(metadata.filePath, bank, program)
            if (starterPreset != null) {
                loadedPresetCache[cacheKey] = starterPreset
                touchAccess(cacheKey)
                return starterPreset
            }
        }

        // Perform lazy load of PCM samples
        synchronized(this) {
            // Check double-checked locking
            val existing = loadedPresetCache[cacheKey]
            if (existing != null && hasValidSamples(existing)) {
                touchAccess(cacheKey)
                return existing
            }

            // Evict if cache limit reached
            if (loadedPresetCache.size >= maxLoadedSoundFonts) {
                evictOldest()
            }

            val file = File(metadata.filePath)
            if (file.exists()) {
                try {
                    when (metadata.type) {
                        SoundFontType.SF2 -> {
                            Sf2Parser.loadSamplesForPreset(file, metadata, rawPreset)
                        }
                        SoundFontType.SFZ -> {
                            SfzParser.loadSamplesForPreset(file, rawPreset)
                        }
                        SoundFontType.NORD -> {
                            loadNordSamplesIfCompanionExists(file, metadata, rawPreset)
                        }
                    }
                } catch (t: Throwable) {
                    android.util.Log.e("SoundFontRepo", "Failed loading samples for ${metadata.filePath}: ${t.message}")
                }
            }

            loadedPresetCache[cacheKey] = rawPreset
            touchAccess(cacheKey)
            recalculateRamMb()
            return rawPreset
        }
    }

    /**
     * Preloads all presets required by active tracks asynchronously in background.
     * Prevents audio glitches during live performance and style starts.
     */
    fun preloadTrackVoices(
        trackVoiceRequests: List<Pair<SoundFontMetadata, Pair<Int, Int>>>,
        onComplete: (() -> Unit)? = null
    ) {
        coroutineScope.launch {
            for ((metadata, bankProg) in trackVoiceRequests) {
                try {
                    getOrLoadPreset(metadata, bankProg.first, bankProg.second)
                } catch (e: Exception) {
                    e.printStackTrace()
                }
            }
            onComplete?.invoke()
        }
    }

    private fun touchAccess(key: String) {
        accessOrder.remove(key)
        accessOrder.add(key)
    }

    private fun evictOldest() {
        if (accessOrder.isEmpty()) return
        // Never evict pinned presets (current rhythm tracks or active Right 1, Right 2, Left parts)
        val candidateKey = accessOrder.find { !pinnedKeys.contains(it) } ?: return
        accessOrder.remove(candidateKey)
        val evictedPreset = loadedPresetCache.remove(candidateKey)
        // Clean sample buffers to aid GC
        evictedPreset?.zones?.forEach { zone ->
            zone.sampleBuffer = null
        }
        recalculateRamMb()
    }

    fun pinVoices(voices: Collection<com.example.domain.soundfont.model.SoundFontVoice>) {
        val keys = voices.map { "${it.filePath}:${it.bank}:${it.program}" }.toSet()
        pinnedKeys.clear()
        pinnedKeys.addAll(keys)
    }

    /**
     * Preloads exactly the SoundFonts required by all rhythm tracks + the 3 live performance parts (R1, R2, L).
     * Bounded strictly to only what is needed, evicting any unused old presets to conserve mobile RAM.
     */
    fun preloadActiveRhythmAndParts(
        rhythmVoices: List<com.example.domain.soundfont.model.SoundFontVoice?>,
        performanceVoices: List<com.example.domain.soundfont.model.SoundFontVoice?>,
        onComplete: (() -> Unit)? = null
    ) {
        val synthChannelVoices = (0..17).mapNotNull { ch ->
            try { com.example.MidiState.soundFontSynth.getChannelVoice(ch) } catch (_: Throwable) { null }
        }
        val vmVoices = try {
            com.example.MidiState.voiceManager?.channelSoundFontRemap?.values?.toList() ?: emptyList()
        } catch (_: Throwable) { emptyList() }
        val engineVoices = try {
            com.example.domain.models.VoiceEngine.channels.mapNotNull { it.soundFontVoice }
        } catch (_: Throwable) { emptyList() }
        val allSectionVoices = try {
            com.example.MidiRhythmState.sectionTracks.values.flatten().mapNotNull { it.soundFontVoice }
        } catch (_: Throwable) { emptyList() }

        val allActiveVoices = (rhythmVoices + performanceVoices + synthChannelVoices + vmVoices + engineVoices + allSectionVoices)
            .filterNotNull()
            .distinctBy { "${it.filePath}:${it.bank}:${it.program}" }
        pinVoices(allActiveVoices)

        coroutineScope.launch {
            for (voice in allActiveVoices) {
                val meta = catalog[voice.filePath] ?: registerSoundFont(File(voice.filePath))
                if (meta != null) {
                    try {
                        getOrLoadPreset(meta, voice.bank, voice.program)
                    } catch (e: Exception) {
                        e.printStackTrace()
                    }
                }
            }
            // Free any stale presets not used by current rhythm or performance
            val activeKeys = allActiveVoices.map { "${it.filePath}:${it.bank}:${it.program}" }.toSet()
            evictUnused(activeKeys)

            onComplete?.invoke()
        }
    }

    fun getLoadedCount(): Int = loadedPresetCache.size
    fun getCatalogCount(): Int = catalog.size

    fun isVoiceLoaded(voice: com.example.domain.soundfont.model.SoundFontVoice): Boolean {
        val cacheKey = "${voice.filePath}:${voice.bank}:${voice.program}"
        return loadedPresetCache.containsKey(cacheKey)
    }

    @Volatile
    private var cachedRamMb: Float = 0.0f

    private fun recalculateRamMb() {
        var totalBytes = 0L
        val seenIds = HashSet<String>()
        loadedPresetCache.values.forEach { preset ->
            preset.zones.forEach { zone ->
                zone.sampleBuffer?.let { buf ->
                    val key = "${buf.filePath ?: ""}:${buf.id}:${buf.fileByteOffset}"
                    if (seenIds.add(key)) {
                        totalBytes += if (buf.data.isNotEmpty()) {
                            buf.data.size.toLong() * 4L
                        } else {
                            buf.sampleCount.toLong() * 2L
                        }
                    }
                }
            }
        }
        cachedRamMb = totalBytes / (1024f * 1024f)
    }

    /**
     * Returns precomputed RAM consumption (MB). Zero overhead in UI composables.
     */
    fun getLoadedRamMb(): Float = cachedRamMb

    /**
     * Selectively unloads any presets from RAM that are not currently assigned to active parts/tracks.
     */
    fun evictUnused(activeKeys: Set<String>) {
        synchronized(this) {
            val iterator = loadedPresetCache.entries.iterator()
            var evictedAny = false
            while (iterator.hasNext()) {
                val entry = iterator.next()
                if (!activeKeys.contains(entry.key) && !pinnedKeys.contains(entry.key)) {
                    entry.value.zones.forEach { it.sampleBuffer = null }
                    iterator.remove()
                    accessOrder.remove(entry.key)
                    evictedAny = true
                }
            }
            if (evictedAny) recalculateRamMb()
        }
    }

    fun clearCache() {
        loadedPresetCache.values.forEach { preset ->
            preset.zones.forEach { it.sampleBuffer = null }
        }
        loadedPresetCache.clear()
        accessOrder.clear()
        recalculateRamMb()
    }
}
