package com.jian.pillreminder.data

import android.content.Context
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.serialization.json.Json
import java.io.File
import java.time.LocalDate

/**
 * 单文件 JSON 持久化。读写都在 IO 线程，UI 只观察 [data]。
 * 数据存在 App 私有目录，卸载 App 才会清除。
 */
class MedRepository private constructor(private val file: File) {

    private val json = Json {
        prettyPrint = true
        ignoreUnknownKeys = true
        encodeDefaults = true
    }
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    /**
     * 写盘用的锁。**同步和异步写必须争同一把锁**，否则等于没有互斥。
     * 用 Java 的对象锁而不是协程 Mutex：同步写来自 BroadcastReceiver，
     * 不在协程里，没法 withLock。
     */
    private val fileLock = Any()

    /**
     * 写盘序号。给每次异步写一个递增序号，落盘时只写"最新那一次"的快照。
     *
     * 不这么做，两个连续的异步写可能乱序落盘：旧快照最后盖盘，进程在被回收前
     * 没写完队列的话，重启就会读到丢数据的旧版本。服药提醒常见广播短进程，
     * 这个窗口不能赌。用 AtomicLong：当前 update 都由主线程发起，但原子自增
     * 让"以后有人从后台线程调"也不会分配出重复序号。
     */
    private val writeSeq = java.util.concurrent.atomic.AtomicLong(0L)

    /**
     * 读盘失败时置为 true，此后一切写操作都被拒绝。
     *
     * 用意是"宁可不保存，也不能覆盖"：磁盘上那份文件也许还能人工救回来，
     * 一旦被空数据盖掉就彻底没了。
     */
    @Volatile
    private var loadFailed = false

    private val _data = MutableStateFlow(AppData())
    val data: StateFlow<AppData> = _data.asStateFlow()

    /**
     * 读盘。**解析失败绝不能当成"全新安装"**——那会让后续任何一次写操作
     * 把空数据覆盖上去，用户的用药历史就永久没了。
     *
     * 所以这里分三种情况：
     *  1. 文件不存在 → 真的是全新安装，返回空数据，允许写盘。
     *  2. 文件存在且能解析 → 正常路径。
     *  3. 文件存在但解析失败 → **把原文件另存为 .corrupt 备份**，并进入
     *     只读保护模式（[loadFailed] = true），后续写操作全部拒绝，
     *     避免把坏数据的残骸也覆盖掉。用户至少还能从 .corrupt 里救回来。
     */
    private fun loadBlocking(): AppData {
        if (!file.exists() || file.length() == 0L) {
            // 全新安装：直接标成当前版本，不需要迁移
            return AppData(schemaVersion = CURRENT_SCHEMA)
        }
        return runCatching {
            pruneStale(migrate(json.decodeFromString<AppData>(file.readText())).withNormalizedDosages())
        }.getOrElse { err ->
            android.util.Log.e("PillRepo", "数据文件解析失败，进入只读保护模式", err)
            quarantineCorruptFile()
            loadFailed = true
            AppData(schemaVersion = CURRENT_SCHEMA)
        }
    }

    /**
     * 数据文件读不出来时，先留一份现场。
     *
     * 命名带时间戳，避免反复启动把上一份证据也盖掉——第一次失败那份才是
     * 最接近原始数据的。
     */
    private fun quarantineCorruptFile() {
        runCatching {
            val stamp = System.currentTimeMillis()
            val backup = File(file.parentFile, "${file.name}.corrupt.$stamp")
            file.copyTo(backup, overwrite = false)
            android.util.Log.w("PillRepo", "已保留损坏文件副本: ${backup.name}")
        }.onFailure { android.util.Log.e("PillRepo", "保留损坏文件副本失败", it) }
    }

    /**
     * 清掉过期的临时状态。每次启动都跑（不像 migrate 只跑一次）。
     *
     * 临时改时间和延后提醒都是单次的，只对某一天有效。不清理的话
     * 这两个列表会随使用无限增长，而且过期的延后提醒会在重排时被错误地重新排上。
     */
    private fun pruneStale(data: AppData, today: LocalDate = LocalDate.now()): AppData {
        // 昨天以前的临时改时间已经没有意义
        val keepFrom = today.minusDays(1).toString()
        val overrides = data.doseOverrides.filter { it.date >= keepFrom }
        // 触发时刻已过的延后提醒：要么已经响过，要么错过了，都不该再排
        val nowMillis = System.currentTimeMillis()
        val deferred = data.deferredReminders.filter { it.triggerAtMillis > nowMillis }

        if (overrides.size == data.doseOverrides.size &&
            deferred.size == data.deferredReminders.size
        ) {
            return data
        }
        val cleaned = data.copy(doseOverrides = overrides, deferredReminders = deferred)
        persist(cleaned, sync = true)
        return cleaned
    }

