package com.dns.sms.ui.onboarding

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import com.dns.sms.R
import com.dns.sms.classify.Category
import com.dns.sms.classify.Folders
import com.dns.sms.parse.SmsScanner
import com.dns.sms.ui.Folder
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.launch
import javax.inject.Inject
import kotlin.time.Duration.Companion.seconds

@HiltViewModel
class OrganizingViewModel @Inject constructor(folders: Folders, private val scanner: SmsScanner) : ViewModel() {
    /** Conversations per folder so far; they fill in as the inbox is read. */
    val counts: StateFlow<Map<Category, Int>> = folders.observe()
        .map { st -> Category.entries.associateWith { st.byCategory[it].orEmpty().size } }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyMap())
    val progress: StateFlow<Int?> = scanner.firstScanProgress

    /** True once the first scan has finished (reminders, finance and search are ready). */
    val done = MutableStateFlow(false)

    init {
        viewModelScope.launch {
            while (!scanner.hasCompletedOnce()) delay(1.seconds)
            done.value = true
        }
    }
}

/**
 * First run, right after becoming the default SMS app: shows the folders filling up while the first
 * scan builds reminders, finance and search, then continues on its own. The scan runs in the
 * background either way, so "Continue" never loses anything.
 */
@Composable
fun OrganizingScreen(onDone: () -> Unit, vm: OrganizingViewModel = hiltViewModel()) {
    val counts by vm.counts.collectAsStateWithLifecycle()
    val progress by vm.progress.collectAsStateWithLifecycle()
    val done by vm.done.collectAsStateWithLifecycle()
    LaunchedEffect(done) { if (done) onDone() }
    Surface(color = MaterialTheme.colorScheme.background, modifier = Modifier.fillMaxSize()) {
        Column(
            Modifier.safeDrawingPadding().padding(24.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Spacer(Modifier.height(48.dp))
            Text(
                stringResource(R.string.organizing_title),
                Modifier.semantics { heading() },
                style = MaterialTheme.typography.headlineSmall,
                color = MaterialTheme.colorScheme.primary,
                textAlign = TextAlign.Center,
            )
            Spacer(Modifier.height(8.dp))
            Text(
                stringResource(R.string.organizing_body), style = MaterialTheme.typography.bodyLarge,
                color = MaterialTheme.colorScheme.onSurfaceVariant, textAlign = TextAlign.Center,
            )
            Spacer(Modifier.weight(1f))
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceEvenly) {
                Folder.entries.filter { it.category != null }.forEach { f ->
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        Box(
                            Modifier.size(72.dp)
                                .background(MaterialTheme.colorScheme.primary.copy(alpha = 0.15f), CircleShape),
                            contentAlignment = Alignment.Center,
                        ) { Icon(f.icon, null, Modifier.size(32.dp), tint = MaterialTheme.colorScheme.primary) }
                        Text(
                            "${counts[f.category] ?: 0}",
                            Modifier.padding(top = 8.dp),
                            style = MaterialTheme.typography.titleLarge
                        )
                        Text(
                            f.label,
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            }
            Spacer(Modifier.weight(1f))
            val p = progress
            if (p != null) LinearProgressIndicator(progress = { p / 100f }, modifier = Modifier.fillMaxWidth())
            else LinearProgressIndicator(Modifier.fillMaxWidth())
            Text(
                stringResource(R.string.organizing_progress, p ?: 0), Modifier.padding(top = 8.dp),
                style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            TextButton(
                onClick = onDone,
                Modifier.padding(top = 16.dp)
            ) { Text(stringResource(R.string.continue_in_background)) }
        }
    }
}
