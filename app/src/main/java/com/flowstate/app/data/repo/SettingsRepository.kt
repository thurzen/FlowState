package com.flowstate.app.data.repo

import android.content.Context
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.flowstate.app.domain.model.RuleMode
import com.flowstate.app.simple.SimpleSwitch
import com.flowstate.app.simple.SwitchOption
import com.flowstate.app.simple.SwitchSetting
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import javax.inject.Inject
import javax.inject.Singleton

private val Context.settingsStore by preferencesDataStore("flowstate_settings")

@Singleton
class SettingsRepository @Inject constructor(@ApplicationContext private val context: Context) {
    private val modeKey = stringPreferencesKey("mode")
    private val dynamicKey = booleanPreferencesKey("dynamic_color")

    val mode: Flow<RuleMode> = context.settingsStore.data.map { prefs ->
        prefs[modeKey]?.let { runCatching { RuleMode.valueOf(it) }.getOrNull() } ?: RuleMode.BASIC
    }
    val dynamicColor: Flow<Boolean> = context.settingsStore.data.map { it[dynamicKey] ?: false }

    val simpleSwitches: Flow<Map<SimpleSwitch, SwitchSetting>> = context.settingsStore.data.map { prefs ->
        SimpleSwitch.entries.associateWith { SwitchSetting(on = prefs[onKey(it)] ?: false, option = it.option(prefs[optionKey(it)])) }
    }

    suspend fun setSimpleSwitch(switch: SimpleSwitch, on: Boolean) { context.settingsStore.edit { it[onKey(switch)] = on } }
    suspend fun setSimpleOption(switch: SimpleSwitch, option: SwitchOption) { context.settingsStore.edit { it[optionKey(switch)] = option.key } }

    private fun onKey(switch: SimpleSwitch) = booleanPreferencesKey("simple_${switch.name}_on")
    private fun optionKey(switch: SimpleSwitch) = stringPreferencesKey("simple_${switch.name}_option")

    suspend fun setMode(mode: RuleMode) { context.settingsStore.edit { it[modeKey] = mode.name } }
    suspend fun setDynamicColor(enabled: Boolean) { context.settingsStore.edit { it[dynamicKey] = enabled } }
}
