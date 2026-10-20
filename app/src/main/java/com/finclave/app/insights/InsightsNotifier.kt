package com.finclave.app.insights

import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.finclave.app.MainActivity
import com.finclave.app.R
import com.finclave.app.container
import com.finclave.app.data.ChangeListener
import com.finclave.app.data.insights.Budgets
import com.finclave.app.data.insights.CategorySpend
import com.finclave.app.data.insights.InsightsRepository
import com.finclave.app.data.insights.Weeks
import com.finclave.app.security.Prefs
import com.finclave.parsers.Money
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.launch
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.YearMonth
import java.util.concurrent.TimeUnit

object InsightChannels {
    const val DIGEST = "weekly_digest"
    const val BUDGETS = "budgets"

    fun ensure(context: Context) {
        val manager = context.getSystemService(NotificationManager::class.java)
        manager.createNotificationChannel(
            NotificationChannel(DIGEST, "Week in review", NotificationManager.IMPORTANCE_LOW).apply {
                description = "Sunday evening: what you spent this week and what changed."
            },
        )
        manager.createNotificationChannel(
            NotificationChannel(BUDGETS, "Budgets", NotificationManager.IMPORTANCE_DEFAULT).apply {
                description = "When a category reaches 80% or 100% of its monthly budget."
            },
        )
    }

    fun post(context: Context, id: Int, notification: android.app.Notification) {
        val manager = NotificationManagerCompat.from(context)
        if (!manager.areNotificationsEnabled()) return
        try {
            manager.notify(id, notification)
        } catch (e: SecurityException) {
            // Notification permission withdrawn between the check and the post.
        }
    }
}

object DigestSchedule {

    /** The digest goes out from this hour on Sunday. */
    const val SUNDAY_HOUR = 18

    /**
     * The week (its Monday) a digest is due for, or null. Sunday from 6 pm: the week ending today.
     * A phone that slept through Sunday evening still gets it on Monday or Tuesday; after that, it's old news.
     */
    fun weekDue(now: LocalDateTime, sentForEpochDay: Long): LocalDate? {
        val today = now.toLocalDate()
        val thisWeek = Weeks.startOf(today)
        val due = when {
            today.dayOfWeek == DayOfWeek.SUNDAY && now.hour >= SUNDAY_HOUR -> thisWeek
            today.dayOfWeek == DayOfWeek.MONDAY || today.dayOfWeek == DayOfWeek.TUESDAY -> thisWeek.minusWeeks(1)
            else -> return null
        }
        return due.takeIf { it.toEpochDay() > sentForEpochDay }
    }
}

/** Every few hours: post the weekly digest once it's due. Cheap when it isn't. */
class DigestWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {

    override suspend fun doWork(): Result {
        val context = applicationContext
        val container = context.container
        val prefs = container.prefs
        if (!prefs.weeklyDigest) return Result.success()
        val week = DigestSchedule.weekDue(LocalDateTime.now(), prefs.digestSentForWeek) ?: return Result.success()
        prefs.digestSentForWeek = week.toEpochDay()
        if (!container.insights.hasActivity(week)) return Result.success()

        val review = container.insights.week(week)
        InsightChannels.ensure(context)
        val text = review.highlight() ?: "Tap to see where it went."
        val notification = NotificationCompat.Builder(context, InsightChannels.DIGEST)
            .setSmallIcon(R.drawable.ic_tile_cash)
            .setContentTitle(review.headline())
            .setContentText(text)
            .setStyle(NotificationCompat.BigTextStyle().bigText(text))
            .setContentIntent(MainActivity.openWeekIntent(context, week))
            .setAutoCancel(true)
            .build()
        InsightChannels.post(context, DIGEST_NOTIFICATION_ID, notification)
        return Result.success()
    }

    companion object {
        private const val DIGEST_NOTIFICATION_ID = 9_101
        private const val WORK_NAME = "weekly-digest"

        fun schedule(context: Context) {
            WorkManager.getInstance(context).enqueueUniquePeriodicWork(
                WORK_NAME,
                ExistingPeriodicWorkPolicy.KEEP,
                PeriodicWorkRequestBuilder<DigestWorker>(4, TimeUnit.HOURS).build(),
            )
        }
    }
}

/**
 * After transactions change: tell the user when a category reaches 80% or 100% of its budget,
 * once per level per month. Bursts (a statement import) collapse into one check.
 */
@OptIn(FlowPreview::class)
class BudgetWatcher(
    private val context: Context,
    private val insights: () -> InsightsRepository,
    private val prefs: Prefs,
    scope: CoroutineScope,
) : ChangeListener {

    private val changes = MutableSharedFlow<Unit>(extraBufferCapacity = 1, onBufferOverflow = BufferOverflow.DROP_OLDEST)

    init {
        scope.launch {
            changes.debounce(DEBOUNCE_MILLIS).collect { runCatching { check(notify = true) } }
        }
    }

    override fun onDataChanged() {
        changes.tryEmit(Unit)
    }

    /**
     * Records the current levels as told without notifying: setting a budget the month has
     * already passed shouldn't send a notification about what's on screen.
     */
    suspend fun acknowledge() = check(notify = false)

    private suspend fun check(notify: Boolean) {
        if (notify && !prefs.budgetAlerts) return
        val month = YearMonth.now()
        val alerts = insights().budgetAlerts(month, prefs.budgetToldIn(month))
        for (alert in alerts) {
            // Marked as told even when notifications are off, so turning them on later doesn't replay the month.
            prefs.addBudgetTold(month, Budgets.keysFor(alert.categoryId!!, alert.budgetLevel))
            if (notify) post(alert, month)
        }
    }

    private fun post(alert: CategorySpend, month: YearMonth) {
        InsightChannels.ensure(context)
        val limit = alert.budgetPaise ?: return
        val name = listOfNotNull(alert.icon, alert.name).joinToString(" ")
        val title = if (alert.budgetLevel >= 100) "$name is over budget" else "$name is at ${alert.spentPaise * 100 / limit}% of its budget"
        val daysLeft = month.lengthOfMonth() - LocalDate.now().dayOfMonth
        val text = "${Money.formatInr(alert.spentPaise)} of ${Money.formatInr(limit)} this month" +
            if (daysLeft > 0) ", $daysLeft days to go." else "."
        val notification = NotificationCompat.Builder(context, InsightChannels.BUDGETS)
            .setSmallIcon(R.drawable.ic_tile_cash)
            .setContentTitle(title)
            .setContentText(text)
            .setContentIntent(MainActivity.openInsightsIntent(context))
            .setAutoCancel(true)
            .build()
        InsightChannels.post(context, BUDGET_NOTIFICATION_BASE + alert.categoryId!!.toInt(), notification)
    }

    private companion object {
        const val DEBOUNCE_MILLIS = 2_000L
        const val BUDGET_NOTIFICATION_BASE = 9_200
    }
}
