package com.mobileagent.automation.shizuku

import com.mobileagent.core.model.UiBounds
import org.junit.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class UiAutomatorXmlParserTest {

    private val realisticDump = """
        <?xml version='1.0' encoding='UTF-8' standalone='yes' ?>
        <hierarchy rotation="0">
          <node index="0" text="" resource-id="" class="android.widget.FrameLayout" package="com.example.shop" content-desc="" checkable="false" checked="false" clickable="false" enabled="true" focusable="false" focused="false" scrollable="false" long-clickable="false" password="false" selected="false" bounds="[0,0][1080,2400]">
            <node index="0" text="搜索商品" resource-id="com.example.shop:id/search_input" class="android.widget.EditText" package="com.example.shop" content-desc="搜索" checkable="false" checked="false" clickable="true" enabled="true" focusable="true" focused="true" scrollable="false" long-clickable="true" password="false" selected="false" bounds="[42,132][960,224]" />
            <node index="1" text="" resource-id="com.example.shop:id/list" class="androidx.recyclerview.widget.RecyclerView" package="com.example.shop" content-desc="商品列表" checkable="false" checked="false" clickable="false" enabled="true" focusable="true" focused="false" scrollable="true" long-clickable="false" password="false" selected="false" bounds="[0,260][1080,2200]">
              <node index="0" text="" resource-id="com.example.shop:id/card" class="android.view.ViewGroup" package="com.example.shop" content-desc="" checkable="false" checked="false" clickable="true" enabled="true" focusable="false" focused="false" scrollable="false" long-clickable="true" password="false" selected="false" bounds="[40,280][1040,520]">
                <node index="0" text="拿铁咖啡" resource-id="com.example.shop:id/title" class="android.widget.TextView" package="com.example.shop" content-desc="" checkable="false" checked="false" clickable="false" enabled="true" focusable="false" focused="false" scrollable="false" long-clickable="false" password="false" selected="false" bounds="[64,300][600,360]" />
                <node index="1" text="￥18" resource-id="com.example.shop:id/price" class="android.widget.TextView" package="com.example.shop" content-desc="价格18元" checkable="false" checked="false" clickable="false" enabled="true" focusable="false" focused="false" scrollable="false" long-clickable="false" password="false" selected="false" bounds="[64,380][300,440]" />
              </node>
              <node index="1" text="支付密码" resource-id="com.example.shop:id/pay_password" class="android.widget.EditText" package="com.example.shop" content-desc="密码输入框" checkable="false" checked="false" clickable="true" enabled="true" focusable="true" focused="false" scrollable="false" long-clickable="false" password="true" selected="false" bounds="[64,560][720,660]" />
            </node>
            <node index="2" text="不可用按钮" resource-id="com.example.shop:id/disabled_btn" class="android.widget.Button" package="com.example.shop" content-desc="" checkable="false" checked="false" clickable="true" enabled="false" focusable="true" focused="false" scrollable="false" long-clickable="false" password="false" selected="false" bounds="[40,2240][300,2360]" />
          </node>
        </hierarchy>
    """.trimIndent()

    @Test
    fun `parses nested nodes with deterministic keys parents and bounds`() {
        val nodes = UiAutomatorXmlParser.parse(realisticDump)

        assertEquals(8, nodes.size)
        assertEquals(
            listOf(
                "w0:0",
                "w0:0.0",
                "w0:0.1",
                "w0:0.1.0",
                "w0:0.1.0.0",
                "w0:0.1.0.1",
                "w0:0.1.1",
                "w0:0.2",
            ),
            nodes.map { it.nodeKey },
        )
        assertEquals(
            listOf(
                null,
                "w0:0",
                "w0:0",
                "w0:0.1",
                "w0:0.1.0",
                "w0:0.1.0",
                "w0:0.1",
                "w0:0",
            ),
            nodes.map { it.parentKey },
        )
        assertTrue(nodes.all { it.windowId == 0 })

        val root = nodes[0]
        assertEquals("android.widget.FrameLayout", root.className)
        assertEquals("com.example.shop", root.packageName)
        assertEquals(UiBounds(0, 0, 1080, 2400), root.bounds)
        assertNull(root.text)
        assertNull(root.contentDescription)
        assertNull(root.viewIdResourceName)
        assertNull(root.hintText)
        assertTrue(root.isEnabled)
        assertTrue(root.isVisibleToUser)
        assertFalse(root.isClickable)
        assertFalse(root.isEditable)

        val search = nodes[1]
        assertEquals("搜索商品", search.text)
        assertEquals("搜索", search.contentDescription)
        assertEquals("com.example.shop:id/search_input", search.viewIdResourceName)
        assertEquals("android.widget.EditText", search.className)
        assertEquals(UiBounds(42, 132, 960, 224), search.bounds)
        assertTrue(search.isClickable)
        assertTrue(search.isLongClickable)
        assertTrue(search.isEditable)
        assertTrue(search.isFocusable)
        assertTrue(search.isFocused)
        assertFalse(search.isScrollable)
        assertFalse(search.isPassword)
        assertTrue(search.isVisibleToUser)
    }

    @Test
    fun `parses flags for scrollable cards password fields and disabled buttons`() {
        val nodes = UiAutomatorXmlParser.parse(realisticDump).associateBy { it.nodeKey }

        val list = assertNotNull(nodes["w0:0.1"])
        assertTrue(list.isScrollable)
        assertTrue(list.isFocusable)
        assertEquals("商品列表", list.contentDescription)
        assertEquals("androidx.recyclerview.widget.RecyclerView", list.className)

        val card = assertNotNull(nodes["w0:0.1.0"])
        assertTrue(card.isClickable)
        assertTrue(card.isLongClickable)
        assertFalse(card.isEditable)
        assertEquals(UiBounds(40, 280, 1040, 520), card.bounds)

        val price = assertNotNull(nodes["w0:0.1.0.1"])
        assertEquals("￥18", price.text)
        assertEquals("价格18元", price.contentDescription)
        assertFalse(price.isEditable)
        assertEquals(UiBounds(64, 380, 300, 440), price.bounds)

        val passwordField = assertNotNull(nodes["w0:0.1.1"])
        assertTrue(passwordField.isPassword)
        assertTrue(passwordField.isEditable)
        assertTrue(passwordField.isClickable)
        assertEquals("支付密码", passwordField.text)
        assertEquals("android.widget.EditText", passwordField.className)
        assertEquals(UiBounds(64, 560, 720, 660), passwordField.bounds)

        val disabledButton = assertNotNull(nodes["w0:0.2"])
        assertFalse(disabledButton.isEnabled)
        assertTrue(disabledButton.isClickable)
        assertFalse(disabledButton.isEditable)
        assertEquals("不可用按钮", disabledButton.text)
        assertEquals("android.widget.Button", disabledButton.className)
    }

    @Test
    fun `supports custom window id in generated node keys`() {
        val nodes = UiAutomatorXmlParser.parse(realisticDump, windowId = 12)

        assertEquals("w12:0", nodes[0].nodeKey)
        assertEquals("w12:0.1.0.1", nodes[5].nodeKey)
        assertEquals("w12:0.1.0", nodes[5].parentKey)
        assertTrue(nodes.all { it.windowId == 12 })
    }

    @Test
    fun `handles minimal nodes with missing attributes using safe defaults`() {
        val xml = """
            <hierarchy rotation="0">
              <node text="Hello" class="android.widget.TextView" bounds="[1,2][3,4]" />
            </hierarchy>
        """.trimIndent()

        val nodes = UiAutomatorXmlParser.parse(xml)

        val node = nodes.single()
        assertEquals("w0:0", node.nodeKey)
        assertNull(node.parentKey)
        assertEquals("Hello", node.text)
        assertEquals(UiBounds(1, 2, 3, 4), node.bounds)
        assertTrue(node.isEnabled)
        assertTrue(node.isVisibleToUser)
        assertFalse(node.isClickable)
        assertFalse(node.isEditable)
        assertFalse(node.isPassword)
        assertEquals("android.widget.TextView", node.className)
    }

    @Test
    fun `returns empty list for blank or malformed xml`() {
        assertTrue(UiAutomatorXmlParser.parse("").isEmpty())
        assertTrue(UiAutomatorXmlParser.parse("   ").isEmpty())
        assertTrue(UiAutomatorXmlParser.parse("not xml at all").isEmpty())
        assertTrue(UiAutomatorXmlParser.parse("<hierarchy><node bounds=\"[0,0][10,10]\"></hierarchy>").isEmpty())
    }

    @Test
    fun `detects autocomplete inputs as editable and respects visible-to-user attribute`() {
        val xml = """
            <hierarchy rotation="0">
              <node text="地址" class="android.widget.AutoCompleteTextView" visible-to-user="true" bounds="[0,0][400,80]" />
              <node text="隐藏项" class="android.widget.TextView" visible-to-user="false" bounds="[0,80][400,160]" />
            </hierarchy>
        """.trimIndent()

        val nodes = UiAutomatorXmlParser.parse(xml)
        assertEquals(2, nodes.size)
        assertTrue(nodes[0].isEditable)
        assertTrue(nodes[0].isVisibleToUser)
        assertFalse(nodes[1].isVisibleToUser)
    }
}
