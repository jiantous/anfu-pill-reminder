package com.jian.pillreminder.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.NotificationsActive
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.jian.pillreminder.notify.ReminderHealth

/**
 * 首次启动的提醒设置引导：把影响"到点能不能响"的系统开关一次性引导设好。
 * Android 不允许 App 自行授予这些权限，所以每项都是「说明 + 一键跳到系统确认框」。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ReminderSetupScreen(
    checks: List<ReminderHealth.Check>,
    vendorHint: String,
    onFix: (ReminderHealth.Check) -> Unit,
    onDone: () -> Unit,
    onSkip: () -> Unit,
    /** 返回上一级（从设置页进入"检查提醒功能是否正常"时用）。 */
    onBack: () -> Unit = {},
    /** 是否显示返回按钮。首次启动引导时不显示（单向引导，底部有出口）；测试/诊断入口显示。 */
    showBack: Boolean = false
) {
    val allGranted = checks.all { it.granted }
    val doneCount = checks.count { it.granted }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("提醒设置") },
                navigationIcon = {
                    if (showBack) {
                        IconButton(onClick = onBack) {
                            Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "返回")
                        }
                    }
                }
            )
        }
    ) { padding ->
        Column(
            Modifier
                .fillMaxSize()
                .padding(padding)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 24.dp)
        ) {
            Spacer(Modifier.height(16.dp))
            Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
                Surface(
                    shape = CircleShape,
                    color = MaterialTheme.colorScheme.primaryContainer,
                    modifier = Modifier.size(84.dp)
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        Icon(
                            Icons.Filled.NotificationsActive,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.onPrimaryContainer,
                            modifier = Modifier.size(40.dp)
                        )
                    }
                }
            }
            Spacer(Modifier.height(20.dp))
            Text(
                "让提醒准时响起",
                style = MaterialTheme.typography.headlineSmall,
                modifier = Modifier.fillMaxWidth(),
                textAlign = TextAlign.Center
            )
            Spacer(Modifier.height(8.dp))
            Text(
                // 不写具体项数：项数随系统版本和厂商变，写死数字容易和下面列出的条目对不上
                "手机省电机制会冻结后台应用，准时提醒还需如下设置。",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.fillMaxWidth(),
                textAlign = TextAlign.Center
            )
            Spacer(Modifier.height(28.dp))

            checks.forEach { check ->
                CheckRow(check = check, onFix = { onFix(check) })
                Spacer(Modifier.height(12.dp))
            }

            Spacer(Modifier.height(4.dp))
            Card(
                shape = MaterialTheme.shapes.medium,
                colors = CardDefaults.cardColors(
                    containerColor = MaterialTheme.colorScheme.tertiaryContainer,
                    contentColor = MaterialTheme.colorScheme.onTertiaryContainer
                ),
                modifier = Modifier.fillMaxWidth()
            ) {
                Row(Modifier.padding(14.dp)) {
                    Icon(Icons.Filled.Info, contentDescription = null, modifier = Modifier.size(20.dp))
                    Spacer(Modifier.width(12.dp))
                    Column {
                        Text("你的手机可能还需要一步", style = MaterialTheme.typography.titleSmall)
                        Spacer(Modifier.height(4.dp))
                        Text(vendorHint, style = MaterialTheme.typography.bodySmall)
                    }
                }
            }

            Spacer(Modifier.height(28.dp))
            Button(
                onClick = onDone,
                shape = ButtonDefaults.shape,
                modifier = Modifier.fillMaxWidth()
            ) {
                Text(if (allGranted) "全部就绪，开始使用" else "先这样，进入应用")
            }
            if (!allGranted) {
                Spacer(Modifier.height(4.dp))
                Text(
                    "已完成 $doneCount / ${checks.size}。未设置的选项可以在首页顶部再进行设置。",
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.fillMaxWidth(),
                    textAlign = TextAlign.Center
                )
                Spacer(Modifier.height(8.dp))
                TextButton(
                    onClick = onSkip,
                    modifier = Modifier.fillMaxWidth()
                ) { Text("不再提示这些设置") }
            }
            Spacer(Modifier.height(32.dp))
        }
    }
}

