@file:OptIn(ExperimentalMaterial3Api::class)

package com.finclave.app.ui.categories

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Add
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider.AndroidViewModelFactory.Companion.APPLICATION_KEY
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.finclave.app.FinClaveApp
import com.finclave.app.data.Repository
import com.finclave.app.data.db.CategoryEntity
import com.finclave.app.data.db.CategoryType
import com.finclave.app.ui.common.CategoryAvatar
import com.finclave.app.ui.common.DropdownField
import com.finclave.app.ui.common.label
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

class CategoriesViewModel(private val repository: Repository) : ViewModel() {
    val categories = repository.observeCategories().stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    fun save(existing: CategoryEntity?, name: String, icon: String, type: CategoryType) = viewModelScope.launch {
        if (existing == null) repository.addCategory(name, icon, type) else repository.updateCategory(existing.copy(name = name, icon = icon, type = type))
    }

    suspend fun usage(category: CategoryEntity): Int = repository.countTransactionsIn(category.id)

    fun delete(category: CategoryEntity) = viewModelScope.launch { repository.deleteCategory(category) }

    companion object {
        val Factory = viewModelFactory {
            initializer { CategoriesViewModel((this[APPLICATION_KEY] as FinClaveApp).container.repository) }
        }
    }
}

/** Editing state for the dialog: null category means "new". */
private data class Editing(val category: CategoryEntity?)

@Composable
fun CategoriesScreen(onBack: () -> Unit, viewModel: CategoriesViewModel = viewModel(factory = CategoriesViewModel.Factory)) {
    val categories by viewModel.categories.collectAsStateWithLifecycle()
    var editing by remember { mutableStateOf<Editing?>(null) }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Categories") },
                navigationIcon = { IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back") } },
            )
        },
        floatingActionButton = {
            FloatingActionButton(onClick = { editing = Editing(null) }) { Icon(Icons.Default.Add, contentDescription = "Add category") }
        },
    ) { padding ->
        LazyColumn(Modifier.fillMaxSize().padding(padding), contentPadding = PaddingValues(bottom = 88.dp)) {
            items(categories, key = { it.id }) { category ->
                Row(
                    Modifier
                        .fillMaxWidth()
                        .clickable { editing = Editing(category) }
                        .padding(horizontal = 16.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    CategoryAvatar(icon = category.icon, categoryId = category.id)
                    Spacer(Modifier.width(12.dp))
                    Column {
                        Text(category.name, style = MaterialTheme.typography.bodyLarge)
                        Text(category.type.label, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
            }
        }
    }

    editing?.let { current ->
        CategoryDialog(
            category = current.category,
            viewModel = viewModel,
            onDismiss = { editing = null },
        )
    }
}

@Composable
private fun CategoryDialog(category: CategoryEntity?, viewModel: CategoriesViewModel, onDismiss: () -> Unit) {
    var name by remember { mutableStateOf(category?.name.orEmpty()) }
    var icon by remember { mutableStateOf(category?.icon ?: "📦") }
    var type by remember { mutableStateOf(category?.type ?: CategoryType.DISCRETIONARY) }
    var confirmDeleteCount by remember { mutableStateOf<Int?>(null) }
    val scope = rememberCoroutineScope()

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(if (category == null) "New category" else "Edit category") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                OutlinedTextField(value = name, onValueChange = { name = it }, label = { Text("Name") }, singleLine = true)
                OutlinedTextField(
                    value = icon,
                    onValueChange = { icon = it.take(8) },
                    label = { Text("Emoji") },
                    supportingText = { Text("Type or paste a single emoji") },
                    singleLine = true,
                )
                DropdownField(label = "Kind", selected = type, options = CategoryType.entries, optionLabel = { it.label }, onSelect = { type = it })
                if (category != null) {
                    TextButton(onClick = { scope.launch { confirmDeleteCount = viewModel.usage(category) } }) {
                        Text("Delete category", color = MaterialTheme.colorScheme.error)
                    }
                }
            }
        },
        confirmButton = {
            TextButton(
                enabled = name.isNotBlank() && icon.isNotBlank(),
                onClick = {
                    viewModel.save(category, name, icon, type)
                    onDismiss()
                },
            ) { Text("Save") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )

    confirmDeleteCount?.let { count ->
        AlertDialog(
            onDismissRequest = { confirmDeleteCount = null },
            title = { Text("Delete ${category?.name}?") },
            text = {
                Text(
                    if (count == 0) "No transactions use it." else "$count transactions use it. They'll be kept, just without a category.",
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    category?.let(viewModel::delete)
                    confirmDeleteCount = null
                    onDismiss()
                }) { Text("Delete") }
            },
            dismissButton = { TextButton(onClick = { confirmDeleteCount = null }) { Text("Cancel") } },
        )
    }
}
