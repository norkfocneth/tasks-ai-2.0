package dev.taskai

import android.animation.ValueAnimator
import androidx.compose.animation.core.*
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.*
import androidx.compose.ui.graphics.*
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.*
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

fun timestamp(time: Long): String =
    Instant.ofEpochMilli(time)
        .atZone(ZoneId.systemDefault())
        .format(DateTimeFormatter.ofPattern("EEE, d MMM · h:mm a"))

@Composable
fun Glass(modifier: Modifier = Modifier, content: @Composable ColumnScope.() -> Unit) {
    Column(modifier.pearlGlass(RoundedCornerShape(24.dp)).padding(14.dp), content = content)
}

@Composable
fun Section(text: String) =
    Text(text, fontWeight = FontWeight.SemiBold, fontSize = 21.sp, color = ink)

@Composable
internal fun Home(
    entries: List<Entry>,
    userName: String? = null,
    capturedCommits: List<CaptureStore.CapturedCommit> = emptyList(),
    guardianStats: GuardianManager.GuardianStats = GuardianManager.GuardianStats(),
    onLockCapture: (Long) -> Unit = {},
    onDismissCapture: (Long) -> Unit = {},
    onOpenCatalog: () -> Unit = {},
    action: (String) -> Unit,
    viewAll: () -> Unit,
) {
    val pending = entries.filterNot { it.done }
    val now by produceState(java.time.ZonedDateTime.now()) {
        while (true) {
            value = java.time.ZonedDateTime.now()
            kotlinx.coroutines.delay(60_000)
        }
    }
    val hour = now.hour
    val greeting = when (hour) {
        in 5..11 -> "Good morning"
        in 12..17 -> "Good afternoon"
        else -> "Good evening"
    }
    val cleanUser = userName?.trim()?.takeIf { it.isNotBlank() }
    val motion = remember { ValueAnimator.areAnimatorsEnabled() }
    val appear = remember { Animatable(if (motion) 0f else 1f) }
    val cardsAppear = remember { Animatable(if (motion) 0f else 1f) }
    val briefAppear = remember { Animatable(if (motion) 0f else 1f) }
    LaunchedEffect(motion) {
        if (motion) {
            val ease = CubicBezierEasing(0.23f, 1f, 0.32f, 1f)
            appear.animateTo(1f, tween(240, easing = ease))
            cardsAppear.animateTo(1f, tween(240, easing = ease))
            briefAppear.animateTo(1f, tween(260, easing = ease))
        }
    }
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.TopCenter) {
        Column(
            Modifier.widthIn(max = 680.dp)
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 24.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            ComposingOrb()
            Column(
                Modifier.fillMaxWidth().padding(bottom = 12.dp).graphicsLayer {
                    alpha = appear.value
                    translationY = (1f - appear.value) * 7.dp.toPx()
                }
            ) {
                Text(
                    now.format(DateTimeFormatter.ofPattern("EEE, d MMM")),
                    style = MaterialTheme.typography.labelLarge,
                    color = ink.copy(.70f),
                )
                Text(
                    if (cleanUser != null) "$greeting,\n$cleanUser" else greeting,
                    fontSize = 34.sp,
                    lineHeight = 37.sp,
                    letterSpacing = (-1.4).sp,
                    fontWeight = FontWeight.Medium,
                    color = ink,
                )
            }
            Row(
                modifier = Modifier.graphicsLayer {
                    alpha = cardsAppear.value
                    translationY = (1f - cardsAppear.value) * 8.dp.toPx()
                },
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Glass(Modifier.weight(1f).defaultMinSize(minHeight = 52.dp).pressSpring { action("Chat") }) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.Center) {
                        Icon(Icons.Outlined.ChatBubbleOutline, null, tint = cyan, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(8.dp))
                        Text("Chat", fontWeight = FontWeight.Medium)
                    }
                }
                Glass(Modifier.weight(1f).defaultMinSize(minHeight = 52.dp).pressSpring { action("Memory page") }) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.Center) {
                        Icon(Icons.Outlined.Layers, null, tint = rose, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(8.dp))
                        Text("Memory", fontWeight = FontWeight.Medium)
                    }
                }
            }
            Spacer(Modifier.height(12.dp))
            val shape = RoundedCornerShape(34.dp)
            Column(
                Modifier.fillMaxWidth()
                    .graphicsLayer {
                        alpha = briefAppear.value
                        translationY = (1f - briefAppear.value) * 10.dp.toPx()
                    }
                    .pearlGlass(shape)
                    .padding(horizontal = 18.dp, vertical = 12.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("Aaj ka Brief", Modifier.weight(1f), fontWeight = FontWeight.Bold, fontSize = 24.sp)
                    IconButton(onClick = viewAll) { Icon(Icons.Outlined.ChevronRight, "View full brief") }
                }
                Text(
                    if (pending.isEmpty()) "Apni datesheet ya pehli deadline add karo."
                    else "${pending.size} upcoming ${if (pending.size == 1) "item" else "items"}",
                    color = ink.copy(.76f),
                    style = MaterialTheme.typography.bodySmall,
                )
                pending.take(3).forEach { e ->
                    Row(
                        Modifier.fillMaxWidth().defaultMinSize(minHeight = 40.dp).clickable(onClick = viewAll),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Icon(
                            if (e.kind == "Exam") Icons.Outlined.CalendarToday else Icons.Outlined.Assignment,
                            null,
                            tint = cyan,
                            modifier = Modifier.size(18.dp),
                        )
                        Spacer(Modifier.width(10.dp))
                        Text(e.text.substringBefore('\n'), Modifier.weight(1f), maxLines = 2)
                        e.due?.let { due ->
                            val local = Instant.ofEpochMilli(due).atZone(now.zone)
                            val detail = if (local.toLocalDate() == now.toLocalDate()) {
                                local.format(DateTimeFormatter.ofPattern("h:mm a"))
                            } else {
                                dev.taskai.domain.Deadlines.countdown(due, now.toLocalDate())
                            }
                            Text(detail, color = rose, style = MaterialTheme.typography.labelMedium)
                        }
                    }
                }
                HorizontalDivider(color = edge.copy(.52f))
                TextButton(
                    onClick = { action("Datesheet") },
                    modifier = Modifier.defaultMinSize(minHeight = 48.dp),
                ) { Text("＋  Add datesheet or deadline") }
            }
            Spacer(Modifier.height(12.dp))
            Glass(Modifier.fillMaxWidth().pressSpring { onOpenCatalog() }) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.Outlined.AutoAwesome, null, tint = cyan, modifier = Modifier.size(20.dp))
                    Spacer(Modifier.width(10.dp))
                    Column(Modifier.weight(1f)) {
                        Text("Supported Tasks & Capabilities", fontWeight = FontWeight.SemiBold, fontSize = 16.sp)
                        Text(
                            "Daily habits, errands, advance events, offline OCR & local voice",
                            style = MaterialTheme.typography.bodySmall,
                            color = ink.copy(.74f),
                        )
                    }
                    Icon(Icons.Outlined.ChevronRight, "Open capabilities catalog", tint = ink.copy(.70f))
                }
            }
            if (capturedCommits.isNotEmpty()) {
                Spacer(Modifier.height(12.dp))
                Glass(Modifier.fillMaxWidth()) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(Icons.Outlined.Inbox, null, tint = cyan, modifier = Modifier.size(19.dp))
                        Spacer(Modifier.width(8.dp))
                        Column(Modifier.weight(1f)) {
                            Text(
                                "Captured Ready to Lock In (${capturedCommits.size})",
                                fontWeight = FontWeight.Bold,
                                fontSize = 17.sp,
                            )
                            Text(
                                "${guardianStats.capturesLocked} locked in from shared messages",
                                color = ink.copy(.72f),
                                style = MaterialTheme.typography.bodySmall,
                            )
                        }
                    }
                    HorizontalDivider(color = edge.copy(.48f), modifier = Modifier.padding(vertical = 6.dp))
                    capturedCommits.take(4).forEach { cap ->
                        Row(Modifier.fillMaxWidth().padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                            Column(Modifier.weight(1f)) {
                                Text(cap.title, fontWeight = FontWeight.Medium, maxLines = 1)
                                val meta = buildString {
                                    append(cap.sourceLabel)
                                    cap.dueMillis?.let { append(" · ").append(timestamp(it)) }
                                }
                                Text(meta, style = MaterialTheme.typography.bodySmall, color = ink.copy(.68f), maxLines = 1)
                            }
                            TextButton(onClick = { onLockCapture(cap.id) }) { Text("Lock In") }
                            IconButton(onClick = { onDismissCapture(cap.id) }, modifier = Modifier.size(36.dp)) {
                                Icon(Icons.Outlined.Close, "Dismiss", modifier = Modifier.size(18.dp))
                            }
                        }
                    }
                }
            }
            Spacer(Modifier.height(16.dp))
        }
    }
}

