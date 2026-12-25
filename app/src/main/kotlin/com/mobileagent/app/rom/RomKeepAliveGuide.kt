package com.mobileagent.app.rom

/**
 * 国产 Android 定制系统家族分类，用于生成对应的后台保活引导清单。
 */
enum class RomFamily(val displayName: String, val systemName: String) {
    XIAOMI("小米 / Redmi", "HyperOS / MIUI"),
    HUAWEI_HONOR("华为 / 荣耀", "HarmonyOS / EMUI / MagicOS"),
    OPPO_FAMILY("OPPO / 一加 / 真我", "ColorOS / OxygenOS / RealmeUI"),
    VIVO_FAMILY("vivo / iQOO", "OriginOS / FuntouchOS"),
    MEIZU("魅族", "Flyme"),
    SAMSUNG("三星", "One UI"),
    GENERIC_ANDROID("原生 Android / 其他厂商", "AOSP / Pixel"),
}

/**
 * 引导页可尝试打开的系统设置目标。
 *
 * - [className] 非空时：优先按显式组件 `ComponentName(packageName, className)` 启动；
 * - [className] 为空且 [action] 非空时：按隐式 Action 启动（[packageName] 可作为限定包名）；
 * - 所有目标都无法解析或启动抛异常时，UI 应回退到 `Settings.ACTION_APPLICATION_DETAILS_SETTINGS`。
 */
data class RomIntentTarget(
    val packageName: String,
    val className: String? = null,
    val action: String? = null,
)

/**
 * 一条保活设置项。
 *
 * [actionLabel] 非空表示 UI 应展示可点击按钮：按顺序尝试 [intentTargets]，全部失败则回退到应用详情页；
 * [actionLabel] 为空表示纯手动说明项，仅展示标题与说明。
 */
data class KeepAliveChecklistStep(
    val title: String,
    val detail: String,
    val actionLabel: String? = null,
    val intentTargets: List<RomIntentTarget> = emptyList(),
)

data class RomGuideProfile(
    val family: RomFamily,
    val headline: String,
    val riskNote: String,
    val steps: List<KeepAliveChecklistStep>,
)

object RomKeepAliveGuide {
    private const val SETTINGS_PACKAGE = "com.android.settings"
    private const val ACTION_IGNORE_BATTERY_OPTIMIZATION = "android.settings.IGNORE_BATTERY_OPTIMIZATION_SETTINGS"
    private const val ACTION_ACCESSIBILITY_SETTINGS = "android.settings.ACCESSIBILITY_SETTINGS"

    fun detectRom(manufacturer: String?, brand: String?, display: String? = null): RomFamily {
        val fields = listOfNotNull(manufacturer, brand, display)
            .map { it.trim().lowercase() }
            .filter { it.isNotEmpty() }
        if (fields.isEmpty()) return RomFamily.GENERIC_ANDROID
        val compactFields = fields.map { field -> field.filter { it.isLetterOrDigit() } }

        fun matchesAny(vararg tokens: String): Boolean = tokens.any { token ->
            val compactToken = token.filter { it.isLetterOrDigit() }
            fields.any { it.contains(token) } ||
                (compactToken.isNotEmpty() && compactFields.any { it.contains(compactToken) })
        }

        return when {
            matchesAny("xiaomi", "redmi", "poco", "miui", "hyperos") -> RomFamily.XIAOMI
            matchesAny("huawei", "honor", "harmony", "emui", "magic") -> RomFamily.HUAWEI_HONOR
            matchesAny("oppo", "oneplus", "realme", "coloros", "oxygen", "oplus") -> RomFamily.OPPO_FAMILY
            matchesAny("vivo", "iqoo", "originos", "funtouch") -> RomFamily.VIVO_FAMILY
            matchesAny("meizu", "flyme") -> RomFamily.MEIZU
            matchesAny("samsung", "oneui") -> RomFamily.SAMSUNG
            else -> RomFamily.GENERIC_ANDROID
        }
    }

    fun getGuide(family: RomFamily): RomGuideProfile = when (family) {
        RomFamily.XIAOMI -> xiaomiGuide
        RomFamily.HUAWEI_HONOR -> huaweiHonorGuide
        RomFamily.OPPO_FAMILY -> oppoFamilyGuide
        RomFamily.VIVO_FAMILY -> vivoFamilyGuide
        RomFamily.MEIZU -> meizuGuide
        RomFamily.SAMSUNG -> samsungGuide
        RomFamily.GENERIC_ANDROID -> genericAndroidGuide
    }

