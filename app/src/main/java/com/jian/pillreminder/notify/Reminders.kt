package com.jian.pillreminder.notify

import android.Manifest
import android.annotation.SuppressLint
import android.app.AlarmManager
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.media.AudioAttributes
import android.media.AudioManager
import android.media.RingtoneManager
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import com.jian.pillreminder.MainActivity
import com.jian.pillreminder.R
import com.jian.pillreminder.data.DeferredReminder
import com.jian.pillreminder.data.MedRepository
import com.jian.pillreminder.data.Medication
import com.jian.pillreminder.data.TimeOfDay
import com.jian.pillreminder.domain.ScheduleEngine
import java.math.BigDecimal
import java.time.LocalDateTime

object Reminders {

    private const val TAG = "PillReminders"

    /**
     * 服药提醒通道。
     *
     * 带版本后缀是因为通道一旦创建，声音/免打扰绕行这类属性就无法再由 App 修改，
     * 只能新建一个通道：
     * - v1：CATEGORY_REMINDER + 默认通知音，系统免打扰下会被静音——晚间那次药
     *   恰好撞在很多人的免打扰时段里。v2 改用闹钟音频属性并申请绕过免打扰，
     *   语义上也更对：这本来就是闹钟。
     * - v2 → v3：曾支持自选铃声（id 动态化方案），因厂商 ROM 渠道行为差异
     *   与维护成本，1.1.19 起移除该功能，回到固定 id + 系统默认闹钟铃声。
     *   想换提醒声的用户可去系统通知设置里对「服药提醒」渠道自行调整。
     */
    const val CHANNEL_DOSE = "dose_reminders_v3"
    private const val CHANNEL_DOSE_LEGACY = "dose_reminders"
    private const val CHANNEL_DOSE_LEGACY_V2 = "dose_reminders_v2"
    private const val CHANNEL_DOSE_PREFIX = "dose_reminders_"
    const val CHANNEL_STOCK = "stock_alerts"

    const val EXTRA_MED_ID = "med_id"
    const val EXTRA_DATE = "dose_date"
    const val EXTRA_HOUR = "dose_hour"
    const val EXTRA_MINUTE = "dose_minute"

    const val ACTION_FIRE = "com.jian.pillreminder.FIRE"
    const val ACTION_TAKEN = "com.jian.pillreminder.TAKEN"
    const val ACTION_SNOOZE = "com.jian.pillreminder.SNOOZE"
    const val ACTION_SKIP = "com.jian.pillreminder.SKIP"
    /** 暂停到期、今天恢复用药的提醒。 */
    const val ACTION_RESUME = "com.jian.pillreminder.RESUME"

    fun ensureChannels(context: Context) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        val nm = context.getSystemService(NotificationManager::class.java) ?: return

        val dose = NotificationChannel(
            CHANNEL_DOSE,
            "服药提醒",
            NotificationManager.IMPORTANCE_HIGH
        ).apply {
            description = "到点提醒你吃药。按闹钟处理，开启免打扰时也会响。"
            enableVibration(true)
            vibrationPattern = longArrayOf(0, 350, 250, 350)
            // 用闹钟音频属性 + 系统默认闹钟铃声：闹钟类通知在免打扰下默认放行，
            // 而普通提醒类会被静音，晚间那次药最容易因此漏掉。
            setSound(
                RingtoneManager.getDefaultUri(RingtoneManager.TYPE_ALARM),
                AudioAttributes.Builder()
                    .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                    .setUsage(AudioAttributes.USAGE_ALARM)
                    .build()
            )
            // 申请绕过免打扰。系统只在用户授予「免打扰权限」后才真正生效，
            // 没授予时设置无效但不会报错，正常提醒不受影响。
            setBypassDnd(true)
            lockscreenVisibility = Notification.VISIBILITY_PUBLIC
        }
        val stock = NotificationChannel(
            CHANNEL_STOCK,
            "库存不足提醒",
            NotificationManager.IMPORTANCE_DEFAULT
        ).apply { description = "药快吃完时提醒续药" }

        nm.createNotificationChannel(dose)
        nm.createNotificationChannel(stock)

