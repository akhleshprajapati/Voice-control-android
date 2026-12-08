package com.voicecontrol.app.data

import android.content.Context
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.File
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class ModelStorageManager @Inject constructor(
    @ApplicationContext private val context: Context
) {
    val kwsDir: File
        get() = File(context.filesDir, "models/kws")

    val sttDir: File
        get() = File(context.filesDir, "models/stt")

    val keywordsFile: File
        get() = File(kwsDir, "keywords.txt")

    fun ensureModelsCopied() {
        copyAssetFolder("models/kws", kwsDir)
        copyAssetFolder("models/stt", sttDir)
    }

    /**
     * Converts the user's saved assistant name (e.g., "Hey Atlas") into
     * Sherpa-ONNX BPE tokens using kws/tokens.txt and writes keywords.txt.
     */
    fun writeCustomWakeWord(assistantName: String): File {
        ensureModelsCopied()

        val tokensFile = File(kwsDir, "tokens.txt")
        val validTokens = tokensFile.readLines()
            .mapNotNull { line ->
                val token = line.trim().substringBefore(" ")
                if (token.isNotEmpty() && !token.startsWith("<")) token else null
            }
            .toHashSet()

        val displayName = assistantName.trim().replace(Regex("\\s+"), " ")
        val words = displayName.uppercase()
            .filter { it.isLetter() || it == ' ' }
            .split(" ")
            .filter { it.isNotEmpty() }

        val encodedTokens = mutableListOf<String>()
        for (word in words) {
            val prefixed = "\u2581$word"
            var index = 0
            while (index < prefixed.length) {
                var matched: String? = null
                for (end in prefixed.length downTo index + 1) {
                    val candidate = prefixed.substring(index, end)
                    if (candidate in validTokens) {
                        matched = candidate
                        index = end
                        break
                    }
                }
                if (matched != null) {
                    encodedTokens.add(matched)
                } else {
                    index++
                }
            }
        }

        val line = if (encodedTokens.isNotEmpty()) {
            "${encodedTokens.joinToString(" ")} @$displayName\n"
        } else {
            "\u2581H EY \u2581AT L AS @Hey Atlas\n"
        }

        keywordsFile.writeText(line)
        return keywordsFile
    }

    private fun copyAssetFolder(assetPath: String, destDir: File) {
        if (!destDir.exists()) destDir.mkdirs()
        val files = context.assets.list(assetPath) ?: return
        for (name in files) {
            val destFile = File(destDir, name)
            if (destFile.exists() && destFile.length() > 0L) continue
            context.assets.open("$assetPath/$name").use { input ->
                destFile.outputStream().use { output ->
                    input.copyTo(output)
                }
            }
        }
    }
}
