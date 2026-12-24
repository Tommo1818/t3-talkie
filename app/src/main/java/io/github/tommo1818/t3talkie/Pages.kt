@file:OptIn(ExperimentalMaterial3ExpressiveApi::class, ExperimentalLayoutApi::class)

package io.github.tommo1818.t3talkie

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.github.tommo1818.t3talkie.core.Recap
import io.github.tommo1818.t3talkie.core.ThreadView
import io.github.tommo1818.t3talkie.core.Wry

@Composable
fun PageScreen(page: Page, ui: Ui, actions: Actions, modifier: Modifier) = when (page) {
    Page.Settings -> Column(modifier.verticalScroll(rememberScrollState()).padding(bottom = 28.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) { Back("Settings", actions) }
        ui.error?.let { Problem(it) }
        Options(ui, actions)
    }
    Page.Threads -> ThreadList(ui, actions, modifier, {
        Back("Follow", actions)
        Icon(R.drawable.ic_refresh, "Refresh", actions::refresh)
    })
    Page.NewThread -> NewThreadScreen(ui, actions, modifier)
    is Page.Thread -> ThreadScreen(ui.thread ?: ThreadView(page.id, page.title), page.id in ui.chosen, ui.error, actions, modifier)
}

@Composable
private fun RowScope.Back(title: String, actions: Actions) {
    Icon(R.drawable.ic_back, "Back", quiet = true, onClick = actions::back)
    Text(
        title, Modifier.weight(1f).padding(vertical = 16.dp).semantics { heading() },
        maxLines = 2, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.headlineSmallEmphasized,
    )
}

@Composable
private fun ThreadScreen(v: ThreadView, following: Boolean, error: String?, actions: Actions, modifier: Modifier) = Column(modifier) {
    val typing = WindowInsets.isImeVisible
    var stopping by remember { mutableStateOf(false) }
    Row(verticalAlignment = Alignment.CenterVertically) { Back(v.title.ifBlank { "Thread" }, actions) }
    if (!typing) FlowRow(Modifier.padding(bottom = 8.dp), Arrangement.spacedBy(8.dp), Arrangement.spacedBy(8.dp)) {
        ToggleButton(following, { actions.toggleThread(v.id) }, Modifier.heightIn(min = 48.dp)) { Text(if (following) "Following" else "Follow") }
        v.link?.let { Quiet("Open in T3") { actions.openInT3(it) } }
        if (v.running) Quiet("Stop agent") { stopping = true }
    }
    (v.error ?: error)?.let { Problem(it) }
    LazyColumn(Modifier.weight(1f).fillMaxWidth(), reverseLayout = true, contentPadding = PaddingValues(vertical = 12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        if (v.running) item { Loading("Working") }
        items(v.said.asReversed(), key = { it.position }) { SelectionContainer { Bubble(it.text, it.mine) } }
        if (v.earlier != null) item { Quiet("Show earlier", actions::earlier) }
        if (!v.loaded && v.error == null) item { Loading("Loading messages") }
        if (v.loaded && v.said.isEmpty()) item { Hint("No messages yet") }
    }
    v.question?.let { q -> key(q.requestId, q.questionId) { QuestionCard(q, if (typing) 180.dp else 320.dp, actions::write) } }
    if (v.approval) Hint("This needs your approval before it can go on. Use Open in T3.", Modifier.padding(vertical = 8.dp))
    Spacer(Modifier.height(8.dp))
    Composer(listOfNotNull(v.recipient), actions::write)
    if (stopping) AlertDialog(
        { stopping = false }, { TextButton({ stopping = false; actions.stopAgent() }, ButtonDefaults.shapes()) { Text("Stop agent") } },
        dismissButton = { TextButton({ stopping = false }, ButtonDefaults.shapes()) { Text("Keep going") } },
        title = { Text("Stop this agent?") }, text = { Text("It keeps what it has done so far. Send it a message to carry on.") },
    )
}

@Composable
private fun NewThreadScreen(ui: Ui, actions: Actions, modifier: Modifier) = Column(modifier.verticalScroll(rememberScrollState()).padding(bottom = 28.dp), Arrangement.spacedBy(16.dp)) {
    var message by rememberSaveable { mutableStateOf("") }
    var picked by rememberSaveable { mutableStateOf<String?>(null) }
    var open by remember { mutableStateOf(false) }
    val project = ui.projects?.firstOrNull { it.id == picked }
    Row(verticalAlignment = Alignment.CenterVertically) { Back("New thread", actions) }
    ui.error?.let { Problem(it) }
    if (ui.projects == null) {
        if (ui.error == null) Loading("Loading your projects")
        return@Column
    }
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Heading("Project")
        Box {
            Quiet(project?.title ?: "Choose a project") { open = true }
            DropdownMenu(open, { open = false }, shape = MaterialTheme.shapes.large) {
                ui.projects.forEach { p -> DropdownMenuItem({ Text(p.title) }, { open = false; picked = p.id }) }
            }
        }
    }
    OutlinedTextField(
        message, { message = it }, Modifier.fillMaxWidth(), label = { Text("What should it do?") }, minLines = 4, enabled = !ui.starting,
        shape = MaterialTheme.shapes.large, keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences),
    )
    if (ui.starting) Loading("Starting") else Big("Start thread", enabled = project != null && message.isNotBlank()) { project?.let { actions.startThread(it, message) } }
    Hint("It uses the project's default model in T3, or the one you last used. You'll follow it straight away.")
}