    fun allGuides(): List<RomGuideProfile> = RomFamily.entries.map(::getGuide)

    private fun component(packageName: String, className: String): RomIntentTarget =
        RomIntentTarget(packageName = packageName, className = className)

    private fun actionTarget(
        action: String,
        packageName: String = SETTINGS_PACKAGE,
    ): RomIntentTarget = RomIntentTarget(packageName = packageName, action = action)

    private val xiaomiGuide = RomGuideProfile(
        family = RomFamily.XIAOMI,
        headline = "小米 / Redmi（HyperOS / MIUI）默认严格限制后台自启动与链式唤醒，建议逐项完成以下 5 项保活设置。",
        riskNote = "HyperOS 不同版本的系统管家组件名可能变化；若厂商页面无法打开，会自动回退到应用详情页，请按步骤说明手动设置。",
        steps = listOf(
            KeepAliveChecklistStep(
                title = "允许自启动",
                detail = "进入「自启动管理」，找到本应用并开启自启动；同时确认「关联启动」未被限制，避免任务跳转到其他 App 后被系统阻断。",
                actionLabel = "打开自启动管理",
                intentTargets = listOf(
                    component(
                        "com.miui.securitycenter",
                        "com.miui.securitycenter.permcenter.autostart.AutoStartManagementActivity",
                    ),
                ),
            ),
            KeepAliveChecklistStep(
                title = "电池策略设为无限制",
                detail = "进入「省电策略 / 后台运行」设置，将本应用的省电策略设为「无限制」并允许后台运行，不要停留在「智能限制」或「省电模式」。",
                actionLabel = "打开省电策略设置",
                intentTargets = listOf(
                    component(
                        "com.miui.securitycenter",
                        "com.miui.powerkeeper.ui.HiddenAppsConfigActivity",
                    ),
                    component(
                        "com.miui.powerkeeper",
                        "com.miui.powerkeeper.ui.HiddenAppsConfigActivity",
                    ),
                    component(
                        "com.miui.securitycenter",
                        "com.miui.powerkeeper.ui.HiddenAppsContainerManagementActivity",
                    ),
                    actionTarget(ACTION_IGNORE_BATTERY_OPTIMIZATION),
                ),
            ),
            KeepAliveChecklistStep(
                title = "锁定最近任务卡片",
                detail = "打开系统最近任务（多任务）界面，长按或下拉本应用卡片并点击锁形图标锁定，避免一键清理时被误杀。",
            ),
            KeepAliveChecklistStep(
                title = "开启后台弹出界面与悬浮窗权限",
                detail = "在「权限管理 / 其他权限」中为本应用允许「后台弹出界面」「显示悬浮窗」「自启动」；如使用通知栏控制，还需允许通知权限。",
                actionLabel = "打开权限管理",
                intentTargets = listOf(
                    component(
                        "com.miui.securitycenter",
                        "com.miui.permcenter.permissions.PermissionsEditorActivity",
                    ),
                    component(
                        "com.miui.securitycenter",
                        "com.miui.permcenter.permissions.AppPermissionsEditorActivity",
                    ),
                ),
            ),
            KeepAliveChecklistStep(
                title = "保持无障碍服务稳定",
                detail = "完成以上设置后，在「无障碍」中确认 MobileAgent 已开启。MIUI/HyperOS 可能在后台清理或重启后关闭无障碍服务，若掉线请返回此处重新开启。",
                actionLabel = "打开无障碍设置",
                intentTargets = listOf(
                    actionTarget(ACTION_ACCESSIBILITY_SETTINGS),
                ),
            ),
        ),
    )

