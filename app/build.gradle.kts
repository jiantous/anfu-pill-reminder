import java.io.File
import java.util.Properties

plugins {
    // AGP 9 起内置 Kotlin 支持，无需单独应用 kotlin-android 插件
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.kotlin.serialization)
}

/**
 * 从项目外的 keystore.properties 读签名配置。
 * 刻意放在项目目录之外：源码可以公开，密钥和密码不会跟着走。
 * 找不到时（比如别人从 GitHub clone 下来）只跳过 release 签名，debug 构建照常。
 *
 * 路径按顺序查找，不写死在源码里——写死会暴露开发机的用户名，而且别人也用不了：
 *   1. 环境变量 PILL_KEYSTORE_PROPS，指向 keystore.properties 的完整路径
 *   2. 仓库内的 AndroidKeys/keystore.properties（已在 .gitignore 锁死，
 *      密钥跟项目目录走，换机只搬一个文件夹）
 *   3. 仓库同级的 AndroidKeys/keystore.properties
 *   4. 用户主目录下的 AndroidKeys/keystore.properties
 *   5. 用户主目录下 Projects/AndroidKeys/keystore.properties
 */
val keystorePropsFile: File = listOfNotNull(
    System.getenv("PILL_KEYSTORE_PROPS")?.let { File(it) },
    rootProject.file("AndroidKeys/keystore.properties"),
    rootProject.file("../AndroidKeys/keystore.properties"),
    File(System.getProperty("user.home"), "AndroidKeys/keystore.properties"),
    File(System.getProperty("user.home"), "Projects/AndroidKeys/keystore.properties")
).firstOrNull { it.isFile } ?: File("keystore.properties.absent")

val keystoreProps = Properties()
if (keystorePropsFile.exists()) {
    keystorePropsFile.inputStream().use { keystoreProps.load(it) }
}
// 密码还是占位符（<请填写>）时视为未配置，避免用错误的密码去签名
val releaseStorePassword: String? = keystoreProps.getProperty("storePassword")
val hasReleaseSigning: Boolean =
    releaseStorePassword != null &&
        releaseStorePassword.isNotBlank() &&
        !releaseStorePassword.startsWith("<")

