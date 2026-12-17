package you.mobius.app.widgets

import androidx.test.ext.junit.runners.AndroidJUnit4
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking
import org.junit.Test
import org.junit.runner.RunWith

/**
 * The real script engine (QuickJS, a native library, so not in host tests) running the runtime.js
 * the app ships. Run with `./gradlew :shared:connectedAndroidDeviceTest` on a device or emulator.
 */
@RunWith(AndroidJUnit4::class)
class QuickJsWidgetEngineTest {
    private val engine = QuickJsWidgetEngine()

    private fun spec(script: String) =
        """{"spec":"mobius-widget/1","id":"counter","title":"Counter","script":${jsonString(script)},
        "layouts":{"small":{"type":"button","label":"Taps {{n}}","action":{"name":"add"}}}}"""

    private fun ctx(size: WidgetSize = WidgetSize.Small) = StepContext(1_798_000_000_000, 60, size, 42, "android")

    private val counter = spec(
        "function init(ctx) { return { n: 0 } }\n" +
            "function reduce(state, action) { return { n: state.n + 1 } }",
    )

    @Test
    fun aGoodSpecPassesCheckAndABadOneSaysWhy() = runBlocking<Unit> {
        assertTrue(engine.check(counter).isEmpty())
        val problems = engine.check("""{"spec":"mobius-widget/1","id":"Bad Id","title":"x","layouts":{}}""")
        assertTrue(problems.any { it.path == "id" }, problems.toString())
    }

    @Test
    fun stepsRunInitReduceAndView() = runBlocking<Unit> {
        val first = engine.step(counter, null, null, ctx())
        assertTrue(first.ok, first.errors.toString())
        assertEquals("""{"n":0}""", first.stateJson)
        val tapped = engine.step(counter, first.stateJson, """{"name":"add","args":{}}""", ctx())
        assertEquals("""{"n":1}""", tapped.stateJson)
        val button = parseWidgetTree(assertNotNull(tapped.treeJson)) as WidgetNode.Button
        assertEquals("Taps 1", button.label)
    }

    @Test
    fun theScriptSeesTheHostsTimeAndNothingElse() = runBlocking<Unit> {
        val probe = spec(
            "function view(state, ctx) { return { n: [Date.now(), ctx.today, ctx.platform, " +
                "typeof fetch, typeof setTimeout, typeof globalThis].join(' ') } }",
        )
        val out = engine.step(probe, null, null, ctx())
        val label = (parseWidgetTree(assertNotNull(out.treeJson)) as WidgetNode.Button).label
        assertEquals("Taps 1798000000000 2026-12-23 android undefined undefined undefined", label)
    }

    @Test
    fun aRunawayScriptIsStoppedAndTheStateKept() = runBlocking<Unit> {
        val loop = spec("function reduce(state) { while (true) {} }")
        val out = engine.step(loop, """{"n":3}""", """{"name":"add"}""", ctx())
        assertEquals("""{"n":3}""", out.stateJson)
        assertEquals(WidgetProblem.Kind.TimedOut, out.errors.single().kind)
    }

    @Test
    fun aScriptCantTakeAllTheMemory() = runBlocking<Unit> {
        val hog = spec("function reduce(state) { var a = []; while (true) a.push(new Array(100000).fill(1)) }")
        val out = engine.step(hog, """{"n":3}""", """{"name":"add"}""", ctx())
        assertEquals("""{"n":3}""", out.stateJson)
        assertTrue(out.errors.isNotEmpty())
    }

    @Test
    fun aThrowingScriptReportsTheRuntimesError() = runBlocking<Unit> {
        val broken = spec("function reduce(state) { throw new Error('nope') }")
        val out = engine.step(broken, """{"n":3}""", """{"name":"add"}""", ctx())
        assertEquals("""{"n":3}""", out.stateJson)
        assertEquals(WidgetProblem("script.reduce", "nope"), out.errors.single())
        // The view still drew.
        assertNotNull(out.treeJson)
    }
}

private fun jsonString(text: String) = kotlinx.serialization.json.JsonPrimitive(text).toString()
