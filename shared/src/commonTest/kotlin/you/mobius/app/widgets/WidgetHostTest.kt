package you.mobius.app.widgets

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import you.mobius.app.KeyValueStore
import you.mobius.app.bridgeScript

private class MemoryStore : KeyValueStore {
    val values = mutableMapOf<String, String>()
    override fun getString(key: String) = values[key]
    override fun putString(key: String, value: String) {
        values[key] = value
    }

    override fun remove(key: String) {
        values.remove(key)
    }
}

/**
 * A stand-in for the runtime: the state is a tap count, init makes it 0, any action adds one,
 * and the tree is a text saying the count and the size. A spec with "bad" in its title fails check.
 */
private class FakeEngine : WidgetEngine {
    val steps = mutableListOf<Pair<WidgetSize, String?>>()
    var failView = false

    override suspend fun check(specJson: String): List<WidgetProblem> =
        if ("bad" in specJson) listOf(WidgetProblem("title", "Too bad.")) else emptyList()

    override suspend fun step(specJson: String, stateJson: String?, actionJson: String?, ctx: StepContext): StepOutput {
        steps += ctx.size to actionJson
        val count = (stateJson?.toInt() ?: 0) + if (actionJson != null) 1 else 0
        if (failView) return StepOutput(false, "$count", null, listOf(WidgetProblem("script.view", "Broken.")))
        val tree = """{"type":"text","text":"$count ${ctx.size.key}"}"""
        return StepOutput(true, "$count", tree, emptyList())
    }
}

private class FakePlacer : WidgetPlacer {
    val redrawn = mutableListOf<Int>()
    var pinResult = PinResult.Requested

    override suspend fun pin(specId: String, size: WidgetSize?) = pinResult

    override suspend fun redraw(appWidgetIds: Collection<Int>) {
        redrawn += appWidgetIds
    }
}

private object PlainTexts : WidgetTexts {
    override suspend fun notASpec() = "not a spec"
    override suspend fun notFound(id: String) = "no $id"
    override suspend fun failed() = "failed"
}

private const val HOUR = 3_600_000L

class WidgetHostTest {
    private val memory = MemoryStore()
    private val store = WidgetStore(memory)
    private val engine = FakeEngine()
    private var time = 1_000 * HOUR
    private val host = WidgetHost(store, engine, "test", now = { time }, tzOffset = { 60 }, seed = { 7 })
    private val placer = FakePlacer()
    private val bridge = WidgetBridge(host, placer, PlainTexts)

    private fun spec(id: String = "counter", title: String = "Counter", refresh: String = "none") =
        """{"spec":"mobius-widget/1","id":"$id","title":"$title","refresh":"$refresh","open":"/shell/?app=3",
        "theme":{"accent":"#E8590C"},"layouts":{"small":{"type":"text","text":"x"}}}"""

    private fun text(id: Int, size: WidgetSize) = store.instance(id)?.trees?.get(size.key)?.let {
        (parseWidgetTree(it) as WidgetNode.Text).text
    }

    @Test
    fun savingKeepsTheSpecWithItsOrigin() = runTest {
        assertIs<SaveResult.Saved>(host.save(spec(), "https://a.mobius.you"))
        val saved = store.spec("counter")!!
        assertEquals("Counter", saved.title)
        assertEquals("https://a.mobius.you", saved.origin)
        assertEquals("/shell/?app=3", saved.open)
        assertEquals("#E8590C", saved.accent)
        assertEquals(1, saved.revision)
        assertEquals(time, saved.savedAt)
        assertIs<SaveResult.Saved>(host.save(spec(title = "Counter 2"), "https://a.mobius.you"))
        assertEquals(2, store.spec("counter")!!.revision)
        assertEquals(listOf("counter"), host.specs().map { it.id })
    }

    @Test
    fun badSpecsAreNotSaved() = runTest {
        val invalid = SaveResult.Invalid(listOf(WidgetProblem("title", "Too bad.")))
        assertEquals(invalid, host.save(spec(title = "bad"), "o"))
        assertEquals(SaveResult.NotASpec, host.save("[1, 2]", "o"))
        assertEquals(SaveResult.NotASpec, host.save("{", "o"))
        assertTrue(host.specs().isEmpty())
    }

