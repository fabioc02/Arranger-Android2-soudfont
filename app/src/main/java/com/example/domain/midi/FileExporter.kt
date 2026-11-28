package com.example.domain.midi

import android.content.Context
import android.content.Intent
import android.media.MediaScannerConnection
import android.net.Uri
import android.os.Environment
import androidx.core.content.FileProvider
import java.io.File
import java.io.FileOutputStream

data class StyleSaveResult(
    val success: Boolean,
    val primaryPath: String,
    val allSavedPaths: List<String>,
    val shareUri: Uri?,
    val errorMessage: String? = null
)

object FileExporter {

    private fun sanitizeFileName(name: String): String {
        val clean = name.trim().replace(Regex("[^a-zA-Z0-9._\\- ]"), "_")
        return if (clean.endsWith(".sty", ignoreCase = true)) clean else "$clean.sty"
    }

    /**
     * Saves the Yamaha .STY file into user-accessible storage on the phone:
     * 1. Music/YamahaStyles
     * 2. Download/YamahaStyles
     * 3. App External Files / YamahaStyles
     * Also triggers Android MediaScanner so files appear immediately in file managers and USB.
     */
    fun saveStyleFile(
        context: Context,
        styleData: ByteArray,
        fileName: String = "YamahaStyle.sty",
        openShareChooser: Boolean = false
    ): StyleSaveResult {
        val safeName = sanitizeFileName(fileName)
        val savedPaths = mutableListOf<String>()
        var shareUri: Uri? = null
        var primaryFile: File? = null

        try {
            // 1. Music public directory (ideal for music rhythms & keyboards)
            try {
                val musicDir = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_MUSIC)
                val yamahaMusicDir = File(musicDir, "YamahaStyles")
                if (!yamahaMusicDir.exists()) yamahaMusicDir.mkdirs()
                val musicFile = File(yamahaMusicDir, safeName)
                FileOutputStream(musicFile).use { it.write(styleData) }
                savedPaths.add(musicFile.absolutePath)
                primaryFile = musicFile
            } catch (t: Throwable) {
                t.printStackTrace()
            }

            // 2. Downloads public directory (always visible in standard Files app)
            try {
                val dlDir = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS)
                val yamahaDlDir = File(dlDir, "YamahaStyles")
                if (!yamahaDlDir.exists()) yamahaDlDir.mkdirs()
                val dlFile = File(yamahaDlDir, safeName)
                FileOutputStream(dlFile).use { it.write(styleData) }
                savedPaths.add(dlFile.absolutePath)
                if (primaryFile == null) primaryFile = dlFile
            } catch (t: Throwable) {
                t.printStackTrace()
            }

            // 3. App External Files (accessible via PC without root permissions) & Internal Style Browser
            try {
                val extDir = context.getExternalFilesDir("YamahaStyles")
                if (extDir != null) {
                    if (!extDir.exists()) extDir.mkdirs()
                    val extFile = File(extDir, safeName)
                    FileOutputStream(extFile).use { it.write(styleData) }
                    savedPaths.add(extFile.absolutePath)
                    if (primaryFile == null) primaryFile = extFile
                }
                com.example.domain.songbook.OmbSongbookManager.saveImportedStyToBrowser(context, safeName, styleData)
            } catch (t: Throwable) {
                t.printStackTrace()
            }

            // 4. Cache file for FileProvider sharing
            val cacheFile = File(context.cacheDir, safeName)
            FileOutputStream(cacheFile).use { it.write(styleData) }

            // Create share URI
            shareUri = try {
                FileProvider.getUriForFile(context, "${context.packageName}.provider", primaryFile ?: cacheFile)
            } catch (_: Throwable) {
                FileProvider.getUriForFile(context, "${context.packageName}.provider", cacheFile)
            }

            // Force Android MediaScanner to index all newly written .sty files
            if (savedPaths.isNotEmpty()) {
                MediaScannerConnection.scanFile(
                    context,
                    savedPaths.toTypedArray(),
                    arrayOf("application/octet-stream", "audio/midi")
                ) { _, _ -> }
            }

            if (openShareChooser && shareUri != null) {
                val intent = Intent(Intent.ACTION_SEND).apply {
                    type = "application/octet-stream"
                    putExtra(Intent.EXTRA_STREAM, shareUri)
                    putExtra(Intent.EXTRA_SUBJECT, safeName)
                    addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
                }
                val chooser = Intent.createChooser(intent, "Compartilhar Ritmo .STY ($safeName)").apply {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
                context.startActivity(chooser)
            }

            return StyleSaveResult(
                success = true,
                primaryPath = primaryFile?.absolutePath ?: cacheFile.absolutePath,
                allSavedPaths = savedPaths,
                shareUri = shareUri
            )
        } catch (e: Exception) {
            e.printStackTrace()
            return StyleSaveResult(
                success = false,
                primaryPath = "",
                allSavedPaths = emptyList(),
                shareUri = null,
                errorMessage = e.message
            )
        }
    }

    /**
     * Directly share an existing style file or URI
     */
    fun shareStyle(context: Context, uri: Uri, fileName: String) {
        try {
            val intent = Intent(Intent.ACTION_SEND).apply {
                type = "application/octet-stream"
                putExtra(Intent.EXTRA_STREAM, uri)
                putExtra(Intent.EXTRA_SUBJECT, fileName)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            val chooser = Intent.createChooser(intent, "Enviar Ritmo Yamaha ($fileName)").apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            context.startActivity(chooser)
        } catch (e: Exception) {
            e.printStackTrace()
        }
    }
}