    private val huaweiHonorGuide = RomGuideProfile(
        family = RomFamily.HUAWEI_HONOR,
        headline = "华为 / 荣耀（HarmonyOS / EMUI / MagicOS）会严格限制后台启动与关联唤醒，建议在「应用启动管理」中手动管理本应用。",
        riskNote = "部分 HarmonyOS / MagicOS 版本把自启动、关联启动与电池管理合并到「应用启动管理」，且荣耀新机型使用 com.hihonor.* 组件；若厂商页面无法打开，会自动回退到应用详情页。",
        steps = listOf(
            KeepAliveChecklistStep(
                title = "允许自启动与后台活动",
                detail = "进入「应用启动管理」，关闭本应用的「自动管理」，手动开启「允许自启动」「允许关联启动」「允许后台活动」三项。",
                actionLabel = "打开应用启动管理",
                intentTargets = listOf(
                    component(
                        "com.huawei.systemmanager",
                        "com.huawei.systemmanager.startupmgr.ui.StartupNormalAppListActivity",
                    ),
                    component(
                        "com.huawei.systemmanager",
                        "com.huawei.systemmanager.appcontrol.activity.StartupAppControlActivity",
                    ),
                    component(
                        "com.huawei.systemmanager",
                        "com.huawei.systemmanager.optimize.bootstart.BootStartActivity",
                    ),
                    component(
                        "com.hihonor.systemmanager",
                        "com.huawei.systemmanager.startupmgr.ui.StartupNormalAppListActivity",
                    ),
                    component(
                        "com.hihonor.systemmanager",
                        "com.hihonor.systemmanager.startupmgr.ui.StartupNormalAppListActivity",
                    ),
                    component(
                        "com.hihonor.devicemanager",
                        "com.hihonor.devicemanager.mainscreen.MainScreenActivity",
                    ),
                ),
            ),
            KeepAliveChecklistStep(
                title = "电池优化设为不限制",
                detail = "进入「电池 -> 应用启动管理 / 耗电管理」或系统「忽略电池优化」列表，将本应用设为「不允许优化 / 不限制」，避免锁屏后冻结后台任务。",
                actionLabel = "打开电池管理",
                intentTargets = listOf(
                    component(
                        "com.huawei.systemmanager",
                        "com.huawei.systemmanager.optimize.process.ProtectActivity",
                    ),
                    component(
                        "com.huawei.systemmanager",
                        "com.huawei.systemmanager.power.ui.HwPowerManagerActivity",
                    ),
                    actionTarget(ACTION_IGNORE_BATTERY_OPTIMIZATION),
                ),
            ),
            KeepAliveChecklistStep(
                title = "锁定最近任务卡片",
                detail = "打开最近任务界面，下滑或长按本应用卡片并点击锁形图标锁定，防止「一键清理」结束任务。",
            ),
            KeepAliveChecklistStep(
                title = "管理后台弹窗、悬浮窗与通知权限",
                detail = "华为 / 荣耀没有独立的「后台弹出界面」开关，其行为由「应用启动管理」中的后台活动权限控制；同时请在应用详情页的「权限」中允许通知与悬浮窗（显示在其他应用上层）。",
                actionLabel = "打开应用详情页",
            ),
            KeepAliveChecklistStep(
                title = "保持无障碍服务稳定",
                detail = "在「无障碍」中确认 MobileAgent 已开启。华为 / 荣耀部分版本会在应用被强行停止或长时间后台后关闭无障碍服务，请配合电池白名单与最近任务锁定使用，掉线后重新开启。",
                actionLabel = "打开无障碍设置",
                intentTargets = listOf(
                    actionTarget(ACTION_ACCESSIBILITY_SETTINGS),
                ),
            ),
        ),
    )