    @Test
    fun aBoundWidgetHasATreeForEverySize() = runTest {
        host.save(spec(), "o")
        host.bind(5, "counter")
        WidgetSize.entries.forEach { assertEquals("0 ${it.key}", text(5, it)) }
        // Init ran once; the other sizes viewed its state.
        assertEquals("0", store.instance(5)!!.stateJson)
        assertEquals(time, store.instance(5)!!.lastViewAt)
        assertEquals(60, store.instance(5)!!.lastTzOffset)
    }

    @Test
    fun aTapRunsOnceAtItsSizeThenTheOthersView() = runTest {
        host.save(spec(), "o")
        host.bind(5, "counter")
        engine.steps.clear()
        host.tap(5, WidgetSize.Medium, """{"name":"add","args":{}}""")
        assertEquals(
            listOf(
                WidgetSize.Medium to """{"name":"add","args":{}}""",
                WidgetSize.Small to null,
                WidgetSize.Large to null,
            ),
            engine.steps,
        )
        WidgetSize.entries.forEach { assertEquals("1 ${it.key}", text(5, it)) }
    }

    @Test
    fun aFailedViewKeepsTheLastGoodTree() = runTest {
        host.save(spec(), "o")
        host.bind(5, "counter")
        engine.failView = true
        host.tap(5, WidgetSize.Small, """{"name":"add"}""")
        val instance = store.instance(5)!!
        assertEquals("1", instance.stateJson)
        assertEquals("0 small", text(5, WidgetSize.Small))
        assertEquals(WidgetProblem("script.view", "Broken."), instance.errors["small"])
        engine.failView = false
        host.tap(5, WidgetSize.Small, """{"name":"add"}""")
        assertEquals("2 small", text(5, WidgetSize.Small))
        assertTrue(store.instance(5)!!.errors.isEmpty())
    }

    @Test
    fun savingAgainRedrawsPlacedCopiesAndKeepsTheirState() = runTest {
        host.save(spec(), "o")
        host.bind(5, "counter")
        host.bind(6, null)
        host.tap(5, WidgetSize.Small, """{"name":"add"}""")
        val result = assertIs<SaveResult.Saved>(host.save(spec(title = "Renamed"), "o"))
        assertEquals(listOf(5), result.redraw)
        assertEquals("1", store.instance(5)!!.stateJson)
        assertNull(store.instance(6)!!.specId)
    }

    @Test
    fun removingASpecMarksItsWidgets() = runTest {
        host.save(spec(), "o")
        host.bind(5, "counter")
        assertEquals(listOf(5), host.remove("counter"))
        assertTrue(store.instance(5)!!.removed)
        assertNull(store.spec("counter"))
        // A removed widget takes no taps, and saving the spec again brings it back.
        engine.steps.clear()
        host.tap(5, WidgetSize.Small, """{"name":"add"}""")
        assertTrue(engine.steps.isEmpty())
        host.save(spec(), "o")
        assertFalse(store.instance(5)!!.removed)
    }

    @Test
    fun refreshRedrawsOnANewHourOrDay() = runTest {
        host.save(spec(refresh = "hourly"), "o")
        host.bind(5, "counter")
        assertFalse(host.refreshIfStale(5))
        time += HOUR
        assertTrue(host.refreshIfStale(5))
        assertFalse(host.refreshIfStale(5))
        assertFalse(isStale("none", 0, 0, 10 * HOUR, 0))
        assertTrue(isStale("daily", 23 * HOUR, 0, 24 * HOUR, 0))
        // 23:30 UTC is 00:30 the next day an hour east of UTC.
        assertTrue(isStale("daily", 22 * HOUR, 60, 23 * HOUR + HOUR / 2, 60))
        assertFalse(isStale("daily", 22 * HOUR, 0, 23 * HOUR + HOUR / 2, 0))
    }

    @Test
    fun aWidgetPlacedFromThePageNeedsNoPicking() = runTest {
        host.save(spec(), "o")
        assertFalse(host.claimPendingPin(5))
        host.notePin("counter")
        assertTrue(host.claimPendingPin(5))
        assertEquals("counter", store.instance(5)!!.specId)
        // The system's word on the same widget then keeps its state.
        host.tap(5, WidgetSize.Small, """{"name":"add"}""")
        host.bind(5, "counter", keepIfSame = true)
        assertEquals("1", store.instance(5)!!.stateJson)
        // An old request isn't taken for a widget added from the widget list.
        host.notePin("counter")
        time += HOUR
        assertFalse(host.claimPendingPin(6))
    }

