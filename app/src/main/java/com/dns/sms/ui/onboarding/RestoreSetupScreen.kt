package com.dns.sms.ui.onboarding

import android.content.Intent
import android.text.format.Formatter
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.outlined.AccountCircle
import androidx.compose.material.icons.outlined.CloudDownload
import androidx.compose.material.icons.outlined.CloudOff
import androidx.compose.material.icons.outlined.CloudSync
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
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
import com.dns.sms.backup.DriveClient
import com.dns.sms.settings.AppSettings
import com.dns.sms.ui.Format
import com.dns.sms.work.RestoreWorker
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import java.time.Instant
import javax.inject.Inject

/** Where the first-run "Restore from Google Drive" step is. */
sealed interface RestoreStep {
    /** Ask for a Google account (or skip). */
    data object Choose : RestoreStep
    /** Signing in or looking for a backup. */
    data object Checking : RestoreStep
    data class Found(val sizeBytes: Long, val modifiedAt: Long?) : RestoreStep
    data object NotFound : RestoreStep
    data object Failed : RestoreStep
}

@HiltViewModel
class RestoreSetupViewModel @Inject constructor(
    @param:ApplicationContext private val ctx: android.content.Context,
    private val settings: AppSettings,
    private val drive: DriveClient,
) : ViewModel() {
    private val state = MutableStateFlow<RestoreStep>(RestoreStep.Choose)
    val step = state.asStateFlow()

    /** Google's consent sheet, when this account hasn't allowed Drive access yet. */
    val consent = MutableStateFlow<android.app.PendingIntent?>(null)

    /** Android's Google account chooser (no GET_ACCOUNTS permission needed). */
    fun accountChooserIntent(): Intent = android.accounts.AccountManager.newChooseAccountIntent(
        null, null, arrayOf(DriveClient.GOOGLE_ACCOUNT_TYPE), null, null, null, null,
    )

    fun onAccountChosen(data: Intent?) {
        val name = data?.getStringExtra(android.accounts.AccountManager.KEY_ACCOUNT_NAME) ?: return
        // The same account is then used for backups (Settings > Backup & restore).
        settings.driveAccount.value = name
        authorize()
    }

    private fun authorize() = viewModelScope.launch {
        state.value = RestoreStep.Checking
        val auth = runCatching { drive.authorize() }.getOrElse { state.value = RestoreStep.Failed; return@launch }
        when (auth) {
            is DriveClient.Auth.NeedsConsent -> consent.value = auth.intent
            is DriveClient.Auth.Token -> lookForBackup()
        }
    }

    fun onConsentResult(data: Intent?) = viewModelScope.launch {
        consent.value = null
        val auth = runCatching { drive.fromConsentResult(data) }.getOrNull()
        if (auth is DriveClient.Auth.Token) lookForBackup() else state.value = RestoreStep.Choose
    }

    private suspend fun lookForBackup() {
        state.value = RestoreStep.Checking
        val file = runCatching { drive.find() }.getOrElse { state.value = RestoreStep.Failed; return }
        state.value = if (file == null) RestoreStep.NotFound
        else RestoreStep.Found(file.size, file.modifiedTime?.let { runCatching { Instant.parse(it).toEpochMilli() }.getOrNull() })
    }

    /** Runs in the background (WorkManager); new messages then appear as the inbox is organized. */
    fun restore() = RestoreWorker.start(ctx)

    fun retry() { state.value = RestoreStep.Choose }
}

/**
 * First run, right after becoming the default SMS app and before the inbox is organized: pick the
 * Google account used for backups and, if that account has a backup on Drive, restore it.
 * Everything here can be skipped; backups can be set up later in Settings.
 */
