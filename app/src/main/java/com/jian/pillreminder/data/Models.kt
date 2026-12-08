package com.jian.pillreminder.data

import kotlinx.serialization.Serializable

/** 用药频率：决定"哪些天要吃"。 */
@Serializable
sealed interface Schedule {
    /** 每天都吃。 */
    @Serializable
    data object Daily : Schedule

    /** 每隔 [intervalDays] 天吃一次（2 = 隔天吃）。 */
    @Serializable
    data class EveryNDays(val intervalDays: Int) : Schedule

    /** 每周固定几天。[daysOfWeek] 用 java.time.DayOfWeek 的 value：1=周一 … 7=周日。 */
    @Serializable
    data class WeekDays(val daysOfWeek: Set<Int>) : Schedule

    /** 周期性服药：连吃 [onDays] 天，停 [offDays] 天，循环。 */
    @Serializable
    data class CycleOnOff(val onDays: Int, val offDays: Int) : Schedule
}

/** 与进餐的关系，仅作提示文案。 */
@kotlinx.serialization.Serializable
enum class MealRelation(val label: String) {
    NONE("无要求"),
    BEFORE_MEAL("饭前"),
    WITH_MEAL("随餐"),
    AFTER_MEAL("饭后"),
    EMPTY_STOMACH("空腹")
}

/** 一天中的某个服药时刻，如 08:30。 */
@Serializable
data class TimeOfDay(val hour: Int, val minute: Int) : Comparable<TimeOfDay> {
    override fun compareTo(other: TimeOfDay): Int =
        (hour * 60 + minute).compareTo(other.hour * 60 + other.minute)

    fun format(): String = "%02d:%02d".format(hour, minute)

    val minutesOfDay: Int get() = hour * 60 + minute
}

/**
 * 时刻变更史中的一条世代：从 [effectiveFrom] 这天起（含当天），计划时刻是 [times]。
 * 按生效日升序排列，最后一条就是当前生效的计划。
 */
@Serializable
data class TimeEra(
    /** 生效日（含当天），ISO-8601。 */
    val effectiveFrom: String,
    /** 这段时期的计划时刻列表。 */
    val times: List<TimeOfDay>
) {
    companion object
}

/**
 * 世代列表的追加规则（纯函数，便于测试）。
 *
 * **纯追加、永不删除**（用户确认的"记录起点与当前显示分离"）：
 * 每次 times 变化都追加一条世代，**不做"同一天替换"**。
 * 曾经的替换规则在"8→9 打卡、当天再改回 8"场景下会把 9:00 的世代删掉，
 * 9:00 的打卡记录随之失联——记录绝不能因为改显示而消失。
 *
 * 同一天多次修改的代价是多出几条中间世代，但每条间隔极短、语义仍正确：
 * 每一天按「生效日 ≤ 该日」的最后一条取计划，当天反复改就以当天最后一条为准，
 * 而更早日期的世代永远不受影响。
 *
 * - [oldTimes] 是「变更前」的实际时刻（med.times），与列表末尾可能一致
 *   也可能不一致（不一致 = 列表来自旧版迁移或中间态），先补基线再追加
 */
fun TimeEra.Companion.appendEra(
    history: List<TimeEra>,
    oldTimes: List<TimeOfDay>,
    startDate: String,
    newTimes: List<TimeOfDay>,
    today: String
): List<TimeEra> {
    val baseEra = TimeEra(
        effectiveFrom = history.firstOrNull()?.effectiveFrom ?: startDate,
        times = oldTimes
    )
    val prevEras = if (history.isNotEmpty() && history.last().times == oldTimes) {
        history
    } else {
        history + baseEra
    }
    // 纯追加。哪怕同一天反复改，也只往列表尾部加，不动任何已有世代。
    return prevEras + TimeEra(effectiveFrom = today, times = newTimes)
}

