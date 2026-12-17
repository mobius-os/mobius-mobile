package you.mobius.app.widgets

import android.content.ComponentName
import androidx.glance.appwidget.testing.unit.runGlanceAppWidgetUnitTest
import androidx.glance.testing.unit.hasClickAction
import androidx.glance.testing.unit.hasText
import java.io.File
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/** The Glance renderer drawing fixtures the platform's runtime made (see WidgetFixturesTest). */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class WidgetRenderTest {
    private val context = RuntimeEnvironment.getApplication()
    private val texts = WidgetDrawTexts(
        defaultTitle = "Möbius",
        defaultText = "Tap to open your workspace",
        removed = "Removed",
        timedOut = "Too slow",
        engineFailed = "Failed",
        cannotDraw = "Cannot draw",
        emptyCell = "Empty",
    )
    private val workspace = Workspace(ComponentName(context, "you.mobius.app.MainActivity"), "https://a.mobius.you")

    private fun tree(name: String): WidgetNode {
        val out = parseStepOutput(File("src/androidHostTest/resources/widgets/trees/$name.json").readText(), null)
        return parseWidgetTree(out.treeJson!!)
    }

    @Test
    fun minesweeperDrawsItsHeaderAndATappableBoard() = runGlanceAppWidgetUnitTest {
        setAppWidgetSize(MobiusWidget.LARGE_SIZE)
        setContext(context)
        provideComposable {
            WidgetTreeContent(tree("minesweeper-large"), WidgetSize.Large, WidgetColors(null), texts, workspace)
        }
        onNode(hasText("10 mines left")).assertExists()
        onNode(hasText("⛏ Dig")).assertExists()
        // 64 cells and the two header buttons.
        onAllNodes(hasClickAction()).assertCountEquals(66)
    }

    @Test
    fun aFinishedMoveLeavesTakenCellsUntappable() = runGlanceAppWidgetUnitTest {
        setAppWidgetSize(MobiusWidget.SMALL_SIZE)
        setContext(context)
        provideComposable {
            WidgetTreeContent(tree("tic-tac-toe-small-move"), WidgetSize.Small, WidgetColors(null), texts, workspace)
        }
        onNode(hasText("✕")).assertExists()
        // Nine cells, two taken.
        onAllNodes(hasClickAction()).assertCountEquals(7)
    }

    @Test
    fun aWidgetWithoutASpecIsTheMobiusShortcut() = runGlanceAppWidgetUnitTest {
        setContext(context)
        provideComposable { WidgetContent(null, null, WidgetSize.Small, texts, workspace.app) }
        onNode(hasText("Möbius")).assertExists()
        onNode(hasText("Tap to open your workspace")).assertExists()
        onAllNodes(hasClickAction()).assertCountEquals(1)
    }

    @Test
    fun aWidgetWithNoTreeForItsSizeSaysWhy() = runGlanceAppWidgetUnitTest {
        setContext(context)
        val spec = SavedSpec("minesweeper", "Minesweeper", "{}", "https://a.mobius.you", 0, 1)
        val instance = WidgetInstance(
            appWidgetId = 3,
            specId = "minesweeper",
            errors = mapOf("small" to WidgetProblem("layouts.large", "8 rows; at most 4 for this widget size.")),
        )
        provideComposable { WidgetContent(instance, spec, WidgetSize.Small, texts, workspace.app) }
        onNode(hasText("Minesweeper")).assertExists()
        onNode(hasText("8 rows; at most 4 for this widget size.")).assertExists()
    }

    @Test
    fun aRemovedWidgetSaysSo() = runGlanceAppWidgetUnitTest {
        setContext(context)
        val instance = WidgetInstance(appWidgetId = 3, specId = "gone", removed = true)
        provideComposable { WidgetContent(instance, null, WidgetSize.Small, texts, workspace.app) }
        onNode(hasText("Removed")).assertExists()
    }
}
