package com.jian.pillreminder.notify

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent

/**
 * 闹钟守护。
 *
 * 服药提醒用的是"一次性闹钟 + 响过之后再排下一次"，链式结构。
 * 即便有冗余排闹钟（[Reminders.REDUNDANT_DAYS]，单次被吞不断链），
 * 仍有一种故障它救不了：**全部闹钟被一次性清空**——用户在系统设置里
 * 误操作、部分 ROM 的清理工具批量杀闹钟。这时没有任何 FIRE 会触发，
 * 冗余也无从补起，只能靠这里的守护兜底重排。
 *
 * 所以守护额外挂一个周期闹钟，唯一职责是无条件 rescheduleAll()。
 *
 * 旧版用 setInexactRepeating（不精确重复闹钟）——MIUI/HyperOS 等厂商 ROM
 * 对它的延迟可达十几个小时甚至直接跳过，守护自己也在被掐（小米用户
 * "有时候有通知有时候没有"的根因之一）。改为**精确链式**：
 * setExactAndAllowWhileIdle + 每次触发时自排下一个。精确闹钟在
 * 各厂商的白名单通道里明显更可靠。
 */
object ReminderWatchdog {

    const val ACTION_WATCHDOG = "com.jian.pillreminder.WATCHDOG"

    private const val REQUEST_CODE = 0x7ED06

    /** 每 6 小时检查一次。频率再低会让链条断裂后的空窗期过长。 */
    private const val INTERVAL_MILLIS = AlarmManager.INTERVAL_HALF_DAY / 2

    private fun pendingIntent(context: Context, flags: Int): PendingIntent? =
        PendingIntent.getBroadcast(
            context,
            REQUEST_CODE,
            Intent(context, ReminderReceiver::class.java).apply { action = ACTION_WATCHDOG },
            flags or PendingIntent.FLAG_IMMUTABLE
        )

    /**
     * 挂上下一次守护闹钟（精确、AllowWhileIdle）。可以重复调用：
     * FLAG_UPDATE_CURRENT 覆盖同一个闹钟，不会越挂越多。
     *
     * 幂等性说明：每次触发后 Receiver 会调用本函数自排下一个；rescheduleAll
     * 也会顺带调它。两个入口指向同一个 requestCode，互相覆盖是安全的——
     * 覆盖只是重置计时，不会丢守护。
     */
    fun schedule(context: Context) {
        val am = context.getSystemService(AlarmManager::class.java) ?: return
        val pi = pendingIntent(context, PendingIntent.FLAG_UPDATE_CURRENT) ?: return
        runCatching {
            if (Reminders.canScheduleExact(context)) {
                am.setExactAndAllowWhileIdle(
                    AlarmManager.RTC_WAKEUP,
                    System.currentTimeMillis() + INTERVAL_MILLIS,
                    pi
                )
            } else {
                // 没有精确闹钟权限时退化为不精确——仍比 repeating 好，
                // 至少每次触发都会重新评估，不会积累漂移
                am.setAndAllowWhileIdle(
                    AlarmManager.RTC_WAKEUP,
                    System.currentTimeMillis() + INTERVAL_MILLIS,
                    pi
                )
            }
        }
    }
}