    private val oppoFamilyGuide = RomGuideProfile(
        family = RomFamily.OPPO_FAMILY,
        headline = "OPPO / 一加 / 真我（ColorOS / OxygenOS / RealmeUI）默认禁止第三方应用自启动与后台弹出，请逐项放行本应用。",
        riskNote = "ColorOS 12 及以上版本逐步切换至 com.oplus.* 系统组件；本清单会依次尝试新旧组件，全部失败时回退到应用详情页。",
        steps = listOf(
            KeepAliveChecklistStep(
                title = "允许自启动与关联启动",
                detail = "进入「自启动管理」，开启本应用的「允许自启动」；如有「关联启动」选项也一并允许，避免跳转其他 App 后任务链被截断。",
                actionLabel = "打开自启动管理",
                intentTargets = listOf(
                    component(
                        "com.coloros.safecenter",
                        "com.coloros.safecenter.permission.startup.StartupAppListActivity",
                    ),
                    component(
                        "com.coloros.safecenter",
                        "com.coloros.safecenter.startupapp.StartupAppListActivity",
                    ),
                    component(
                        "com.oplus.safecenter",
                        "com.oplus.safecenter.permission.startup.StartupAppListActivity",
                    ),
                    component(
                        "com.oplus.safecenter",
                        "com.oplus.safecenter.startupapp.StartupAppListActivity",
                    ),
                    component(
                        "com.oneplus.security",
                        "com.oneplus.security.chainlaunch.view.ChainLaunchAppListActivity",
                    ),
                    component(
                        "com.oppo.safe",
                        "com.oppo.safe.permission.startup.StartupAppListActivity",
                    ),
                ),
            ),
            KeepAliveChecklistStep(
                title = "电池策略设为无限制",
                detail = "进入电池 / 耗电管理，关闭本应用的「智能省电限制」，允许「后台运行」与「后台高耗电」；并在系统电池优化列表中选择「不优化」。",
                actionLabel = "打开耗电管理",
                intentTargets = listOf(
                    component(
                        "com.coloros.oppoguardelf",
                        "com.coloros.powermanager.fuelgaue.PowerUsageModelActivity",
                    ),
                    component(
                        "com.coloros.oppoguardelf",
                        "com.coloros.powermanager.fuelgaue.PowerConsumptionActivity",
                    ),
                    actionTarget(ACTION_IGNORE_BATTERY_OPTIMIZATION),
                ),
            ),
            KeepAliveChecklistStep(
                title = "锁定最近任务卡片",
                detail = "打开最近任务界面，点击本应用卡片右上角菜单（或长按卡片）选择「锁定」，避免清理后台时被结束。",
            ),
            KeepAliveChecklistStep(
                title = "开启后台弹出界面与悬浮窗权限",
                detail = "在「权限管理」中允许本应用「悬浮窗」「后台弹出界面」「通知」等权限；ColorOS 的「后台弹出界面」默认禁止第三方应用，需要手动允许。",
                actionLabel = "打开权限管理",
                intentTargets = listOf(
                    component(
                        "com.coloros.safecenter",
                        "com.coloros.safecenter.sysfloatwindow.FloatWindowListActivity",
                    ),
                    component(
                        "com.coloros.safecenter",
                        "com.coloros.safecenter.permission.PermissionManagerActivity",
                    ),
                    component(
                        "com.color.safecenter",
                        "com.color.safecenter.permission.PermissionManagerActivity",
                    ),
                    component(
                        "com.oplus.safecenter",
                        "com.oplus.safecenter.permission.PermissionManagerActivity",
                    ),
                ),
            ),
            KeepAliveChecklistStep(
                title = "保持无障碍服务稳定",
                detail = "在「无障碍」中确认 MobileAgent 已开启。ColorOS 在后台清理后可能关闭无障碍，请配合自启动、后台无限制与最近任务锁定，掉线后返回重新开启。",
                actionLabel = "打开无障碍设置",
                intentTargets = listOf(
                    actionTarget(ACTION_ACCESSIBILITY_SETTINGS),
                ),
            ),
        ),
    )

    private val vivoFamilyGuide = RomGuideProfile(
        family = RomFamily.VIVO_FAMILY,
        headline = "vivo / iQOO（OriginOS / FuntouchOS）需要在「自启动」「后台高耗电」与「权限管理」中放行本应用。",
        riskNote = "OriginOS 与 FuntouchOS 的设置入口名称略有差异；若厂商页面无法打开，会自动回退到应用详情页。",
        steps = listOf(
            KeepAliveChecklistStep(
                title = "允许自启动",
                detail = "进入「自启动管理 / 后台启动管理」，将本应用加入白名单，并允许自启动与关联启动。",
                actionLabel = "打开自启动管理",
                intentTargets = listOf(
                    component("com.iqoo.secure", "com.iqoo.secure.ui.phoneoptimize.BgStartUpManager"),
                    component(
                        "com.vivo.permissionmanager",
                        "com.vivo.permissionmanager.activity.BgStartUpManagerActivity",
                    ),
                    component("com.iqoo.secure", "com.iqoo.secure.ui.phoneoptimize.AddWhiteListActivity"),
                ),
            ),
            KeepAliveChecklistStep(
                title = "允许后台高耗电（电池无限制）",
                detail = "在电池设置中关闭本应用的省电限制，选择「允许后台高耗电 / 无限制」，并把本应用加入系统电池优化白名单。",
                actionLabel = "打开电池优化设置",
                intentTargets = listOf(
                    actionTarget(ACTION_IGNORE_BATTERY_OPTIMIZATION),
                ),
            ),
            KeepAliveChecklistStep(
                title = "锁定最近任务卡片",
                detail = "打开最近任务界面，长按本应用卡片或点击卡片菜单选择「锁定」，防止一键清理时被杀死。",
            ),
            KeepAliveChecklistStep(
                title = "开启后台弹出界面与悬浮窗权限",
                detail = "在「权限管理」中允许本应用「悬浮窗」「后台弹出界面」「自启动」「通知」等权限；若系统未提供对应开关，保持默认允许即可。",
                actionLabel = "打开权限管理",
                intentTargets = listOf(
                    component(
                        "com.vivo.permissionmanager",
                        "com.vivo.permissionmanager.activity.PurviewTabActivity",
                    ),
                    component(
                        "com.vivo.permissionmanager",
                        "com.vivo.permissionmanager.activity.SoftPermissionDetailActivity",
                    ),
                ),
            ),
            KeepAliveChecklistStep(
                title = "保持无障碍服务稳定",
                detail = "在「无障碍」中确认 MobileAgent 已开启。vivo / iQOO 在应用被强行停止或开启省电模式时可能关闭无障碍服务，请完成自启动与后台高耗电设置，掉线后重新开启。",
                actionLabel = "打开无障碍设置",
                intentTargets = listOf(
                    actionTarget(ACTION_ACCESSIBILITY_SETTINGS),
                ),
            ),
        ),
    )

