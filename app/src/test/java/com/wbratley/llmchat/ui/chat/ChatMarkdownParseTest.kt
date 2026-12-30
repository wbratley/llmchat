package com.wbratley.llmchat.ui.chat

import com.mikepenz.markdown.model.State
import com.mikepenz.markdown.model.parseMarkdown
import org.intellij.markdown.MarkdownElementTypes
import org.intellij.markdown.ast.ASTNode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The chat bubbles render assistant text through the mikepenz markdown renderer.
 * These tests pin the parse of the content shapes models actually produce, so a
 * library upgrade that changes block structure (lists, lazy continuations,
 * trailing paragraphs) is caught instead of silently dropping content.
 */
class ChatMarkdownParseTest {

    private fun parse(content: String): ASTNode = (parseMarkdown(content) as State.Success).node

    private fun childrenOf(root: ASTNode, type: org.intellij.markdown.IElementType): List<ASTNode> {
        val found = mutableListOf<ASTNode>()
        fun visit(node: ASTNode) {
            if (node.type == type) found.add(node)
            node.children.forEach { visit(it) }
        }
        visit(root)
        return found
    }

    private fun textOf(node: ASTNode, content: String): String = content.substring(node.startOffset, node.endOffset)

    @Test
    fun bulletListWithTrailingLinkParagraph_keepsEveryBlock() {
        val content = "- Earth\n- Mars\n- Saturn\n\n[Home](https://example.com)"
        val root = parse(content)

        val items = childrenOf(root, MarkdownElementTypes.LIST_ITEM)
        assertEquals("all three list items survive", 3, items.size)
        assertEquals(
            "Earth",
            textOf(childrenOf(items[0], MarkdownElementTypes.PARAGRAPH).single(), content).trim()
        )

        // The blank line keeps the link a standalone paragraph after the list.
        val link = childrenOf(root, MarkdownElementTypes.INLINE_LINK).single()
        val destination =
            childrenOf(link, MarkdownElementTypes.LINK_DESTINATION).single()
        assertEquals("https://example.com", textOf(destination, content).trim())
    }

    @Test
    fun listThenLinkWithoutBlankLine_keepsLinkInTree() {
        // No blank line: the link lazily continues the last list item, but it
        // must still be present and resolvable.
        val content = "**Bold**\n`pong`\n* Item 1\n* Item 2\n[Example](https://example.com)"
        val root = parse(content)

        val items = childrenOf(root, MarkdownElementTypes.LIST_ITEM)
        assertEquals("both list items survive", 2, items.size)

        val link = childrenOf(root, MarkdownElementTypes.INLINE_LINK).single()
        val destination =
            childrenOf(link, MarkdownElementTypes.LINK_DESTINATION).single()
        assertEquals("https://example.com", textOf(destination, content).trim())

        // The link text is what the user sees (and taps).
        val linkText = childrenOf(
            childrenOf(link, MarkdownElementTypes.LINK_TEXT).single(),
            org.intellij.markdown.MarkdownTokenTypes.TEXT
        ).single()
        assertEquals("Example", textOf(linkText, content).trim())
    }

    @Test
    fun inlineLinkInParagraph_resolvesDestination() {
        val content = "See [the docs](https://docs.example.com/x) for details."
        val root = parse(content)

        val link = childrenOf(root, MarkdownElementTypes.INLINE_LINK).single()
        val destination =
            childrenOf(link, MarkdownElementTypes.LINK_DESTINATION).single()
        assertEquals("https://docs.example.com/x", textOf(destination, content).trim())
        assertNotNull(link)
    }
}