    /**
     * 老数据格式升级。每一步都要能在"已经是新版"的数据上安全跳过，
     * 因为迁移结果要等到下一次写盘才落地，中间可能被反复读到。
     */
    private fun migrate(loaded: AppData): AppData {
        if (loaded.schemaVersion >= CURRENT_SCHEMA) return loaded

        var data = loaded

        // v0 → v1：图标表从 Material 通用图标换成按剂型分类的手绘图标，
        // 下标含义变了，得按语义重新映射，否则存量药品会显示成别的形状。
        if (data.schemaVersion < 1) {
            data = data.copy(
                medications = data.medications.map {
                    it.copy(iconIndex = mapLegacyIconIndex(it.iconIndex))
                }
            )
        }

        // v1 → v2：时刻变更从单一标记（timesChangedOn/previousTimes，
        // 只存得下两代）升级为世代列表 timeHistory。
        //
        // 脏数据修正：上一版"同天替换"bug 可能把 previousTimes 覆盖成
        // 中间时刻（如 8→9→8 时被写成 [9:00]），直接拿来当基线会让
        // 生效日之前的所有历史日期显示错误时刻。基线改用**打卡记录反推**：
        // 取生效日之前（不含）该药所有打卡时刻的集合——那就是变更前
        // 真实在用的时刻。没有打卡记录时退回 previousTimes（无从反推，
        // 保持原值至少不会更糟）。
        if (data.schemaVersion < 2) {
            data = data.copy(
                medications = data.medications.map { med ->
                    if (med.timesChangedOn != null && med.previousTimes.isNotEmpty()) {
                        // 反推基线：生效日之前该药真实打卡过的时刻
                        val inferredBase = data.logs
                            .filter { it.medicationId == med.id && it.date < med.timesChangedOn!! }
                            .map { it.time }
                            .distinct()
                            .sorted()
                        val baseTimes = if (inferredBase.isNotEmpty()) inferredBase
                        else med.previousTimes
                        med.copy(
                            timeHistory = listOf(
                                TimeEra(med.startDate, baseTimes),
                                TimeEra(med.timesChangedOn, med.times)
                            ),
                            // 转换完成，废弃字段清零，不再写回数据文件
                            timesChangedOn = null,
                            previousTimes = emptyList()
                        )
                    } else med
                }
            )
        }

        val migrated = data.copy(schemaVersion = CURRENT_SCHEMA)
        // 立刻落盘，避免每次启动都重复迁移
        persist(migrated, sync = true)
        return migrated
    }

    /**
     * 落盘。写临时文件 → fsync → 原子改名。
     *
     * **不能先 delete 再 rename**：那样中间有个窗口两个文件都不在正确位置，
     * 而且 renameTo 失败时原文件已经没了。同名 rename 在同一文件系统上本身
     * 就是原子替换，直接覆盖即可。
     *
     * 每一步都检查结果——静默失败会让用户以为数据存住了。
     */
    private fun writeToDisk(snapshot: AppData) {
        runCatching {
            file.parentFile?.mkdirs()
            val tmp = File(file.parentFile, "${file.name}.tmp")

            // 写完必须 fsync：只 writeText 的话数据可能还在页缓存里，
            // 此时断电/强杀会得到一个长度正常但内容截断的文件。
            java.io.FileOutputStream(tmp).use { out ->
                out.write(json.encodeToString(snapshot).toByteArray())
                out.flush()
                out.fd.sync()
            }

            // 原子替换。tmp 与 file 同目录、同文件系统，renameTo 是原子覆盖，
            // 且不依赖 API 26 的 java.nio.Files（minSdk 24 也能正确落盘）。
            // 失败要显式抛出来让 runCatching 记录，绝不静默吞掉数据写丢。
            if (!tmp.renameTo(file)) throw java.io.IOException("原子替换失败: ${tmp.name}")
        }.onFailure {
            // 清掉残留的 tmp（几 KB 的半成品），别让它在目录里越积越乱
            runCatching { File(file.parentFile, "${file.name}.tmp").delete() }
            android.util.Log.e("PillRepo", "写入数据失败", it)
        }
    }

