package com.jian.pillreminder.notify

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import com.jian.pillreminder.data.DoseStatus
import com.jian.pillreminder.data.MedRepository
import com.jian.pillreminder.data.TimeOfDay
import com.jian.pillreminder.domain.ScheduleEngine
import java.time.LocalDate

/**
 * 处理三类广播：
 *  - 闹钟到点（ACTION_FIRE）→ 弹通知，并把该时刻的下一次闹钟排上
 *  - 通知栏按钮（TAKEN / SNOOZE / SKIP）
 *  - 开机 / 时间变更 → 重排所有闹钟
 */
class ReminderReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent) {
        android.util.Log.i("PillReceiver", "收到广播: ${intent.action}")
        val repo = MedRepository.get(context)

        when (intent.action) {
            Intent.ACTION_BOOT_COMPLETED,
            Intent.ACTION_TIME_CHANGED,
            Intent.ACTION_TIMEZONE_CHANGED,
            "android.intent.action.QUICKBOOT_POWERON",
            "android.app.action.SCHEDULE_EXACT_ALARM_PERMISSION_STATE_CHANGED",
            ReminderWatchdog.ACTION_WATCHDOG -> {
                // 先自排下一个守护（链式：不等 rescheduleAll 兜底），
                // 再全量重排。顺序不能反：rescheduleAll 里如果出错，
                // 守护链也不能断
                ReminderWatchdog.schedule(context)
                Reminders.ensureChannels(context)
                Reminders.rescheduleAll(context)
                return
            }
        }

        val medId = intent.getStringExtra(Reminders.EXTRA_MED_ID) ?: return

        // 恢复提醒不带时刻 extras，单独处理
        if (intent.action == Reminders.ACTION_RESUME) {
            val med = repo.data.value.medications.firstOrNull { it.id == medId }
            if (med == null) {
                Reminders.cancelResume(context, medId)
                return
            }
            // 恢复日当天若仍在暂停期（用户中途又延长了暂停），不发
            if (ScheduleEngine.isPausedNow(med)) {
                android.util.Log.i("PillReceiver", "${med.name} 仍在暂停期，恢复提醒跳过")
                return
            }
            Reminders.showResumeNotification(context, med)
            return
        }

        val date = intent.getStringExtra(Reminders.EXTRA_DATE) ?: LocalDate.now().toString()
        val hour = intent.getIntExtra(Reminders.EXTRA_HOUR, -1)
        val minute = intent.getIntExtra(Reminders.EXTRA_MINUTE, -1)
        if (hour < 0 || minute < 0) return
        val time = TimeOfDay(hour, minute)

        val med = repo.data.value.medications.firstOrNull { it.id == medId }
        if (med == null) {
            // 药已经被删了（或被导入的备份覆盖掉了）。此时通知可能还挂在通知栏，
            // 直接 return 会让用户点「已服用」毫无反应，看起来像卡死。
            // 所以这里主动收掉通知并清理掉它残留的闹钟。
            android.util.Log.w("PillReceiver", "药品已不存在 id=$medId，收掉残留通知")
            Reminders.dismissDoseNotification(context, medId, time)
            Reminders.cancelFor(context, medId)
            return
        }

        when (intent.action) {
            Reminders.ACTION_FIRE -> {
                // 这次响铃可能来自延后闹钟，记录已经用掉了，清掉免得被重复重排。
                // 同步落盘：onReceive 返回后进程可能立刻被回收。
                repo.removeDeferredReminder(medId, date, time, syncWrite = true)

                val doseDate = runCatching { LocalDate.parse(date) }.getOrNull() ?: LocalDate.now()

                // 已经在 App 里打过卡（提前吃/跳过），不该再弹通知。
                // 常见场景：用户 8 点就把 9 点那顿吃了，9 点到时再响铃会让人困惑。
                if (repo.data.value.logs.any {
                    it.medicationId == medId && it.date == date &&
                    it.time == time && it.status != DoseStatus.PENDING
                }) {
                    android.util.Log.i("PillReceiver", "${med.name} 已在 ${date} ${time.format()} 处理好，跳过提醒")
                    Reminders.scheduleFor(context, med)
                    return
                }

                // 兜底：暂停期内不该响。正常流程里 scheduleFor 不会排暂停中的药，
                // 但用户可能在闹钟已排好之后才点暂停，那个闹钟仍在系统里。
                if (ScheduleEngine.isPausedOn(med, doseDate)) {
                    android.util.Log.i("PillReceiver", "${med.name} 在暂停期内，不提醒")
                    Reminders.scheduleFor(context, med)
                    return
                }

                Reminders.showDoseNotification(context, med, time, date)
                // 排下一次：闹钟是一次性的，触发后必须重排
                Reminders.scheduleFor(context, med)
            }

            Reminders.ACTION_TAKEN -> {
                // 打卡前先取库存快照：续药提醒按"跨越阈值"判定，扣完再读就拿不到旧值了
                val stockBefore = med.stockRemaining
                repo.logDose(medId, date, time, DoseStatus.TAKEN, System.currentTimeMillis(), syncWrite = true)
                Reminders.clearDoseOutcome(context, medId, date, time)
                checkStock(context, medId, stockBefore)
            }

            Reminders.ACTION_SKIP -> {
                repo.logDose(medId, date, time, DoseStatus.SKIPPED, System.currentTimeMillis(), syncWrite = true)
                Reminders.clearDoseOutcome(context, medId, date, time)
            }

            Reminders.ACTION_SNOOZE -> {
                Reminders.snooze(context, med, time, date, repo.data.value.snoozeMinutes)
                Reminders.dismissDoseNotification(context, medId, time)
            }
        }
    }

    /**
     * 扣减库存后判断要不要提醒续药——按"跨越阈值"判定
     * （见 [Reminders.shouldStockAlert]）：库存已经见底后每次打卡
     * 不再重复弹通知，补药回抬后再次跌破会重新提醒。
     */
    private fun checkStock(context: Context, medId: String, stockBefore: Double?) {
        val med = MedRepository.get(context).data.value.medications.firstOrNull { it.id == medId } ?: return
        val stockAfter = med.stockRemaining ?: return
        if (stockBefore == null) return
        if (Reminders.shouldStockAlert(stockBefore, stockAfter, med.stockThreshold)) {
            Reminders.showStockAlert(context, med)
        }
    }
}
