package net.astrolab.interpreter
import org.junit.Assert.*
import org.junit.Test
class AssistantTextTest {
    @Test fun headingsListsCodeAndParagraph(){
        val blocks=replyBlocks("# 标题\n\n正文\n\n- 内容\n1. 事项\n```ru\n**原样**\n```")
        assertEquals(listOf(ReplyBlockKind.HEADING,ReplyBlockKind.PARAGRAPH,ReplyBlockKind.BULLET,ReplyBlockKind.NUMBERED,ReplyBlockKind.CODE),blocks.map{it.kind})
        assertEquals("**原样**",blocks.last().text)
        assertEquals("ru",blocks.last().detail)
    }
    @Test fun inlineFormattingPreservesText(){
        val spans=replySpans("普通 **加粗** 和 `code` *斜体*")
        assertEquals("普通 加粗 和 code 斜体",spans.joinToString(""){it.text})
        assertTrue(spans.any{it.bold&&it.text=="加粗"})
        assertTrue(spans.any{it.code&&it.text=="code"})
        assertTrue(spans.any{it.italic&&it.text=="斜体"})
    }
    @Test fun unmatchedMarkersAndHtmlStayLiteral(){
        assertEquals("未闭合 **文本 <script>",replySpans("未闭合 **文本 <script>").joinToString(""){it.text})
    }
    @Test fun incompleteFenceKeepsCode(){
        assertEquals("пример",replyBlocks("```\nпример").single().text)
    }
}
