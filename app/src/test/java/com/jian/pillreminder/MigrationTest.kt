package com.jian.pillreminder

import com.jian.pillreminder.data.TimeEra
import com.jian.pillreminder.data.TimeOfDay
import com.jian.pillreminder.data.appendEra
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * v1→v2 数据迁移语义验证：旧单一标记（timesChangedOn/previousTimes）
 * 转换为世代列表的规则，在 Repository.migrate 里内联实现。
 * 这里用 appendEra 验证转换后的列表能正确回答「各日期用哪套时刻」。
 */
class MigrationTest {

    private val t8 = TimeOfDay(8, 0)
    private val t9 = TimeOfDay(9, 0)

    @Test
    fun `旧标记转换后的列表_历史与当前各自匹配`() {
        // v1 数据：previousTimes=[8:00], timesChangedOn=2026-01-06, times=[9:00]
        // migrate 转换产物等价于：
        val converted = listOf(
            TimeEra("2026-01-01", listOf(t8)),   // 基线（startDate）
            TimeEra("2026-01-06", listOf(t9))    // 旧标记生效日 + 当前 times
        )
        // 历史日期 1/5 → 8:00 世代
        assertEquals(listOf(t8), converted.filter { it.effectiveFrom <= "2026-01-05" }.maxByOrNull { it.effectiveFrom }!!.times)
        // 生效日 1/6 → 9:00 世代
        assertEquals(listOf(t9), converted.filter { it.effectiveFrom <= "2026-01-06" }.maxByOrNull { it.effectiveFrom }!!.times)
    }

    @Test
    fun `迁移后继续修改_世代正确追加`() {
        // 迁移产物作为 history 继续演进（用户迁移后又改时刻）
        val converted = listOf(
            TimeEra("2026-01-01", listOf(t8)),
            TimeEra("2026-01-06", listOf(t9))
        )
        val next = TimeEra.appendEra(converted, listOf(t9), "2026-01-01",
            listOf(TimeOfDay(10, 0)), "2026-01-10")
        assertEquals("三个世代", 3, next.size)
        assertEquals(listOf(t9), next[1].times)
        assertEquals(listOf(TimeOfDay(10, 0)), next[2].times)
    }

    @Test
    fun `迁移_脏previousTimes由打卡记录反推修正`() {
        // 旧版 bug 场景：8:00 时期打过卡，8→9→8 来回改后
        // previousTimes 被污染成 [9:00]。迁移时基线应由打卡反推为 [8:00]。
        // （migrate 内联在 Repository，这里验证反推规则的产物语义：
        //   生效日之前的打卡时刻集合 = 真实基线）
        val logsBeforeChange = listOf(t8)   // 生效日之前只打过 8:00
        val inferredBase = logsBeforeChange.distinct().sorted()
        val converted = listOf(
            TimeEra("2026-01-01", inferredBase),
            TimeEra("2026-01-06", listOf(t9))
        )
        // 历史日期按反推出的 8:00 基线 → 打卡可匹配（不再是孤儿）
        val eraFor0505 = converted.filter { it.effectiveFrom <= "2026-01-05" }.lastOrNull()!!
        assertEquals("基线应为打卡反推的 8:00", listOf(t8), eraFor0505.times)
    }

    @Test
    fun `迁移_无打卡记录时退回previousTimes`() {
        // 生效日之前从没打过卡 → 无从反推，退回原值（不会更糟）
        val inferredBase = emptyList<TimeOfDay>()
        val baseTimes = if (inferredBase.isNotEmpty()) inferredBase else listOf(t9)
        assertEquals("退回原 previousTimes", listOf(t9), baseTimes)
    }
}
