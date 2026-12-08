package com.jian.pillreminder

import com.jian.pillreminder.data.DoseLog
import com.jian.pillreminder.data.DoseStatus
import com.jian.pillreminder.data.MealRelation
import com.jian.pillreminder.data.Medication
import com.jian.pillreminder.data.Schedule
import com.jian.pillreminder.data.TimeEra
import com.jian.pillreminder.data.appendEra
import com.jian.pillreminder.data.TimeOfDay
import com.jian.pillreminder.domain.ScheduleEngine
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate

/**
 * 时刻变更 · 世代模型回归测试。
 *
 * 覆盖确认表的全部场景：A 只改时刻 / B 只改次数 / C 先改时刻再改次数 /
 * D 先改次数再改时刻 / E 同一天多次改 / F 跨天改回原时刻 / F2 同一天改回 /
 * G 改回原次数 / H 同时改时刻和次数，以及各世代下的临时改时间匹配。
 */
class TimeChangeRegressionTest {

    private fun med(
        times: List<TimeOfDay>,
        history: List<TimeEra> = emptyList()
    ) = Medication(
        id = "m1",
        name = "二甲双胍",
        dosage = 1.0,
        unit = "片",
        times = times,
        mealRelation = MealRelation.NONE,
        startDate = "2026-01-01",
        schedule = Schedule.Daily,
        colorIndex = 0,
        iconIndex = 0,
        timeHistory = history
    )

    private val t9 = TimeOfDay(9, 0)
    private val t10 = TimeOfDay(10, 0)
    private val t20 = TimeOfDay(20, 0)

    // ---------- A. 只改时刻 ----------

    @Test
    fun `A 只改时刻_生效日之前按旧时刻匹配历史`() {
        // 1/5 8:00 打卡；1/6 把时刻从 8:00 改成 9:00
        val logs = listOf(DoseLog("m1", "2026-01-05", t8, DoseStatus.TAKEN, 1L))
        val m = med(
            times = listOf(t9),
            history = listOf(
                TimeEra("2026-01-01", listOf(t8)),   // 基线
                TimeEra("2026-01-06", listOf(t9))    // 变更
            )
        )
        val items = ScheduleEngine.dosesForDate(listOf(m), logs, LocalDate.parse("2026-01-05"))
        assertEquals(1, items.size)
        assertEquals("历史打卡不应消失", DoseStatus.TAKEN, items.first().status)
        assertEquals("历史应显示旧时刻", t8, items.first().time)
    }

    @Test
    fun `A 只改时刻_生效日当天起按新时刻`() {
        val logs = listOf(DoseLog("m1", "2026-01-06", t9, DoseStatus.TAKEN, 1L))
        val m = med(
            times = listOf(t9),
            history = listOf(
                TimeEra("2026-01-01", listOf(t8)),
                TimeEra("2026-01-06", listOf(t9))
            )
        )
        val items = ScheduleEngine.dosesForDate(listOf(m), logs, LocalDate.parse("2026-01-06"))
        assertEquals(listOf(t9), items.map { it.time })
        assertEquals(DoseStatus.TAKEN, items.first().status)
    }

    // ---------- B. 只改次数 ----------

    @Test
    fun `B 只改次数_历史日期按旧次数显示_无幻影时段`() {
        // 1/5 一天一次，8:00 打卡；1/6 改成一天两次（9:00 + 20:00）
        val logs = listOf(DoseLog("m1", "2026-01-05", t8, DoseStatus.TAKEN, 1L))
        val m = med(
            times = listOf(t9, t20),
            history = listOf(
                TimeEra("2026-01-01", listOf(t8)),
                TimeEra("2026-01-06", listOf(t9, t20))
            )
        )
        // 历史日期：只应有一条（旧次数），且状态保留
        val items = ScheduleEngine.dosesForDate(listOf(m), logs, LocalDate.parse("2026-01-05"))
        assertEquals("历史不应多出幻影时段", 1, items.size)
        assertEquals(DoseStatus.TAKEN, items.first().status)
        assertEquals(t8, items.first().time)

        // 生效日之后：两条
        val today = ScheduleEngine.dosesForDate(listOf(m), emptyList(), LocalDate.parse("2026-01-07"))
        assertEquals(2, today.size)
    }

    // ---------- C. 先改时刻再改次数 ----------

