package io.github.mazengomaa.heatblend.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.selection.selectable
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import io.github.mazengomaa.heatblend.core.MATERIALS
import io.github.mazengomaa.heatblend.core.Material
import io.github.mazengomaa.heatblend.core.sentEmissivity
import io.github.mazengomaa.heatblend.live.LiveViewModel
import java.util.Locale

/**
 * The emissivity over the Measuring page: the value and what the camera gets, a typed value, the value saved under a name,
 * then the user's materials (with Delete) and the standard table. Picking a material closes the card; the rest keeps it open.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun EmissivityCard(vm: LiveViewModel, onClose: () -> Unit) {
    val s by vm.settings.collectAsState()
    val user by vm.userMaterials.collectAsState()
    val materials = user + MATERIALS
    // By value too: a material of the user may have the name of one in the table.
    val inUse = materials.firstOrNull { it.name == s.materialName && it.emissivity == s.emissivity }
    var dialog by remember { mutableStateOf<CardDialog?>(null) }
    BottomPanel("Emissivity ${emsText(s.emissivity)}", onClose) {
        Text(
            String.format(Locale.US, "Sent to the camera as %.3f", sentEmissivity(s.emissivity)),
            style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        FlowRow(Modifier.padding(vertical = 8.dp), Arrangement.spacedBy(8.dp), Arrangement.spacedBy(8.dp)) {
            OutlinedButton(onClick = { dialog = CardDialog.Type }) { Text("Type a value") }
            OutlinedButton(onClick = { dialog = CardDialog.Save }) { Text("Save as material") }
        }
        materials.forEachIndexed { i, m ->
            if (i > 0) HorizontalDivider()
            MaterialRow(m, m === inUse, onDelete = { vm.deleteMaterial(m.name) }) {
                vm.updateSettings { it.copy(emissivity = m.emissivity, materialName = m.name) }
                onClose()
            }
        }
    }
    val close = { dialog = null }
    when (dialog) {
        null -> Unit
        CardDialog.Type -> NumberDialog(
            "Emissivity", emsText(s.emissivity), "0.01 to 1.00", { it.toDoubleOrNull()?.takeIf { e -> e in 0.01..1.0 } }, close,
        ) { e -> vm.updateSettings { it.copy(emissivity = roundEmissivity(e), materialName = null) }; close() }
        CardDialog.Save -> MaterialNameDialog(s.emissivity, close) { name ->
            vm.saveMaterial(Material(name, s.emissivity, user = true))
            vm.updateSettings { it.copy(materialName = name) }
            close()
        }
    }
}

private enum class CardDialog { Type, Save }

@Composable
private fun MaterialRow(m: Material, inUse: Boolean, onDelete: () -> Unit, onPick: () -> Unit) {
    val color = MaterialTheme.colorScheme.run { if (inUse) primary else onSurface }
    Row(verticalAlignment = Alignment.CenterVertically) {
        Row(
            Modifier.weight(1f).selectable(inUse, role = Role.RadioButton, onClick = onPick).heightIn(min = 48.dp).padding(vertical = 8.dp),
            Arrangement.spacedBy(12.dp), Alignment.CenterVertically,
        ) {
            Text(m.name, Modifier.weight(1f), color, style = MaterialTheme.typography.bodyLarge)
            Text(emsText(m.emissivity), color = color, style = MaterialTheme.typography.bodyLarge)
        }
        if (m.user) OutlinedButton(
            onClick = onDelete, Modifier.padding(start = 12.dp).semantics { contentDescription = "Delete ${m.name}" },
            contentPadding = PaddingValues(horizontal = 14.dp),
        ) { Text("Delete") }
    }
}
