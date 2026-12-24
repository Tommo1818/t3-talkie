@file:OptIn(ExperimentalMaterial3ExpressiveApi::class, ExperimentalLayoutApi::class)

package io.github.tommo1818.t3talkie

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectableGroup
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
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import io.github.tommo1818.t3talkie.core.Line
import io.github.tommo1818.t3talkie.core.Open
import io.github.tommo1818.t3talkie.core.Phase
import io.github.tommo1818.t3talkie.core.Recipient
import io.github.tommo1818.t3talkie.core.Tap
import io.github.tommo1818.t3talkie.core.Tell
import io.github.tommo1818.t3talkie.core.WalkState
import io.github.tommo1818.t3talkie.core.Wry

@Composable
fun TalkieScreen(ui: Ui, walk: WalkState?, actions: Actions) = TalkieTheme(ui.palette) {
    Surface(Modifier.fillMaxSize()) {
        Box(Modifier.fillMaxSize().safeDrawingPadding().imePadding(), contentAlignment = Alignment.TopCenter) {
            val column = Modifier.widthIn(max = 560.dp).fillMaxSize().padding(horizontal = 20.dp)
            if (ui.pages.isNotEmpty()) BackHandler(onBack = actions::back)
            else if (ui.recap != null && walk == null) BackHandler(onBack = actions::closeRecap)
            val top = ui.pages.lastOrNull()
            when {
                ui.signedIn && top != null -> PageScreen(top, ui, actions, column)
                ui.recap != null && walk == null -> RecapScreen(ui.recap, ui, actions, column)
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
    val colours = MaterialTheme.colorScheme
    val type = MaterialTheme.typography
    Column(modifier.verticalScroll(rememberScrollState()).padding(vertical = 28.dp), verticalArrangement = Arrangement.spacedBy(20.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(16.dp)) {
            Box(Modifier.size(76.dp).clip(MaterialShapes.Cookie9Sided.toShape()).background(colours.primary), Alignment.Center) {
                Image(painterResource(R.drawable.ic_note), null, Modifier.size(40.dp), colorFilter = ColorFilter.tint(colours.onPrimary))
            }
            Column(Modifier.weight(1f)) {
                Text("T3 Talkie", Modifier.semantics { heading() }, style = type.displaySmallEmphasized)
                Text("Unofficial app for T3 Code", color = colours.onSurfaceVariant, style = type.titleMedium)
            }
        }
        Text("Do something else. Bring the problem with you.", color = colours.primary, style = type.headlineMediumEmphasized)
        Text("Hear what your T3 Code threads are doing, and answer them, while your hands are busy.", style = type.bodyLarge)
        Surface(Modifier.fillMaxWidth(), MaterialTheme.shapes.extraLarge, colours.surfaceContainer) {
            Column(Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text("On the computer that runs T3, type:")
                SelectionContainer {
                    Text(
                        "t3 mcp url", Modifier.fillMaxWidth().background(colours.secondaryContainer, MaterialTheme.shapes.medium).padding(16.dp),
                        color = colours.onSecondaryContainer, fontFamily = FontFamily.Monospace, style = type.titleMedium,
                    )
                }
                Hint("Or copy MCP URL from Settings, Sharing & access. If it says localhost, turn on T3 Connect first.")
                OutlinedTextField(
                    address, { address = it }, Modifier.fillMaxWidth(), label = { Text("T3 address") }, singleLine = true, enabled = ui.busy == null,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri, autoCorrectEnabled = false), shape = MaterialTheme.shapes.large,
                )
            }
        }
        ui.error?.let { Problem(it) }
        if (ui.busy == null) {
            Big("Sign in to T3", enabled = address.isNotBlank()) { actions.signIn(address) }
        } else {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                ContainedLoadingIndicator()
                Text(ui.busy, Modifier.weight(1f))
            }
            Quiet("Cancel sign-in", actions::cancelSignIn)
        }
        Hint("T3 will ask how much T3 Talkie may do. Threads run with their own permissions, so to talk to a full-access thread, choose Full access. With Read only you can listen but not reply.")
        Hint("Not made or endorsed by T3 Tools, or by anyone who has asked you to put your phone down.")
    }
}

@Composable
private fun SetupScreen(ui: Ui, actions: Actions, modifier: Modifier) = Column(modifier) {
    ThreadList(ui, actions, Modifier.weight(1f), {
        Text("Follow", Modifier.weight(1f).semantics { heading() }, style = MaterialTheme.typography.displaySmallEmphasized)
        Icon(R.drawable.ic_refresh, "Refresh", actions::refresh)
        Icon(R.drawable.ic_settings, "Settings") { actions.open(Page.Settings) }
    }) {
        Column(Modifier.padding(top = 24.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Kept(ui, actions)
            Pick("Tell me with", Tell.entries, ui.tell, { it.name }, actions::setTell)
            Hint(
                when (ui.tell) {
                    Tell.Voice -> "Speaks updates and questions. You can also answer questions on the lock screen."
                    Tell.Both -> "Speaks, and leaves a notification you can answer or reply to."
                    Tell.Notifications -> "Never speaks. It notifies you when an agent needs you or has news. You can still press Talk, and it replies in writing."
                },
            )
        }
    }
    Spacer(Modifier.height(12.dp))
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
        val ready = ui.chosen.isNotEmpty() && ui.model != null
        Box(Modifier.weight(1f)) { Big("Start", enabled = ready, onClick = actions::start) }
        if (ready) FilledTonalButton(actions::startCatchUp, ButtonDefaults.shapes(), Modifier.heightIn(min = ButtonDefaults.MediumContainerHeight)) { Text("Catch me up") }
    }
    Hint(
        if (ui.chosen.isEmpty()) "Choose at least one thread you can't leave alone" else "Start here, lock your phone, get on with something",
        Modifier.fillMaxWidth().padding(top = 8.dp, bottom = 16.dp), TextAlign.Center,
    )
}

/** What hasn't reached T3 yet, so that nothing waits unseen. */
@Composable
fun Kept(ui: Ui, actions: Actions) {
    if (ui.unsent.isEmpty() && ui.ramble == null) return
    Column(Modifier.padding(bottom = 16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Heading("Not sent yet")
        ui.unsent.forEach { u -> KeptCard("For ${u.title}, when T3 is back", u.text.ifBlank { "Your answer" }) { Quiet("Discard") { actions.discard(u.id) } } }
        ui.ramble?.let {
            KeptCard("Your ramble. T3 Talkie offers to finish it next time", it) {
                Quiet("Copy", actions::copyRamble)
                Quiet("Discard", actions::discardRamble)
            }
        }
    }
}

@Composable
private fun KeptCard(title: String, text: String, buttons: @Composable RowScope.() -> Unit) =
    Surface(Modifier.fillMaxWidth(), MaterialTheme.shapes.large, MaterialTheme.colorScheme.surfaceContainer) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(title, style = MaterialTheme.typography.labelLarge)
            Text(text, maxLines = 4, overflow = TextOverflow.Ellipsis)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), content = buttons)
        }
    }

