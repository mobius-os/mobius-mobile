package you.mobius.app.widgets

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.serialization.json.JsonPrimitive

class WidgetTreeTest {
    @Test
    fun columnAndRowReadTheirLayout() {
        val tree = parseWidgetTree(
            """{"type":"column","padding":"sm","background":"surfaceVariant","shape":"rounded","gap":"xs",
            "align":"center","justify":"end","children":[{"type":"row","fill":true,"grid":true,"children":[]}]}""",
        )
        assertIs<WidgetNode.Line>(tree)
        assertTrue(tree.vertical)
        assertEquals(NodeLook(Space.Sm, ColorToken.SurfaceVariant, NodeShape.Rounded, fill = false), tree.look)
        assertEquals(Space.Xs, tree.gap)
        assertEquals(LineAlign.Center, tree.align)
        assertEquals(LineAlign.End, tree.justify)
        val row = assertIs<WidgetNode.Line>(tree.children.single())
        assertEquals(false, row.vertical)
        assertTrue(row.grid)
        assertTrue(row.look.fill)
        assertEquals(LineAlign.Start, row.align)
    }

    @Test
    fun boxCentersByDefault() {
        val box = assertIs<WidgetNode.Box>(parseWidgetTree("""{"type":"box","children":[]}"""))
        assertEquals(BoxAlign.Center, box.align)
        val placed = assertIs<WidgetNode.Box>(parseWidgetTree("""{"type":"box","align":"bottomEnd","children":[]}"""))
        assertEquals(LineAlign.End, placed.align.vertical)
        assertEquals(LineAlign.End, placed.align.horizontal)
    }

    @Test
    fun textReadsItsStyle() {
        val text = assertIs<WidgetNode.Text>(
            parseWidgetTree(
                """{"type":"text","text":"🔥 3","style":"display","color":"muted","align":"center","maxLines":2}""",
            ),
        )
        assertEquals("🔥 3", text.text)
        assertEquals(TextStyleToken.Display, text.style)
        assertEquals(ColorToken.Muted, text.color)
        assertEquals(LineAlign.Center, text.align)
        assertEquals(2, text.maxLines)
        val plain = assertIs<WidgetNode.Text>(parseWidgetTree("""{"type":"text","text":""}"""))
        assertEquals(TextStyleToken.Body, plain.style)
        assertNull(plain.maxLines)
    }

    @Test
    fun buttonsReadTheirActions() {
        val step = assertIs<WidgetNode.Button>(
            parseWidgetTree(
                """{"type":"button","label":"","style":"cell","enabled":true,"color":"surface","textColor":"danger",
                "action":{"name":"tap","args":{"r":2,"c":5}},"fill":true}""",
            ),
        )
        assertEquals(ButtonStyle.Cell, step.style)
        assertEquals(ColorToken.Surface, step.color)
        assertEquals(ColorToken.Danger, step.textColor)
        val action = assertIs<WidgetAction.Step>(step.action)
        assertEquals("tap", action.name)
        assertEquals(JsonPrimitive(2), action.args["r"])
        assertEquals("""{"name":"tap","args":{"r":2,"c":5}}""", action.toJson())

        val open = assertIs<WidgetNode.Button>(
            parseWidgetTree("""{"type":"button","label":"Open","action":{"open":"/shell/?app=12"}}"""),
        )
        assertEquals(WidgetAction.Open("/shell/?app=12"), open.action)
        // The runtime's defaults for a filled button.
        assertEquals(ColorToken.Accent, open.color)
        assertEquals(ColorToken.OnAccent, open.textColor)
    }

    @Test
    fun aDisabledButtonTakesNoTaps() {
        val button = assertIs<WidgetNode.Button>(
            parseWidgetTree("""{"type":"button","label":"1","style":"cell","enabled":false,"action":{"name":"tap"}}"""),
        )
        assertNull(button.action)
        assertEquals(ColorToken.SurfaceVariant, button.color)
    }

