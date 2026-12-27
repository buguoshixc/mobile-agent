package com.mobileagent.automation.perception

import com.mobileagent.core.model.ForegroundAppInfo
import com.mobileagent.core.model.RawUiNode
import com.mobileagent.core.model.SomCoordinateMapper
import com.mobileagent.core.model.UiBounds
import org.junit.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class UiTreePrunerTest {

    private val screenWidth = 1080
    private val screenHeight = 2400
    private val shopApp = ForegroundAppInfo(
        packageName = "com.example.shop",
        appName = "示例商城",
        activityName = "com.example.shop.MainActivity",
    )

    private fun node(
        key: String,
        parent: String? = null,
        bounds: UiBounds = UiBounds(0, 0, 100, 100),
        text: String? = null,
        contentDescription: String? = null,
        hintText: String? = null,
        clickable: Boolean = false,
        longClickable: Boolean = false,
        editable: Boolean = false,
        checkable: Boolean = false,
        checked: Boolean = false,
        scrollable: Boolean = false,
        password: Boolean = false,
        visible: Boolean = true,
        enabled: Boolean = true,
        packageName: String? = "com.example.shop",
        className: String? = null,
        viewId: String? = null,
    ): RawUiNode = RawUiNode(
        nodeKey = key,
        parentKey = parent,
        packageName = packageName,
        viewIdResourceName = viewId,
        className = className,
        text = text,
        contentDescription = contentDescription,
        hintText = hintText,
        bounds = bounds,
        isClickable = clickable,
        isLongClickable = longClickable,
        isEditable = editable,
        isCheckable = checkable,
        isChecked = checked,
        isScrollable = scrollable,
        isPassword = password,
        isEnabled = enabled,
        isVisibleToUser = visible,
        windowId = 1,
    )

    private fun sampleFormatRaw(): List<RawUiNode> {
        val pkg = "com.sankuai.meituan"
        return listOf(
            node("w1:0", bounds = UiBounds(0, 0, 1080, 2400), className = "android.widget.FrameLayout", packageName = pkg),
            node(
                "w1:0.0",
                parent = "w1:0",
                bounds = UiBounds(42, 132, 960, 224),
                editable = true,
                clickable = true,
                hintText = "搜索商家或商品",
                className = "android.widget.EditText",
                packageName = pkg,
            ),
            node(
                "w1:0.1",
                parent = "w1:0",
                bounds = UiBounds(60, 310, 240, 470),
                clickable = true,
                text = "外卖",
                packageName = pkg,
            ),
            node(
                "w1:0.2",
                parent = "w1:0",
                bounds = UiBounds(300, 310, 480, 470),
                clickable = true,
                text = "美食",
                packageName = pkg,
            ),
            node(
                "w1:0.3",
                parent = "w1:0",
                bounds = UiBounds(40, 560, 280, 610),
                text = "猜你喜欢",
                packageName = pkg,
            ),
            node(
                "w1:0.4",
                parent = "w1:0",
                bounds = UiBounds(40, 640, 1040, 860),
                clickable = true,
                className = "android.view.ViewGroup",
                packageName = pkg,
            ),
            node(
                "w1:0.4.0",
                parent = "w1:0.4",
                bounds = UiBounds(60, 660, 700, 720),
                text = "瑞幸咖啡(科技园店)",
                packageName = pkg,
            ),
            node(
                "w1:0.4.1",
                parent = "w1:0.4",
                bounds = UiBounds(60, 730, 700, 790),
                text = "4.9分",
                packageName = pkg,
            ),
            node(
                "w1:0.4.2",
                parent = "w1:0.4",
                bounds = UiBounds(60, 800, 700, 850),
                text = "月售3000+",
                packageName = pkg,
            ),
        )
    }

    @Test
    fun `filters invisible zero-size and off-screen nodes and clips partial bounds`() {
        val raw = listOf(
            node("w1:0.0", bounds = UiBounds(0, 0, 1080, 2400), className = "android.widget.FrameLayout"),
            node(
                "w1:0.0.0",
                parent = "w1:0.0",
                bounds = UiBounds(40, -20, 900, 120),
                text = "自家悬浮条",
                packageName = "com.mobileagent.app",
            ),
            node("w1:0.0.1", parent = "w1:0.0", bounds = UiBounds(40, 100, 500, 180), text = "可见文本"),
            node("w1:0.0.2", parent = "w1:0.0", bounds = UiBounds(40, 200, 500, 300), text = "不可见", visible = false),
            node("w1:0.0.3", parent = "w1:0.0", bounds = UiBounds(0, 0, 0, 80), text = "零宽"),
            node("w1:0.0.4", parent = "w1:0.0", bounds = UiBounds(1080, 100, 1300, 200), text = "完全在右侧外"),
            node("w1:0.0.5", parent = "w1:0.0", bounds = UiBounds(-30, 2300, 400, 2500), text = "部分裁剪"),
        )

        val result = UiTreePruner().prune(
            rawNodes = raw,
            screenWidth = screenWidth,
            screenHeight = screenHeight,
            foregroundApp = shopApp,
            excludedPackages = setOf("com.mobileagent.app"),
        )

        assertEquals(2, result.compactNodes.size)
        assertEquals(listOf(1, 2), result.compactNodes.map { it.nodeId })
        assertEquals(listOf("可见文本", "部分裁剪"), result.compactNodes.map { it.label })

        val visible = result.compactNodes[0]
        assertEquals(UiBounds(40, 100, 500, 180), visible.bounds)
        assertTrue(result.compactNodes.none { it.label == "自家悬浮条" })
        assertTrue(result.compactNodes.none { it.label == "不可见" })
        assertTrue(result.compactNodes.none { it.label == "零宽" })
        assertTrue(result.compactNodes.none { it.label == "完全在右侧外" })

        val clipped = result.compactNodes[1]
        assertEquals(UiBounds(0, 2300, 400, 2400), clipped.bounds)
    }

    @Test
    fun `aggregates card text from pure display descendants and suppresses them`() {
        val raw = listOf(
            node("w1:0", bounds = UiBounds(0, 0, 1080, 2400), className = "android.widget.FrameLayout"),
            node(
                "w1:0.0",
                parent = "w1:0",
                bounds = UiBounds(40, 600, 1040, 820),
                clickable = true,
                className = "android.view.ViewGroup",
            ),
            node("w1:0.0.0", parent = "w1:0.0", bounds = UiBounds(60, 610, 700, 660), text = "瑞幸咖啡(科技园店)"),
            node("w1:0.0.1", parent = "w1:0.0", bounds = UiBounds(60, 670, 700, 720), text = "4.9分"),
            node("w1:0.0.2", parent = "w1:0.0", bounds = UiBounds(60, 730, 700, 780), text = "4.9分"),
            node(
                "w1:0.0.3",
                parent = "w1:0.0",
                bounds = UiBounds(720, 610, 1000, 660),
                text = "月售3000+",
                contentDescription = "月售3000+",
            ),
            node(
                "w1:0.0.4",
                parent = "w1:0.0",
                bounds = UiBounds(750, 700, 1020, 800),
                clickable = true,
                text = "进店",
            ),
        )
        val result = UiTreePruner().prune(raw, screenWidth, screenHeight, shopApp)

        assertEquals(2, result.compactNodes.size)
        val card = result.compactNodes[0]
        assertEquals("card", card.role)
        assertEquals("瑞幸咖啡(科技园店) | 4.9分 | 月售3000+", card.label)
        assertTrue(card.isClickable)
        assertEquals(UiBounds(40, 600, 1040, 820), card.bounds)
        assertEquals(1, card.nodeId)

        val nestedButton = result.compactNodes[1]
        assertEquals("btn", nestedButton.role)
        assertEquals("进店", nestedButton.label)
        assertTrue(nestedButton.isClickable)
        assertEquals(2, nestedButton.nodeId)

        assertTrue(result.compactNodes.none { it.label == "4.9分" })
        assertTrue(result.compactNodes.none { it.label == "月售3000+" })
    }

    @Test
    fun `merges nested pure display layouts into label-less clickable card`() {
        val raw = listOf(
            node("w1:0.0", bounds = UiBounds(100, 100, 900, 400), clickable = true, className = "android.view.ViewGroup"),
            node("w1:0.0.0", parent = "w1:0.0", bounds = UiBounds(110, 110, 890, 390), className = "android.widget.LinearLayout"),
            node("w1:0.0.0.0", parent = "w1:0.0.0", bounds = UiBounds(120, 120, 600, 180), text = "标题"),
            node("w1:0.0.0.1", parent = "w1:0.0.0", bounds = UiBounds(120, 200, 600, 260), contentDescription = "副标题"),
        )

        val result = UiTreePruner().prune(raw, screenWidth, screenHeight, shopApp)

        val card = result.compactNodes.single()
        assertEquals("card", card.role)
        assertEquals("标题 | 副标题", card.label)
        assertTrue(card.isClickable)
        assertTrue(result.compactNodes.none { it.label == "标题" })
        assertTrue(result.compactNodes.none { it.label == "副标题" })
    }

    @Test
    fun `collapses redundant single-child identical-bounds clickable wrapper`() {
        val raw = listOf(
            node("w1:0.0", bounds = UiBounds(100, 200, 500, 300), clickable = true),
            node("w1:0.0.0", parent = "w1:0.0", bounds = UiBounds(100, 200, 500, 300), clickable = true, text = "立即购买"),
        )

        val result = UiTreePruner().prune(raw, screenWidth, screenHeight, shopApp)

        val button = result.compactNodes.single()
        assertEquals("立即购买", button.label)
        assertEquals("btn", button.role)
        assertTrue(button.isClickable)
        assertEquals(UiBounds(100, 200, 500, 300), button.bounds)
    }

    @Test
    fun `assigns semantic roles and compact prompt lines`() {
        val raw = listOf(
            node("w1:0", bounds = UiBounds(0, 0, 1080, 2400), className = "android.widget.FrameLayout"),
            node(
                "w1:0.0",
                parent = "w1:0",
                bounds = UiBounds(40, 100, 1040, 200),
                editable = true,
                clickable = true,
                hintText = "搜索...",
                className = "android.widget.EditText",
                viewId = "com.example.shop:id/search",
            ),
            node(
                "w1:0.1",
                parent = "w1:0",
                bounds = UiBounds(40, 220, 1040, 300),
                checkable = true,
                checked = true,
                clickable = true,
                text = "自动播放",
                className = "android.widget.Switch",
            ),
            node(
                "w1:0.2",
                parent = "w1:0",
                bounds = UiBounds(40, 320, 1040, 400),
                checkable = true,
                clickable = true,
                text = "记住我",
                className = "android.widget.CheckBox",
            ),
            node(
                "w1:0.3",
                parent = "w1:0",
                bounds = UiBounds(0, 420, 1080, 1200),
                scrollable = true,
                contentDescription = "推荐列表",
                className = "androidx.recyclerview.widget.RecyclerView",
            ),
            node(
                "w1:0.4",
                parent = "w1:0",
                bounds = UiBounds(960, 1000, 1040, 1080),
                clickable = true,
                className = "android.widget.ImageButton",
            ),
            node(
                "w1:0.5",
                parent = "w1:0",
                bounds = UiBounds(40, 1220, 400, 1280),
                text = "猜你喜欢",
                className = "android.widget.TextView",
            ),
        )

        val result = UiTreePruner().prune(raw, screenWidth, screenHeight, shopApp)

        val lines = result.compactTreeText.lines()
        assertEquals("App: 示例商城 (com.example.shop) | Screen: 1080x2400", lines[0])
        assertEquals("[1] input \"搜索...\" (40,100,1040,200) [editable]", lines[1])
        assertEquals("[2] switch \"自动播放\" (40,220,1040,300) [clickable, checkable]", lines[2])
        assertEquals("[3] check \"记住我\" (40,320,1040,400) [clickable, checkable]", lines[3])
        assertEquals("[4] list \"推荐列表\" (0,420,1080,1200) [scrollable]", lines[4])
        assertEquals("[5] icon \"\" (960,1000,1040,1080) [clickable]", lines[5])
        assertEquals("[6] text \"猜你喜欢\" (40,1220,400,1280)", lines[6])

        val input = result.compactNodes[0]
        assertEquals("input", input.role)
        assertEquals("搜索...", input.label)
        assertTrue(input.isEditable)
        assertEquals("com.example.shop:id/search", input.viewId)

        val switchNode = result.compactNodes[1]
        assertEquals("switch", switchNode.role)
        assertTrue(switchNode.isCheckable)
        assertTrue(switchNode.isChecked)

        val icon = result.compactNodes[4]
        assertEquals("icon", icon.role)
        assertEquals("", icon.label)

        assertEquals(listOf(1, 2, 3, 4, 5, 6), result.compactNodes.map { it.nodeId })
        assertEquals(
            SomCoordinateMapper.toNormalizedBounds(UiBounds(40, 100, 1040, 200), screenWidth, screenHeight),
            input.normalizedBounds,
        )
    }

    @Test
    fun `formats compact prompt text in architecture format for sample shop screen`() {
        val foreground = ForegroundAppInfo(
            packageName = "com.sankuai.meituan",
            appName = "美团",
            activityName = "com.sankuai.meituan.activity.MainActivity",
        )
        val result = UiTreePruner().prune(sampleFormatRaw(), screenWidth, screenHeight, foreground)

        val expectedLines = listOf(
            "App: 美团 (com.sankuai.meituan) | Screen: 1080x2400",
            "[1] input \"搜索商家或商品\" (42,132,960,224) [editable]",
            "[2] btn \"外卖\" (60,310,240,470) [clickable]",
            "[3] btn \"美食\" (300,310,480,470) [clickable]",
            "[4] text \"猜你喜欢\" (40,560,280,610)",
            "[5] card \"瑞幸咖啡(科技园店) | 4.9分 | 月售3000+\" (40,640,1040,860) [clickable]",
        )
        assertEquals(expectedLines, result.compactTreeText.lines())
        assertEquals(listOf(1, 2, 3, 4, 5), result.compactNodes.map { it.nodeId })
        assertEquals(
            listOf("input", "btn", "btn", "text", "card"),
            result.compactNodes.map { it.role },
        )
    }

    @Test
    fun `screen signature is deterministic and sensitive to semantic changes`() {
        val foreground = ForegroundAppInfo(
            packageName = "com.sankuai.meituan",
            appName = "美团",
            activityName = "com.sankuai.meituan.activity.MainActivity",
        )
        val raw = sampleFormatRaw()
        val pruner = UiTreePruner()

        val first = pruner.prune(raw, screenWidth, screenHeight, foreground)
        val second = pruner.prune(raw, screenWidth, screenHeight, foreground)
        assertEquals(first.screenSignature, second.screenSignature)
        assertEquals(64, first.screenSignature.length)
        assertTrue(Regex("^[0-9a-f]{64}$").matches(first.screenSignature))

        // Node keys must not influence the signature (only role, label and quantized bounds do).
        val renamed = raw.map { original ->
            original.copy(
                nodeKey = original.nodeKey.replaceFirst("w1:", "w9:"),
                parentKey = original.parentKey?.replaceFirst("w1:", "w9:"),
            )
        }
        assertEquals(
            first.screenSignature,
            pruner.prune(renamed, screenWidth, screenHeight, foreground).screenSignature,
        )

        // Sub-quantization jitter (1px) must not change the signature.
        val jittered = raw.map {
            if (it.nodeKey == "w1:0.1") {
                it.copy(bounds = UiBounds(61, 311, 241, 471))
            } else {
                it
            }
        }
        assertEquals(
            first.screenSignature,
            pruner.prune(jittered, screenWidth, screenHeight, foreground).screenSignature,
        )

        val labelChanged = raw.map { if (it.nodeKey == "w1:0.1") it.copy(text = "外卖到家") else it }
        assertNotEquals(
            first.screenSignature,
            pruner.prune(labelChanged, screenWidth, screenHeight, foreground).screenSignature,
        )

        val boundsChanged = raw.map {
            if (it.nodeKey == "w1:0.1") it.copy(bounds = UiBounds(60, 800, 240, 960)) else it
        }
        assertNotEquals(
            first.screenSignature,
            pruner.prune(boundsChanged, screenWidth, screenHeight, foreground).screenSignature,
        )

        val activityChanged = foreground.copy(activityName = "com.sankuai.meituan.activity.OtherActivity")
        assertNotEquals(
            first.screenSignature,
            pruner.prune(raw, screenWidth, screenHeight, activityChanged).screenSignature,
        )

        val differentApp = pruner.prune(raw, screenWidth, screenHeight, foreground.copy(packageName = "com.example.other"))
        assertNotEquals(first.screenSignature, differentApp.screenSignature)
    }

    @Test
    fun `detects visible password fields and ignores invisible ones`() {
        val pruner = UiTreePruner()
        val visiblePassword = node(
            "w1:0.0",
            bounds = UiBounds(40, 500, 1000, 580),
            editable = true,
            password = true,
            className = "android.widget.EditText",
            hintText = "请输入密码",
        )
        val invisiblePassword = node(
            "w1:0.1",
            bounds = UiBounds(40, 600, 1000, 680),
            editable = true,
            password = true,
            visible = false,
            className = "android.widget.EditText",
        )

        assertFalse(pruner.prune(emptyList(), screenWidth, screenHeight, shopApp).hasPasswordField)
        val visibleResult = pruner.prune(listOf(visiblePassword), screenWidth, screenHeight, shopApp)
        assertTrue(visibleResult.hasPasswordField)
        assertTrue(visibleResult.compactNodes.single().isPassword)
        assertFalse(pruner.prune(listOf(invisiblePassword), screenWidth, screenHeight, shopApp).hasPasswordField)
    }

    @Test
    fun `recommends visual for visible opaque containers like WebView and FlutterView`() {
        val buttons = (0 until 3).map { index ->
            node(
                "w1:0.$index",
                bounds = UiBounds(40, 100 + index * 100, 400, 180 + index * 100),
                clickable = true,
                text = "按钮$index",
            )
        }
        val webView = node(
            "w1:0.9",
            bounds = UiBounds(0, 400, 1080, 1600),
            className = "android.webkit.WebView",
        )
        val flutterView = node(
            "w1:0.9",
            bounds = UiBounds(0, 400, 1080, 1600),
            className = "io.flutter.embedding.android.FlutterView",
        )
        val pruner = UiTreePruner()

        val webResult = pruner.prune(buttons + webView, screenWidth, screenHeight, shopApp)
        assertTrue(webResult.visualRecommended)
        assertEquals("opaque_container:WebView", webResult.visualRecommendationReason)

        val flutterResult = pruner.prune(buttons + flutterView, screenWidth, screenHeight, shopApp)
        assertTrue(flutterResult.visualRecommended)
        assertEquals("opaque_container:FlutterView", flutterResult.visualRecommendationReason)

        val hiddenWebViewResult = pruner.prune(
            buttons + webView.copy(isVisibleToUser = false),
            screenWidth,
            screenHeight,
            shopApp,
        )
        assertFalse(hiddenWebViewResult.visualRecommended)
        assertNull(hiddenWebViewResult.visualRecommendationReason)
    }

    @Test
    fun `recommends visual when fewer than three interactive nodes outside launcher`() {
        val twoButtons = (0 until 2).map { index ->
            node(
                "w1:0.$index",
                bounds = UiBounds(40, 200 + index * 100, 400, 280 + index * 100),
                clickable = true,
                text = "操作$index",
            )
        }
        val pruner = UiTreePruner()

        val regular = pruner.prune(twoButtons, screenWidth, screenHeight, shopApp)
        assertTrue(regular.visualRecommended)
        assertEquals("few_interactive_nodes:2", regular.visualRecommendationReason)

        val launcherApp = ForegroundAppInfo(
            packageName = "com.miui.home",
            appName = "系统桌面",
            activityName = "com.miui.home.launcher.Launcher",
        )
        val launcherResult = pruner.prune(twoButtons, screenWidth, screenHeight, launcherApp)
        assertFalse(launcherResult.visualRecommended)
        assertNull(launcherResult.visualRecommendationReason)

        val launcherByActivity = ForegroundAppInfo(
            packageName = "com.example.oemshell",
            appName = "桌面",
            activityName = "com.example.oemshell.home.Launcher",
        )
        assertFalse(pruner.prune(twoButtons, screenWidth, screenHeight, launcherByActivity).visualRecommended)
        assertTrue(VisualUpgradePolicy.isLauncherOrHome(launcherApp))
        assertTrue(VisualUpgradePolicy.isLauncherOrHome(ForegroundAppInfo("com.android.launcher3")))
        assertFalse(VisualUpgradePolicy.isLauncherOrHome(shopApp))

        val threeButtons = twoButtons + node(
            "w1:0.2",
            bounds = UiBounds(40, 400, 400, 480),
            clickable = true,
            text = "操作2",
        )
        val enough = pruner.prune(threeButtons, screenWidth, screenHeight, shopApp)
        assertFalse(enough.visualRecommended)
        assertNull(enough.visualRecommendationReason)
    }

    @Test
    fun `recommends visual for high ratio of unlabeled clickable icons`() {
        val pruner = UiTreePruner()
        fun icon(key: String, top: Int): RawUiNode =
            node(key, bounds = UiBounds(40, top, 140, top + 100), clickable = true)

        fun labeledButton(key: String, top: Int, label: String): RawUiNode =
            node(key, bounds = UiBounds(300, top, 600, top + 100), clickable = true, text = label)

        // 3 unlabeled icons out of 3 interactive nodes: 3 >= 3 and 3 * 2 >= 3.
        val allIcons = (0 until 3).map { icon("w1:0.$it", 100 + it * 150) }
        val allIconsResult = pruner.prune(allIcons, screenWidth, screenHeight, shopApp)
        assertTrue(allIconsResult.visualRecommended)
        assertEquals("unlabeled_clickable_icons:3/3", allIconsResult.visualRecommendationReason)
        assertTrue(allIconsResult.compactNodes.all { it.role == "icon" && it.label.isEmpty() })

        // Boundary: 3 unlabeled out of 5 interactive nodes: 3 * 2 = 6 >= 5 -> recommend.
        val boundary = allIcons + listOf(
            labeledButton("w1:0.3", 600, "确定"),
            labeledButton("w1:0.4", 750, "取消"),
        )
        val boundaryResult = pruner.prune(boundary, screenWidth, screenHeight, shopApp)
        assertTrue(boundaryResult.visualRecommended)
        assertEquals("unlabeled_clickable_icons:3/5", boundaryResult.visualRecommendationReason)

        // 3 unlabeled out of 7 interactive nodes: 3 * 2 = 6 < 7 -> do not recommend.
        val diluted = boundary + listOf(
            labeledButton("w1:0.5", 900, "更多"),
            labeledButton("w1:0.6", 1050, "分享"),
        )
        val dilutedResult = pruner.prune(diluted, screenWidth, screenHeight, shopApp)
        assertFalse(dilutedResult.visualRecommended)
        assertNull(dilutedResult.visualRecommendationReason)

        // Only 2 unlabeled icons out of 3 interactive nodes: below minimum count -> do not recommend.
        val twoIcons = listOf(
            icon("w1:0.0", 100),
            icon("w1:0.1", 250),
            labeledButton("w1:0.2", 400, "下一步"),
        )
        val twoIconsResult = pruner.prune(twoIcons, screenWidth, screenHeight, shopApp)
        assertFalse(twoIconsResult.visualRecommended)
        assertNull(twoIconsResult.visualRecommendationReason)
    }

    @Test
    fun `caps nodes to maxNodes while prioritizing interactive nodes in reading order`() {
        val buttons = (0 until 5).map { index ->
            node(
                "w1:0.$index",
                bounds = UiBounds(40 + index * 200, 100, 200 + index * 200, 180),
                clickable = true,
                text = "按钮$index",
            )
        }
        val texts = (0 until 4).map { index ->
            node(
                "w1:1.$index",
                bounds = UiBounds(40, 300 + index * 80, 600, 350 + index * 80),
                text = "说明$index",
            )
        }

        val result = UiTreePruner(maxNodes = 3).prune(texts + buttons, screenWidth, screenHeight, shopApp)

        assertEquals(3, result.compactNodes.size)
        assertEquals(listOf(1, 2, 3), result.compactNodes.map { it.nodeId })
        assertTrue(result.compactNodes.all { it.isInteractive })
        assertEquals(listOf("按钮0", "按钮1", "按钮2"), result.compactNodes.map { it.label })
    }

    @Test
    fun `recognizes FlutterSurfaceView and skips false few_interactive_nodes on rich scrollable list`() {
        val pruner = UiTreePruner()
        val buttons = (0 until 3).map { index ->
            node(
                "w1:0.$index",
                bounds = UiBounds(40, 100 + index * 100, 400, 180 + index * 100),
                clickable = true,
                text = "操作$index",
            )
        }
        val flutterSurface = node(
            "w1:0.9",
            bounds = UiBounds(0, 400, 1080, 1800),
            className = "io.flutter.embedding.android.FlutterSurfaceView",
        )
        val flutterRes = pruner.prune(buttons + flutterSurface, screenWidth, screenHeight, shopApp)
        assertTrue(flutterRes.visualRecommended)
        assertEquals("opaque_container:FlutterSurfaceView", flutterRes.visualRecommendationReason)

        // OEM custom RecyclerView (e.g. Flyme Settings) where rows are non-clickable TextViews
        // inside a scrollable list should not force slow SoM visual upgrades on every scroll.
        val settingsList = listOf(
            node("w1:0", bounds = UiBounds(0, 0, 1080, 2400), scrollable = true, className = "androidx.recyclerview.widget.RecyclerView"),
            node("w1:0.0", parent = "w1:0", bounds = UiBounds(80, 200, 900, 260), text = "隐私权限"),
            node("w1:0.1", parent = "w1:0", bounds = UiBounds(80, 360, 900, 420), text = "应用管理"),
            node("w1:0.2", parent = "w1:0", bounds = UiBounds(80, 520, 900, 580), text = "电量管理"),
            node("w1:0.3", parent = "w1:0", bounds = UiBounds(80, 680, 900, 740), text = "定位服务"),
        )
        val settingsRes = pruner.prune(
            settingsList,
            screenWidth,
            screenHeight,
            ForegroundAppInfo("com.android.settings", "设置"),
        )
        assertFalse(settingsRes.visualRecommended)
        assertNull(settingsRes.visualRecommendationReason)
    }

    @Test
    fun `ignores excluded package and off-screen password fields and preserves wrapper flags`() {
        val pruner = UiTreePruner()
        val ownPassword = node(
            "w1:0.0",
            bounds = UiBounds(40, 500, 1000, 580),
            editable = true,
            password = true,
            packageName = "com.mobileagent.app",
            className = "android.widget.EditText",
        )
        val offscreenPassword = node(
            "w1:0.1",
            bounds = UiBounds(1200, 500, 1600, 580),
            editable = true,
            password = true,
            packageName = "com.example.shop",
            className = "android.widget.EditText",
        )
        val filtered = pruner.prune(
            rawNodes = listOf(ownPassword, offscreenPassword),
            screenWidth = screenWidth,
            screenHeight = screenHeight,
            foregroundApp = shopApp,
            excludedPackages = setOf("com.mobileagent.app"),
        )
        assertFalse(filtered.hasPasswordField)

        val checkableWrapper = listOf(
            node(
                "w1:0.0",
                bounds = UiBounds(100, 200, 500, 300),
                clickable = true,
                checkable = true,
                checked = true,
            ),
            node(
                "w1:0.0.0",
                parent = "w1:0.0",
                bounds = UiBounds(100, 200, 500, 300),
                clickable = true,
                text = "同意协议",
            ),
        )
        val collapsed = pruner.prune(checkableWrapper, screenWidth, screenHeight, shopApp)
        val item = collapsed.compactNodes.single()
        assertEquals("同意协议", item.label)
        assertTrue(item.isCheckable)
        assertTrue(item.isChecked)
    }
}
