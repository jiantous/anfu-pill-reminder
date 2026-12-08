package com.jian.pillreminder.domain

import com.jian.pillreminder.data.Medication
import java.time.LocalDate

/**
 * 药箱排序。规则定义见 DESIGN.md「药箱 · 排序」，实现集中在这里，
 * 界面只负责把选中的模式传进来——避免规则散落在 Composable 里无法测试。
 */
enum class MedSortMode(val label: String) {
    /** 按下一次该吃的时间——最贴近"接下来该吃什么"。 */
    NextDose("下次服用"),
    Name("药名"),
    /** 按库存：低于提醒线优先 → 够吃到哪天 → 剩余粒数。 */
    Stock("库存")
}

/**
 * 计算排序用的"下次服用时刻"。拿不到（已停用/关提醒/疗程结束）的给一个极大值，
 * 让它们沉到底——它们本来就不是"接下来要吃"的。
 */
fun nextDoseEpoch(med: Medication, now: java.time.LocalDateTime): Long {
    if (med.archived || !med.remindersEnabled || med.times.isEmpty()) return Long.MAX_VALUE
    return ScheduleEngine.nextOccurrence(med, now)
        ?.let { ScheduleEngine.toEpochMillis(it) } ?: Long.MAX_VALUE
}

/**
 * 按所选方式排序，返回稳定新列表。
 *
 * [today] 与 [now] 显式传入而不是函数内取当前时间：排序结果依赖时间，
 * 测试需要能固定"今天"。
 */
fun sortMeds(
    list: List<Medication>,
    mode: MedSortMode,
    today: LocalDate = LocalDate.now(),
    now: java.time.LocalDateTime = java.time.LocalDateTime.now()
): List<Medication> = when (mode) {
    MedSortMode.NextDose -> list.sortedBy { nextDoseEpoch(it, now) }
    MedSortMode.Name -> list.sortedBy { it.name.ifBlank { "未命名药品" } }
    MedSortMode.Stock -> list.sortedWith(
        compareBy(
            // 1. 低于续药提醒线优先（已在触发续药通知，最该露出）
            { med: Medication ->
                val stock = med.stockRemaining
                !(stock != null && stock <= med.stockThreshold)
            },
            // 2. 够吃到哪天，越早越靠前。与卡片显示用同一个函数。
            { med: Medication ->
                ScheduleEngine.stockRunOutDate(med, today)?.toEpochDay() ?: Long.MAX_VALUE
            },
            // 3. 到期日相同时才看剩余粒数
            { it.stockRemaining ?: Double.MAX_VALUE }
        )
    )
}
