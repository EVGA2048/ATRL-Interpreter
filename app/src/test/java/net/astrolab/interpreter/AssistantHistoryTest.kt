package net.astrolab.interpreter

import org.junit.Assert.*
import org.junit.Test

class AssistantHistoryTest {
    private fun session(id: Long, text: String, task: Long = 0) =
        Session("会话 $id", listOf(Segment(text)), time = id, assistantTaskId = task)

    @Test fun recentPagesKeepArchiveOrderAndIncludeContent() {
        val archive = (9L downTo 1).map { session(it, "内容$it") }
        val recent = searchConversations(archive, " ")
        assertEquals(listOf(9L,8L,7L,6L), recent.map { it.session.time })
        assertTrue(recent.first().excerpt.contains("内容9"))
        assertEquals(5L, searchConversations(archive, "", offset = 4).first().session.time)
    }

    @Test fun searchesPastFirstHundredAndRanksExactAbovePartial() {
        val archive = List(101) { session(200L-it,"宿舍") } + session(1,"宿舍桌子")
        assertEquals(1L, searchConversations(archive, "宿舍桌子").first().session.time)
        assertEquals(1L, searchConversations(archive, "上次宿舍桌子的事").first().session.time)
        assertTrue(searchConversations(archive, "银行").isEmpty())
    }

    @Test fun searchesAllVisibleLanguagesAndRawText() {
        val archive = listOf(Session("会话", listOf(Segment("原文","校正","Банк открыт"))))
        for (query in listOf("原文","校正","банк","открыт БАНК"))
            assertTrue(searchConversations(archive, query).single().excerpt.contains(query.substringBefore(' '), true))
    }

    @Test fun metadataMatchFallsBackToActualLines() {
        val archive = listOf(session(1,"周五见").copy(title="见面", summary="安排时间"))
        for (query in listOf("见面","安排"))
            assertTrue(searchConversations(archive, query).single().excerpt.contains("周五见"))
    }

    @Test fun summaryKeepsTheMatchingPassage() {
        val archive = listOf(session(1,"周五见").copy(summary="内容".repeat(1200)+"宿舍桌子"))
        val hit = searchConversations(archive,"宿舍桌子").single()
        assertTrue(hit.summary.contains("宿舍桌子"))
        assertEquals(1000,hit.summary.length)
    }

    @Test fun filtersNeverBroadenTopicResults() {
        val archive = listOf(session(3,"天气",2),session(2,"天气",1),session(1,"学校",1))
        assertEquals(2L,searchConversations(archive,"天气",taskId=1).single().session.time)
        assertTrue(searchConversations(archive,"天气",sessionId=1).isEmpty())
        assertTrue(searchConversations(archive,"",taskId=99).isEmpty())
        assertEquals(2,searchConversations(archive,"",taskId=1).size)
    }

    @Test fun pagesDoNotOverlapOrSkipLines() {
        val archive = listOf(Session("长会话",(1..17).map { Segment("line $it") },time=22))
        val last = searchConversations(archive,"").single()
        val middle = searchConversations(archive,"",sessionId=22,before=last.before!!).single()
        val first = searchConversations(archive,"",sessionId=22,before=middle.before!!).single()
        assertNull(first.before)
        val lines = listOf(first,middle,last).flatMap { it.excerpt.lines() }
        assertEquals((1..17).toList(),lines.map { it.substringBefore('.').toInt() })
        assertTrue(searchConversations(archive,"line 5").single().excerpt.contains("line 5"))
    }

    @Test fun excerptKeepsLateMatchAndStaysBounded() {
        val text = "z".repeat(4000)
        val archive = listOf(Session("长文本",List(8){Segment(text+"needle",translated=text)}))
        val excerpt = searchConversations(archive,"needle").single().excerpt
        assertTrue(excerpt.contains("needle"))
        assertTrue(excerpt.length <= 3000)
    }

    @Test fun privateSearchExcludesPromptAndPreservesRoles() {
        val old = AssistantMessage(true,"上次申请宿舍桌子")
        val recent = List(RECENT_CHAT_SIZE){ AssistantMessage(false,"宿舍桌子") }
        assertTrue(olderChat(recent,"",0).isEmpty())
        assertEquals(listOf(old),olderChat(listOf(old)+recent,"宿舍的申请",0))
        assertTrue(olderChat(listOf(old)+recent,"无关",0).isEmpty())
    }

    @Test fun privateChatPagesAreChronologicalAndBounded() {
        val chat = List(100) { AssistantMessage(it%2==0, "message $it") }
        assertEquals(chat.subList(82,88),olderChat(chat,"",0))
        assertEquals(chat.subList(76,82),olderChat(chat,"",6))
        assertEquals(1000,olderChat(listOf(AssistantMessage(true,"a".repeat(4000)))+chat.takeLast(12),"",0).single().text.length)
    }
    @Test fun promptBudgetKeepsContiguousNewestMessages() {
        val chat = (0..8).map { AssistantMessage(it%2==0,"$it:"+"字".repeat(3998)) }
        val window = recentAssistantChat(chat)
        assertEquals(chat.takeLast(3),window)
        assertTrue(window.sumOf{it.text.length.coerceAtMost(4000)} <= RECENT_CHAT_CHAR_BUDGET)
        assertEquals(chat[5].text.take(1000),olderChat(chat,"",0).last().text)
    }
    @Test fun historyScanCanFindVeryOldRowsAndRetainsNewestTie() {
        val rows = (0..1500).map { AssistantMessage(it%2==0,"普通记录 $it") } +
            AssistantMessage(true,"久远的宿舍桌子")
        assertEquals("久远的宿舍桌子",olderChatFromNewest(rows.asSequence(),"宿舍桌子",0).single().text)
        val tied = (0..20).map{AssistantMessage(true,"桌子 $it")}
        assertEquals(tied.take(6).reversed(),olderChatFromNewest(tied.asSequence(),"桌子",0))
        assertEquals(tied.drop(6).take(6).reversed(),olderChatFromNewest(tied.asSequence(),"桌子",6))
    }
    @Test fun threadTitlesStayCompact() {
        assertEquals("你好 世界",assistantThreadTitle("  你好\n世界  "))
        assertEquals("历史对话",assistantThreadTitle(" ","历史对话"))
        assertEquals(48,assistantThreadTitle("字".repeat(100)).length)
    }
}