@Composable
fun RecapScreen(r: Recap, ui: Ui, actions: Actions, modifier: Modifier) = Column(modifier) {
    Column(Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(vertical = 24.dp), Arrangement.spacedBy(20.dp)) {
        Text("Welcome back", Modifier.semantics { heading() }, style = MaterialTheme.typography.displaySmallEmphasized)
        Hint(if (ui.asides) Wry.recap(r.minutes, r.checkIns) else "${r.minutes} min, ${r.checkIns} check-ins")
        val (needs, rest) = r.threads.partition { it.needs != null }
        RecapPart("Needs you", needs, { it.needs.orEmpty() }, actions)
        RecapPart("Finished", rest.filter { !it.working && it.news != null }, { it.news.orEmpty() }, actions)
        RecapPart("Still working", rest.filter { it.working }, { it.news ?: "Nothing finished yet" }, actions)
        RecapPart("Nothing new", rest.filter { !it.working && it.news == null }, { "No news on this walk" }, actions)
        if (r.unsent.isNotEmpty()) Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Heading("Not sent")
            r.unsent.forEach {
                Hint(it.title, Modifier.fillMaxWidth(), TextAlign.End)
                SelectionContainer { Bubble(it.text, mine = true) }
            }
        }
        if (r.sent.isNotEmpty()) Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Heading("What you sent")
            r.sent.forEach {
                Hint(it.title, Modifier.fillMaxWidth(), TextAlign.End)
                Bubble(it.text, mine = true)
            }
        }
    }
    Big("Done", onClick = actions::closeRecap)
    Spacer(Modifier.height(16.dp))
}

@Composable
private fun RecapPart(title: String, all: List<Recap.Item>, detail: (Recap.Item) -> String, actions: Actions) {
    if (all.isEmpty()) return
    Column(verticalArrangement = Arrangement.spacedBy(ListItemDefaults.SegmentedGap)) {
        Heading(title)
        all.forEachIndexed { i, t ->
            SegmentedListItem(
                { actions.open(Page.Thread(t.id, t.title)) }, ListItemDefaults.segmentedShapes(i, all.size), colors = rowColours(), supportingContent = { Text(detail(t)) },
            ) { Text(t.title) }
        }
    }
}