    private val meizuGuide = RomGuideProfile(
        family = RomFamily.MEIZU,
        headline = "魅族（Flyme）需要开启自启动、关闭省电限制，并在权限管理中允许本应用后台运行。",
        riskNote = "Flyme 版本差异较大，部分系统组件名可能失效；若厂商页面无法打开，会自动回退到应用详情页。",
        steps = listOf(
            KeepAliveChecklistStep(
                title = "允许自启动与后台运行",
                detail = "进入「手机管家 -> 权限管理 -> 自启动管理 / 后台管理」，允许本应用自启动与后台运行。",
                actionLabel = "打开权限与后台管理",
                intentTargets = listOf(
                    component("com.meizu.safe", "com.meizu.safe.permission.SmartBGActivity"),
                    RomIntentTarget(
                        packageName = "com.meizu.safe",
                        action = "com.meizu.safe.security.SHOW_APPSEC",
                    ),
                ),
            ),
            KeepAliveChecklistStep(
                title = "关闭电池省电限制",
                detail = "在「设置 -> 电池」中关闭对本应用的智能省电限制，并在「权限管理 -> 后台管理」中将其设为「允许后台运行」。",
                actionLabel = "打开省电与后台管理",
                intentTargets = listOf(
                    component("com.meizu.safe", "com.meizu.safe.permission.SmartBGActivity"),
                    actionTarget(ACTION_IGNORE_BATTERY_OPTIMIZATION),
                ),
            ),
            KeepAliveChecklistStep(
                title = "锁定最近任务卡片",
                detail = "打开最近任务界面，长按本应用卡片选择锁定（若系统支持），清理后台时保留本应用。",
            ),
            KeepAliveChecklistStep(
                title = "开启后台弹窗、悬浮窗与通知权限",
                detail = "在「手机管家 -> 权限管理」中允许本应用的「悬浮窗」「后台弹出界面」「通知」等权限；若 Flyme 未提供独立开关，以应用详情页中的权限设置为准。",
                actionLabel = "打开应用详情页",
            ),
            KeepAliveChecklistStep(
                title = "保持无障碍服务稳定",
                detail = "在「无障碍」中确认 MobileAgent 已开启。Flyme 清理后台或重启后可能关闭无障碍服务，请关闭省电限制并允许后台运行，掉线后返回重新开启。",
                actionLabel = "打开无障碍设置",
                intentTargets = listOf(
                    actionTarget(ACTION_ACCESSIBILITY_SETTINGS),
                ),
            ),
        ),
    )

