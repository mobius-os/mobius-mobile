package you.mobius.app.widget

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

class WidgetSpecTest {
    private val scope = WidgetScope(
        buildJsonObject {
            put("count", "2/4")
            put("progress", 0.5)
            put("tiles", buildJsonArray { add(buildJsonArray { add(buildJsonObject { put("id", "water") }) }) })
        },
    )

    @Test
    fun readsTheWidgetAWorkspaceAgentMade() {
        val spec = parseWidgetSpec(HABITS)
        assertEquals("Habits", spec.title)
        assertEquals("daily", spec.refresh)
        assertEquals(listOf(WidgetSize.Small, WidgetSize.Medium, WidgetSize.Large), spec.sizes)
        val small = assertIs<WidgetNode.Column>(spec.layouts["small"])
        assertEquals(8, widgetDp(small.padding))
        assertEquals(4, widgetDp(small.gap))
        val grid = assertIs<WidgetNode.Grid>(small.children[1])
        assertTrue(grid.fill)
        val large = assertIs<WidgetNode.Column>(spec.layouts["large"])
        val habits = assertIs<WidgetNode.Column>(large.children[2])
        assertEquals("{{habits}}", habits.each)
        assertIs<WidgetNode.Row>(habits.template)
        assertIs<WidgetNode.Progress>(large.children[1])
    }

    @Test
    fun bindingsKeepTypesAndBindTheCurrentCell() {
        assertEquals("2/4 done", scope.text("{{count}} done"))
        assertEquals(0.5, scope.number("{{progress}}"))
        assertIs<JsonArray>(scope.value("{{tiles}}"))
        val cell = scope.with(buildJsonObject { put("id", "read") }, 3, "cell", "item")
        assertEquals("read read 3", cell.text("{{cell.id}} {{item.id}} {{index}}"))
        assertEquals(
            buildJsonObject {
                put("name", "toggle")
                put("args", buildJsonObject { put("id", "read") })
            },
            cell.action(WidgetAction("toggle", mapOf("id" to "{{cell.id}}"))),
        )
        assertEquals(JsonPrimitive("plain"), scope.value("plain"))
    }

    @Test
    fun picksTheLargestLayoutThatFits() {
        val spec = parseWidgetSpec(
            """{"spec":"mobius-widget/1","id":"x","title":"X","layouts":{
              "small":{"type":"text","text":"s"},"large":{"type":"spacer"}}}""",
        )
        assertEquals(WidgetNode.Text("s"), spec.layoutFor(WidgetSize.Medium))
        assertEquals(WidgetNode.Spacer(), spec.layoutFor(WidgetSize.Large))
        assertNull(spec.copy(layouts = mapOf("large" to WidgetNode.Spacer())).layoutFor(WidgetSize.Small))
    }

    @Test
    fun readsBoxesAndTimers() {
        val spec = parseWidgetSpec(
            """{"spec":"mobius-widget/1","id":"x","title":"X","layouts":{"small":{"type":"box","align":"bottomEnd",
              "padding":"sm","children":[{"type":"timer","target":"{{deadline}}","direction":"up","align":"center"},
              {"type":"timer","target":1798761600000}]}}}""",
        )
        val box = assertIs<WidgetNode.Box>(spec.layouts["small"])
        assertEquals("bottomEnd", box.align)
        assertEquals(8, widgetDp(box.padding))
        val up = assertIs<WidgetNode.Timer>(box.children[0])
        assertEquals("up", up.direction)
        assertEquals(1.5e12, WidgetScope(buildJsonObject { put("deadline", 1.5e12) }).number(up.target.content))
        val down = assertIs<WidgetNode.Timer>(box.children[1])
        assertEquals(WidgetNode.Timer(JsonPrimitive(1798761600000)), down)
        assertFailsWith<InvalidWidgetSpec> {
            parseWidgetSpec("""{"spec":"mobius-widget/1","id":"x","title":"X","layouts":{"small":{"type":"timer"}}}""")
        }
    }

    @Test
    fun sizeClassesFollowTheWidgetsDimensions() {
        assertEquals(WidgetSize.Small, WidgetSize.of(160f, 160f))
        assertEquals(WidgetSize.Medium, WidgetSize.of(330f, 160f))
        assertEquals(WidgetSize.Large, WidgetSize.of(330f, 340f))
    }

