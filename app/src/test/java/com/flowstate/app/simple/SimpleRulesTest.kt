package com.flowstate.app.simple

import com.flowstate.app.domain.model.ActionSpec
import com.flowstate.app.domain.model.Block
import com.flowstate.app.domain.model.ConditionNode
import com.flowstate.app.domain.model.DeviceState
import com.flowstate.app.domain.model.FlowJson
import com.flowstate.app.engine.ConditionEvaluator
import com.flowstate.app.permissions.FlowPermission
import com.flowstate.app.permissions.PermissionKind
import kotlinx.serialization.encodeToString
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate
import java.time.ZoneId

class SimpleRulesTest {
    private val home = HomePlace(-6.2, 106.8)

    private fun settings(vararg on: SimpleSwitch) =
        SimpleSwitch.entries.associateWith { SwitchSetting(it in on, it.questions.map { q -> q.option(null) }) }

    private fun at(hour: Int, minute: Int = 0) =
        LocalDate.of(2026, 1, 15).atTime(hour, minute).atZone(ZoneId.systemDefault()).toInstant().toEpochMilli()

    private fun activeIds(settings: Map<SimpleSwitch, SwitchSetting>, state: DeviceState) =
        SimpleRules.build(settings, home).filter { ConditionEvaluator.evaluate(it.condition, state, null) }.map { it.templateId }.toSet()

    private fun lockedFor(minutes: Int, now: Long) = DeviceState(lockedSince = now - minutes * 60_000L, now = now)

    @Test fun `nothing is installed while every switch is off`() = assertTrue(SimpleRules.build(settings(), home).isEmpty())

    @Test fun `phone turns loud only after the chosen time locked`() {
        val on = settings(SimpleSwitch.FIND)
        assertFalse(SimpleRules.FIND_LOUD in activeIds(on, DeviceState(lockedSince = at(12) - 59_000L, now = at(12))))
        assertTrue(SimpleRules.FIND_LOUD in activeIds(on, lockedFor(1, at(12))))
    }

    @Test fun `phone never turns loud during sleep hours`() {
        val on = settings(SimpleSwitch.FIND, SimpleSwitch.SLEEP)
        for (hour in listOf(22, 23, 0, 3, 5)) {
            val active = activeIds(on, lockedFor(120, at(hour)))
            assertEquals("hour $hour", setOf(SimpleRules.SLEEP), active)
        }
        assertTrue(SimpleRules.FIND_LOUD in activeIds(on, lockedFor(120, at(6))))
    }

    @Test fun `quiet half of find holds around the clock`() {
        val on = settings(SimpleSwitch.FIND)
        for (hour in 0..23) assertTrue(SimpleRules.FIND_QUIET in activeIds(on, DeviceState(now = at(hour, 59))))
    }

    @Test fun `charge reminder needs the charger, dimming needs it unplugged`() {
        val on = settings(SimpleSwitch.CHARGE, SimpleSwitch.LOW_BATTERY)
        assertEquals(setOf(SimpleRules.CHARGE), activeIds(on, DeviceState(batteryLevel = 80, charging = true)))
        assertEquals(setOf(SimpleRules.LOW_BATTERY), activeIds(on, DeviceState(batteryLevel = 20, charging = false)))
        assertTrue(activeIds(on, DeviceState(batteryLevel = 20, charging = true)).isEmpty())
        assertTrue(activeIds(on, DeviceState(batteryLevel = 80, charging = false)).isEmpty())
    }

    @Test fun `home switch waits until home and the position are known`() {
        assertTrue(SimpleRules.build(settings(SimpleSwitch.HOME), null).isEmpty())
        assertEquals(2, SimpleRules.build(settings(SimpleSwitch.HOME), home).size)
        assertTrue(activeIds(settings(SimpleSwitch.HOME), DeviceState(now = at(12))).isEmpty())
    }

    @Test fun `signal alert waits for the chosen time`() {
        val on = settings(SimpleSwitch.SIGNAL)
        assertTrue(activeIds(on, DeviceState(now = at(12))).isEmpty())
        assertTrue(activeIds(on, DeviceState(signalLostSince = at(12) - 59_000L, now = at(12))).isEmpty())
        assertEquals(setOf(SimpleRules.SIGNAL), activeIds(on, DeviceState(signalLostSince = at(12) - 60_000L, now = at(12))))
    }

    @Test fun `charge alarm stops when unplugged and stays quiet at night`() {
        val withAlarm = SwitchSetting(true, listOf(SwitchOption("100", "100%", 100), SwitchOption(SimpleRules.ALARM, "Bunyi alarm")))
        fun charge(vararg on: SimpleSwitch) = SimpleRules.build(settings(*on) + (SimpleSwitch.CHARGE to withAlarm), home)
            .single { it.templateId == SimpleRules.CHARGE }
        assertEquals(Block.Run(ActionSpec.PlayAlarm(30)), charge().entryBlocks().last())
        assertEquals(listOf(ActionSpec.StopAlarm), charge().exitActions)
        assertTrue(charge(SimpleSwitch.SLEEP).entryBlocks().last() is Block.If)
    }

    @Test fun `stored rules survive a round trip`() = SimpleRules.build(settings(*SimpleSwitch.entries.toTypedArray()), home).forEach {
        assertEquals(it.condition, FlowJson.decodeFromString<ConditionNode>(FlowJson.encodeToString<ConditionNode>(it.condition)))
        assertEquals(it.entryBlocks(), FlowJson.decodeFromString<List<Block>>(FlowJson.encodeToString<List<Block>>(it.entryBlocks())))
    }

    @Test fun `no switch needs Shizuku or a computer`() = SimpleSwitch.entries.forEach { switch ->
        assertTrue(switch.name, switch.permissions.none { it.kind == PermissionKind.SHIZUKU || it.kind == PermissionKind.ADB || it == FlowPermission.ACCESSIBILITY })
    }
}
