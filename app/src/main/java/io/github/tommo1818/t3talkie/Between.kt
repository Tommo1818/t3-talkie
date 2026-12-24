package io.github.tommo1818.t3talkie

import android.content.Context
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.ListenableWorker
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import io.github.tommo1818.t3talkie.core.Alert
import io.github.tommo1818.t3talkie.core.Outbox
import io.github.tommo1818.t3talkie.core.SignedOutException
import io.github.tommo1818.t3talkie.core.T3Client
import io.github.tommo1818.t3talkie.core.Tap
import io.github.tommo1818.t3talkie.core.Threads
import io.github.tommo1818.t3talkie.core.Unsent
import io.github.tommo1818.t3talkie.core.Walk
import io.github.tommo1818.t3talkie.core.Watch
import io.github.tommo1818.t3talkie.core.marksToJson
import io.github.tommo1818.t3talkie.core.parseMarks
import kotlinx.coroutines.CancellationException
import java.time.Duration
import java.time.ZonedDateTime
import java.util.concurrent.TimeUnit

/** What T3 Talkie does while there is no walk. */
object Between {
    private const val WATCH = "watch"
    private const val SEND = "send"
    private const val MORNING = "morning"
    private val online = Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build()

    /** Matches the background work to the settings. During a walk it also runs, to notice if Android closes the walk. */
    fun arrange(c: Context, walking: Boolean = WalkService.running.value != null) {
        val work = WorkManager.getInstance(c)
        val store = c.store
        if (store.token != null && (store.between || walking)) {
            // Fifteen minutes is the shortest Android allows.
            work.enqueueUniquePeriodicWork(WATCH, ExistingPeriodicWorkPolicy.KEEP, PeriodicWorkRequestBuilder<WatchWorker>(15, TimeUnit.MINUTES).setConstraints(Constraints.NONE).build())
        } else {
            work.cancelUniqueWork(WATCH)
        }
        if (store.token != null && store.unsent.isNotEmpty() && !walking) send(c)
    }

    /** Sends what is waiting as soon as there is a network. */
    fun send(c: Context) = WorkManager.getInstance(c).enqueueUniqueWork(
        SEND, ExistingWorkPolicy.APPEND_OR_REPLACE,
        OneTimeWorkRequestBuilder<SendWorker>().setConstraints(online).setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 30, TimeUnit.SECONDS).build(),
    ).let {}

    fun setMorning(c: Context, replace: Boolean = true) {
        val hour = c.store.morning
        val work = WorkManager.getInstance(c)
        if (hour < 0) return work.cancelUniqueWork(MORNING).let {}
        work.enqueueUniqueWork(
            MORNING, if (replace) ExistingWorkPolicy.REPLACE else ExistingWorkPolicy.APPEND_OR_REPLACE,
            OneTimeWorkRequestBuilder<MorningWorker>().setInitialDelay(untilNext(hour, ZonedDateTime.now())).setConstraints(online).build(),
        )
    }

    fun untilNext(hour: Int, now: ZonedDateTime): Duration {
        val today = now.toLocalDate().atTime(hour, 0).atZone(now.zone)
        return Duration.between(now, if (today.isAfter(now)) today else now.toLocalDate().plusDays(1).atTime(hour, 0).atZone(now.zone))
    }

    /** An answer or reply from a notification that has outlived its walk. */
    fun tap(c: Context, t: Tap) {
        val thread = t.threadId?.ifBlank { null } ?: return
        if (t.text.isBlank() && t.picks.isEmpty()) return
        val label = c.store.titles[thread] ?: "a thread"
        Outbox(c.store).add(
            Unsent(thread, label, t.text.trim(), System.currentTimeMillis(), requestId = t.requestId, questionId = t.questionId, picks = t.picks),
        )
        Notices(c, c.store).clear(t.requestId ?: "update $thread")
        send(c)
    }

    /** If the last walk was cut off, says so and keeps its recap. Returns true if it was. */
    fun rescue(c: Context, tell: Boolean = true): Boolean {
        val live = c.store.live ?: return false
        if (WalkService.running.value != null) return false
        c.store.recap = live
        c.store.live = null
        if (tell) Notices(c, c.store).alert(Alert(Alert.Kind.Problem, Walk.ENDED, "Your walk was cut off", "Android closed T3 Talkie. Tap to see what happened up to then, and to start again."))
        arrange(c)
        return true
    }
}

private suspend fun CoroutineWorker.withT3(block: suspend (Threads, Notices) -> ListenableWorker.Result): ListenableWorker.Result {
    val c = applicationContext
    val address = c.store.address
    val token = c.store.token
    if (address == null || token == null) return ListenableWorker.Result.success()
    val notices = Notices(c, c.store, walking = false)
    return try {
        block(Threads(T3Client(address, token)), notices)
    } catch (e: CancellationException) {
        throw e
    } catch (e: SignedOutException) {
        c.store.token = null
        Between.arrange(c)
        notices.alert(Alert(Alert.Kind.Problem, Walk.ENDED, "Signed out of T3", "Open T3 Talkie to sign in again."))
        ListenableWorker.Result.success()
    } catch (_: Exception) {
        // The next round is soon enough.
        ListenableWorker.Result.success()
    }
}

class WatchWorker(c: Context, p: WorkerParameters) : CoroutineWorker(c, p) {
    override suspend fun doWork(): Result {
        val c = applicationContext
        if (WalkService.running.value != null) return Result.success()
        Between.rescue(c)
        if (!c.store.between) return Result.success()
        return withT3 { threads, notices ->
            val outbox = Outbox(c.store)
            val marks = Watch(threads, notices, c.store.speakWhenFinished).check(c.store.threadIds, parseMarks(c.store.marks), outbox::holds)
            // A walk may have started meanwhile, and it knows better.
            if (WalkService.running.value == null) c.store.marks = marksToJson(marks)
            Result.success()
        }
    }
}

class SendWorker(c: Context, p: WorkerParameters) : CoroutineWorker(c, p) {
    override suspend fun doWork(): Result = withT3 { threads, notices ->
        Outbox(applicationContext.store).flush(threads) { u, e ->
            if (e != null) notices.alert(Alert(Alert.Kind.Problem, "update ${u.threadId}", "${u.title} didn't take your ${if (u.requestId == null) "message" else "answer"}", "${u.text}\n${e.message.orEmpty()}".trim(), replyTo = u.threadId, threadId = u.threadId))
        }
        if (applicationContext.store.unsent.isEmpty()) Result.success() else Result.retry()
    }
}

class MorningWorker(c: Context, p: WorkerParameters) : CoroutineWorker(c, p) {
    override suspend fun doWork(): Result {
        val c = applicationContext
        val r = withT3 { threads, notices ->
            val since = c.store.caughtUpAt.takeIf { it > 0 } ?: (System.currentTimeMillis() - 24 * 60 * 60_000L)
            val moved = threads.list().filter { it.id != c.store.hostThread && (it.updatedAt > since || it.waiting) }
            if (moved.isNotEmpty() && WalkService.running.value == null) {
                val waiting = moved.count { it.waiting }
                notices.morning(
                    (if (moved.size == 1) "1 thread has news" else "${moved.size} threads have news") +
                        when (waiting) { 0 -> "."; 1 -> ", and 1 needs you."; else -> ", and $waiting need you." } + " Tap to hear it.",
                )
            }
            Result.success()
        }
        Between.setMorning(c, replace = false)
        return r
    }
}
