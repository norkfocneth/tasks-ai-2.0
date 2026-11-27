package dev.taskai

import android.animation.ValueAnimator
import androidx.compose.animation.core.*
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.painterResource
import androidx.compose.foundation.*
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.*
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.vector.ImageVector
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
fun Atmosphere() {
    val art = if (Night.current) R.drawable.aurora_night else R.drawable.aurora_day
    val drift = if (android.animation.ValueAnimator.areAnimatorsEnabled()) {
        rememberInfiniteTransition(label = "Aurora").animateFloat(
            initialValue = -1f, targetValue = 1f,
            animationSpec = infiniteRepeatable(tween(18000, easing = FastOutSlowInEasing), RepeatMode.Reverse),
            label = "Light drift"
        )
    } else null
    Box(Modifier.fillMaxSize().clip(androidx.compose.ui.graphics.RectangleShape)) {
        Image(
            painter = painterResource(art), contentDescription = null,
            contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize().graphicsLayer {
                scaleX = 1.045f
                scaleY = 1.045f
                translationX = (drift?.value ?: 0f) * size.width * .018f
            }
        )
    }
}

@Composable
fun Glass(modifier: Modifier = Modifier, content: @Composable ColumnScope.() -> Unit) {
    Column(modifier.pearlGlass(RoundedCornerShape(24.dp)).padding(14.dp), content = content)
}

@Composable
fun Section(text: String) =
    Text(text, fontWeight = FontWeight.SemiBold, fontSize = 21.sp, color = ink)

@Composable
fun Home(
    entries: List<Entry>,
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
    val greeting = when(hour) { in 5..11 -> "Good morning"; in 12..17 -> "Good afternoon"; else -> "Good evening" }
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
    Box(Modifier.fillMaxSize()) {
        Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal=24.dp),
            horizontalAlignment=Alignment.CenterHorizontally) {
            ComposingOrb()
            Column(Modifier.fillMaxWidth().padding(bottom = 12.dp).graphicsLayer {
                alpha = appear.value
                translationY = (1f - appear.value) * 7.dp.toPx()
            }) {
                Text(now.format(DateTimeFormatter.ofPattern("EEE, d MMM")), style=MaterialTheme.typography.labelLarge, color=ink.copy(.68f))
                Text("$greeting,\nArnav",fontSize=34.sp,lineHeight=37.sp,letterSpacing=(-1.4).sp,fontWeight=FontWeight.Medium,color=ink)
            }
            Row(
                modifier = Modifier.graphicsLayer {
                    alpha = cardsAppear.value
                    translationY = (1f - cardsAppear.value) * 8.dp.toPx()
                },
                horizontalArrangement=Arrangement.spacedBy(10.dp),
            ) {
                Glass(Modifier.weight(1f).pressSpring { action("Chat") }) {
                    Row(verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.Center) {
                        Icon(Icons.Outlined.ChatBubbleOutline,null,tint=cyan,modifier=Modifier.size(18.dp))
                        Spacer(Modifier.width(8.dp)); Text("Chat",fontWeight=FontWeight.Medium)
                    }
                }
                Glass(Modifier.weight(1f).pressSpring { action("Memory page") }) {
                    Row(verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.Center) {
                        Icon(Icons.Outlined.Layers,null,tint=rose,modifier=Modifier.size(18.dp))
                        Spacer(Modifier.width(8.dp)); Text("Memory",fontWeight=FontWeight.Medium)
                    }
                }
            }
            Spacer(Modifier.height(12.dp))
            val shape = RoundedCornerShape(34.dp)
            Column(Modifier.fillMaxWidth().graphicsLayer {
                alpha = briefAppear.value
                translationY = (1f - briefAppear.value) * 10.dp.toPx()
            }.pearlGlass(shape).padding(horizontal = 18.dp, vertical = 12.dp),
                verticalArrangement=Arrangement.spacedBy(6.dp)) {
                Row(verticalAlignment=Alignment.CenterVertically) {
                    Text("Aaj ka Brief",Modifier.weight(1f),fontWeight=FontWeight.Bold,fontSize=24.sp)
                    IconButton(onClick=viewAll) { Icon(Icons.Outlined.ChevronRight,"View full brief") }
                }
                Text(
                    if (pending.isEmpty()) "Apni datesheet ya pehli deadline add karo."
                    else "${pending.size} upcoming ${if (pending.size == 1) "item" else "items"}",
                    color = ink.copy(.74f), style = MaterialTheme.typography.bodySmall,
                )
                pending.take(3).forEach { e ->
                    Row(Modifier.fillMaxWidth().clickable(onClick=viewAll),verticalAlignment=Alignment.CenterVertically) {
                        Icon(if(e.kind=="Exam") Icons.Outlined.CalendarToday else Icons.Outlined.Assignment,null,tint=cyan,modifier=Modifier.size(18.dp))
                        Spacer(Modifier.width(10.dp))
                        Text(e.text.substringBefore('\n'),Modifier.weight(1f),maxLines=2)
                        e.due?.let { due ->
                            val local = Instant.ofEpochMilli(due).atZone(now.zone)
                            val detail = if (local.toLocalDate() == now.toLocalDate())
                                local.format(DateTimeFormatter.ofPattern("h:mm a"))
                            else dev.taskai.domain.Deadlines.countdown(due, now.toLocalDate())
                            Text(detail, color = rose, style = MaterialTheme.typography.labelMedium)
                        }
                    }
                }
                HorizontalDivider(color=edge.copy(.52f))
                TextButton(onClick={ action("Datesheet") }) { Text("＋  Add datesheet or deadline") }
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
    Box(Modifier.fillMaxWidth().height(120.dp),contentAlignment=Alignment.Center) {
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
                            cyan.copy(if (night) .24f else .20f),
                            rose.copy(if (night) .14f else .12f),
                            Color.Transparent,
                        )
                    ),
                    CircleShape,
                )
        )
        Orb(112.dp,animated=true,style=OrbStyle.Composing)
    }
}

@Composable
private fun Modifier.pressSpring(onClick: () -> Unit): Modifier {
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    val scale by animateFloatAsState(
        targetValue = if (pressed) 0.975f else 1f,
        animationSpec = spring(dampingRatio = 0.78f, stiffness = 520f),
        label = "Card press",
    )
    return this
        .graphicsLayer {
            scaleX = scale
            scaleY = scale
        }
        .clickable(
            interactionSource = interaction,
            indication = LocalIndication.current,
            onClick = onClick,
        )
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
            Text((if(e.kind=="Hackathon") "Register by " else "") + (e.due?.let(::timestamp) ?: e.kind), fontSize = 12.sp)
            if(e.kind=="Hackathon" && !e.done) {
                Text(hackathonAdvice(e,exams),fontSize=12.sp)
                Row { TextButton(onClick={complete(e)}) { Text("Registered") }; TextButton(onClick={skip(e)}) { Text("Skip") } }
            }
        }
        if (!e.done && e.kind!="Hackathon")
            IconButton(onClick = { complete(e) }) { Icon(Icons.Outlined.Done, "Mark complete") }
        else if(e.done) Text(e.outcome ?: "Done", fontSize = 12.sp)
    }
}
