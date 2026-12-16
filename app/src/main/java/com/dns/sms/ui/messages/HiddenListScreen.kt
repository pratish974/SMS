package com.dns.sms.ui.messages

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.dns.sms.R

enum class HiddenList { ARCHIVED, BLOCKED, SPAM }

/**
 * Archived conversations (tap to open, Unarchive), blocked senders (Unblock), or possible spam
 * (Not spam). Spam conversations also stay in their folder: this list only gathers them.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun HiddenListScreen(
    which: HiddenList,
    onBack: () -> Unit,
    onOpenThread: (Long) -> Unit,
    vm: ConversationListViewModel = hiltViewModel(),
) {
    val folderState by vm.state.collectAsStateWithLifecycle()
    val title = stringResource(
        when (which) {
            HiddenList.ARCHIVED -> R.string.archived; HiddenList.BLOCKED -> R.string.blocked; HiddenList.SPAM -> R.string.spam
        },
    )
    Scaffold(
        containerColor = MaterialTheme.colorScheme.background,
        topBar = {
            TopAppBar(
                title = { Text(title) },
                colors = TopAppBarDefaults.topAppBarColors(containerColor = MaterialTheme.colorScheme.surface),
                navigationIcon = { IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, stringResource(R.string.back)) } },
            )
        },
    ) { padding ->
        val state = folderState
        if (state == null) {
            Box(Modifier.fillMaxSize().padding(padding), contentAlignment = Alignment.Center) { CircularProgressIndicator() }
            return@Scaffold
        }
        val threads = when (which) {
            HiddenList.ARCHIVED -> state.archived; HiddenList.BLOCKED -> state.blocked; HiddenList.SPAM -> state.spam
        }
        if (threads.isEmpty()) {
            CenteredText(
                stringResource(
                    when (which) {
                        HiddenList.ARCHIVED -> R.string.archived_empty; HiddenList.BLOCKED -> R.string.blocked_empty; HiddenList.SPAM -> R.string.spam_empty
                    },
                ),
                Modifier.padding(padding),
            )
            return@Scaffold
        }
        LazyColumn(Modifier.fillMaxSize().padding(padding)) {
            items(threads, key = { it.id }) { t ->
                ThreadRow(
                    t, selected = false, pinned = false,
                    onClick = { onOpenThread(t.id) }, onLongClick = null,
                    trailing = {
                        TextButton(onClick = {
                            when (which) {
                                HiddenList.ARCHIVED -> vm.archive(listOf(t.id), false)
                                HiddenList.BLOCKED -> vm.unblock(t)
                                HiddenList.SPAM -> vm.notSpam(t)
                            }
                        }) {
                            Text(
                                stringResource(
                                    when (which) {
                                        HiddenList.ARCHIVED -> R.string.unarchive; HiddenList.BLOCKED -> R.string.unblock; HiddenList.SPAM -> R.string.not_spam
                                    },
                                ),
                            )
                        }
                    },
                )
                HorizontalDivider(Modifier.padding(start = 76.dp), color = MaterialTheme.colorScheme.outlineVariant)
            }
        }
    }
}
