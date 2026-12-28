package net.jami.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.text.input.ImeAction
import jami_kmp.shared.generated.resources.Res
import jami_kmp.shared.generated.resources.action_cancel
import jami_kmp.shared.generated.resources.create_feed
import jami_kmp.shared.generated.resources.dialog_hint_description
import jami_kmp.shared.generated.resources.feed_creation_hint
import jami_kmp.shared.generated.resources.feed_name
import jami_kmp.shared.generated.resources.new_feed
import net.jami.ui.theme.JamiTheme
import org.jetbrains.compose.resources.stringResource

/**
 * Asks for a new feed's name, and optionally a description.
 *
 * A name is required, unlike a collaborative document, which falls back to "Untitled": a feed is
 * an announcement space others are invited to join, so an unnamed one tells an invitee nothing
 * about what they are joining. The reference refuses an empty name for the same reason.
 */
@Composable
internal fun NewFeedDialog(
    onCreate: (name: String, description: String) -> Unit,
    onDismiss: () -> Unit,
) {
    var name by remember { mutableStateOf("") }
    var description by remember { mutableStateOf("") }
    val canSubmit = name.isNotBlank()
    val submit = { if (canSubmit) onCreate(name.trim(), description.trim()) else Unit }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(Res.string.new_feed)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(JamiTheme.spacing.s)) {
                Text(
                    text = stringResource(Res.string.feed_creation_hint),
                    style = JamiTheme.typography.bodyMedium,
                    color = JamiTheme.colors.onSurfaceVariant,
                )
                OutlinedTextField(
                    value = name,
                    onValueChange = { name = it },
                    label = { Text(stringResource(Res.string.feed_name)) },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Next),
                )
                OutlinedTextField(
                    value = description,
                    onValueChange = { description = it },
                    label = { Text(stringResource(Res.string.dialog_hint_description)) },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                    keyboardActions = KeyboardActions(onDone = { submit() }),
                )
            }
        },
        confirmButton = {
            TextButton(onClick = submit, enabled = canSubmit) {
                Text(stringResource(Res.string.create_feed))
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text(stringResource(Res.string.action_cancel)) }
        },
    )
}
