package de.tedoki.amelia.notify

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Build
import de.tedoki.amelia.data.AppSettings
import de.tedoki.amelia.data.DavRepository
import de.tedoki.amelia.mail.dav.CalEvent
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

/**
 * Erinnerungen an Termine. Es ist immer nur der nächste Wecker gestellt; klingelt er,
 * werden alle fälligen Erinnerungen gezeigt und der folgende gestellt.
 */
object EventReminders {
    private const val PREFS = "amelia_reminders"
    private const val KEY_LAST = "last"
    /** Verpasste Erinnerungen (Handy war aus) werden so lange nachgeholt. */
    private const val CATCH_UP_MS = 12 * 3_600_000L

    private class Due(val at: Long, val event: CalEvent)

    private fun all(events: List<CalEvent>): Sequence<Due> = events.asSequence()
        .flatMap { e -> e.reminders.asSequence().map { m -> Due(e.start - m * 60_000L, e) } }

    private fun last(context: Context, now: Long): Long {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val stored = prefs.getLong(KEY_LAST, 0L)
        if (stored in 1..now) return stored
        prefs.edit().putLong(KEY_LAST, now).apply()
        return now
    }

    private fun alarmIntent(context: Context): PendingIntent = PendingIntent.getBroadcast(
        context, 7001, Intent(context, EventReminderReceiver::class.java),
        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
    )

    @Synchronized
    fun schedule(context: Context, events: List<CalEvent>) {
        val manager = context.getSystemService(AlarmManager::class.java) ?: return
        val intent = alarmIntent(context)
        if (!AppSettings.get(context).eventReminders.value) {
            manager.cancel(intent)
            return
        }
        val now = System.currentTimeMillis()
        val since = maxOf(last(context, now), now - CATCH_UP_MS)
        val next = all(events).filter { it.at > since && it.event.end > now }.minOfOrNull { it.at }
        if (next == null) {
            manager.cancel(intent)
            return
        }
        val at = maxOf(next, now + 500)
        try {
            if (Build.VERSION.SDK_INT < 31 || manager.canScheduleExactAlarms()) {
                manager.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, intent)
            } else {
                manager.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, intent)
            }
        } catch (_: SecurityException) {
            manager.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, intent)
        }
    }

    /** Zeigt alles, was seit dem letzten Mal fällig wurde. */
    @Synchronized
    fun showDue(context: Context, events: List<CalEvent>) {
        val now = System.currentTimeMillis()
        val since = maxOf(last(context, now), now - CATCH_UP_MS)
        if (AppSettings.get(context).eventReminders.value) {
            all(events).filter { it.at in (since + 1)..now && it.event.end > now }
                .map { it.event }
                .distinctBy { it.uid + it.start }
                .toList()
                .forEach { Notifier.eventReminder(context, it) }
        }
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putLong(KEY_LAST, now).apply()
        schedule(context, events)
    }

    /** Aus einem Receiver heraus: Termine laden, Fälliges zeigen, nächsten Wecker stellen. */
    fun run(context: Context, receiver: BroadcastReceiver) {
        val app = context.applicationContext
        val pending = receiver.goAsync()
        CoroutineScope(Dispatchers.IO).launch {
            try {
                val dav = DavRepository.get(app)
                dav.ensureLoaded()
                showDue(app, dav.events.value)
            } catch (_: Exception) {
            } finally {
                pending.finish()
            }
        }
    }
}

class EventReminderReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) = EventReminders.run(context, this)
}