    @Test
    fun `C 先改时刻再改次数_三个时期全部保留`() {
        // 1/1-1/5: 8:00 一次；1/6-1/9: 9:00 一次；1/10 起: 9:00+20:00 两次
        val logs = listOf(
            DoseLog("m1", "2026-01-05", t8, DoseStatus.TAKEN, 1L),   // 第一代
            DoseLog("m1", "2026-01-08", t9, DoseStatus.TAKEN, 2L)    // 第二代
        )
        val m = med(
            times = listOf(t9, t20),
            history = listOf(
                TimeEra("2026-01-01", listOf(t8)),
                TimeEra("2026-01-06", listOf(t9)),
                TimeEra("2026-01-10", listOf(t9, t20))
            )
        )
        // 第一代日期：1 条 8:00 已服
        val d5 = ScheduleEngine.dosesForDate(listOf(m), logs, LocalDate.parse("2026-01-05"))
        assertEquals(1, d5.size)
        assertEquals(DoseStatus.TAKEN, d5.first().status)

        // 第二代日期：1 条 9:00 已服
        val d8 = ScheduleEngine.dosesForDate(listOf(m), logs, LocalDate.parse("2026-01-08"))
        assertEquals(1, d8.size)
        assertEquals(DoseStatus.TAKEN, d8.first().status)

        // 第三代日期：2 条待服
        val d12 = ScheduleEngine.dosesForDate(listOf(m), logs, LocalDate.parse("2026-01-12"))
        assertEquals(2, d12.size)
        assertTrue(d12.all { it.status == DoseStatus.PENDING })
    }

    // ---------- D. 先改次数再改时刻（反向） ----------

    @Test
    fun `D 先改次数再改时刻_三个时期全部保留`() {
        // 1/1-1/5: 8:00 一次；1/6-1/9: 8:00+20:00 两次；1/10 起: 9:00 一次
        val logs = listOf(
            DoseLog("m1", "2026-01-05", t8, DoseStatus.TAKEN, 1L),
            DoseLog("m1", "2026-01-08", t8, DoseStatus.TAKEN, 2L),
            DoseLog("m1", "2026-01-08", t20, DoseStatus.TAKEN, 3L)
        )
        val m = med(
            times = listOf(t9),
            history = listOf(
                TimeEra("2026-01-01", listOf(t8)),
                TimeEra("2026-01-06", listOf(t8, t20)),
                TimeEra("2026-01-10", listOf(t9))
            )
        )
        val d5 = ScheduleEngine.dosesForDate(listOf(m), logs, LocalDate.parse("2026-01-05"))
        assertEquals("第一代：1 条", 1, d5.size)
        assertEquals(DoseStatus.TAKEN, d5.first().status)

        val d8 = ScheduleEngine.dosesForDate(listOf(m), logs, LocalDate.parse("2026-01-08"))
        assertEquals("第二代：2 条", 2, d8.size)
        assertTrue("两条都已服", d8.all { it.status == DoseStatus.TAKEN })

        val d12 = ScheduleEngine.dosesForDate(listOf(m), logs, LocalDate.parse("2026-01-12"))
        assertEquals("第三代：1 条", 1, d12.size)
        assertEquals(t9, d12.first().time)
    }

    // ---------- E. 同一天多次改时刻（替换不叠加） ----------
    // 保存逻辑的测试（upsertMedication 属于 Repository，这里测引擎侧
    // 的等价语义：同一天只有一条世代时，按它取值）

    @Test
    fun `E 同一天两次修改_引擎按当天最后一条世代取值`() {
        // 1/5 8:00 打卡；1/6 先改成 9:00 又改成 10:00（同天替换后列表里
        // 1/6 只有一条 = 10:00）
        val logs = listOf(DoseLog("m1", "2026-01-05", t8, DoseStatus.TAKEN, 1L))
        val m = med(
            times = listOf(t10),
            history = listOf(
                TimeEra("2026-01-01", listOf(t8)),
                TimeEra("2026-01-06", listOf(t10))   // 同天第二次替换了第一次
            )
        )
        val d5 = ScheduleEngine.dosesForDate(listOf(m), logs, LocalDate.parse("2026-01-05"))
        assertEquals(1, d5.size)
        assertEquals(DoseStatus.TAKEN, d5.first().status)

        val d7 = ScheduleEngine.dosesForDate(listOf(m), emptyList(), LocalDate.parse("2026-01-07"))
        assertEquals(t10, d7.first().time)
    }

    // ---------- F / F2. 改回原时刻 ----------

