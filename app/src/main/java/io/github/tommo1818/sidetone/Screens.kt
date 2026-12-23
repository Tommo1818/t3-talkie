package io.github.tommo1818.sidetone

import androidx.compose.animation.animateColorAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.tommo1818.sidetone.core.Line
import io.github.tommo1818.sidetone.core.Open
import io.github.tommo1818.sidetone.core.Phase
import io.github.tommo1818.sidetone.core.Tap
import io.github.tommo1818.sidetone.core.Tell
import io.github.tommo1818.sidetone.core.WalkState
import io.github.tommo1818.sidetone.core.Wry

private val Ground = Color(0xFF14201D)
private val Raised = Color(0xFF1E2D29)
private val Edge = Color(0xFF3A4D47)
private val Cream = Color(0xFFF3EEE2)
private val Muted = Color(0xFFA9B8B1)
private val Signal = Color(0xFFF2B84B)
private val Alert = Color(0xFFFF9B85)

private val Scheme = darkColorScheme(
    primary = Signal, onPrimary = Ground, background = Ground, onBackground = Cream, surface = Ground, onSurface = Cream,
    surfaceVariant = Raised, onSurfaceVariant = Muted, outline = Edge, outlineVariant = Edge, error = Alert,
    secondaryContainer = Signal, onSecondaryContainer = Ground, surfaceContainer = Raised, surfaceContainerHighest = Raised,
)

@Composable
fun SidetoneScreen(ui: Ui, walk: WalkState?, actions: Actions) = MaterialTheme(colorScheme = Scheme) {
    Surface(Modifier.fillMaxSize(), color = Ground) {
        Box(Modifier.fillMaxSize().safeDrawingPadding().imePadding(), contentAlignment = Alignment.TopCenter) {
            val column = Modifier.widthIn(max = 560.dp).fillMaxSize().padding(horizontal = 24.dp)
            when {
                walk != null -> WalkScreen(walk, ui, actions, column)
                ui.signedIn -> SetupScreen(ui, actions, column)
                else -> ConnectScreen(ui, actions, column)
            }
        }
    }
}

@Composable
private fun ConnectScreen(ui: Ui, actions: Actions, modifier: Modifier) {
    var address by rememberSaveable(ui.address) { mutableStateOf(ui.address) }
    Column(modifier.verticalScroll(rememberScrollState()).padding(vertical = 32.dp), verticalArrangement = Arrangement.spacedBy(20.dp)) {
        Text("Sidetone", fontSize = 40.sp, fontWeight = FontWeight.Bold, letterSpacing = (-1).sp)
        Text("Go outside. Bring the problem with you.", fontSize = 26.sp, lineHeight = 32.sp, fontWeight = FontWeight.SemiBold, color = Signal)
        Text("Hear what your T3 Code threads are doing, and answer them, with your phone in your pocket.", fontSize = 18.sp, lineHeight = 26.sp)
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("On the computer that runs T3, type:", color = Muted)
            SelectionContainer {
                Text(
                    "t3 mcp url", fontFamily = FontFamily.Monospace, fontSize = 18.sp, color = Signal,
                    modifier = Modifier.fillMaxWidth().background(Raised, RoundedCornerShape(12.dp)).padding(16.dp),
                )
            }
            Text("Or copy MCP URL from Settings, Sharing & access. If it says localhost, turn on T3 Connect first.", color = Muted, fontSize = 14.sp, lineHeight = 20.sp)
        }
        OutlinedTextField(
            address, { address = it }, Modifier.fillMaxWidth(), label = { Text("T3 address") }, singleLine = true, enabled = ui.busy == null,
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri, autoCorrectEnabled = false), shape = RoundedCornerShape(12.dp),
        )
        ui.error?.let { Text(it, color = Alert) }
        if (ui.busy == null) {
            Big("Sign in to T3", enabled = address.isNotBlank()) { actions.signIn(address) }
        } else {
            Text(ui.busy, color = Signal)
            Quiet("Cancel sign-in", actions::cancelSignIn)
        }
        Text(
            "T3 will ask how much Sidetone may do. Threads run with their own permissions, so to talk to a full-access thread, choose Full access. With Read only you can listen but not reply.",
            color = Muted, fontSize = 14.sp, lineHeight = 20.sp,
        )
        Text("Unofficial. Not made or endorsed by T3 Tools, or by anyone who has asked you to put your phone down.", color = Muted, fontSize = 13.sp)
    }
}

