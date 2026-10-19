@file:OptIn(ExperimentalMaterial3Api::class)

package com.finclave.app.ui.editor

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider.AndroidViewModelFactory.Companion.APPLICATION_KEY
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.createSavedStateHandle
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.finclave.app.FinClaveApp
import com.finclave.app.data.Repository
import com.finclave.app.data.ledger.LedgerRepository
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

class EditorViewModel(repository: Repository, ledger: LedgerRepository, savedState: SavedStateHandle) : ViewModel() {

    val editor = TransactionEditor(repository, viewModelScope, ledger)
    val categories = repository.observeCategories().stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())
    val accounts = repository.observeAccounts().stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    /** Set when the transaction to edit has disappeared (e.g. deleted elsewhere). */
    var missing by mutableStateOf(false)
        private set

    init {
        val id = savedState.get<Long>(ARG_ID)?.takeIf { it > 0 }
        viewModelScope.launch {
            if (id == null) editor.startNew() else missing = !editor.startExisting(id)
        }
    }

    companion object {
        const val ARG_ID = "id"

        val Factory = viewModelFactory {
            initializer {
                val app = this[APPLICATION_KEY] as FinClaveApp
                EditorViewModel(app.container.repository, app.container.ledger, createSavedStateHandle())
            }
        }
    }
}

@Composable
fun EditorScreen(onDone: () -> Unit, viewModel: EditorViewModel = viewModel(factory = EditorViewModel.Factory)) {
    val form by viewModel.editor.form.collectAsStateWithLifecycle()
    val suggestions by viewModel.editor.suggestions.collectAsStateWithLifecycle()
    val categories by viewModel.categories.collectAsStateWithLifecycle()
    val accounts by viewModel.accounts.collectAsStateWithLifecycle()
    val scope = rememberCoroutineScope()
    var confirmDelete by rememberSaveable { mutableStateOf(false) }

    LaunchedEffect(viewModel.missing) { if (viewModel.missing) onDone() }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(if (form?.transactionId == null) "Add transaction" else "Edit transaction") },
                navigationIcon = {
                    IconButton(onClick = onDone) { Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back") }
                },
                actions = {
                    if (form?.transactionId != null) {
                        IconButton(onClick = { confirmDelete = true }) { Icon(Icons.Default.Delete, contentDescription = "Delete") }
                    }
                },
            )
        },
        bottomBar = {
            SaveBar(enabled = form?.canSave == true) {
                scope.launch { if (viewModel.editor.save() != null) onDone() }
            }
        },
    ) { padding ->
        val current = form
        if (current == null) {
            Box(Modifier.fillMaxSize().padding(padding), contentAlignment = Alignment.Center) { CircularProgressIndicator() }
        } else {
            EditorContent(
                form = current,
                categories = categories,
                accounts = accounts,
                suggestions = suggestions,
                editor = viewModel.editor,
                modifier = Modifier.fillMaxSize().padding(padding),
            )
        }
    }

    if (confirmDelete) {
        AlertDialog(
            onDismissRequest = { confirmDelete = false },
            title = { Text("Delete this transaction?") },
            text = { Text("It won't come back if you import the same statement again.") },
            confirmButton = {
                TextButton(onClick = {
                    confirmDelete = false
                    scope.launch {
                        viewModel.editor.delete()
                        onDone()
                    }
                }) { Text("Delete") }
            },
            dismissButton = { TextButton(onClick = { confirmDelete = false }) { Text("Cancel") } },
        )
    }
}

@Composable
fun SaveBar(enabled: Boolean, label: String = "Save", onSave: () -> Unit) {
    Surface(tonalElevation = 3.dp) {
        Button(
            onClick = onSave,
            enabled = enabled,
            modifier = Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .imePadding()
                .padding(16.dp),
        ) { Text(label) }
    }
}
