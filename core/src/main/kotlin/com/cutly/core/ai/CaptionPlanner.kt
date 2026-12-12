package com.cutly.core.ai

/**
 * Caption planning: turns speech segments (offline VAD) or word timings
 * (online transcription) into caption blocks sized for readability.
 */
object CaptionPlanner {

    data class Block(val startMs: Long, val endMs: Long, val text: String)

    data class Word(val startMs: Long, val endMs: Long, val text: String)

    private const val MAX_BLOCK_MS = 5_000L
    private const val MAX_CHARS = 42
    private const val MIN_BLOCK_MS = 600L

    /**
     * Offline plan: creates empty-timed blocks from speech segments. The user
     * (or an online transcription pass) fills in the text.
     */
    fun planFromSegments(segments: List<SilenceSegmenterLike>): List<Block> =
        segments.map { Block(it.startMs, it.endMs, "") }
            .filter { it.endMs - it.startMs >= MIN_BLOCK_MS }

    /** Bridge type so this file does not depend on the audio package layout. */
    data class SilenceSegmenterLike(val startMs: Long, val endMs: Long)

    /**
     * Online plan: distributes transcribed words into readable blocks using
     * word timings when available, or proportional distribution otherwise.
     */
    fun planFromWords(words: List<Word>, fallbackText: String = ""): List<Block> {
        if (words.isEmpty()) return emptyList()
        val blocks = ArrayList<Block>()
        var current = ArrayList<Word>()
        var currentChars = 0

        fun flush() {
            if (current.isEmpty()) return
            val start = current.first().startMs
            val end = current.last().endMs
            if (end - start >= MIN_BLOCK_MS || blocks.isEmpty()) {
                blocks.add(Block(start, end, current.joinToString(" ") { it.text }))
            }
            current = ArrayList()
            currentChars = 0
        }

        for (word in words) {
            val gapFromPrev = if (current.isEmpty()) 0L else word.startMs - current.last().endMs
            val wouldBeLong = current.isNotEmpty() &&
                (word.endMs - current.first().startMs > MAX_BLOCK_MS ||
                    currentChars + word.text.length + 1 > MAX_CHARS ||
                    gapFromPrev > 1_200)
            if (wouldBeLong) flush()
            current.add(word)
            currentChars += word.text.length + 1
            // Hard break on sentence-ending punctuation.
            val t = word.text
            if (t.endsWith('.') || t.endsWith('!') || t.endsWith('?') || t.endsWith(';')) {
                flush()
            }
        }
        flush()

        // Merge tiny trailing/leading blocks into neighbours when possible.
        val merged = ArrayList<Block>()
        for (block in blocks) {
            val prev = merged.lastOrNull()
            if (prev != null && (block.endMs - block.startMs < MIN_BLOCK_MS ||
                    prev.text.length + block.text.length + 1 <= MAX_CHARS &&
                    block.startMs - prev.endMs < 400)
            ) {
                merged[merged.size - 1] = prev.copy(
                    endMs = block.endMs,
                    text = (prev.text + " " + block.text).trim(),
                )
            } else {
                merged.add(block)
            }
        }
        return merged
    }

    /**
     * Splits raw transcribed text proportionally across [segments] when the
     * transcription service does not provide word timings.
     */
    fun planFromText(text: String, segments: List<Pair<Long, Long>>): List<Block> {
        val clean = text.trim()
        if (clean.isEmpty() || segments.isEmpty()) return emptyList()
        val sentences = splitSentences(clean)
        if (sentences.isEmpty()) return emptyList()

        val totalMs = segments.sumOf { (it.second - it.first).coerceAtLeast(1L) }
        val blocks = ArrayList<Block>()
        var charCursor = 0
        var segIndex = 0
        var segOffset = 0L
        var segStart = segments[0].first
        var remainingInSeg = (segments[0].second - segments[0].first).coerceAtLeast(1L)

        for ((i, sentence) in sentences.withIndex()) {
            val isLast = i == sentences.lastIndex
            val weight = sentence.length.toDouble()
            val totalChars = clean.length.toDouble()
            var wantMs = if (isLast) {
                // Give the last sentence everything that is left.
                segments.drop(segIndex).sumOf { (it.second - it.first).coerceAtLeast(1L) } - segOffset
            } else {
                Math.round(totalMs * weight / totalChars).coerceAtLeast(MIN_BLOCK_MS)
            }

            val blockStart = segStart + segOffset
            var blockEnd = blockStart
            var need = wantMs
            var si = segIndex
            var so = segOffset
            while (need > 0 && si < segments.size) {
                val avail = (segments[si].second - segments[si].first) - so
                if (avail <= 0) { si++; so = 0; continue }
                val take = minOf(need, avail)
                need -= take
                so += take
                blockEnd += take
                if (so >= segments[si].second - segments[si].first) { si++; so = 0 }
            }
            blocks.add(Block(blockStart, blockEnd, sentence))
            segIndex = si
            segOffset = so
            if (segIndex < segments.size) segStart = segments[segIndex].first
            charCursor += sentence.length
        }
        return blocks.filter { it.endMs > it.startMs }
    }

    fun splitSentences(text: String): List<String> {
        val result = ArrayList<String>()
        val sb = StringBuilder()
        for (c in text) {
            sb.append(c)
            if (c == '.' || c == '!' || c == '?' || c == '\n') {
                val s = sb.toString().trim()
                if (s.isNotEmpty()) result.add(s)
                sb.setLength(0)
            }
        }
        val rest = sb.toString().trim()
        if (rest.isNotEmpty()) result.add(rest)
        return result.filter { it.isNotBlank() }
    }
}