/** 药品 + 它的用药计划。一条 Medication 就是用户界面上的"一种药"。 */
@Serializable
data class Medication(
    val id: String,
    val name: String,
    /** 单次剂量数值，如 1.0 表示 1 片。 */
    val dosage: Double = 1.0,
    /** 剂量单位：片 / 粒 / mL / 单位 …… */
    val unit: String = "片",
    val note: String = "",
    /** 卡片配色索引，对应 MedColors。 */
    val colorIndex: Int = 0,
    /** 图标索引，对应 MedIcons。 */
    val iconIndex: Int = 0,
    val schedule: Schedule = Schedule.Daily,
    /** 每天要吃的时间点，已排序。 */
    val times: List<TimeOfDay> = listOf(TimeOfDay(8, 0)),
    val mealRelation: MealRelation = MealRelation.NONE,
    /** 疗程开始日期，ISO-8601（yyyy-MM-dd）。也是 EveryNDays / CycleOnOff 的锚点。 */
    val startDate: String,
    /** 疗程结束日期，null 表示长期服用。 */
    val endDate: String? = null,
    /** 是否开启提醒通知。 */
    val remindersEnabled: Boolean = true,
    /** 当前库存剩余数量（按 unit 计）。null 表示不管库存。 */
    val stockRemaining: Double? = null,
    /** 库存低于该值时提醒续药。 */
    val stockThreshold: Double = 5.0,
    /** 已归档（停药）的药不再出现在今日清单。 */
    val archived: Boolean = false,
    /**
     * 示例药品，用于让新用户看到界面长什么样。
     * 界面上会标注「示例」并提供一键清除，避免和真实用药混淆。
     */
    val isSample: Boolean = false,
    /**
     * 服药时刻变更的生效日，ISO-8601。null = 从未改过时刻。
     *
     * 为什么需要它：DoseLog 的身份是「药 + 日期 + 时刻」，改时刻后
     * 历史记录用新时刻查不到，会全部变成"待服用"——用户看到统计失效。
     *
     * 处理策略（用户确认）：
     * - 该日期**之前**的记录，仍按 [previousTimes] 里的旧时刻匹配
     * - 该日期**及之后**的记录，按当前 [times] 匹配
     * - 次数变化时不写这个字段（见 MedRepository.upsertMedication），
     *   避免"1 次改 2 次"这类情况把历史错配
     */
    /**
     * 时刻变更史（世代列表，按生效日升序）。空列表 = 从未改过。
     *
     * 为什么是列表而不是单一标记：DoseLog 的身份是「药 + 日期 + 时刻」，
     * 用户可能连续多次修改（8:00→9:00→10:00，或先改时刻再改次数），
     * 单一标记只能存两代时刻，第二次修改就会覆盖第一次的旧时刻，
     * 导致更早的历史记录失联。
     *
     * 规则（用户确认）：
     * - 保存时只要 times 变了（时刻、次数、或同时改），就追加一条世代
     * - 同一天的多次修改**替换**当天条目，不叠加
     * - 查询某日的计划时刻 = 取「生效日 ≤ 该日」的最后一条
     * - 当前 [times] 始终等于列表最后一条的 times（保存时保证）
     *
     * 旧版本的 timesChangedOn/previousTimes 单一标记在数据迁移时
     * 转换为本列表的第一条记录（见 MedRepository.migrate）。
     */
    val timeHistory: List<TimeEra> = emptyList(),
    // ---- 以下两个字段已废弃，仅为读取旧数据保留 ----
    // 上一版"单一标记"修复包写入过这两个字段；新代码读写一律用 timeHistory。
    // 注意**不能**加 @Transient：那会让解码时旧值被丢弃，迁移就无从读起。
    // 正常字段参与反序列化，migrate(v1→v2) 读到后转换成世代列表并清零写回；
    // v2 之后的写盘会带 null/[] 默认值，无实际影响。
    val timesChangedOn: String? = null,
    val previousTimes: List<TimeOfDay> = emptyList(),
    /**
     * 暂停到这一天为止（含当天），ISO-8601。null = 没暂停。
     *
     * 用于住院、出差、感冒停药这类临时情况：暂停期内不排闹钟、不上今日清单、
     * 不计入依从率。刻意**不顺延疗程**——endDate 和周期锚点都不动，
     * 恢复后接着原计划走，这样历史统计才解释得通。
     */
    val pausedUntil: String? = null
)

/**
 * 一次被推迟的提醒——「稍后提醒」或用户临时改到的时间。
 *
 * 为什么要持久化：闹钟是一次性的，而 `Reminders.scheduleFor` 开头会无条件
 * `cancelFor` 清掉这条药的所有闹钟槽位，包括延后槽。而 `rescheduleAll`
 * 在每次回到前台、以及每 6 小时的守护任务里都会跑——也就是说「稍后提醒」
 * 之后只要打开一次 App，那个延后闹钟就被静默清掉了，重启同样丢。
 * 存下来，重排时就能原样重建。
 */
@Serializable
data class DeferredReminder(
    val medicationId: String,
    /** 原定服药日期，ISO-8601。 */
    val date: String,
    /** 原定时刻，这次服药的身份键。 */
    val originalTime: TimeOfDay,
    /** 推迟到的绝对时间戳（毫秒）。用绝对时间而非"再等 N 分钟"，重排时才不会一直往后顺延。 */
    val triggerAtMillis: Long
) {
    val key: String get() = "$medicationId|$date|${originalTime.format()}"
}

/**
 * 某一次服药被临时挪到了别的时刻。
 *
 * 只影响这一次，不动 [Medication.times]。
 *
 * **[originalTime] 是这次服药的身份**：DoseLog、通知 id、闹钟 requestCode 全都由它推导。
 * 挪动的只有实际响铃时间（[newTime]）。若把身份也改成新时刻，
 * ScheduleEngine.dosesForDate 就再也匹配不上这条记录，它会变成孤儿、永远显示"已错过"。
 */
