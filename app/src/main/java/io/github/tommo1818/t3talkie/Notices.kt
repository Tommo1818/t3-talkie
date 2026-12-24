package io.github.tommo1818.t3talkie

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.media.AudioAttributes
import android.net.Uri
import android.os.Build
import android.os.VibrationAttributes
import android.os.VibrationEffect
import android.os.VibratorManager
import androidx.core.app.NotificationCompat
import androidx.core.app.Person
import androidx.core.app.RemoteInput
import io.github.tommo1818.t3talkie.core.Alert
import io.github.tommo1818.t3talkie.core.Buzz
import io.github.tommo1818.t3talkie.core.Line
import io.github.tommo1818.t3talkie.core.Open
import io.github.tommo1818.t3talkie.core.Phase
import io.github.tommo1818.t3talkie.core.Signals
import io.github.tommo1818.t3talkie.core.Tap
import io.github.tommo1818.t3talkie.core.Tell
import io.github.tommo1818.t3talkie.core.Walk
import io.github.tommo1818.t3talkie.core.WalkState

/** Everything T3 Talkie puts in the notification shade, the status bar and your pocket. */
class Notices(private val context: Context, private val store: Store, private val walking: Boolean = true) : Signals {
    private val manager = context.getSystemService(NotificationManager::class.java)
    private val shown = mutableSetOf<String>()

    init {
        // The app buzzes by itself, so that its patterns also work when it speaks instead of notifying.
        fun channel(id: String, name: String, importance: Int, sound: Boolean = true) = NotificationChannel(id, name, importance).apply {
            enableVibration(false)
            if (!sound) setSound(null, null)
        }
        manager.createNotificationChannels(
            listOf(
                channel(WALK, "While it's on", NotificationManager.IMPORTANCE_LOW),
                channel(NEEDS_YOU, "Needs you", NotificationManager.IMPORTANCE_HIGH),
                channel(UPDATES, "Updates", NotificationManager.IMPORTANCE_DEFAULT),
                channel(SPOKEN, "Spoken aloud, or in reply to you", NotificationManager.IMPORTANCE_HIGH, sound = false),
            ),
        )
    }

    // ---- The walk itself ----

    fun card(s: WalkState): Notification {
        val q = s.question
        val b = base(WALK)
            .setContentTitle(if (q != null) "${q.threadTitle} asks" else s.phase.label)
            .setOngoing(true).setOnlyAlertOnce(true).setCategory(Notification.CATEGORY_SERVICE)
            .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
        text(b, if (q != null) body(q) else s.lines.lastOrNull { it.who == Line.Who.Host }?.text)
        // Up to three buttons fit. The app has the rest.
        val actions = (if (q != null) answers(q) else listOfNotNull(message(s))) + action("Talk", TALK) + action("Turn off", STOP)
        actions.take(3).forEach(b::addAction)
        // Asks Android 16 and later to show this as a Live Update, with a chip in the status bar.
        b.extras.putBoolean("android.requestPromotedOngoing", true)
        b.extras.putString("android.shortCriticalText", chip(s))
        return b.build()
    }

    /** A message can't say who it is for from here, so the box names one thread and the button stays tied to it. */
    private fun message(s: WalkState) = s.recipients.firstOrNull()?.let { typed("Message", it.label, tap("message/${it.to.threadId}", it.to, typed = true)) }

    fun update(s: WalkState) = manager.notify(ID, card(s))

    // ---- Alerts ----

