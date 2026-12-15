package com.flowstate.app.data.repo

import android.content.Context
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.doublePreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.flowstate.app.domain.model.RuleMode
import com.flowstate.app.simple.HomePlace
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
    private val homeLatKey = doublePreferencesKey("home_lat")
    private val homeLngKey = doublePreferencesKey("home_lng")
    private val dynamicKey = booleanPreferencesKey("dynamic_color")

    val mode: Flow<RuleMode> = context.settingsStore.data.map { prefs ->
        prefs[modeKey]?.let { runCatching { RuleMode.valueOf(it) }.getOrNull() } ?: RuleMode.BASIC
    }
    val dynamicColor: Flow<Boolean> = context.settingsStore.data.map { it[dynamicKey] ?: false }

    val simpleSwitches: Flow<Map<SimpleSwitch, SwitchSetting>> = context.settingsStore.data.map { prefs ->
        SimpleSwitch.entries.associateWith {
            SwitchSetting(on = prefs[onKey(it)] ?: false, answers = it.questions.mapIndexed { i, q -> q.option(prefs[answerKey(it, i)]) })
        }
    }

    suspend fun setSimpleSwitch(switch: SimpleSwitch, on: Boolean) { context.settingsStore.edit { it[onKey(switch)] = on } }
    suspend fun setSimpleAnswer(switch: SimpleSwitch, question: Int, option: SwitchOption) {
        context.settingsStore.edit { it[answerKey(switch, question)] = option.key }
    }

    val home: Flow<HomePlace?> = context.settingsStore.data.map { prefs ->
        val lat = prefs[homeLatKey]
        val lng = prefs[homeLngKey]
        if (lat == null || lng == null) null else HomePlace(lat, lng)
    }

    suspend fun setHome(place: HomePlace) {
        context.settingsStore.edit {
            it[homeLatKey] = place.latitude
            it[homeLngKey] = place.longitude
        }
    }

    private fun onKey(switch: SimpleSwitch) = booleanPreferencesKey("simple_${switch.name}_on")
    private fun answerKey(switch: SimpleSwitch, question: Int) =
        stringPreferencesKey("simple_${switch.name}_option" + if (question == 0) "" else "${question + 1}")

    suspend fun setMode(mode: RuleMode) { context.settingsStore.edit { it[modeKey] = mode.name } }
    suspend fun setDynamicColor(enabled: Boolean) { context.settingsStore.edit { it[dynamicKey] = enabled } }
}
