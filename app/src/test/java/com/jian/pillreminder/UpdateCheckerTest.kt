package com.jian.pillreminder

import com.jian.pillreminder.update.UpdateChecker
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * 更新检查的版本号解析。
 *
 * 比较逻辑依赖 normalize 把 tag 转成干净的 x.y.z：解析错会把非版本 tag
 * 误判成"有新版"（给用户弹假更新卡），或把真新版误判成无更新。
 */
class UpdateCheckerTest {

    @Test
    fun `标准 tag 去掉 v 前缀`() {
        assertEquals("1.1.22", UpdateChecker.normalizeForTest("v1.1.22"))
        assertEquals("1.1.22", UpdateChecker.normalizeForTest("V1.1.22"))
        assertEquals("1.1.22", UpdateChecker.normalizeForTest("1.1.22"))
    }

    @Test
    fun `前后空白被容忍`() {
        assertEquals("2.0.0", UpdateChecker.normalizeForTest(" v2.0.0 "))
    }

    @Test
    fun `非版本 tag 判为无效_不会误弹更新卡`() {
        // 拿 commit sha / 日期 / 随意命名的 tag 发布时，不能当成版本号
        assertEquals("", UpdateChecker.normalizeForTest("nightly-20260101"))
        assertEquals("", UpdateChecker.normalizeForTest("a1b2c3d"))
        assertEquals("", UpdateChecker.normalizeForTest("v1.2"))
        assertEquals("", UpdateChecker.normalizeForTest("v1.2.3.4"))
        assertEquals("", UpdateChecker.normalizeForTest(""))
        assertEquals("", UpdateChecker.normalizeForTest("latest"))
    }
}