    override fun alert(a: Alert) {
        // The app shows these too, so don't say them twice.
        if ((a.key == Walk.REPLY || a.key == Walk.CAUGHT_UP) && MainActivity.onScreen) return
        val channel = when {
            // It comes while the microphone may be open.
            a.key == Walk.REPLY -> SPOKEN
            walking && store.tell == Tell.Both -> SPOKEN
            a.kind == Alert.Kind.Update -> UPDATES
            else -> NEEDS_YOU
        }
        val b = base(channel, a.threadId).setContentTitle(a.title).setAutoCancel(true)
            .setCategory(if (a.kind == Alert.Kind.Problem) Notification.CATEGORY_ERROR else Notification.CATEGORY_MESSAGE)
        val q = a.question
        val body = if (q != null) body(q) else a.text
        val reply = a.replyTo?.let { typed("Reply", "Message ${a.title}", tap("reply/$it", Tap(threadId = it), typed = true)) }
        val talk = if (walking) listOf(action("Talk", TALK)) else emptyList()
        val shownActions = if (q != null) (answers(q) + talk).take(3) else listOfNotNull(reply)
        shownActions.forEach(b::addAction)
        text(b, body)
        if (q != null || reply != null) {
            // As a message, a car can read it out and take a spoken reply.
            val agent = Person.Builder().setName(q?.threadTitle ?: a.title).setKey(a.threadId ?: a.key).setBot(true).build()
            b.setStyle(NotificationCompat.MessagingStyle(Person.Builder().setName("You").build()).addMessage(body, System.currentTimeMillis(), agent))
            b.addInvisibleAction(
                NotificationCompat.Action.Builder(0, "Mark as read", service(READ, "read/${a.key}") { putExtra("key", a.key) })
                    .setSemanticAction(NotificationCompat.Action.SEMANTIC_ACTION_MARK_AS_READ).setShowsUserInterface(false).build(),
            )
            // A watch has room for every button.
            b.extend(NotificationCompat.WearableExtender().addActions((if (q != null) answers(q) else shownActions) + talk))
        }
        a.link?.let {
            val open = PendingIntent.getActivity(context, 0, Intent(Intent.ACTION_VIEW, Uri.parse(it)), PendingIntent.FLAG_IMMUTABLE)
            b.setContentIntent(open).addAction(NotificationCompat.Action.Builder(0, "Open in T3", open).build())
        }
        shown += a.key
        manager.notify(a.key, ID, b.build())
    }

    /** Tapping it starts a walk that opens with the catch-up. */
    fun morning(text: String) {
        val start = Intent(context, StartActivity::class.java).setAction(CATCH_UP).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        val b = base(UPDATES).setContentTitle("Your catch-up is ready").setAutoCancel(true)
            .setContentIntent(PendingIntent.getActivity(context, 0, start, PendingIntent.FLAG_IMMUTABLE))
        text(b, text)
        manager.notify(CATCH_UP, ID, b.build())
    }

    override fun clear(key: String) {
        shown -= key
        manager.cancel(key, ID)
    }

    /** The buttons stop working with the walk, so take them away. */
    fun close() = shown.filter { it != Walk.ENDED && it != Walk.CAUGHT_UP }.forEach(::clear)

