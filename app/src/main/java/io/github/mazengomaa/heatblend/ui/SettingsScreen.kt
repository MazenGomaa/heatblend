package io.github.mazengomaa.heatblend.ui

import android.Manifest
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.unit.dp
import io.github.mazengomaa.heatblend.live.LiveSettings
import io.github.mazengomaa.heatblend.live.LiveViewModel
import io.github.mazengomaa.heatblend.live.SettingsPage
import io.github.mazengomaa.heatblend.live.focusLine
import io.github.mazengomaa.heatblend.live.measuringLine
import io.github.mazengomaa.heatblend.live.pictureLine
import io.github.mazengomaa.heatblend.live.videoLine

/** The widest the rows get, so a label and its control stay near each other when the phone is sideways. */
private const val PAGE_MAX_DP = 640

/**
 * Settings: a menu of five subjects with their current values, and a page for each ([LiveViewModel.settingsPage]; null = the
 * menu). Back goes from a page to the menu and from there to the live picture ([onBack]). Each page keeps its scroll position.
 */
@Composable
fun SettingsScreen(vm: LiveViewModel, onBack: () -> Unit, onOpenConsole: () -> Unit, onOpenDeviceInfo: () -> Unit) {
    val s by vm.settings.collectAsState()
    val page = vm.settingsPage
    val kept = rememberSaveableStateHolder()
    // The app's keypad: the phone keyboard has no minus key.
    var keypad by remember { mutableStateOf<KeypadRequest?>(null) }
    var emissivity by remember { mutableStateOf(false) } // the emissivity card
    BackHandler(enabled = page != null) { vm.settingsPage = null }
    BackHandler(enabled = keypad != null) { keypad = null }
    Box(Modifier.fillMaxSize()) {
        Column(
            Modifier.fillMaxSize().safeDrawingPadding().then(if (emissivity || keypad != null) Modifier.clearAndSetSemantics { } else Modifier),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Box(Modifier.widthIn(max = PAGE_MAX_DP.dp).padding(horizontal = 12.dp, vertical = 8.dp)) {
                PageHeader(page?.title ?: "Settings") { if (page != null) vm.settingsPage = null else onBack() }
            }
            kept.SaveableStateProvider(page?.name ?: "Menu") {
                Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()), horizontalAlignment = Alignment.CenterHorizontally) {
                    Column(
                        Modifier.widthIn(max = PAGE_MAX_DP.dp).fillMaxWidth().padding(start = 12.dp, end = 12.dp, top = 4.dp, bottom = 16.dp),
                        Arrangement.spacedBy(16.dp),
                    ) {
                        when (page) {
                            null -> Menu(vm, s)
                            SettingsPage.Measuring -> MeasuringPage(
                                vm, s, openKeypad = { keypad = it }, openEmissivity = { emissivity = true }, openPanel = { p -> vm.panel = p; onBack() },
                            )
                            SettingsPage.Picture -> PicturePage(vm, s)
                            SettingsPage.Focus -> FocusPage(vm, s)
                            SettingsPage.Video -> VideoPage(vm, s)
                            SettingsPage.App -> AppPage(vm, onOpenDeviceInfo, onOpenConsole)
                        }
                    }
                }
            }
        }
        if (emissivity) EmissivityCard(vm) { emissivity = false }
        keypad?.let { req -> KeypadCard(req) { keypad = null } }
    }
}

@Composable
private fun Menu(vm: LiveViewModel, s: LiveSettings) = SettingsGroup {
    for (page in SettingsPage.entries) {
        val (icon, line) = when (page) {
            SettingsPage.Measuring -> ToolIcons.Thermometer to measuringLine(s)
            SettingsPage.Picture -> ToolIcons.Gallery to pictureLine(s)
            SettingsPage.Focus -> ToolIcons.Focus to focusLine(s)
            SettingsPage.Video -> ToolIcons.Video to videoLine(s, vm.rawAllowed, Manifest.permission.RECORD_AUDIO in vm.blockedPermissions)
            SettingsPage.App -> ToolIcons.Info to "Device info, log, USB console"
        }
        OpenRow(page.title, caption = line, icon = icon) { vm.settingsPage = page }
    }
}
