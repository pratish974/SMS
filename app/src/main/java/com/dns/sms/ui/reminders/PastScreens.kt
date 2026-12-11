package com.dns.sms.ui.reminders

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.ShoppingBasket
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.dns.sms.R
import com.dns.sms.ui.messages.CenteredText
import com.dns.sms.ui.theme.Cards

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun SubScreen(
    title: String,
    onBack: () -> Unit,
    actions: @Composable RowScope.() -> Unit = {},
    content: @Composable (Modifier) -> Unit,
) {
    Scaffold(
        containerColor = MaterialTheme.colorScheme.background,
        topBar = {
            TopAppBar(
                title = { Text(title) },
                colors = TopAppBarDefaults.topAppBarColors(containerColor = MaterialTheme.colorScheme.surface),
                navigationIcon = { IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, stringResource(R.string.back)) } },
                actions = actions,
            )
        },
    ) { padding -> content(Modifier.padding(padding)) }
}

@Composable
fun PastRemindersScreen(onBack: () -> Unit, vm: RemindersViewModel = hiltViewModel()) {
    val past by vm.past.collectAsStateWithLifecycle()
    SubScreen(stringResource(R.string.past_reminders), onBack) { m ->
        if (past.isEmpty()) CenteredText(stringResource(R.string.no_past_reminders), m)
        else LazyColumn(m.fillMaxSize().padding(12.dp), verticalArrangement = CardSpacing) {
            items(past, key = { it.id }) { r -> ReminderCard(r, onClick = null, onDismiss = { vm.delete(r) }, dismissLabel = R.string.delete) }
        }
    }
}

@Composable
fun PastOrdersScreen(onBack: () -> Unit, onOpenOrder: (String) -> Unit, vm: RemindersViewModel = hiltViewModel()) {
    val orders by vm.allOrders.collectAsStateWithLifecycle()
    SubScreen(stringResource(R.string.past_orders), onBack) { m ->
        Column(m.fillMaxSize()) {
            OrdersBanner()
            if (orders.isEmpty()) CenteredText(stringResource(R.string.no_orders))
            else LazyColumn(Modifier.fillMaxSize().padding(horizontal = 8.dp), verticalArrangement = CardSpacing) {
                items(orders, key = { it.key }) { o -> OrderCard(o) { onOpenOrder(o.key) } }
            }
        }
    }
}

@Composable
fun OrderDetailScreen(onBack: () -> Unit, vm: OrderViewModel = hiltViewModel()) {
    val order by vm.order.collectAsStateWithLifecycle()
    val events by vm.events.collectAsStateWithLifecycle()
    var confirmUrl by remember { mutableStateOf<String?>(null) }
    SubScreen(stringResource(R.string.order_details), onBack) { m ->
        Column(m.fillMaxSize()) {
            OrdersBanner()
            order?.let { o ->
                Column(Modifier.fillMaxWidth().background(Cards).padding(12.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(Icons.Filled.ShoppingBasket, null, tint = Basket)
                        Text(o.merchant, Modifier.padding(start = 10.dp), style = MaterialTheme.typography.titleMedium)
                    }
                    Text(o.title, Modifier.padding(top = 10.dp), style = MaterialTheme.typography.titleMedium)
                    Text(statusLabel(o.status), color = MaterialTheme.colorScheme.onSurfaceVariant)
                    safeUrl(o.url)?.let { url -> Row(Modifier.padding(top = 8.dp)) { TrackChip { confirmUrl = url } } }
                }
            }
            Text(
                stringResource(R.string.delivery_details), Modifier.padding(12.dp),
                style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Column(Modifier.padding(horizontal = 8.dp).background(Cards, RoundedCornerShape(6.dp))) {
                events.forEachIndexed { i, e ->
                    Row(Modifier.fillMaxWidth().padding(12.dp)) {
                        Text(fmt(e.at, "EEE, dd MMM"), Modifier.weight(0.4f), color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.labelMedium)
                        Text(statusLabel(e.status), Modifier.weight(0.6f))
                    }
                    if (i < events.lastIndex) HorizontalDivider(color = MaterialTheme.colorScheme.background)
                }
            }
        }
    }
    confirmUrl?.let { OpenLinkDialog(it) { confirmUrl = null } }
}