    @Test
    fun sizeTokensAndNumbers() {
        assertEquals(
            listOf(4, 8, 12, 16, 24, 10, 0),
            listOf("xs", "sm", "md", "lg", "xl", "10", "nope").map {
                widgetDp(JsonPrimitive(it))
            },
        )
        assertEquals(6, widgetDp(JsonPrimitive(6)))
    }

    @Test
    fun refusesBadSpecsWithAReason() {
        val bad = listOf(
            """{"spec":"other/2","id":"x","title":"X","layouts":{"small":{"type":"spacer"}}}""",
            """{"spec":"mobius-widget/1","id":"Bad id","title":"X","layouts":{"small":{"type":"spacer"}}}""",
            """{"spec":"mobius-widget/1","id":"x","title":"X","layouts":{}}""",
            """{"spec":"mobius-widget/1","id":"x","title":"X","layouts":{"small":{"type":"carousel"}}}""",
        )
        bad.forEach { json ->
            assertTrue(assertFailsWith<InvalidWidgetSpec> { parseWidgetSpec(json) }.message!!.isNotBlank())
        }
    }

    @Test
    fun programStartsFromInitAndPassesTheContext() {
        val spec = parseWidgetSpec(HABITS)
        val program = reducerProgram(spec, null, null, WidgetContext("2026-12-17", 1L))
        assertTrue("let state = null;" in program)
        assertTrue("typeof init === \"function\" ? init(ctx)" in program)
        assertTrue("\"today\":\"2026-12-17\"" in program)
        assertTrue("reduce(" !in program.substringAfter(";JSON.stringify"))
    }

    @Test
    fun contextGivesTheLiveDataAndWhenItWasMade() {
        val usage = buildJsonObject { put("used", 0.4) }
        val ctx = WidgetContext("2026-12-17", 1L, usage, 2L).toJson()
        assertEquals(usage, ctx["data"])
        assertEquals(JsonPrimitive(2L), ctx["dataAt"])
        val none = WidgetContext("2026-12-17", 1L).toJson()
        assertEquals(JsonNull, none["data"])
        assertEquals(JsonNull, none["dataAt"])
        val program = reducerProgram(parseWidgetSpec(HABITS), null, null, WidgetContext("2026-12-17", 1L, usage, 2L))
        assertTrue("\"data\":{\"used\":0.4},\"dataAt\":2" in program)
    }

    @Test
    fun readsLiveDataAndIgnoresWhatIsTooLarge() {
        assertEquals(
            WidgetLiveData(buildJsonObject { put("used", 3) }, 1765000000000L),
            parseWidgetData("""{"data":{"used":3},"at":1765000000000}"""),
        )
        assertEquals(WidgetLiveData(JsonNull, 5L), parseWidgetData("""{"data":null,"at":5}"""))
        assertNull(parseWidgetData("""{"data":{"used":3}}"""))
        assertNull(parseWidgetData("not json"))
        assertNull(parseWidgetData("""{"data":"${"x".repeat(MAX_WIDGET_DATA_BYTES + 1)}","at":5}"""))
    }

    @Test
    fun nodesWithAFalsyIfAreLeftOut() {
        val spec = parseWidgetSpec(
            """{"spec":"mobius-widget/1","id":"x","title":"X","layouts":{
              "small":{"type":"text","text":"s","if":"{{on}}"}}}""",
        )
        assertEquals("{{on}}", spec.layoutFor(WidgetSize.Small)?.condition)
        val values = WidgetScope(
            buildJsonObject {
                put("yes", true)
                put("no", false)
                put("zero", 0)
                put("one", 1)
                put("empty", "")
                put("word", "a")
                put("nothing", JsonNull)
                put("list", JsonArray(emptyList()))
                put("item", JsonObject(emptyMap()))
            },
        )
        fun shows(condition: String?) = values.shows(WidgetNode.Spacer(condition = condition))
        assertTrue(shows(null))
        listOf("{{yes}}", "{{one}}", "{{word}}", "{{list}}", "{{item}}", "shown", "{{word}}!").forEach {
            assertTrue(shows(it), it)
        }
        listOf("{{no}}", "{{zero}}", "{{empty}}", "{{nothing}}", "{{missing}}", "{{item.missing}}", "").forEach {
            assertFalse(shows(it), it)
        }
    }

