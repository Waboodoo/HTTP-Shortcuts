package ch.rmy.android.http_shortcuts.activities.editor

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import ch.rmy.android.http_shortcuts.R
import ch.rmy.android.http_shortcuts.components.ColorPickerDialog
import ch.rmy.android.http_shortcuts.components.DiscardWarningDialog
import ch.rmy.android.http_shortcuts.components.IconPickerDialog
import ch.rmy.android.http_shortcuts.components.MessageDialog
import ch.rmy.android.http_shortcuts.components.ShortcutIcon
import ch.rmy.android.http_shortcuts.icons.ShortcutIcon

@Composable
fun ShortcutEditorDialogs(
    dialogState: ShortcutEditorDialogState?,
    onDiscardConfirmed: () -> Unit,
    onIconSelected: (ShortcutIcon) -> Unit,
    onIconColorSelected: (Int) -> Unit,
    onMaterialDesignIconOptionSelected: () -> Unit,
    onCustomIconOptionSelected: () -> Unit,
    onFaviconOptionSelected: () -> Unit,
    onRecolorSelected: () -> Unit,
    onDismiss: () -> Unit,
) {
    when (dialogState) {
        is ShortcutEditorDialogState.DiscardWarning -> {
            DiscardWarningDialog(
                onConfirmed = onDiscardConfirmed,
                onDismissRequested = onDismiss,
            )
        }
        is ShortcutEditorDialogState.PickIcon -> {
            IconPickerDialog(
                currentIcon = dialogState.currentIcon,
                suggestionBase = dialogState.suggestionBase,
                title = stringResource(R.string.change_icon),
                onMaterialDesignIconOptionSelected = onMaterialDesignIconOptionSelected,
                onCustomIconOptionSelected = onCustomIconOptionSelected,
                onIconSelected = onIconSelected,
                onFaviconOptionSelected = onFaviconOptionSelected.takeIf { dialogState.includeFaviconOption },
                onRecolorSelected = onRecolorSelected.takeIf { dialogState.includeChangeColorOption },
                onDismissRequested = onDismiss,
            )
        }
        is ShortcutEditorDialogState.PickIconColor -> {
            IconColorPicker(
                currentIcon = dialogState.currentIcon,
                onColorSelected = onIconColorSelected,
                onDismissRequested = onDismiss,
            )
        }
        is ShortcutEditorDialogState.ResponseHandlingWarning -> {
            MessageDialog(
                message = stringResource(R.string.warning_make_aware_of_response_handling, stringResource(R.string.label_response_handling)),
                onDismissRequest = onDismiss,
            )
        }
        null -> Unit
    }
}

@Composable
private fun IconColorPicker(
    currentIcon: ShortcutIcon,
    onColorSelected: (Int) -> Unit,
    onDismissRequested: () -> Unit,
) {
    ColorPickerDialog(
        initialColor = remember(currentIcon) { currentIcon.tint },
        extraContent = { color ->
            Box(
                modifier = Modifier.fillMaxWidth(),
                contentAlignment = Alignment.Center,
            ) {
                ShortcutIcon(
                    when (currentIcon) {
                        is ShortcutIcon.BuiltInIcon -> currentIcon.withTint(color)
                        is ShortcutIcon.CustomIcon -> currentIcon.withTint(color)
                        else -> currentIcon
                    },
                )
            }
        },
        onColorSelected = { color ->
            onColorSelected(color)
        },
        onDismissRequested = onDismissRequested,
    )
}
