package com.jian.pillreminder

import com.jian.pillreminder.data.Medication
import com.jian.pillreminder.data.Schedule
import com.jian.pillreminder.data.TimeOfDay
import com.jian.pillreminder.domain.MedSortMode
import com.jian.pillreminder.domain.sortMeds
import org.junit.Assert.assertEquals
import org.junit.Test
import java.time.LocalDate

/**
 * 药箱排序规则测试。规则定义见 DESIGN.md「药箱 · 排序」。
 */
class MedSortingTest {

    private val today = LocalDate.parse("2026-12-20")

    private fun med(
        id: String,
        name: String,
        stock: Double?,
        threshold: Double = 5.0,
        times: List<TimeOfDay> = listOf(TimeOfDay(8, 0)),
        dosage: Double = 1.0,
        schedule: Schedule = Schedule.Daily
    ) = Medication(
        id = id,
        name = name,
        dosage = dosage,
        unit = "片",
        stockRemaining = stock,
        stockThreshold = threshold,
        times = times,
        schedule = schedule,
        startDate = "2026-01-01"
    )

    // ---------- 用户反馈的真实场景（截图数据） ----------

    @Test
    fun `库存排序_按剩余天数而非剩余粒数`() {
        // 截图里：锌镁片 剩59 每天1片 → 59天；D3K2 剩99 每天3片 → 33天；
        // 肌酸 剩106 每天2片 → 53天。
        // 按粒数会排 59 < 99 < 106（错误）；按天数应排 33 < 53 < 59。
        val zinc = med("zinc", "锌镁片", 59.0, times = listOf(TimeOfDay(18, 0)), dosage = 1.0)
        val d3k2 = med("d3k2", "D3K2", 99.0, times = listOf(TimeOfDay(8, 0)), dosage = 3.0)
        val creatine = med("creatine", "肌酸胶囊", 106.0, times = listOf(TimeOfDay(8, 0)), dosage = 2.0)

        // 阈值设低，避免"低于提醒线优先"干扰本测试
        val list = listOf(zinc, d3k2, creatine).map { it.copy(stockThreshold = 0.0) }
        val sorted = sortMeds(list, MedSortMode.Stock, today)

        assertEquals(
            "最早到期的 D3K2 应排第一",
            listOf("D3K2", "肌酸胶囊", "锌镁片"),
            sorted.map { it.name }
        )
    }

    // ---------- 低于提醒线优先 ----------

    @Test
    fun `库存排序_低于提醒线优先于到期更晚但充足`() {
        // A：剩 10 粒每天 1 → 10 天到期。阈值 5，10 > 5 不算低。
        // B：剩 3 粒每天 1 → 3 天到期。阈值 5，3 <= 5 算低。
        // C：剩 500 粒 → 到期很远，但阈值设为 600 让它是"低库存"。
        // 期望：C 和 B（低库存）在前，A 在后；两个低库存之间按到期日。
        val a = med("a", "A药", 10.0, threshold = 5.0)
        val b = med("b", "B药", 3.0, threshold = 5.0)
        val c = med("c", "C药", 500.0, threshold = 600.0)

        val sorted = sortMeds(listOf(a, b, c), MedSortMode.Stock, today)

        // C 和 B 都是"低于提醒线"，两者内部按到期日：B(3天) < C(500天)
        assertEquals("低库存里到期更早的先", "B药", sorted[0].name)
        assertEquals("低库存的后一个", "C药", sorted[1].name)
        assertEquals("非低库存的最后", "A药", sorted[2].name)
    }

    @Test
    fun `库存排序_同一天到期时按剩余粒数`() {
        // 两个药都是每天 1 片、剩 10 粒 → 同一天到期。
        // 但一个剩 10、一个剩 10（相同）——构造不同的：
        // A: 每天1片 剩10 → 10天；B: 每天2片 剩20 → 10天。同天到期，粒数 10 < 20
        val a = med("a", "A药", 10.0, threshold = 0.0, dosage = 1.0)
        val b = med("b", "B药", 20.0, threshold = 0.0, dosage = 2.0)

        val sorted = sortMeds(listOf(b, a), MedSortMode.Stock, today)

        assertEquals("同天到期时粒数少的在前", "A药", sorted[0].name)
    }

    // ---------- 边界 ----------

    @Test
    fun `库存排序_没设库存的排最后`() {
        val withStock = med("a", "有库存", 5.0, threshold = 0.0)
        val noStock = med("b", "没库存", null)

        val sorted = sortMeds(listOf(noStock, withStock), MedSortMode.Stock, today)
        assertEquals("没库存的沉底", "没库存", sorted.last().name)
    }

    @Test
    fun `库存排序_疗程即将结束的药不算紧迫`() {
        // 疗程明天结束：stockRunOutDate 返回 null（疗程先结束），排最后。
        // 这是既有语义：够吃是因为停药了，不是库存充足——排序应与其他
        // 测不出的药一致沉底，不能被误判成"马上到期"排第一。
        val ending = med("a", "将停药", 2.0, threshold = 0.0).copy(endDate = "2026-12-21")
        val normal = med("b", "正常药", 100.0, threshold = 0.0)

        val sorted = sortMeds(listOf(ending, normal), MedSortMode.Stock, today)
        assertEquals("测不出到期日的沉底", "将停药", sorted.last().name)
    }

    @Test
    fun `下次服用排序_拿不到时间的沉底`() {
        val archived = med("a", "已停用", 10.0).copy(archived = true)
        val normal = med("b", "正常药", 10.0)

        val sorted = sortMeds(listOf(archived, normal), MedSortMode.NextDose, today)
        assertEquals("已停用沉底", "已停用", sorted.last().name)
    }

    @Test
    fun `药名排序_未命名的显示为未命名药品`() {
        val blank = med("a", "", 10.0)
        val named = med("b", "阿司匹林", 10.0)

        val sorted = sortMeds(listOf(blank, named), MedSortMode.Name, today)
        // "未命名药品" vs "阿司匹林"：按 Unicode 码点，未(U+672A) < 阿(U+963F)
        assertEquals("未命名药品", sorted.first().name.ifBlank { "未命名药品" })
    }

    // ---------- 疗程末期：不应被判为"库存紧张" ----------

    @Test
    fun `疗程最后一天吃完的药_测不出到期日`() {
        // 今天 12/20 剩 2 粒每天 1 片，疗程 12/21 结束。
        // 12/21 正好吃完 → 用户明天就停药，不需要补药 →
        // stockRunOutDate 应返回 null（卡片不显示"够吃到"，排序沉底）。
        val endingSoon = med("a", "将停药", 2.0, threshold = 0.0)
            .copy(endDate = "2026-12-21")
        assertEquals(
            "吃完即停药 → 测不出",
            null,
            com.jian.pillreminder.domain.ScheduleEngine.stockRunOutDate(endingSoon, today)
        )
    }

    @Test
    fun `疗程内提前吃完的药_正常返回到期日`() {
        // 剩 2 粒每天 1 片，疗程到 12/31（还早）→ 12/21 就吃完，
        // 这是真实的"快吃完了"，必须返回日期。
        val shortStock = med("a", "药不够", 2.0, threshold = 0.0)
            .copy(endDate = "2026-12-31")
        assertEquals(
            "疗程还长时正常算出到期日",
            LocalDate.parse("2026-12-21"),
            com.jian.pillreminder.domain.ScheduleEngine.stockRunOutDate(shortStock, today)
        )
    }
}
