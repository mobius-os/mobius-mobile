package you.mobius.app.widgets

import com.dokar.quickjs.QuickJs
import com.dokar.quickjs.QuickJsException
import com.dokar.quickjs.QuickJsInterruptedException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import you.mobius.app.resources.Res

/**
 * [WidgetEngine] on QuickJS (quickjs-kt). Every call gets a fresh QuickJS runtime with no host
 * bindings at all, so a widget's script sees only ECMAScript built-ins: it loads runtime.js, makes
 * one call with the arguments written into the script as JSON literals, and is closed.
 *
 * Memory is bounded at the runtime's LIMITS.callMemoryBytes and one step's time at its
 * LIMITS.callMillis, like the chat preview (the server's test run allows a fifth of that, so a
 * widget that passes there has room here). Loading runtime.js is timed on its own.
 */
internal class QuickJsWidgetEngine(
    private val dispatcher: CoroutineDispatcher = Dispatchers.Default,
    private val runtimeSource: suspend () -> String = ::bundledRuntime,
) : WidgetEngine {
    override suspend fun check(specJson: String): List<WidgetProblem> {
        val spec = canonicalJson(specJson)
            ?: return listOf(WidgetProblem("spec", kind = WidgetProblem.Kind.EngineFailed))
        return try {
            parseCheckOutput(call("JSON.stringify(MobiusWidgetRuntime.check($spec))"))
        } catch (error: CancellationException) {
            throw error
        } catch (_: QuickJsInterruptedException) {
            listOf(WidgetProblem("spec", kind = WidgetProblem.Kind.TimedOut))
        } catch (_: QuickJsException) {
            listOf(WidgetProblem("spec", kind = WidgetProblem.Kind.EngineFailed))
        }
    }

    override suspend fun step(specJson: String, stateJson: String?, actionJson: String?, ctx: StepContext): StepOutput {
        val spec = canonicalJson(specJson)
        val state = canonicalJson(stateJson) ?: "null"
        val action = canonicalJson(actionJson) ?: "null"
        if (spec == null) {
            return StepOutput.failed(stateJson, WidgetProblem("spec", kind = WidgetProblem.Kind.EngineFailed))
        }
        return try {
            val out = call("JSON.stringify(MobiusWidgetRuntime.step($spec, $state, $action, ${ctx.toJson()}))")
            parseStepOutput(out, stateJson)
        } catch (error: CancellationException) {
            throw error
        } catch (_: QuickJsInterruptedException) {
            StepOutput.failed(stateJson, WidgetProblem("script", kind = WidgetProblem.Kind.TimedOut))
        } catch (_: QuickJsException) {
            // Out of memory or stack, or the runtime itself failed.
            StepOutput.failed(stateJson, WidgetProblem("script", kind = WidgetProblem.Kind.EngineFailed))
        }
    }

    private suspend fun call(expression: String): String {
        val runtime = runtimeSource()
        return withContext(dispatcher) {
            val js = QuickJs.create(dispatcher)
            try {
                js.memoryLimit = WidgetLimits.CALL_MEMORY_BYTES
                js.evaluationTimeoutMillis = LOAD_MILLIS
                js.evaluate<Any?>(runtime, filename = "runtime.js")
                js.evaluationTimeoutMillis = STEP_MILLIS
                js.evaluate<String>(expression, filename = "step.js")
            } finally {
                js.close()
            }
        }
    }

    companion object {
        /** Time for one runtime call; see the class comment. */
        const val STEP_MILLIS = WidgetLimits.CALL_MILLIS

        /** Time for parsing and running runtime.js itself, which only defines functions. */
        const val LOAD_MILLIS = 2_000L
    }
}

private val runtimeLock = Mutex()
private var runtimeCache: String? = null

/** The runtime.js the app ships (a copy of the platform's), read once. */
private suspend fun bundledRuntime(): String = runtimeLock.withLock {
    runtimeCache ?: Res.readBytes(WIDGET_RUNTIME_FILE).decodeToString().also { runtimeCache = it }
}
