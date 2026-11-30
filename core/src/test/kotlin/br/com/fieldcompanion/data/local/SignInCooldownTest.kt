package br.com.fieldcompanion.data.local

import org.junit.Assert.assertEquals
import org.junit.Test

class SignInCooldownTest {
    @Test fun cooldownGrowsAfterRefusalsAndResets() {
        val cooldown = SignInCooldown(baseMillis = 2_000, maxMillis = 30_000)
        assertEquals(0, cooldown.remaining(0))
        cooldown.refused(0); assertEquals(2_000, cooldown.remaining(0))
        cooldown.refused(2_000); assertEquals(4_000, cooldown.remaining(2_000))
        cooldown.refused(6_000); assertEquals(8_000, cooldown.remaining(6_000))
        repeat(10) { cooldown.refused(100_000) }
        assertEquals(30_000, cooldown.remaining(100_000))
        cooldown.reset()
        assertEquals(0, cooldown.remaining(100_000))
    }
}
