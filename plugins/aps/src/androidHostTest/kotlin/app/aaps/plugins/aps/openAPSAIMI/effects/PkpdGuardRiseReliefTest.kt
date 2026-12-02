package app.aaps.plugins.aps.openAPSAIMI.effects

import app.aaps.plugins.aps.openAPSAIMI.autodrive.safety.RiseConfirmation
import com.google.common.truth.Truth.assertThat
import org.junit.jupiter.api.Test

class PkpdGuardRiseReliefTest {

    @Test
    fun confirmed_rise_above_high_bg_relieves_the_guard() {
        assertThat(pkpdGuardRiseRelief(bg = 150.0, highBgPrefMgdl = 140.0, riseLevel = RiseConfirmation.Level.CONFIRMED)).isTrue()
    }

    @Test
    fun confirmed_rise_below_high_bg_keeps_the_guard() {
        assertThat(pkpdGuardRiseRelief(bg = 135.0, highBgPrefMgdl = 140.0, riseLevel = RiseConfirmation.Level.CONFIRMED)).isFalse()
    }

    @Test
    fun high_bg_below_the_floor_is_raised_to_the_floor() {
        assertThat(pkpdGuardRiseRelief(bg = 125.0, highBgPrefMgdl = 110.0, riseLevel = RiseConfirmation.Level.CONFIRMED)).isFalse()
        assertThat(pkpdGuardRiseRelief(bg = 130.0, highBgPrefMgdl = 110.0, riseLevel = RiseConfirmation.Level.CONFIRMED)).isTrue()
    }

    @Test
    fun weak_none_or_unknown_rise_keeps_the_guard() {
        assertThat(pkpdGuardRiseRelief(bg = 200.0, highBgPrefMgdl = 140.0, riseLevel = RiseConfirmation.Level.WEAK)).isFalse()
        assertThat(pkpdGuardRiseRelief(bg = 200.0, highBgPrefMgdl = 140.0, riseLevel = RiseConfirmation.Level.NONE)).isFalse()
        assertThat(pkpdGuardRiseRelief(bg = 200.0, highBgPrefMgdl = 140.0, riseLevel = null)).isFalse()
    }
}
