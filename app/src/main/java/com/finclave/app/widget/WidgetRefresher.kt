package com.finclave.app.widget

import android.content.Context
import androidx.glance.appwidget.updateAll
import com.finclave.app.data.ChangeListener
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.launch

/**
 * Redraws the home-screen widgets after data changes. A widget that is currently showing keeps
 * itself fresh by observing the database; this catches the ones whose session has ended.
 * Bursts (a statement import) collapse into one redraw.
 */
@OptIn(FlowPreview::class)
class WidgetRefresher(private val context: Context, scope: CoroutineScope) : ChangeListener {

    private val changes = MutableSharedFlow<Unit>(extraBufferCapacity = 1, onBufferOverflow = BufferOverflow.DROP_OLDEST)

    init {
        scope.launch {
            changes.debounce(DEBOUNCE_MILLIS).collect {
                runCatching {
                    CashChipsWidget().updateAll(context)
                    CashKeypadWidget().updateAll(context)
                }
            }
        }
    }

    override fun onDataChanged() {
        changes.tryEmit(Unit)
    }

    private companion object {
        const val DEBOUNCE_MILLIS = 500L
    }
}
