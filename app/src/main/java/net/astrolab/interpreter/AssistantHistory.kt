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

internal const val RECENT_CHAT_CHAR_BUDGET=12000
internal fun assistantThreadTitle(text:String,fallback:String="新对话"):String =
    text.replace(Regex("[\\s\\p{Z}]+")," ").trim().take(48).ifBlank{fallback}

/** Keep the newest message, then fill a bounded contiguous context window.
 * Character budgeting is conservative and does not assume a tokenizer. */
internal fun recentAssistantChat(chat:List<AssistantMessage>):List<AssistantMessage>{
    var remaining=RECENT_CHAT_CHAR_BUDGET
    val result=mutableListOf<AssistantMessage>()
    for(message in chat.asReversed().take(RECENT_CHAT_SIZE)){
        val cost=message.text.length.coerceAtMost(4000)
        if(cost>remaining&&result.isNotEmpty())break
        result+=message;remaining-=cost
    }
    return result.asReversed()
}

// Input is newest first and already excludes the prompt window. Bound working memory.
internal fun olderChatFromNewest(rows:Sequence<AssistantMessage>,query:String,offset:Int,check:()->Unit={}):List<AssistantMessage>{
    val q=HistoryQuery(query)
    val skip=offset.coerceIn(0,1000)
    if(q.recent)return rows.drop(skip).take(6).map{check();it.copy(text=q.clip(it.text,1000))}.toList().reversed()
    data class Ranked(val index:Int,val score:Int,val message:AssistantMessage)
    val order=compareByDescending<Ranked>{it.score}.thenBy{it.index}
    val best=java.util.PriorityQueue(order.reversed())
    rows.forEachIndexed{index,message->
        if(index%64==0)check()
        val score=q.score(message.text)
        if(score>0){
            val hit=Ranked(index,score,message.copy(text=q.clip(message.text,1000)))
            if(best.size<skip+6)best.add(hit)
            else if(order.compare(hit,best.peek())<0){best.poll();best.add(hit)}
        }
    }
    return best.sortedWith(order).drop(skip).take(6).sortedByDescending{it.index}.map{it.message}
}
internal fun olderChat(chat: List<AssistantMessage>, query: String, offset: Int): List<AssistantMessage> =
    olderChatFromNewest(chat.dropLast(recentAssistantChat(chat).size).asReversed().asSequence(),query,offset)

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