    @Test
    fun theStoreRoundTripsAndSkipsWhatItCantRead() {
        val spec = SavedSpec("a", "A", "{}", "https://o", 5, 2, "daily", "/x", "#000000")
        store.putSpec(spec)
        assertEquals(spec, store.spec("a"))
        val instance = WidgetInstance(
            appWidgetId = 9,
            specId = "a",
            stateJson = """{"n":1}""",
            trees = mapOf("small" to """{"type":"spacer"}"""),
            errors = mapOf("large" to WidgetProblem("script", kind = WidgetProblem.Kind.TimedOut)),
            lastViewAt = 3,
            lastTzOffset = -300,
            removed = true,
        )
        store.putInstance(instance)
        assertEquals(instance, store.instance(9))
        assertEquals(listOf(instance), store.instances())
        store.putPendingPin(PendingPin("a", 4))
        assertEquals(PendingPin("a", 4), store.pendingPin())
        memory.values["widgets.spec.a"] = "garbage"
        assertNull(store.spec("a"))
        assertTrue(store.specs().isEmpty())
        val before = store.changes.value
        store.removeInstance(9)
        assertTrue(store.instances().isEmpty())
        assertTrue(store.changes.value > before)
    }

    @Test
    fun theBridgeRepliesInThePagesShapes() = runTest {
        assertEquals("""{"saved":true}""", bridge.handle(SAVE_WIDGET, WidgetMessage(spec = spec()), "o"))
        val bad = bridge.handle(SAVE_WIDGET, WidgetMessage(spec = spec(title = "bad")), "o")
        val invalid = Json.parseToJsonElement(bad)
        assertEquals("invalid_spec", invalid.jsonObject["error"]!!.jsonObject["code"]!!.jsonPrimitive.content)
        assertEquals("title: Too bad.", invalid.jsonObject["error"]!!.jsonObject["message"]!!.jsonPrimitive.content)
        assertEquals(
            """{"error":{"code":"invalid_spec","message":"not a spec"}}""",
            bridge.handle(SAVE_WIDGET, WidgetMessage(), "o"),
        )

        val list = Json.parseToJsonElement(bridge.handle(LIST_WIDGETS, WidgetMessage(), "o")).jsonArray
        assertEquals("counter", list.single().jsonObject["id"]!!.jsonPrimitive.content)
        assertEquals(1, list.single().jsonObject["revision"]!!.jsonPrimitive.int)

        assertEquals("\"requested\"", bridge.handle(PIN_WIDGET, WidgetMessage(id = "counter", size = "small"), "o"))
        assertEquals("counter", store.pendingPin()?.specId)
        placer.pinResult = PinResult.Unsupported
        assertEquals("\"unsupported\"", bridge.handle(PIN_WIDGET, WidgetMessage(id = "counter"), "o"))
        assertEquals(
            """{"error":{"code":"not_found","message":"no nope"}}""",
            bridge.handle(PIN_WIDGET, WidgetMessage(id = "nope"), "o"),
        )

        host.bind(5, "counter")
        assertEquals("null", bridge.handle(REMOVE_WIDGET, WidgetMessage(id = "counter"), "o"))
        assertEquals(listOf(5), placer.redrawn)
        assertEquals("[]", bridge.handle(LIST_WIDGETS, WidgetMessage(), "o"))
    }

    @Test
    fun onlyAPlatformWithWidgetsOffersThem() {
        val with = bridgeScript("https://a.mobius.you", "post", widgets = true)
        val without = bridgeScript("https://a.mobius.you", "post", widgets = false)
        assertTrue("widgets: Object.freeze" in with)
        listOf(SAVE_WIDGET, PIN_WIDGET, LIST_WIDGETS, REMOVE_WIDGET).forEach {
            assertTrue("\"$it\"" in with)
            assertFalse("\"$it\"" in without)
        }
        assertFalse("widgets" in without)
        // Everything else is the same.
        assertTrue("moveFolderFile" in with && "moveFolderFile" in without)
    }
}
