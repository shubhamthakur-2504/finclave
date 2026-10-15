package com.finclave.app

import android.app.Application
import android.content.Context
import androidx.lifecycle.ProcessLifecycleOwner
import com.finclave.app.data.Ingestor
import com.finclave.app.data.Repository
import com.finclave.app.data.db.FinClaveDatabase
import com.finclave.app.importer.StatementImporter
import com.finclave.app.security.AppLock
import com.finclave.app.security.Prefs

class FinClaveApp : Application() {

    lateinit var container: AppContainer
        private set

    override fun onCreate() {
        super.onCreate()
        container = AppContainer(this)
        ProcessLifecycleOwner.get().lifecycle.addObserver(container.appLock)
    }
}

/** The app's object graph, built by hand. Everything is created on first use. */
class AppContainer(context: Context) {
    val prefs = Prefs(context)
    val appLock = AppLock(context, prefs)
    val database: FinClaveDatabase by lazy { FinClaveDatabase.open(context) }
    val ingestor: Ingestor by lazy { Ingestor(database) }
    val repository: Repository by lazy { Repository(database, ingestor) }
    val statementImporter: StatementImporter by lazy { StatementImporter(context, repository, ingestor) }
}

val Context.container: AppContainer get() = (applicationContext as FinClaveApp).container
