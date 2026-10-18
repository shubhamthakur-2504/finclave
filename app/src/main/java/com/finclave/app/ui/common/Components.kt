@file:OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)

package com.finclave.app.ui.common

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowDropDown
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.finclave.app.data.db.CategoryEntity
import com.finclave.app.data.db.CategoryType
import com.finclave.parsers.Direction

private val AVATAR_TINTS = listOf(
    Color(0xFF10B981), Color(0xFF38BDF8), Color(0xFFA855F7), Color(0xFFF59E0B),
    Color(0xFFF472B6), Color(0xFF818CF8), Color(0xFF2DD4BF), Color(0xFFFB923C),
)

/** The round category marker on a row. A dashed-looking "?" means the row still needs a category. */
@Composable
fun CategoryAvatar(icon: String?, categoryId: Long?, modifier: Modifier = Modifier, onClick: (() -> Unit)? = null) {
    val tint = if (categoryId == null) MaterialTheme.colorScheme.outline else AVATAR_TINTS[(categoryId % AVATAR_TINTS.size).toInt()]
    Box(
        modifier = modifier
            .size(44.dp)
            .clip(CircleShape)
            .background(tint.copy(alpha = 0.18f))
            .then(if (onClick != null) Modifier.clickable(role = Role.Button, onClickLabel = "Change category", onClick = onClick) else Modifier),
        contentAlignment = Alignment.Center,
    ) {
        Text(text = icon ?: "?", fontSize = 20.sp, color = if (icon == null) MaterialTheme.colorScheme.onSurfaceVariant else Color.Unspecified)
    }
}

/** A read-only field that opens a menu of [options]. */
@Composable
fun <T> DropdownField(
    label: String,
    selected: T,
    options: List<T>,
    optionLabel: (T) -> String,
    onSelect: (T) -> Unit,
    modifier: Modifier = Modifier,
) {
    var expanded by remember { mutableStateOf(false) }
    Box(modifier) {
        OutlinedTextField(
            value = optionLabel(selected),
            onValueChange = {},
            readOnly = true,
            singleLine = true,
            label = { Text(label) },
            trailingIcon = { Icon(Icons.Default.ArrowDropDown, contentDescription = null) },
            modifier = Modifier.fillMaxWidth(),
        )
        // The text field swallows taps for focus; this layer turns the whole field into the menu button.
        Box(Modifier.matchParentSize().clickable(role = Role.DropdownList, onClickLabel = "Choose $label") { expanded = true })
        DropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
            options.forEach { option ->
                DropdownMenuItem(
                    text = { Text(optionLabel(option)) },
                    onClick = {
                        onSelect(option)
                        expanded = false
                    },
                )
            }
        }
    }
}

/** Categories that fit the direction first: income categories for money in, the rest for money out. */
fun categoriesFor(direction: Direction, all: List<CategoryEntity>): List<CategoryEntity> {
    val (income, expense) = all.partition { it.type == CategoryType.INCOME }
    return if (direction == Direction.CREDIT) income + expense else expense + income
}

@Composable
fun CategoryChips(
    categories: List<CategoryEntity>,
    selectedId: Long?,
    onSelect: (Long?) -> Unit,
    modifier: Modifier = Modifier,
) {
    FlowRow(modifier = modifier, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        categories.forEach { category ->
            FilterChip(
                selected = category.id == selectedId,
                // Tapping the selected chip again clears it.
                onClick = { onSelect(if (category.id == selectedId) null else category.id) },
                label = { Text("${category.icon} ${category.name}") },
            )
        }
    }
}

/**
 * One-tap categorising. Picking a chip applies it and closes the sheet; with the switch on,
 * the choice becomes the payee's default so it never has to be made again.
 */
@Composable
fun CategoryPickerSheet(
    title: String,
    payeeName: String?,
    categories: List<CategoryEntity>,
    selectedId: Long?,
    onPick: (categoryId: Long?, rememberForPayee: Boolean) -> Unit,
    onDismiss: () -> Unit,
    /** On for a business (always the same thing), off for a person (could be anything). */
    rememberByDefault: Boolean = true,
) {
    var forPayee by rememberSaveable { mutableStateOf(rememberByDefault) }
    ModalBottomSheet(onDismissRequest = onDismiss) {
        Column(
            Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp)
                .navigationBarsPadding(),
        ) {
            Text(title, style = MaterialTheme.typography.titleMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
            Spacer(Modifier.height(12.dp))
            CategoryChips(categories, selectedId, onSelect = { onPick(it, forPayee && payeeName != null) })
            if (payeeName != null) {
                Spacer(Modifier.height(8.dp))
                Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                    Column(Modifier.weight(1f)) {
                        Text("Always use for $payeeName", style = MaterialTheme.typography.bodyMedium)
                        Text(
                            "Also fills in their other uncategorised transactions",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    Switch(checked = forPayee, onCheckedChange = { forPayee = it })
                }
            }
            Spacer(Modifier.height(20.dp))
        }
    }
}
