package app.pocketpilot

import android.app.*
import android.content.*
import android.net.Uri
import android.provider.AlarmClock
import android.provider.CalendarContract
import android.os.SystemClock
import android.util.Log
import java.time.ZoneId
import java.util.UUID
import org.json.JSONArray

data class AppTarget(val label: String, val component: ComponentName)

fun Context.apps(): List<AppTarget> {
    val intent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
    return packageManager.queryIntentActivities(intent, 0).map {
        AppTarget(it.loadLabel(packageManager).toString(), ComponentName(it.activityInfo.packageName, it.activityInfo.name))
    }.filter { it.component.packageName != packageName }.distinctBy { it.component }.sortedBy { it.label.lowercase() }
}

fun Context.store() = getSharedPreferences("pilot", Context.MODE_PRIVATE)
fun Context.items(key: String): List<String> {
    val data = JSONArray(store().getString(key, "[]"))
    return List(data.length()) { data.getString(it) }
}
fun Context.save(key: String, list: List<String>) {
    store().edit().putString(key, JSONArray(list).toString()).apply()
}

class ReminderReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action == Intent.ACTION_BOOT_COMPLETED) {
            context.store().all.keys.filter { it.startsWith("due_") }.forEach { schedule(context, it) }
            return
        }
        val key = intent.data?.lastPathSegment ?: return
        val value = context.store().getString(key, null) ?: return
        val manager = context.getSystemService(NotificationManager::class.java)
        manager.createNotificationChannel(NotificationChannel("reminders", "Reminders", NotificationManager.IMPORTANCE_HIGH))
        val notification = Notification.Builder(context, "reminders")
            .setSmallIcon(R.drawable.pilot).setContentTitle("PocketPilot reminder")
            .setContentText(value.substringAfter('|')).setAutoCancel(true)
            .setContentIntent(PendingIntent.getActivity(context, 0, Intent(context, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE))
            .build()
        manager.notify(key, 7, notification)
        context.store().edit().remove(key).apply()
    }

    companion object {
        private fun pending(context: Context, key: String) = PendingIntent.getBroadcast(
            context, 0, Intent(context, ReminderReceiver::class.java).setData(Uri.parse("pilot://reminder/$key")),
            PendingIntent.FLAG_IMMUTABLE,
        )
        fun schedule(context: Context, key: String) {
            val timestamp = context.store().getString(key, null)?.substringBefore('|')?.toLongOrNull() ?: return
            context.getSystemService(AlarmManager::class.java).setAndAllowWhileIdle(
                AlarmManager.RTC_WAKEUP, timestamp, pending(context, key),
            )
        }
        fun cancel(context: Context, key: String) {
            context.getSystemService(AlarmManager::class.java).cancel(pending(context, key))
            context.store().edit().remove(key).apply()
        }
    }
}

fun Context.copyText(value: String) {
    getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText("PocketPilot", value))
}

fun Context.dispatch(action: Action, app: AppTarget? = null): String {
    val text = action.text
    val encoded = Uri.encode(text)
    val timestamp = action.time?.atZone(ZoneId.systemDefault())?.toInstant()?.toEpochMilli()
    val intent = when (action.kind) {
        Kind.NOTE -> {
            save("notes", listOf(text) + items("notes"))
            return "Saved in Library"
        }
        Kind.COPY -> {
            copyText(text)
            return "Copied"
        }
        Kind.CLOCK -> when (val clock = action.clock) {
            is ClockPreview.Alarm -> Intent(AlarmClock.ACTION_SET_ALARM)
                .putExtra(AlarmClock.EXTRA_HOUR, clock.hour).putExtra(AlarmClock.EXTRA_MINUTES, 0)
            is TimerCommand.Preview -> Intent(AlarmClock.ACTION_SET_TIMER).putExtra(AlarmClock.EXTRA_LENGTH, clock.seconds)
            null -> error("Missing time")
        }.putExtra(AlarmClock.EXTRA_SKIP_UI, false)
        Kind.APP -> Intent.makeMainActivity(requireNotNull(app).component)
        Kind.DIAL -> Intent(Intent.ACTION_DIAL, Uri.fromParts("tel", text, null))
        Kind.SMS -> Intent(Intent.ACTION_SENDTO, Uri.fromParts("smsto", action.recipient, null)).putExtra("sms_body", text)
        Kind.WHATSAPP -> Intent(Intent.ACTION_VIEW, Uri.parse("https://wa.me/" + action.recipient.trimStart('+') + "?text=$encoded")).setPackage("com.whatsapp")
        Kind.EMAIL -> Intent(Intent.ACTION_SENDTO, Uri.parse("mailto:" + Uri.encode(action.recipient, "@") + "?body=$encoded"))
        Kind.MAP -> Intent(Intent.ACTION_VIEW, Uri.parse("geo:0,0?q=$encoded"))
        Kind.WEB -> Intent(Intent.ACTION_VIEW, Uri.parse("https://www.google.com/search?q=$encoded"))
        Kind.TRANSLATE -> Intent(Intent.ACTION_VIEW, Uri.parse("https://translate.google.com/?sl=auto&tl=en&text=$encoded"))
        Kind.CLOUD -> {
            copyText(text)
            Intent(Intent.ACTION_VIEW, Uri.parse("https://chatgpt.com/"))
        }
        Kind.EVENT -> Intent(Intent.ACTION_INSERT, CalendarContract.Events.CONTENT_URI)
            .putExtra(CalendarContract.Events.TITLE, text)
            .putExtra(CalendarContract.EXTRA_EVENT_BEGIN_TIME, requireNotNull(timestamp))
            .putExtra(CalendarContract.EXTRA_EVENT_END_TIME, timestamp + 3600000L)
        Kind.REMINDER -> {
            require(timestamp != null && timestamp > System.currentTimeMillis())
            val key = "due_" + UUID.randomUUID()
            store().edit().putString(key, "$timestamp|$text").apply()
            ReminderReceiver.schedule(this, key)
            return "Reminder scheduled · Android may delay delivery"
        }
        Kind.FILE -> Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("*/*")
        Kind.SHARE -> Intent.createChooser(Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, text), "Share")
    }
    if (this !is Activity) intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    val started = SystemClock.elapsedRealtimeNanos()
    startActivity(intent)
    if (BuildConfig.DEBUG && action.kind == Kind.CLOCK) {
        Log.d("PocketPilotTiming", "clock_dispatch=" + (SystemClock.elapsedRealtimeNanos() - started) / 1000 + "us")
    }
    return if (action.kind == Kind.CLOUD) "Prompt copied · paste it in ChatGPT" else "Opened on your phone"
}