@Composable
private fun SetupScreen(ui: Ui, actions: Actions, modifier: Modifier) {
    var all by rememberSaveable { mutableStateOf(false) }
    // Followed threads first, and few enough that the settings below stay in reach.
    val sorted = ui.threads.sortedByDescending { it.id in ui.chosen }
    val shown = if (all) sorted else sorted.take(maxOf(6, ui.chosen.size))
    Column(modifier) {
        LazyColumn(Modifier.weight(1f), contentPadding = PaddingValues(vertical = 24.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            item {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("Follow", fontSize = 32.sp, fontWeight = FontWeight.Bold, letterSpacing = (-.5).sp, modifier = Modifier.weight(1f))
                    Quiet("Refresh", actions::refresh)
                }
                ui.error?.let { Text(it, color = Alert) }
                if (ui.threads.isEmpty() && ui.error == null) Text("Loading your threads", color = Muted)
            }
            items(shown, key = { it.id }) { t ->
                val on = t.id in ui.chosen
                Row(
                    Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(if (on) Raised else Ground)
                        .toggleable(on, role = Role.Checkbox) { actions.toggleThread(t.id) }.padding(12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Checkbox(on, null)
                    Column(Modifier.padding(start = 14.dp)) {
                        Text(t.title.ifBlank { "Untitled" }, fontWeight = if (on) FontWeight.SemiBold else FontWeight.Normal)
                        Text(t.status, color = Muted, fontSize = 13.sp)
                    }
                }
            }
            if (shown.size < sorted.size) item { Quiet("Show all ${sorted.size} threads") { all = true } }
            item { Options(ui, actions) }
        }
        Spacer(Modifier.height(12.dp))
        Big("Start walk", enabled = ui.chosen.isNotEmpty() && ui.model != null, onClick = actions::start)
        Text(
            if (ui.chosen.isEmpty()) "Choose at least one thread you can't leave alone" else "Start here, lock your phone, look at a tree",
            color = Muted, fontSize = 14.sp, textAlign = TextAlign.Center, modifier = Modifier.fillMaxWidth().padding(top = 8.dp, bottom = 16.dp),
        )
    }
}

@Composable
private fun Options(ui: Ui, actions: Actions) = Column(Modifier.padding(top = 24.dp), verticalArrangement = Arrangement.spacedBy(24.dp)) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Pick("Tell me with", Tell.entries, ui.tell, { it.name }, actions::setTell)
        Text(
            when (ui.tell) {
                Tell.Voice -> "Speaks updates and questions. You can also answer questions on the lock screen."
                Tell.Both -> "Speaks, and leaves a notification you can answer or reply to."
                Tell.Notifications -> "Stays silent and notifies you when an agent needs you or has news. Press Talk when you'd rather speak."
            },
            color = Muted, fontSize = 14.sp, lineHeight = 20.sp,
        )
        Quiet("Notification settings", actions::notificationSettings)
    }
    Switch("Buzz", "Three long means an agent needs you, two short means one finished", ui.buzz, actions::setBuzz)
    VoiceChoice(ui, actions)
    Pick("Roundup", listOf(0, 5, 10, 20, 30), ui.roundup, { if (it == 0) "Off" else "$it min" }, actions::setRoundup)
    if (ui.asides) Text(Wry.roundup(ui.roundup), color = Muted, fontSize = 14.sp, modifier = Modifier.offset(y = (-14).dp))
    Switch("Tell me when an agent finishes", "Questions always come straight away", ui.speakWhenFinished, actions::setSpeakWhenFinished)
    Switch("Only speak through headphones", "Never use the phone's speaker", ui.headphonesOnly, actions::setHeadphonesOnly)
    Switch("Dry remarks", "Sidetone may comment on your life choices", ui.asides, actions::setAsides)
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Pick("Microphone", MicChoice.entries, ui.mic, { it.name }, actions::setMic)
        Quiet("Test my headphones", actions::testHeadphones)
        ui.testResult?.let { Text(it, color = Signal) }
    }
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Pick("Play/pause button talks", PressMode.entries, ui.press, { if (it == PressMode.Smart) "After it speaks" else "Never" }, actions::setPress)
        Text("Works for 15 seconds after Sidetone speaks, or 10 minutes while a question waits. The rest of the time it controls your music.", color = Muted, fontSize = 14.sp, lineHeight = 20.sp)
        Text("To talk at any time by holding the button, make Sidetone your phone's digital assistant. Then choose it for headset presses, with Always. Not every headset supports this.", color = Muted, fontSize = 14.sp, lineHeight = 20.sp)
        Quiet("1. Open assistant settings", actions::openAssistantSettings)
        Quiet("2. Choose for headset presses", actions::chooseLongPress)
    }
    if (ui.canAddTile) Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text("Quick Settings", fontWeight = FontWeight.SemiBold)
        Text("Start and stop a walk from the panel you swipe down.", color = Muted, fontSize = 14.sp, lineHeight = 20.sp)
        Quiet("Add the tile", actions::addTile)
    }
    var open by remember { mutableStateOf(false) }
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text("Voice model", fontWeight = FontWeight.SemiBold)
        Text("Writes what you hear, in its own T3 thread. Small models answer fastest.", color = Muted, fontSize = 14.sp)
        Box {
            Quiet(ui.model?.label ?: "None available") { open = true }
            DropdownMenu(open, { open = false }) {
                ui.models.forEach { m -> DropdownMenuItem({ Text(m.label) }, { open = false; actions.setModel(m) }) }
            }
        }
    }
    Quiet("Sign out of T3", actions::signOut)
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun VoiceChoice(ui: Ui, actions: Actions) = Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
    Text("Voice", fontWeight = FontWeight.SemiBold)
    when {
        ui.voiceProgress != null -> {
            Text("Downloading, ${(ui.voiceProgress * 100).toInt()}%. Keep Sidetone open.", color = Muted, fontSize = 14.sp)
            LinearProgressIndicator({ ui.voiceProgress }, Modifier.fillMaxWidth())
            Quiet("Cancel download", actions::cancelVoice)
        }
        !ui.voiceReady -> {
            Text("It's using your phone's basic voice. The natural one runs on your phone and works offline.", color = Muted, fontSize = 14.sp, lineHeight = 20.sp)
            Quiet("Get the natural voice (145 MB)", actions::getVoice)
        }
        else -> {
            Text("Tap to hear one", color = Muted, fontSize = 14.sp)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                (NaturalVoice.NAMES.indices + -1).forEach { v ->
                    FilterChip(ui.voice == v, { actions.pickVoice(v) }, { Text(NaturalVoice.NAMES.getOrElse(v) { "Basic" }, fontSize = 15.sp) }, Modifier.heightIn(min = 48.dp))
                }
            }
        }
    }
    ui.voiceError?.let { Text(it, color = Alert) }
}

