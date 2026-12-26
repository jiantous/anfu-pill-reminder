package com.jian.pillreminder.ui.screens

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.ChevronLeft
import androidx.compose.material.icons.filled.ChevronRight
import androidx.compose.material.icons.filled.Inventory2
import androidx.compose.material.icons.filled.Update
import androidx.compose.material.icons.filled.Schedule
import androidx.compose.material.icons.filled.SkipNext
import androidx.compose.material.icons.filled.Today
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.getValue
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import kotlinx.coroutines.delay
import androidx.compose.runtime.collectAsState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.unit.dp
import com.jian.pillreminder.data.DoseStatus
import com.jian.pillreminder.data.Medication
import com.jian.pillreminder.domain.DoseItem
import com.jian.pillreminder.notify.Reminders
import com.jian.pillreminder.ui.MedViewModel
import com.jian.pillreminder.ui.components.CheckCircle
import com.jian.pillreminder.ui.components.EmptyState
import com.jian.pillreminder.ui.components.GroupLabel
import com.jian.pillreminder.ui.components.MedBadge
import com.jian.pillreminder.ui.components.TimePickerDialog
import com.jian.pillreminder.ui.components.WavyLinearProgress
import com.jian.pillreminder.ui.theme.medColorAt
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import java.time.format.TextStyle
import java.util.Locale

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun TodayScreen(
    vm: MedViewModel,
    onOpenMedication: (String) -> Unit,
    modifier: Modifier = Modifier,
    /** 点低库存横幅时跳到药箱页（管理库存的入口在那边）。 */
    onOpenMeds: () -> Unit = {},
    permissionBanner: (@Composable () -> Unit)? = null,
    /** 有新版时显示更新横幅（null = 无更新或未查）。 */
    updateAvailable: com.jian.pillreminder.update.UpdateChecker.Result? = null,
    /** 点更新横幅时打开 Releases 页。 */
    onOpenReleases: () -> Unit = {}
) {
    val doses by vm.dosesForSelectedDate.collectAsState()
    val date by vm.selectedDate.collectAsState()
    val now by vm.now.collectAsState()
    val lowStock by vm.lowStockMedications.collectAsState()

    // 正在挪时间的那一次服药，null = 没在挪
    var rescheduling by remember { mutableStateOf<DoseItem?>(null) }

    // 未来日期打卡的确认：翻到明天就能点"已服用"，容易手滑或误以为
    // 是今天的药——先确认一句再记（补录过去的日期不拦：那是明确意图）
    var pendingFutureTake by remember { mutableStateOf<DoseItem?>(null) }
    fun toggle(item: DoseItem) {
        if (item.date.isAfter(LocalDate.now())) pendingFutureTake = item
        else vm.toggleTaken(item)
    }

    LaunchedEffect(Unit) { vm.refreshNow() }


    val taken = doses.count { it.status == DoseStatus.TAKEN }
    val total = doses.size
    val pending = doses.filter { it.status == DoseStatus.PENDING && !it.isOverdue(now) }
    val overdue = doses.filter { it.status == DoseStatus.PENDING && it.isOverdue(now) }
    val done = doses.filter { it.status != DoseStatus.PENDING }

    // LazyListScope 不是 Composable 上下文，主题色得先在 Composable 里取出来再传进去
    val errorColor = MaterialTheme.colorScheme.error
    val primaryColor = MaterialTheme.colorScheme.primary
    val neutralColor = MaterialTheme.colorScheme.onSurfaceVariant

    LazyColumn(
        modifier = modifier.fillMaxSize(),
        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp)
    ) {
        // 备份横幅已删（用户要求），只剩提醒体检横幅
        permissionBanner?.let { banner ->
            item { banner() }
        }

        item {
            DateHeader(
                date = date,
                onPrev = { vm.selectDate(date.minusDays(1)) },
                onNext = { vm.selectDate(date.plusDays(1)) },
                onToday = { vm.selectDate(LocalDate.now()) }
            )
        }

        if (total > 0) {
            item { ProgressSummary(taken = taken, total = total) }
        }

        // 更新横幅：放在进度卡之后、低库存之前——提醒体检（权限）>
        // 吃药进度 > 有新版可用 > 药快吃完了，按对服药的影响程度排序
        (updateAvailable as? com.jian.pillreminder.update.UpdateChecker.Result.UpdateAvailable)?.let { update ->
            item(key = "update-banner") { UpdateBanner(update, onOpenReleases) }
        }

        if (lowStock.isNotEmpty()) {
            item { LowStockBanner(lowStock, onOpenMeds) }
        }

        if (total == 0) {
            val noMedsAtAll = vm.activeMedications.value.isEmpty()
            item {
                EmptyState(
                    icon = Icons.Filled.Today,
                    title = if (noMedsAtAll) "还没有添加药品" else "这一天不用吃药",
                    subtitle = if (noMedsAtAll) "点右下角「+」添加第一种药，到点会提醒你"
                    else "按你设定的用药周期，今天没有需要服用的药"
                )
            }
            if (noMedsAtAll) {
                item {
                    Row(
                        Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.Center
                    ) {
                        TextButton(onClick = { vm.addSampleData() }) {
                            Text("先放两条示例看看效果")
                        }
                    }
                }
            }
        }

        DoseSection(
            label = "已错过", count = overdue.size,
            labelColor = errorColor,
            doses = overdue, now = now,
            onToggle = { toggle(it) },
            onSkip = { vm.markSkipped(it) },
            onOpen = { onOpenMedication(it) },
            onReschedule = { rescheduling = it },
            onClearReschedule = { vm.clearDoseReschedule(it) }
        )

        DoseSection(
            label = "待服用", count = pending.size,
            labelColor = primaryColor,
            doses = pending, now = now,
            onToggle = { toggle(it) },
            onSkip = { vm.markSkipped(it) },
            onOpen = { onOpenMedication(it) },
            onReschedule = { rescheduling = it },
            onClearReschedule = { vm.clearDoseReschedule(it) }
        )

        DoseSection(
            label = "已完成", count = done.size,
            labelColor = neutralColor,
            doses = done, now = now,
            onToggle = { toggle(it) },
            onSkip = { vm.markSkipped(it) },
            onOpen = { onOpenMedication(it) },
            onReschedule = { rescheduling = it },
            onClearReschedule = { vm.clearDoseReschedule(it) }
        )

        item { Spacer(Modifier.height(72.dp)) }
    }

    // 临时改这次的时间。挪过的先给撤销选项，免得用户找不到怎么恢复。
    rescheduling?.let { item ->
        val base = item.effectiveTime
        TimePickerDialog(
            initialHour = base.hour,
            initialMinute = base.minute,
            title = "改这一次的时间",
            supportingText = if (item.movedTo != null)
                "原定 ${item.time.format()}，现在是 ${item.movedTo.format()}。"
            else "只改今天这一次。",
            onDismiss = { rescheduling = null },
            onConfirm = { h, m ->
                vm.rescheduleDose(item, com.jian.pillreminder.data.TimeOfDay(h, m))
                rescheduling = null
            }
        )
    }

    // 未来日期打卡的确认弹窗。已服用状态再点击 = 撤销，文案必须跟着动作走：
    // 弹"记录"结果执行的却是撤销，用户会以为点错了
    pendingFutureTake?.let { item ->
        val daysAhead = java.time.temporal.ChronoUnit.DAYS.between(LocalDate.now(), item.date)
        val isUndo = item.status == DoseStatus.TAKEN
        AlertDialog(
            onDismissRequest = { pendingFutureTake = null },
            title = {
                Text(
                    if (isUndo) "撤销 ${item.date} 的服药记录？"
                    else "记录 ${item.date} 的服药？"
                )
            },
            text = {
                Text(
                    if (isUndo) "这条提前服用的记录将被清除，恢复为待服用。"
                    else if (daysAhead == 1L) "这是明天的药。现在记录表示你打算提前服下，确定吗？"
                    else "这是 ${daysAhead} 天后的药，现在就记录为已服用吗？"
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    vm.toggleTaken(item)
                    pendingFutureTake = null
                }) { Text(if (isUndo) "撤销" else "记录") }
            },
            dismissButton = {
                TextButton(onClick = { pendingFutureTake = null }) { Text("取消") }
            }
        )
    }
}