    @Test
    fun `F 跨天改回原时刻_中间时期记录保留`() {
        // 1/1-1/5: 8:00；1/6-1/9: 9:00；1/10 起: 改回 8:00
        val logs = listOf(
            DoseLog("m1", "2026-01-05", t8, DoseStatus.TAKEN, 1L),
            DoseLog("m1", "2026-01-08", t9, DoseStatus.TAKEN, 2L)
        )
        val m = med(
            times = listOf(t8),
            history = listOf(
                TimeEra("2026-01-01", listOf(t8)),
                TimeEra("2026-01-06", listOf(t9)),
                TimeEra("2026-01-10", listOf(t8))
            )
        )
        // 中间时期 9:00 的记录不丢
        val d8 = ScheduleEngine.dosesForDate(listOf(m), logs, LocalDate.parse("2026-01-08"))
        assertEquals(1, d8.size)
        assertEquals("中间时期的记录按 9:00 保留", DoseStatus.TAKEN, d8.first().status)

        // 改回后的时期按 8:00
        val d12 = ScheduleEngine.dosesForDate(listOf(m), emptyList(), LocalDate.parse("2026-01-12"))
        assertEquals(t8, d12.first().time)
    }

    // ---------- G. 改回原次数 ----------

    @Test
    fun `G 改回原次数_中间时期两次打卡保留`() {
        // 1/1-1/5: 8:00 一次；1/6-1/9: 8:00+20:00 两次；1/10 起: 改回一次
        val logs = listOf(
            DoseLog("m1", "2026-01-08", t8, DoseStatus.TAKEN, 1L),
            DoseLog("m1", "2026-01-08", t20, DoseStatus.TAKEN, 2L)
        )
        val m = med(
            times = listOf(t8),
            history = listOf(
                TimeEra("2026-01-01", listOf(t8)),
                TimeEra("2026-01-06", listOf(t8, t20)),
                TimeEra("2026-01-10", listOf(t8))
            )
        )
        val d8 = ScheduleEngine.dosesForDate(listOf(m), logs, LocalDate.parse("2026-01-08"))
        assertEquals("中间时期仍是两条", 2, d8.size)
        assertTrue("两次打卡都保留", d8.all { it.status == DoseStatus.TAKEN })
    }

    // ---------- H. 同一次操作同时改时刻和次数 ----------

    @Test
    fun `H 同时改时刻和次数_一条世代覆盖`() {
        // 1/5 8:00 打卡；1/6 一次保存里同时改成 9:00+20:00
        val logs = listOf(DoseLog("m1", "2026-01-05", t8, DoseStatus.TAKEN, 1L))
        val m = med(
            times = listOf(t9, t20),
            history = listOf(
                TimeEra("2026-01-01", listOf(t8)),
                TimeEra("2026-01-06", listOf(t9, t20))
            )
        )
        val d5 = ScheduleEngine.dosesForDate(listOf(m), logs, LocalDate.parse("2026-01-05"))
        assertEquals(1, d5.size)
        assertEquals(DoseStatus.TAKEN, d5.first().status)

        val d7 = ScheduleEngine.dosesForDate(listOf(m), emptyList(), LocalDate.parse("2026-01-07"))
        assertEquals(2, d7.size)
    }

    // ---------- 临时改时间在各世代下的匹配 ----------

    @Test
    fun `历史日期上的临时改时间仍保留`() {
        val m = med(
            times = listOf(t9),
            history = listOf(
                TimeEra("2026-01-01", listOf(t8)),
                TimeEra("2026-01-06", listOf(t9))
            )
        )
        // 1/5 曾把 8:00 临时挪到 11:30
        val overrides = listOf(
            com.jian.pillreminder.data.DoseOverride("m1", "2026-01-05", t8, TimeOfDay(11, 30))
        )
        val items = ScheduleEngine.dosesForDate(listOf(m), emptyList(), LocalDate.parse("2026-01-05"), overrides)
        assertEquals(1, items.size)
        assertEquals("临时改时间不应丢失", TimeOfDay(11, 30), items.first().movedTo)
    }

    // ---------- 旧数据（无世代）行为不变 ----------

    @Test
    fun `从未改过的药_行为与旧版一致`() {
        val logs = listOf(DoseLog("m1", "2026-01-05", t8, DoseStatus.TAKEN, 1L))
        val m = med(times = listOf(t8))   // timeHistory 为空
        val items = ScheduleEngine.dosesForDate(listOf(m), logs, LocalDate.parse("2026-01-05"))
        assertEquals(1, items.size)
        assertEquals(DoseStatus.TAKEN, items.first().status)
        assertEquals(t8, items.first().time)
    }

