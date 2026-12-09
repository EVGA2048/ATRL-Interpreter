package net.astrolab.interpreter
import org.junit.Assert.*
import org.junit.Test
class AssistantMemoryTest {
    private val a=AssistantMemory(1,"事项","宿舍桌子","等待管理部门许可","用户确认",10,1)
    private val b=AssistantMemory(2,"事项","银行卡","银行账户费用","用户确认",20,1)
    @Test fun chineseTopicMatches(){assertEquals(listOf(a),relevantMemory("宿舍桌子的申请",listOf(a,b)))}
    @Test fun blankQueryReturnsRecentSharedMemories(){assertEquals(listOf(b,a),relevantMemory("",listOf(a,b)));assertEquals(6,relevantMemory("",List(12){a.copy(id=it.toLong())}).size)}
    @Test fun unrelatedQueriesReturnNothing(){assertTrue(relevantMemory("天气预报",listOf(a,b)).isEmpty())}
    @Test fun resultsBounded(){assertEquals(6,relevantMemory("桌子",List(12){a.copy(id=it.toLong())}).size)}
    @Test fun preferMoreRecentEqualMatches(){assertEquals(2L,relevantMemory("桌子",listOf(a,a.copy(id=2,updated=20))).first().id)}
}
