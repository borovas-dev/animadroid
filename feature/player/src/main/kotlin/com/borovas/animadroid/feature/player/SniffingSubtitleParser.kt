@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)

package com.borovas.animadroid.feature.player

import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.extractor.text.CuesWithTiming
import androidx.media3.extractor.text.DefaultSubtitleParserFactory
import androidx.media3.extractor.text.SubtitleParser
import java.util.function.Consumer

/** Tells the real text subtitle format from the first bytes of a file. */
internal object SubtitleSniffer {
    private const val HEAD_BYTES = 256
    private val SRT_START = Regex("""^(\d+\s*\r?\n\s*)?\d{1,2}:\d{2}:\d{2},\d{1,3}\s*-->""")

    /** MIME type of [data], or null when the content is not recognised (then the declared type should be used). */
    fun mimeType(data: ByteArray, offset: Int = 0, length: Int = data.size - offset): String? {
        val head = String(data, offset, minOf(length, HEAD_BYTES), Charsets.UTF_8).removePrefix("\uFEFF").trimStart()
        return when {
            head.startsWith("WEBVTT") -> MimeTypes.TEXT_VTT
            head.startsWith("[Script Info]", ignoreCase = true) -> MimeTypes.TEXT_SSA
            SRT_START.containsMatchIn(head) -> MimeTypes.APPLICATION_SUBRIP
            else -> null
        }
    }
}

/**
 * Parses side-loaded VTT/SRT/ASS by content instead of by declared type: Miruro announces `format:"vtt"` for files that
 * are really ASS, and Media3 disables the whole track when the declared parser rejects the file.
 */
internal class SniffingSubtitleParserFactory(
    private val delegate: SubtitleParser.Factory = DefaultSubtitleParserFactory(),
) : SubtitleParser.Factory {
    override fun supportsFormat(format: Format) = delegate.supportsFormat(format)
    override fun getCueReplacementBehavior(format: Format) = delegate.getCueReplacementBehavior(format)
    override fun create(format: Format): SubtitleParser {
        // ASS inside a container carries its header in initializationData, so its samples must not be second-guessed.
        val sniffable = format.sampleMimeType in SNIFFABLE && format.initializationData.isEmpty()
        return if (sniffable) Parser(format) else delegate.create(format)
    }

    private inner class Parser(private val declared: Format) : SubtitleParser {
        private var current: SubtitleParser = delegate.create(declared)
        private var currentType = declared.sampleMimeType

        override fun parse(
            data: ByteArray, offset: Int, length: Int,
            outputOptions: SubtitleParser.OutputOptions, output: Consumer<CuesWithTiming>,
        ) {
            val type = SubtitleSniffer.mimeType(data, offset, length) ?: declared.sampleMimeType
            if (type != currentType) {
                current = delegate.create(declared.buildUpon().setSampleMimeType(type).build())
                currentType = type
            }
            current.parse(data, offset, length, outputOptions, output)
        }

        override fun reset() = current.reset()
        override fun getCueReplacementBehavior() = delegate.getCueReplacementBehavior(declared)
    }

    private companion object {
        val SNIFFABLE = setOf(MimeTypes.TEXT_VTT, MimeTypes.TEXT_SSA, MimeTypes.APPLICATION_SUBRIP)
    }
}
