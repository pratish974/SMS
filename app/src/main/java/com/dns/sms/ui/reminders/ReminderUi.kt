package com.dns.sms.ui.reminders

import android.content.ActivityNotFoundException
import android.content.Intent
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.automirrored.filled.ReceiptLong
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.net.toUri
import com.dns.sms.R
import com.dns.sms.data.Reminder
import com.dns.sms.data.ShopOrder
import com.dns.sms.security.UrlRisk
import com.dns.sms.ui.SuspiciousAmber
import com.dns.sms.ui.finance.TouchGuard
import com.dns.sms.ui.textRes
import com.dns.sms.ui.theme.Cards
import com.dns.sms.ui.titleRes

val Basket = Color(0xFFFFA000)
val BannerPurple = Color(0xFF5E35B1)

fun kindIcon(kind: String): ImageVector = when (kind) {
    "BILL" -> Icons.AutoMirrored.Filled.ReceiptLong
    "MOVIE" -> Icons.Filled.Movie
    "BUS" -> Icons.Filled.DirectionsBus
    "FLIGHT" -> Icons.Filled.Flight
    "TRAIN" -> Icons.Filled.Train
    "HOTEL" -> Icons.Filled.Hotel
    else -> Icons.Filled.Event
}

fun fmt(millis: Long, pattern: String): String = com.dns.sms.ui.Format.pattern(millis, pattern)

@Composable
fun statusLabel(status: String): String = stringResource(
    when (status) {
        "DISPATCHED" -> R.string.status_dispatched
        "OUT_FOR_DELIVERY" -> R.string.status_out_for_delivery
        "ARRIVING" -> R.string.status_arriving
        "DELIVERED" -> R.string.status_delivered_order
        "CANCELLED" -> R.string.status_cancelled
        else -> R.string.status_placed
    },
)

