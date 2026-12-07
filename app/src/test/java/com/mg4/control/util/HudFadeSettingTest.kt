package com.mg4.control.util

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28])
class HudFadeSettingTest {

    @Test
    fun `bounds and default are 4 to 8 seconds with default 4s`() {
        assertEquals(4, HudFadeSetting.MIN_SECONDS)
        assertEquals(8, HudFadeSetting.MAX_SECONDS)
        assertEquals(4, HudFadeSetting.DEFAULT_SECONDS)
        assertEquals(4, HudFadeSetting.clamp(1))
        assertEquals(6, HudFadeSetting.clamp(6))
        assertEquals(8, HudFadeSetting.clamp(15))
        assertEquals(5, HudFadeSetting.fromSlider(4.6f))
    }

    @Test
    fun `persists and clamps values in shared preferences`() {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        ctx.getSharedPreferences("mg4_settings", Context.MODE_PRIVATE).edit().clear().commit()

        assertEquals(4, HudFadeSetting.seconds(ctx))
        assertEquals(4_000L, HudFadeSetting.millis(ctx))

        HudFadeSetting.set(ctx, 7)
        assertEquals(7, HudFadeSetting.seconds(ctx))
        assertEquals(7_000L, HudFadeSetting.millis(ctx))

        HudFadeSetting.set(ctx, 99)
        assertEquals(8, HudFadeSetting.seconds(ctx))

        HudFadeSetting.set(ctx, 0)
        assertEquals(4, HudFadeSetting.seconds(ctx))
    }
}
