package com.jian.pillreminder.domain

import com.jian.pillreminder.data.DoseLog
import com.jian.pillreminder.data.DoseOverride
import com.jian.pillreminder.data.DoseStatus
import com.jian.pillreminder.data.Medication
import com.jian.pillreminder.data.Schedule
import com.jian.pillreminder.data.TimeOfDay
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId

/** 今日清单里的一项：某种药在某个时刻的一次服用。 */
data class DoseItem(
    val medication: Medication,
    val date: LocalDate,
    /**
     * 原定时刻，**这次服药的身份**。DoseLog、通知 id、闹钟 requestCode 都由它推导，
     * 即使用户把这次挪到了别的时间，它也不变。
     */
    val time: TimeOfDay,
    val status: DoseStatus,
    val actedAtMillis: Long? = null,
    /** 被临时挪到的时刻，null = 没挪过。只影响显示与响铃，不影响身份。 */
    val movedTo: TimeOfDay? = null,
    /**
     * 孤儿条目：已打卡、但该时刻已不在当前计划里（用户改过时刻/次数）。
     * 由 dosesForDate 的回收逻辑生成，用于界面标注"原计划时刻的记录"。
     * 不参与打卡/撤销判定（身份仍是 time）。
     */
    val isOrphan: Boolean = false
) {
    val key: String get() = "${medication.id}|$date|${time.format()}"

    /** 实际该提醒/显示的时刻：挪过就用新的，否则用原定的。 */
    val effectiveTime: TimeOfDay get() = movedTo ?: time

    /** 该时刻是否已过（用于把未处理的过期项标成"已错过"样式）。 */
    fun isOverdue(now: LocalDateTime): Boolean =
        status == DoseStatus.PENDING &&
            LocalDateTime.of(
                date,
                java.time.LocalTime.of(effectiveTime.hour, effectiveTime.minute)
            ).isBefore(now)
}

object ScheduleEngine {

    /**
     * [date] 是否落在暂停期内。暂停到 pausedUntil 当天为止（含当天）。
     *
     * 日期解析失败时按"没暂停"处理：宁可多提醒一次，也不能因为一个坏字段
     * 让人整段时间收不到吃药提醒。
     */
    fun isPausedOn(med: Medication, date: LocalDate): Boolean {
        val until = med.pausedUntil ?: return false
        val end = runCatching { LocalDate.parse(until) }.getOrNull() ?: return false
        return !date.isAfter(end)
    }

    /** 相对今天是否处于暂停中，用于卡片上显示「已暂停」。 */
    fun isPausedNow(med: Medication, today: LocalDate = LocalDate.now()): Boolean =
        isPausedOn(med, today)

    /**
     * 判断某药在 [date] 这天是否需要服用（只看频率与疗程，不看是否已服）。
     *
     * 这里是"这次服药算不算数"的唯一闸口——[dosesForDate] 和 [nextOccurrence] 都走它，
     * 所以暂停判断放在这里，一处生效四件事：不排闹钟、不上今日清单、
     * 不计入依从率、日历不上色。
     */
    fun isDueOn(med: Medication, date: LocalDate): Boolean {
        if (med.archived) return false
        if (isPausedOn(med, date)) return false

        val start = runCatching { LocalDate.parse(med.startDate) }.getOrNull() ?: return false
        if (date.isBefore(start)) return false
        med.endDate?.let { e ->
            val end = runCatching { LocalDate.parse(e) }.getOrNull()
            if (end != null && date.isAfter(end)) return false
        }

        val daysSinceStart = java.time.temporal.ChronoUnit.DAYS.between(start, date)

        return when (val s = med.schedule) {
            is Schedule.Daily -> true
            is Schedule.EveryNDays -> {
                val n = s.intervalDays.coerceAtLeast(1)
                daysSinceStart % n == 0L
            }
            is Schedule.WeekDays -> date.dayOfWeek.value in s.daysOfWeek
            is Schedule.CycleOnOff -> {
                val on = s.onDays.coerceAtLeast(1)
                val off = s.offDays.coerceAtLeast(0)
                val period = on + off
                if (period <= 0) true else (daysSinceStart % period) < on
            }
        }
    }

