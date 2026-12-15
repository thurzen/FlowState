package com.flowstate.app.ui.simple

import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.net.Uri
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.flowstate.app.permissions.FlowPermission
import com.flowstate.app.permissions.PermissionKind
import com.flowstate.app.simple.SimpleSwitch
import com.flowstate.app.simple.SwitchOption
import com.flowstate.app.simple.SwitchQuestion
import com.flowstate.app.ui.components.FlowCard

/** The whole app for most people: flip a switch, answer one question, done. */
@Composable
fun SimpleScreen(onOpenExpert: () -> Unit, contentPadding: PaddingValues, vm: SimpleViewModel = hiltViewModel()) {
    val state by vm.state.collectAsStateWithLifecycle()
    val homeStep by vm.homeStep.collectAsStateWithLifecycle()
    val step by vm.step.collectAsStateWithLifecycle()
    val snackbar = remember { SnackbarHostState() }
    val context = LocalContext.current

    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { vm.refresh() }
    LaunchedEffect(Unit) { vm.messages.collect { snackbar.showSnackbar(it) } }

    val settingsLauncher = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { vm.refresh() }
    fun openSettings(intent: Intent) {
        try {
            settingsLauncher.launch(intent)
        } catch (e: ActivityNotFoundException) {
            // Some phones lack the direct page; the app info page always exists.
            settingsLauncher.launch(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:${context.packageName}")))
        }
    }
    var couldAsk by remember { mutableStateOf(false) }
    val runtimeLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { result ->
        vm.refresh()
        // After two refusals Android stops asking. Only when nothing was shown this time does the button
        // lead to the settings page, so a fresh refusal is left alone.
        val neverShown = result.isNotEmpty() && result.values.none { it } && !couldAsk && !context.canExplain(result.keys.first())
        if (neverShown) {
            openSettings(
                if (step?.permission == FlowPermission.NOTIFICATIONS) {
                    Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName)
                } else {
                    Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:${context.packageName}"))
                }
            )
        }
    }

    Scaffold(
        modifier = Modifier.padding(contentPadding),
        contentWindowInsets = WindowInsets(0, 0, 0, 0),
        containerColor = MaterialTheme.colorScheme.background,
        snackbarHost = { SnackbarHost(snackbar) },
    ) { inner ->
        val loaded = state
        if (loaded == null) {
            Box(Modifier.fillMaxSize().padding(inner), contentAlignment = Alignment.Center) {
                CircularProgressIndicator(Modifier.semantics { contentDescription = "Memuat saklar" })
            }
        } else {
            LazyColumn(
                Modifier.fillMaxSize().padding(inner),
                contentPadding = PaddingValues(start = 20.dp, end = 20.dp, top = 20.dp, bottom = 24.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                item {
                    Column(Modifier.padding(bottom = 12.dp)) {
                        Text("FlowState", style = MaterialTheme.typography.headlineMedium, modifier = Modifier.semantics { heading() })
                        Spacer(Modifier.height(4.dp))
                        Text(
                            "Nyalakan yang kamu butuhkan. HP mengurus sisanya.",
                            style = MaterialTheme.typography.bodyLarge,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
                items(loaded.cards, key = { it.switch.name }) { card ->
                    SwitchCardView(
                        card = card,
                        onToggle = { vm.toggle(card.switch, it) },
                        onChoose = { question, option -> vm.choose(card.switch, question, option) },
                        onFix = { vm.beginEnable(card.switch) },
                        extra = {
                            if (card.switch == SimpleSwitch.HOME) {
                                HomePicker(homeStep, onSetHome = vm::setHomeHere) { openSettings(Intent(Settings.ACTION_LOCATION_SOURCE_SETTINGS)) }
                            }
                        },
                    )
                }
                item { ExpertRow(loaded.expertRulesOn, onOpenExpert) }
            }
        }
    }

    step?.let { current ->
        PermissionDialog(
            step = current,
            onAllow = {
                if (current.permission.kind == PermissionKind.RUNTIME) {
                    val wanted = vm.permissions.runtimePermissions(current.permission)
                    couldAsk = wanted.any(context::canExplain)
                    runtimeLauncher.launch(wanted)
                } else {
                    vm.permissions.specialIntent(current.permission)?.let(::openSettings)
                }
            },
            onSkip = vm::skipOptionalStep,
            onCancel = vm::cancelEnable,
        )
    }
}

@Composable
private fun SwitchCardView(
    card: SwitchCard,
    onToggle: (Boolean) -> Unit,
    onChoose: (Int, SwitchOption) -> Unit,
    onFix: () -> Unit,
    extra: @Composable () -> Unit,
) {
    FlowCard(highlighted = card.on && !card.blocked) {
        // The whole row is the switch, so it is easy to hit and read out as one control.
        Row(
            Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(10.dp))
                .toggleable(value = card.on, role = Role.Switch, onValueChange = onToggle),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(Modifier.weight(1f).padding(vertical = 4.dp)) {
                Text(card.switch.title, style = MaterialTheme.typography.titleMedium)
                Spacer(Modifier.height(4.dp))
                Text(card.switch.detail, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            Spacer(Modifier.width(16.dp))
            Switch(checked = card.on, onCheckedChange = null)
        }
        if (!card.on) return@FlowCard

        if (card.blocked) {
            Spacer(Modifier.height(12.dp))
            Text("Belum bisa jalan karena izinnya dimatikan.", style = MaterialTheme.typography.bodyMedium)
            Spacer(Modifier.height(8.dp))
            Button(onClick = onFix) { Text("Izinkan lagi", style = MaterialTheme.typography.titleSmall) }
            return@FlowCard
        }
        extra()
        card.switch.questions.forEachIndexed { index, question ->
            Spacer(Modifier.height(16.dp))
            Text(question.text, style = MaterialTheme.typography.titleSmall)
            Spacer(Modifier.height(8.dp))
            OptionRow(question, card.answers[index]) { onChoose(index, it) }
            if (question.hint.isNotEmpty()) {
                Spacer(Modifier.height(8.dp))
                Text(question.hint, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
        if (card.activeNow) {
            Spacer(Modifier.height(12.dp))
            Text(
                if (card.switch == SimpleSwitch.SLEEP) "HP sedang senyap sekarang." else "Layar sedang diredupkan sekarang.",
                style = MaterialTheme.typography.bodyMedium,
            )
        }
    }
}

/** The home switch needs to know where home is before its radius means anything. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun HomePicker(step: HomeStep, onSetHome: () -> Unit, onOpenLocation: () -> Unit) {
    Spacer(Modifier.height(16.dp))
    Text("Di mana rumahmu?", style = MaterialTheme.typography.titleSmall)
    Spacer(Modifier.height(4.dp))
    Text(
        when (step) {
            HomeStep.MISSING -> "Ketuk tombol ini waktu kamu sedang di rumah. Saklarnya baru jalan setelah itu."
            HomeStep.SEARCHING -> "Mencari lokasimu, tunggu sebentar."
            HomeStep.LOCATION_OFF -> "Lokasi HP sedang mati. Nyalakan dulu, lalu kembali ke sini dan coba lagi."
            HomeStep.NOT_FOUND -> "Lokasimu belum ketemu. Coba lagi di dekat jendela."
            HomeStep.SAVED -> "Lokasi rumah sudah disimpan, hanya di HP ini."
        },
        style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
    Spacer(Modifier.height(8.dp))
    when (step) {
        HomeStep.SEARCHING -> CircularProgressIndicator(Modifier.semantics { contentDescription = "Mencari lokasi" })
        HomeStep.SAVED -> OutlinedButton(onClick = onSetHome) {
            Text("Ganti ke tempatku sekarang", style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.onSurface)
        }
        else -> FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(onClick = onSetHome) {
                Text(if (step == HomeStep.MISSING) "Ini rumahku" else "Coba lagi", style = MaterialTheme.typography.titleSmall)
            }
            if (step == HomeStep.LOCATION_OFF) {
                OutlinedButton(onClick = onOpenLocation) {
                    Text("Nyalakan lokasi", style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.onSurface)
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun OptionRow(question: SwitchQuestion, selected: SwitchOption, onChoose: (SwitchOption) -> Unit) {
    FlowRow(
        Modifier.selectableGroup(),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        question.options.forEach { option ->
            val isSelected = option == selected
            Surface(
                shape = RoundedCornerShape(10.dp),
                color = if (isSelected) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.surfaceContainer,
                contentColor = if (isSelected) MaterialTheme.colorScheme.surface else MaterialTheme.colorScheme.onSurface,
                border = BorderStroke(1.dp, if (isSelected) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.outline),
                modifier = Modifier
                    .clip(RoundedCornerShape(10.dp))
                    .selectable(selected = isSelected, role = Role.RadioButton) { onChoose(option) },
            ) {
                Box(Modifier.heightIn(min = 48.dp).padding(horizontal = 16.dp), contentAlignment = Alignment.Center) {
                    Text(option.label, style = MaterialTheme.typography.titleSmall)
                }
            }
        }
    }
}

@Composable
private fun ExpertRow(rulesOn: Int, onClick: () -> Unit) {
    Row(
        Modifier
            .fillMaxWidth()
            .padding(top = 12.dp)
            .clip(RoundedCornerShape(10.dp))
            .clickable(role = Role.Button, onClick = onClick)
            .heightIn(min = 56.dp)
            .padding(horizontal = 4.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text("Untuk ahli", style = MaterialTheme.typography.titleSmall)
            Text(
                if (rulesOn == 0) "Susun aturan sendiri. Tidak wajib dibuka."
                else "$rulesOn aturan buatan sendiri sedang menyala.",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@Composable
private fun PermissionDialog(step: PermissionStep, onAllow: () -> Unit, onSkip: () -> Unit, onCancel: () -> Unit) {
    val (title, text) = when (step.permission) {
        FlowPermission.DND_ACCESS -> "Izinkan mengatur suara" to
            "Di layar berikutnya, pilih FlowState kalau ada daftarnya, lalu nyalakan izinnya. Setelah itu kembali ke sini."
        FlowPermission.WRITE_SETTINGS -> "Izinkan mengatur kecerahan" to
            "Di layar berikutnya, nyalakan izinnya. Setelah itu kembali ke sini."
        FlowPermission.NOTIFICATIONS -> "Izinkan mengirim pemberitahuan" to
            "Pengingatnya muncul sebagai pemberitahuan. Ketuk Izinkan saat HP bertanya."
        FlowPermission.LOCATION -> "Izinkan melihat lokasi" to
            "Dipakai untuk tahu kapan kamu sampai atau keluar rumah. Pilih lokasi akurat, lalu \"Saat aplikasi digunakan\"."
        FlowPermission.BACKGROUND_LOCATION -> "Izinkan lokasi sepanjang waktu" to
            "Supaya tetap jalan saat FlowState ditutup. Di layar berikutnya pilih \"Izinkan sepanjang waktu\", lalu kembali ke sini."
        FlowPermission.BATTERY_OPTIMIZATION -> "Izinkan jalan saat layar mati" to
            "Tanpa ini, HP bisa menghentikan FlowState diam-diam. Ketuk Izinkan saat HP bertanya."
        else -> step.permission.title to step.permission.rationale
    }
    AlertDialog(
        onDismissRequest = onCancel,
        title = { Text(title) },
        text = {
            Column {
                if (step.total > 1) {
                    Text("Langkah ${step.number} dari ${step.total}", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Spacer(Modifier.height(8.dp))
                }
                Text(text, style = MaterialTheme.typography.bodyLarge)
            }
        },
        confirmButton = { Button(onClick = onAllow) { Text("Lanjut", style = MaterialTheme.typography.titleSmall) } },
        dismissButton = {
            TextButton(onClick = if (step.optional) onSkip else onCancel) {
                Text(if (step.optional) "Lewati" else "Batal", style = MaterialTheme.typography.titleSmall)
            }
        },
    )
}

private fun Context.canExplain(permission: String): Boolean = findActivity()?.shouldShowRequestPermissionRationale(permission) == true

private tailrec fun Context.findActivity(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext.findActivity()
    else -> null
}