    @Test
    fun progressTimerAndSpacer() {
        val progress = assertIs<WidgetNode.Progress>(
            parseWidgetTree("""{"type":"progress","value":1.5,"kind":"circular","color":"success"}"""),
        )
        assertEquals(1f, progress.value)
        assertEquals(ProgressKind.Circular, progress.kind)
        val timer = assertIs<WidgetNode.Timer>(
            parseWidgetTree(
                """{"type":"timer","target":1798761600000,"direction":"up","style":"title","align":"end"}""",
            ),
        )
        assertEquals(1798761600000L, timer.target)
        assertEquals(TimerDirection.Up, timer.direction)
        assertEquals(TextStyleToken.Title, timer.style)
        val spacer = assertIs<WidgetNode.Spacer>(parseWidgetTree("""{"type":"spacer","fill":true}"""))
        assertNull(spacer.size)
        assertTrue(spacer.look.fill)
        assertEquals(Space.Lg, assertIs<WidgetNode.Spacer>(parseWidgetTree("""{"type":"spacer","size":"lg"}""")).size)
    }

    @Test
    fun badTreesAreRefused() {
        val bad = listOf(
            "not json",
            "[]",
            """{"type":"grid","cells":[]}""",
            """{"children":[]}""",
            """{"type":"column"}""",
            """{"type":"column","children":[1]}""",
            """{"type":"text"}""",
            """{"type":"text","text":5}""",
            """{"type":"text","text":"a","color":"#FF0000"}""",
            """{"type":"text","text":"a","maxLines":9}""",
            """{"type":"text","text":"a","padding":"huge"}""",
            """{"type":"button","label":"a","action":{"open":"https://evil.example"}}""",
            """{"type":"button","label":"a","action":{"name":"no spaces"}}""",
            """{"type":"button","label":"a","action":{"name":"tap","args":[1]}}""",
            """{"type":"button","label":"a","enabled":"yes"}""",
            """{"type":"progress","value":"half"}""",
            """{"type":"row","children":[${List(11) { """{"type":"spacer"}""" }.joinToString(",")}]}""",
        )
        bad.forEach { json -> assertFailsWith<WidgetTreeException>(json) { parseWidgetTree(json) } }
    }

    @Test
    fun deepAndHugeTreesAreRefused() {
        val deep = (1..MAX_TREE_DEPTH).fold("""{"type":"spacer"}""") { inner, _ ->
            """{"type":"box","children":[$inner]}"""
        }
        assertFailsWith<WidgetTreeException> { parseWidgetTree(deep) }
        val row = """{"type":"row","children":[${List(10) { """{"type":"spacer"}""" }.joinToString(",")}]}"""
        val rows = """{"type":"column","children":[${List(10) { row }.joinToString(",")}]}"""
        val huge = """{"type":"column","children":[${List(3) { rows }.joinToString(",")}]}"""
        assertFailsWith<WidgetTreeException> { parseWidgetTree(huge) }
    }

    @Test
    fun unknownFieldsAreIgnored() {
        val text = assertIs<WidgetNode.Text>(parseWidgetTree("""{"type":"text","text":"a","later":true}"""))
        assertEquals("a", text.text)
    }

    @Test
    fun sizeClassesFollowTheWidgetsSize() {
        assertEquals(WidgetSize.Small, WidgetSize.of(150f, 150f))
        assertEquals(WidgetSize.Small, WidgetSize.of(200f, 400f))
        assertEquals(WidgetSize.Medium, WidgetSize.of(320f, 150f))
        assertEquals(WidgetSize.Large, WidgetSize.of(320f, 320f))
        assertEquals(WidgetSize.Large, WidgetSize.of(250f, 250f))
        assertEquals(WidgetSize.Medium, WidgetSize.fromKey("medium"))
        assertNull(WidgetSize.fromKey("huge"))
    }

    @Test
    fun accentColorsAreRead() {
        assertEquals(0xFFE8590C, parseHexColor("#E8590C"))
        assertNull(parseHexColor("E8590C"))
        assertNull(parseHexColor("#E8590"))
        assertNull(parseHexColor("#GGGGGG"))
        assertEquals(0xFFE8590C, WidgetPalette.argb(ColorToken.Accent, dark = true, accent = 0xFFE8590C))
        assertEquals(0xFF8EA6FF, WidgetPalette.argb(ColorToken.Accent, dark = true))
        assertEquals(0xFF3B5BDB, WidgetPalette.argb(ColorToken.Accent, dark = false))
    }
}