@Composable
private fun WalkScreen(walk: WalkState, ui: Ui, actions: Actions, modifier: Modifier) = Column(modifier, horizontalAlignment = Alignment.CenterHorizontally) {
    val live = walk.phase == Phase.Listening
    val fill by animateColorAsState(if (live) Signal else Raised, label = "talk")
    Spacer(Modifier.height(32.dp))
    Box(
        Modifier.size(if (walk.question == null) 208.dp else 128.dp).clip(CircleShape).background(fill).border(3.dp, Signal, CircleShape)
            .clickable(role = Role.Button, onClickLabel = "Talk", onClick = actions::talk),
        contentAlignment = Alignment.Center,
    ) {
        Text(if (live) "Stop" else if (walk.phase == Phase.Speaking) "Cut in" else "Talk", fontSize = 30.sp, fontWeight = FontWeight.Bold, color = if (live) Ground else Cream)
    }
    Text(walk.phase.label, color = if (walk.phase == Phase.Offline) Alert else Muted, modifier = Modifier.padding(top = 16.dp))
    walk.question?.let { q -> key(q.requestId, q.questionId) { QuestionCard(q, actions) } }
    Spacer(Modifier.height(12.dp))
    LazyColumn(Modifier.weight(1f).fillMaxWidth(), reverseLayout = true, contentPadding = PaddingValues(vertical = 20.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
        items(walk.lines.asReversed()) { l ->
            when (l.who) {
                Line.Who.Host -> Text(l.text, lineHeight = 23.sp, modifier = Modifier.fillMaxWidth(.9f))
                Line.Who.You -> Text(l.text, color = Signal, textAlign = TextAlign.End, lineHeight = 23.sp, modifier = Modifier.fillMaxWidth().padding(start = 40.dp))
                Line.Who.Note -> Text(l.text, color = Muted, fontSize = 13.sp)
            }
        }
    }
    if (ui.headphonesOnly) Box(Modifier.padding(bottom = 12.dp)) { Quiet("Allow the speaker") { actions.setHeadphonesOnly(false) } }
    if (ui.asides) Text(Wry.checkIns(walk.checkIns), color = Muted, fontSize = 14.sp, modifier = Modifier.padding(bottom = 12.dp))
    Quiet("End walk", actions::stop)
    Spacer(Modifier.height(12.dp))
}

@Composable
private fun QuestionCard(q: Open, actions: Actions) {
    var picks by remember { mutableStateOf(emptyList<Int>()) }
    var typed by rememberSaveable { mutableStateOf("") }
    fun send(t: Tap) = actions.tap(t.copy(requestId = q.requestId, questionId = q.questionId))
    Column(
        Modifier.fillMaxWidth().padding(top = 20.dp).border(1.dp, Signal, RoundedCornerShape(12.dp)).heightIn(max = 380.dp)
            .verticalScroll(rememberScrollState()).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Text("${q.threadTitle} is waiting for your answer" + if (q.more > 0) ", and ${q.more} more" else "", color = Signal, fontSize = 13.sp)
        Text(q.text, fontSize = 18.sp, lineHeight = 25.sp)
        q.options.forEachIndexed { i, o ->
            val on = i in picks
            val press = if (q.multi) Modifier.toggleable(on, role = Role.Checkbox) { picks = if (on) picks - i else (picks + i).sorted() }
            else Modifier.clickable(role = Role.Button) { send(Tap(picks = listOf(i))) }
            Box(
                Modifier.fillMaxWidth().clip(RoundedCornerShape(9.dp)).background(if (on) Signal else Raised).then(press).heightIn(min = 48.dp).padding(12.dp),
                contentAlignment = Alignment.CenterStart,
            ) { Text(o, color = if (on) Ground else Cream) }
        }
        if (picks.isNotEmpty()) Big("Send ${picks.size} chosen") { send(Tap(picks = picks)) }
        if (q.custom && picks.isEmpty()) Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedTextField(typed, { typed = it }, Modifier.weight(1f), label = { Text("Type an answer") }, shape = RoundedCornerShape(12.dp))
            if (typed.isNotBlank()) Quiet("Send") { send(Tap(text = typed)); typed = "" }
        }
    }
}

