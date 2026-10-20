package com.finclave.app

import android.app.Application
import android.content.Context
import androidx.lifecycle.ProcessLifecycleOwner
import com.finclave.app.capture.CaptureHealthWorker
import com.finclave.app.capture.CaptureNotifier
import com.finclave.app.capture.CaptureProcessor
import com.finclave.app.capture.CaptureSource
import com.finclave.app.data.ChangeListener
import com.finclave.app.data.Ingestor
import com.finclave.app.data.insights.InsightsRepository
import com.finclave.app.insights.BudgetWatcher
import com.finclave.app.insights.DigestWorker
import com.finclave.app.data.ledger.LedgerRepository
import com.finclave.app.data.Repository
import com.finclave.app.data.db.FinClaveDatabase
import com.finclave.app.data.smart.InboxRepository
import com.finclave.app.data.smart.RulesRepository
import com.finclave.app.importer.StatementImporter
import com.finclave.app.security.AppLock
import com.finclave.app.security.Prefs
import com.finclave.app.widget.WidgetRefresher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob

class FinClaveApp : Application() {

    lateinit var container: AppContainer
        private set

    override fun onCreate() {
        super.onCreate()
        container = AppContainer(this)
        ProcessLifecycleOwner.get().lifecycle.addObserver(container.appLock)
        CaptureHealthWorker.schedule(this)
        DigestWorker.schedule(this)
    }
}

/** The app's object graph, built by hand. Everything is created on first use. */
class AppContainer(context: Context) {
    /** Lives as long as the process; for work that must outlast any one screen. */
    val appScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    val prefs = Prefs(context)
    val appLock = AppLock(context, prefs)
    private val widgetRefresher by lazy { WidgetRefresher(context, appScope) }
    val budgetWatcher by lazy { BudgetWatcher(context, { insights }, prefs, appScope) }

    /** After any write: redraw widgets and check budgets. */
    private val changes = ChangeListener {
        widgetRefresher.onDataChanged()
        budgetWatcher.onDataChanged()
    }
    val database: FinClaveDatabase by lazy { FinClaveDatabase.open(context) }
    val ingestor: Ingestor by lazy { Ingestor(database, changes) { prefs.ownerNames } }
    val repository: Repository by lazy { Repository(database, ingestor, changes) }
    val statementImporter: StatementImporter by lazy { StatementImporter(context, repository, ingestor, database, prefs) }
    val inbox: InboxRepository by lazy { InboxRepository(database, changes) }
    val rules: RulesRepository by lazy { RulesRepository(database, changes) }
    val insights: InsightsRepository by lazy { InsightsRepository(database) }
    val ledger: LedgerRepository by lazy { LedgerRepository(database, repository, ingestor, changes) }
    private val captureNotifier by lazy { CaptureNotifier(context, database, prefs) }
    val capture: CaptureProcessor by lazy {
        CaptureProcessor(database, ingestor, changes, captureNotifier) { source ->
            val now = System.currentTimeMillis()
            when (source) {
                CaptureSource.SMS -> prefs.bankCaptureAt = now
                CaptureSource.UPI_APP -> prefs.upiAppCaptureAt = now
            }
        }
    }
}

val Context.container: AppContainer get() = (applicationContext as FinClaveApp).container
