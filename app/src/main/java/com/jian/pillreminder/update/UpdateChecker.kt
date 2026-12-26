package com.jian.pillreminder.update

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL

/**
 * 更新检查。
 *
 * 唯一职责：访问 GitHub Releases API 查最新版本，比对本机版本号。
 *
 * **隐私边界（对用户的承诺，改动前先看 README 同步）**：
 * - 只请求 [API_URL] 这一个地址（GitHub 公开 API）
 * - 不发送任何信息：无设备型号、无系统版本、无用药数据、无标识符。
 *   请求就是一条裸 GET，GitHub 只能看到发起方的 IP（和打开浏览器看
 *   Releases 页完全同一性质）
 * - 不申请持久化任何网络状态；结果只留在内存里，App 退出即消失
 *
 * 之所以联网：用户不会主动去 Releases 页看，旧版本上已修复的提醒
 * 可靠性问题（厂商省电策略）会一直困扰他们。用"检查更新时访问一次
 * GitHub"换"用户能及时用上修复版"。
 */
object UpdateChecker {

    /** GitHub Releases 公开 API。与 README/关于页里的仓库地址同源。 */
    private const val API_URL = "https://api.github.com/repos/jiantous/anfu-pill-reminder/releases/latest"

    /** GitHub API 对匿名请求限流 60 次/小时/IP，超时都按"无更新"静默处理。 */
    private const val TIMEOUT_MILLIS = 8_000

    private const val USER_AGENT = "Anfu-PillReminder-UpdateCheck"

    /** 检查结果。 */
    sealed interface Result {
        /** 有新版本：latestTag 形如 "v1.1.22"，notes 是这一版的更新说明。 */
        data class UpdateAvailable(val latestTag: String, val notes: String) : Result
        /** 已是最新 / 网络不可达 / 限流 / 解析失败——统一静默，不打扰用户。 */
        data object UpToDate : Result
    }

    /**
     * 查一次最新版本。挂起函数，调用方自管协程；失败永不抛异常
     * （更新检查的任何故障都不该影响 App 正常使用）。
     *
     * @param currentVersionName 本机 versionName（如 "1.1.21"）
     */
    suspend fun check(currentVersionName: String): Result = withContext(Dispatchers.IO) {
        runCatching {
            val conn = URL(API_URL).openConnection() as HttpURLConnection
            try {
                conn.connectTimeout = TIMEOUT_MILLIS
                conn.readTimeout = TIMEOUT_MILLIS
                // GitHub API 要求 UA；带上 App 标识便于区分流量来源
                conn.setRequestProperty("User-Agent", USER_AGENT)
                conn.setRequestProperty("Accept", "application/vnd.github+json")
                if (conn.responseCode != 200) return@withContext Result.UpToDate

                val body = conn.inputStream.bufferedReader().use { it.readText() }
                val json = JSONObject(body)
                val tag = json.optString("tag_name")
                val notes = json.optString("body")
                if (tag.isBlank()) return@withContext Result.UpToDate

                val latest = normalize(tag)
                if (latest.isNotEmpty() && latest != normalize(currentVersionName)) {
                    Result.UpdateAvailable(tag, notes.trim())
                } else {
                    Result.UpToDate
                }
            } finally {
                conn.disconnect()
            }
        }.getOrDefault(Result.UpToDate)
    }

    /** "v1.1.22" / "1.1.22" → "1.1.22"。解析不了返回空串（按无更新处理）。 */
    private fun normalize(tag: String): String {
        var v = tag.trim()
        if (v.startsWith("v") || v.startsWith("V")) v = v.substring(1)
        // 只认 x.y.z 形态，防止拿 commit sha 之类的 tag 误判成版本
        return if (Regex("^\\d+\\.\\d+\\.\\d+$").matches(v)) v else ""
    }

    /** 单元测试入口：版本号比较逻辑。 */
    fun normalizeForTest(tag: String): String = normalize(tag)
}
