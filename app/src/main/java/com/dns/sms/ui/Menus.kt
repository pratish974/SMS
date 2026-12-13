package com.dns.sms.ui

import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.unit.dp
import androidx.compose.foundation.layout.ColumnScope

/** Overflow (⋮) menus: a little wider than Material's default and every item has a leading icon. */
@Composable
fun AppMenu(expanded: Boolean, onDismiss: () -> Unit, content: @Composable ColumnScope.() -> Unit) {
    DropdownMenu(expanded = expanded, onDismissRequest = onDismiss, modifier = Modifier.widthIn(min = MENU_MIN_WIDTH), content = content)
}

@Composable
fun AppMenuItem(text: String, icon: ImageVector, onClick: () -> Unit, enabled: Boolean = true) {
    DropdownMenuItem(
        text = { Text(text) },
        // Decorative: the text already names the action.
        leadingIcon = { Icon(icon, contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant) },
        onClick = onClick,
        enabled = enabled,
        // More room on the left than Material's 12dp, so the icons and text sit further right and the
        // menu doesn't look empty on its right side.
        contentPadding = PaddingValues(start = 24.dp, end = 20.dp),
    )
}

private val MENU_MIN_WIDTH = 216.dp