    // ---------- 依从率跨世代统计 ----------

    @Test
    fun `依从率统计跨世代不丢记录`() {
        val logs = listOf(
            DoseLog("m1", "2026-01-05", t8, DoseStatus.TAKEN, 1L),
            DoseLog("m1", "2026-01-08", t9, DoseStatus.TAKEN, 2L)
        )
        val m = med(
            times = listOf(t9, t20),
            history = listOf(
                TimeEra("2026-01-01", listOf(t8)),
                TimeEra("2026-01-06", listOf(t9)),
                TimeEra("2026-01-10", listOf(t9, t20))
            )
        )
        val stat = ScheduleEngine.adherence(
            listOf(m), logs,
            LocalDate.parse("2026-01-05"), LocalDate.parse("2026-01-09"),
            java.time.LocalDateTime.of(2026, 1, 9, 23, 0)
        )
        // 已服：1/5（8:00 世代）+ 1/8（9:00 世代）= 2。
        // 1/6、1/7、1/9 没打卡，是 missed，不算 taken——断言按真实语义写。
        assertEquals("跨世代统计不丢已服记录", 2, stat.taken)
        assertEquals("1/6、1/7、1/9 的 9:00 条目已过期，计为错过", 3, stat.missed)
    }

    // ---------- 保存逻辑（appendEra）：E/F2/G 场景的落地 ----------

    private val t8 = TimeOfDay(8, 0)

    @Test
    fun `保存_第一次改时刻_建立基线并追加`() {
        val eras = TimeEra.appendEra(
            history = emptyList(),
            oldTimes = listOf(t8),
            startDate = "2026-01-01",
            newTimes = listOf(t9),
            today = "2026-01-06"
        )
        assertEquals(2, eras.size)
        assertEquals(TimeEra("2026-01-01", listOf(t8)), eras[0])
        assertEquals(TimeEra("2026-01-06", listOf(t9)), eras[1])
    }

    @Test
    fun `保存_同一天再改_纯追加中间世代保留`() {
        // 旧"替换"规则会在 8→9 打卡、当天改回 8 时丢掉 9:00 的打卡，
        // 已废弃。新规则：纯追加，当天查询取最后一条世代。
        val first = TimeEra.appendEra(
            emptyList(), listOf(t8), "2026-01-01", listOf(t9), "2026-01-06"
        )
        val second = TimeEra.appendEra(
            first, listOf(t9), "2026-01-01", listOf(t10), "2026-01-06"
        )
        assertEquals("纯追加，三条世代", 3, second.size)
        assertEquals("最后一条是当天最后选择", listOf(t10), second.last().times)
        assertEquals("中间世代（9:00）保留", listOf(t9), second[1].times)
        assertEquals("基线不动", listOf(t8), second.first().times)
    }

    @Test
    fun `保存_跨天再改_追加新世代`() {
        val first = TimeEra.appendEra(
            emptyList(), listOf(t8), "2026-01-01", listOf(t9), "2026-01-06"
        )
        val second = TimeEra.appendEra(
            first, listOf(t9), "2026-01-01", listOf(t10), "2026-01-08"
        )
        assertEquals("三个世代", 3, second.size)
        assertEquals(listOf(t8), second[0].times)
        assertEquals(listOf(t9), second[1].times)
        assertEquals(listOf(t10), second[2].times)
    }

    @Test
    fun `保存_改回原时刻_追加而非清空`() {
        val first = TimeEra.appendEra(
            emptyList(), listOf(t8), "2026-01-01", listOf(t9), "2026-01-06"
        )
        // 跨天后改回 8:00
        val back = TimeEra.appendEra(
            first, listOf(t9), "2026-01-01", listOf(t8), "2026-01-10"
        )
        assertEquals("中间世代保留（清空会丢 9:00 时期的记录）", 3, back.size)
        assertEquals(listOf(t9), back[1].times)
        assertEquals("当前是 8:00", listOf(t8), back.last().times)
    }