/** 有新版时的更新横幅：与低库存横幅同一套样式语言（图标+文案+整卡可点）。 */
@Composable
private fun UpdateBanner(update: com.jian.pillreminder.update.UpdateChecker.Result.UpdateAvailable, onOpenReleases: () -> Unit) {
    Card(
        shape = MaterialTheme.shapes.medium,
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.primaryContainer,
            contentColor = MaterialTheme.colorScheme.onPrimaryContainer
        ),
        // 整卡可点：直接送浏览器到 Releases 页
        onClick = onOpenReleases
    ) {
        Row(
            Modifier.padding(20.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Icon(Icons.Filled.Update, contentDescription = null)
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Text("有新版 ${update.latestTag.removePrefix("v")}", style = MaterialTheme.typography.titleSmall)
                Spacer(Modifier.height(2.dp))
                Text("点此查看并下载", style = MaterialTheme.typography.bodySmall)
            }
            Icon(Icons.Filled.ChevronRight, contentDescription = "查看并下载新版")
        }
    }
}
private fun LazyListScope.DoseSection(
    label: String,
    count: Int,
    labelColor: Color,
    doses: List<DoseItem>,
    now: LocalDateTime,
    onToggle: (DoseItem) -> Unit,
    onSkip: (DoseItem) -> Unit,
    onOpen: (String) -> Unit,
    onReschedule: (DoseItem) -> Unit,
    onClearReschedule: (DoseItem) -> Unit
) {
    if (doses.isEmpty()) return
    item { GroupLabel(label, count, labelColor) }
    items(doses, key = { it.key }) { item ->
        DoseCard(
            item, now,
            modifier = Modifier.animateItem(
                fadeInSpec = spring(stiffness = Spring.StiffnessMediumLow),
                fadeOutSpec = spring(stiffness = Spring.StiffnessMediumLow),
                placementSpec = spring(
                    dampingRatio = Spring.DampingRatioLowBouncy,
                    stiffness = Spring.StiffnessMediumLow
                )
            ),
            onToggle = { onToggle(item) },
            onSkip = { onSkip(item) },
            onOpen = { onOpen(item.medication.id) },
            onReschedule = { onReschedule(item) },
            onClearReschedule = { onClearReschedule(item) }
        )
    }
}

