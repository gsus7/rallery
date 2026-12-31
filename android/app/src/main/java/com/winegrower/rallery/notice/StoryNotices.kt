package com.winegrower.rallery.notice

import android.annotation.SuppressLint
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.job.JobInfo
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.app.job.JobService
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.graphics.drawable.toBitmap
import coil.imageLoader
import coil.request.ImageRequest
import coil.size.Scale
import com.winegrower.rallery.MainActivity
import com.winegrower.rallery.R
import com.winegrower.rallery.core.MediaRepository
import com.winegrower.rallery.core.StoryItem
import com.winegrower.rallery.core.counted
import com.winegrower.rallery.core.hasAllFilesAccess
import com.winegrower.rallery.core.parseStories
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.time.Duration
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZonedDateTime

/** Tells about a story once a day at most, also while the app is closed. Off until the user turns it on. */
class StoryNotices(private val context: Context) {
    private val prefs = context.getSharedPreferences("story_notices", Context.MODE_PRIVATE)
    private val jobs = context.getSystemService(JobScheduler::class.java)

    val enabled: Boolean get() = prefs.getBoolean("enabled", false)
    val time: LocalTime get() = LocalTime.ofSecondOfDay(prefs.getInt("minutes", 10 * 60) * 60L)
    /** Whether the user was asked about them already. */
    val offered: Boolean get() = prefs.getBoolean("offered", false)
    /** The system lets them through. */
    val allowed: Boolean
        get() = NotificationManagerCompat.from(context).areNotificationsEnabled() &&
            context.getSystemService(NotificationManager::class.java).getNotificationChannel(CHANNEL)?.importance != NotificationManager.IMPORTANCE_NONE

    fun set(enabled: Boolean, time: LocalTime = this.time) {
        prefs.edit().putBoolean("offered", true).putBoolean("enabled", enabled).putInt("minutes", time.toSecondOfDay() / 60).apply()
        JOBS.forEach(jobs::cancel)
        if (enabled) schedule(JOBS[0])
    }

    /** The system forgets the plan when the app is stopped by force, and keeps the old moment when the clock or the time zone changes. */
    fun ensure() {
        if (!enabled) return
        val now = ZonedDateTime.now()
        val planned = prefs.getLong("planned", 0)
        // One that is due already only waits for the system.
        val moved = planned > now.toInstant().toEpochMilli() && planned != nextTime(now, time).toInstant().toEpochMilli()
        if (moved || JOBS.none { jobs.getPendingJob(it) != null }) set(true)
    }

    /** A job must not plan itself anew while it runs, so there are two that take turns. */
    fun scheduleAfter(job: Int) {
        if (enabled) schedule(JOBS.first { it != job })
    }

    private fun schedule(job: Int) {
        val now = ZonedDateTime.now()
        val next = nextTime(now, time)
        val wait = Duration.between(now, next).toMillis()
        prefs.edit().putLong("planned", next.toInstant().toEpochMilli()).apply()
        jobs.schedule(
            JobInfo.Builder(job, ComponentName(context, StoryNoticeJob::class.java))
                .setMinimumLatency(wait)
                .setOverrideDeadline(wait + 15 * 60_000)
                .setPersisted(true)
                .build(),
        )
    }

    suspend fun tell() {
        if (!enabled || !allowed || !hasAllFilesAccess(context) || !isGoodTime(LocalTime.now(), time)) return
        val repo = MediaRepository(context)
        // When the app is open the core is ready already.
        val stories = try {
            repo.stories()
        } catch (e: IllegalStateException) {
            repo.setup()
            repo.stories()
        }
        val today = LocalDate.now()
        val told = prefs.getString("told", "").orEmpty().split('\n').filter { it.isNotEmpty() }
        val last = prefs.getLong("last", 0).takeIf { it > 0 }?.let(LocalDate::ofEpochDay)
        val story = storyToTell(stories.filter { File(it.coverPath).exists() }, today, told, last) ?: return
        show(story, picture(story.coverPath))
        prefs.edit()
            .putString("told", (listOf(story.id) + told).take(100).joinToString("\n"))
            .putLong("last", today.toEpochDay())
            .putString("story", story.toJson())
            .apply()
    }

    private suspend fun picture(path: String): Bitmap? = try {
        val request = ImageRequest.Builder(context).data(File(path)).size(1024, 512).scale(Scale.FILL).allowHardware(false).build()
        context.imageLoader.execute(request).drawable?.toBitmap()
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        null
    }

    // Asked for in [allowed].
    @SuppressLint("MissingPermission")
    private fun show(story: StoryItem, picture: Bitmap?) {
        val manager = NotificationManagerCompat.from(context)
        manager.createNotificationChannel(
            NotificationChannel(CHANNEL, "Воспоминания", NotificationManager.IMPORTANCE_DEFAULT).apply { description = "Сторис из ваших фото, не чаще раза в день" },
        )
        val open = Intent(context, MainActivity::class.java)
            .putExtra(EXTRA_STORY, story.id)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        val builder = NotificationCompat.Builder(context, CHANNEL).setSmallIcon(R.drawable.ic_notice).setColor(0xFFC4784A.toInt())
        // On the lock screen anybody could see the photo.
        val closed = builder.setContentTitle("Есть воспоминание").setContentText("Откройте Rallery, чтобы посмотреть").build()
        val notice = builder
            .setContentTitle(story.title)
            .setContentText(counted(story.itemIds.size, "снимок", "снимка", "снимков"))
            .setLargeIcon(picture)
            .setStyle(picture?.let { NotificationCompat.BigPictureStyle().bigPicture(it).bigLargeIcon(null as Bitmap?) })
            .setContentIntent(PendingIntent.getActivity(context, 1, open, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT))
            .setAutoCancel(true)
            .setCategory(NotificationCompat.CATEGORY_RECOMMENDATION)
            .setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
            .setPublicVersion(closed)
            .build()
        manager.notify(NOTICE, notice)
    }

    /** The story of the latest notification: tomorrow it would not be among the current ones any more. */
    fun story(id: String): StoryItem? = prefs.getString("story", null)?.let { saved -> runCatching { parseStories(saved).single() }.getOrNull() }?.takeIf { it.id == id }

    private fun StoryItem.toJson() = JSONObject().put(
        "stories",
        JSONArray().put(
            JSONObject()
                .put("id", id)
                .put("title", title)
                .put("coverId", coverId)
                .put("coverPath", coverPath)
                .put("count", count)
                .put("itemIds", JSONArray(itemIds))
                .put("musicId", musicId)
                .put("musicPath", musicPath),
        ),
    ).toString()

    companion object {
        const val EXTRA_STORY = "story"
        private const val CHANNEL = "stories"
        private const val NOTICE = 7
        private val JOBS = listOf(71, 72)
    }
}

class StoryNoticeJob : JobService() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    override fun onStartJob(params: JobParameters): Boolean {
        val notices = StoryNotices(this)
        // First of all, so that nothing below can break the chain.
        notices.scheduleAfter(params.jobId)
        scope.launch {
            try {
                notices.tell()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w("StoryNoticeJob", "No story today", e)
            }
            jobFinished(params, false)
        }
        return true
    }

    override fun onStopJob(params: JobParameters): Boolean {
        scope.cancel()
        return false
    }

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }
}
