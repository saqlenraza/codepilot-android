package com.example.ui

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import com.example.ui.components.MarkdownBlock
import com.example.ui.components.MarkdownTableAlign
import com.example.ui.components.buildInlineMarkdownAnnotatedString
import com.example.ui.components.parseMarkdownBlocks
import com.example.ui.components.splitTableRow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class MarkdownMessageRendererTest {

    @Test
    fun parseMarkdownBlocks_parsesHeadingsStandaloneBoldHeadingsAndGfmTables() {
        val sample = """
            The gate is now green, and the artwork is genuinely better for it.

            ## What the failure actually was

            I had wrongly written it off as a harmless warning:

            | Test file | Content | Result |
            |:---|:---:|---:|
            | `probe/a-plain.svg` | valid minimal SVG | ⚠️ warning |
            | **`probe/d.txt`** | **the same valid SVG** | ✅ **clean** |

            **Next steps**

            - [x] Verify Live Preview
            - [ ] Deploy release
        """.trimIndent()

        val blocks = parseMarkdownBlocks(sample)
        assertTrue(blocks[0] is MarkdownBlock.Paragraph)

        val h2 = blocks[1] as MarkdownBlock.Heading
        assertEquals(2, h2.level)
        assertEquals("What the failure actually was", h2.text)

        assertTrue(blocks[2] is MarkdownBlock.Paragraph)

        val table = blocks[3] as MarkdownBlock.Table
        assertEquals(listOf("Test file", "Content", "Result"), table.headers)
        assertEquals(
            listOf(MarkdownTableAlign.LEFT, MarkdownTableAlign.CENTER, MarkdownTableAlign.RIGHT),
            table.alignments
        )
        assertEquals(2, table.rows.size)
        assertEquals("`probe/a-plain.svg`", table.rows[0][0])
        assertEquals("**`probe/d.txt`**", table.rows[1][0])
        assertEquals("✅ **clean**", table.rows[1][2])

        val boldHeading = blocks[4] as MarkdownBlock.Heading
        assertEquals(3, boldHeading.level)
        assertEquals("Next steps", boldHeading.text)

        val checklist = blocks[5] as MarkdownBlock.BulletList
        assertEquals(2, checklist.items.size)
        assertEquals(true, checklist.items[0].checked)
        assertEquals(false, checklist.items[1].checked)
    }

    @Test
    fun splitTableRow_preservesPipesInsideInlineCodeAndEscapedPipes() {
        val cells = splitTableRow("""| `a | b` | foo \| bar | plain |""")
        assertEquals(listOf("`a | b`", "foo | bar", "plain"), cells)
    }

    @Test
    fun buildInlineMarkdown_rendersNestedBoldCodeWithoutRawStarsAndProtectsSnakeCase() {
        val annotated = buildInlineMarkdownAnnotatedString(
            text = "Checked **`probe/d.txt`** and *italic* with `my_var_name` and snake_case_token.",
            codeBg = Color.DarkGray,
            codeFg = Color.Yellow,
            linkColor = Color.Cyan
        )

        val plain = annotated.text
        assertFalse("No raw ** stars left", plain.contains("**"))
        assertFalse("No raw backticks left", plain.contains("`"))
        assertTrue("Preserves code text", plain.contains("probe/d.txt"))
        assertTrue("Preserves snake_case_token verbatim", plain.contains("snake_case_token"))

        // Verify bold span covers probe/d.txt and italic span covers italic
        assertTrue(annotated.spanStyles.any { it.item.fontWeight == FontWeight.SemiBold })
        assertTrue(annotated.spanStyles.any { it.item.fontStyle == FontStyle.Italic })
    }

    @Test
    fun parseMarkdownBlocks_parsesFencedCodeBlocksBlockquotesAndRules() {
        val sample = """
            > Always check **DOM telemetry** first.

            ```kotlin
            val ok = true
            ```

            ---

            1. First step
            2. Second step
        """.trimIndent()

        val blocks = parseMarkdownBlocks(sample)
        assertEquals(4, blocks.size)
        assertTrue(blocks[0] is MarkdownBlock.Blockquote)
        val code = blocks[1] as MarkdownBlock.CodeBlock
        assertEquals("kotlin", code.language)
        assertEquals("val ok = true", code.code)
        assertTrue(blocks[2] is MarkdownBlock.HorizontalRule)
        val ordered = blocks[3] as MarkdownBlock.OrderedList
        assertEquals(2, ordered.items.size)
        assertEquals("1.", ordered.items[0].marker)
        assertEquals("Second step", ordered.items[1].content)
    }
}
