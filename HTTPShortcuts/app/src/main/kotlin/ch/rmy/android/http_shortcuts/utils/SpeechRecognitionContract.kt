package ch.rmy.android.http_shortcuts.utils

import android.app.Activity.RESULT_OK
import android.content.Context
import android.content.Intent
import android.speech.RecognizerIntent
import androidx.activity.result.contract.ActivityResultContract

/**
 * Asks the device's speech recognition service to transcribe a single utterance.
 *
 * The recognition itself is done by whichever app provides [RecognizerIntent.ACTION_RECOGNIZE_SPEECH],
 * so HTTP Shortcuts does not need the microphone permission itself. If no such app is installed,
 * launching the intent throws an ActivityNotFoundException.
 */
object SpeechRecognitionContract : ActivityResultContract<SpeechRecognitionContract.Input, String?>() {

    data class Input(
        val language: String?,
        val prompt: String?,
    )

    override fun createIntent(context: Context, input: Input): Intent =
        Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
            .putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            .putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 1)
            .apply {
                input.language?.let {
                    putExtra(RecognizerIntent.EXTRA_LANGUAGE, it)
                }
                input.prompt?.let {
                    putExtra(RecognizerIntent.EXTRA_PROMPT, it)
                }
            }

    override fun parseResult(resultCode: Int, intent: Intent?): String? =
        intent
            ?.takeIf { resultCode == RESULT_OK }
            ?.getStringArrayListExtra(RecognizerIntent.EXTRA_RESULTS)
            ?.firstOrNull()
}