@Serializable
data class DoseOverride(
    val medicationId: String,
    /** 计划服药日期，ISO-8601。 */
    val date: String,
    /** 原定时刻，这次服药的身份键。 */
    val originalTime: TimeOfDay,
    /** 实际要提醒的时刻。 */
    val newTime: TimeOfDay
) {
    /** 与 DoseLog.key 同构，便于两边对照。 */
    val key: String get() = "$medicationId|$date|${originalTime.format()}"
}

/** 一次服药的状态。 */
enum class DoseStatus { PENDING, TAKEN, SKIPPED }

/**
 * 一条服药记录。只有用户操作过（吃了/跳过）才会落盘；
 * 未操作的"待服用"由计划实时推导，不存储。
 */
@Serializable
data class DoseLog(
    val medicationId: String,
    /** 计划服药日期，ISO-8601（yyyy-MM-dd）。 */
    val date: String,
    /** 计划服药时刻。 */
    val time: TimeOfDay,
    val status: DoseStatus,
    /** 实际操作时间戳（毫秒），用于显示"实际 08:42 服用"。 */
    val actedAtMillis: Long
) {
    /** 唯一标识一次计划内的服药。 */
    val key: String get() = "$medicationId|$date|${time.format()}"
}

/**
 * 「稍后提醒」可选的延后分钟数。
 *
 * 和默认值放在一起，因为 [DEFAULT_SNOOZE_MINUTES] 必须是这个表的成员——
 * 不是的话设置页会一个档位都不高亮。
 */
val SNOOZE_OPTIONS = listOf(5, 15, 30, 60)

/** 默认延后档位。 */
const val DEFAULT_SNOOZE_MINUTES = 15

/**
 * 界面缩放的范围与步进。设置页用 Slider 展示：80%~130%，5% 一档吸附。
 *
 * 上限给到 130%：想放大的用户（视力衰退、给老人用）反馈 110% 不够大；
 * 下限 80% 与旧版一致，照顾小屏手机。
 */
const val UI_SCALE_MIN = 0.8f
const val UI_SCALE_MAX = 1.3f
const val UI_SCALE_STEP = 0.05f

/** 把任意比例吸附到最近的 5% 档位，并夹在合法范围内。 */
fun snapUiScale(value: Float): Float =
    (value.coerceIn(UI_SCALE_MIN, UI_SCALE_MAX) / UI_SCALE_STEP)
        .let { kotlin.math.round(it) * UI_SCALE_STEP }
        .coerceIn(UI_SCALE_MIN, UI_SCALE_MAX)

/** 默认界面缩放比例（100%）。 */
const val DEFAULT_UI_SCALE = 1.0f

/** 整个 App 的持久化状态。 */
@Serializable
data class AppData(
    /**
     * 数据格式版本，用于一次性迁移。
     *
     * 0（或字段缺失）= 首版：iconIndex 指向旧的 Material 图标表
     * 1 = iconIndex 指向按剂型分类的新图标表
     *
     * 老文件里没有这个字段，反序列化时取默认值 0，正好能识别出"需要迁移"。
     */
    val schemaVersion: Int = 0,
    val medications: List<Medication> = emptyList(),
    val logs: List<DoseLog> = emptyList(),
    /** 临时挪过时刻的单次服药。过期的会在启动时清掉，见 MedRepository。 */
    val doseOverrides: List<DoseOverride> = emptyList(),
    /** 尚未触发的延后提醒（稍后提醒 / 临时改时间）。过期的会在启动时清掉。 */
    val deferredReminders: List<DeferredReminder> = emptyList(),
    /** 「稍后提醒」延后多少分钟。取值来自 [SNOOZE_OPTIONS]。 */
    val snoozeMinutes: Int = DEFAULT_SNOOZE_MINUTES,
    /**
     * 服药通知是否常驻（不处理就不消失）。
     *
     * 开启后通知不能被划掉，只有点「已服用」「跳过」才会消失——
     * 漏服的主因就是提醒响过一次就没了。默认开启，可在设置里关掉。
     */
    val ongoingNotification: Boolean = true,
    /**
     * 界面缩放比例，80%~130% 的 5% 档位（见 [snapUiScale]）。
     *
     * 1.0f = 100% 系统默认，整体放大缩小界面（布局尺寸和文字一起，
     * 见 MainActivity 里的 Density.scale）。老数据里的旧四档值直接兼容。
     */
    val uiScale: Float = 1.0f,
    /** 是否已经走过首次的「提醒设置」引导。 */
    val setupGuideShown: Boolean = false,
    /** 用户选择了不再提示提醒相关的系统设置。 */
    val healthBannerDismissed: Boolean = false,
    /** 上次成功导出备份的日期（ISO yyyy-MM-dd），null 表示从未备份。 */
    val lastBackupDate: String? = null,
    // 曾有 backupFolderUri 和 backupReminderDismissed。
    // 前者是授权文件夹的持久化 URI，后者是关闭备份横幅。
    // 备份横幅已删，这两个字段也没用了。老数据文件里残留的键会被忽略。
)
