package dev.drishti.remote.ui.input

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.unit.dp
import dev.drishti.core.input.RemoteKey
import dev.drishti.core.protocol.ControlMessage

private data class KeyButton(val label: String, val key: RemoteKey)

private val STICKY_MODIFIERS = listOf(
    KeyButton("Ctrl", RemoteKey.LeftCtrl),
    KeyButton("Alt", RemoteKey.LeftAlt),
    KeyButton("Shift", RemoteKey.LeftShift),
    KeyButton("Win", RemoteKey.LWin),
)

private val NAVIGATION_KEYS = listOf(
    KeyButton("Esc", RemoteKey.Escape),
    KeyButton("Tab", RemoteKey.Tab),
    KeyButton("Enter", RemoteKey.Enter),
    KeyButton("Backspace", RemoteKey.Backspace),
    KeyButton("Delete", RemoteKey.Delete),
    KeyButton("Insert", RemoteKey.Insert),
    KeyButton("Home", RemoteKey.Home),
    KeyButton("End", RemoteKey.End),
    KeyButton("PgUp", RemoteKey.PageUp),
    KeyButton("PgDn", RemoteKey.PageDown),
    KeyButton("Left", RemoteKey.Left),
    KeyButton("Up", RemoteKey.Up),
    KeyButton("Down", RemoteKey.Down),
    KeyButton("Right", RemoteKey.Right),
)

private val FUNCTION_KEYS = (1..12).map { number ->
    KeyButton("F$number", RemoteKey.valueOf("F$number"))
}

/**
 * On-screen keyboard panel: an IME-backed text field (commit text travels as `text` controls),
 * sticky modifier chips and compact rows of navigation and function keys.
 */
@Composable
fun KeyboardPanel(
    stickyModifiers: Set<RemoteKey>,
    onToggleSticky: (RemoteKey) -> Unit,
    onKeyTap: (RemoteKey) -> Unit,
    onSendMessages: (List<ControlMessage>) -> Unit,
    onTextFieldFocusChanged: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
) {
    val focusRequester = remember { FocusRequester() }
    var draft by remember { mutableStateOf("") }

    LaunchedEffect(Unit) {
        focusRequester.requestFocus()
    }
    DisposableEffect(Unit) {
        onDispose { onTextFieldFocusChanged(false) }
    }

    Surface(
        modifier = modifier
            .fillMaxWidth()
            .heightIn(max = 300.dp),
        shape = RoundedCornerShape(16.dp),
        color = MaterialTheme.colorScheme.surface,
        contentColor = MaterialTheme.colorScheme.onSurface,
        tonalElevation = 6.dp,
    ) {
        Column(
            modifier = Modifier
                .verticalScroll(rememberScrollState())
                .padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            OutlinedTextField(
                value = draft,
                onValueChange = { updated ->
                    if (updated != draft) {
                        onSendMessages(KeyboardInput.deltaMessages(draft, updated))
                        draft = updated
                    }
                },
                modifier = Modifier
                    .fillMaxWidth()
                    .focusRequester(focusRequester)
                    .onFocusChanged { state -> onTextFieldFocusChanged(state.isFocused) },
                placeholder = { Text("Type text to send") },
                maxLines = 3,
                textStyle = MaterialTheme.typography.bodyMedium,
            )

            Text(
                text = "Modifiers stay pressed until you turn them off",
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Row(
                modifier = Modifier.horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                STICKY_MODIFIERS.forEach { item ->
                    FilterChip(
                        selected = item.key in stickyModifiers,
                        onClick = { onToggleSticky(item.key) },
                        label = { Text(item.label) },
                    )
                }
            }

            KeyRow(keys = NAVIGATION_KEYS, onKeyTap = onKeyTap)
            KeyRow(keys = FUNCTION_KEYS, onKeyTap = onKeyTap)
        }
    }
}

@Composable
private fun KeyRow(
    keys: List<KeyButton>,
    onKeyTap: (RemoteKey) -> Unit,
) {
    Row(
        modifier = Modifier.horizontalScroll(rememberScrollState()),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        keys.forEach { item ->
            FilterChip(
                selected = false,
                onClick = { onKeyTap(item.key) },
                label = { Text(item.label) },
            )
        }
    }
}
