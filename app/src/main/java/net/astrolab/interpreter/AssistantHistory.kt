package net.astrolab.interpreter

internal const val RECENT_CHAT_SIZE = 12

private class HistoryQuery(query: String) {
    private val phrase = query.trim().take(100).lowercase()
    val recent = phrase.isEmpty()
    private val terms = phrase.split(Regex("[\\s\\p{P}]+")).filter { it.length >= 2 }.distinct()
    private val pairs = terms.flatMap { it.windowed(2) }.filter { pair ->
        pair.all { it.code in 0x3400..0x9fff }
    }.distinct()

    fun score(text: String): Int {
        if (recent || text.isBlank()) return 0
        val value = text.lowercase()
        if (phrase in value) return 1000
        return 10 * terms.count { it in value } + pairs.count { it in value }
    }

    fun clip(text: String, limit: Int): String {
        if (text.length <= limit) return text
        val match = sequenceOf(phrase).plus(terms).plus(pairs)
            .map { text.indexOf(it, ignoreCase = true) }.firstOrNull { it >= 0 } ?: 0
        val start = (match - limit / 3).coerceIn(0, text.length - limit)
        return text.substring(start, start + limit)
    }
}

// Only search messages outside the normal prompt. Offset counts matching messages, newest first.
internal fun olderChat(chat: List<AssistantMessage>, query: String, offset: Int): List<AssistantMessage> {
    val q = HistoryQuery(query)
    val older = chat.dropLast(RECENT_CHAT_SIZE)
    val indices = older.indices.reversed().map { it to q.score(older[it].text) }
        .filter { q.recent || it.second > 0 }.sortedByDescending { it.second }
        .drop(offset.coerceAtLeast(0)).take(6).map { it.first }.sorted()
    return indices.map { older[it].copy(text = q.clip(older[it].text, 1000)) }
}

internal data class ConversationHit(val session: Session, val summary: String, val excerpt: String, val before: Int?)

internal fun searchConversations(
    sessions: List<Session>, query: String, taskId: Long = 0, sessionId: Long = 0,
    before: Int = Int.MAX_VALUE, offset: Int = 0, check: () -> Unit = {}
): List<ConversationHit> {
    val q = HistoryQuery(query)
    val candidates = sessions.asSequence().filter {
        (taskId == 0L || it.assistantTaskId == taskId) && (sessionId == 0L || it.time == sessionId)
    }
    // MainActivity keeps the archive newest first. Avoid scanning transcripts for recent requests.
    val ranked = if (q.recent) candidates.map { it to -1 } else candidates.mapNotNull { session ->
        check()
        var best = 0
        var index = -1
        for (i in session.items.indices.reversed()) {
            if (i % 64 == 0) check()
            val line = session.items[i]
            val score = maxOf(q.score(line.raw), if (line.corrected == line.raw) 0 else q.score(line.corrected), q.score(line.translated))
            if (score > best) { best = score; index = i }
            if (best == 1000) break
        }
        val score = maxOf(best, q.score(session.title), q.score(session.summary))
        if (score > 0) Triple(session, index, score) else null
    }.sortedByDescending { it.third }.map { it.first to it.second }

    return ranked.drop(offset.coerceAtLeast(0)).take(4).map { (session, match) ->
        check()
        val items = session.items
        val end = if (match >= 0) minOf(items.size, match + 4)
            else before.coerceIn(0, items.size)
        val start = (end - 8).coerceAtLeast(0)
        val excerpt = (start until end).joinToString("\n") { i ->
            val line = items[i]
            val source = line.corrected.ifBlank { line.raw }
            val raw = if (line.raw != source && q.score(line.raw) > q.score(source)) line.raw else source
            "${i + 1}. ${q.clip(raw, 180)} / ${q.clip(line.translated, 180)}"
        }
        ConversationHit(session, q.clip(session.summary, 1000), excerpt, start.takeIf { it > 0 })
    }.toList()
}