@Composable
fun ReminderCard(
    r: Reminder,
    onClick: (() -> Unit)?,
    onDismiss: (() -> Unit)?,
    dismissLabel: Int = R.string.dismiss,
    now: Long? = null
) {
    if (r.kind == "HOTEL") return HotelCard(r, onClick, onDismiss, dismissLabel)
    if (r.ref != null) return TravelCard(r, onClick, onDismiss, dismissLabel)
    val overdue = now != null && com.dns.sms.reminders.ReminderTiming.isOverdue(r, now)
    if (r.kind == "BILL" && (r.amount != null || r.account != null || r.url != null)) return BillCard(
        r,
        onClick,
        onDismiss,
        dismissLabel,
        overdue
    )
    Row(
        Modifier.fillMaxWidth().background(Cards, RoundedCornerShape(6.dp))
            .let { if (onClick != null) it.clickable(onClick = onClick) else it }
            .heightIn(min = 64.dp).padding(start = 12.dp, top = 8.dp, bottom = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(kindIcon(r.kind), contentDescription = null, tint = Basket)
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(r.title, fontWeight = FontWeight.SemiBold, maxLines = 2, overflow = TextOverflow.Ellipsis)
            Text(
                listOfNotNull(fmt(r.dueAt, "EEE, d MMM yyyy · h:mm a"), r.detail).joinToString(" · "),
                style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            // Movies: screen and seats, like a train's coach and berth.
            if (r.kind == "MOVIE" && (r.vehicleNo != null || r.seat != null)) Text(
                listOfNotNull(
                    r.vehicleNo,
                    r.seat?.let { stringResource(R.string.reminder_seat, it) }).joinToString(" · "),
                style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium,
            )
            if (overdue) Text(
                stringResource(R.string.due_date_passed), style = MaterialTheme.typography.labelLarge,
                fontWeight = FontWeight.SemiBold, color = MaterialTheme.colorScheme.error,
            )
            if (r.status == Reminder.STATUS_PAID) Text(
                stringResource(R.string.bill_paid), style = MaterialTheme.typography.labelLarge,
                fontWeight = FontWeight.SemiBold, color = androidx.compose.ui.res.colorResource(R.color.notif_credit),
            )
        }
        // An unpaid bill past its due date: the user marks it done (it then moves to Past reminders).
        if (overdue && onDismiss != null) TextButton(onClick = onDismiss) { Text(stringResource(R.string.mark_done).uppercase()) }
        else if (onDismiss != null) IconButton(onClick = onDismiss) {
            Icon(
                Icons.Filled.Close,
                stringResource(dismissLabel)
            )
        }
    }
}

/**
 * A train trip like the reference: route, train number, date and time (when the SMS gave one),
 * PNR and seat, with Share and a menu for dismiss/delete.
 */
@Composable
private fun TravelCard(r: Reminder, onClick: (() -> Unit)?, onDismiss: (() -> Unit)?, dismissLabel: Int) {
    val ctx = LocalContext.current
    val route = if (r.fromCode != null && r.toCode != null) "${r.fromCode} → ${r.toCode}" else r.title
    val isFlight = r.kind == "FLIGHT"
    val trainText = r.vehicleNo?.let { if (isFlight) it else stringResource(R.string.train_number, it) }
    val pnrLabel = stringResource(R.string.pnr)
    val seatLabel = stringResource(R.string.status_seats)
    val shareTitle = stringResource(R.string.share)
    var menu by remember { mutableStateOf(false) }
    var railHelp by remember { mutableStateOf(false) }
    var railEnquiry by remember { mutableStateOf(false) }
    var askSms by remember { mutableStateOf<com.dns.sms.parse.RailSms.Sms?>(null) }
    var coachServices by remember { mutableStateOf(false) }
    if (coachServices && r.ref != null) CoachServicesDialog(onDismiss = { coachServices = false }) { svc ->
        coachServices = false
        askSms = com.dns.sms.parse.RailSms.coachService(
            r.ref,
            svc,
            java.time.LocalTime.now(java.time.ZoneId.of("Asia/Kolkata"))
        )
    }
    if (railHelp && r.ref != null) RailHelpDialog(
        r.ref,
        r.vehicleNo,
        r.seat,
        onMore = { railHelp = false; railEnquiry = true },
        onCoach = { coachServices = true },
        onSms = { askSms = it }) { railHelp = false }
    if (railEnquiry) RailEnquiryDialog(r.vehicleNo, r.dueAt, onSms = { askSms = it }) { railEnquiry = false }
    askSms?.let { sms ->
        SmsChargeConfirm(
            sms,
            onConfirm = { askSms = null; composeSms(ctx, sms) },
            onDismiss = { askSms = null })
    }
    Column(Modifier.fillMaxWidth().background(Cards, RoundedCornerShape(6.dp))) {
        Row(
            Modifier.fillMaxWidth().let { if (onClick != null) it.clickable(onClick = onClick) else it }
                .padding(start = 12.dp, top = 12.dp, bottom = 12.dp, end = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(kindIcon(r.kind), contentDescription = null, Modifier.align(Alignment.Top), tint = Basket)
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Row {
                    Column(Modifier.weight(1f)) {
                        Text(route, fontWeight = FontWeight.SemiBold, style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        // Flight number, or train number and name; then the boarding station if the SMS names one.
                        r.vehicleNo?.let {
                            Text(
                                listOfNotNull(it, r.vehicleName).joinToString(" "),
                                style = MaterialTheme.typography.bodyLarge,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                        r.boarding?.let {
                            Text(
                                stringResource(R.string.boarding_at, it),
                                style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        if (r.status == Reminder.STATUS_CHART_PREPARED) Text(
                            stringResource(R.string.chart_prepared).uppercase(),
                            style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.SemiBold,
                            color = androidx.compose.ui.res.colorResource(R.color.notif_credit),
                        )
                    }
                    Column(horizontalAlignment = Alignment.End) {
                        Text(fmt(r.dueAt, "EEE, dd MMM"), fontWeight = FontWeight.SemiBold, style = MaterialTheme.typography.titleMedium)
                        if (r.timeKnown) Text(
                            fmt(r.dueAt, "HH:mm") + (r.arriveAt?.let { " – " + fmt(it, "HH:mm") } ?: ""),
                            style = MaterialTheme.typography.bodyLarge,
                        )
                    }
                }
                Spacer(Modifier.height(10.dp))
                Row {
                    // Tap the PNR to copy it.
                    LabelValue(
                        pnrLabel, r.ref.orEmpty(), Modifier.weight(1f), Alignment.Start,
                        onClick = r.ref?.let { ref -> { copyRef(ctx, pnrLabel, ref) } },
                    )
                    r.seat?.let { seat ->
                        val waiting = r.kind == "TRAIN" && com.dns.sms.parse.RailSms.notConfirmed(seat)
                        val confirmed = r.kind == "TRAIN" && !waiting
                        LabelValue(
                            seatLabel, seat, Modifier, Alignment.End, bold = waiting || confirmed,
                            valueColor = when {
                                waiting -> SeatWaiting; confirmed -> SeatConfirmed; else -> Color.Unspecified
                            },
                        )
                    }
                    if (r.seat == null) r.passenger?.let {
                        LabelValue(
                            stringResource(R.string.passenger),
                            it,
                            Modifier,
                            Alignment.End
                        )
                    }
                }
            }
            Icon(
                Icons.AutoMirrored.Filled.KeyboardArrowRight, null, Modifier.padding(start = 4.dp),
                tint = if (onClick != null) MaterialTheme.colorScheme.onSurfaceVariant else Color.Transparent,
            )
        }
        HorizontalDivider(color = MaterialTheme.colorScheme.background)
        Row(Modifier.fillMaxWidth().padding(horizontal = 4.dp), horizontalArrangement = Arrangement.End, verticalAlignment = Alignment.CenterVertically) {
            val share = {
                val text = listOfNotNull(
                    route, trainText,
                    fmt(r.dueAt, if (r.timeKnown) "EEE, dd MMM yyyy, HH:mm" else "EEE, dd MMM yyyy"),
                    "$pnrLabel ${r.ref}", r.seat?.let { "$seatLabel $it" },
                ).joinToString("\n")
                val send = Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, text)
                try { ctx.startActivity(Intent.createChooser(send, shareTitle)) } catch (_: ActivityNotFoundException) { }
            }
            // Trains (like the reference): STATUS while not confirmed; on the travel day TRAIN STATUS and
            // COACH SERVICES. Share and the rest are in the menu, so the row never overflows.
            val railPnr = r.ref?.takeIf { r.kind == "TRAIN" && com.dns.sms.parse.RailSms.validPnr(it) }
            if (railPnr == null) TextButton(onClick = share) { Text(shareTitle.uppercase()) }
            if (railPnr != null && com.dns.sms.reminders.ReminderTiming.waitlisted(r)) TextButton(onClick = {
                askSms = com.dns.sms.parse.RailSms.pnrStatus(railPnr)
            }) { Text(stringResource(R.string.status_button).uppercase()) }
            val trainForSpot =
                r.vehicleNo?.trim()?.takeIf { r.kind == "TRAIN" && com.dns.sms.parse.RailSms.validTrain(it) }
            val travelDay = railPnr != null && com.dns.sms.parse.RailSms.isTravelDay(
                r.dueAt,
                r.arriveAt,
                System.currentTimeMillis()
            )
            if (travelDay && trainForSpot != null) TextButton(onClick = {
                askSms = com.dns.sms.parse.RailSms.spot(trainForSpot)
            }) { Text(stringResource(R.string.train_status_button).uppercase()) }
            if (travelDay) TextButton(onClick = {
                coachServices = true
            }) { Text(stringResource(R.string.coach_services).uppercase()) }
            if (onDismiss != null || railPnr != null) Box {
                IconButton(onClick = { menu = true }) { Icon(Icons.Filled.MoreVert, stringResource(R.string.more_options), tint = MaterialTheme.colorScheme.primary) }
                DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                    if (railPnr != null) {
                        DropdownMenuItem(text = { Text(shareTitle) }, onClick = { menu = false; share() })
                        DropdownMenuItem(
                            text = { Text(stringResource(R.string.coach_services)) },
                            onClick = { menu = false; coachServices = true })
                        DropdownMenuItem(text = { Text(stringResource(R.string.check_pnr_status)) }, onClick = {
                            menu = false; askSms = com.dns.sms.parse.RailSms.pnrStatus(railPnr)
                        })
                        DropdownMenuItem(
                            text = { Text(stringResource(R.string.rail_help)) },
                            onClick = { menu = false; railHelp = true })
                    }
                    if (onDismiss != null) DropdownMenuItem(
                        text = { Text(stringResource(dismissLabel)) },
                        onClick = { menu = false; onDismiss() })
                }
            }
        }
    }
}

/**
 * A bill like the reference: biller and due date, amount and account, a Pay button when the SMS has a
 * payment link (confirmed before opening), and "Due date passed" in red with Done once it's overdue.
 */
@Composable
private fun BillCard(
    r: Reminder,
    onClick: (() -> Unit)?,
    onDismiss: (() -> Unit)?,
    dismissLabel: Int,
    overdue: Boolean
) {
    var confirmUrl by remember { mutableStateOf<String?>(null) }
    val biller = r.title.substringBefore(" bill due").substringBefore(" · ")
    Column(Modifier.fillMaxWidth().background(Cards, RoundedCornerShape(6.dp))) {
        Row(
            Modifier.fillMaxWidth().let { if (onClick != null) it.clickable(onClick = onClick) else it }
                .padding(start = 12.dp, top = 12.dp, bottom = 8.dp, end = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(kindIcon(r.kind), contentDescription = null, tint = Basket)
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Text(
                    stringResource(R.string.bill_label).uppercase(),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Text(
                    biller,
                    fontWeight = FontWeight.SemiBold,
                    style = MaterialTheme.typography.titleMedium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
            Column(horizontalAlignment = Alignment.End) {
                Text(
                    stringResource(R.string.due_on),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Text(
                    fmt(r.dueAt, "dd MMM yyyy"), fontWeight = FontWeight.SemiBold,
                    color = if (overdue) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface,
                )
            }
        }
        Row(Modifier.fillMaxWidth().padding(start = 48.dp, end = 12.dp, bottom = 8.dp)) {
            r.amount?.let { LabelValue(stringResource(R.string.pay_amount), it, Modifier.weight(1f), Alignment.Start) }
                ?: Spacer(Modifier.weight(1f))
            r.account?.let { LabelValue(stringResource(R.string.account_id), it, Modifier, Alignment.End) }
        }
        if (overdue) Text(
            stringResource(R.string.due_date_passed),
            Modifier.padding(start = 48.dp, bottom = 4.dp),
            style = MaterialTheme.typography.labelLarge,
            fontWeight = FontWeight.SemiBold,
            color = MaterialTheme.colorScheme.error,
        )
        if (r.status == Reminder.STATUS_PAID) Text(
            stringResource(R.string.bill_paid), Modifier.padding(start = 48.dp, bottom = 4.dp),
            style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.SemiBold,
            color = androidx.compose.ui.res.colorResource(R.color.notif_credit),
        )
        HorizontalDivider(color = MaterialTheme.colorScheme.background)
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 4.dp),
            horizontalArrangement = Arrangement.End,
            verticalAlignment = Alignment.CenterVertically
        ) {
            safeUrl(r.url)?.takeIf { r.status != Reminder.STATUS_PAID }?.let { url ->
                TextButton(onClick = { confirmUrl = url }) { Text(stringResource(R.string.pay).uppercase()) }
            }
            if (onDismiss != null) TextButton(onClick = onDismiss) {
                Text(stringResource(if (overdue) R.string.mark_done else dismissLabel).uppercase())
            }
        }
    }
    confirmUrl?.let { url -> OpenLinkDialog(url) { confirmUrl = null } }
}

/**
 * On-coach services (reference design): "What service do you want to request for?" with one choice,
 * then Request. Goes to Coach Mitra 58888 during 06:00-22:00 IST, otherwise a 139 complaint.
 */
@Composable
private fun CoachServicesDialog(onDismiss: () -> Unit, onRequest: (com.dns.sms.parse.RailSms.CoachService) -> Unit) {
    var choice by remember { mutableStateOf<com.dns.sms.parse.RailSms.CoachService?>(null) }
    val options = listOf(
        com.dns.sms.parse.RailSms.CoachService.CLEANING to R.string.rail_cleaning,
        com.dns.sms.parse.RailSms.CoachService.LIGHT_AC to R.string.rail_ac,
        com.dns.sms.parse.RailSms.CoachService.LINEN to R.string.rail_linen,
        com.dns.sms.parse.RailSms.CoachService.PEST_CONTROL to R.string.rail_pest,
        com.dns.sms.parse.RailSms.CoachService.WATER to R.string.rail_water,
        com.dns.sms.parse.RailSms.CoachService.REPAIR to R.string.rail_repair,
    )
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.coach_services_title)) },
        text = {
            Column(Modifier.selectableGroup()) {
                Text(
                    stringResource(R.string.coach_services_question),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Spacer(Modifier.height(8.dp))
                options.forEach { (svc, label) ->
                    Row(
                        Modifier.fillMaxWidth().heightIn(min = 52.dp)
                            .selectable(
                                selected = choice == svc,
                                onClick = { choice = svc },
                                role = androidx.compose.ui.semantics.Role.RadioButton
                            )
                            .padding(horizontal = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(stringResource(label), Modifier.weight(1f), style = MaterialTheme.typography.bodyLarge)
                        RadioButton(selected = choice == svc, onClick = null)
                    }
                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                }
            }
        },
        confirmButton = {
            TextButton(onClick = { choice?.let(onRequest) }, enabled = choice != null) {
                Text(
                    stringResource(R.string.request).uppercase()
                )
            }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.cancel)) } },
    )
}

/** Before any railway SMS: who it goes to, the exact text, and that normal SMS charges apply. */
@Composable
private fun SmsChargeConfirm(sms: com.dns.sms.parse.RailSms.Sms, onConfirm: () -> Unit, onDismiss: () -> Unit) =
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.rail_sms_confirm_title, sms.to)) },
        text = {
            Column {
                Text(sms.body, fontWeight = FontWeight.SemiBold)
                Text(
                    stringResource(R.string.rail_sms_charges),
                    Modifier.padding(top = 8.dp),
                    style = MaterialTheme.typography.bodyMedium
                )
            }
        },
        confirmButton = { TextButton(onClick = onConfirm) { Text(stringResource(R.string.rail_write_sms)) } },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.cancel)) } },
    )