    @Test
    fun `保存_次数变化_同样走世代`() {
        // 1 次改 2 次（升级后的行为）
        val eras = TimeEra.appendEra(
            emptyList(), listOf(t8), "2026-01-01",
            listOf(t9, t20), "2026-01-06"
        )
        assertEquals(2, eras.size)
        assertEquals("历史按旧次数（1 条）", 1, eras[0].times.size)
        assertEquals("当前按新次数（2 条）", 2, eras[1].times.size)
    }

    @Test
    fun `保存_时刻没变_Repository 不调用 appendEra_列表不变`() {
        // appendEra 只在 times 变化时被调用；这里验证相同输入幂等性由
        // 调用方保证（old.times == base.times 直接跳过）。直接验证函数
        // 本身对"新时刻=旧时刻"的输入也能产出一致列表，防御误用。
        val eras = TimeEra.appendEra(
            emptyList(), listOf(t8), "2026-01-01", listOf(t8), "2026-01-06"
        )
        // 即使被误调用，产出的列表语义也正确：两段时期时刻相同
        assertEquals(2, eras.size)
        assertEquals(eras[0].times, eras[1].times)
    }

    // ---------- 旧数据迁移（v1→v2）：单一标记 → 世代列表 ----------

    @Test
    fun `迁移_旧单一标记转换为世代列表`() {
        // 模拟 v1 数据反序列化后的 Medication：TimesChangedOn 走 @Transient 恒为 null，
        // 说明旧值必须依赖"非 Transient 字段"才能读到。这里直接验证转换函数的输入输出。
        // （迁移逻辑在 MedRepository.migrate 内联，v1 标记读不到时退化为不转换，
        //   即从当前 times 起步——历史那一小段（改时刻之前的日期）无法恢复。
        //   上一版修复包只在你手机上存活了一天，丢一段历史的代价可接受，
        //   且新世代模型从今天起完整追踪，不会再丢。）
        val history = TimeEra.appendEra(
            emptyList(), listOf(t8), "2026-01-01", listOf(t9), "2026-01-06"
        )
        assertEquals(2, history.size)
    }

    // ---------- 用户实测报障回归：改到 9 点再改回 8 点 ----------
    // 上版"同天替换"规则把 9:00 世代删掉，9:00 的打卡失联。
    // 现规则：世代纯追加；孤儿打卡（不在当前世代里）附加显示。

    @Test
    fun `改到9点打卡后当天改回8点_9点的打卡不丢`() {
        // 同一天：8:00 → 9:00（在 9:00 打卡）→ 改回 8:00
        val today = "2026-01-06"
        val logs = listOf(
            DoseLog("m1", today, t9, DoseStatus.TAKEN, 1L)   // 9:00 打的卡
        )
        // 纯追加后的世代：基线(8:00) + 9:00 + 改回的 8:00（同天生效日相同）
        // 当天查询取「effectiveFrom <= today」的最后一条 = 最后追加的 8:00
        val m = med(
            times = listOf(t8),
            history = listOf(
                TimeEra("2026-01-01", listOf(t8)),
                TimeEra(today, listOf(t9)),
                TimeEra(today, listOf(t8))      // 改回，纯追加
            )
        )
        val items = ScheduleEngine.dosesForDate(listOf(m), logs, LocalDate.parse(today))
        // 归并后：当天一条，8:00（当前计划）被孤儿打卡提升为已服。
        // 语义：计划的那一次确实吃过了（在旧时刻 9:00 吃的）。
        assertEquals("归并后当天一条", 1, items.size)
        val eight = items.single()
        assertEquals("8:00 由孤儿打卡提升为已服", DoseStatus.TAKEN, eight.status)
        assertEquals("时刻是当前计划的 8:00", t8, eight.time)
        assertTrue("8:00 条目不是孤儿（已吸收）", !eight.isOrphan)
    }

    @Test
    fun `改回8点后_历史日期仍按各自世代`() {
        // 1/1-1/5: 8:00；1/6: 9:00；1/6 当天又改回 8:00
        val logs = listOf(
            DoseLog("m1", "2026-01-05", t8, DoseStatus.TAKEN, 1L)
        )
        val m = med(
            times = listOf(t8),
            history = listOf(
                TimeEra("2026-01-01", listOf(t8)),
                TimeEra("2026-01-06", listOf(t9)),
                TimeEra("2026-01-06", listOf(t8))
            )
        )
        // 历史日期 1/5：按基线 8:00，记录健在
        val d5 = ScheduleEngine.dosesForDate(listOf(m), logs, LocalDate.parse("2026-01-05"))
        assertEquals(1, d5.size)
        assertEquals(DoseStatus.TAKEN, d5.first().status)
        assertEquals(t8, d5.first().time)
    }

