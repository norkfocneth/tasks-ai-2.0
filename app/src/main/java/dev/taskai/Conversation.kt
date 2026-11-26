package dev.taskai

import android.animation.ValueAnimator
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlin.math.floor

@Composable
internal fun Chat(entries: List<Entry>, busy: Boolean, vm: AssistantVM, onStarter: (String) -> Unit) {
    val outgoing by vm.outgoingPrompt.collectAsStateWithLifecycle()
    val messages = remember(entries, outgoing) {
        val history = entries.filter { it.kind == "You" || it.kind == "Assistant" }
        val preview = outgoing
        if (preview != null && history.none { it.id == preview.savedId }) history + preview.entry else history
    }
    val voice = rememberReader(vm)
    val list = rememberLazyListState()
    val sentId by vm.latestSentPrompt.collectAsStateWithLifecycle()
    val lastPrompt = remember(messages) { messages.indexOfLast { it.kind == "You" } }
    val promptId = messages.getOrNull(lastPrompt)?.id
    val pending = busy && promptId != null && lastPrompt == messages.lastIndex &&
        (outgoing?.entry?.id == promptId || outgoing?.savedId == promptId)
    val anchor = outgoing?.takeIf { promptId == it.savedId || promptId == it.entry.id }?.entry?.id ?: promptId

    val firstReply = messages.getOrNull(lastPrompt + 1)?.takeIf { lastPrompt >= 0 && it.kind == "Assistant" }
    LaunchedEffect(firstReply?.id, busy) {
        if (!busy && promptId != null && firstReply != null && vm.consumeSpokenReply(promptId)) {
            voice.read(firstReply)
        }
    }

    // Anchor the turn when a prompt arrives. Reply delivery and keyboard sizing never move it.
    LaunchedEffect(anchor) {
        if (lastPrompt >= 0) list.scrollToItem(lastPrompt)
    }
    LazyColumn(
        Modifier.fillMaxSize().padding(horizontal = 16.dp),
        state = list,
        verticalArrangement = Arrangement.spacedBy(12.dp),
        contentPadding = PaddingValues(top = 10.dp, bottom = 10.dp),
    ) {
        if (messages.isEmpty()) item("empty") {
            Glass(Modifier.fillMaxWidth()) {
                Text("How can I help?", style = MaterialTheme.typography.titleLarge)
                Spacer(Modifier.height(5.dp))
                Text("Ask a question, plan your day or attach a datesheet.", color = ink.copy(.75f))
                TextButton(onClick = { onStarter("Remind me today at ") }) { Text("Set a reminder") }
                TextButton(onClick = { onStarter("Help me plan my study session for ") }) { Text("Plan a study session") }
            }
        }
        itemsIndexed(messages, key = { _, msg ->
            outgoing?.takeIf { it.savedId == msg.id }?.entry?.id ?: msg.id
        }) { index, msg ->
            val mine = msg.kind == "You"
            if (mine) {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                    Column(Modifier.widthIn(max = 340.dp)
                        .pearlGlass(RoundedCornerShape(24.dp), selected = true)
                        .padding(horizontal = 14.dp, vertical = 12.dp)) {
                        Text("You", style = MaterialTheme.typography.labelMedium, color = cyan)
                        SelectionContainer { Text(msg.text, color = ink) }
                    }
                }
            } else {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Orb(
                        42.dp,
                        animated = index == messages.lastIndex,
                        style = OrbStyle.Listening,
                    )
                    Column(Modifier.weight(1f).pearlGlass(RoundedCornerShape(24.dp)).padding(13.dp)) {
                        Text("Task AI", style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.Bold)
                        Spacer(Modifier.height(4.dp))
                        val reveal = sentId != null && sentId == promptId &&
                            index == lastPrompt + 1
                        val ready = ReplyReveal(msg.text, reveal)
                        if (ready) Row {
                            TextButton(onClick = { voice.read(msg) }) {
                                Text(if (voice.active.value == msg.id) "Stop" else "Read aloud")
                            }
                            TextButton(onClick = { vm.remember(msg.text) }) { Text("Remember") }
                        }
                    }
                }
            }
        }
        if (pending) item("thinking") {
            Row(
                Modifier.pearlGlass(RoundedCornerShape(28.dp)).padding(horizontal = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Orb(50.dp, animated = true, style = OrbStyle.Listening)
                Text("Thinking…", style = MaterialTheme.typography.bodyMedium)
            }
        }
        // A short answer still leaves enough scroll range to bring its prompt to the top.
        if (lastPrompt >= 0) item("turn-space") {
            Spacer(Modifier.fillParentMaxHeight(.96f))
        }
    }
}

private val words = Regex("\\S+")

/** Reveal at final layout size so word wrapping never jumps while the colored edge moves. */
@Composable
private fun ReplyReveal(reply: String, animate: Boolean): Boolean {
    var seen by rememberSaveable(reply) { mutableStateOf(false) }
    if (!animate || seen || !ValueAnimator.areAnimatorsEnabled()) {
        SelectionContainer { Text(reply, color = ink) }
        return true
    }
    val ends = remember(reply) { words.findAll(reply).map { it.range.last + 1 }.toList() }
    val count = ends.size
    val progress = remember(reply) { Animatable(0f) }
    LaunchedEffect(reply) {
        progress.animateTo((count + 4).toFloat(), tween((count * 14 + 120).coerceIn(180, 2700), easing = LinearEasing))
        seen = true
    }
    val textColor = ink
    val tint = cyan
    val frame = (progress.value * 5).toInt() / 5f
    val styled = remember(reply, frame, textColor, tint) {
        buildAnnotatedString {
            append(reply)
            val first = (floor(frame).toInt() - 4).coerceIn(0, count)
            val last = (floor(frame).toInt() + 1).coerceIn(first, count)
            for (i in first until last) {
                val fade = ((frame - i) / 4f).coerceIn(0f, 1f)
                addStyle(SpanStyle(color = lerp(tint, textColor, fade).copy(alpha = fade)),
                    ends.getOrElse(i - 1) { 0 }, ends[i])
            }
            val hidden = ends.getOrElse(last - 1) { 0 }
            if (hidden < reply.length) addStyle(SpanStyle(color = Color.Transparent), hidden, reply.length)
        }
    }
    Text(styled, color = textColor)
    return false
}