/** Opens this app's compose screen with the number and text filled in; the user decides to send. */
private fun composeSms(ctx: android.content.Context, sms: com.dns.sms.parse.RailSms.Sms) {
    val i = Intent(
        ctx,
        com.dns.sms.InternalLinkActivity::class.java
    ).setAction(com.dns.sms.InternalLinkActivity.ACTION_COMPOSE)
        .putExtra(com.dns.sms.InternalLinkActivity.EXTRA_TO, sms.to)
        .putExtra(com.dns.sms.InternalLinkActivity.EXTRA_BODY, sms.body)
    try {
        ctx.startActivity(i)
    } catch (_: ActivityNotFoundException) {
    }
    sms.fallback?.let {
        android.widget.Toast.makeText(
            ctx,
            ctx.getString(R.string.rail_fallback, it),
            android.widget.Toast.LENGTH_LONG
        ).show()
    }
}

/**
 * Train help by SMS (Indian Railways 139 / Coach Mitra): live location, schedule, meal, coach services,
 * seat taken, other complaints. Each choice opens a filled-in SMS; nothing is sent until the user taps Send.
 */
@Composable
private fun RailHelpDialog(
    pnr: String, trainNo: String?, seat: String?, onMore: () -> Unit, onCoach: () -> Unit,
    onSms: (com.dns.sms.parse.RailSms.Sms) -> Unit, onDismiss: () -> Unit,
) {
    val ctx = LocalContext.current
    val train = trainNo?.trim()?.takeIf { com.dns.sms.parse.RailSms.validTrain(it) }
    val coachSeat = com.dns.sms.parse.RailSms.coachSeat(seat)
    fun go(sms: com.dns.sms.parse.RailSms.Sms) {
        onDismiss(); onSms(sms)
    }

    val R_ = com.dns.sms.parse.RailSms
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.rail_help)) },
        text = {
            Column(Modifier.verticalScroll(androidx.compose.foundation.rememberScrollState())) {
                Text(
                    stringResource(R.string.rail_help_note),
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                @Composable
                fun action(label: Int, run: () -> Unit) =
                    TextButton(onClick = run, Modifier.fillMaxWidth()) {
                        Text(
                            stringResource(label),
                            Modifier.fillMaxWidth()
                        )
                    }

                @Composable
                fun option(label: Int, sms: () -> com.dns.sms.parse.RailSms.Sms) = action(label) { go(sms()) }
                if (train != null) {
                    option(R.string.rail_spot) { R_.spot(train) }
                    option(R.string.rail_schedule) { R_.schedule(train) }
                }
                option(R.string.rail_meal) { R_.meal(pnr) }
                action(R.string.coach_services) { onDismiss(); onCoach() }
                if (coachSeat != null) option(R.string.rail_seat_taken) { R_.seatOccupied(pnr, coachSeat) }
                option(R.string.rail_other) { R_.complaint(pnr, "") }
                action(R.string.rail_more) { onMore() }
                action(R.string.rail_madad_call) {
                    onDismiss()
                    try {
                        ctx.startActivity(Intent(Intent.ACTION_DIAL, "tel:${R_.ENQUIRY}".toUri()))
                    } catch (_: ActivityNotFoundException) {
                    }
                }
                action(R.string.rail_madad_web) {
                    onDismiss()
                    try {
                        ctx.startActivity(Intent(Intent.ACTION_VIEW, R_.RAIL_MADAD_URL.toUri()))
                    } catch (_: ActivityNotFoundException) {
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.cancel)) } },
    )
}