@Composable
private fun CheckRow(check: ReminderHealth.Check, onFix: () -> Unit) {
    Card(
        shape = MaterialTheme.shapes.large,
        colors = CardDefaults.cardColors(
            containerColor = if (check.granted)
                MaterialTheme.colorScheme.surfaceContainerLow
            else MaterialTheme.colorScheme.surfaceContainer
        ),
        modifier = Modifier.fillMaxWidth()
    ) {
        Row(
            Modifier.fillMaxWidth().padding(20.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Surface(
                shape = CircleShape,
                color = if (check.granted) MaterialTheme.colorScheme.primary
                else MaterialTheme.colorScheme.surfaceVariant,
                modifier = Modifier.size(32.dp)
            ) {
                Box(contentAlignment = Alignment.Center) {
                    if (check.granted) {
                        Icon(
                            Icons.Filled.Check,
                            contentDescription = "已设置",
                            tint = MaterialTheme.colorScheme.onPrimary,
                            modifier = Modifier.size(18.dp)
                        )
                    } else {
                        Text(
                            "!",
                            style = MaterialTheme.typography.titleMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            }
            Spacer(Modifier.width(16.dp))
            Column(Modifier.weight(1f)) {
                Text(check.title, style = MaterialTheme.typography.titleSmall)
                Spacer(Modifier.height(2.dp))
                Text(
                    // 纯展示项（Action.None）显示自带的 why 文案，比如"今天还有 3 次提醒待响"；
                    // 其余 granted 项统一显示"已设置好"
                    if (check.action is ReminderHealth.Action.None) check.why
                    else if (check.granted) "已设置好" else check.why,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                // 部分手机不弹一键确认框，只能跳设置页，这里明确告诉用户到了要点什么
                if (!check.granted && check.manualStep != null) {
                    Spacer(Modifier.height(8.dp))
                    Text(
                        "→ ${check.manualStep}",
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.primary
                    )
                }
            }
            if (!check.granted) {
                Spacer(Modifier.width(8.dp))
                FilledTonalButton(onClick = onFix) { Text("设置") }
            }
        }
    }
}

/** 首页顶部的横幅：只在有未就绪项时出现。 */
@Composable
fun ReminderHealthBanner(
    pending: List<ReminderHealth.Check>,
    onOpenSetup: () -> Unit,
    onDismiss: () -> Unit
) {
    if (pending.isEmpty()) return
    val hasCritical = pending.any { it.critical }

    Card(
        shape = MaterialTheme.shapes.medium,
        colors = CardDefaults.cardColors(
            containerColor = if (hasCritical) MaterialTheme.colorScheme.errorContainer
            else MaterialTheme.colorScheme.tertiaryContainer,
            contentColor = if (hasCritical) MaterialTheme.colorScheme.onErrorContainer
            else MaterialTheme.colorScheme.onTertiaryContainer
        ),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(Modifier.padding(20.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Filled.NotificationsActive, contentDescription = null, modifier = Modifier.size(20.dp))
                Spacer(Modifier.width(12.dp))
                Text(
                    if (hasCritical) "提醒可能不会响" else "提醒可能不准时",
                    style = MaterialTheme.typography.titleSmall
                )
            }
            Spacer(Modifier.height(8.dp))
            Text(
                "还有 ${pending.size} 项设置没打开：${pending.joinToString("、") { it.title }}",
                style = MaterialTheme.typography.bodySmall
            )
            Spacer(Modifier.height(8.dp))
            Row(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.End
            ) {
                TextButton(onClick = onDismiss) { Text("不再提示") }
                Spacer(Modifier.width(4.dp))
                FilledTonalButton(onClick = onOpenSetup) { Text("去设置") }
            }
        }
    }
}
