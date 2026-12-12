package com.mg4.control.service

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SaicHvacPanelTest {
    private val visible = """
          Window #0 Window{cd742c u0 hvac page}:
            mDisplayId=0 mSession=Session{fd831c 1634:1000} mClient=android.os.BinderProxy@1d52c
            mOwnerUid=1000 mShowToOwnerOnly=false package=com.android.systemui appop=SYSTEM_ALERT_WINDOW
            mViewVisibility=0x0 mHaveFrame=true mObscured=false
            mHasSurface=true isReadyForDisplay()=true mWindowRemovalAllowed=false
            mFrame=[0,-10][1920,422] last=[0,-30][1920,402]
    """.trimIndent()

    @Test fun `le panneau SystemUI a une surface a l ecran`() {
        assertTrue(SaicHvacPanel.estVisible(visible))
    }

    @Test fun `une vue attachee hors ecran ou masquee ne suffit pas`() {
        assertFalse(SaicHvacPanel.estVisible(visible.replace("[0,-10][1920,422]", "[0,-432][1920,0]")))
        assertFalse(SaicHvacPanel.estVisible(visible.replace("mViewVisibility=0x0", "mViewVisibility=0x8")))
        assertFalse(SaicHvacPanel.estVisible(visible.replace("mObscured=false", "mObscured=true")))
        assertFalse(SaicHvacPanel.estVisible(visible.replace("mHasSurface=true", "mHasSurface=false")))
    }

    @Test fun `le titre doit correspondre au panneau sur l ecran principal`() {
        assertFalse(SaicHvacPanel.estVisible(visible.replace("hvac page", "mini hvac page")))
        assertFalse(SaicHvacPanel.estVisible(visible.replace("package=com.android.systemui", "package=autre.app")))
        assertFalse(SaicHvacPanel.estVisible(visible.replace("mDisplayId=0", "mDisplayId=1")))
    }

    @Test fun `un autre bloc ne fournit pas les champs manquants du panneau`() {
        val sansSurface = visible.replace("mHasSurface=true", "mHasSurface=false")
        val autre = visible.replace("Window #0", "Window #1").replace("hvac page", "StatusBar")
        assertFalse(SaicHvacPanel.estVisible("$sansSurface\n$autre"))
        assertFalse(SaicHvacPanel.estVisible("Permission Denial"))
    }

    @Test fun `une tentative par ouverture meme si une lecture echoue`() {
        val ouvertures = SaicHvacPanel.Ouvertures()
        assertFalse(ouvertures.nouvelle(false))
        assertTrue(ouvertures.nouvelle(true))
        assertFalse(ouvertures.nouvelle(null))
        assertFalse(ouvertures.nouvelle(true))
        assertFalse(ouvertures.nouvelle(false))
        assertTrue(ouvertures.nouvelle(true))
    }

    @Test fun `latency tracker measures 16ms frame budget cleanly`() {
        SaicHvacPanel.resetLatencyForTest()
        val fast = SaicHvacPanel.recordLatency(1_000_000L, 11_500_000L, prebound = true)
        assertTrue(fast.withinOneFrame)
        assertTrue(fast.usedPreboundBinder)
        org.junit.Assert.assertEquals(10.5, fast.triggerToCloseMs, 0.01)

        val slow = SaicHvacPanel.recordLatency(1_000_000L, 25_000_000L, prebound = false)
        assertFalse(slow.withinOneFrame)
        org.junit.Assert.assertEquals(2, SaicHvacPanel.totalIntercepts)
        org.junit.Assert.assertEquals(1, SaicHvacPanel.withinFrameHits)
        SaicHvacPanel.resetLatencyForTest()
    }

    @Test fun `projection slim hvac bar respects 72dp bottom anchor, 48dp targets, 4s auto-hide, and RHD mirror`() {
        org.junit.Assert.assertEquals(72, ProjectionHvacZone.SlimBarSpec.HEIGHT_DP)
        org.junit.Assert.assertEquals(48, ProjectionHvacZone.SlimBarSpec.MIN_TARGET_DP)
        org.junit.Assert.assertEquals(4_000L, ProjectionHvacZone.SlimBarSpec.AUTO_HIDE_MS)
        assertTrue((ProjectionHvacZone.SlimBarSpec.GRAVITY and android.view.Gravity.BOTTOM) == android.view.Gravity.BOTTOM)
        org.junit.Assert.assertEquals(
            ProjectionHvacZone.SlimBarSpec.Group.TEMP,
            ProjectionHvacZone.SlimBarSpec.groupOrder(rhd = false).first(),
        )
        org.junit.Assert.assertEquals(
            ProjectionHvacZone.SlimBarSpec.Group.TEMP,
            ProjectionHvacZone.SlimBarSpec.groupOrder(rhd = true).last(),
        )
    }
}
