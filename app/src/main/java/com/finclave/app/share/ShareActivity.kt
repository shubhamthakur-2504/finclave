@file:OptIn(ExperimentalMaterial3Api::class)

package com.finclave.app.share

import android.app.Application
import android.content.Intent
import android.graphics.Color
import android.net.Uri
import android.os.Bundle
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.core.content.IntentCompat
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import com.finclave.app.container
import com.finclave.app.data.db.Source
import com.finclave.app.ui.editor.EditorContent
import com.finclave.app.ui.editor.SaveBar
import com.finclave.app.ui.editor.TransactionEditor
import com.finclave.app.ui.theme.FinClaveTheme
import com.finclave.parsers.Money
import com.finclave.parsers.text.TextParsers
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import java.time.LocalDateTime

/**
 * Receives a UPI receipt or bank message shared from another app, reads it, and shows a
 * pre-filled form to confirm. Saving takes one tap; nothing is stored until then.
 *
 * Not behind the app lock: it only adds data, and the user is in the middle of another app.
 */
class ShareActivity : ComponentActivity() {

    private val viewModel: ShareViewModel by viewModels()

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(Color.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.dark(Color.TRANSPARENT),
        )
        super.onCreate(savedInstanceState)
        if (intent?.action != Intent.ACTION_SEND) {
            finish()
            return
        }
        val text = intent.getCharSequenceExtra(Intent.EXTRA_TEXT)?.toString()
        val image = IntentCompat.getParcelableExtra(intent, Intent.EXTRA_STREAM, Uri::class.java)
            ?.takeIf { intent.type?.startsWith("image/") == true }
        viewModel.start(text, image)

        setContent {
            FinClaveTheme {
                ShareScreen(viewModel, onClose = ::finish, onSaved = { summary ->
                    Toast.makeText(this, "Saved $summary", Toast.LENGTH_SHORT).show()
                    finish()
                })
            }
        }
    }
}

sealed interface ShareState {
    data object Reading : ShareState
    data object Editing : ShareState
    data class NotRecognised(val rawText: String) : ShareState
    data class Failed(val message: String) : ShareState
}

class ShareViewModel(application: Application) : AndroidViewModel(application) {

    private val container = application.container
    val editor = TransactionEditor(container.repository, viewModelScope)
    val categories = container.repository.observeCategories().stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())
    val accounts = container.repository.observeAccounts().stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    var state by mutableStateOf<ShareState>(ShareState.Reading)
        private set

    private var started = false
    private var origin = "share:text"

    /** Idempotent: a rotation re-delivers the intent but the work is done once. */
    fun start(text: String?, image: Uri?) {
        if (started) return
        started = true
        origin = if (image != null) "share:image" else "share:text"
        viewModelScope.launch {
            val raw = try {
                // Apps often send a caption along with the screenshot; read both.
                val ocr = image?.let { OcrReader.read(getApplication(), it) }
                listOfNotNull(ocr, text).filter { it.isNotBlank() }.joinToString("\n")
            } catch (e: Exception) {
                state = ShareState.Failed("The shared image couldn't be read (${e.javaClass.simpleName}).")
                return@launch
            }
            if (raw.isBlank()) {
                state = ShareState.Failed("Nothing readable was shared.")
                return@launch
            }
            val parsed = TextParsers.parse(raw, LocalDateTime.now())
            if (parsed == null) {
                container.ingestor.recordUnparsed(Source.SHARE, origin, raw)
                state = ShareState.NotRecognised(raw)
            } else {
                editor.startFromParse(parsed, raw, origin)
                state = ShareState.Editing
            }
        }
    }

    fun enterManually(rawText: String) {
        viewModelScope.launch {
            editor.startManualFromShare(rawText, origin)
            state = ShareState.Editing
        }
    }

    /** Returns a short description of what was saved, or null if the form isn't valid. */
    suspend fun save(): String? {
        val form = editor.form.value ?: return null
        editor.save() ?: return null
        return listOfNotNull(form.amountPaise?.let(Money::formatInr), form.payeeName.trim().ifEmpty { null }).joinToString(" · ")
    }
}

@Composable
private fun ShareScreen(viewModel: ShareViewModel, onClose: () -> Unit, onSaved: (String) -> Unit) {
    val form by viewModel.editor.form.collectAsStateWithLifecycle()
    val suggestions by viewModel.editor.suggestions.collectAsStateWithLifecycle()
    val categories by viewModel.categories.collectAsStateWithLifecycle()
    val accounts by viewModel.accounts.collectAsStateWithLifecycle()
    val scope = rememberCoroutineScope()
    val state = viewModel.state

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(if (form?.transactionId != null) "Already in FinClave" else "Add to FinClave") },
                navigationIcon = { IconButton(onClick = onClose) { Icon(Icons.Default.Close, contentDescription = "Close") } },
            )
        },
        bottomBar = {
            if (state == ShareState.Editing) {
                SaveBar(enabled = form?.canSave == true) {
                    scope.launch { viewModel.save()?.let(onSaved) }
                }
            }
        },
    ) { padding ->
        val modifier = Modifier.fillMaxSize().padding(padding)
        when (state) {
            ShareState.Reading -> Row(modifier.padding(24.dp), verticalAlignment = Alignment.Top) {
                CircularProgressIndicator()
                Spacer(Modifier.width(16.dp))
                Text("Reading the receipt…")
            }
            ShareState.Editing -> form?.let {
                EditorContent(it, categories, accounts, suggestions, viewModel.editor, modifier)
            }
            is ShareState.NotRecognised -> Column(
                modifier.verticalScroll(rememberScrollState()).padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(16.dp),
            ) {
                Text("No payment found in this", style = MaterialTheme.typography.titleLarge)
                Text(
                    "FinClave couldn't find an amount and payee in what was shared. You can still add it by hand. " +
                        "The text has been kept so the reader can be improved for this format.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Button(onClick = { viewModel.enterManually(state.rawText) }, modifier = Modifier.fillMaxWidth()) { Text("Add by hand") }
                OutlinedButton(onClick = onClose, modifier = Modifier.fillMaxWidth()) { Text("Close") }
                Text("What was read:", style = MaterialTheme.typography.labelLarge)
                Text(
                    state.rawText,
                    style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            is ShareState.Failed -> Column(modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
                Text(state.message, style = MaterialTheme.typography.bodyLarge)
                OutlinedButton(onClick = onClose, modifier = Modifier.fillMaxWidth()) { Text("Close") }
            }
        }
    }
}