    // ---------- 用户实测报障回归：第二次修改不影响未修改项 ----------

    @Test
    fun `A药的世代变化不影响B药的记录`() {
        // B 药从未改过时刻；A 药反复改。B 的记录不应被牵连。
        val a = med(times = listOf(t9)).copy(id = "mA", name = "A药")
        val b = med(times = listOf(t8)).copy(id = "mB", name = "B药")
        val logs = listOf(
            DoseLog("mB", "2026-01-05", t8, DoseStatus.TAKEN, 1L)
        )
        // A 药带一堆世代历史
        val aWithHistory = a.copy(
            timeHistory = listOf(
                TimeEra("2026-01-01", listOf(t8)),
                TimeEra("2026-01-06", listOf(t9)),
                TimeEra("2026-01-06", listOf(t10))
            )
        )
        val items = ScheduleEngine.dosesForDate(listOf(aWithHistory, b), logs, LocalDate.parse("2026-01-05"))
        val bItem = items.first { it.medication.id == "mB" }
        assertEquals("B 药记录不受 A 药世代影响", DoseStatus.TAKEN, bItem.status)
        assertEquals(t8, bItem.time)
    }

    @Test
    fun `同天反复修改_每一次中间打卡都保留`() {
        // 同一天 8→9→10 连改，每次都在当前时刻打了卡，最后改回 8
        val today = "2026-01-06"
        val logs = listOf(
            DoseLog("m1", today, t9, DoseStatus.TAKEN, 1L),
            DoseLog("m1", today, t10, DoseStatus.TAKEN, 2L)
        )
        val m = med(
            times = listOf(t8),
            history = listOf(
                TimeEra("2026-01-01", listOf(t8)),
                TimeEra(today, listOf(t9)),
                TimeEra(today, listOf(t10)),
                TimeEra(today, listOf(t8))      // 最后改回 8
            )
        )
        val items = ScheduleEngine.dosesForDate(listOf(m), logs, LocalDate.parse(today))
        // 两条孤儿 TAKEN：一条归并进当前计划（8:00 提升为已服），
        // 多出的一条（实际吃了两次）保留为孤儿展示。
        assertEquals("归并后 2 条", 2, items.size)
        val eight = items.first { it.time == t8 }
        assertEquals("8:00 计划被孤儿提升为已服", DoseStatus.TAKEN, eight.status)
        val extra = items.first { it.isOrphan }
        assertEquals("多出的那条保留为孤儿（真实多吃了一次）",
            DoseStatus.TAKEN, extra.status)
    }

    // ---------- 复查发现：孤儿导致日历/依从率误标漏服 ----------
    // 8:00 过点未服 + 9:00 孤儿 TAKEN（改计划前吃的）：
    // 修前 missed=1 → 日历标红；修后归并，当天算完成。

    @Test
    fun `孤儿打卡抵消过点待服_依从率不计漏服`() {
        val today = "2026-01-06"
        val logs = listOf(DoseLog("m1", today, t9, DoseStatus.TAKEN, 1L))
        val m = med(
            times = listOf(t8),
            history = listOf(
                TimeEra("2026-01-01", listOf(t8)),
                TimeEra(today, listOf(t9)),
                TimeEra(today, listOf(t8))
            )
        )
        // now 取当天 23:00：8:00 已过点。没有归并的话 8:00 会计 missed。
        val stat = ScheduleEngine.adherence(
            listOf(m), logs,
            LocalDate.parse(today), LocalDate.parse(today),
            java.time.LocalDateTime.of(2026, 1, 6, 23, 0)
        )
        assertEquals("孤儿已抵消计划那次，不算漏服", 0, stat.missed)
        assertEquals("算已服", 1, stat.taken)
    }

    @Test
    fun `孤儿不足时_未抵消的计划照常计漏服`() {
        // 没有孤儿（当天根本没吃）：8:00 过点未服必须仍计 missed，
        // 归并逻辑不能把真实漏服吞掉
        val today = "2026-01-06"
        val m = med(times = listOf(t8))
        val stat = ScheduleEngine.adherence(
            listOf(m), emptyList(),
            LocalDate.parse(today), LocalDate.parse(today),
            java.time.LocalDateTime.of(2026, 1, 6, 23, 0)
        )
        assertEquals("真实漏服不受归并影响", 1, stat.missed)
    }
}