    private fun persist(snapshot: AppData, sync: Boolean) {
        // 读盘失败过就绝不写盘：磁盘上那份可能还能救，覆盖了就真没了
        if (loadFailed) {
            android.util.Log.w("PillRepo", "只读保护模式，拒绝写盘")
            return
        }
        if (sync) {
            // BroadcastReceiver 场景：onReceive 返回后进程可能立刻被回收，
            // 异步写会丢数据，必须在返回前落盘。
            synchronized(fileLock) {
                writeToDisk(snapshot)
                // 把排队中的异步写作废：它们落的是更旧快照，盖掉这次同步写就丢了数据。
                writeSeq.incrementAndGet()
            }
        } else {
            // 和同步写争同一把锁，避免两条路径同时改同一个文件。
            // 只写序号最新的那次快照，旧的直接丢弃，保证落盘顺序与更新顺序一致。
            val seq = writeSeq.incrementAndGet()
            scope.launch {
                synchronized(fileLock) {
                    if (seq == writeSeq.get()) writeToDisk(snapshot)
                }
            }
        }
    }

    private fun update(sync: Boolean = false, transform: (AppData) -> AppData) {
        val updated = transform(_data.value)
        _data.value = updated
        persist(updated, sync)
    }

    // ---- 药品 ----

    /**
     * 剂量规范化：脏数据（历史版本或手改备份）里的 0/负数/NaN 会让库存
     * 扣减永远不动、甚至越扣越多。统一钳到最小有效正剂量 0.05
     * （约 1/20 片，远小于任何真实处方，够小到不误导，又避开除 0）。
     * 对正常数据是恒等变换。
     */
    private fun Medication.normalized(): Medication {
        val d = dosage
        return if (d.isFinite() && d >= MIN_VALID_DOSAGE) this
        else copy(dosage = MIN_VALID_DOSAGE)
    }

    private fun AppData.withNormalizedDosages(): AppData {
        val meds = medications.map { it.normalized() }
        return if (meds == medications) this else copy(medications = meds)
    }

    fun upsertMedication(med: Medication) = update { d ->
        val idx = d.medications.indexOfFirst { it.id == med.id }
        val old = if (idx >= 0) d.medications[idx] else null

        // 时刻变更史（世代模型）：计算逻辑抽到 TimeEra.appendEra，
        // 测试可以直接覆盖（Repository 是单例，测试无法构造）。
        val m = med.normalized().let { base ->
            if (old == null || old.times == base.times) {
                // 新药，或时刻没变：历史保持原样
                base
            } else {
                base.copy(
                    timeHistory = TimeEra.appendEra(
                        old.timeHistory, old.times, old.startDate,
                        base.times, LocalDate.now().toString()
                    )
                )
            }
        }

        val list = if (idx >= 0) d.medications.toMutableList().also { it[idx] = m }
        else d.medications + m
        d.copy(medications = list)
    }

    fun deleteMedication(id: String) = update { d ->
        d.copy(
            medications = d.medications.filterNot { it.id == id },
            logs = d.logs.filterNot { it.medicationId == id },
            // 一并清掉临时状态，否则会留下指向已删药品的孤儿记录
            doseOverrides = d.doseOverrides.filterNot { it.medicationId == id },
            deferredReminders = d.deferredReminders.filterNot { it.medicationId == id }
        )
    }

    fun setArchived(id: String, archived: Boolean) = update { d ->
        d.copy(medications = d.medications.map { if (it.id == id) it.copy(archived = archived) else it })
    }

    // ---- 服药记录 ----

    /**
     * 记录一次服药结果。同一个 (药, 日期, 时刻) 只保留最新一条。
     * 标记为已服用时，若该药启用了库存管理则自动扣减剂量。
     */
    fun logDose(
        medicationId: String,
        date: String,
        time: TimeOfDay,
        status: DoseStatus,
        nowMillis: Long,
        /** 从通知栏/广播调用时传 true，确保返回前落盘。 */
        syncWrite: Boolean = false
    ) = update(sync = syncWrite) { d ->
        val filtered = d.logs.filterNot {
            it.medicationId == medicationId && it.date == date && it.time == time
        }
        val previous = d.logs.firstOrNull {
            it.medicationId == medicationId && it.date == date && it.time == time
        }

        val newLogs = if (status == DoseStatus.PENDING) filtered else
            filtered + DoseLog(medicationId, date, time, status, nowMillis)

        // 库存调整：进入 TAKEN 扣减，离开 TAKEN 回补，避免反复点击算错
        val wasTaken = previous?.status == DoseStatus.TAKEN
        val isTaken = status == DoseStatus.TAKEN
        val meds = if (wasTaken == isTaken) d.medications else d.medications.map { m ->
            if (m.id != medicationId || m.stockRemaining == null) m
            else {
                val delta = if (isTaken) -m.dosage else m.dosage
                m.copy(stockRemaining = (m.stockRemaining + delta).coerceAtLeast(0.0))
            }
        }

        d.copy(logs = newLogs, medications = meds)
    }