@Composable
private fun Big(text: String, enabled: Boolean = true, onClick: () -> Unit) = Button(onClick, Modifier.fillMaxWidth().height(60.dp), enabled, CircleShape) {
    Text(text, fontSize = 18.sp, fontWeight = FontWeight.SemiBold)
}

@Composable
private fun Quiet(text: String, onClick: () -> Unit) = OutlinedButton(onClick, Modifier.heightIn(min = 48.dp), shape = CircleShape) { Text(text) }

@Composable
private fun Switch(title: String, detail: String, on: Boolean, set: (Boolean) -> Unit) =
    Row(Modifier.fillMaxWidth().toggleable(on, role = Role.Switch, onValueChange = set), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f).padding(end = 16.dp)) {
            Text(title, fontWeight = FontWeight.SemiBold)
            Text(detail, color = Muted, fontSize = 14.sp)
        }
        Switch(on, null)
    }

@Composable
private fun <T> Pick(title: String, all: List<T>, now: T, name: (T) -> String, set: (T) -> Unit) = Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
    Text(title, fontWeight = FontWeight.SemiBold)
    Row(Modifier.fillMaxWidth().background(Raised, RoundedCornerShape(12.dp)).padding(4.dp)) {
        all.forEach { v ->
            val on = v == now
            Box(
                Modifier.weight(1f).heightIn(min = 44.dp).clip(RoundedCornerShape(9.dp)).background(if (on) Signal else Color.Transparent)
                    .selectable(on, role = Role.RadioButton) { set(v) },
                contentAlignment = Alignment.Center,
            ) { Text(name(v), color = if (on) Ground else Cream, fontSize = 14.sp, textAlign = TextAlign.Center) }
        }
    }
}
