package you.mobius.app.widgets

import java.io.File
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Test

/**
 * The trees the platform's own runtime made from the four example specs (resources/widgets/trees,
 * made by scripts/update-widget-runtime.sh with cli.js), at every size and after taps: the app
 * must read every one of them.
 */
class WidgetFixturesTest {
    private val trees = File("src/androidHostTest/resources/widgets/trees")
    private val examples = File("src/androidHostTest/resources/widgets/examples")

    private fun output(name: String): StepOutput = parseStepOutput(File(trees, "$name.json").readText(), null)

    private fun tree(name: String): WidgetNode = parseWidgetTree(assertNotNull(output(name).treeJson, name))

    @Test
    fun everyTreeTheRuntimeMadeIsRead() {
        val files = trees.listFiles { file -> file.name.endsWith(".json") }.orEmpty()
        assertTrue(files.size >= 12, "fixtures in $trees")
        files.forEach { file ->
            val out = parseStepOutput(file.readText(), null)
            val tree = out.treeJson
            if (tree != null) {
                parseWidgetTree(tree)
                assertNotNull(out.stateJson, file.name)
            } else {
                // Only a layout over its size's limits has no tree, and it says why.
                assertTrue(out.errors.isNotEmpty(), file.name)
            }
        }
    }

    @Test
    fun theExamplesAreTheFourSpecs() {
        val ids = examples.listFiles().orEmpty()
            .map { Json.parseToJsonElement(it.readText()).jsonObject["id"]!!.jsonPrimitive.content }
        assertEquals(setOf("minesweeper", "tic-tac-toe", "habit-streak", "new-year-countdown"), ids.toSet())
    }

    @Test
    fun minesweeperIsAnEightByEightBoardOfCells() {
        val root = assertIs<WidgetNode.Line>(tree("minesweeper-large"))
        val header = assertIs<WidgetNode.Line>(root.children[0])
        assertEquals("10 mines left", assertIs<WidgetNode.Text>(header.children[0]).text)
        val grid = assertIs<WidgetNode.Line>(root.children[1])
        assertTrue(grid.grid && grid.vertical && grid.look.fill)
        assertEquals(8, grid.children.size)
        grid.children.forEachIndexed { r, row ->
            val cells = assertIs<WidgetNode.Line>(row).children
            assertEquals(8, cells.size)
            cells.forEachIndexed { c, cell ->
                val button = assertIs<WidgetNode.Button>(cell)
                assertEquals(ButtonStyle.Cell, button.style)
                assertTrue(button.look.fill)
                val action = assertIs<WidgetAction.Step>(button.action)
                assertEquals("""{"name":"tap","args":{"r":$r,"c":$c}}""", action.toJson())
            }
        }
        // Too big for the smaller sizes: no tree, and the runtime's reason.
        val small = output("minesweeper-small")
        assertNull(small.treeJson)
        assertTrue("at most 4" in small.errors.single().message)
    }

    @Test
    fun aDugCellIsOpenAndTakesNoMoreTaps() {
        val grid = assertIs<WidgetNode.Line>(assertIs<WidgetNode.Line>(tree("minesweeper-large-dig")).children[1])
        val cells = grid.children.flatMap { assertIs<WidgetNode.Line>(it).children }.map { it as WidgetNode.Button }
        val dug = cells[3 * 8 + 3]
        assertNull(dug.action)
        assertEquals(ColorToken.Surface, dug.color)
        assertTrue(cells.any { it.action != null })
    }

    @Test
    fun ticTacToeAnswersAMove() {
        val grid = assertIs<WidgetNode.Line>(tree("tic-tac-toe-small-move")).children
            .filterIsInstance<WidgetNode.Line>().single { it.grid }
        val labels = grid.children.flatMap { assertIs<WidgetNode.Line>(it).children }
            .map { (it as WidgetNode.Button).label }
        assertEquals("✕", labels[0])
        assertEquals(1, labels.count { it == "◯" })
    }

    @Test
    fun theHabitIsDoneToday() {
        val buttons = mutableListOf<WidgetNode.Button>()
        fun collect(node: WidgetNode) {
            when (node) {
                is WidgetNode.Button -> buttons += node
                is WidgetNode.Line -> node.children.forEach(::collect)
                is WidgetNode.Box -> node.children.forEach(::collect)
                else -> Unit
            }
        }
        collect(tree("habit-streak-small-done"))
        assertEquals(listOf("Done ✓"), buttons.map { it.label })
        assertEquals(ButtonStyle.Tonal, buttons.single().style)
    }

    @Test
    fun theCountdownShowsATimerOnItsLastDay() {
        val root = assertIs<WidgetNode.Line>(tree("new-year-countdown-small-last-day"))
        val timer = root.children.filterIsInstance<WidgetNode.Timer>().single()
        assertEquals(TimerDirection.Down, timer.direction)
        // Midnight on 1 January 2027 an hour east of UTC (cli.js's time zone).
        assertEquals(1798758000000L, timer.target)
        assertEquals(LineAlign.Center, timer.align)
        val before = assertIs<WidgetNode.Line>(tree("new-year-countdown-small"))
        assertTrue(before.children.none { it is WidgetNode.Timer })
    }
}