    /**
     * 生成某一天的完整服药清单（含已服/已跳过状态），按时间排序。
     *
     * [overrides] 里的临时改时间只改变显示与排序用的时刻，不改变身份：
     * 状态查询依旧按原定时刻去 logs 里找。
     */
    fun dosesForDate(
        meds: List<Medication>,
        logs: List<DoseLog>,
        date: LocalDate,
        overrides: List<DoseOverride> = emptyList()
    ): List<DoseItem> {
        val dateStr = date.toString()
        val logIndex = logs.filter { it.date == dateStr }.associateBy { "${it.medicationId}|${it.time.format()}" }
        val overrideIndex = overrides.filter { it.date == dateStr }
            .associateBy { "${it.medicationId}|${it.originalTime.format()}" }

        return meds
            .filter { isDueOn(it, date) }
            .flatMap { med ->
                // 这一天按哪套时刻：取世代列表中「生效日 ≤ 这一天」的最后一条。
                // 从未改过（列表为空）就取 med.times，与原行为一致。
                // 注意 maxByOrNull 在键相等时取**第一个**——同一天反复修改时
                // 会错取第一条而非最后一次。用 lastOrNull 显式取列表顺序的
                // 最后一条（列表本身就是按时间追加的，顺序即语义）。
                val eraTimes = med.timeHistory
                    .filter { it.effectiveFrom <= dateStr }
                    .lastOrNull()
                    ?.times
                    ?: med.times

                val items = eraTimes.map { t ->
                    val idKey = "${med.id}|${t.format()}"
                    val log = logIndex[idKey]
                    DoseItem(
                        medication = med,
                        date = date,
                        time = t,
                        status = log?.status ?: DoseStatus.PENDING,
                        actedAtMillis = log?.actedAtMillis,
                        movedTo = overrideIndex[idKey]?.newTime
                    )
                }

                // 「记录」与「显示」分离：已打卡但不在当前世代时刻里的记录
                // （比如当天 8→9 打了卡、又改回 8，那条 9:00 的打卡），
                // 作为孤儿记录附加在清单末尾——记录绝不能因为改显示而消失。
                val shownKeys = items.map { "${it.medication.id}|${it.time.format()}" }.toSet()
                val orphans = logIndex.values.filter { log ->
                    log.medicationId == med.id &&
                        log.status != DoseStatus.PENDING &&
                        "${log.medicationId}|${log.time.format()}" !in shownKeys
                }.map { log ->
                    DoseItem(
                        medication = med,
                        date = date,
                        time = log.time,
                        status = log.status,
                        actedAtMillis = log.actedAtMillis,
                        movedTo = null,
                        isOrphan = true
                    )
                }

                // 孤儿归并：同药同天存在孤儿 TAKEN 时，当前计划的一条 PENDING
                // 实际上已服用（用户在旧时刻吃了，又改了计划）——把它提升为
                // TAKEN 并吸收孤儿。日历/依从率/streak/CSV 全走本函数，
                // 归并放这里所有下游口径自动一致：
                //   "计划 1 次 + 孤儿已服 1 次" = 当天完成，而不是误标漏服。
                // 没有可吸收的 PENDING 时孤儿原样保留（多吃了一次也是真实记录）。
                val merged: List<DoseItem> = if (orphans.none { it.status == DoseStatus.TAKEN }) {
                    items + orphans
                } else {
                    // 逐条配对：一条 PENDING 吸收一条 TAKEN 孤儿（取其 actedAtMillis）。
                    // absorbedMillis 记录被吸收孤儿的身份——计划条目少于孤儿数时
                    // （同一天吃了多次又改计划），多出的孤儿按身份保留，不会错删。
                    val takenOrphans = orphans.filter { it.status == DoseStatus.TAKEN }
                    val absorbedMillis = mutableSetOf<Long?>()
                    val promoted = items.map { item ->
                        val nextOrphan = takenOrphans.firstOrNull { it.actedAtMillis !in absorbedMillis }
                        if (item.status == DoseStatus.PENDING && nextOrphan != null) {
                            absorbedMillis.add(nextOrphan.actedAtMillis)
                            item.copy(status = DoseStatus.TAKEN, actedAtMillis = nextOrphan.actedAtMillis)
                        } else item
                    }
                    // 只丢弃被吸收的孤儿（按身份比对）；SKIPPED 孤儿不参与吸收
                    // （跳过的是旧计划那次，与新计划的待服不是一回事，保留展示）
                    val keptOrphans = orphans.filter { o ->
                        !(o.status == DoseStatus.TAKEN && o.actedAtMillis in absorbedMillis)
                    }
                    promoted + keptOrphans
                }

                merged
            }
            // 按实际提醒时刻排序，挪走的那条才会出现在清单里它该在的位置
            .sortedWith(compareBy({ it.effectiveTime.minutesOfDay }, { it.medication.name }))
    }

    /**
     * 计算某药在 [from] 之后的下一次服药时间点，最多向后找 [maxLookaheadDays] 天。
     * 用于安排系统闹钟。
     */
    fun nextOccurrence(
        med: Medication,
        from: LocalDateTime,
        maxLookaheadDays: Long = 400
    ): LocalDateTime? {
        if (med.archived || !med.remindersEnabled || med.times.isEmpty()) return null

        var date = from.toLocalDate()
        var checked = 0L
        while (checked <= maxLookaheadDays) {
            if (isDueOn(med, date)) {
                for (t in med.times.sorted()) {
                    val candidate = LocalDateTime.of(date, java.time.LocalTime.of(t.hour, t.minute))
                    if (candidate.isAfter(from)) return candidate
                }
            }
            // 疗程已结束就不用再往后找了
            med.endDate?.let { e ->
                val end = runCatching { LocalDate.parse(e) }.getOrNull()
                if (end != null && date.isAfter(end)) return null
            }
            date = date.plusDays(1)
            checked++
        }
        return null
    }