    @Test
    fun dailyViewsAreStaleOnANewDayAndHourlyOnesOnANewHour() {
        assertFalse(isViewStale(DAILY, "2026-12-17T09", "2026-12-17T23"))
        assertTrue(isViewStale(DAILY, "2026-12-17T23", "2026-12-18T00"))
        assertFalse(isViewStale(null, "2026-12-17T09", "2026-12-17T10"))
        assertTrue(isViewStale(null, "2026-12-17T09", "2026-12-18T09"))
        assertFalse(isViewStale(HOURLY, "2026-12-17T09", "2026-12-17T09"))
        assertTrue(isViewStale(HOURLY, "2026-12-17T09", "2026-12-17T10"))
        assertTrue(isViewStale(HOURLY, "2026-12-17T09", "2026-12-18T09"))
        assertTrue(isViewStale(DAILY, null, "2026-12-17T09"))
        assertEquals("2026-12-17", refreshPeriod(DAILY, "2026-12-17T09"))
        assertEquals("2026-12-17T09", refreshPeriod(HOURLY, "2026-12-17T09"))
    }

    private companion object {
        /** The habit tracker a workspace's agent made, as its page sent it to the app. */
        val HABITS = """
    {
      "spec": "mobius-widget/1",
      "id": "habits",
      "title": "Habits",
      "description": "Tap a habit to tick it off for today; see your week and streaks.",
      "refresh": "daily",
      "theme": {
        "accent": "#2F9E44"
      },
      "layouts": {
        "small": {
          "type": "column",
          "padding": "sm",
          "gap": "xs",
          "children": [
            {
              "type": "row",
              "align": "center",
              "children": [
                {
                  "type": "text",
                  "text": "Habits",
                  "style": "label"
                },
                {
                  "type": "spacer",
                  "fill": true
                },
                {
                  "type": "text",
                  "text": "{{count}}",
                  "style": "label",
                  "color": "accent"
                }
              ]
            },
            {
              "type": "grid",
              "fill": true,
              "gap": "xs",
              "cells": "{{tiles}}",
              "cell": {
                "type": "button",
                "style": "cell",
                "label": "{{cell.tile}}",
                "color": "{{cell.bg}}",
                "textColor": "{{cell.fg}}",
                "shape": "rounded",
                "action": {
                  "name": "toggle",
                  "args": {
                    "id": "{{cell.id}}"
                  }
                }
              }
            }
          ]
        },
        "medium": {
          "type": "row",
          "padding": "md",
          "gap": "md",
          "children": [
            {
              "type": "column",
              "fill": true,
              "justify": "center",
              "gap": "xs",
              "children": [
                {
                  "type": "text",
                  "text": "{{count}}",
                  "style": "display",
                  "color": "accent"
                },
                {
                  "type": "text",
                  "text": "{{headline}}",
                  "style": "caption",
                  "color": "muted",
                  "maxLines": 1
                },
                {
                  "type": "progress",
                  "value": "{{progress}}",
                  "kind": "linear",
                  "color": "accent"
                }
              ]
            },
            {
              "type": "grid",
              "fill": true,
              "gap": "xs",
              "cells": "{{tiles}}",
              "cell": {
                "type": "button",
                "style": "cell",
                "label": "{{cell.tile}}",
                "color": "{{cell.bg}}",
                "textColor": "{{cell.fg}}",
                "shape": "rounded",
                "action": {
                  "name": "toggle",
                  "args": {
                    "id": "{{cell.id}}"
                  }
                }
              }
            }
          ]
        },
        "large": {
          "type": "column",
          "padding": "md",
          "gap": "sm",
          "children": [
            {
              "type": "row",
              "align": "center",
              "children": [
                {
                  "type": "text",
                  "text": "Habits",
                  "style": "title"
                },
                {
                  "type": "spacer",
                  "fill": true
                },
                {
                  "type": "text",
                  "text": "{{headline}}",
                  "style": "label",
                  "color": "accent"
                }
              ]
            },
            {
              "type": "progress",
              "value": "{{progress}}",
              "kind": "linear",
              "color": "accent"
            },
            {
              "type": "column",
              "fill": true,
              "gap": "sm",
              "each": "{{habits}}",
              "template": {
                "type": "row",
                "fill": true,
                "align": "center",
                "gap": "sm",
                "children": [
                  {
                    "type": "button",
                    "fill": true,
                    "style": "filled",
                    "label": "{{item.label}}",
                    "color": "{{item.bg}}",
                    "textColor": "{{item.fg}}",
                    "action": {
                      "name": "toggle",
                      "args": {
                        "id": "{{item.id}}"
                      }
                    }
                  },
                  {
                    "type": "column",
                    "align": "end",
                    "children": [
                      {
                        "type": "text",
                        "text": "{{item.week}}",
                        "style": "mono",
                        "color": "accent"
                      },
                      {
                        "type": "text",
                        "text": "{{item.streakText}}",
                        "style": "caption",
                        "color": "muted"
                      }
                    ]
                  }
                ]
              }
            }
          ]
        }
      },
      "script": "// Rename or swap habits here (up to 4). Ids are what history is stored under: keep an id when renaming.\nvar HABITS = [\n  { id: 'water', icon: '💧', name: 'Water' },\n  { id: 'move', icon: '🏃', name: 'Move' },\n  { id: 'read', icon: '📖', name: 'Read' },\n  { id: 'meditate', icon: '🧘', name: 'Meditate' }\n]\nvar DAY = 86400000\nvar KEEP = 400 // days of history per habit; day numbers keep 4 x 400 well inside the 16 KB state limit\n\nfunction dayNumber(iso) {\n  var p = iso.split('-')\n  return Math.floor(Date.UTC(+p[0], +p[1] - 1, +p[2]) / DAY)\n}\n\nfunction init() { return { done: {} } }\n\nfunction reduce(state, action, ctx) {\n  if (action.name !== 'toggle') return state\n  var id = action.args && action.args.id\n  if (!HABITS.some(function (h) { return h.id === id })) return state\n  var today = dayNumber(ctx.today)\n  var done = Object.assign({}, state.done)\n  var days = (done[id] || []).slice()\n  var at = days.indexOf(today)\n  if (at >= 0) days.splice(at, 1)\n  else days.push(today)\n  days.sort(function (a, b) { return a - b })\n  done[id] = days.slice(-KEEP)\n  return { done: done }\n}\n\nfunction streakOf(set, today) {\n  var n = 0\n  for (var d = set[today] ? today : today - 1; set[d]; d--) n++\n  return n\n}\n\nfunction view(state, ctx) {\n  var today = dayNumber(ctx.today)\n  var doneCount = 0\n  var habits = HABITS.map(function (h) {\n    var set = {}\n    ;(state.done[h.id] || []).forEach(function (d) { set[d] = true })\n    var isDone = !!set[today]\n    if (isDone) doneCount++\n    var week = ''\n    for (var i = 6; i >= 0; i--) week += set[today - i] ? '●' : '○'\n    var streak = streakOf(set, today)\n    return {\n      id: h.id,\n      label: h.icon + ' ' + h.name,\n      tile: h.icon + (isDone ? ' ✓' : ''),\n      bg: isDone ? 'accent' : 'surfaceVariant',\n      fg: isDone ? 'onAccent' : 'text',\n      week: week,\n      streak: streak ? '🔥' + streak : '',\n      streakText: streak ? '🔥 ' + streak + (streak === 1 ? ' day' : ' days') : 'not started'\n    }\n  })\n  var total = HABITS.length\n  return {\n    habits: habits,\n    tiles: [habits.slice(0, 2), habits.slice(2, 4)],\n    count: doneCount + '/' + total,\n    progress: doneCount / total,\n    headline: doneCount === total ? 'All done today 🎉' : doneCount + ' of ' + total + ' today',\n    allDone: doneCount === total\n  }\n}\n"
    }
        """.trimIndent()
    }
}
