package dev.phoneagent.observation

import dev.phoneagent.data.ProviderProfile
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * P2-4 / R4: the full LOCAL/CLOUD × consent matrix. The property this guards:
 * there is NO path that attaches an image screenshot to a cloud provider
 * without that provider's consent, and local endpoints never need it.
 */
class VisionGateTest {

    private fun profile(kind: ProviderProfile.Kind, consent: Boolean) = ProviderProfile(
        id = "p",
        label = "TestProvider",
        baseUrl = if (kind == ProviderProfile.Kind.LOCAL) {
            "http://127.0.0.1:8080/v1"
        } else {
            "https://cloud.example/v1"
        },
        modelName = "m",
        kind = kind,
        screenshotsConsented = consent,
    )

    @Test
    fun `local providers attach without consent (consent is a cloud-only concept)`() {
        assertTrue(VisionGate.canAttach(profile(ProviderProfile.Kind.LOCAL, consent = false)))
        assertTrue(
            VisionGate.decide(profile(ProviderProfile.Kind.LOCAL, consent = false))
                is VisionGate.Decision.Attach
        )
    }

    @Test
    fun `cloud providers attach only with explicit consent`() {
        assertTrue(VisionGate.canAttach(profile(ProviderProfile.Kind.CLOUD, consent = true)))
        assertFalse(VisionGate.canAttach(profile(ProviderProfile.Kind.CLOUD, consent = false)))
    }

    @Test
    fun `blocked cloud capture explains itself and never silently attaches`() {
        val decision = VisionGate.decide(profile(ProviderProfile.Kind.CLOUD, consent = false))
        assertTrue(decision is VisionGate.Decision.Block)
        val reason = (decision as VisionGate.Decision.Block).reason
        assertTrue("names the provider: $reason", reason.contains("TestProvider"))
        assertTrue("mentions consent: $reason", reason.contains("consent"))
    }

    @Test
    fun `matrix — four combinations, exactly two attach`() {
        var attach = 0
        for (kind in ProviderProfile.Kind.entries) {
            for (consent in listOf(false, true)) {
                if (VisionGate.canAttach(profile(kind, consent))) attach++
            }
        }
        // LOCAL×{false,true} + CLOUD×true
        assertTrue("expected 3 attach decisions, got $attach", attach == 3)
    }
}