/** Threads to follow. The box follows one, the arrow opens it. */
@Composable
fun ThreadList(ui: Ui, actions: Actions, modifier: Modifier, header: @Composable RowScope.() -> Unit, footer: @Composable () -> Unit = {}) {
    var all by rememberSaveable { mutableStateOf(false) }
    // Followed threads first, and few enough that what is below stays in reach.
    val sorted = ui.threads.sortedByDescending { it.id in ui.chosen }
    val shown = if (all) sorted else sorted.take(maxOf(6, ui.chosen.size))
    LazyColumn(modifier, contentPadding = PaddingValues(vertical = 20.dp), verticalArrangement = Arrangement.spacedBy(ListItemDefaults.SegmentedGap)) {
        item {
            Column(Modifier.padding(bottom = 12.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp), content = header)
                ui.error?.let { Problem(it) }
                if (ui.threads.isEmpty() && ui.error == null) Loading("Loading your threads")
            }
        }
        itemsIndexed(shown, key = { _, t -> t.id }) { i, t ->
            val on = t.id in ui.chosen
            val title = t.title.ifBlank { "Untitled" }
            SegmentedListItem(
                checked = on, onCheckedChange = { actions.toggleThread(t.id) }, shapes = ListItemDefaults.segmentedShapes(i, shown.size), modifier = Modifier.animateItem(),
                colors = rowColours(), leadingContent = { Checkbox(on, null) }, supportingContent = { Text(t.status) },
                trailingContent = { Icon(R.drawable.ic_next, "Open $title", quiet = true) { actions.open(Page.Thread(t.id, title)) } },
            ) { Text(title) }
        }
        item {
            FlowRow(Modifier.padding(top = 12.dp), Arrangement.spacedBy(8.dp), Arrangement.spacedBy(8.dp)) {
                Quiet("New thread") { actions.open(Page.NewThread) }
                if (shown.size < sorted.size) Quiet("Show all ${sorted.size} threads") { all = true }
            }
        }
        item { footer() }
    }
}