/**
 * Seat availability, fare, arrival/departure, train lookup and freight tracking by SMS to 139: the user
 * fills the fields (train number and date come from the ticket), and Send stays off until every
 * required field is valid. Opens a filled-in SMS; the user sends it.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun RailEnquiryDialog(
    trainNo: String?,
    dueAt: Long,
    onSms: (com.dns.sms.parse.RailSms.Sms) -> Unit,
    onDismiss: () -> Unit
) {
    val R_ = com.dns.sms.parse.RailSms
    var type by remember { mutableStateOf(com.dns.sms.parse.RailSms.Enquiry.SEAT_AVAILABILITY) }
    var input by remember {
        mutableStateOf(
            com.dns.sms.parse.RailSms.EnquiryInput(
                trainNo = trainNo?.trim()?.takeIf { R_.validTrain(it) }.orEmpty(),
                date = R_.ddMMyy(
                    java.time.Instant.ofEpochMilli(dueAt).atZone(java.time.ZoneId.systemDefault()).toLocalDate()
                ),
            ),
        )
    }
    val sms = R_.enquiry(type, input)
    val missing = R_.missing(type, input)
    val labels = mapOf(
        com.dns.sms.parse.RailSms.Enquiry.SEAT_AVAILABILITY to R.string.rail_q_seat,
        com.dns.sms.parse.RailSms.Enquiry.FARE to R.string.rail_q_fare,
        com.dns.sms.parse.RailSms.Enquiry.ARRIVAL_DEPARTURE to R.string.rail_q_ad,
        com.dns.sms.parse.RailSms.Enquiry.TRAIN_LOOKUP to R.string.rail_q_lookup,
        com.dns.sms.parse.RailSms.Enquiry.FREIGHT to R.string.rail_q_fnr,
    )

    @Composable
    fun field(label: Int, value: String, digits: Boolean = true, onChange: (String) -> Unit) = OutlinedTextField(
        value,
        onChange,
        Modifier.fillMaxWidth().padding(top = 6.dp),
        label = { Text(stringResource(label)) },
        singleLine = true,
        keyboardOptions = androidx.compose.foundation.text.KeyboardOptions(
            keyboardType = if (digits) androidx.compose.ui.text.input.KeyboardType.Number else androidx.compose.ui.text.input.KeyboardType.Text,
        ),
    )

    @Composable
    fun chips(options: List<String>, selected: String, onPick: (String) -> Unit) =
        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            options.forEach { o ->
                FilterChip(
                    selected = o == selected.uppercase(),
                    onClick = { onPick(o) },
                    label = { Text(o) })
            }
        }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.rail_more)) },
        text = {
            Column(Modifier.verticalScroll(androidx.compose.foundation.rememberScrollState())) {
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    labels.forEach { (t, l) ->
                        FilterChip(
                            selected = t == type,
                            onClick = { type = t },
                            label = { Text(stringResource(l)) })
                    }
                }
                when (type) {
                    com.dns.sms.parse.RailSms.Enquiry.SEAT_AVAILABILITY, com.dns.sms.parse.RailSms.Enquiry.FARE -> {
                        field(R.string.rail_f_train, input.trainNo) { input = input.copy(trainNo = it.take(5)) }
                        field(R.string.rail_f_date, input.date) { input = input.copy(date = it.take(6)) }
                        field(R.string.rail_f_from, input.fromStd) { input = input.copy(fromStd = it.take(5)) }
                        field(R.string.rail_f_to, input.toStd) { input = input.copy(toStd = it.take(5)) }
                        Text(
                            stringResource(R.string.rail_f_class),
                            Modifier.padding(top = 8.dp),
                            style = MaterialTheme.typography.labelMedium
                        )
                        chips(R_.CLASSES, input.travelClass) { input = input.copy(travelClass = it) }
                        Text(
                            stringResource(R.string.rail_f_quota),
                            Modifier.padding(top = 4.dp),
                            style = MaterialTheme.typography.labelMedium
                        )
                        chips(R_.QUOTAS, input.quota) { input = input.copy(quota = it) }
                    }

                    com.dns.sms.parse.RailSms.Enquiry.ARRIVAL_DEPARTURE -> {
                        field(R.string.rail_f_train, input.trainNo) { input = input.copy(trainNo = it.take(5)) }
                        field(R.string.rail_f_station, input.stationStd) { input = input.copy(stationStd = it.take(5)) }
                    }

                    com.dns.sms.parse.RailSms.Enquiry.TRAIN_LOOKUP ->
                        field(R.string.rail_f_query, input.query, digits = false) {
                            input = input.copy(query = it.take(40))
                        }

                    com.dns.sms.parse.RailSms.Enquiry.FREIGHT ->
                        field(R.string.rail_f_fnr, input.fnr) { input = input.copy(fnr = it.take(11)) }
                }
                Text(
                    sms?.let { "${it.to}: ${it.body}" } ?: stringResource(
                        R.string.rail_missing,
                        missing.joinToString(", ")
                    ),
                    Modifier.padding(top = 10.dp), style = MaterialTheme.typography.labelMedium,
                    color = if (sms != null) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        },
        confirmButton = {
            TextButton(onClick = { sms?.let { onDismiss(); onSms(it) } }, enabled = sms != null) {
                Text(
                    stringResource(R.string.rail_write_sms)
                )
            }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.cancel)) } },
    )
}

/** A hotel stay: name and city/brand, check-in and check-out dates (and nights), booking id. */
@Composable
private fun HotelCard(r: Reminder, onClick: (() -> Unit)?, onDismiss: (() -> Unit)?, dismissLabel: Int) {
    val nights = r.arriveAt?.let {
        java.time.temporal.ChronoUnit.DAYS.between(
            java.time.Instant.ofEpochMilli(r.dueAt).atZone(java.time.ZoneId.systemDefault()).toLocalDate(),
            java.time.Instant.ofEpochMilli(it).atZone(java.time.ZoneId.systemDefault()).toLocalDate(),
        ).toInt()
    }?.takeIf { it > 0 }
    Column(Modifier.fillMaxWidth().background(Cards, RoundedCornerShape(6.dp))) {
        Row(
            Modifier.fillMaxWidth().let { if (onClick != null) it.clickable(onClick = onClick) else it }
                .padding(start = 12.dp, top = 12.dp, bottom = 12.dp, end = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(kindIcon(r.kind), contentDescription = null, Modifier.align(Alignment.Top), tint = Basket)
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Text(
                    r.title,
                    fontWeight = FontWeight.SemiBold,
                    style = MaterialTheme.typography.titleMedium,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
                r.detail?.let {
                    Text(
                        it,
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                Spacer(Modifier.height(10.dp))
                Row {
                    LabelValue(
                        stringResource(R.string.check_in),
                        fmt(r.dueAt, if (r.timeKnown) "EEE, dd MMM · HH:mm" else "EEE, dd MMM"),
                        Modifier.weight(1f),
                        Alignment.Start,
                    )
                    r.arriveAt?.let {
                        LabelValue(
                            stringResource(R.string.check_out),
                            fmt(it, "EEE, dd MMM"),
                            Modifier,
                            Alignment.End
                        )
                    }
                }
                if (r.ref != null || nights != null) {
                    Spacer(Modifier.height(8.dp))
                    Row {
                        LabelValue(
                            stringResource(R.string.booking_id),
                            r.ref ?: "—",
                            Modifier.weight(1f),
                            Alignment.Start
                        )
                        nights?.let {
                            LabelValue(
                                stringResource(R.string.stay_label),
                                pluralStringResource(R.plurals.nights, it, it),
                                Modifier,
                                Alignment.End
                            )
                        }
                    }
                }
            }
        }
        if (onDismiss != null) {
            HorizontalDivider(color = MaterialTheme.colorScheme.background)
            Row(Modifier.fillMaxWidth().padding(horizontal = 4.dp), horizontalArrangement = Arrangement.End) {
                TextButton(onClick = onDismiss) { Text(stringResource(dismissLabel)) }
            }
        }
    }
}

@Composable
private fun LabelValue(
    label: String, value: String, modifier: Modifier, align: Alignment.Horizontal,
    valueColor: Color = Color.Unspecified, bold: Boolean = false, onClick: (() -> Unit)? = null,
) {
    Column(modifier.let { if (onClick != null) it.clickable(onClick = onClick) else it }, horizontalAlignment = align) {
        Text(label, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Text(
            value,
            style = MaterialTheme.typography.bodyLarge,
            color = valueColor,
            fontWeight = if (bold) FontWeight.SemiBold else null
        )
    }
}

/** Seat status colours like the reference: waiting list / RAC in soft red, confirmed seats in green. */
private val SeatWaiting = Color(0xFFE57373)
private val SeatConfirmed = Color(0xFF4CAF50)

/** Copies a booking reference (PNR); Android 13+ shows its own "copied" preview, older versions a toast. */
private fun copyRef(ctx: android.content.Context, label: String, value: String) {
    val cm = ctx.getSystemService(android.content.ClipboardManager::class.java) ?: return
    cm.setPrimaryClip(android.content.ClipData.newPlainText(label, value))
    if (android.os.Build.VERSION.SDK_INT < 33) android.widget.Toast.makeText(
        ctx,
        ctx.getString(R.string.copied_value, label),
        android.widget.Toast.LENGTH_SHORT
    ).show()
}

/** Merchant card like the reference: basket icon, merchant, item line, bold status, last updated, Track chip. */
@Composable
fun OrderCard(o: ShopOrder, onClick: () -> Unit) {
    var confirmUrl by remember { mutableStateOf<String?>(null) }
    Column(Modifier.fillMaxWidth().background(Cards, RoundedCornerShape(6.dp)).clickable(onClick = onClick)) {
        Row(Modifier.padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
            Icon(Icons.Filled.ShoppingBasket, null, tint = Basket)
            Text(o.merchant, Modifier.padding(start = 10.dp), fontWeight = FontWeight.Bold, style = MaterialTheme.typography.titleMedium)
        }
        Box(Modifier.fillMaxWidth().padding(horizontal = 0.dp).heightIn(min = 1.dp).background(MaterialTheme.colorScheme.background))
        Row(Modifier.padding(start = 12.dp, top = 8.dp, bottom = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(o.title, Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis)
            Column(horizontalAlignment = Alignment.End) {
                val done = o.status == "DELIVERED"
                Text(
                    if (o.status == "ARRIVING" && o.expectedAt != null) stringResource(R.string.arriving_on, fmt(o.expectedAt, "d MMM")) else statusLabel(o.status),
                    fontWeight = FontWeight.Bold,
                    color = if (done) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.onSurface,
                )
                Text(stringResource(R.string.last_updated_on, fmt(o.statusAt, "dd MMM")), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        safeUrl(o.url)?.let { url ->
            TrackChip { confirmUrl = url }
        }
    }
    confirmUrl?.let { url -> OpenLinkDialog(url) { confirmUrl = null } }
}

@Composable
fun TrackChip(onClick: () -> Unit) {
    Row(
        Modifier.padding(start = 12.dp, bottom = 10.dp)
            .background(MaterialTheme.colorScheme.surfaceVariant, RoundedCornerShape(12.dp))
            .clickable(onClick = onClick)
            .heightIn(min = 32.dp).padding(horizontal = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(Icons.Filled.LocationOn, null, Modifier.size(14.dp), tint = MaterialTheme.colorScheme.primary)
        Text(stringResource(R.string.track), Modifier.padding(start = 4.dp), color = MaterialTheme.colorScheme.primary, style = MaterialTheme.typography.labelMedium)
    }
}

/** Only http(s) links are ever offered (Requirement.md section 9). */
fun safeUrl(raw: String?): String? {
    val u = raw?.trim() ?: return null
    val scheme = runCatching { u.toUri().scheme?.lowercase() }.getOrNull()
    return u.takeIf { scheme == "http" || scheme == "https" }
}

/**
 * Shows the real address and asks before opening it in the browser, with the risk verdict. A dangerous
 * link needs a second tap ("Open anyway"). Callers without a sender or body get a link-only assessment.
 */
@Composable
fun OpenLinkDialog(url: String, assessment: UrlRisk.Assessment? = null, onDone: () -> Unit) {
    val ctx = LocalContext.current
    val risk = assessment ?: remember(url) { UrlRisk.assess("", "", url) }
    val dangerous = risk.level == UrlRisk.Level.DANGEROUS
    var armed by remember { mutableStateOf(false) }
    AlertDialog(
        onDismissRequest = onDone,
        title = { Text(stringResource(R.string.open_link_title)) },
        text = {
            Column {
                TouchGuard()
                Text(
                    stringResource(risk.level.titleRes()), fontWeight = FontWeight.SemiBold,
                    color = when (risk.level) {
                        UrlRisk.Level.DANGEROUS -> MaterialTheme.colorScheme.error
                        UrlRisk.Level.SUSPICIOUS -> SuspiciousAmber
                        else -> MaterialTheme.colorScheme.onSurface
                    },
                )
                risk.reasons.forEach { Text("\u2022 " + stringResource(it.textRes()), style = MaterialTheme.typography.bodySmall) }
                // UrlRisk strips hidden characters for its checks; show the address without them too.
                Text(stringResource(R.string.open_link_body, UrlRisk.stripHidden(url)), Modifier.padding(top = 8.dp))
                // S10: show where the link really goes; warn on look-alike (non-ASCII) domains.
                com.dns.sms.util.LinkFinder.asciiHost(url)?.let { host ->
                    Text(stringResource(R.string.link_real_host, host), Modifier.padding(top = 8.dp), fontWeight = FontWeight.SemiBold)
                }
                if (com.dns.sms.util.LinkFinder.isLookalike(url)) Text(
                    stringResource(R.string.link_lookalike_warning), Modifier.padding(top = 8.dp),
                    color = MaterialTheme.colorScheme.error,
                )
            }
        },
        confirmButton = {
            TextButton(onClick = {
                if (dangerous && !armed) { armed = true; return@TextButton }
                onDone()
                // Only web links with a host ever open, whoever called this (SECURITY_AUDIT I-6):
                // no intent:, file:, content:, javascript: or app deep links.
                val uri = UrlRisk.stripHidden(url).toUri()
                if (uri.scheme?.lowercase() !in WEB_SCHEMES || uri.host.isNullOrBlank()) return@TextButton
                try { ctx.startActivity(Intent(Intent.ACTION_VIEW, uri).addCategory(Intent.CATEGORY_BROWSABLE)) }
                catch (_: ActivityNotFoundException) { }
            }) {
                Text(
                    stringResource(if (!dangerous) R.string.open else if (armed) R.string.open_anyway_again else R.string.open_anyway),
                    color = if (dangerous) MaterialTheme.colorScheme.error else Color.Unspecified,
                )
            }
        },
        dismissButton = { TextButton(onClick = onDone) { Text(stringResource(R.string.cancel)) } },
    )
}

@Composable
fun OrdersBanner() {
    Text(
        stringResource(R.string.orders_banner),
        Modifier.fillMaxWidth().padding(8.dp).background(BannerPurple, RoundedCornerShape(6.dp)).padding(12.dp),
        color = Color.White, style = MaterialTheme.typography.bodySmall,
    )
}

@Composable
fun SectionTitle(text: String) {
    Text(
        text.uppercase(), Modifier.padding(top = 16.dp, bottom = 8.dp),
        style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
}

val CardSpacing = Arrangement.spacedBy(8.dp)

private val WEB_SCHEMES = setOf("http", "https")
