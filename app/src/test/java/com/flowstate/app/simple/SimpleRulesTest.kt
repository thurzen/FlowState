package com.flowstate.app.simple

import com.flowstate.app.domain.model.DeviceState
import com.flowstate.app.engine.ConditionEvaluator
import com.flowstate.app.permissions.FlowPermission
import com.flowstate.app.permissions.PermissionKind
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate
import java.time.ZoneId

class SimpleRulesTest {
    private fun settings(vararg on: SimpleSwitch) =
        SimpleSwitch.entries.associateWith { SwitchSetting(it in on, it.option(null)) }

    private fun at(hour: Int, minute: Int = 0) =
        LocalDate.of(2026, 1, 15).atTime(hour, minute).atZone(ZoneId.systemDefault()).toInstant().toEpochMilli()

    private fun activeIds(settings: Map<SimpleSwitch, SwitchSetting>, state: DeviceState) =
        SimpleRules.build(settings).filter { ConditionEvaluator.evaluate(it.condition, state, null) }.map { it.templateId }.toSet()

    private fun lockedFor(minutes: Int, now: Long) = DeviceState(lockedSince = now - minutes * 60_000L, now = now)

    @Test fun `nothing is installed while every switch is off`() = assertTrue(SimpleRules.build(settings()).isEmpty())

    @Test fun `phone turns loud only after the chosen time locked`() {
        val on = settings(SimpleSwitch.FIND)
        assertFalse(SimpleRules.FIND_LOUD in activeIds(on, lockedFor(9, at(12))))
        assertTrue(SimpleRules.FIND_LOUD in activeIds(on, lockedFor(10, at(12))))
    }

    @Test fun `phone never turns loud during sleep hours`() {
        val on = settings(SimpleSwitch.FIND, SimpleSwitch.SLEEP)
        for (hour in listOf(22, 23, 0, 3, 5)) {
            val active = activeIds(on, lockedFor(120, at(hour)))
            assertFalse("hour $hour", SimpleRules.FIND_LOUD in active)
            assertTrue("hour $hour", SimpleRules.SLEEP in active)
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

    @Test fun `no switch needs Shizuku or a computer`() = SimpleSwitch.entries.forEach { switch ->
        assertTrue(switch.name, switch.permissions.none { it.kind == PermissionKind.SHIZUKU || it.kind == PermissionKind.ADB || it == FlowPermission.ACCESSIBILITY })
    }
}
