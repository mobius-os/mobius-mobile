package you.mobius.app

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Bundle
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts.RequestPermission
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext
import androidx.core.content.ContextCompat

/** Asks for the microphone if needed, then calls back with whether the app may use it. */
internal typealias RequestMicrophone = (granted: (Boolean) -> Unit) -> Unit

internal fun hasMicrophonePermission(context: Context): Boolean =
    ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED

/** Shows Android's microphone prompt when the app doesn't have the permission yet. */
@Composable
internal fun rememberMicrophonePermission(): RequestMicrophone {
    val context = LocalContext.current
    // Requests waiting for the prompt; its answer settles them all.
    val waiting = remember { mutableListOf<(Boolean) -> Unit>() }
    val launcher = rememberLauncherForActivityResult(RequestPermission()) { granted ->
        val answered = waiting.toList()
        waiting.clear()
        answered.forEach { it(granted) }
    }
    return remember(context, launcher) {
        { granted ->
            if (hasMicrophonePermission(context)) {
                granted(true)
            } else {
                waiting += granted
                if (waiting.size == 1) launcher.launch(Manifest.permission.RECORD_AUDIO)
            }
        }
    }
}

/** The message channel between [dictationScript] and [Dictation]. */
internal const val DICTATION_CHANNEL = "mobiusDictation"

internal const val START_DICTATION = "start"
internal const val STOP_DICTATION = "stop"
internal const val ABORT_DICTATION = "abort"

/** How the page's `SpeechRecognition` asked to listen. */
internal class DictationOptions(val language: String?, val interimResults: Boolean, val maxAlternatives: Int)

/**
 * Speech recognition for the page, with Android's [SpeechRecognizer]. Android's WebView has the
 * Web Speech API's `SpeechRecognition` but no recognizer behind it, so it always fails with
 * `not-allowed`; [dictationScript] puts this one in its place. One recognition runs at a time:
 * starting another ends the previous one, as `aborted`. Use it on the main thread only.
 *
 * It listens only while the app is on screen ([resume] to [suspend]) and only for the page that
 * asked. A start while the app is off screen waits, without events, until the app is back: pages
 * such as a chat composer start again on every `end` while the user hasn't stopped dictating, so
 * answering with an error would only make them retry, and none of them would get the microphone.
 */
internal class Dictation(private val context: Context, private val requestMicrophone: RequestMicrophone) {
    private var current: Session? = null
    private var onScreen = false

    private class Session(val id: Int, val options: DictationOptions, val send: (String) -> Unit) {
        var recognizer: SpeechRecognizer? = null
    }

    /** Starts recognition [id] once the app is on screen and the microphone is allowed; [send] takes its events. */
    fun start(id: Int, options: DictationOptions, send: (String) -> Unit) {
        current?.let { end(it, "aborted") }
        val session = Session(id, options, send)
        current = session
        if (onScreen) admit(session)
    }

    /** Stops listening; what was heard so far still comes as a final result. */
    fun stop(id: Int) {
        val session = current?.takeIf { it.id == id } ?: return
        session.recognizer?.stopListening() ?: end(session, null)
    }

    /** Stops listening without a result. */
    fun abort(id: Int) {
        current?.takeIf { it.id == id }?.let { end(it, "aborted") }
    }

    /** The app is on screen: a start that waited for it begins. */
    fun resume() {
        onScreen = true
        // Only a start made while off screen can be waiting: leaving the screen ended all others.
        current?.let(::admit)
    }

    /** The app left the screen: stop listening, and let later starts wait for [resume]. */
    fun suspend() {
        onScreen = false
        current?.let { end(it, "aborted") }
    }

    /** The page is gone (it navigated, reloaded or its web view closed): stop without telling it. */
    fun retire() {
        val session = current ?: return
        current = null
        session.recognizer?.destroy()
        session.recognizer = null
    }

    private fun admit(session: Session) {
        requestMicrophone { granted ->
            when {
                // Aborted, replaced, gone with its page or with the app leaving the screen meanwhile.
                current !== session -> Unit

                !granted -> end(session, "not-allowed")

                else -> listen(session)
            }
        }
    }

    private fun listen(session: Session) {
        val options = session.options
        val recognizer = SpeechRecognizer.createSpeechRecognizer(context)
        session.recognizer = recognizer
        recognizer.setRecognitionListener(Listener(session, options))
        val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
            .putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            .putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, options.interimResults)
            .putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, options.maxAlternatives)
        options.language?.let { intent.putExtra(RecognizerIntent.EXTRA_LANGUAGE, it) }
        recognizer.startListening(intent)
    }

    private fun end(session: Session, error: String?) {
        if (current === session) current = null
        session.recognizer?.destroy()
        session.recognizer = null
        if (error != null) session.send(dictationEvent(session.id, "error", """"error":${jsString(error)}"""))
        session.send(dictationEvent(session.id, "end"))
    }

    private inner class Listener(private val session: Session, private val options: DictationOptions) :
        RecognitionListener {
        private val live get() = current === session

        private fun send(type: String, fields: String? = null) {
            if (live) session.send(dictationEvent(session.id, type, fields))
        }

        override fun onReadyForSpeech(params: Bundle?) = send("start")

        override fun onBeginningOfSpeech() = send("speechstart")

        override fun onEndOfSpeech() = send("speechend")

        override fun onPartialResults(partialResults: Bundle?) {
            if (options.interimResults) sendResult(partialResults, final = false)
        }

        override fun onResults(results: Bundle?) {
            if (!live) return
            sendResult(results, final = true)
            end(session, null)
        }

        override fun onError(error: Int) {
            if (live) end(session, dictationError(error))
        }

        private fun sendResult(bundle: Bundle?, final: Boolean) {
            val transcripts = bundle?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION).orEmpty()
            if (transcripts.isEmpty()) return
            val scores = bundle?.getFloatArray(SpeechRecognizer.CONFIDENCE_SCORES)
            val alternatives = transcripts.take(options.maxAlternatives).mapIndexed { i, transcript ->
                """{"transcript":${jsString(transcript)},"confidence":${jsNumber(confidence(scores, i))}}"""
            }
            send("result", """"final":$final,"alternatives":[${alternatives.joinToString(",")}]""")
        }

        override fun onRmsChanged(rmsdB: Float) = Unit

        override fun onBufferReceived(buffer: ByteArray?) = Unit

        override fun onEvent(eventType: Int, params: Bundle?) = Unit
    }
}

