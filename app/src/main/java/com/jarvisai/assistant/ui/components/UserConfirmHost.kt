package com.jarvisai.assistant.ui.components

import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Check
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.DialogProperties
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.jarvisai.assistant.data.security.UserConfirm

/**
 * Shows the pending confirmation prompts from [UserConfirm] one at a time on screen.
 */
@Composable
fun UserConfirmHost() {
    val owner = LocalLifecycleOwner.current
    DisposableEffect(owner) {
        var shown = false
        fun set(on: Boolean) {
            if (on != shown) {
                shown = on
                UserConfirm.hostShown(on)
            }
        }
        val obs = LifecycleEventObserver { _, _ ->
            set(owner.lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED))
        }
        owner.lifecycle.addObserver(obs)
        set(owner.lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED))
        onDispose {
            owner.lifecycle.removeObserver(obs)
            set(false)
        }
    }
    val list by UserConfirm.requests.collectAsState()
    val r = list.firstOrNull() ?: return
    AlertDialog(
        onDismissRequest = { UserConfirm.answer(r, false) },
        properties = DialogProperties(dismissOnClickOutside = false),
        title = {
            FilterObscuredTouches()
            Text(r.title)
        },
        text = { Text(r.message, modifier = Modifier.verticalScroll(rememberScrollState())) },
        confirmButton = {
            TextButton(onClick = { UserConfirm.answer(r, true) }) {
                Icon(Icons.Outlined.Check, null, tint = MaterialTheme.colorScheme.error, modifier = Modifier.size(16.dp))
                Spacer(Modifier.width(4.dp))
                Text(r.confirmLabel, color = MaterialTheme.colorScheme.error)
            }
        },
        dismissButton = {
            TextButton(onClick = { UserConfirm.answer(r, false) }) {
                Icon(Icons.Outlined.Close, null, modifier = Modifier.size(16.dp))
                Spacer(Modifier.width(4.dp))
                Text("Don't allow")
            }
        }
    )
}