android {
    namespace = "com.jian.pillreminder"
    compileSdk = 37

    defaultConfig {
        applicationId = "com.jian.pillreminder"
        minSdk = 24
        targetSdk = 37
        // versionCode 每次对外发布都必须 +1，否则用户装不上——Android 会拒绝
        // 同版本号或降级覆盖（INSTALL_FAILED_VERSION_DOWNGRADE）。
        // 它和 versionName 无关，只是个递增整数，发过就不能重复用。
        //
        // 1 = 1.0    首个发布版
        // 2 = 1.1    暂停用药、临时改时间、CSV 导出、设置页、关于页；
        //            修复稍后提醒被静默清掉、示例药会排真闹钟；日期时间改手填
        // 3 = 1.1.1  修复稍后提醒排的延后闹钟在 App 内打卡后没被撤销的问题
        // 4 = 1.1.2  关掉系统自动备份（会用陈旧的云端备份覆盖本地数据）；
        //            读盘失败不再静默清空、写盘改为原子替换
        // 5 = 1.1.3  文字精简：设置页、备份页、关于页、今日页、药箱页、统计页；
        //            删所有灰色分割线；排序提醒体检/关于页等几处文案综合调整
        // 6 = 1.1.4  备份简化成一个按钮：点开直接选位置、立即写入，
        //            不再需要先配置一个"备份文件夹"
        // 7 = 1.1.5  药箱排序、App 启动闹钟自检、暂停恢复当天提醒；
        //            界面统一（卡片 padding、分组标签圆点）；
        //            删除今日页备份提示横幅
        // 8 = 1.1.6  Material 3 Expressive 风格；设置页面重构；
        //            顶栏三点菜单合并为齿轮图标直达设置页；
        //            备份与关于入口合入设置页；
        //            UI 统一（卡片 padding、间距、文字样式对齐）
        // 9 = 1.1.7  设置页新增「界面」分组：整体界面缩放 80%/90%/100%/110%
        // 10 = 1.1.8 底部 Tab 切换时清空返回栈：根 tab（今天/药箱/统计）返回手势即退出，
        //             深层页（设置/关于/编辑）返回逐级回退，不再跨 tab 往复盘 N 页
        // 11 = 1.1.9 库存测算：按每日剂量算出「够吃到几月几日」（每天多次/隔天/
        //             每周固定几天/吃停周期均支持，暂停期不消耗）；
        //             界面缩放改为 80%~130% 滑杆，5% 一档；
        //             厂商自启动提示改为通用文案（不再写死各品牌菜单路径）
        // 12 = 1.1.10 UI 规范化改造（仍是 Material 风格，无功能变更）：动效系统
        //             （tab 转场/列表弹簧动画/顶栏滚动收起/FAB 收起/完成庆祝）、
        //             药品 8 色跟随壁纸取色、错过卡片红边条、按钮回归 M3 默认 40dp、
        //             间距收敛 4dp 网格、日历图例深浅区分、空状态文案统一；
        //             文案：底栏/顶栏「药箱」「统计」、引导页提示语
        // 13 = 1.1.11 修复 1.1.10 的窗口 insets 双重避让：二三级页标题上方与
        //             页面底部、主页面底栏下方各多一条空白带；
        //             全部页面切换动画统一为水平滑移（tab 按左右顺序定向，
        //             子页面进右返左），修复子页面返回无动画
        // 14 = 1.1.12 M3E 动效深化：全勤庆祝弹性脉冲、柱状图逐根延迟生长、
        //             统计页无数据演示柱；形状对齐官方五档（4/8/12/16/28）、
        //             主按钮官方胶囊形；界面缩放滑杆修卡顿（拖动跟手、
        //             松手才落盘）；删全勤弧光高光；
        //             全项目代码清理（47 个未使用 import、死代码 PermissionBanner）
        // 15 = 1.1.13 修复临时改时间：原时刻照响且新时刻提醒被误删（改时间后
        //             撤原时刻常规闹钟槽、scheduleFor 按"下一次发生日"跳过被挪
        //             走的时刻，任意日期生效）；撤销改时间后原时刻闹钟恢复；
        //             修复稍后提醒被编辑/归档/暂停静默撤掉（scheduleFor 撤完
        //             延后槽立即原位重建）；暂停期不再复活延后闹钟；
        //             修复 Android 7.x(API 24/25) 落盘静默失败丢数据
        //             （Files.move 需 API 26，改同目录 renameTo 原子替换）；
        //             写盘加序号防异步乱序盖盘；OCR 识别器用后释放；
        //             统计页删演示柱；清理死代码与多余 import
        // 16 = 1.1.14 修复到点不自动变"已错过"（前台每分钟刷新判定）；
        //             编辑药品结束日期不再默认一个月，开关打开必须明确选
        //             日期才能保存；剂量最小按 1，防 0 剂量让库存进度条
        //             除 0 异常；库存进度条满格改按未来 30 天实际用量计算；
        //             拍照识别加扫描光带与快门反馈，识别中禁点快门；
        //             文案间距统一（剩 30 粒、预计 X 用完）；
        //             加药页说明字号统一、新增分组导航条；
        //             今日页/药箱页重复列表代码合并，净减约 110 行
        // 17 = 1.1.15 修复单次剂量无法填半片：保存时 0.5 等小于 1 的正小数
        //             被强制改成 1；现在按原值保存（支持 0.25 等任意正小数），
        //             剂量填 0/留空/无效时改为明确提示并不再静默按 1 保存；
        //             库存/续药提醒线输入同样校验，填无效数字不再静默丢弃
        //             库存管理或重置提醒线；备份导入与启动读盘对脏数据剂量
        //             （0/负数/NaN）统一钳到最小有效值，打卡扣库存恢复正常；
        //             OCR 识别出 0 剂量不再预填；极小剂量显示不再走科学计数法
        // 18 = 1.1.16 修复深浅模式切换瞬间药品配色错配（容器色与文字色改为
        //             成对取色，深浅只判一次）；设置页新增自选提醒铃声（系统
        //             铃声选择器，选闹钟类铃声，铃声被删自动回默认，通知渠道
        //             v2→v3 承载新声音；不进备份——content URI 换机必失效）；
        //             药品色板 8 色扩到 16 色（新增红/青/棕/薄荷/靛/玫红/橄榄/灰，
        //             全部通过 ≥4.5:1 对比度校验，前 8 色顺序锁定、存量药品不变色）
        // 19 = 1.1.17 界面：进度条升级 M3E 官方波浪样式（今日进度/药箱库存/
        //             统计近7天三处，material3 钉 1.5.0-rc01）；统计页顶部新增
        //             CSV 导出入口（设置页重复入口删除）。
        //             修复：编辑长表单旋转/系统回收不再丢失（草稿入 ViewModel
        //             台账，冷启动仍回今天页）；OCR 识别结果稳定回填；有未保存
        //             修改时返回弹确认；结束日期开了没选给红字提示；续药通知
        //             改"跌破阈值或扣到 0 才提醒"，库存见底不再每次打卡弹；
        //             示例药不进低库存横幅且横幅可点跳药箱；日历翻月加边界；
        //             主动跳过的日子日历不再标红（新增"已跳过"灰色与图例）；
        //             未来日期打卡先确认；已停用的药不再显示"暂停"入口；
        //             统计明细点条目可直接补记/跳过/撤销（不用回今天页翻日期）
        // 20 = 1.1.18 修复自选提醒铃声不生效（Android 渠道声不可改，改铃声时
        //             先删再建同 id 渠道）；库存对话框新增「本次补入」快捷输入，
        //             系统自动算 原库存+补入=新库存；统计页依从率圆环升级 M3E
        //             波浪圆环，范围选择器（近7/30/90天）改胶囊 chip 与全局统一；
        //             柱状图卡改「近 7 天逐日完成度」去掉重复百分比；加药页频率
        //             选择改胶囊 chip、剂量/库存/提醒线输入框改逐行通栏（M3E 标准
        //             380 宽）、剂量框常驻小数提示、顶栏保存删除只留底部通栏
        // 21 = 1.1.19 移除自定义提醒铃声功能（厂商 ROM 渠道行为差异导致该功能
        //             在多设备上不可靠，回归固定渠道 + 系统默认闹钟声，想换声音
        //             可在系统通知设置里调「服药提醒」渠道）；清理内测期间
        //             残留的动态渠道；未来日期提前记录的药再点击，弹窗改为
        //             「撤销记录」文案与实际动作一致；库存通知与剂量通知 id
        //             分域不再互相干扰；删除死代码（ProgressRing 等 ~70 行）
        // 22 = 1.1.20 修复修改服药时间导致历史记录失联：服药记录身份是
        //             「药+日期+时刻」，改时刻后旧记录匹配不上、统计全部失效。
        //             引入时刻世代列表（timeHistory）：每次修改纯追加、永不删除，
        //             每一天按当天实际生效的计划匹配记录；改时刻/改次数/来回改
        //             均不丢记录；已打卡但不在当前计划里的记录（孤儿）自动回收
        //             显示并标注「原计划的记录」，且归并进当日完成度（日历不再
        //             误标红、依从率不虚增漏服）；旧数据自动迁移（schema v2），
        //             被旧版覆盖污染的标记由打卡记录反推修正
        // 23 = 1.1.21 修复药箱「库存」排序按粒数而非按到期日排：剩余粒数少的
        //             药未必先吃完（每日消耗量不同），导致更该补的药排在后面。
        //             改为：低于续药提醒线优先 → 够吃到哪天（与卡片显示同源）
        //             → 同天到期再按粒数；排序与卡片接入同一时间基准，跨日
        //             自动刷新；疗程最后一天吃完的药不再判为"库存紧张"；
        //             排序逻辑抽到 domain 层可测；新增 DESIGN.md 固化产品规则
        // 24 = 1.1.22 提醒可靠性大修 + 检查更新：
        //             ① 冗余排闹钟——每个服药时刻同时排未来 3 个发生日的闹钟
        //               （按排程逐日找，隔天/每周药自动跳过空档），单个闹钟被
        //               厂商省电策略吞掉不再断链，任一触发自动补满；requestCode
        //               改为「药×时刻×偏移日」槽位式编码，延后/恢复槽独立槽位，
        //               结构性无碰撞（新增暴力碰撞测试）；通知 id 不带偏移日，
        //               冗余闹钟不产生重复通知；升级自动清理旧编码闹钟
        //             ② 守护闹钟升级——setInexactRepeating 改为精确链式
        //               （触发即自排下一个），MIUI 等对不精确重复闹钟的
        //               大幅延迟不再影响断链自愈
        //             ③ 新增检查更新——仅访问 GitHub Releases 一个地址、
        //               不发送任何个人信息（一天最多查一次）；有新版时今天页
        //               出更新横幅，点击直达下载页；为此新增 INTERNET 权限，
        //               README/关于页隐私文案同步更新（用药数据仍然只存本地）
        // 25 = 1.1.23 锁屏显示完整提醒内容 + 若干界面修复：
        //             ① 锁屏可见药名——三处通知补 setVisibility(PUBLIC)
        //               （通知对象自身默认 PRIVATE 会盖过渠道的
        //               lockscreenVisibility，锁屏只剩占位）；
        //               服药通知去掉 setOngoing——FLAG_ONGOING_EVENT 会被系统
        //               当作常驻/服务型通知、锁屏不展开正文（小米/澎湃实测：
        //               加了 ongoing 锁屏就看不到药名）；「提醒保留到打卡完成」
        //               语义改用 setAutoCancel(false) 实现（点通知进 App 不
        //               自动清掉），设置项标题同步改名
        //             ② 设置页「检查提醒功能是否正常」加顶栏+返回按钮
        //               （首次启动引导时不显示返回；引导是单向流程）
        //             ③ 统计页按时服药率圆环波浪调疏（wavelength 15dp→30dp，
        //               波峰 25→12 个，不再像锯齿）
        //             ④ 更新检查接线回归——1.1.22 提交时接线丢失（重构
        //               MainActivity 时被 git checkout 覆盖），UpdateChecker 成了
        //               从未被调用的死代码，用户收不到更新提示；本版补回
        //               MainActivity 的每日检查 + TodayScreen 横幅接线
        //             ⑤ 删除 3 个零调用的死代码方法（streak / isPaused / logCount）
        versionCode = 25
        versionName = "1.1.23"
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }

    signingConfigs {
        if (hasReleaseSigning) {
            create("release") {
                // storeFile 支持绝对路径，也支持相对 keystore.properties 所在目录，
                // 这样整个 AndroidKeys 目录可以整体搬走/备份到别的机器
                val storePath = keystoreProps.getProperty("storeFile")
                storeFile = File(storePath).takeIf { it.isAbsolute }
                    ?: File(keystorePropsFile.parentFile, storePath)
                storePassword = keystoreProps.getProperty("storePassword")
                keyAlias = keystoreProps.getProperty("keyAlias")
                keyPassword = keystoreProps.getProperty("keyPassword")
                // v2/v3 双开：v2 覆盖 Android 7+，v3 覆盖 Android 9+（含密钥轮换），
                // 老设备用 v2、新设备用 v3，全版本可装。
                // v1 只对 Android 6- 有意义，minSdk 24 用不到，AGP 已默认不产。
                enableV2Signing = true
                enableV3Signing = true
            }
        }
    }

    buildTypes {
        release {
            // 代码压缩+混淆：包更小、也顺带增加逆向难度。
            // 需要保留 kotlinx.serialization 的序列化器，规则已写在 proguard-rules.pro。
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            if (hasReleaseSigning) {
                signingConfig = signingConfigs.getByName("release")
            }
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_11
        targetCompatibility = JavaVersion.VERSION_11
        isCoreLibraryDesugaringEnabled = true
    }

    kotlin {
        compilerOptions {
            jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_11)
        }
    }

    buildFeatures {
        compose = true
    }

    /**
     * 按 CPU 架构拆分 APK。
     * OCR 引擎（libmlkit_google_ocr_pipeline.so）每个架构约 10MB，四份塞在一起
     * 就占了 39MB，而任何一台手机只会用其中一份。拆开后 arm64 版约 20MB。
     *
     * 发布原则：GitHub Release 只上传 arm64-v8a 包（现代安卓手机的主流架构），
     * 其余架构包仅供本地调试/模拟器使用，不上传。universalApk 作为兜底同样只留本地。
     */
    splits {
        abi {
            isEnable = true
            reset()
            include("arm64-v8a", "armeabi-v7a", "x86_64")
            isUniversalApk = true
        }
    }

    packaging {
        resources { excludes += "/META-INF/{AL2.0,LGPL2.1}" }
    }
}

dependencies {
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.lifecycle.runtime.ktx)
    implementation(libs.androidx.lifecycle.viewmodel.compose)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(libs.androidx.activity.compose)
    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.androidx.ui)
    implementation(libs.androidx.ui.graphics)
    implementation(libs.androidx.ui.tooling.preview)
    implementation(libs.androidx.material3)
    implementation(libs.androidx.material.icons.extended)
    implementation(libs.androidx.navigation.compose)
    implementation(libs.kotlinx.serialization.json)


    // 拍照识别药品说明书：CameraX 取景拍照 + ML Kit 中文文字识别（完全离线，照片不上传）
    implementation(libs.androidx.camera.core)
    implementation(libs.androidx.camera.camera2)
    implementation(libs.androidx.camera.lifecycle)
    implementation(libs.androidx.camera.view)
    implementation(libs.mlkit.text.recognition.chinese)

    debugImplementation(libs.androidx.ui.tooling)

    coreLibraryDesugaring(libs.desugar.jdk.libs)
    testImplementation(libs.junit)
    androidTestImplementation(libs.androidx.test.ext.junit)
    androidTestImplementation(libs.androidx.test.runner)
}