@Composable
private fun DateHeader(
    date: LocalDate,
    onPrev: () -> Unit,
    onNext: () -> Unit,
    onToday: () -> Unit
) {
    val today = LocalDate.now()
    val label = when (date) {
        today -> "今天"
        today.minusDays(1) -> "昨天"
        today.plusDays(1) -> "明天"
        else -> date.dayOfWeek.getDisplayName(TextStyle.FULL, Locale.CHINA)
    }
    Row(verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(label, style = MaterialTheme.typography.headlineSmall)
            Text(
                date.format(DateTimeFormatter.ofPattern("yyyy 年 M 月 d 日")),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        if (date != today) {
            TextButton(onClick = onToday) { Text("回到今天") }
        }
        IconButton(onClick = onPrev) {
            Icon(Icons.Filled.ChevronLeft, contentDescription = "前一天")
        }
        IconButton(onClick = onNext) {
            Icon(Icons.Filled.ChevronRight, contentDescription = "后一天")
        }
    }
}

@Composable
private fun ProgressSummary(taken: Int, total: Int) {
    val progress = if (total == 0) 0f else taken.toFloat() / total
    // M3E：进度用带过冲的 spring，打卡瞬间进度条"弹到位"而不是匀速滑过去
    val animated by animateFloatAsState(
        progress,
        animationSpec = spring(
            dampingRatio = Spring.DampingRatioLowBouncy,
            stiffness = Spring.StiffnessMediumLow
        ),
        label = "todayProgress"
    )
    val allDone = total > 0 && taken == total

    // 全勤庆祝：单一 Animatable 一次完整振动——snap 到峰值起点，再由低阻尼
    // spring 拉回 1。回程会自然过冲到 1 以下再弹回，形成"鼓起→回落→微颤→静"
    // 的连续弹性，没有任何两段拼接（首版拼接正是"卡卡卡"的来源）。
    val pulse = remember { Animatable(1f) }
    LaunchedEffect(allDone) {
        if (allDone) {
            pulse.snapTo(1.05f)
            pulse.animateTo(
                1f,
                animationSpec = spring(
                    dampingRatio = Spring.DampingRatioLowBouncy,
                    stiffness = Spring.StiffnessLow
                )
            )
        }
    }

    Card(
        shape = MaterialTheme.shapes.large,
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.primaryContainer,
            contentColor = MaterialTheme.colorScheme.onPrimaryContainer
        ),
        modifier = Modifier
            .fillMaxWidth()
            .graphicsLayer {
                scaleX = pulse.value
                scaleY = pulse.value
            }
    ) {
        Column(Modifier.padding(20.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    // 刻意不放 emoji：它由系统字体渲染，颜色和字重都跟不上主题，
                    // 在这张深色卡片上很突兀。文字本身已经说清楚了。
                    Text(
                        if (allDone) "今天的药都吃完了，安心休息" else "今日进度",
                        style = MaterialTheme.typography.titleMedium
                    )
                    Spacer(Modifier.height(2.dp))
                    Text(
                        "$taken / $total 次已完成",
                        style = MaterialTheme.typography.bodyMedium
                    )
                }
                // 百分比数字跟卡片同一脉冲（同源振动，节奏一致）
                Text(
                    "${(progress * 100).toInt()}%",
                    style = MaterialTheme.typography.headlineMedium,
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.graphicsLayer {
                        scaleX = 1f + (pulse.value - 1f) * 3f
                        scaleY = 1f + (pulse.value - 1f) * 3f
                    }
                )
            }
            Spacer(Modifier.height(16.dp))
            // M3E 官方波浪进度条（卡片样式保持原版不动）
            WavyLinearProgress(
                progress = animated,
                modifier = Modifier.fillMaxWidth(),
                color = MaterialTheme.colorScheme.primary,
                trackColor = MaterialTheme.colorScheme.primary.copy(alpha = 0.22f)
            )
        }
    }
}

