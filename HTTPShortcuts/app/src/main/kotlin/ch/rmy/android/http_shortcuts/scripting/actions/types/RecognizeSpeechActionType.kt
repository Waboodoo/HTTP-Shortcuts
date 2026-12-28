package ch.rmy.android.http_shortcuts.scripting.actions.types

import ch.rmy.android.http_shortcuts.scripting.ActionAlias
import ch.rmy.android.http_shortcuts.scripting.actions.ActionRunnable
import ch.rmy.android.scripting.JsFunctionArgs
import javax.inject.Inject

class RecognizeSpeechActionType
@Inject
constructor(
    private val recognizeSpeechAction: RecognizeSpeechAction,
) : ActionType {
    override val type = TYPE

    override fun getActionRunnable(args: JsFunctionArgs) =
        ActionRunnable(
            action = recognizeSpeechAction,
            params = RecognizeSpeechAction.Params(
                language = args.getString(0),
                prompt = args.getString(1),
            ),
        )

    override fun getAlias() = ActionAlias(
        functionName = FUNCTION_NAME,
        parameters = 2,
    )

    companion object {
        private const val TYPE = "recognize_speech"
        private const val FUNCTION_NAME = "recognizeSpeech"
    }
}
