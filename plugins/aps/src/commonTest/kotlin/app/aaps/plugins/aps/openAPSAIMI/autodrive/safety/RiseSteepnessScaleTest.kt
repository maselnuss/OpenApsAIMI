package app.aaps.plugins.aps.openAPSAIMI.autodrive.safety

import app.aaps.plugins.aps.openAPSAIMI.autodrive.safety.RiseSteepnessScale.Mode
import app.aaps.plugins.aps.openAPSAIMI.safety.RiseReferenceCap
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class RiseSteepnessScaleTest {

    private fun feats(delta: Double) = RiseReferenceCap.Features(delta = delta, avg15 = delta, avg30 = delta, accel = 0.0)

    private fun decide(
        delta: Double?,
        mode: Mode = Mode.ACTIVE,
        undeclared: Boolean = true,
        bg: Double = 135.0,
    ) = RiseSteepnessScale.evaluate(mode, undeclared, bg, delta?.let { feats(it) })

    @Test
    fun `a slow rise gets the minimum factor`() {
        assertEquals(0.4, decide(2.0).factor, 1e-9)
        assertEquals(0.4, decide(4.0).factor, 1e-9)
    }

    @Test
    fun `a steep rise keeps the full dose`() {
        assertEquals(1.0, decide(10.0).factor, 1e-9)
        assertEquals(1.0, decide(14.0).factor, 1e-9)
    }

    @Test
    fun `between the two deltas the factor is a straight line`() {
        assertEquals(0.7, decide(7.0).factor, 1e-9)
    }

    @Test
    fun `a falling glucose gets the minimum factor`() {
        assertEquals(0.4, decide(-3.0).factor, 1e-9)
    }

    @Test
    fun `the tick of 11_36 on 16_12 (change 5_3) is scaled to about half`() {
        assertEquals(0.4 + 0.6 * (1.3 / 6.0), decide(5.3).factor, 1e-9)
    }

    @Test
    fun `only the mode On changes the dose`() {
        assertEquals(0.4, decide(2.0, Mode.ACTIVE).appliedFactor, 1e-9)
        assertEquals(1.0, decide(2.0, Mode.OBSERVE).appliedFactor, 1e-9)
        assertEquals(1.0, decide(2.0, Mode.OFF).appliedFactor, 1e-9)
    }

    @Test
    fun `observe still reports what the factor would be`() {
        val d = decide(2.0, Mode.OBSERVE)
        assertTrue(d.applies)
        assertEquals(0.4, d.factor, 1e-9)
    }

    @Test
    fun `off does not look at the rise`() {
        val d = decide(2.0, Mode.OFF)
        assertFalse(d.applies)
        assertEquals("off", d.why)
    }

    @Test
    fun `a declared meal is left alone`() {
        val d = decide(2.0, undeclared = false)
        assertFalse(d.applies)
        assertEquals(1.0, d.appliedFactor, 1e-9)
    }

    @Test
    fun `from 180 mg per dL it is a correction and not scaled`() {
        assertFalse(decide(2.0, bg = 180.0).applies)
        assertTrue(decide(2.0, bg = 179.0).applies)
    }

    @Test
    fun `no glucose history means no scaling`() {
        val d = decide(null)
        assertFalse(d.applies)
        assertEquals("no_history", d.why)
        assertEquals(1.0, d.appliedFactor, 1e-9)
    }

    @Test
    fun `an unknown mode reads as observe`() {
        assertEquals(Mode.OBSERVE, Mode.fromKey("nonsense"))
        assertEquals(Mode.OBSERVE, Mode.fromKey(null))
    }

    @Test
    fun `equal deltas make a step and never divide by zero`() {
        assertEquals(0.4, RiseSteepnessScale.factorFor(5.0, 8.0, 8.0, 0.4), 1e-9)
        assertEquals(1.0, RiseSteepnessScale.factorFor(8.0, 8.0, 8.0, 0.4), 1e-9)
    }

    @Test
    fun `the factor never goes below the minimum or above one`() {
        assertEquals(1.0, RiseSteepnessScale.factorFor(50.0, 4.0, 10.0, 0.4), 1e-9)
        assertEquals(0.1, RiseSteepnessScale.factorFor(-50.0, 4.0, 10.0, 0.1), 1e-9)
    }

    @Test
    fun `the scale lowers the SMB once and never raises it`() {
        val limits = UndeclaredEvidenceCap.NO_LIMIT.copy(smbScale = 0.4)
        assertEquals(0.4, UndeclaredEvidenceCap.scaleSmb(1.0, limits), 1e-9)
        assertEquals(1.0, UndeclaredEvidenceCap.scaleSmb(1.0, UndeclaredEvidenceCap.NO_LIMIT), 1e-9)
        // A value out of range is not applied: never more than the request.
        assertEquals(1.0, UndeclaredEvidenceCap.scaleSmb(1.0, UndeclaredEvidenceCap.NO_LIMIT.copy(smbScale = 1.5)), 1e-9)
    }

    @Test
    fun `the scale does not change what the cap does and the scale comes first`() {
        val limits = UndeclaredEvidenceCap.Limits(basalFactor = 4.0, smbCapU = 0.6, smbScale = 0.5)
        val scaled = UndeclaredEvidenceCap.scaleSmb(0.8, limits)
        assertEquals(0.4, UndeclaredEvidenceCap.capSmb(scaled, limits), 1e-9)
        // the cap still binds when the scaled dose is over it
        assertEquals(0.6, UndeclaredEvidenceCap.capSmb(UndeclaredEvidenceCap.scaleSmb(2.0, limits), limits), 1e-9)
    }

    @Test
    fun `the log line carries the mode the factor and the change`() {
        val line = decide(2.0, Mode.OBSERVE).logLine(135.0)
        assertTrue(line.startsWith("RISE_SCALE: mode=OBSERVE applies=true"))
        assertTrue("factor=0.40" in line && "delta=2.00" in line && "bg=135" in line)
    }

    private fun ramped(bg: Double, delta: Double = 5.5, start: Double = 140.0, end: Double = 180.0) =
        RiseSteepnessScale.evaluate(Mode.ACTIVE, true, bg, feats(delta), rampStartBg = start, endBg = end)

    @Test
    fun `the ramp leaves the factor alone at or under its start`() {
        assertEquals(0.55, ramped(120.0).factor, 1e-9)
        assertEquals(0.55, ramped(140.0).factor, 1e-9)
        assertEquals("slow_rise", ramped(140.0).why)
    }

    @Test
    fun `the ramp lifts the factor in a straight line towards one`() {
        // 160 is halfway between 140 and 180: 0.55 + 0.45 * 0.5
        assertEquals(0.775, ramped(160.0).factor, 1e-9)
        assertEquals("slow_rise_ramp", ramped(160.0).why)
        assertTrue(ramped(170.0).factor > ramped(160.0).factor)
    }

    @Test
    fun `the scale is off from the end glucose`() {
        val d = ramped(180.0)
        assertFalse(d.applies)
        assertEquals(1.0, d.factor, 1e-9)
        assertEquals("bg_at_or_above_exempt", d.why)
    }

    @Test
    fun `a ramp start of zero means no ramp`() {
        assertEquals(0.55, ramped(170.0, start = 0.0).factor, 1e-9)
    }

    @Test
    fun `a ramp start at or over the end means no ramp`() {
        assertEquals(0.55, ramped(150.0, start = 180.0).factor, 1e-9)
        assertEquals(0.55, ramped(150.0, start = 200.0).factor, 1e-9)
    }

    @Test
    fun `the end glucose can be moved`() {
        assertTrue(ramped(185.0, end = 220.0).applies)
        assertFalse(ramped(220.0, end = 220.0).applies)
    }

    @Test
    fun `the ramp never lowers a factor and a steep rise stays at one`() {
        assertEquals(1.0, ramped(160.0, delta = 12.0).factor, 1e-9)
        for (bg in listOf(100.0, 140.0, 150.0, 170.0, 179.0)) {
            assertTrue(ramped(bg).factor >= 0.55 - 1e-9 && ramped(bg).factor <= 1.0)
        }
    }
}
