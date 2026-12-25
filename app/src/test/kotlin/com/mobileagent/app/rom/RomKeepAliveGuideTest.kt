package com.mobileagent.app.rom

import org.junit.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class RomKeepAliveGuideTest {

    @Test
    fun detectRomRecognizesXiaomiFamily() {
        assertEquals(RomFamily.XIAOMI, RomKeepAliveGuide.detectRom("Xiaomi", "Xiaomi", "HyperOS 2.0"))
        assertEquals(RomFamily.XIAOMI, RomKeepAliveGuide.detectRom("Xiaomi", "Redmi", "MIUI 14"))
        assertEquals(RomFamily.XIAOMI, RomKeepAliveGuide.detectRom("Xiaomi", "POCO", "MIUI 14"))
        assertEquals(RomFamily.XIAOMI, RomKeepAliveGuide.detectRom("Xiaomi", "Redmi", null))
        assertEquals(RomFamily.XIAOMI, RomKeepAliveGuide.detectRom(null, null, "HyperOS"))
    }

    @Test
    fun detectRomRecognizesHuaweiAndHonor() {
        assertEquals(RomFamily.HUAWEI_HONOR, RomKeepAliveGuide.detectRom("HUAWEI", "HUAWEI", "HarmonyOS 4.2"))
        assertEquals(RomFamily.HUAWEI_HONOR, RomKeepAliveGuide.detectRom("HUAWEI", "HONOR", "EMUI 13"))
        assertEquals(RomFamily.HUAWEI_HONOR, RomKeepAliveGuide.detectRom("HONOR", "HONOR", "MagicOS 8.0"))
        assertEquals(RomFamily.HUAWEI_HONOR, RomKeepAliveGuide.detectRom("HONOR", "HONOR", null))
        assertEquals(RomFamily.HUAWEI_HONOR, RomKeepAliveGuide.detectRom(null, null, "HarmonyOS"))
    }

    @Test
    fun detectRomRecognizesOppoFamily() {
        assertEquals(RomFamily.OPPO_FAMILY, RomKeepAliveGuide.detectRom("OPPO", "OPPO", "ColorOS 14"))
        assertEquals(RomFamily.OPPO_FAMILY, RomKeepAliveGuide.detectRom("OnePlus", "OnePlus", "OxygenOS 14"))
        assertEquals(RomFamily.OPPO_FAMILY, RomKeepAliveGuide.detectRom("realme", "realme", "Realme UI 5.0"))
        assertEquals(RomFamily.OPPO_FAMILY, RomKeepAliveGuide.detectRom("OPPO", "OnePlus", null))
        assertEquals(RomFamily.OPPO_FAMILY, RomKeepAliveGuide.detectRom("unknown", "unknown", "ColorOS 13"))
    }

    @Test
    fun detectRomRecognizesVivoFamily() {
        assertEquals(RomFamily.VIVO_FAMILY, RomKeepAliveGuide.detectRom("vivo", "vivo", "OriginOS 4"))
        assertEquals(RomFamily.VIVO_FAMILY, RomKeepAliveGuide.detectRom("vivo", "iQOO", "Funtouch OS 14"))
        assertEquals(RomFamily.VIVO_FAMILY, RomKeepAliveGuide.detectRom("iQOO", "iQOO", null))
        assertEquals(RomFamily.VIVO_FAMILY, RomKeepAliveGuide.detectRom(null, null, "OriginOS"))
    }

    @Test
    fun detectRomRecognizesMeizuAndSamsung() {
        assertEquals(RomFamily.MEIZU, RomKeepAliveGuide.detectRom("Meizu", "meizu", "Flyme 10"))
        assertEquals(RomFamily.MEIZU, RomKeepAliveGuide.detectRom("Meizu", "Meizu", null))
        assertEquals(RomFamily.SAMSUNG, RomKeepAliveGuide.detectRom("samsung", "samsung", "One UI 6.1"))
        assertEquals(RomFamily.SAMSUNG, RomKeepAliveGuide.detectRom(null, null, "One UI 6.0"))
    }

    @Test
    fun detectRomFallsBackToGenericForGooglePixelAndUnknown() {
        assertEquals(RomFamily.GENERIC_ANDROID, RomKeepAliveGuide.detectRom("Google", "google", "Android 15"))
        assertEquals(RomFamily.GENERIC_ANDROID, RomKeepAliveGuide.detectRom("Google", "Pixel 8", "Android 14"))
        assertEquals(RomFamily.GENERIC_ANDROID, RomKeepAliveGuide.detectRom("unknown", "unknown", null))
        assertEquals(RomFamily.GENERIC_ANDROID, RomKeepAliveGuide.detectRom(null, null, null))
        assertEquals(RomFamily.GENERIC_ANDROID, RomKeepAliveGuide.detectRom("", "", ""))
    }

    @Test
    fun allGuidesCoversEveryRomFamilyInOrder() {
        val guides = RomKeepAliveGuide.allGuides()
        assertEquals(RomFamily.entries.toList(), guides.map { it.family })
        assertEquals(RomFamily.entries.size, guides.size)
        guides.forEach { profile ->
            assertEquals(profile, RomKeepAliveGuide.getGuide(profile.family))
        }
    }

    @Test
    fun everyGuideHasNonEmptyStepsAndValidIntentTargets() {
        RomFamily.entries.forEach { family ->
            val profile = RomKeepAliveGuide.getGuide(family)
            assertEquals(family, profile.family)
            assertTrue(profile.headline.isNotBlank(), "${family.name} headline should not be blank")
            assertTrue(profile.riskNote.isNotBlank(), "${family.name} riskNote should not be blank")
            assertTrue(profile.steps.size >= 5, "${family.name} should have at least 5 checklist steps")

            profile.steps.forEach { step ->
                assertTrue(step.title.isNotBlank(), "${family.name} step title should not be blank")
                assertTrue(step.detail.isNotBlank(), "${family.name} step detail should not be blank")
                step.actionLabel?.let { label ->
                    assertTrue(label.isNotBlank(), "${family.name} actionLabel should not be blank")
                }
                if (step.actionLabel == null) {
                    assertTrue(
                        step.intentTargets.isEmpty(),
                        "${family.name} manual step '${step.title}' should not declare launch targets",
                    )
                }
                step.intentTargets.forEach { target ->
                    assertTrue(
                        target.packageName.isNotBlank(),
                        "${family.name} target packageName should not be blank",
                    )
                    assertTrue(
                        target.packageName.none { it.isWhitespace() },
                        "${family.name} target packageName should not contain whitespace",
                    )
                    assertTrue(
                        target.className != null || target.action != null,
                        "${family.name} target must declare className or action",
                    )
                    target.className?.let { className ->
                        assertTrue(className.isNotBlank())
                        assertTrue(!className.startsWith("."), "className should be fully qualified")
                        assertTrue(!className.contains('/'), "className should not contain '/'")
                        assertTrue(className.none { it.isWhitespace() })
                    }
                    target.action?.let { action ->
                        assertTrue(action.isNotBlank())
                        assertTrue(action.none { it.isWhitespace() })
                    }
                }
            }

            assertTrue(
                profile.steps.any { it.intentTargets.isNotEmpty() },
                "${family.name} should expose at least one launchable settings target",
            )
        }
    }

    @Test
    fun everyGuideCoversRequiredKeepAliveCategoriesInOrder() {
        val expectedTitleKeywords = listOf("自启动", "电池", "最近任务", "悬浮窗", "无障碍")
        RomFamily.entries.forEach { family ->
            val profile = RomKeepAliveGuide.getGuide(family)
            assertEquals(
                expectedTitleKeywords.size,
                profile.steps.size,
                "${family.name} should have 5 keep-alive checklist steps",
            )
            expectedTitleKeywords.forEachIndexed { index, keyword ->
                assertTrue(
                    profile.steps[index].title.contains(keyword),
                    "${family.name} step ${index + 1} title should mention '$keyword', was '${profile.steps[index].title}'",
                )
            }
        }
    }

    @Test
    fun chineseRomGuidesContainExpectedVendorTargets() {
        val xiaomi = RomKeepAliveGuide.getGuide(RomFamily.XIAOMI)
        assertHasComponent(
            xiaomi,
            "com.miui.securitycenter",
            "com.miui.securitycenter.permcenter.autostart.AutoStartManagementActivity",
        )
        assertHasPackage(xiaomi, "com.miui.powerkeeper")
        assertHasPackage(xiaomi, "com.miui.securitycenter")

        val huawei = RomKeepAliveGuide.getGuide(RomFamily.HUAWEI_HONOR)
        assertHasComponent(
            huawei,
            "com.huawei.systemmanager",
            "com.huawei.systemmanager.startupmgr.ui.StartupNormalAppListActivity",
        )
        assertHasPackage(huawei, "com.huawei.systemmanager")

        val oppo = RomKeepAliveGuide.getGuide(RomFamily.OPPO_FAMILY)
        assertHasPackage(oppo, "com.coloros.safecenter")
        assertHasPackage(oppo, "com.coloros.oppoguardelf")
        assertTrue(
            allTargets(oppo).any {
                it.packageName == "com.coloros.safecenter" &&
                    it.className?.endsWith("StartupAppListActivity") == true
            },
            "OPPO guide should include ColorOS StartupAppListActivity",
        )
        assertHasComponent(
            oppo,
            "com.oneplus.security",
            "com.oneplus.security.chainlaunch.view.ChainLaunchAppListActivity",
        )

        val vivo = RomKeepAliveGuide.getGuide(RomFamily.VIVO_FAMILY)
        assertHasComponent(
            vivo,
            "com.iqoo.secure",
            "com.iqoo.secure.ui.phoneoptimize.BgStartUpManager",
        )
        assertHasPackage(vivo, "com.vivo.permissionmanager")

        val meizu = RomKeepAliveGuide.getGuide(RomFamily.MEIZU)
        assertHasComponent(
            meizu,
            "com.meizu.safe",
            "com.meizu.safe.permission.SmartBGActivity",
        )
        assertTrue(
            allTargets(meizu).any {
                it.packageName == "com.meizu.safe" && it.action == "com.meizu.safe.security.SHOW_APPSEC"
            },
            "Meizu guide should include Flyme SHOW_APPSEC action target",
        )
    }

    @Test
    fun samsungAndGenericGuidesProvideLaunchableSettings() {
        val samsung = RomKeepAliveGuide.getGuide(RomFamily.SAMSUNG)
        assertHasPackage(samsung, "com.samsung.android.lool")

        val generic = RomKeepAliveGuide.getGuide(RomFamily.GENERIC_ANDROID)
        assertTrue(
            allTargets(generic).any {
                it.action == "android.settings.IGNORE_BATTERY_OPTIMIZATION_SETTINGS"
            },
            "Generic guide should include standard battery optimization settings action",
        )
        assertTrue(
            generic.steps.any { it.actionLabel != null && it.intentTargets.isEmpty() },
            "Generic guide should rely on app-details fallback for steps without vendor targets",
        )
    }

    @Test
    fun everyGuideProvidesAccessibilitySettingsAction() {
        RomFamily.entries.forEach { family ->
            val profile = RomKeepAliveGuide.getGuide(family)
            assertTrue(
                allTargets(profile).any { it.action == "android.settings.ACCESSIBILITY_SETTINGS" },
                "${family.name} should expose accessibility settings action",
            )
        }
    }

    private fun allTargets(profile: RomGuideProfile): List<RomIntentTarget> =
        profile.steps.flatMap { it.intentTargets }

    private fun assertHasComponent(
        profile: RomGuideProfile,
        packageName: String,
        className: String,
    ) {
        val found = allTargets(profile).any {
            it.packageName == packageName && it.className == className
        }
        assertTrue(found, "${profile.family.name} missing component $packageName/$className")
    }

    private fun assertHasPackage(
        profile: RomGuideProfile,
        packageName: String,
    ) {
        val found = allTargets(profile).any { it.packageName == packageName }
        assertTrue(found, "${profile.family.name} missing target package $packageName")
    }
}