    override fun buzz(b: Buzz) {
        if (!store.buzz) return
        val effect = VibrationEffect.createWaveform(if (b == Buzz.NeedsYou) NEEDS_YOU_BUZZ else FINISHED_BUZZ, -1)
        val vibrator = context.getSystemService(VibratorManager::class.java).defaultVibrator
        // As a notification, it follows the phone's own silent and Do Not Disturb settings.
        if (Build.VERSION.SDK_INT >= 33) {
            vibrator.vibrate(effect, VibrationAttributes.createForUsage(VibrationAttributes.USAGE_NOTIFICATION))
        } else {
            @Suppress("DEPRECATION")
            vibrator.vibrate(effect, AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_NOTIFICATION).build())
        }
    }

    // ---- Parts ----

    private fun base(channel: String, thread: String? = null) = NotificationCompat.Builder(context, channel).setSmallIcon(R.drawable.ic_note)
        .setColor(store.palette.accent(context))
        .setContentIntent(
            PendingIntent.getActivity(
                context, 0,
                Intent(context, MainActivity::class.java).apply { if (thread != null) setAction(OPEN).setData(Uri.fromParts("t3talkie", "thread/$thread", null)).putExtra("thread", thread) },
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
            ),
        )

    private fun text(b: NotificationCompat.Builder, text: String?) {
        if (!text.isNullOrBlank()) b.setContentText(text).setStyle(NotificationCompat.BigTextStyle().bigText(text))
    }

    private fun buttons(q: Open) = !q.multi && q.options.size in 1..3

    /** Android shows three buttons, so a third option gives up its own to leave room for typing. */
    private fun crowded(q: Open) = buttons(q) && q.custom && q.options.size == 3

    private fun body(q: Open) = buildString {
        append(q.text)
        if (!buttons(q) || crowded(q)) q.options.forEachIndexed { i, o -> append("\n${i + 1}. $o") }
        if (q.more > 0) append("\n${q.more} more waiting")
    }

    private fun answers(q: Open): List<NotificationCompat.Action> {
        val at = "${q.requestId}/${q.questionId}"
        val tap = Tap(q.requestId, q.questionId, threadId = q.threadId.ifBlank { null })
        val shown = if (crowded(q)) q.options.take(2) else q.options
        return (if (buttons(q)) shown.mapIndexed { i, o ->
            NotificationCompat.Action.Builder(0, short(o), tap("$at/$i", tap.copy(picks = listOf(i)))).build()
        } else emptyList()) + (
            if (q.custom || q.options.isNotEmpty() && !buttons(q)) listOf(
                typed(if (crowded(q)) "Other" else "Type", "Your answer", tap("$at/typed", tap, typed = true), if (crowded(q)) q.options.drop(2) else emptyList()),
            ) else emptyList()
        )
    }

    private fun short(s: String) = if (s.length <= 28) s else s.take(27).trimEnd() + "…"

    private fun typed(name: String, hint: String, to: PendingIntent, choices: List<String> = emptyList()) = NotificationCompat.Action.Builder(0, name, to)
        .addRemoteInput(RemoteInput.Builder(TEXT).setLabel(hint).setChoices(choices.toTypedArray<CharSequence>()).build())
        .setSemanticAction(NotificationCompat.Action.SEMANTIC_ACTION_REPLY).setShowsUserInterface(false).setAllowGeneratedReplies(false)
        // Free text can tell an agent to do anything, so not from a locked phone.
        .setAuthenticationRequired(true).build()

    private fun action(name: String, action: String) = NotificationCompat.Action.Builder(
        0, name, PendingIntent.getService(context, 0, Intent(context, WalkService::class.java).setAction(action), PendingIntent.FLAG_IMMUTABLE),
    ).build()

    private fun tap(at: String, t: Tap, typed: Boolean = false): PendingIntent = service(TAP, at, typed) {
        putExtra("request", t.requestId).putExtra("question", t.questionId).putExtra("picks", t.picks.toIntArray()).putExtra("thread", t.threadId)
    }

    private fun service(action: String, at: String, typed: Boolean = false, extras: Intent.() -> Unit): PendingIntent = PendingIntent.getService(
        context, 0,
        // Android tells pending intents apart by their address, not by their extras.
        Intent(context, WalkService::class.java).setAction(action).setData(Uri.fromParts("t3talkie", at, null)).apply(extras),
        // Android writes typed text into the intent, so that one has to be changeable.
        PendingIntent.FLAG_UPDATE_CURRENT or if (typed) PendingIntent.FLAG_MUTABLE else PendingIntent.FLAG_IMMUTABLE,
    )

    companion object {
        const val ID = 1
        const val START = "start"
        const val STOP = "stop"
        const val TALK = "talk"
        const val TAP = "tap"
        const val READ = "read"
        const val OPEN = "open"
        const val CATCH_UP = "catch-up"
        private const val TEXT = "text"
        private const val WALK = "walk"
        private const val NEEDS_YOU = "needs-you"
        private const val UPDATES = "updates"
        private const val SPOKEN = "spoken"
        /** Three long pulses for "needs you", two short ones for "finished": easy to tell apart through a pocket. */
        private val NEEDS_YOU_BUZZ = longArrayOf(0, 350, 150, 350, 150, 350)
        private val FINISHED_BUZZ = longArrayOf(0, 80, 100, 80)

        /** Android only promises room for six characters. */
        fun chip(s: WalkState): String? = when {
            s.phase == Phase.Listening -> "Listen"
            s.question != null -> "Reply?"
            s.phase == Phase.Offline -> "No T3"
            s.phase == Phase.Speaking -> "Speak"
            s.phase == Phase.Watching -> if (s.working == 0) "Idle" else "${minOf(s.working, 9)} busy"
            else -> null
        }

        fun readTap(i: Intent) = Tap(
            i.getStringExtra("request"), i.getStringExtra("question"), i.getIntArrayExtra("picks")?.toList().orEmpty(),
            RemoteInput.getResultsFromIntent(i)?.getCharSequence(TEXT)?.toString().orEmpty(), i.getStringExtra("thread"),
        )
    }
}
