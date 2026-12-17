package you.mobius.app.widgets

import java.io.File
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import org.junit.Test

/**
 * The app draws widgets with colors, spacing and text styles of its own (WidgetPalette, Space,
 * TextStyleToken) and bounds calls by WidgetLimits; they must stay those of the runtime.js it
 * ships, or a widget would look different on the phone than in the chat preview.
 */
class WidgetLookParityTest {
    private val runtime = File("src/commonMain/composeResources/files/widgets/runtime.js").readText()

    @Test
    fun paletteMatchesTheRuntime() {
        listOf("light" to WidgetPalette.light, "dark" to WidgetPalette.dark).forEach { (mode, colors) ->
            val block = Regex("""$mode: Object\.freeze\(\{([^}]*)\}\)""").find(runtime)
            assertNotNull(block, "PALETTE.$mode in runtime.js")
            val hex = Regex("""(\w+): '#([0-9A-Fa-f]{6}|[0-9A-Fa-f]{8})'""").findAll(block.groupValues[1])
                .associate { it.groupValues[1] to it.groupValues[2] }
            assertEquals(ColorToken.entries.map { it.key }.toSet(), hex.keys, "PALETTE.$mode tokens")
            ColorToken.entries.forEach { token ->
                val value = hex.getValue(token.key)
                // #RRGGBB is opaque; #RRGGBBAA (only transparent) has its alpha last.
                val argb = if (value.length == 6) {
                    0xFF000000 or value.toLong(16)
                } else {
                    (value.substring(6).toLong(16) shl 24) or value.substring(0, 6).toLong(16)
                }
                assertEquals(argb, colors.getValue(token), "PALETTE.$mode.${token.key}")
            }
        }
    }

    @Test
    fun spacingMatchesTheRuntime() {
        val block = Regex("""SPACING = Object\.freeze\(\{([^}]*)\}\)""").find(runtime)
        assertNotNull(block)
        val spacing = Regex("""(\w+): (\d+)""").findAll(block.groupValues[1])
            .associate { it.groupValues[1] to it.groupValues[2].toInt() }
        assertEquals(Space.entries.associate { it.key to it.dp }, spacing)
    }

    @Test
    fun textStylesMatchTheRuntime() {
        val block = Regex("""TEXT = Object\.freeze\(\{([^}]*)\}\)""").find(runtime)
        assertNotNull(block)
        val styles = Regex("""(\w+): \[(\d+), (\d+), (true|false)]""").findAll(block.groupValues[1])
            .associate { match ->
                val (name, sp, weight, mono) = match.destructured
                name to Triple(sp.toInt(), weight.toInt(), mono.toBoolean())
            }
        assertEquals(TextStyleToken.entries.associate { it.key to Triple(it.sp, it.weight, it.mono) }, styles)
    }

    @Test
    fun limitsMatchTheRuntime() {
        assertTrue("callMillis: ${WidgetLimits.CALL_MILLIS}," in runtime)
        assertTrue("specBytes: ${WidgetLimits.SPEC_BYTES}," in runtime)
        assertEquals(16L * 1024 * 1024, WidgetLimits.CALL_MEMORY_BYTES)
        assertTrue("callMemoryBytes: 16 * 1024 * 1024," in runtime)
        assertTrue("childrenPerContainer: $MAX_TREE_CHILDREN," in runtime)
    }

    @Test
    fun theTokensAreTheRuntimes() {
        fun list(name: String) = Regex("""var $name = \[([^\]]*)]""").find(runtime)!!.groupValues[1]
            .split(',').map { it.trim().trim('\'') }.filter { it.isNotEmpty() }
        assertEquals(ColorToken.entries.map { it.key }, list("COLORS"))
        assertEquals(Space.entries.map { it.key }, list("SPACES"))
        assertEquals(TextStyleToken.entries.map { it.key }, list("TEXT_STYLES"))
        assertEquals(LineAlign.entries.map { it.key }, list("LINE_ALIGN"))
        assertEquals(BoxAlign.entries.map { it.key }, list("BOX_ALIGN"))
        assertEquals(ButtonStyle.entries.map { it.key }, list("BUTTON_STYLES"))
        assertEquals(NodeShape.entries.map { it.key }, list("SHAPES"))
        assertEquals(WidgetSize.entries.map { it.key }, list("SIZE_ORDER"))
    }
}
