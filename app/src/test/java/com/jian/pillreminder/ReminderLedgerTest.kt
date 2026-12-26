package com.jian.pillreminder

import com.jian.pillreminder.data.TimeOfDay
import com.jian.pillreminder.notify.Reminders
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 已排闹钟台账的编解码。
 *
 * 这份台账是"改了服药时间后旧时间还会响一次"那个 bug 的修复核心：
 * 取消闹钟必须用当初排进去的时刻算 requestCode。台账读错就等于没修。
 */
class ReminderLedgerTest {

    @Test
    fun `编码后再解码得到原始时刻`() {
        val times = listOf(TimeOfDay(8, 0), TimeOfDay(13, 30), TimeOfDay(20, 5))
        val decoded = Reminders.decodeTimes(Reminders.encodeTimes(times, 3))
        assertEquals(times, decoded)
    }

    @Test
    fun `空列表编码为空串_解码回空列表`() {
        assertEquals("", Reminders.encodeTimes(emptyList(), 3))
        assertTrue(Reminders.decodeTimes("").isEmpty())
    }

    @Test
    fun `台账缺失时解码为空_不抛异常`() {
        assertTrue(Reminders.decodeTimes(null).isEmpty())
        assertTrue(Reminders.decodeTimes("   ").isEmpty())
    }

    @Test
    fun `午夜零点能正确往返`() {
        // 0:0 容易被"空值"逻辑误吞
        val times = listOf(TimeOfDay(0, 0))
        assertEquals(times, Reminders.decodeTimes(Reminders.encodeTimes(times, 3)))
    }

    @Test
    fun `旧格式台账能被读取_升级不丢时刻`() {
        // v1.1.21- 的格式没有 |dayCount 后缀，升级后第一次 rescheduleAll 靠它取消旧闹钟
        assertEquals(
            listOf(TimeOfDay(8, 0), TimeOfDay(20, 30)),
            Reminders.decodeTimes("8:0,20:30")
        )
    }

    @Test
    fun `脏数据被跳过而不是让整条台账失效`() {
        // 只丢掉坏的那一项，其余照常取消，否则一条脏数据会让所有旧闹钟都取消不掉
        val decoded = Reminders.decodeTimes("8:0|3,坏数据,20:30|3,99:99|3,7:")
        assertEquals(listOf(TimeOfDay(8, 0), TimeOfDay(20, 30)), decoded)
    }

    @Test
    fun `越界时刻被拒绝`() {
        assertTrue(Reminders.decodeTimes("24:00|3").isEmpty())
        assertTrue(Reminders.decodeTimes("12:60|3").isEmpty())
        assertTrue(Reminders.decodeTimes("-1:30|3").isEmpty())
    }
}

/**
 * 冗余排闹钟（D 方案）的 requestCode 编码。
 *
 * 每个时刻 3 个槽（dayOffset 0/1/2），加上延后槽、恢复槽，全部互不碰撞是
 * "取消得掉、不会互相覆盖"的前提。这里对碰撞性质做暴力验证。
 */
class RedundantRequestCodeTest {

    private fun codes(medId: String, time: TimeOfDay) =
        (0 until Reminders.REDUNDANT_DAYS).map { Reminders.requestCodeForTest(medId, time, it) }

    @Test
    fun `同一时刻的三个冗余槽互不碰撞`() {
        for (medId in listOf("med-a", "med-b", "x".repeat(36))) {
            for (minute in listOf(0, 720, 1439)) {
                val t = TimeOfDay(minute / 60, minute % 60)
                assertEquals(3, codes(medId, t).distinct().size)
            }
        }
    }

    @Test
    fun `同一药不同时刻的所有槽位互不碰撞`() {
        // 一个药最多十几个时刻 × 3 槽，全放一起必须唯一
        val medId = "collision-test"
        val all = (0 until 24).flatMap { h ->
            listOf(TimeOfDay(h, 0), TimeOfDay(h, 30)).flatMap { t -> codes(medId, t) }
        }
        assertEquals(all.size, all.distinct().size)
    }

    @Test
    fun `延后槽不撞任何常规槽`() {
        for (medId in listOf("a", "med-xyz")) {
            for (minute in 0..1439 step 7) {
                val t = TimeOfDay(minute / 60, minute % 60)
                val deferred = Reminders.deferredRequestCodeForTest(medId, t)
                // 不撞这一时刻的 3 个冗余槽
                codes(medId, t).forEach { assertNotEquals(it, deferred) }
                // 也不撞同药其他任何时刻的任何槽（槽位式隔离的全量验证）
                for (other in 0..1439 step 13) {
                    val ot = TimeOfDay(other / 60, other % 60)
                    codes(medId, ot).forEach { assertNotEquals(it, deferred) }
                }
            }
        }
    }

    @Test
    fun `恢复槽不撞任何常规槽和延后槽`() {
        for (medId in listOf("a", "med-resume")) {
            val resume = Reminders.resumeRequestCodeForTest(medId)
            for (minute in 0..1439 step 11) {
                val t = TimeOfDay(minute / 60, minute % 60)
                codes(medId, t).forEach { assertNotEquals(it, resume) }
                assertNotEquals(Reminders.deferredRequestCodeForTest(medId, t), resume)
            }
        }
    }

    @Test
    fun `新编码不撞旧编码`() {
        // 升级窗口期：系统里同时存在新（3 槽）和旧（单槽）闹钟，槽位必须分域，
        // 否则 rescheduleAll 排新闹钟时会覆盖旧闹钟的 PendingIntent，旧闹钟泄漏
        for (medId in listOf("a", "med-legacy-coexist")) {
            for (minute in 0..1439 step 11) {
                val t = TimeOfDay(minute / 60, minute % 60)
                val legacy = Reminders.legacyRequestCodeForTest(medId, t)
                codes(medId, t).forEach { assertNotEquals(it, legacy) }
            }
        }
    }
}
