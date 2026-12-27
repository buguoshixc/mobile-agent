package com.mobileagent.automation.shizuku

import com.mobileagent.core.model.RawUiNode
import com.mobileagent.core.model.UiBounds
import org.w3c.dom.Element
import org.xml.sax.ErrorHandler
import org.xml.sax.InputSource
import org.xml.sax.SAXParseException
import java.io.StringReader
import javax.xml.parsers.DocumentBuilderFactory

/**
 * Pure-Kotlin parser for `uiautomator dump` XML (only uses `javax.xml.parsers`, so it runs on
 * both Android and the JVM).
 *
 * Node keys follow the same deterministic `w<windowId>:0.1.2` scheme produced by the
 * accessibility backend: the first `<node>` under `<hierarchy>` is `w<windowId>:0`, its i-th
 * `<node>` child appends `.i`, and so on.
 */
object UiAutomatorXmlParser {
    private const val DEFAULT_WINDOW_ID = 0
    private const val MAX_DEPTH = 80
    private const val MAX_NODES = 5000
    private val BOUNDS_REGEX = Regex("""\[(-?\d+),(-?\d+)]\[(-?\d+),(-?\d+)]""")

    fun parse(xml: String, windowId: Int = DEFAULT_WINDOW_ID): List<RawUiNode> {
        if (xml.isBlank()) return emptyList()
        val document = try {
            val factory = DocumentBuilderFactory.newInstance()
            runCatching { factory.isNamespaceAware = false }
            runCatching { factory.isExpandEntityReferences = false }
            runCatching { factory.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true) }
            runCatching { factory.setFeature("http://xml.org/sax/features/external-general-entities", false) }
            runCatching { factory.setFeature("http://xml.org/sax/features/external-parameter-entities", false) }
            val builder = factory.newDocumentBuilder()
            builder.setErrorHandler(object : ErrorHandler {
                override fun warning(exception: SAXParseException) = Unit
                override fun error(exception: SAXParseException) = throw exception
                override fun fatalError(exception: SAXParseException) = throw exception
            })
            builder.parse(InputSource(StringReader(xml)))
        } catch (t: Throwable) {
            return emptyList()
        }

        val rootElement = document.documentElement ?: return emptyList()
        val result = ArrayList<RawUiNode>()
        if (rootElement.tagName == "hierarchy") {
            val topLevelNodes = childNodeElements(rootElement)
            for (index in topLevelNodes.indices) {
                if (result.size >= MAX_NODES) break
                collect(
                    element = topLevelNodes[index],
                    parentKey = null,
                    path = index.toString(),
                    depth = 0,
                    windowId = windowId,
                    output = result,
                )
            }
        } else {
            collect(
                element = rootElement,
                parentKey = null,
                path = "0",
                depth = 0,
                windowId = windowId,
                output = result,
            )
        }
        return result
    }

    private fun collect(
        element: Element,
        parentKey: String?,
        path: String,
        depth: Int,
        windowId: Int,
        output: MutableList<RawUiNode>,
    ) {
        if (depth > MAX_DEPTH || output.size >= MAX_NODES) return
        val nodeKey = "w$windowId:$path"
        val className = element.attrOrNull("class")
        output.add(
            RawUiNode(
                nodeKey = nodeKey,
                parentKey = parentKey,
                packageName = element.attrOrNull("package"),
                viewIdResourceName = element.attrOrNull("resource-id"),
                className = className,
                text = element.attrOrNull("text"),
                contentDescription = element.attrOrNull("content-desc"),
                hintText = null,
                bounds = parseBounds(element.attrOrNull("bounds")),
                isClickable = element.boolAttr("clickable"),
                isLongClickable = element.boolAttr("long-clickable"),
                isEditable = isEditableClassName(className),
                isCheckable = element.boolAttr("checkable"),
                isChecked = element.boolAttr("checked"),
                isScrollable = element.boolAttr("scrollable"),
                isFocusable = element.boolAttr("focusable"),
                isFocused = element.boolAttr("focused"),
                isPassword = element.boolAttr("password"),
                isEnabled = element.boolAttr("enabled", defaultValue = true),
                isVisibleToUser = element.boolAttr("visible-to-user", defaultValue = true),
                windowId = windowId,
            ),
        )
        if (depth >= MAX_DEPTH || output.size >= MAX_NODES) return
        val children = childNodeElements(element)
        for (index in children.indices) {
            if (output.size >= MAX_NODES) break
            collect(
                element = children[index],
                parentKey = nodeKey,
                path = "$path.$index",
                depth = depth + 1,
                windowId = windowId,
                output = output,
            )
        }
    }

    private fun childNodeElements(parent: Element): List<Element> {
        val nodes = parent.childNodes
        if (nodes.length == 0) return emptyList()
        val children = ArrayList<Element>()
        for (i in 0 until nodes.length) {
            val child = nodes.item(i)
            if (child is Element && child.tagName == "node") {
                children.add(child)
            }
        }
        return children
    }

    private fun parseBounds(raw: String?): UiBounds {
        if (raw.isNullOrBlank()) return UiBounds(0, 0, 0, 0)
        val match = BOUNDS_REGEX.find(raw) ?: return UiBounds(0, 0, 0, 0)
        val values = match.groupValues
        return UiBounds(
            left = values[1].toIntOrNull() ?: 0,
            top = values[2].toIntOrNull() ?: 0,
            right = values[3].toIntOrNull() ?: 0,
            bottom = values[4].toIntOrNull() ?: 0,
        )
    }

    private fun Element.attrOrNull(name: String): String? {
        if (!hasAttribute(name)) return null
        return getAttribute(name).takeIf { it.isNotBlank() }
    }

    private fun Element.boolAttr(name: String, defaultValue: Boolean = false): Boolean {
        if (!hasAttribute(name)) return defaultValue
        return when (getAttribute(name).trim().lowercase()) {
            "true", "1" -> true
            "false", "0" -> false
            else -> defaultValue
        }
    }

    private fun isEditableClassName(className: String?): Boolean {
        if (className.isNullOrBlank()) return false
        return className.contains("EditText") ||
            className.contains("AutoCompleteTextView") ||
            className.contains("SearchAutoComplete")
    }
}