@Composable
private fun WalkScreen(walk: WalkState, ui: Ui, actions: Actions, modifier: Modifier) = BoxWithConstraints(modifier) {
    // With the keyboard up there's only room for the conversation and what is being typed.
    val typing = WindowInsets.isImeVisible
    val cardHeight = (maxHeight - if (typing) 200.dp else 460.dp).coerceIn(140.dp, 380.dp)
    WalkColumn(walk, ui, actions, typing, cardHeight)
}

@Composable
private fun WalkColumn(walk: WalkState, ui: Ui, actions: Actions, typing: Boolean, cardHeight: Dp) = Column(Modifier.fillMaxSize(), horizontalAlignment = Alignment.CenterHorizontally) {
    val colours = MaterialTheme.colorScheme
    val live = walk.phase == Phase.Listening
    if (!typing) {
        Spacer(Modifier.height(24.dp))
        TalkButton(
            if (live) "Done" else if (walk.phase == Phase.Speaking) "Cut in" else "Talk",
            when (walk.phase) {
                Phase.Listening -> MaterialShapes.SoftBurst
                Phase.Speaking -> MaterialShapes.Cookie12Sided
                Phase.Offline, Phase.SignedOut -> MaterialShapes.Circle
                else -> MaterialShapes.Cookie9Sided
            },
            live, small = walk.question != null, onClick = actions::talk,
        )
        Row(Modifier.padding(top = 12.dp).heightIn(min = 32.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            if (walk.phase == Phase.Connecting || walk.phase == Phase.Thinking) LoadingIndicator(Modifier.size(32.dp))
            Text(walk.phase.label, color = if (walk.phase == Phase.Offline) colours.error else colours.onSurfaceVariant, style = MaterialTheme.typography.titleMedium)
        }
    }
    walk.threads.filter { it.approval }.forEach { t ->
        Surface(Modifier.fillMaxWidth().padding(top = 8.dp), MaterialTheme.shapes.extraLarge, colours.tertiaryContainer) {
            Row(Modifier.padding(start = 16.dp, top = 8.dp, end = 8.dp, bottom = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                Text("${t.title} needs your approval", Modifier.weight(1f))
                t.link?.let { Button({ actions.openInT3(it) }, ButtonDefaults.shapes(), Modifier.heightIn(min = 48.dp)) { Text("Open in T3") } }
            }
        }
    }
    walk.question?.let { q -> key(q.requestId, q.questionId) { QuestionCard(q, cardHeight, actions::tap) } }
    LazyColumn(Modifier.weight(1f).fillMaxWidth(), reverseLayout = true, contentPadding = PaddingValues(vertical = 16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        items(walk.lines.asReversed()) { l ->
            when (l.who) {
                Line.Who.Host -> Bubble(l.text, mine = false)
                Line.Who.You -> Bubble(l.text, mine = true)
                Line.Who.Note -> Text(l.text, Modifier.padding(horizontal = 16.dp), colours.onSurfaceVariant, style = MaterialTheme.typography.bodySmall)
            }
        }
    }
    Composer(walk.recipients, actions::tap)
    if (!typing) {
        if (ui.asides) Hint(Wry.checkIns(walk.checkIns), Modifier.padding(bottom = 8.dp), TextAlign.Center)
        FlowRow(Modifier.padding(bottom = 12.dp), Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally), Arrangement.spacedBy(8.dp)) {
            if (ui.headphonesOnly) Quiet("Allow the speaker") { actions.setHeadphonesOnly(false) }
            // A question needs the room, and an answer, first.
            if (walk.question == null) {
                Quiet("Ramble", actions::ramble)
                Quiet("Catch me up", actions::catchUp)
            }
            Quiet("Threads") { actions.open(Page.Threads) }
            Quiet("Turn off", actions::stop)
        }
    }
}

/** Types an answer, or a message to any followed thread. */
@Composable
fun Composer(all: List<Recipient>, send: (Tap) -> Unit) {
    var text by rememberSaveable { mutableStateOf("") }
    var picked by remember { mutableStateOf<Tap?>(null) }
    // Whoever it was for when the user started stays the one, even if a question arrives half-way.
    val to = if (picked == null) all.firstOrNull() else all.firstOrNull { it.to == picked }
    if (all.isEmpty() && text.isEmpty()) return
    Column(Modifier.fillMaxWidth().padding(bottom = 12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        if (all.size > 1 || to == null) Row(Modifier.horizontalScroll(rememberScrollState()).selectableGroup(), Arrangement.spacedBy(8.dp)) {
            all.forEach { r ->
                ToggleButton(r == to, { picked = r.to }, Modifier.heightIn(min = 48.dp).semantics { role = Role.RadioButton }) { Text(r.label, maxLines = 1) }
            }
        }
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            TextField(
                text, { if (text.isEmpty()) picked = to?.to; text = it }, Modifier.weight(1f), maxLines = 4, shape = MaterialTheme.shapes.extraLarge,
                label = { Text(to?.label ?: if (all.isEmpty()) "Nobody can take this right now" else "Choose who this is for", maxLines = 1, overflow = TextOverflow.Ellipsis) },
                keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences),
                colors = TextFieldDefaults.colors(
                    focusedContainerColor = MaterialTheme.colorScheme.surfaceContainerHigh, unfocusedContainerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
                    focusedIndicatorColor = Color.Transparent, unfocusedIndicatorColor = Color.Transparent,
                ),
            )
            if (text.isNotBlank()) Button(
                { to?.let { send(it.to.copy(text = text)); text = ""; picked = null } }, ButtonDefaults.shapes(), Modifier.heightIn(min = 56.dp), enabled = to != null,
            ) { Text("Send") }
        }
    }
}

@Composable
fun Bubble(text: String, mine: Boolean) = Box(
    Modifier.fillMaxWidth().padding(start = if (mine) 48.dp else 0.dp, end = if (mine) 0.dp else 48.dp),
    contentAlignment = if (mine) Alignment.CenterEnd else Alignment.CenterStart,
) {
    val colours = MaterialTheme.colorScheme
    Surface(
        shape = RoundedCornerShape(20.dp, 20.dp, if (mine) 4.dp else 20.dp, if (mine) 20.dp else 4.dp),
        color = if (mine) colours.primaryContainer else colours.surfaceContainerHigh,
    ) { Text(text, Modifier.padding(horizontal = 16.dp, vertical = 10.dp), style = MaterialTheme.typography.bodyLarge) }
}

@Composable
fun QuestionCard(q: Open, maxHeight: Dp, tap: (Tap) -> Unit) {
    var picks by remember { mutableStateOf(emptyList<Int>()) }
    fun send(t: Tap) = tap(t.copy(requestId = q.requestId, questionId = q.questionId))
    Surface(Modifier.fillMaxWidth().padding(top = 12.dp).heightIn(max = maxHeight), MaterialTheme.shapes.extraLarge, MaterialTheme.colorScheme.tertiaryContainer) {
        Column(Modifier.verticalScroll(rememberScrollState()).padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text(
                "${q.threadTitle} is waiting for your answer" + if (q.more > 0) ", and ${q.more} more" else "",
                style = MaterialTheme.typography.labelLarge,
            )
            Text(q.text, style = MaterialTheme.typography.titleLargeEmphasized)
            Column(verticalArrangement = Arrangement.spacedBy(ListItemDefaults.SegmentedGap)) {
                q.options.forEachIndexed { i, o ->
                    val on = i in picks
                    val shapes = ListItemDefaults.segmentedShapes(i, q.options.size)
                    if (q.multi) SegmentedListItem(checked = on, onCheckedChange = { picks = if (on) picks - i else (picks + i).sorted() }, shapes = shapes, leadingContent = { Checkbox(on, null) }) { Text(o) }
                    else SegmentedListItem({ send(Tap(picks = listOf(i))) }, shapes) { Text(o) }
                }
            }
            if (picks.isNotEmpty()) Big("Send ${picks.size} chosen") { send(Tap(picks = picks)) }
        }
    }
}