        // 清理历史版本与内测版残留的旧通道，否则系统通知设置里会
        // 并列多个"服药提醒"让人困惑：
        // - v1 (dose_reminders) / v2 (dose_reminders_v2)：历代正式版
        // - dose_reminders_<hash> / dose_reminders_default：1.1.19 内测期间
        //   的动态 id 方案（铃声哈希编入渠道 id），正式版已回固定 v3
        // 按前缀统一收掉，v3 本身（也是该前缀）排除在外。
        nm.notificationChannels
            .filter { it.id.startsWith(CHANNEL_DOSE_PREFIX) && it.id != CHANNEL_DOSE }
            .forEach { runCatching { nm.deleteNotificationChannel(it.id) } }
        runCatching { nm.deleteNotificationChannel(CHANNEL_DOSE_LEGACY) }
        runCatching { nm.deleteNotificationChannel(CHANNEL_DOSE_LEGACY_V2) }
    }

    fun hasNotificationPermission(context: Context): Boolean =
        Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU ||
            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) ==
            PackageManager.PERMISSION_GRANTED

    fun canScheduleExact(context: Context): Boolean {
        val am = context.getSystemService(AlarmManager::class.java) ?: return false
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) am.canScheduleExactAlarms() else true
    }

    /**
     * 稳定的 requestCode：同一药同一时刻的同一偏移日始终映射到同一个闹钟。
     *
     * 冗余排闹钟（D 方案）：每个时刻不是只排"下一次"，而是排**未来 3 天**各一只
     * （dayOffset 0/1/2）。单只被 ROM 吞掉不再断链——三只里只要任一只成功触发，
     * 接收端 rescheduleFor 会把未来 3 天重新补满。编码 = 旧编码 * 8 + dayOffset，
     * 低 3 位放偏移日，乘 8 后哈希仍均匀分布，同药同时刻的三个槽互不碰撞。
     */
    private fun requestCode(medId: String, time: TimeOfDay, dayOffset: Int = 0): Int =
        ((medId.hashCode() * 31 + time.minutesOfDay) * 8 + dayOffset) and 0x0FFFFFFF

    /**
     * 旧版（v1.1.21 及以前）的单槽编码。只在升级后第一次 rescheduleAll 时
     * 用于取消残留在系统里的旧闹钟——旧闹钟不取消会照响一次且无法被新台账管理。
     * 台账迁移到新格式后此函数不再有匹配对象，自然失效，但保留以清存量。
     */
    private fun legacyRequestCode(medId: String, time: TimeOfDay): Int =
        (medId.hashCode() * 31 + time.minutesOfDay) and 0x0FFFFFFF

    // ---- 测试入口：编码碰撞性质的暴力验证（RedundantRequestCodeTest）----
    fun requestCodeForTest(medId: String, time: TimeOfDay, dayOffset: Int): Int =
        requestCode(medId, time, dayOffset)

    fun legacyRequestCodeForTest(medId: String, time: TimeOfDay): Int =
        legacyRequestCode(medId, time)

    fun deferredRequestCodeForTest(medId: String, time: TimeOfDay): Int =
        deferredRequestCode(medId, time)

    fun resumeRequestCodeForTest(medId: String): Int = resumeRequestCode(medId)

    /**
     * 延后提醒（稍后提醒 / 临时改时间）的闹钟槽位：低 3 位取 3。
     *
     * 必须和常规槽位分开：常规闹钟和延后闹钟的 action 都是 [ACTION_FIRE]，
     * 而 PendingIntent 的相等性判断（Intent.filterEquals）**不看 extras**，
     * 只看 requestCode 和组件。同一个 requestCode 会让延后闹钟直接覆盖掉
     * 常规闹钟（或反过来）。
     *
     * 槽位式隔离是结构性的：常规槽是 (base+min)*8+d（d∈0..2），延后槽是
     * (base+min)*8+3，相等要求 min*8+(d−3)=0，无解——同一药内任何时刻的
     * 任何偏移日都不会撞。旧版用 xor 0x5A5A 掩码（最小异或距离 9638 > 1439），
     * 但冗余编码把同药槽位差放大到 11514 后该论证失效（v1.1.22 自查发现），
     * 故改为槽位式。
     */
    private fun deferredRequestCode(medId: String, time: TimeOfDay): Int =
        ((medId.hashCode() * 31 + time.minutesOfDay) * 8 + 3) and 0x0FFFFFFF

    /**
     * 旧版（v1.1.21-）延后槽编码（旧常规 xor 0x5A5A）。升级清理用：
     * 升级时若有排队中的「稍后提醒/临时改时间」闹钟，得按旧编码才取消得掉。
     */
    private fun legacyDeferredRequestCode(medId: String, time: TimeOfDay): Int =
        legacyRequestCode(medId, time) xor 0x5A5A

    // ---- 已排闹钟的台账 ----
    //
    // requestCode 由「药 id + 时刻」算出，所以取消闹钟必须用"当初排进去的时刻"，
    // 用改完之后的 times 算不出旧闹钟的 requestCode，旧时间照样会响一次。
    // 这份台账是设备本地状态（换手机后闹钟自然不存在），故存 SharedPreferences
    // 而不是 Medication 字段——否则会跟着备份文件跑到新手机上。

    private const val PREFS = "reminder_alarms"

    /** 每个时刻同时排的未来闹钟只数（冗余排闹钟，见 [requestCode]）。 */
    const val REDUNDANT_DAYS = 3

    private fun prefs(context: Context) =
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    /**
     * 台账的存储格式："8:0|3,20:30|3"（时刻|冗余天数）。抽成纯函数便于单元测试。
     * 旧格式 "8:0,20:30"（无 |）按 1 天解析——升级后第一次 rescheduleAll
     * 会按新格式重写，同时用 [legacyRequestCode] 清掉旧闹钟。
     */
    internal fun encodeTimes(times: List<TimeOfDay>, dayCount: Int): String =
        times.joinToString(",") { "${it.hour}:${it.minute}|$dayCount" }

    /** 兼容旧格式：返回时刻列表（丢弃天数信息）。 */
    internal fun decodeTimes(raw: String?): List<TimeOfDay> {
        if (raw.isNullOrBlank()) return emptyList()
        return raw.split(",").mapNotNull { token ->
            val timePart = token.substringBefore("|")
            val parts = timePart.split(":")
            val h = parts.getOrNull(0)?.trim()?.toIntOrNull()
            val m = parts.getOrNull(1)?.trim()?.toIntOrNull()
            if (h != null && m != null && h in 0..23 && m in 0..59) TimeOfDay(h, m) else null
        }
    }

    /** 读出某药当前已排进系统的时刻。 */
    private fun scheduledTimes(context: Context, medId: String): List<TimeOfDay> =
        decodeTimes(prefs(context).getString(medId, null))

    private fun setScheduledTimes(context: Context, medId: String, times: List<TimeOfDay>) {
        val editor = prefs(context).edit()
        if (times.isEmpty()) editor.remove(medId)
        else editor.putString(medId, encodeTimes(times, REDUNDANT_DAYS))
        // 用 commit 而非 apply：排闹钟常发生在 BroadcastReceiver 里，
        // 台账没落盘就丢了会重新出现"旧闹钟取消不掉"的问题。文件很小，开销可忽略。
        editor.commit()
    }

    private fun fireIntent(context: Context, med: Medication, time: TimeOfDay, date: String) =
        Intent(context, ReminderReceiver::class.java).apply {
            action = ACTION_FIRE
            putExtra(EXTRA_MED_ID, med.id)
            putExtra(EXTRA_DATE, date)
            putExtra(EXTRA_HOUR, time.hour)
            putExtra(EXTRA_MINUTE, time.minute)
        }

    /**
     * 为一种药的所有时刻安排未来 [REDUNDANT_DAYS] 天的闹钟。
     *
     * 每个时刻找它的下一次发生日，从那天起连续排出 3 天各一只（不是每 24h 一只，
     * 而是按排程逐日找发生日——隔天/每周药自动跳过不发生的日子）。接收端任一
     * 只触发后调 [scheduleFor] 重排，又补满 3 天。单只被 ROM 吞掉不断链。
     */
    fun scheduleFor(context: Context, med: Medication) {
        val am = context.getSystemService(AlarmManager::class.java) ?: return
        // 先按台账清掉旧闹钟（可能包含已被用户删掉的时刻）
        cancelFor(context, med)
        if (!med.remindersEnabled || med.archived || med.isSample) return

        val scheduled = mutableListOf<TimeOfDay>()
        val now = LocalDateTime.now()
        // 被「临时改时间」挪走的某次不排常规槽——它的新时刻已由延后槽负责。
        // 不跳过的话，改完时间回一次前台（rescheduleAll），原时刻的常规闹钟就复活了，
        // 又回到"原时刻照响 + 新时刻记录被误删"的老 bug。
        val overrides = MedRepository.get(context).data.value.doseOverrides
            .filter { it.medicationId == med.id }
        for (time in med.times) {
            val single = med.copy(times = listOf(time))
            // 逐日找发生日，收集未来 REDUNDANT_DAYS 个
            val occurrences = mutableListOf<LocalDateTime>()
            var cursor = now
            while (occurrences.size < REDUNDANT_DAYS) {
                val next = ScheduleEngine.nextOccurrence(single, cursor) ?: break
                occurrences += next
                cursor = next // 从这个发生日之后继续找下一个
            }
            if (occurrences.isEmpty()) continue
            var anyOk = false
            occurrences.forEachIndexed { dayOffset, occurrence ->
                val dateStr = occurrence.toLocalDate().toString()
                // 这一天的那次已被挪走 → 该槽不排（延后槽负责），其余日子照排
                if (overrides.any { it.date == dateStr && it.originalTime == time }) return@forEachIndexed
                val triggerAt = ScheduleEngine.toEpochMillis(occurrence)
                val pi = PendingIntent.getBroadcast(
                    context,
                    requestCode(med.id, time, dayOffset),
                    fireIntent(context, med, time, dateStr),
                    PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
                )
                val ok = runCatching {
                    if (canScheduleExact(context)) {
                        am.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, triggerAt, pi)
                    } else {
                        am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, triggerAt, pi)
                    }
                }.isSuccess
                if (ok) anyOk = true
            }
            if (anyOk) scheduled += time
        }
        setScheduledTimes(context, med.id, scheduled)
        // 撤掉延后槽后立即原位重建，不把责任推给 rescheduleAll。
        // 否则 scheduleFor 的任何调用方（编辑/归档/暂停/广播触发）只要没跟跑
        // rescheduleAll，就会把正在排队的「稍后提醒 / 临时改时间」闹钟静默撤掉。
        rearmDeferredFor(context, med)
    }

    /**
     * 重建某种药的延后闹钟槽（稍后提醒 / 临时改时间）。
     *
     * [scheduleFor] 开头的 [cancelFor] 会把延后槽一起撤掉。旧设计靠
     * [rescheduleAll] 在回到前台 / 每 6 小时守护任务里重建，但 [scheduleFor]
     * 不少调用方（编辑保存、归档切换、暂停、广播触发）不跟跑 rescheduleAll，
     * 导致「稍后提醒」被静默撤掉、时机不可控。改成 scheduleFor 撤完立即原位重建，
     * 让「撤光 → 排常规 → 补齐延后」成为 scheduleFor 自身不变量。
     *
     * 不该响的药由 [armDeferred] 统一拦截，这里不做重复判断。
     */
    private fun rearmDeferredFor(context: Context, med: Medication) {
        val repo = MedRepository.get(context)
        val now = System.currentTimeMillis()
        // 已经过期（设备睡过头）的不再补——错过就是错过了，跟原设计一致。
        for (d in repo.data.value.deferredReminders) {
            if (d.medicationId != med.id) continue
            if (d.triggerAtMillis <= now) continue
            armDeferred(context, med, d.originalTime, d.date, d.triggerAtMillis)
        }
    }

    /**
     * 取消某药的全部闹钟。
     * 按台账里"当初排进去的时刻"取消，同时也覆盖 med.times，
     * 这样即使台账丢了（旧版本升级上来）也能尽量清干净。
     *
     * 除新编码的 3 个冗余槽外，还取消旧版（v1.1.21-）单槽编码的闹钟——
     * 升级安装后系统里仍挂着旧闹钟，不取消会照响一次且新台账管不到它。
     */
    fun cancelFor(context: Context, med: Medication) = cancelFor(context, med.id, med.times)

    fun cancelFor(context: Context, medId: String, alsoTimes: List<TimeOfDay> = emptyList()) {
        val am = context.getSystemService(AlarmManager::class.java) ?: return
        val targets = (scheduledTimes(context, medId) + alsoTimes).distinct()
        for (time in targets) {
            // 延后槽（稍后提醒 / 临时改时间）也要一起撤掉，否则会漏一个闹钟一直响。
            // 撤掉之后由 rescheduleAll 按 AppData.deferredReminders 重建——
            // 这就是延后提醒必须持久化的原因。
            val codes = buildList {
                for (day in 0 until REDUNDANT_DAYS) add(requestCode(medId, time, day))
                add(legacyRequestCode(medId, time)) // 旧版单槽残留
                add(deferredRequestCode(medId, time))
                add(legacyDeferredRequestCode(medId, time)) // 旧版延后槽残留
            }
            for (code in codes) {
                val pi = PendingIntent.getBroadcast(
                    context,
                    code,
                    Intent(context, ReminderReceiver::class.java).apply { action = ACTION_FIRE },
                    PendingIntent.FLAG_NO_CREATE or PendingIntent.FLAG_IMMUTABLE
                )
                if (pi != null) {
                    am.cancel(pi)
                    pi.cancel()
                }
            }
        }
        setScheduledTimes(context, medId, emptyList())
    }

    /** 重排全部药品的闹钟（开机后、时区变化后、数据变更后调用）。 */
    fun rescheduleAll(context: Context) {
        val repo = MedRepository.get(context)
        val data = repo.data.value
        val meds = data.medications
        // 台账里还留着、但药已经不存在了（被删/被导入覆盖）→ 清掉它的残留闹钟
        val liveIds = meds.map { it.id }.toSet()
        prefs(context).all.keys.filterNot { it in liveIds }.forEach { staleId ->
            cancelFor(context, staleId)
        }
        for (med in meds) scheduleFor(context, med)

        // scheduleFor 里的 cancelFor 会把延后槽一起撤掉，所以必须在它之后重建。
        // 没有这一步，「稍后提醒」和「临时改时间」在每次回到前台或每 6 小时守护任务
        // 跑过之后就会静默失效。
        val medsById = meds.associateBy { it.id }
        val now = System.currentTimeMillis()
        // 不该响的药由 armDeferred 自己拦（示例/已停用/关了提醒），这里不重复判断。
        for (d in data.deferredReminders) {
            if (d.triggerAtMillis <= now) continue
            val med = medsById[d.medicationId] ?: continue
            armDeferred(context, med, d.originalTime, d.date, d.triggerAtMillis)
        }

        // 暂停中的药，重建恢复闹钟——重启后或守护任务跑完都不丢。
        for (med in meds) {
            if (med.pausedUntil != null) scheduleResume(context, med, med.pausedUntil)
        }

        ReminderWatchdog.schedule(context)
    }

    /**
     * 延后指定分钟数再提醒一次，并把它记到数据里。
     *
     * 记账是必须的：[scheduleFor] 开头会无条件 [cancelFor]，而 [rescheduleAll]
     * 在每次回到前台和每 6 小时的守护任务里都跑。不记账的话，「稍后提醒」之后
     * 只要打开一次 App，那个闹钟就被静默清掉，重启同样丢——用户以为设了，其实没有。
     *
     * 从广播里调用，所以 [MedRepository.putDeferredReminder] 必须同步落盘。
     */
    fun snooze(context: Context, med: Medication, time: TimeOfDay, date: String, minutes: Int) {
        val triggerAt = System.currentTimeMillis() + minutes * 60_000L
        MedRepository.get(context).putDeferredReminder(
            DeferredReminder(med.id, date, time, triggerAt),
            syncWrite = true
        )
        armDeferred(context, med, time, date, triggerAt)
    }

    /**
     * 把某一次服药挪到今天的另一个时刻（临时改时间）。
     *
     * 注意 [time] 始终是**原定时刻**——它是这次服药的身份，DoseLog 与通知 id 都靠它。
     * 只有触发时间变了。
     *
     * 必须撤掉原时刻的常规闹钟槽：不撤的话，原时刻到点照响一次；且那次 FIRE 会按
     * （date, 原时刻）身份把这里的延后记录删掉——新时刻的提醒就被原时刻的闹钟
     * 亲手掐灭了。
     */
    fun rescheduleOneDose(
        context: Context,
        med: Medication,
        time: TimeOfDay,
        date: String,
        newTime: TimeOfDay
    ) {
        val doseDate = runCatching { java.time.LocalDate.parse(date) }.getOrNull()
            ?: java.time.LocalDate.now()
        val triggerAt = ScheduleEngine.toEpochMillis(
            LocalDateTime.of(doseDate, java.time.LocalTime.of(newTime.hour, newTime.minute))
        )
        val repo = MedRepository.get(context)
        repo.setDoseOverride(med.id, date, time, newTime)
        repo.putDeferredReminder(DeferredReminder(med.id, date, time, triggerAt))
        // 撤常规槽前先确认：这个时刻的槽位上挂的"下一次"恰好就是被改的这次
        // （scheduleFor 每个时刻只排一个闹钟）。槽里挂的是别的日子（比如改的是
        // 后天、槽里是明天）就不能撤——撤了会把没被改的那次误杀。
        val next = ScheduleEngine.nextOccurrence(med.copy(times = listOf(time)), LocalDateTime.now())
        if (next != null && next.toLocalDate() == doseDate) {
            cancelRegularSlot(context, med.id, time)
        }
        armDeferred(context, med, time, date, triggerAt)
    }

    /**
     * 撤销临时改时间，回到原定时刻。
     *
     * 撤销时原时刻的常规槽已在 [rescheduleOneDose] 里被撤掉，若原时刻还没过、
     * 撤掉延后槽后今天原时刻就不响了——所以要把常规槽排回来。
     * 走一遍 [scheduleFor] 让它按 nextOccurrence 自行判断（已过的时刻自然不会排）。
     */
    fun clearOneDoseReschedule(context: Context, med: Medication, time: TimeOfDay, date: String) {
        val repo = MedRepository.get(context)
        repo.setDoseOverride(med.id, date, time, null)
        repo.removeDeferredReminder(med.id, date, time)
        cancelDeferred(context, med.id, time)
        scheduleFor(context, med)
    }

    /** 撤掉某一次服药的常规闹钟槽（临时改时间后，原时刻不该再响）。含全部冗余槽。 */
    private fun cancelRegularSlot(context: Context, medId: String, time: TimeOfDay) {
        val am = context.getSystemService(AlarmManager::class.java) ?: return
        for (day in 0 until REDUNDANT_DAYS) {
            val pi = PendingIntent.getBroadcast(
                context,
                requestCode(medId, time, day),
                Intent(context, ReminderReceiver::class.java).apply { action = ACTION_FIRE },
                PendingIntent.FLAG_NO_CREATE or PendingIntent.FLAG_IMMUTABLE
            )
            if (pi != null) {
                am.cancel(pi)
                pi.cancel()
            }
        }
    }

    /**
     * 把一个延后提醒真正排进系统。已过期的直接跳过。
     *
     * **不该响的药在这里统一拦掉**。[scheduleFor] 和 [rescheduleAll] 各自都有这组
     * 守卫，但 [snooze] 和 [rescheduleOneDose] 是直接进来的——守卫只写在那两处的话，
     * 示例药会排出真闹钟（`isSample` 的全部意义就是"不会真的提醒"），已停用或关了
     * 提醒的药也会因为用户挪一次时间就复活。这里是所有延后闹钟的唯一出口，
     * 放这一处即可覆盖全部入口。
     */
    private fun armDeferred(
        context: Context,
        med: Medication,
        time: TimeOfDay,
        date: String,
        triggerAtMillis: Long
    ) {
        if (triggerAtMillis <= System.currentTimeMillis()) return
        if (med.isSample || med.archived || !med.remindersEnabled) return
        // 暂停期不排：改时间/稍后提醒后又设了暂停，延后闹钟不该在暂停期复活。
        // 即便漏排，到点时 Receiver 的 isPausedOn 兜底也会拦，这里只是提前拦下。
        if (ScheduleEngine.isPausedNow(med)) return
        val am = context.getSystemService(AlarmManager::class.java) ?: return
        val pi = PendingIntent.getBroadcast(
            context,
            deferredRequestCode(med.id, time),
            fireIntent(context, med, time, date),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        runCatching {
            if (canScheduleExact(context)) {
                am.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, triggerAtMillis, pi)
            } else {
                am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, triggerAtMillis, pi)
            }
        }
    }

    /** 撤掉某次服药的延后闹钟（已服用/跳过之后就不该再响）。 */
    fun cancelDeferredFor(context: Context, medId: String, time: TimeOfDay) =
        cancelDeferred(context, medId, time)

    /**
     * 某次服药已经有结果（已服用/跳过）——收尾清理，三处调用点都要做全同一件事：
     * 台账里的延后记录、系统里排着的延后闹钟、通知栏上那条通知，一个都不能漏。
     *
     * 这原本在 ReminderReceiver 的 ACTION_TAKEN/ACTION_SKIP 和 MedViewModel.mark()
     * 里各写一遍，结果 MedViewModel 那份漏了撤延后闹钟——"稍后提醒排了 15 分钟后的
     * 闹钟，App 里点了已服用，15 分钟后还是响了"。收成一个函数，以后不会再有
     * 某条路径漏写一行的问题。
     */
    fun clearDoseOutcome(context: Context, medId: String, date: String, time: TimeOfDay) {
        MedRepository.get(context).removeDeferredReminder(medId, date, time, syncWrite = true)
        cancelDeferredFor(context, medId, time)
        dismissDoseNotification(context, medId, time)
    }

    private fun cancelDeferred(context: Context, medId: String, time: TimeOfDay) {
        val am = context.getSystemService(AlarmManager::class.java) ?: return
        for (code in listOf(deferredRequestCode(medId, time), legacyDeferredRequestCode(medId, time))) {
            val pi = PendingIntent.getBroadcast(
                context,
                code,
                Intent(context, ReminderReceiver::class.java).apply { action = ACTION_FIRE },
                PendingIntent.FLAG_NO_CREATE or PendingIntent.FLAG_IMMUTABLE
            )
            if (pi != null) {
                am.cancel(pi)
                pi.cancel()
            }
        }
    }

    // ---- 暂停恢复提醒 ----
    //
    // 暂停到期后是静默恢复的：[ScheduleEngine.isPausedOn] 一过 pausedUntil 当天，
    // 次日自动继续排闹钟。但用户未必知道"今天又开始要吃了"——尤其暂停跨度长时
    // （住院、出差），到恢复那天用户根本想不起来。所以暂停设定时，在恢复日当天
    // 早上排一个一次性闹钟，到点弹一条"今天恢复吃药"的通知。
    //
    // 恢复日 = pausedUntil 的次日。触发时刻固定 8:00：太早会扰人清梦，而各药首次
    // 时刻不一，挑一个稳妥的固定点比跟着某药走简单、也省一个闹钟槽。

    /**
     * 恢复闹钟的 requestCode：低 3 位取 5（槽位式隔离，见 [deferredRequestCode]）。
     * 恢复槽只取决于 medId（不挂时刻）。旧版编码（medId.hashCode()*31 xor 0x3C3C）
     * 保留 legacy 版本用于升级清理。
     */
    private fun resumeRequestCode(medId: String): Int =
        (medId.hashCode() * 31 * 8 + 5) and 0x0FFFFFFF

    private fun legacyResumeRequestCode(medId: String): Int =
        (medId.hashCode() * 31) xor 0x3C3C and 0x0FFFFFFF

    private fun resumeNotificationId(medId: String): Int = resumeRequestCode(medId)

    /**
     * 在 [pausedUntil] 的次日早上 8:00 排一个恢复提醒。已过期则不排。
     * [pausedUntil] 为 null（取消暂停）时撤掉已有的恢复闹钟。
     */
    fun scheduleResume(context: Context, med: Medication, pausedUntil: String?) {
        cancelResume(context, med.id)
        if (med.isSample || med.archived || !med.remindersEnabled) return
        val until = pausedUntil ?: return
        val endDate = runCatching { java.time.LocalDate.parse(until) }.getOrNull() ?: return
        val resumeDate = endDate.plusDays(1)
        val triggerAt = ScheduleEngine.toEpochMillis(
            LocalDateTime.of(resumeDate, java.time.LocalTime.of(8, 0))
        )
        if (triggerAt <= System.currentTimeMillis()) return
        val am = context.getSystemService(AlarmManager::class.java) ?: return
        val pi = PendingIntent.getBroadcast(
            context,
            resumeRequestCode(med.id),
            Intent(context, ReminderReceiver::class.java).apply {
                action = ACTION_RESUME
                putExtra(EXTRA_MED_ID, med.id)
            },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        runCatching {
            if (canScheduleExact(context)) {
                am.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, triggerAt, pi)
            } else {
                am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, triggerAt, pi)
            }
        }
    }

    /** 撤掉某药的恢复提醒闹钟和通知栏上的恢复通知（含旧版编码残留）。 */
    fun cancelResume(context: Context, medId: String) {
        val am = context.getSystemService(AlarmManager::class.java) ?: return
        for (code in listOf(resumeRequestCode(medId), legacyResumeRequestCode(medId))) {
            val pi = PendingIntent.getBroadcast(
                context,
                code,
                Intent(context, ReminderReceiver::class.java).apply { action = ACTION_RESUME },
                PendingIntent.FLAG_NO_CREATE or PendingIntent.FLAG_IMMUTABLE
            )
            if (pi != null) {
                am.cancel(pi)
                pi.cancel()
            }
        }
        // 通知 id：新旧编码各收一次（旧版升级时通知栏可能还挂着旧 id 的恢复通知）
        runCatching { NotificationManagerCompat.from(context).cancel(resumeNotificationId(medId)) }
        runCatching {
            NotificationManagerCompat.from(context).cancel(legacyResumeRequestCode(medId))
        }
    }

    /** 恢复闹钟到点时弹出"今天恢复用药"通知。 */
    // MissingPermission 是误报：函数开头已用 hasNotificationPermission 检查过，
    // Lint 无法跨函数推断，显式压掉。
    @SuppressLint("MissingPermission")
    fun showResumeNotification(context: Context, med: Medication) {
        ensureChannels(context)
        if (!hasNotificationPermission(context)) return
        val openApp = PendingIntent.getActivity(
            context, resumeNotificationId(med.id),
            Intent(context, MainActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
            },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val n = NotificationCompat.Builder(context, CHANNEL_DOSE)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle("今天恢复吃 ${med.name}")
            .setContentText("暂停已结束，按原计划继续")
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setCategory(NotificationCompat.CATEGORY_REMINDER)
            // 锁屏显示完整内容：通知对象自身 visibility 默认 PRIVATE（隐藏正文），
            // 会盖过渠道的 lockscreenVisibility——必须两个都设 PUBLIC
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
            .setAutoCancel(true)
            .setContentIntent(openApp)
            .build()
        runCatching {
            NotificationManagerCompat.from(context).notify(resumeNotificationId(med.id), n)
        }
    }

    /**
     * 服药通知的 id：只取「药 × 时刻」，不带 dayOffset——同一药同一时刻
     * 不管哪个冗余槽触发，通知都落在同一个 id 上（后到的覆盖先到的，
     * 表现为只弹一条），这是冗余闹钟不产生重复通知的天然保证。
     */
    private fun notificationId(medId: String, time: TimeOfDay): Int = requestCode(medId, time, 0)

    // 同 showResumeNotification：权限已在函数开头检查，压掉 Lint 误报。
    @SuppressLint("MissingPermission")
    fun showDoseNotification(context: Context, med: Medication, time: TimeOfDay, date: String) {
        ensureChannels(context)
        if (!hasNotificationPermission(context)) {
            android.util.Log.w(TAG, "没有通知权限，跳过提醒: ${med.name}")
            return
        }
        android.util.Log.i(TAG, "准备发送提醒: ${med.name} @ ${time.format()}")

        fun action(act: String, label: String, code: Int): NotificationCompat.Action {
            val i = Intent(context, ReminderReceiver::class.java).apply {
                action = act
                putExtra(EXTRA_MED_ID, med.id)
                putExtra(EXTRA_DATE, date)
                putExtra(EXTRA_HOUR, time.hour)
                putExtra(EXTRA_MINUTE, time.minute)
            }
            val pi = PendingIntent.getBroadcast(
                context, notificationId(med.id, time) xor code, i,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
            return NotificationCompat.Action.Builder(0, label, pi).build()
        }

        val openApp = PendingIntent.getActivity(
            context, notificationId(med.id, time),
            Intent(context, MainActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
            },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val dose = formatDosage(med.dosage) + med.unit
        val mealHint = if (med.mealRelation.label == "无要求") "" else " · ${med.mealRelation.label}"

        // 「提醒保留到打卡完成」：用 setAutoCancel(false) 实现——点通知本体进 App
        // 时不会顺手清掉提醒，避免"看了一眼就当吃过了"。
        //
        // **不要用 setOngoing(true) 来做这件事**：Android 把 FLAG_ONGOING_EVENT
        // 视为常驻型/服务型通知，锁屏上不展开正文（小米/澎湃实测：加了 ongoing
        // 锁屏就看不到药名，即使渠道 lockscreenVisibility 和 setVisibility 都是
        // PUBLIC 也一样）。而且 Android 14 起它本来就挡不住用户手划。
        // 所以 ongoing 语义只保留 setAutoCancel 这一个即可。
        // 兜底靠 ReminderWatchdog 的补发，不靠这一条通知赖着不走。
        val ongoing = MedRepository.get(context).data.value.ongoingNotification

        val n = NotificationCompat.Builder(context, CHANNEL_DOSE)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle("该吃 ${med.name} 了")
            .setContentText("${time.format()} · $dose$mealHint")
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            // ALARM 而非 REMINDER：REMINDER 类别在系统免打扰下会被拦掉
            .setCategory(NotificationCompat.CATEGORY_ALARM)
            // 锁屏显示完整内容（药名、剂量、时间）：通知对象自身 visibility 默认
            // PRIVATE（隐藏正文），会盖过渠道的 lockscreenVisibility——必须两个都设
            // PUBLIC，否则锁屏上只剩占位、看不到药名
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
            // 「提醒保留到打卡完成」：开启时 autoCancel=false，点通知本体进 App 不
            // 自动清掉提醒；关闭时才自动取消（见上方注释，不用 setOngoing）
            .setAutoCancel(!ongoing)
            .setContentIntent(openApp)
            // Android 8+ 声音以渠道为准，这里的 setSound 只对 API 24-25
            // （无渠道的老设备）生效，与渠道同用系统默认闹钟铃声。
            .setSound(
                RingtoneManager.getDefaultUri(RingtoneManager.TYPE_ALARM),
                AudioManager.STREAM_ALARM
            )
            .setVibrate(longArrayOf(0, 350, 250, 350))
            .addAction(action(ACTION_TAKEN, "已服用", 0x11))
            .addAction(action(ACTION_SNOOZE, "稍后提醒", 0x22))
            .addAction(action(ACTION_SKIP, "跳过", 0x33))
            .also { if (med.note.isNotBlank()) it.setStyle(NotificationCompat.BigTextStyle().bigText("$dose$mealHint\n${med.note}")) }
            .build()

        runCatching {
            NotificationManagerCompat.from(context).notify(notificationId(med.id, time), n)
        }.onFailure { android.util.Log.e(TAG, "发送服药通知失败: ${med.name}", it) }
    }

    fun dismissDoseNotification(context: Context, medId: String, time: TimeOfDay) {
        runCatching {
            NotificationManagerCompat.from(context).cancel(notificationId(medId, time))
        }
    }

    /**
     * 收掉某药所有还挂在通知栏上的通知（删除/停用药品时调用）。
     * 不收的话，用户点那条通知的「已服用」时 Receiver 查不到药，
     * 通知不消失也没反应，看起来像卡住了。
     */
    fun dismissAllFor(context: Context, med: Medication) {
        val nm = NotificationManagerCompat.from(context)
        // 台账里的时刻覆盖"排过但用户刚改掉"的情况，med.times 覆盖当前设置
        val times = (scheduledTimes(context, med.id) + med.times).distinct()
        for (time in times) {
            runCatching { nm.cancel(notificationId(med.id, time)) }
        }
        // 库存告警用的是另一个 id（与剂量通知分域，见 showStockAlert 处注释）
        runCatching { nm.cancel((med.id.hashCode() and 0x0FFFFFFF) xor 0x7A7A) }
    }

    /**
     * 续药提醒的触发判定。
     *
     * 旧版"扣完只要 <= 阈值就提醒"有两个毛病：库存扣到 0 后每次打卡都弹
     * 同样的通知（同 id 覆盖表现为"一直挂着甩不掉"）。纯"跨越阈值"
     * （充足→不足只弹一次）又有另一个毛病：库存本来就低于阈值的药
     * （比如装新版时剩 1 片、阈值 5），继续扣到 0 也永远不提醒。
     *
     * 规则合并两者：
     * - 跨越阈值（>阈值 扣到 ≤阈值）→ 提醒，之后同样的低库存不再重复弹；
     * - 库存降到 0（扣前 > 0、扣后 = 0）→ 提醒，"已经吃完了"值得单独说一次；
     * - 已经是 0 还在打卡（0 → 0）→ 不弹，重复通知没有信息量。
     * 补药回抬后再次跌破会自然重新触发，不需要额外状态。
     */
    fun shouldStockAlert(stockBefore: Double, stockAfter: Double, threshold: Double): Boolean {
        val crossedDown = stockBefore > threshold && stockAfter <= threshold
        val hitZero = stockBefore > 0.0 && stockAfter <= 0.0
        return crossedDown || hitZero
    }

    // 同 showResumeNotification：权限已在函数开头检查，压掉 Lint 误报。
    @SuppressLint("MissingPermission")
    fun showStockAlert(context: Context, med: Medication) {
        ensureChannels(context)
        if (!hasNotificationPermission(context)) return
        val remaining = med.stockRemaining ?: return

        val n = NotificationCompat.Builder(context, CHANNEL_STOCK)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle("${med.name} 快用完了")
            .setContentText("仅剩 ${formatDosage(remaining)}${med.unit}，记得续药")
            .setPriority(NotificationCompat.PRIORITY_DEFAULT)
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
            .setAutoCancel(true)
            .setContentIntent(
                PendingIntent.getActivity(
                    context, med.id.hashCode(),
                    Intent(context, MainActivity::class.java).apply {
                        flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
                    },
                    PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
                )
            )
            .build()

        runCatching {
            // 库存通知 id 加固定偏移（xor 0x7A7A）与剂量通知彻底分域：
            // 两者原本共享数值域，理论碰撞时剂量通知会覆盖库存通知（反之亦然），
            // dismissAllFor 也会误取消对方。0x7A7A 的位翻转保证两域不相交
            //（与延后槽 0x5A5A 的隔离同理）。
            NotificationManagerCompat.from(context).notify(
                (med.id.hashCode() and 0x0FFFFFFF) xor 0x7A7A, n
            )
        }
    }

    /**
     * 剂量/库存的统一显示格式。整数值不带小数点；小数原样保留。
     * 极小值（<0.001）Double.toString 会输出科学计数法（如 "1.0E-4"），
     * 进编辑页再被输入过滤一洗就损坏成别的数字，这里显式展开成普通小数。
     */
    fun formatDosage(v: Double): String = when {
        !v.isFinite() -> "0"
        v == v.toLong().toDouble() -> v.toLong().toString()
        kotlin.math.abs(v) >= 0.001 -> v.toString()
        else -> BigDecimal(v.toString()).stripTrailingZeros().toPlainString()
    }
}
