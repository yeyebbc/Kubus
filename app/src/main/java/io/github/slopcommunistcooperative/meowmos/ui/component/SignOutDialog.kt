package io.github.slopcommunistcooperative.meowmos.ui.component

import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import io.github.slopcommunistcooperative.meowmos.R
import io.github.slopcommunistcooperative.meowmos.ui.page.common.LocalUserState

/** Signing out deletes the account's local notes, so say how many were never uploaded. */
@Composable
internal fun SignOutDialog(accountKey: String, onConfirm: () -> Unit, onDismiss: () -> Unit) {
    val userState = LocalUserState.current
    val unsynced by produceState<Int?>(null, accountKey) { value = userState.unsyncedCount(accountKey) }
    val count = unsynced
    KubusAlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.sign_out)) },
        text = if (count != null && count > 0) {
            { Text(pluralStringResource(R.plurals.sign_out_unsynced, count, count)) }
        } else null,
        confirmButton = {
            TextButton(onClick = onConfirm, enabled = count != null) { Text(stringResource(R.string.sign_out)) }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.cancel)) } },
    )
}