@Composable
private fun LowStockBanner(meds: List<Medication>, onOpenMeds: () -> Unit) {
    Card(
        shape = MaterialTheme.shapes.medium,
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.errorContainer,
            contentColor = MaterialTheme.colorScheme.onErrorContainer
        ),
        // 整卡可点：看到"快用完了"直接跳药箱管理库存
        onClick = onOpenMeds
    ) {
        Row(
            Modifier.padding(20.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Icon(Icons.Filled.Inventory2, contentDescription = null)
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Text("有药快用完了", style = MaterialTheme.typography.titleSmall)
                Spacer(Modifier.height(2.dp))
                Text(
                    meds.joinToString("、") {
                        "${it.name} 剩 ${Reminders.formatDosage(it.stockRemaining ?: 0.0)} ${it.unit}"
                    },
                    style = MaterialTheme.typography.bodySmall
                )
            }
            Icon(Icons.Filled.ChevronRight, contentDescription = "去药箱管理库存")
        }
    }
}

@Composable
private fun DoseCard(
    item: DoseItem,
    now: java.time.LocalDateTime,
    modifier: Modifier = Modifier,
    onToggle: () -> Unit,
    onSkip: () -> Unit,
    onOpen: () -> Unit,
    onReschedule: () -> Unit,
    onClearReschedule: () -> Unit
) {
    val med = item.medication
    val palette = medColorAt(med.colorIndex)
    val (badgeBg, badgeFg) = palette.colors()
    val isTaken = item.status == DoseStatus.TAKEN
    val isSkipped = item.status == DoseStatus.SKIPPED
    val isOverdue = item.isOverdue(now)
    // drawBehind 的 lambda 不是 Composable 上下文，颜色得先在这里取出来捕获
    val errorColor = MaterialTheme.colorScheme.error
    val primaryColor = MaterialTheme.colorScheme.primary
    // 容器色动画：打卡瞬间从 surfaceContainer 平滑过渡到完成态的
    // surfaceContainerLowest——原先是硬切，两色只差一级灰度看不出"渐变"，
    // 现在配 400ms tween，过渡本身成为完成反馈的一部分。
    val containerColor by animateColorAsState(
        targetValue = when {
            isTaken || isSkipped -> MaterialTheme.colorScheme.surfaceContainerLowest
            else -> MaterialTheme.colorScheme.surfaceContainer
        },
        animationSpec = tween(400),
        label = "doseContainer"
    )

    // M3E 打卡反馈：状态变为"已处理"（吃/跳）的瞬间，整卡弹性"颤"一下。
    // 用 status 作 key 记忆上一态，只在 pending → taken/skipped 边沿触发，
    // 反复进出的重组不会误弹；1→0.985→1 一次阻尼弹簧衰减，克制不晃眼。
    var pressPulse by remember { mutableStateOf(false) }
    val previousStatus = remember { mutableStateOf(item.status) }
    LaunchedEffect(item.status) {
        if (previousStatus.value == DoseStatus.PENDING && item.status != DoseStatus.PENDING) {
            pressPulse = true
            delay(180)
            pressPulse = false
        }
        previousStatus.value = item.status
    }
    val cardScale by animateFloatAsState(
        targetValue = if (pressPulse) 0.985f else 1f,
        animationSpec = spring(
            dampingRatio = Spring.DampingRatioMediumBouncy,
            stiffness = Spring.StiffnessMedium
        ),
        label = "doseCardPulse"
    )

    Card(
        modifier = modifier.graphicsLayer {
            scaleX = cardScale
            scaleY = cardScale
        },
        shape = MaterialTheme.shapes.large,
        colors = CardDefaults.cardColors(
            containerColor = containerColor
        )
    ) {
        // 左边条状态色：错过 = error 红；已完成 = primary 主色。
        // 错过条常显；完成条随打卡动画出现（弹簧缩放从 0 长到全高）。
        val stripeColor = when {
            isOverdue -> errorColor
            isTaken || isSkipped -> primaryColor
            else -> androidx.compose.ui.graphics.Color.Transparent
        }
        val stripeScale by animateFloatAsState(
            targetValue = if (isTaken || isSkipped || isOverdue) 1f else 0f,
            animationSpec = spring(
                dampingRatio = Spring.DampingRatioNoBouncy,
                stiffness = Spring.StiffnessMedium
            ),
            label = "stripeScale"
        )
        Column(
            Modifier
                .drawBehind {
                    if (stripeScale > 0.01f) {
                        drawRoundRect(
                            color = stripeColor,
                            topLeft = Offset(0f, size.height * (1f - stripeScale) / 2f),
                            size = Size(5.dp.toPx(), size.height * stripeScale),
                            cornerRadius = CornerRadius(2.5.dp.toPx())
                        )
                    }
                }
                .clickable(onClick = onOpen)
                .padding(20.dp)
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                MedBadge(
                    iconIndex = med.iconIndex,
                    container = badgeBg,
                    content = badgeFg,
                    size = 46.dp,
                    modifier = Modifier.alpha(if (isTaken || isSkipped) 0.55f else 1f)
                )
                Spacer(Modifier.width(16.dp))
                Column(Modifier.weight(1f)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            med.name.ifBlank { "未命名药品" },
                            style = MaterialTheme.typography.titleMedium,
                            textDecoration = if (isSkipped) TextDecoration.LineThrough else null,
                            color = if (isTaken || isSkipped)
                                MaterialTheme.colorScheme.onSurfaceVariant
                            else MaterialTheme.colorScheme.onSurface
                        )
                        // 示例药不会真的提醒，必须标出来，否则用户会以为提醒失灵了
                        if (med.isSample) {
                            Spacer(Modifier.width(8.dp))
                            Surface(
                                shape = MaterialTheme.shapes.extraSmall,
                                color = MaterialTheme.colorScheme.tertiaryContainer,
                                contentColor = MaterialTheme.colorScheme.onTertiaryContainer
                            ) {
                                Text(
                                    "示例",
                                    style = MaterialTheme.typography.labelSmall,
                                    modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                                )
                            }
                        }
                    }
                    Spacer(Modifier.height(2.dp))
                    val dose = Reminders.formatDosage(med.dosage) + " " + med.unit
                    val meal = if (med.mealRelation.label == "无要求") "" else " · ${med.mealRelation.label}"
                    // 挪过时间的把原定时刻划掉再写新的，一眼能看出这次是临时调整过的
                    Text(
                        buildString {
                            if (item.movedTo != null) {
                                append(item.movedTo.format())
                                append("（原 ")
                                append(item.time.format())
                                append("）")
                            } else if (item.isOrphan) {
                                // 改时刻前的旧记录：标注它属于原计划，
                                // 与当前计划条目区分开，避免"这药怎么有两条"的困惑
                                append(item.time.format())
                                append(" · 原计划的记录")
                            } else {
                                append(item.time.format())
                            }
                            append(" · ")
                            append(dose)
                            append(meal)
                        },
                        style = MaterialTheme.typography.bodyMedium,
                        color = if (item.movedTo != null) MaterialTheme.colorScheme.primary
                        else MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                Spacer(Modifier.width(8.dp))
                Box(
                    Modifier.clip(CircleShape).clickable(onClick = onToggle).padding(4.dp)
                ) {
                    CheckCircle(checked = isTaken)
                }
            }

            if (med.note.isNotBlank() && !isTaken && !isSkipped) {
                Spacer(Modifier.height(8.dp))
                Surface(
                    shape = MaterialTheme.shapes.small,
                    color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.6f)
                ) {
                    Text(
                        med.note,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp)
                    )
                }
            }

            AnimatedVisibility(visible = item.status == DoseStatus.PENDING) {
                Row(
                    Modifier.fillMaxWidth().padding(top = 8.dp),
                    horizontalArrangement = Arrangement.End
                ) {
                    // 挪过的给一个撤销入口，否则用户找不到怎么恢复
                    if (item.movedTo != null) {
                        TextButton(onClick = onClearReschedule) { Text("恢复原时间") }
                    }
                    // 「改时间」用图标按钮：三个文字按钮挤一行会太窄，
                    // 而挪时间是相对少用的操作
                    IconButton(onClick = onReschedule) {
                        Icon(
                            Icons.Filled.Schedule,
                            contentDescription = "临时改这次的时间",
                            modifier = Modifier.size(20.dp),
                            tint = if (item.movedTo != null) MaterialTheme.colorScheme.primary
                            else MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    TextButton(onClick = onSkip) {
                        Icon(Icons.Filled.SkipNext, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(4.dp))
                        Text("跳过")
                    }
                    Spacer(Modifier.width(4.dp))
                    FilledTonalButton(
                        onClick = onToggle,
                        // M3E 官方胶囊形状（ButtonDefaults.shape = CornerFull）
                        shape = ButtonDefaults.shape
                    ) {
                        Icon(Icons.Filled.CheckCircle, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(8.dp))
                        Text("已服用")
                    }
                }
            }

            if (isTaken && item.actedAtMillis != null) {
                Spacer(Modifier.height(4.dp))
                val t = java.time.Instant.ofEpochMilli(item.actedAtMillis)
                    .atZone(java.time.ZoneId.systemDefault()).toLocalTime()
                Text(
                    "已于 %02d:%02d 服用".format(t.hour, t.minute),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(start = 60.dp)
                )
            }
            if (isSkipped) {
                Spacer(Modifier.height(4.dp))
                Row(
                    Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        "已跳过",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(start = 60.dp)
                    )
                    TextButton(onClick = onSkip) { Text("撤销") }
                }
            }
        }
    }
}
