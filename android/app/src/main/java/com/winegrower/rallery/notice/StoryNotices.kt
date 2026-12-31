package com.winegrower.rallery.notice

import android.annotation.SuppressLint
import android.app.AlarmManager
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.job.JobScheduler
import android.content.BroadcastReceiver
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
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import java.time.ZonedDateTime

/** Tells about a story once a day at most, also while the app is closed. Off until the user turns it on. */
class StoryNotices(private val context: Context) {
    private val prefs = context.getSharedPreferences("story_notices", Context.MODE_PRIVATE)
    private val alarms = context.getSystemService(AlarmManager::class.java)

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
        if (enabled) schedule(nextTime(ZonedDateTime.now(), time)) else alarms.cancel(alarm())
    }

    /** The system forgets the alarm when the phone restarts or the app is stopped by force, and its moment moves with the clock and the time zone. */
    fun ensure() {
        // Version 0.9.0 used jobs, which Android 15 may hold back for half an hour.
        context.getSystemService(JobScheduler::class.java).run { cancel(71); cancel(72) }
        if (!enabled) return
        val planned = prefs.getLong("planned", 0).takeIf { it > 0 }?.let { Instant.ofEpochMilli(it).atZone(ZoneId.systemDefault()) }
        schedule(timeToPlan(ZonedDateTime.now(), time, planned))
    }

    fun planNext() {
        if (enabled) schedule(nextTime(ZonedDateTime.now(), time))
    }

    /** Not to the minute: exact alarms need a permission of their own. */
    private fun schedule(at: ZonedDateTime) {
        val millis = at.toInstant().toEpochMilli()
        prefs.edit().putLong("planned", millis).apply()
        alarms.setWindow(AlarmManager.RTC_WAKEUP, millis + EARLY, WINDOW, alarm())
    }

    private fun alarm() = PendingIntent.getBroadcast(
        context,
        0,
        Intent(context, StoryNoticeReceiver::class.java).setAction(ACTION_TELL),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
    )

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
        const val ACTION_TELL = "com.winegrower.rallery.TELL_STORY"
        /** Some phones (nubia) round alarms down to five minutes, and before the chosen time nothing is told. */
        private const val EARLY = 5 * 60_000L
        /** The shortest one that Android 12 and later accept. */
        private const val WINDOW = 10 * 60_000L
    }
}

/** Gets the alarm, and also hears when it has to be set again: after a restart, an update or a change of the clock. */
class StoryNoticeReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val notices = StoryNotices(context.applicationContext)
        if (intent.action != StoryNotices.ACTION_TELL) return notices.ensure()
        // First of all, so that nothing below can break the chain.
        notices.planNext()
        val result = goAsync()
        CoroutineScope(Dispatchers.Default).launch {
            try {
                notices.tell()
            } catch (e: Exception) {
                Log.w("StoryNotices", "No story today", e)
            } finally {
                result.finish()
            }
        }
    }
}