    fun toEpochMillis(dt: LocalDateTime): Long =
        dt.atZone(ZoneId.systemDefault()).toInstant().toEpochMilli()

    /** 依从率统计结果。 */
    data class Adherence(
        val taken: Int,
        val skipped: Int,
        val missed: Int,
        val upcoming: Int
    ) {
        val totalDue: Int get() = taken + skipped + missed
        /** 按时服药率：已服 / (已服 + 跳过 + 错过)。没有应服项时返回 null。 */
        val rate: Float? get() = if (totalDue == 0) null else taken.toFloat() / totalDue
    }

    /**
     * 统计 [start]..[end] 区间（含端点）的依从情况。
     *
     * [overrides] 会影响"错过还是待服用"的判定：挪到晚上的那次，中午还不算错过。
     */
    fun adherence(
        meds: List<Medication>,
        logs: List<DoseLog>,
        start: LocalDate,
        end: LocalDate,
        now: LocalDateTime,
        overrides: List<DoseOverride> = emptyList()
    ): Adherence {
        var taken = 0
        var skipped = 0
        var missed = 0
        var upcoming = 0
        var d = start
        while (!d.isAfter(end)) {
            for (item in dosesForDate(meds, logs, d, overrides)) {
                when (item.status) {
                    DoseStatus.TAKEN -> taken++
                    DoseStatus.SKIPPED -> skipped++
                    DoseStatus.PENDING ->
                        if (item.isOverdue(now)) missed++ else upcoming++
                }
            }
            d = d.plusDays(1)
        }
        return Adherence(taken, skipped, missed, upcoming)
    }

    /**
     * 库存测算：从 [from]（不含当天，当天消耗已实时扣进 stockRemaining）起，
     * 按服药计划逐日消耗 [Medication.stockRemaining]，算出库存够吃到哪天。
     *
     * 返回 null = 测不出来，调用方只显示原有库存文案。三种情况：
     * - 没设库存，或单日消耗为零（没排服药时刻 / 已停用）
     * - 400 天内吃不完（长期低剂量药，日期太远没有参考价值）
     * - 在库存耗尽前疗程就结束了——"够吃"是因为停药了，不是库存充足，说
     *   "够吃到 X 日"会误导用户以为不用续药
     */
    fun stockRunOutDate(
        med: Medication,
        from: LocalDate,
        maxLookaheadDays: Long = 400
    ): LocalDate? {
        val stock = med.stockRemaining ?: return null
        var remaining = stock
        var date = from
        var checked = 0L
        while (checked <= maxLookaheadDays) {
            if (isDueOn(med, date)) {
                remaining -= med.dosage * med.times.size
                // <= 0 而不是 < 0：返回的是"最后一片被吃掉"的日子（够吃到 X 日），
                // 而不是"第一天吃不上"的日子——那对用户没有意义。
                if (remaining <= 0) {
                    // 若"吃完"正好落在疗程最后一天或之后，用户明天就停药了，
                    // 根本不需要补药——判为"测不出"，否则排序会把它当成
                    // 最紧急的药（见 DESIGN.md：疗程先结束不算库存紧张）。
                    val end = med.endDate?.let { runCatching { LocalDate.parse(it) }.getOrNull() }
                    if (end != null && !date.isBefore(end)) return null
                    return date
                }
            }
            // 疗程结束：库存还没耗尽就到终点了，视为"测不出"（见 doc）
            med.endDate?.let { e ->
                val end = runCatching { LocalDate.parse(e) }.getOrNull()
                if (end != null && !date.isBefore(end)) return null
            }
            date = date.plusDays(1)
            checked++
        }
        return null
    }

    /** 人类可读的频率描述，用于卡片副标题。 */
    fun describeSchedule(med: Medication): String = when (val s = med.schedule) {
        is Schedule.Daily -> "每天"
        is Schedule.EveryNDays ->
            if (s.intervalDays <= 1) "每天" else "每 ${s.intervalDays} 天一次"
        is Schedule.WeekDays -> {
            if (s.daysOfWeek.size == 7) "每天"
            else s.daysOfWeek.sorted().joinToString("、", prefix = "每周") { weekdayName(it) }
        }
        is Schedule.CycleOnOff -> "吃 ${s.onDays} 天停 ${s.offDays} 天"
    }

    fun weekdayName(value: Int): String = when (value) {
        1 -> "一"; 2 -> "二"; 3 -> "三"; 4 -> "四"; 5 -> "五"; 6 -> "六"; 7 -> "日"
        else -> "?"
    }
}
