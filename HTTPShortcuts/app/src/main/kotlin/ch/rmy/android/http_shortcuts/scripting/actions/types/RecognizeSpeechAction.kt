package ch.rmy.android.http_shortcuts.scripting.actions.types

import ch.rmy.android.framework.extensions.takeUnlessEmpty
import ch.rmy.android.http_shortcuts.activities.execute.ExternalRequests
import ch.rmy.android.http_shortcuts.scripting.ExecutionContext
import javax.inject.Inject

class RecognizeSpeechAction
@Inject
constructor(
    private val externalRequests: ExternalRequests,
) : Action<RecognizeSpeechAction.Params> {
    override suspend fun Params.execute(executionContext: ExecutionContext): String? =
        externalRequests.recognizeSpeech(
            language = language?.takeUnlessEmpty(),
            prompt = prompt?.takeUnlessEmpty(),
        )

    data class Params(
        val language: String?,
        val prompt: String?,
    )
}
