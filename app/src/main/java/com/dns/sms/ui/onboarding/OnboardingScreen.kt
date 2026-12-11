package com.dns.sms.ui.onboarding

import android.content.ActivityNotFoundException
import android.content.Intent
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Inbox
import androidx.compose.material.icons.outlined.Lock
import androidx.compose.material.icons.outlined.NotificationsActive
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.core.net.toUri
import com.dns.sms.R
import kotlinx.coroutines.launch

/**
 * First run: a three-page introduction ([showIntro]), then the prominent disclosure (Requirement.md
 * section 8) before the first default-SMS request. "Not now" is allowed: the app opens without SMS
 * access and asks again on the next launch (the introduction is not repeated).
 */
@Composable
fun OnboardingScreen(showIntro: Boolean, onIntroDone: () -> Unit, onAccept: () -> Unit, onNotNow: () -> Unit) {
    com.dns.sms.ui.finance.TouchGuard()
    var intro by rememberSaveable { mutableStateOf(showIntro) }
    if (intro) {
        IntroPager(onDone = { intro = false; onIntroDone() })
        return
    }
    val appName = stringResource(R.string.app_name)
    Surface(color = MaterialTheme.colorScheme.background, modifier = Modifier.fillMaxSize()) {
        Column(
            Modifier.safeDrawingPadding().padding(24.dp).verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            Title(stringResource(R.string.disclosure_title))
            Body(stringResource(R.string.disclosure_body, appName))
            Spacer(Modifier.height(8.dp))
            Button(onClick = onAccept, Modifier.fillMaxWidth()) { Text(stringResource(R.string.accept)) }
            OutlinedButton(onClick = onNotNow, Modifier.fillMaxWidth()) { Text(stringResource(R.string.not_now)) }
        }
    }
}

private class IntroPage(val icon: ImageVector, val title: Int, val body: Int)

private val introPages = listOf(
    IntroPage(Icons.Outlined.Inbox, R.string.intro_sorted_title, R.string.intro_sorted_body),
    IntroPage(Icons.Outlined.NotificationsActive, R.string.intro_reminders_title, R.string.intro_reminders_body),
    IntroPage(Icons.Outlined.Lock, R.string.intro_private_title, R.string.intro_private_body),
)

/** What the app does, one idea per page; Back/Next, and "Get started" with the privacy policy on the last. */
@Composable
private fun IntroPager(onDone: () -> Unit) {
    val pager = rememberPagerState { introPages.size }
    val scope = rememberCoroutineScope()
    val ctx = LocalContext.current
    val last = pager.currentPage == introPages.lastIndex
    val policyUrl = stringResource(R.string.privacy_policy_url)
    Surface(color = MaterialTheme.colorScheme.background, modifier = Modifier.fillMaxSize()) {
        Column(Modifier.safeDrawingPadding()) {
            HorizontalPager(pager, Modifier.weight(1f)) { i ->
                val page = introPages[i]
                Column(
                    Modifier.fillMaxSize().padding(24.dp),
                    horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center,
                ) {
                    Text(
                        stringResource(page.title),
                        Modifier.semantics { heading() },
                        style = MaterialTheme.typography.headlineSmall,
                        color = MaterialTheme.colorScheme.primary,
                        textAlign = TextAlign.Center,
                    )
                    Spacer(Modifier.height(8.dp))
                    Text(
                        stringResource(page.body), style = MaterialTheme.typography.bodyLarge,
                        color = MaterialTheme.colorScheme.onSurfaceVariant, textAlign = TextAlign.Center,
                    )
                    Spacer(Modifier.height(48.dp))
                    Box(
                        Modifier.size(160.dp)
                            .background(MaterialTheme.colorScheme.primary.copy(alpha = 0.15f), CircleShape),
                        contentAlignment = Alignment.Center,
                    ) { Icon(page.icon, null, Modifier.size(72.dp), tint = MaterialTheme.colorScheme.primary) }
                }
            }
            Row(Modifier.fillMaxWidth().padding(vertical = 12.dp), horizontalArrangement = Arrangement.Center) {
                repeat(introPages.size) { i ->
                    Box(
                        Modifier.padding(4.dp).size(8.dp).background(
                            MaterialTheme.colorScheme.primary.copy(alpha = if (i == pager.currentPage) 1f else 0.25f),
                            CircleShape,
                        ),
                    )
                }
            }
            if (last) TextButton(
                onClick = {
                    try {
                        ctx.startActivity(Intent(Intent.ACTION_VIEW, policyUrl.toUri()))
                    } catch (_: ActivityNotFoundException) {
                    }
                },
                Modifier.align(Alignment.CenterHorizontally),
            ) { Text(stringResource(R.string.privacy_policy)) }
            Row(Modifier.fillMaxWidth().padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
                if (pager.currentPage > 0) OutlinedButton(onClick = { scope.launch { pager.animateScrollToPage(pager.currentPage - 1) } }) {
                    Text(stringResource(R.string.back))
                }
                Spacer(Modifier.weight(1f))
                Button(onClick = { if (last) onDone() else scope.launch { pager.animateScrollToPage(pager.currentPage + 1) } }) {
                    Text(stringResource(if (last) R.string.get_started else R.string.next))
                }
            }
        }
    }
}

@Composable
private fun Title(text: String) = Text(text, style = MaterialTheme.typography.headlineSmall, color = MaterialTheme.colorScheme.onBackground)

@Composable
private fun Body(text: String) = Text(text, style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
