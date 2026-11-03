package you.mobius.app

import android.os.Bundle
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import kotlin.test.assertEquals
import kotlin.test.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowSpeechRecognizer

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class DictationTest {
    private val sent = mutableListOf<String>()
    private var answerMicrophone: ((Boolean) -> Unit)? = null
    private val dictation = Dictation(RuntimeEnvironment.getApplication()) { answerMicrophone = it }
    private val options = DictationOptions(language = "de-DE", interimResults = true, maxAlternatives = 1)

    private fun startAllowed(id: Int = 1) {
        dictation.start(id, options, sent::add)
        answerMicrophone!!(true)
    }

    private val recognizer get() = shadowOf(ShadowSpeechRecognizer.getLatestSpeechRecognizer())

    private fun results(vararg transcripts: String, scores: FloatArray? = null) = Bundle().apply {
        putStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION, arrayListOf(*transcripts))
        scores?.let { putFloatArray(SpeechRecognizer.CONFIDENCE_SCORES, it) }
    }

    @Test
    fun `listens in the page's language with partial results`() {
        startAllowed()
        val intent = recognizer.lastRecognizerIntent
        assertEquals("de-DE", intent.getStringExtra(RecognizerIntent.EXTRA_LANGUAGE))
        assertEquals(true, intent.getBooleanExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, false))
    }

    @Test
    fun `sends what was heard, then the final result, then the end`() {
        startAllowed()
        recognizer.triggerOnReadyForSpeech(Bundle())
        recognizer.triggerOnPartialResults(results("hel"))
        recognizer.triggerOnResults(results("hello", scores = floatArrayOf(0.8f)))
        assertEquals(
            listOf(
                """{"id":1,"type":"start"}""",
                """{"id":1,"type":"result","final":false,"alternatives":[{"transcript":"hel","confidence":null}]}""",
                """{"id":1,"type":"result","final":true,"alternatives":[{"transcript":"hello","confidence":0.800000011920929}]}""",
                """{"id":1,"type":"end"}""",
            ),
            sent,
        )
    }

    @Test
    fun `a refused microphone ends the recognition as not-allowed`() {
        dictation.start(1, options, sent::add)
        answerMicrophone!!(false)
        assertEquals(listOf("""{"id":1,"type":"error","error":"not-allowed"}""", """{"id":1,"type":"end"}"""), sent)
    }

    @Test
    fun `recognizer errors become Web Speech errors`() {
        startAllowed()
        recognizer.triggerOnError(SpeechRecognizer.ERROR_NO_MATCH)
        assertEquals("""{"id":1,"type":"error","error":"no-speech"}""", sent.first())
    }

    @Test
    fun `a second start aborts the first, which then sends nothing more`() {
        startAllowed(id = 1)
        val first = recognizer
        startAllowed(id = 2)
        first.triggerOnResults(results("late"))
        assertEquals(
            listOf("""{"id":1,"type":"error","error":"aborted"}""", """{"id":1,"type":"end"}"""),
            sent,
        )
    }

    @Test
    fun `an abort while the permission prompt is open never starts listening`() {
        dictation.start(1, options, sent::add)
        dictation.abort(1)
        answerMicrophone!!(true)
        assertNull(ShadowSpeechRecognizer.getLatestSpeechRecognizer())
        assertEquals(listOf("""{"id":1,"type":"error","error":"aborted"}""", """{"id":1,"type":"end"}"""), sent)
    }

    @Test
    fun `a missing or negative score is no confidence`() {
        assertNull(confidence(null, 0))
        assertNull(confidence(floatArrayOf(-1f), 0))
        assertEquals(0.5, confidence(floatArrayOf(0.5f), 0))
    }
}
