package com.finclave.app.widget

import android.content.Context
import android.content.Intent
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.glance.GlanceId
import androidx.glance.GlanceModifier
import androidx.glance.action.ActionParameters
import androidx.glance.action.actionParametersOf
import androidx.glance.action.clickable
import androidx.glance.appwidget.GlanceAppWidget
import androidx.glance.appwidget.GlanceAppWidgetReceiver
import androidx.glance.appwidget.action.ActionCallback
import androidx.glance.appwidget.action.actionRunCallback
import androidx.glance.appwidget.action.actionStartActivity
import androidx.glance.appwidget.cornerRadius
import androidx.glance.appwidget.provideContent
import androidx.glance.appwidget.state.getAppWidgetState
import androidx.glance.appwidget.state.updateAppWidgetState
import androidx.glance.background
import androidx.glance.currentState
import androidx.glance.layout.Alignment
import androidx.glance.layout.Box
import androidx.glance.layout.Column
import androidx.glance.layout.Row
import androidx.glance.layout.Spacer
import androidx.glance.layout.fillMaxSize
import androidx.glance.layout.fillMaxWidth
import androidx.glance.layout.height
import androidx.glance.layout.padding
import androidx.glance.layout.width
import androidx.glance.state.PreferencesGlanceStateDefinition
import androidx.glance.text.FontWeight
import androidx.glance.text.Text
import androidx.glance.text.TextAlign
import androidx.glance.text.TextStyle
import androidx.glance.unit.ColorProvider
import com.finclave.app.MainActivity
import com.finclave.app.container
import com.finclave.app.data.CashInHand
import com.finclave.app.data.db.CategoryEntity
import com.finclave.app.quickadd.AmountInput
import com.finclave.app.quickadd.QuickAddActivity
import com.finclave.parsers.Direction
import com.finclave.parsers.Money

// Widgets draw through RemoteViews and can't use the Material theme; these mirror its dark palette.
private val Background = ColorProvider(Color(0xFF0F172A))
private val Key = ColorProvider(Color(0xFF243247))
private val Chip = ColorProvider(Color(0xFF065F46))
private val TextPrimary = ColorProvider(Color(0xFFF8FAFC))
private val TextSecondary = ColorProvider(Color(0xFF94A3B8))
private val Accent = ColorProvider(Color(0xFF10B981))

// ---------------------------------------------------------------- chips widget

/**
 * Cash in hand plus the most used cash categories. A chip opens the quick-add keypad with
 * that category already picked, so logging is "tap Chai, type 20, Save".
 */
class CashChipsWidget : GlanceAppWidget() {

    override suspend fun provideGlance(context: Context, id: GlanceId) {
        val repository = context.container.repository
        provideContent {
            val cash by repository.observeCashInHand().collectAsState(initial = null)
            val categories by repository.observeQuickCategories(6).collectAsState(initial = emptyList())
            ChipsContent(context, cash, categories)
        }
    }
}

class CashChipsWidgetReceiver : GlanceAppWidgetReceiver() {
    override val glanceAppWidget: GlanceAppWidget = CashChipsWidget()
}

@Composable
private fun ChipsContent(context: Context, cash: CashInHand?, categories: List<CategoryEntity>) {
    Column(
        GlanceModifier.fillMaxSize().background(Background).cornerRadius(20.dp).padding(10.dp),
    ) {
        Row(GlanceModifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Column(
                GlanceModifier.defaultWeight().clickable(actionStartActivity(Intent(context, MainActivity::class.java))),
            ) {
                Text("Cash in hand", style = TextStyle(color = TextSecondary, fontSize = 11.sp))
                Text(
                    cash?.let { Money.formatInr(it.balancePaise) } ?: "Count to start",
                    style = TextStyle(color = TextPrimary, fontSize = 18.sp, fontWeight = FontWeight.Bold),
                )
            }
            Box(
                GlanceModifier.width(44.dp).height(44.dp).background(Accent).cornerRadius(22.dp)
                    .clickable(actionStartActivity(QuickAddActivity.intent(context))),
                contentAlignment = Alignment.Center,
            ) {
                Text("+", style = TextStyle(color = Background, fontSize = 24.sp, fontWeight = FontWeight.Bold))
            }
        }
        Spacer(GlanceModifier.height(8.dp))
        categories.chunked(3).take(2).forEach { row ->
            Row(GlanceModifier.fillMaxWidth().padding(bottom = 6.dp)) {
                row.forEachIndexed { index, category ->
                    if (index > 0) Spacer(GlanceModifier.width(6.dp))
                    Box(
                        GlanceModifier.defaultWeight().height(36.dp).background(Chip).cornerRadius(18.dp)
                            .clickable(actionStartActivity(QuickAddActivity.intent(context, category.id))),
                        contentAlignment = Alignment.Center,
                    ) {
                        Text("${category.icon} ${category.name}", maxLines = 1, style = TextStyle(color = TextPrimary, fontSize = 12.sp))
                    }
                }
            }
        }
    }
}

// --------------------------------------------------------------- keypad widget

/**
 * A full keypad on the home screen: type the amount, tap a category, and it's saved without
 * the app ever opening. Each key press redraws the widget, which takes a moment.
 */
class CashKeypadWidget : GlanceAppWidget() {

    override suspend fun provideGlance(context: Context, id: GlanceId) {
        val repository = context.container.repository
        provideContent {
            val categories by repository.observeQuickCategories(4).collectAsState(initial = emptyList())
            val state = currentState<Preferences>()
            KeypadContent(
                amountText = state[KeypadState.AMOUNT].orEmpty(),
                status = state[KeypadState.STATUS],
                canUndo = state[KeypadState.LAST_ID] != null,
                categories = categories,
            )
        }
    }
}

