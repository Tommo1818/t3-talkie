package io.github.tommo1818.t3talkie

import android.app.Notification
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.RemoteInput
import android.content.Intent
import android.os.Bundle
import android.os.VibratorManager
import android.service.quicksettings.Tile
import io.github.tommo1818.t3talkie.core.*
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class NoticesTest {
    private val app = RuntimeEnvironment.getApplication() as TalkieApp
    private val notices = Notices(app, app.store)
    private val manager = app.getSystemService(NotificationManager::class.java)
    private val open = Open("rq", "q", "Game", "Which colour?", listOf("Red", "Blue"))

    private fun Notification.names() = actions.orEmpty().map { it.title.toString() }
    private fun Notification.big() = extras.getCharSequence(Notification.EXTRA_BIG_TEXT).toString()
    private fun intent(p: PendingIntent): Intent = shadowOf(p).savedIntent
    private fun shown(key: String) = shadowOf(manager).getNotification(key, Notices.ID)

    @Test fun theCardAsksToBeALiveUpdate() {
        val n = notices.card(WalkState(Phase.Watching, working = 2))
        assertTrue(n.extras.getBoolean("android.requestPromotedOngoing"))
        assertEquals("2 busy", n.extras.getString("android.shortCriticalText"))
        assertTrue(n.flags and Notification.FLAG_ONGOING_EVENT != 0)
        assertEquals("Following your threads", n.extras.getString(Notification.EXTRA_TITLE))
        assertFalse(n.extras.getBoolean(Notification.EXTRA_COLORIZED))
        assertEquals(listOf("Talk", "End walk"), n.names())
        for (p in Phase.entries) for (q in listOf(null, open)) assertTrue((Notices.chip(WalkState(p, question = q)) ?: "").length <= 6)
    }

    @Test fun eachButtonSendsItsOwnAnswer() {
        val n = notices.card(WalkState(question = open))
        assertEquals(listOf("Red", "Blue", "Type"), n.names())
        assertEquals(listOf(Tap("rq", "q", listOf(0)), Tap("rq", "q", listOf(1))), n.actions.take(2).map { Notices.readTap(intent(it.actionIntent)) })
        val type = n.actions[2]
        assertTrue(type.isAuthenticationRequired)
        val filled = Intent(intent(type.actionIntent))
        RemoteInput.addResultsToIntent(type.remoteInputs, filled, Bundle().apply { putCharSequence("text", "Green") })
        assertEquals(Tap("rq", "q", text = "Green"), Notices.readTap(filled))
    }

    @Test fun theCardCanMessageTheLatestThread() {
        val s = WalkState(Phase.Watching, threads = listOf(Followed("a", "Shop"), Followed("b", "Game"), Followed("c", "Site", waiting = true)), latest = "b")
        val n = notices.card(s)
        assertEquals(listOf("Message", "Talk", "End walk"), n.names())
        assertEquals("Message Game", n.actions[0].remoteInputs.single().label)
        assertTrue(n.actions[0].isAuthenticationRequired)
        // News from another thread must not redirect what is being typed.
        val shop = notices.card(s.copy(latest = "a"))
        assertEquals("b", Notices.readTap(intent(n.actions[0].actionIntent)).threadId)
        assertEquals("a", Notices.readTap(intent(shop.actions[0].actionIntent)).threadId)
    }

    @Test fun longListsAreNumberedInstead() {
        val n = notices.card(WalkState(question = open.copy(options = listOf("A", "B", "C", "D"), more = 1)))
        assertEquals(listOf("Type", "Talk", "End walk"), n.names())
        assertEquals("Which colour?\n1. A\n2. B\n3. C\n4. D\n1 more waiting", n.big())
        val three = notices.card(WalkState(question = open.copy(options = listOf("A", "B", "C"))))
        assertEquals(listOf("A", "B", "Other"), three.names())
        assertEquals(listOf("C"), three.actions[2].remoteInputs.single().choices.map { it.toString() })
        assertEquals("Which colour?\n1. A\n2. B\n3. C", three.big())
        assertEquals(listOf("A", "B", "C"), notices.card(WalkState(question = open.copy(options = listOf("A", "B", "C"), custom = false))).names())
        assertEquals(listOf("Red", "Blue", "Talk"), notices.card(WalkState(question = open.copy(custom = false))).names())
    }

    @Test fun alertsGoToTheRightChannelAndCanBeReplied() {
        val a = Alert(Alert.Kind.Update, "update t", "Game", "Fixed.", replyTo = "t")
        app.store.tell = Tell.Notifications
        notices.alert(a)
        assertEquals("updates", shown("update t").channelId)
        assertEquals("t", Notices.readTap(intent(shown("update t").actions.single().actionIntent)).threadId)
        notices.alert(a.copy(kind = Alert.Kind.NeedsYou)); assertEquals("needs-you", shown("update t").channelId)
        app.store.tell = Tell.Both
        notices.alert(a); assertEquals("spoken", shown("update t").channelId)
        assertNull(manager.getNotificationChannel("spoken").sound)
        assertEquals(NotificationManager.IMPORTANCE_HIGH, manager.getNotificationChannel("needs-you").importance)
        notices.alert(Alert(Alert.Kind.Problem, Walk.ENDED, "Stopped", "Signed out"))
        notices.close()
        assertNull(shown("update t")); assertNotNull(shown(Walk.ENDED))
    }

    @Test fun approvalsOpenT3() {
        app.store.tell = Tell.Notifications
        notices.alert(Alert(Alert.Kind.NeedsYou, "approve t", "Game needs your approval", "Approve or refuse it in T3.", link = "https://app.t3.codes/threads/e/t"))
        assertEquals(listOf("Open in T3"), shown("approve t").names())
        assertEquals("https://app.t3.codes/threads/e/t", intent(shown("approve t").actions.single().actionIntent).dataString)
    }

    @Test fun theTwoBuzzesDifferAndCanBeTurnedOff() {
        val v = shadowOf(app.getSystemService(VibratorManager::class.java).defaultVibrator)
        notices.buzz(Buzz.Finished); val finished = v.pattern.toList()
        notices.buzz(Buzz.NeedsYou); val needs = v.pattern.toList()
        assertNotEquals(finished, needs)
        app.store.buzz = false
        notices.buzz(Buzz.Finished)
        assertEquals(needs, v.pattern.toList())
    }

    @Test fun leftoverButtonsAreHarmlessAfterAWalk() {
        for (action in listOf(Notices.TALK, Notices.TAP, Notices.STOP)) {
            val c = Robolectric.buildService(WalkService::class.java, Intent(action)).create().startCommand(0, 1)
            assertTrue(shadowOf(c.get()).isStoppedBySelf)
            c.destroy()
        }
    }

    @Test fun theTileOpensTheAppUntilAWalkCanStart() {
        val tile = Robolectric.buildService(WalkTile::class.java).create().get()
        tile.onStartListening()
        shadowOf(android.os.Looper.getMainLooper()).idle()
        assertEquals(Tile.STATE_INACTIVE, tile.qsTile.state)
        assertFalse(app.readyToWalk())
        val a = Robolectric.buildActivity(StartActivity::class.java).create().start().resume().get()
        assertTrue(a.isFinishing)
        assertEquals(MainActivity::class.java.name, shadowOf(a).nextStartedActivity.component!!.className)
        assertNull(shadowOf(app).nextStartedService)
    }

    @Test fun aQuestionCanBeAnsweredFromACarOrWatch() {
        app.store.tell = Tell.Both
        notices.alert(Alert(Alert.Kind.NeedsYou, "rq", "Game has a question", "Which colour?", question = open.copy(threadId = "t"), threadId = "t"))
        val n = shown("rq")
        assertTrue(n.extras.getString(Notification.EXTRA_TEMPLATE)!!.endsWith("MessagingStyle"))
        assertEquals(listOf("Red", "Blue", "Type"), n.names())
        assertEquals(Notification.Action.SEMANTIC_ACTION_REPLY, n.actions[2].semanticAction)
        assertEquals(1, androidx.core.app.NotificationCompat.getInvisibleActions(n).count { it.semanticAction == androidx.core.app.NotificationCompat.Action.SEMANTIC_ACTION_MARK_AS_READ })
        assertEquals(listOf("Red", "Blue", "Type", "Talk"), androidx.core.app.NotificationCompat.WearableExtender(n).actions.map { it.title.toString() })
        assertEquals("t", intent(n.contentIntent).getStringExtra("thread"))
    }

    @Test fun buttonsStillWorkAfterTheWalk() {
        app.store.titles = mapOf("t" to "Game")
        Notices(app, app.store, walking = false).alert(Alert(Alert.Kind.NeedsYou, "rq", "Game has a question", "Which colour?", question = open.copy(threadId = "t"), threadId = "t"))
        assertEquals(listOf("Red", "Blue", "Type"), shown("rq").names())
        val c = Robolectric.buildService(WalkService::class.java, intent(shown("rq").actions[1].actionIntent)).create().startCommand(0, 1)
        assertTrue(shadowOf(c.get()).isStoppedBySelf)
        c.destroy()
        val u = app.store.unsent.single()
        assertEquals(listOf("t", "Game", "rq", "q", listOf(1)), listOf(u.threadId, u.title, u.requestId, u.questionId, u.picks))
        assertNull(shown("rq"))
        val t3 = FakeT3().also { it.question = "rq" }
        kotlinx.coroutines.runBlocking { Outbox(app.store).flush(Threads(t3)) }
        assertEquals("Blue", t3.named("t3_pending_request").last().getJSONObject("answers").getString("q"))
        assertTrue(app.store.unsent.isEmpty())
    }

    @Test fun aWalkThatWasCutOffSaysSoAndKeepsItsRecap() {
        val r = Recap(0, 60_000, 2, listOf(Recap.Item("t", "Game")), emptyList(), listOf(Recap.Sent("Game", "Hi")))
        app.store.live = r
        val c = Robolectric.buildService(WalkService::class.java).create()
        // Android brings a closed service back with no intent.
        c.get().onStartCommand(null, 0, 1); c.destroy()
        assertEquals("Your walk was cut off", shown(Walk.ENDED).extras.getString(Notification.EXTRA_TITLE))
        assertEquals(r, app.store.recap); assertNull(app.store.live)
        assertFalse(Between.rescue(app))
    }

    @Test fun theMorningComesOnceADay() {
        val zone = java.time.ZoneId.of("Europe/London")
        fun at(h: Int, m: Int) = java.time.ZonedDateTime.of(2026, 12, 24, h, m, 0, 0, zone)
        assertEquals(30, Between.untilNext(8, at(7, 30)).toMinutes())
        assertEquals(24 * 60L, Between.untilNext(8, at(8, 0)).toMinutes())
        notices.morning("2 threads have news.")
        val i = intent(shown(Notices.CATCH_UP).contentIntent)
        assertEquals(StartActivity::class.java.name, i.component!!.className); assertEquals(Notices.CATCH_UP, i.action)
    }
}