/**
 * The score Android gives alternative [index], or null when it gives none, as most recognizers do
 * for partial results. Android uses -1 for "no score", which isn't a confidence.
 */
internal fun confidence(scores: FloatArray?, index: Int): Double? =
    scores?.getOrNull(index)?.toDouble()?.takeIf { it in 0.0..1.0 }

/** A message for [dictationScript]: `{ id, type, ... }`. */
internal fun dictationEvent(id: Int, type: String, fields: String? = null): String =
    """{"id":$id,"type":${jsString(type)}${fields?.let { ",$it" }.orEmpty()}}"""

/** The Web Speech API error code for a [SpeechRecognizer] error. */
internal fun dictationError(error: Int): String = when (error) {
    SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS -> "not-allowed"

    SpeechRecognizer.ERROR_NO_MATCH, SpeechRecognizer.ERROR_SPEECH_TIMEOUT -> "no-speech"

    SpeechRecognizer.ERROR_AUDIO -> "audio-capture"

    SpeechRecognizer.ERROR_NETWORK, SpeechRecognizer.ERROR_NETWORK_TIMEOUT, SpeechRecognizer.ERROR_SERVER,
    SpeechRecognizer.ERROR_SERVER_DISCONNECTED,
    -> "network"

    SpeechRecognizer.ERROR_LANGUAGE_NOT_SUPPORTED, SpeechRecognizer.ERROR_LANGUAGE_UNAVAILABLE ->
        "language-not-supported"

    SpeechRecognizer.ERROR_CLIENT -> "aborted"

    else -> "service-not-allowed"
}

/**
 * Replaces the page's `SpeechRecognition` and `webkitSpeechRecognition`, which Android's WebView
 * has but can't use, with ones backed by [Dictation] when the device has a speech recognizer
 * ([available]), and removes them otherwise, so pages see there's no speech input. In pages from
 * [origin] only, at document start.
 *
 * The replacement supports what pages use of the Web Speech API: `lang`, `interimResults`,
 * `maxAlternatives`, `start()`, `stop()`, `abort()`, and the `start`, `speechstart`, `speechend`,
 * `result`, `error` and `end` events, as `on…` handlers or listeners. `continuous` is accepted, but
 * each recognition ends after one utterance; pages that keep listening start again on `end`. A
 * result's `confidence` is 1 when the recognizer gives no score.
 */
internal fun dictationScript(origin: String, available: Boolean): String =
    """
    (() => {
      if (location.origin !== ${jsString(origin)}) return;
      for (const name of ["SpeechRecognition", "webkitSpeechRecognition"]) delete window[name];
      const channel = window.$DICTATION_CHANNEL;
      if (!$available || !channel) return;
      const listeners = new Map();
      channel.onmessage = (event) => {
        const message = JSON.parse(event.data);
        listeners.get(message.id)?.(message);
      };
      let next = 0;
      const resultOf = (message) => {
        const alternatives = message.alternatives.map(({ transcript, confidence }) =>
          ({ transcript, confidence: confidence ?? 1 }));
        return Object.assign(alternatives, { isFinal: message.final, item(i) { return this[i] ?? null; } });
      };
      class SpeechRecognition extends EventTarget {
        lang = "";
        continuous = false;
        interimResults = false;
        maxAlternatives = 1;
        #id = 0;
        start() {
          if (this.#id) throw new DOMException("Recognition has already started.", "InvalidStateError");
          const id = this.#id = ++next;
          listeners.set(id, (message) => {
            if (message.type === "result") {
              const results = Object.assign([resultOf(message)], { item(i) { return this[i] ?? null; } });
              this.#fire("result", { resultIndex: 0, results });
              return;
            }
            if (message.type === "end") {
              listeners.delete(id);
              this.#id = 0;
            }
            this.#fire(message.type, message.type === "error" ? { error: message.error, message: "" } : {});
            if (message.type === "start") this.#fire("audiostart");
          });
          channel.postMessage(JSON.stringify({
            type: "$START_DICTATION", id, lang: String(this.lang || ""), interim: this.interimResults === true,
            alternatives: Math.max(1, Math.floor(Number(this.maxAlternatives)) || 1),
          }));
        }
        stop() {
          if (this.#id) channel.postMessage(JSON.stringify({ type: "$STOP_DICTATION", id: this.#id }));
        }
        abort() {
          if (this.#id) channel.postMessage(JSON.stringify({ type: "$ABORT_DICTATION", id: this.#id }));
        }
        #fire(type, fields = {}) {
          const event = Object.assign(new Event(type), fields);
          this["on" + type]?.call(this, event);
          this.dispatchEvent(event);
        }
      }
      for (const name of ["SpeechRecognition", "webkitSpeechRecognition"]) {
        Object.defineProperty(window, name, { value: SpeechRecognition, configurable: true, writable: true });
      }
    })();
    """.trimIndent()