class CashKeypadWidgetReceiver : GlanceAppWidgetReceiver() {
    override val glanceAppWidget: GlanceAppWidget = CashKeypadWidget()
}

internal object KeypadState {
    val AMOUNT = stringPreferencesKey("amount")
    val STATUS = stringPreferencesKey("status")
    val LAST_ID = longPreferencesKey("last_saved_id")
    val KEY = ActionParameters.Key<String>("key")
    val CATEGORY = ActionParameters.Key<Long>("category")
}

@Composable
private fun KeypadContent(amountText: String, status: String?, canUndo: Boolean, categories: List<CategoryEntity>) {
    Column(GlanceModifier.fillMaxSize().background(Background).cornerRadius(20.dp).padding(8.dp)) {
        Row(GlanceModifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text(
                "₹" + AmountInput.display(amountText),
                style = TextStyle(
                    color = if (amountText.isEmpty()) TextSecondary else TextPrimary,
                    fontSize = 26.sp,
                    fontWeight = FontWeight.Bold,
                ),
                modifier = GlanceModifier.defaultWeight(),
            )
            if (canUndo) {
                Text(
                    "Undo",
                    style = TextStyle(color = Accent, fontSize = 14.sp, fontWeight = FontWeight.Medium),
                    modifier = GlanceModifier.padding(8.dp).clickable(actionRunCallback<UndoAction>()),
                )
            }
        }
        Text(
            status ?: "Type an amount, then tap a category to save",
            maxLines = 1,
            style = TextStyle(color = if (status != null) Accent else TextSecondary, fontSize = 11.sp),
        )
        Spacer(GlanceModifier.height(6.dp))
        listOf("123", "456", "789", ".0${AmountInput.BACKSPACE}").forEach { keys ->
            Row(GlanceModifier.fillMaxWidth().defaultWeight().padding(bottom = 4.dp)) {
                keys.forEachIndexed { index, key ->
                    if (index > 0) Spacer(GlanceModifier.width(4.dp))
                    Box(
                        GlanceModifier.defaultWeight().fillMaxSize().background(Key).cornerRadius(12.dp)
                            .clickable(actionRunCallback<KeyAction>(actionParametersOf(KeypadState.KEY to key.toString()))),
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(if (key == AmountInput.BACKSPACE) "⌫" else key.toString(), style = TextStyle(color = TextPrimary, fontSize = 20.sp))
                    }
                }
            }
        }
        Row(GlanceModifier.fillMaxWidth().height(40.dp)) {
            categories.forEachIndexed { index, category ->
                if (index > 0) Spacer(GlanceModifier.width(4.dp))
                Box(
                    GlanceModifier.defaultWeight().fillMaxSize().background(Chip).cornerRadius(12.dp)
                        .clickable(actionRunCallback<SaveAction>(actionParametersOf(KeypadState.CATEGORY to category.id))),
                    contentAlignment = Alignment.Center,
                ) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        Text(category.icon, style = TextStyle(fontSize = 14.sp, textAlign = TextAlign.Center))
                        Text(category.name, maxLines = 1, style = TextStyle(color = TextPrimary, fontSize = 9.sp, textAlign = TextAlign.Center))
                    }
                }
            }
        }
    }
}

class KeyAction : ActionCallback {
    override suspend fun onAction(context: Context, glanceId: GlanceId, parameters: ActionParameters) {
        val key = parameters[KeypadState.KEY]?.firstOrNull() ?: return
        updateAppWidgetState(context, glanceId) { prefs ->
            prefs[KeypadState.AMOUNT] = AmountInput.press(prefs[KeypadState.AMOUNT].orEmpty(), key)
            // Typing starts a new entry: the previous confirmation and its undo no longer apply.
            prefs.remove(KeypadState.STATUS)
            prefs.remove(KeypadState.LAST_ID)
        }
        CashKeypadWidget().update(context, glanceId)
    }
}

class SaveAction : ActionCallback {
    override suspend fun onAction(context: Context, glanceId: GlanceId, parameters: ActionParameters) {
        val prefs = getAppWidgetState(context, PreferencesGlanceStateDefinition, glanceId)
        val amount = AmountInput.paise(prefs[KeypadState.AMOUNT].orEmpty())
        val repository = context.container.repository
        if (amount == null) {
            updateAppWidgetState(context, glanceId) { it[KeypadState.STATUS] = "Type an amount first" }
        } else {
            val categoryId = parameters[KeypadState.CATEGORY]
            val id = repository.saveQuick(amount, Direction.DEBIT, categoryId, repository.cashAccount()?.id, null)
            val category = categoryId?.let { repository.getCategory(it) }
            updateAppWidgetState(context, glanceId) {
                it[KeypadState.AMOUNT] = ""
                it[KeypadState.STATUS] = listOfNotNull("Saved ${Money.formatInr(amount)}", category?.let { c -> "${c.icon} ${c.name}" }).joinToString(" · ")
                it[KeypadState.LAST_ID] = id
            }
        }
        CashKeypadWidget().update(context, glanceId)
    }
}

class UndoAction : ActionCallback {
    override suspend fun onAction(context: Context, glanceId: GlanceId, parameters: ActionParameters) {
        val prefs = getAppWidgetState(context, PreferencesGlanceStateDefinition, glanceId)
        prefs[KeypadState.LAST_ID]?.let { context.container.repository.deleteTransaction(it) }
        updateAppWidgetState(context, glanceId) {
            it.remove(KeypadState.LAST_ID)
            it[KeypadState.STATUS] = "Removed"
        }
        CashKeypadWidget().update(context, glanceId)
    }
}
