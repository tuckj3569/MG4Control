package com.mg4.control.ui.twin

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import androidx.test.core.app.ApplicationProvider
import com.mg4.control.model.Mg4CarColor
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.io.FileOutputStream

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28])
class V3AssetPackLoaderTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private lateinit var ctx: Context
    private lateinit var externalRoot: File

    @Before
    fun setUp() {
        ctx = ApplicationProvider.getApplicationContext()
        externalRoot = tempFolder.newFolder("mg4_v3_assets")
        V3AssetPackLoader.externalRootOverride = externalRoot
        V3AssetPackLoader.reloadAll()
    }

    @After
    fun tearDown() {
        V3AssetPackLoader.externalRootOverride = null
        V3AssetPackLoader.reloadAll()
    }

    @Test
    fun `pack ID and path traversal guards reject malicious inputs`() {
        assertTrue(V3AssetPackLoader.isValidPackId("volcano_orange_nfz"))
        assertTrue(V3AssetPackLoader.isValidPackId("black_pearl_pbc"))
        assertFalse(V3AssetPackLoader.isValidPackId("../etc"))
        assertFalse(V3AssetPackLoader.isValidPackId("UpperCase"))
        assertFalse(V3AssetPackLoader.isValidPackId("pack/sub"))
        assertFalse(V3AssetPackLoader.isValidPackId(""))
        assertFalse(V3AssetPackLoader.isValidPackId("a".repeat(41)))

        val secret = File(tempFolder.root, "secret.webp").apply { writeText("secret") }
        assertTrue(secret.exists())
        assertNull(V3AssetPackLoader.resolveExternalFile("../", "secret.webp", externalRoot))
        assertNull(V3AssetPackLoader.resolveExternalFile("black_pearl_pbc", "../secret.webp", externalRoot))
        assertNull(V3AssetPackLoader.resolveExternalFile("black_pearl_pbc", "sub/file.webp", externalRoot))
    }

    @Test
    fun `delta inheritance loads external override and falls back to bundled Volcano Orange`() {
        val packDir = File(externalRoot, Mg4CarColor.BLACK.packId).apply { mkdirs() }
        // Write a tiny valid 32x32 PNG/bitmap saved to parked_base_dark.webp (BitmapFactory decodes by header)
        val overrideFile = File(packDir, "parked_base_dark.webp")
        val customBmp = Bitmap.createBitmap(32, 32, Bitmap.Config.ARGB_8888).apply {
            eraseColor(Color.MAGENTA)
        }
        FileOutputStream(overrideFile).use { out ->
            customBmp.compress(Bitmap.CompressFormat.PNG, 100, out)
        }
        customBmp.recycle()

        // External file resolves for parked_base_dark.webp
        val loadedOverride = V3AssetPackLoader.loadBitmapSync(ctx, Mg4CarColor.BLACK.packId, "parked_base_dark.webp")
        assertNotNull(loadedOverride)
        assertEquals(32, loadedOverride!!.width)
        assertEquals(32, loadedOverride.height)

        // Missing file in external pack falls back seamlessly to bundled Volcano Orange manifest/asset
        val fallbackManifest = V3AssetPackLoader.getManifest(ctx, Mg4CarColor.BLACK)
        assertNotNull(fallbackManifest)
        assertEquals("3.0", fallbackManifest!!.version)
    }

    @Test
    fun `external bitmap larger than 2048px is rejected by bounds check`() {
        val packDir = File(externalRoot, Mg4CarColor.BLUE.packId).apply { mkdirs() }
        val oversizedFile = File(packDir, "oversized.webp")
        val hugeBmp = Bitmap.createBitmap(2100, 16, Bitmap.Config.ARGB_8888)
        FileOutputStream(oversizedFile).use { out ->
            hugeBmp.compress(Bitmap.CompressFormat.PNG, 100, out)
        }
        hugeBmp.recycle()

        assertNull(V3AssetPackLoader.decodeExternalBounded(oversizedFile))
    }

    @Test
    fun `pack status scanner distinguishes bundled, installed, partial, and not installed`() {
        assertEquals(
            V3AssetPackLoader.PackInstallStatus.BUNDLED,
            V3AssetPackLoader.inspectPackStatus(Mg4CarColor.ORANGE, externalRoot),
        )
        assertEquals(
            V3AssetPackLoader.PackInstallStatus.NOT_INSTALLED,
            V3AssetPackLoader.inspectPackStatus(Mg4CarColor.RED, externalRoot),
        )

        val partialDir = File(externalRoot, Mg4CarColor.GREY.packId).apply { mkdirs() }
        File(partialDir, "drive_body_dark.webp").writeBytes(byteArrayOf(1, 2, 3))
        assertEquals(
            V3AssetPackLoader.PackInstallStatus.PARTIAL,
            V3AssetPackLoader.inspectPackStatus(Mg4CarColor.GREY, externalRoot),
        )

        val fullDir = File(externalRoot, Mg4CarColor.SILVER.packId).apply { mkdirs() }
        listOf(
            "drive_body_dark.webp", "drive_body_light.webp",
            "cruise_quarter_dark.webp", "cruise_quarter_light.webp",
            "parked_base_dark.webp", "parked_base_light.webp",
        ).forEach { File(fullDir, it).writeBytes(byteArrayOf(1, 2, 3)) }
        assertEquals(
            V3AssetPackLoader.PackInstallStatus.INSTALLED,
            V3AssetPackLoader.inspectPackStatus(Mg4CarColor.SILVER, externalRoot),
        )
    }

    @Test
    fun `evictDollyFrames removes only transient dolly entries from LRU cache`() {
        val packDir = File(externalRoot, Mg4CarColor.WHITE.packId).apply { mkdirs() }
        val bmp = Bitmap.createBitmap(16, 16, Bitmap.Config.ARGB_8888)
        listOf("parked_base_dark.webp", "cruise_dolly_01_dark.webp", "cruise_dolly_06_dark.webp").forEach { name ->
            FileOutputStream(File(packDir, name)).use { out -> bmp.compress(Bitmap.CompressFormat.PNG, 100, out) }
            assertNotNull(V3AssetPackLoader.loadBitmapSync(ctx, Mg4CarColor.WHITE.packId, name))
        }
        bmp.recycle()

        assertTrue(V3AssetPackLoader.cachedKeys().any { it.contains("cruise_dolly_01_dark.webp") })
        V3AssetPackLoader.evictDollyFrames(Mg4CarColor.WHITE.packId)
        assertFalse(V3AssetPackLoader.cachedKeys().any { it.contains("cruise_dolly_") })
        assertNotNull(V3AssetPackLoader.getCachedBitmap(Mg4CarColor.WHITE.packId, "parked_base_dark.webp"))
    }
}
