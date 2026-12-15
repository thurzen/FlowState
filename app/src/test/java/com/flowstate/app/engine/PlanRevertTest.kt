package com.flowstate.app.engine

import com.flowstate.app.domain.model.ActionSpec
import com.flowstate.app.domain.model.AudioStream
import com.flowstate.app.domain.model.RingerMode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PlanRevertTest {
    private val normal = ActionSpec.SetRinger(RingerMode.NORMAL)
    private val silent = ActionSpec.SetRinger(RingerMode.SILENT)
    private val volume = ActionSpec.SetVolume(AudioStream.RING, 60)

    @Test fun `a rule on its own restores everything it captured`() {
        val plan = planRevert(HeldSettings(1, 10, listOf(volume, normal)), emptyList())
        assertEquals(listOf(volume, normal), plan.revert)
        assertTrue(plan.updated.isEmpty())
    }

    @Test fun `the outer rule ending first hands the user's value to the later rule`() {
        val outer = HeldSettings(1, 10, listOf(volume, normal))
        val inner = HeldSettings(2, 20, listOf(silent))
        val plan = planRevert(outer, listOf(outer, inner))
        assertEquals(listOf(volume), plan.revert)
        assertEquals(listOf(normal), plan.handedOver)
        assertEquals(listOf(inner.copy(actions = listOf(normal))), plan.updated)
    }

    @Test fun `the inner rule ending first returns to the outer rule's value`() {
        val outer = HeldSettings(1, 10, listOf(normal))
        val inner = HeldSettings(2, 20, listOf(silent))
        val plan = planRevert(inner, listOf(outer, inner))
        assertEquals(listOf(silent), plan.revert)
        assertTrue(plan.updated.isEmpty())
    }

    @Test fun `with three rules the middle one hands over to the next one`() {
        val a = HeldSettings(1, 10, listOf(normal))
        val b = HeldSettings(2, 20, listOf(silent))
        val c = HeldSettings(3, 30, listOf(silent))
        assertEquals(listOf(b.copy(actions = listOf(normal))), planRevert(a, listOf(c, b, a)).updated)
        assertEquals(listOf(3L), planRevert(b, listOf(c, b, a)).updated.map { it.ruleId })
    }
}
