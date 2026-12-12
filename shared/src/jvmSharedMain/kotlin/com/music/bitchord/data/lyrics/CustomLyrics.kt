package com.music.bitchord.data.lyrics

/**
 * User-supplied lyrics for one recording. Import accepts Enhanced LRC (word
 * stamps), ordinary LRC (line stamps), and plain text. The existing parsers
 * keep the same timing and vocal behavior as the built-in providers.
 */
object CustomLyrics {
    const val MAX_BYTES = 512 * 1024

    enum class Format { WORD_SYNCED, LINE_SYNCED, PLAIN }

    data class Parsed(
        val lines: List<LyricLine>,
        val format: Format,
    )

    fun parse(raw: String): Parsed? {
        val text = raw.removePrefix("\uFEFF").trim()
        if (text.isEmpty() || text.toByteArray(Charsets.UTF_8).size > MAX_BYTES) return null

        val enhanced = EnhancedLrc.parse(text)
        if (enhanced.any { it.text.isNotBlank() }) {
            return Parsed(enhanced.withBackgroundVocals(), Format.WORD_SYNCED)
        }

        val synced = LrcLib.parseLrc(text)
        if (synced.any { it.text.isNotBlank() }) {
            return Parsed(synced.withBackgroundVocals(), Format.LINE_SYNCED)
        }

        val plain = text.lineSequence()
            .map { it.trim() }
            .filter { it.isNotEmpty() && !METADATA.matches(it) }
            .map { LyricLine(0L, it) }
            .toList()
        if (plain.isEmpty()) return null
        return Parsed(plain.withBackgroundVocals(), Format.PLAIN)
    }

    private val METADATA = Regex("""\[[A-Za-z#]+:[^\]]*]""")
}