    /** 手动设置库存（补药后使用）。 */
    fun setStock(medicationId: String, stock: Double?, threshold: Double? = null) = update { d ->
        d.copy(medications = d.medications.map { m ->
            if (m.id != medicationId) m
            else m.copy(
                stockRemaining = stock,
                stockThreshold = threshold ?: m.stockThreshold
            )
        })
    }

    fun setSnoozeMinutes(minutes: Int) = update { it.copy(snoozeMinutes = minutes) }

    fun setOngoingNotification(on: Boolean) = update { it.copy(ongoingNotification = on) }

    /** 设置界面缩放比例（80%~130%，5% 一档，见 [snapUiScale]）。 */
    fun setUiScale(scale: Float) = update { it.copy(uiScale = scale) }

    // ---- 暂停用药 ----

    /** [until] 为 null 表示立即恢复。 */
    fun setPausedUntil(medicationId: String, until: String?) = update { d ->
        d.copy(medications = d.medications.map {
            if (it.id == medicationId) it.copy(pausedUntil = until) else it
        })
    }

    // ---- 临时改时间 ----

    /**
     * 把某一次服药挪到 [newTime]。同一次服药重复挪动只保留最后一次。
     * [newTime] 传 null 表示撤销挪动、恢复原定时刻。
     */
    fun setDoseOverride(
        medicationId: String,
        date: String,
        originalTime: TimeOfDay,
        newTime: TimeOfDay?
    ) = update { d ->
        val rest = d.doseOverrides.filterNot {
            it.medicationId == medicationId && it.date == date && it.originalTime == originalTime
        }
        d.copy(
            doseOverrides = if (newTime == null) rest
            else rest + DoseOverride(medicationId, date, originalTime, newTime)
        )
    }

    // ---- 延后提醒 ----

    /**
     * 记下一个待触发的延后提醒。同一次服药只保留最新的一个。
     * 从广播里调用时务必传 [syncWrite]，否则进程被回收就丢了。
     */
    fun putDeferredReminder(reminder: DeferredReminder, syncWrite: Boolean = false) =
        update(sync = syncWrite) { d ->
            val rest = d.deferredReminders.filterNot { it.key == reminder.key }
            d.copy(deferredReminders = rest + reminder)
        }

    /** 延后提醒已触发或已被处理，移除它。 */
    fun removeDeferredReminder(
        medicationId: String,
        date: String,
        originalTime: TimeOfDay,
        syncWrite: Boolean = false
    ) = update(sync = syncWrite) { d ->
        d.copy(deferredReminders = d.deferredReminders.filterNot {
            it.medicationId == medicationId && it.date == date && it.originalTime == originalTime
        })
    }

    fun markSetupGuideShown() = update { it.copy(setupGuideShown = true) }

    fun setHealthBannerDismissed(dismissed: Boolean) =
        update { it.copy(healthBannerDismissed = dismissed) }

    // ---- 备份 ----

    fun markBackedUp(date: String) = update { it.copy(lastBackupDate = date) }

    /** 导入备份：整体替换内存与磁盘上的数据，同步落盘确保不丢。 */
    fun replaceAll(newData: AppData) = update(sync = true) { newData.withNormalizedDosages() }

    companion object {
        /** 当前数据格式版本，见 [AppData.schemaVersion]。 */
        const val CURRENT_SCHEMA = 2

        /** 见 [Medication.normalized]：脏数据剂量的最小有效值。 */
        const val MIN_VALID_DOSAGE = 0.05

        @Volatile
        private var instance: MedRepository? = null

        fun get(context: Context): MedRepository =
            instance ?: synchronized(this) {
                instance ?: MedRepository(File(context.applicationContext.filesDir, "pill_data.json"))
                    .also { it._data.value = it.loadBlocking(); instance = it }
            }
    }
}