@Composable
fun RestoreSetupScreen(onDone: () -> Unit, vm: RestoreSetupViewModel = hiltViewModel()) {
    // Tapjacking: Restore starts at once, so ignore taps through another app's overlay (as on the disclosure).
    com.dns.sms.ui.finance.TouchGuard()
    val ctx = LocalContext.current
    val step by vm.step.collectAsStateWithLifecycle()
    val consent by vm.consent.collectAsStateWithLifecycle()
    val accountLauncher = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { vm.onAccountChosen(it.data) }
    val consentLauncher = rememberLauncherForActivityResult(ActivityResultContracts.StartIntentSenderForResult()) { vm.onConsentResult(it.data) }
    LaunchedEffect(consent) { consent?.let { consentLauncher.launch(IntentSenderRequest.Builder(it.intentSender).build()) } }

    Surface(color = MaterialTheme.colorScheme.background, modifier = Modifier.fillMaxSize()) {
        Column(Modifier.safeDrawingPadding().padding(24.dp), horizontalAlignment = Alignment.CenterHorizontally) {
            Spacer(Modifier.weight(1f))
            when (val s = step) {
                RestoreStep.Choose -> {
                    Step(Icons.Outlined.AccountCircle, R.string.select_account, stringResource(R.string.restore_setup_body))
                    // Android only shows a third-party app the Google accounts the user picks, so the row
                    // opens the system list of the phone's Google accounts.
                    Surface(
                        onClick = { accountLauncher.launch(vm.accountChooserIntent()) },
                        shape = MaterialTheme.shapes.large,
                        color = MaterialTheme.colorScheme.surfaceVariant,
                        modifier = Modifier.fillMaxWidth().padding(top = 32.dp),
                    ) {
                        Row(Modifier.padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
                            Icon(Icons.Outlined.AccountCircle, null, Modifier.size(40.dp), tint = MaterialTheme.colorScheme.primary)
                            Column(Modifier.weight(1f).padding(horizontal = 16.dp)) {
                                Text(stringResource(R.string.google_account), style = MaterialTheme.typography.titleMedium)
                                Text(
                                    stringResource(R.string.google_account_hint), style = MaterialTheme.typography.bodyMedium,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                            Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                }
                RestoreStep.Checking -> {
                    Step(Icons.Outlined.CloudSync, R.string.restore_setup_checking, null)
                    LinearProgressIndicator(Modifier.fillMaxWidth().padding(top = 24.dp))
                }
                is RestoreStep.Found -> Step(
                    Icons.Outlined.CloudDownload, R.string.restore_setup_found,
                    stringResource(
                        R.string.restore_setup_found_body,
                        s.modifiedAt?.let { Format.pattern(it, "d MMM yyyy, h:mm a") } ?: "—",
                        Formatter.formatShortFileSize(ctx, s.sizeBytes),
                    ),
                )
                RestoreStep.NotFound -> Step(Icons.Outlined.CloudOff, R.string.restore_setup_none, stringResource(R.string.restore_setup_none_body))
                RestoreStep.Failed -> Step(Icons.Outlined.CloudOff, R.string.restore_setup_failed, stringResource(R.string.restore_setup_failed_body))
            }
            Spacer(Modifier.weight(1f))
            when (step) {
                RestoreStep.Choose -> TextButton(onDone) { Text(stringResource(R.string.skip)) }
                RestoreStep.Checking -> TextButton(onDone) { Text(stringResource(R.string.skip)) }
                is RestoreStep.Found -> {
                    Button({ vm.restore(); onDone() }, Modifier.fillMaxWidth()) { Text(stringResource(R.string.restore_setup_restore)) }
                    TextButton(onDone, Modifier.padding(top = 8.dp)) { Text(stringResource(R.string.skip)) }
                }
                RestoreStep.NotFound -> Button(onDone, Modifier.fillMaxWidth()) { Text(stringResource(R.string.next)) }
                RestoreStep.Failed -> {
                    Button(vm::retry, Modifier.fillMaxWidth()) { Text(stringResource(R.string.try_again)) }
                    TextButton(onDone, Modifier.padding(top = 8.dp)) { Text(stringResource(R.string.skip)) }
                }
            }
        }
    }
}

@Composable
private fun Step(icon: ImageVector, title: Int, body: String?) {
    Box(
        Modifier.size(96.dp).background(MaterialTheme.colorScheme.primary.copy(alpha = 0.15f), CircleShape),
        contentAlignment = Alignment.Center,
    ) { Icon(icon, null, Modifier.size(48.dp), tint = MaterialTheme.colorScheme.primary) }
    Text(
        stringResource(title), Modifier.padding(top = 24.dp).semantics { heading() },
        style = MaterialTheme.typography.headlineSmall, color = MaterialTheme.colorScheme.primary, textAlign = TextAlign.Center,
    )
    if (body != null) Text(
        body, Modifier.padding(top = 12.dp), style = MaterialTheme.typography.bodyLarge,
        color = MaterialTheme.colorScheme.onSurfaceVariant, textAlign = TextAlign.Center,
    )
}