@Composable
private fun Options(ui: Ui, actions: Actions) = Column(verticalArrangement = Arrangement.spacedBy(28.dp)) {
    VoiceChoice(ui, actions)
    Pick("Speed", listOf(.85f, 1f, 1.2f, 1.4f), ui.speed, { when (it) { .85f -> "Slow"; 1f -> "Normal"; 1.2f -> "Fast"; else -> "Faster" } }, actions::setSpeed)
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Pick("Wait while I think", listOf(1_600L, 2_500L, 4_000L), ui.pauseMs, { when (it) { 1_600L -> "Briefly"; 2_500L -> "Normal"; else -> "Longer" } }, actions::setPause)
        Hint("How long you can pause before it takes your turn as finished. Pressing the button sends what you've said straight away.")
    }
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Pick("Roundup", listOf(0, 5, 10, 20, 30), ui.roundup, { if (it == 0) "Off" else "$it min" }, actions::setRoundup)
        if (ui.asides) Hint(Wry.roundup(ui.roundup))
    }
    Toggles(
        Toggle("Tell me when an agent finishes", "Questions always come straight away", ui.speakWhenFinished, actions::setSpeakWhenFinished),
        Toggle("Buzz", "Three long means an agent needs you, two short means one finished", ui.buzz, actions::setBuzz),
        Toggle("Only speak through headphones", "Never use the phone's speaker", ui.headphonesOnly, actions::setHeadphonesOnly),
        Toggle("Dry remarks", "T3 Talkie may comment on your life choices", ui.asides, actions::setAsides),
    )
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Heading("Between walks")
        Toggles(Toggle("Notify me without a walk", "Checks the threads you follow about every 15 minutes", ui.between, actions::setBetween))
        Pick("Morning catch-up", listOf(-1, 7, 8, 9), ui.morning, { if (it < 0) "Off" else "$it am" }, actions::setMorning)
        Hint("If there's news, a notification offers a two-minute summary of all your threads.")
    }
    Quiet("Notification settings", actions::notificationSettings)
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Pick("Microphone", MicChoice.entries, ui.mic, { it.name }, actions::setMic)
        Quiet("Test my headphones", actions::testHeadphones)
        ui.testResult?.let { Text(it, color = MaterialTheme.colorScheme.primary) }
    }
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Pick("Play/pause button talks", PressMode.entries, ui.press, { if (it == PressMode.Smart) "After it speaks" else "Never" }, actions::setPress)
        Hint("Works for 15 seconds after T3 Talkie speaks, or 10 minutes while a question waits. The rest of the time it controls your music.")
        Hint("To talk at any time by holding the button, make T3 Talkie your phone's digital assistant. Then choose it for headset presses, with Always. Not every headset supports this.")
        Quiet("1. Open assistant settings", actions::openAssistantSettings)
        Quiet("2. Choose for headset presses", actions::chooseLongPress)
    }
    PalettePick(ui.palette, actions::setPalette)
    Pick("Theme", Brightness.entries, ui.brightness, { it.name }, actions::setBrightness)
    if (ui.canAddTile) Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Heading("Quick Settings")
        Hint("Start and stop a walk from the panel you swipe down.")
        Quiet("Add the tile", actions::addTile)
    }
    var open by remember { mutableStateOf(false) }
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Heading("Voice model")
        Hint("Writes what you hear, in its own T3 thread. Small models answer fastest.")
        Box {
            Quiet(ui.model?.label ?: "None available") { open = true }
            DropdownMenu(open, { open = false }, shape = MaterialTheme.shapes.large) {
                ui.models.forEach { m -> DropdownMenuItem({ Text(m.label) }, { open = false; actions.setModel(m) }) }
            }
        }
    }
    OutlinedButton(actions::signOut, ButtonDefaults.shapes(), Modifier.heightIn(min = 48.dp)) { Text("Sign out of T3") }
}

@Composable
private fun VoiceChoice(ui: Ui, actions: Actions) = Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
    Heading("Voice")
    when {
        ui.voiceProgress != null -> {
            Hint("Downloading, ${(ui.voiceProgress * 100).toInt()}%. Keep T3 Talkie open.")
            LinearWavyProgressIndicator({ ui.voiceProgress }, Modifier.fillMaxWidth())
            Quiet("Cancel download", actions::cancelVoice)
        }
        !ui.voiceReady -> {
            Hint("It's using your phone's basic voice. The natural one runs on your phone and works offline.")
            Quiet("Get the natural voice (145 MB)", actions::getVoice)
        }
        else -> {
            Hint("Tap to hear one")
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                (NaturalVoice.NAMES.indices + -1).forEach { v ->
                    ToggleButton(ui.voice == v, { actions.pickVoice(v) }, Modifier.heightIn(min = 48.dp)) { Text(NaturalVoice.NAMES.getOrElse(v) { "Basic" }) }
                }
            }
        }
    }
    ui.voiceError?.let { Problem(it) }
}