    private val samsungGuide = RomGuideProfile(
        family = RomFamily.SAMSUNG,
        headline = "三星（One UI）需要将本应用加入「从不休眠的应用」，并关闭电池与后台使用限制。",
        riskNote = "One UI 版本与国行 / 国际版系统管理器组件略有差异，国行组件可能受系统权限限制；若厂商组件无法打开，会自动回退到应用详情页。",
        steps = listOf(
            KeepAliveChecklistStep(
                title = "关闭后台休眠限制（允许自启动与后台活动）",
                detail = "进入「设备维护 / 智能管理器 -> 电池 -> 后台使用限制」，将本应用加入「从不休眠的应用」，并关闭「让未使用的应用进入休眠」。",
                actionLabel = "打开电池与设备维护",
                intentTargets = listOf(
                    component(
                        "com.samsung.android.lool",
                        "com.samsung.android.sm.battery.ui.BatteryActivity",
                    ),
                    component(
                        "com.samsung.android.lool",
                        "com.samsung.android.sm.ui.battery.BatteryActivity",
                    ),
                    component(
                        "com.samsung.android.sm_cn",
                        "com.samsung.android.sm.ui.battery.BatteryActivity",
                    ),
                ),
            ),
            KeepAliveChecklistStep(
                title = "关闭电池优化",
                detail = "在「设置 -> 应用 -> MobileAgent -> 电池」中选择「不受限制」，并在系统电池优化列表中允许本应用后台运行。",
                actionLabel = "打开电池优化设置",
                intentTargets = listOf(
                    actionTarget(ACTION_IGNORE_BATTERY_OPTIMIZATION),
                ),
            ),
            KeepAliveChecklistStep(
                title = "锁定最近任务卡片",
                detail = "打开最近任务界面，点击本应用图标或长按卡片，选择「保持打开 / 锁定此应用」（部分 One UI 版本支持），清理后台时保留本应用。",
            ),
            KeepAliveChecklistStep(
                title = "允许悬浮窗与通知权限",
                detail = "在「设置 -> 应用 -> MobileAgent -> 权限」中允许「通知」与「显示在其他应用上层（悬浮窗）」，避免后台弹窗和悬浮状态条被拦截。",
                actionLabel = "打开应用详情页",
            ),
            KeepAliveChecklistStep(
                title = "保持无障碍服务稳定",
                detail = "在「无障碍」中确认 MobileAgent 已开启。One UI 的「如果应用未使用则移除权限」可能在长期未打开应用后撤销无障碍权限，请在应用详情页关闭该选项，掉线后重新开启。",
                actionLabel = "打开无障碍设置",
                intentTargets = listOf(
                    actionTarget(ACTION_ACCESSIBILITY_SETTINGS),
                ),
            ),
        ),
    )

    private val genericAndroidGuide = RomGuideProfile(
        family = RomFamily.GENERIC_ANDROID,
        headline = "原生 Android / Pixel 没有厂商自启动管家，主要需要在「应用详情 -> 电池」与无障碍设置中放行本应用。",
        riskNote = "不同厂商定制系统可能有额外省电策略；若系统页面无法跳转，会自动回退到应用详情页。",
        steps = listOf(
            KeepAliveChecklistStep(
                title = "允许后台运行与自启动",
                detail = "原生 Android 没有独立的自启动管理，请在「应用详情 -> 电池」中选择「不受限制」并允许后台使用；部分定制系统仍可能在手机管家或开发者选项中限制后台。",
                actionLabel = "打开应用详情页",
            ),
            KeepAliveChecklistStep(
                title = "关闭电池优化",
                detail = "在系统「电池优化」列表中将本应用设为「不优化 / 不受限制」，避免 Doze 模式在锁屏后冻结任务。",
                actionLabel = "打开电池优化设置",
                intentTargets = listOf(
                    actionTarget(ACTION_IGNORE_BATTERY_OPTIMIZATION),
                ),
            ),
            KeepAliveChecklistStep(
                title = "锁定最近任务卡片",
                detail = "打开最近任务界面，将本应用卡片锁定（部分原生或轻定制系统不支持加锁，可跳过此步）。",
            ),
            KeepAliveChecklistStep(
                title = "允许悬浮窗与通知权限",
                detail = "在「应用详情」中允许通知；如需显示悬浮状态条、审批与人工接管弹窗，请同时开启「显示在其他应用上层」权限，并关闭「如果应用未使用则暂停应用活动」。",
                actionLabel = "打开应用详情页",
            ),
            KeepAliveChecklistStep(
                title = "保持无障碍服务稳定",
                detail = "在「无障碍」中确认 MobileAgent 已开启。Android 13 及以上可在应用详情中关闭「如果应用未使用则移除权限」，防止长期未打开应用后无障碍被撤销，掉线后请重新开启。",
                actionLabel = "打开无障碍设置",
                intentTargets = listOf(
                    actionTarget(ACTION_ACCESSIBILITY_SETTINGS),
                ),
            ),
        ),
    )
}