@Composable
private fun ComposingOrb() {
    val motion = remember { ValueAnimator.areAnimatorsEnabled() }
    val pulse = if (motion) {
        rememberInfiniteTransition(label = "Orb halo").animateFloat(
            initialValue = 0f,
            targetValue = 1f,
            animationSpec = infiniteRepeatable(tween(4200, easing = FastOutSlowInEasing), RepeatMode.Reverse),
            label = "Halo scale",
        )
    } else null
    val night = Night.current
    Box(Modifier.fillMaxWidth().height(120.dp), contentAlignment = Alignment.Center) {
        Box(
            Modifier.size(184.dp)
                .graphicsLayer {
                    val p = pulse?.value ?: 0.5f
                    val s = 0.96f + p * 0.08f
                    scaleX = s
                    scaleY = s
                    alpha = 0.85f + p * 0.15f
                }
                .background(
                    Brush.radialGradient(
                        listOf(
                            cyan.copy(if (night) .26f else .22f),
                            rose.copy(if (night) .16f else .14f),
                            Color.Transparent,
                        )
                    ),
                    CircleShape,
                )
        )
        Orb(112.dp, animated = true, style = OrbStyle.Composing)
    }
}

@Composable
fun EntryLine(e: Entry, exams: List<Entry>, skip: (Entry) -> Unit, complete: (Entry) -> Unit) {
    Row(
        Modifier.fillMaxWidth().padding(vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(
            if (e.kind == "Task") Icons.Outlined.Assignment else Icons.Outlined.Notifications,
            null,
            tint = cyan,
        )
        Column(Modifier.weight(1f).padding(horizontal = 10.dp)) {
            Text(e.text, fontWeight = FontWeight.Medium)
            Text((if (e.kind == "Hackathon") "Register by " else "") + (e.due?.let(::timestamp) ?: e.kind), fontSize = 12.sp)
            if (e.kind == "Hackathon" && !e.done) {
                Text(hackathonAdvice(e, exams), fontSize = 12.sp)
                Row {
                    TextButton(onClick = { complete(e) }) { Text("Registered") }
                    TextButton(onClick = { skip(e) }) { Text("Skip") }
                }
            }
        }
        if (!e.done && e.kind != "Hackathon") {
            IconButton(onClick = { complete(e) }) { Icon(Icons.Outlined.Done, "Mark complete") }
        } else if (e.done) {
            Text(e.outcome ?: "Done", fontSize = 12.sp)
        }
    }
}
