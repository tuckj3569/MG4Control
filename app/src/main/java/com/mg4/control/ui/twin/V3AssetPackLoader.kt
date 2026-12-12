package com.mg4.control.ui.twin

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.os.Handler
import android.os.Looper
import android.util.LruCache
import androidx.annotation.VisibleForTesting
import com.mg4.control.debug.AppLogger
import com.mg4.control.model.Mg4CarColor
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import org.json.JSONObject
import java.io.File
import java.util.concurrent.ConcurrentHashMap

/**
 * Runtime loader & LRU cache for MG4Control v3.0 2.5D `.webp` asset packs.
 *
 * Resolution order (delta inheritance):
 * 1. Validated external file in `<externalRoot>/<packId>/<relativeFile>` (default `/sdcard/MG4Control/assets/<packId>/`)
 * 2. Bundled Volcano Orange fallback in `assets/v3/volcano_orange_nfz/<relativeFile>`
 *
 * Security & memory guarantees:
 * - Strict `^[a-z0-9_]{1,40}$` pack-ID check + canonical path containment guard
 * - `inJustDecodeBounds` pre-check rejecting any external image exceeding `2048×2048`
 * - Bounded `<= 24 MB` [LruCache] keyed by `"$packId/$relativeFile"`
 * - Background pre-warming for `cabin_top_{dark,light}.webp` and explicit post-dolly frame eviction
 */
object V3AssetPackLoader {

    private const val TAG = "MG4_V3_PACK"
    const val BUNDLED_PACK_ID = "volcano_orange_nfz"
    private const val BUNDLED_ASSET_PREFIX = "v3/$BUNDLED_PACK_ID"
    const val EXTERNAL_ROOT_PATH = "/sdcard/MG4Control/assets"
    const val MAX_DECODE_DIM = 2048
    const val MAX_CACHE_BYTES = 24 * 1024 * 1024

    val PACK_ID_REGEX = Regex("^[a-z0-9_]{1,40}$")
    private val RELATIVE_FILE_REGEX = Regex("^[A-Za-z0-9_.-]{1,120}$")

    private val CORE_EXTERIOR_FILES = listOf(
        "drive_body_dark.webp",
        "drive_body_light.webp",
        "cruise_quarter_dark.webp",
        "cruise_quarter_light.webp",
        "parked_base_dark.webp",
        "parked_base_light.webp",
    )

    enum class PackInstallStatus {
        BUNDLED,
        INSTALLED,
        PARTIAL,
        NOT_INSTALLED,
    }

    data class WheelProjection(
        val centerX: Float,
        val centerY: Float,
        val uX: Float,
        val uY: Float,
        val vX: Float,
        val vY: Float,
        val side: String = "L",
    )

    data class CroppedLayer(
        val file: String,
        val x: Int,
        val y: Int,
        val w: Int,
        val h: Int,
    )

    data class ThemedFile(
        val dark: String,
        val light: String,
    ) {
        fun forTheme(lightMode: Boolean): String = if (lightMode) light else dark
    }

    data class ThemedLayer(
        val dark: CroppedLayer,
        val light: CroppedLayer,
    ) {
        fun forTheme(lightMode: Boolean): CroppedLayer = if (lightMode) light else dark
    }

    data class WheelSpriteSet(
        val size: Int,
        val blurThresholdKmh: Float,
        val darkSpin: String,
        val darkBlur: String,
        val lightSpin: String,
        val lightBlur: String,
    ) {
        fun file(lightMode: Boolean, blurred: Boolean): String = when {
            lightMode && blurred -> lightBlur
            lightMode -> lightSpin
            blurred -> darkBlur
            else -> darkSpin
        }
    }

    data class DollySpec(
        val durationMs: Long,
        val width: Int,
        val height: Int,
        val darkFrames: List<String>,
        val lightFrames: List<String>,
    ) {
        fun frames(lightMode: Boolean): List<String> = if (lightMode) lightFrames else darkFrames
    }

    data class DrivingSpec(
        val base: ThemedFile,
        val fl: WheelProjection,
        val rl: WheelProjection,
        val wheelSprites: WheelSpriteSet,
        val glows: Map<String, ThemedLayer>,
    )

    data class CruisingSpec(
        val base: ThemedFile,
        val heroWheel: WheelProjection,
        val wheelSprites: WheelSpriteSet,
        val dolly: DollySpec,
    )

    data class CabinSpec(
        val nativeDrive: String,
        val base: ThemedFile,
        val anchors: Map<String, Pair<Float, Float>>,
        val glows: Map<String, CroppedLayer>,
    )

    data class ParkedSpec(
        val base: ThemedFile,
        val closures: Map<String, ThemedLayer>,
        val xray: Map<String, CroppedLayer>,
    )

    data class V3Manifest(
        val version: String,
        val paint: String,
        val width: Int,
        val height: Int,
        val tireRadiusM: Float,
        val driving: DrivingSpec,
        val cruising: CruisingSpec,
        val cabin: CabinSpec,
        val parked: ParkedSpec,
    )

    @Volatile
    @VisibleForTesting
    internal var externalRootOverride: File? = null

    private val externalRoot: File
        get() = externalRootOverride ?: File(EXTERNAL_ROOT_PATH)

    private val ioScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val mainHandler = Handler(Looper.getMainLooper())

    private val manifestCache = ConcurrentHashMap<String, V3Manifest>()
    private val inflightLoads = ConcurrentHashMap<String, MutableList<(Bitmap?) -> Unit>>()

    private val bitmapCache = object : LruCache<String, Bitmap>(MAX_CACHE_BYTES) {
        override fun sizeOf(key: String, value: Bitmap): Int =
            value.allocationByteCount.coerceAtLeast(1)
    }

    // ── Public API ───────────────────────────────────────────────────────────

    fun isValidPackId(packId: String): Boolean = PACK_ID_REGEX.matches(packId)

    fun isValidRelativeFile(relativeFile: String): Boolean =
        RELATIVE_FILE_REGEX.matches(relativeFile) &&
            !relativeFile.contains("..") &&
            !relativeFile.startsWith(".")

    fun externalPackPathHint(color: Mg4CarColor): String = "$EXTERNAL_ROOT_PATH/${color.packId}/"

    /**
     * Resolves an external file strictly inside `<externalRoot>/<packId>/` or returns `null`
     * if validation fails or the file does not exist.
     */
    fun resolveExternalFile(
        packId: String,
        relativeFile: String,
        rootDir: File = externalRoot,
    ): File? {
        if (!isValidPackId(packId) || !isValidRelativeFile(relativeFile)) return null
        return runCatching {
            val canonicalRoot = rootDir.canonicalFile
            val packDir = File(canonicalRoot, packId).canonicalFile
            val rootPrefix = canonicalRoot.path + File.separator
            if (!packDir.path.startsWith(rootPrefix)) return null
            if (!packDir.isDirectory) return null
            val target = File(packDir, relativeFile).canonicalFile
            val packPrefix = packDir.path + File.separator
            if (!target.path.startsWith(packPrefix)) return null
            if (target.isFile && target.canRead()) target else null
        }.getOrNull()
    }

    fun inspectPackStatus(
        color: Mg4CarColor,
        rootDir: File = externalRoot,
    ): PackInstallStatus {
        if (color.bundled) return PackInstallStatus.BUNDLED
        if (!isValidPackId(color.packId)) return PackInstallStatus.NOT_INSTALLED
        val dir = runCatching {
            val canonicalRoot = rootDir.canonicalFile
            val candidate = File(canonicalRoot, color.packId).canonicalFile
            if (candidate.path.startsWith(canonicalRoot.path + File.separator) && candidate.isDirectory) {
                candidate
            } else null
        }.getOrNull() ?: return PackInstallStatus.NOT_INSTALLED

        val presentCore = CORE_EXTERIOR_FILES.count { File(dir, it).isFile }
        if (presentCore == CORE_EXTERIOR_FILES.size) return PackInstallStatus.INSTALLED
        val anyWebp = dir.listFiles()?.any { it.isFile && it.name.endsWith(".webp", ignoreCase = true) } == true
        return if (anyWebp) PackInstallStatus.PARTIAL else PackInstallStatus.NOT_INSTALLED
    }

    fun getManifest(ctx: Context, color: Mg4CarColor): V3Manifest? = getManifest(ctx, color.packId)

    fun getManifest(ctx: Context, packId: String): V3Manifest? {
        val safePackId = if (isValidPackId(packId)) packId else BUNDLED_PACK_ID
        manifestCache[safePackId]?.let { return it }

        val externalManifestFile = resolveExternalFile(safePackId, "manifest.json")
        if (externalManifestFile != null) {
            runCatching { parseManifest(externalManifestFile.readText()) }
                .onSuccess { parsed ->
                    manifestCache[safePackId] = parsed
                    return parsed
                }
                .onFailure {
                    AppLogger.w(TAG, "Invalid external manifest for $safePackId: ${it.message}")
                }
        }

        val bundled = manifestCache[BUNDLED_PACK_ID] ?: runCatching {
            val json = ctx.applicationContext.assets
                .open("$BUNDLED_ASSET_PREFIX/manifest.json")
                .bufferedReader()
                .use { it.readText() }
            parseManifest(json).also { manifestCache[BUNDLED_PACK_ID] = it }
        }.onFailure {
            AppLogger.w(TAG, "Failed to load bundled manifest.json: ${it.message}")
        }.getOrNull()

        if (bundled != null) {
            manifestCache[safePackId] = bundled
        }
        return bundled
    }

    fun getCachedBitmap(packId: String, relativeFile: String): Bitmap? {
        val key = cacheKey(packId, relativeFile)
        val bmp = bitmapCache.get(key)
        return if (bmp != null && !bmp.isRecycled) bmp else null
    }

    /**
     * Synchronously loads (or retrieves from LRU cache) a bitmap for [packId]/[relativeFile].
     * External files are bounds-checked (`<= 2048px`); invalid/missing external files fall back
     * seamlessly to the bundled Volcano Orange pack.
     */
    fun loadBitmapSync(ctx: Context, packId: String, relativeFile: String): Bitmap? {
        if (!isValidRelativeFile(relativeFile)) return null
        val safePackId = if (isValidPackId(packId)) packId else BUNDLED_PACK_ID
        val key = cacheKey(safePackId, relativeFile)
        bitmapCache.get(key)?.takeIf { !it.isRecycled }?.let { return it }

        var decoded: Bitmap? = null
        val externalFile = resolveExternalFile(safePackId, relativeFile)
        if (externalFile != null) {
            decoded = decodeExternalBounded(externalFile)
        }
        if (decoded == null) {
            // Check bundled cache before hitting APK assets again
            val fallbackKey = cacheKey(BUNDLED_PACK_ID, relativeFile)
            decoded = bitmapCache.get(fallbackKey)?.takeIf { !it.isRecycled }
                ?: decodeBundledAsset(ctx.applicationContext, relativeFile)?.also {
                    bitmapCache.put(fallbackKey, it)
                }
        }
        if (decoded != null) {
            bitmapCache.put(key, decoded)
        }
        return decoded
    }

    fun loadBitmapAsync(
        ctx: Context,
        packId: String,
        relativeFile: String,
        onReady: (Bitmap?) -> Unit,
    ) {
        if (!isValidRelativeFile(relativeFile)) {
            onReady(null)
            return
        }
        val safePackId = if (isValidPackId(packId)) packId else BUNDLED_PACK_ID
        getCachedBitmap(safePackId, relativeFile)?.let {
            onReady(it)
            return
        }

        val key = cacheKey(safePackId, relativeFile)
        val shouldStart: Boolean
        synchronized(inflightLoads) {
            val list = inflightLoads[key]
            if (list != null) {
                list.add(onReady)
                shouldStart = false
            } else {
                inflightLoads[key] = mutableListOf(onReady)
                shouldStart = true
            }
        }
        if (!shouldStart) return

        val appCtx = ctx.applicationContext
        ioScope.launch {
            val bmp = loadBitmapSync(appCtx, safePackId, relativeFile)
            val callbacks = synchronized(inflightLoads) {
                inflightLoads.remove(key).orEmpty()
            }
            mainHandler.post {
                callbacks.forEach { cb -> runCatching { cb(bmp) } }
            }
        }
    }

    /** Pre-warms `cabin_top_{dark,light}.webp` in the background so switching to Cabin is instant. */
    fun prewarmCabin(ctx: Context, color: Mg4CarColor, lightMode: Boolean) {
        val appCtx = ctx.applicationContext
        ioScope.launch {
            val manifest = getManifest(appCtx, color.packId) ?: return@launch
            loadBitmapSync(appCtx, color.packId, manifest.cabin.base.forTheme(lightMode))
        }
    }

    /** Preloads the 6 micro-dolly frames for [lightMode] on IO threads. */
    fun preloadDollyFrames(ctx: Context, packId: String, lightMode: Boolean, onAllReady: (() -> Unit)? = null) {
        val appCtx = ctx.applicationContext
        ioScope.launch {
            val manifest = getManifest(appCtx, packId) ?: return@launch
            manifest.cruising.dolly.frames(lightMode).forEach { frame ->
                loadBitmapSync(appCtx, packId, frame)
            }
            if (onAllReady != null) {
                mainHandler.post { runCatching { onAllReady() } }
            }
        }
    }

    /** Evicts transient 1280×480 micro-dolly frames from the LRU cache after transition completes. */
    fun evictDollyFrames(packId: String) {
        val safePackId = if (isValidPackId(packId)) packId else BUNDLED_PACK_ID
        val snapshot = bitmapCache.snapshot()
        for (key in snapshot.keys) {
            if (key.contains("cruise_dolly_") &&
                (key.startsWith("$safePackId/") || key.startsWith("$BUNDLED_PACK_ID/"))
            ) {
                bitmapCache.remove(key)
            }
        }
    }

    /** Clears all cached manifests and bitmaps (used by Debug Reload Assets). */
    fun reloadAll() {
        manifestCache.clear()
        bitmapCache.evictAll()
    }

    @VisibleForTesting
    internal fun cacheSizeBytes(): Int = bitmapCache.size()

    @VisibleForTesting
    internal fun cachedKeys(): Set<String> = bitmapCache.snapshot().keys

    // ── Internal decoding & parsing ──────────────────────────────────────────

    private fun cacheKey(packId: String, relativeFile: String): String = "$packId/$relativeFile"

    internal fun decodeExternalBounded(file: File): Bitmap? {
        return runCatching {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeFile(file.absolutePath, bounds)
            val w = bounds.outWidth
            val h = bounds.outHeight
            if (w <= 0 || h <= 0 || w > MAX_DECODE_DIM || h > MAX_DECODE_DIM) {
                AppLogger.w(TAG, "Rejected external image ${file.name} (${w}x${h} > $MAX_DECODE_DIM)")
                return null
            }
            val opts = BitmapFactory.Options().apply {
                inPreferredConfig = Bitmap.Config.ARGB_8888
            }
            BitmapFactory.decodeFile(file.absolutePath, opts)
        }.onFailure {
            AppLogger.w(TAG, "Failed decoding external ${file.name}: ${it.message}")
        }.getOrNull()
    }

    private fun decodeBundledAsset(ctx: Context, relativeFile: String): Bitmap? {
        return runCatching {
            val opts = BitmapFactory.Options().apply {
                inPreferredConfig = Bitmap.Config.ARGB_8888
            }
            ctx.assets.open("$BUNDLED_ASSET_PREFIX/$relativeFile").use { stream ->
                BitmapFactory.decodeStream(stream, null, opts)
            }
        }.onFailure {
            AppLogger.w(TAG, "Failed decoding bundled $relativeFile: ${it.message}")
        }.getOrNull()
    }

    internal fun parseManifest(jsonStr: String): V3Manifest {
        val root = JSONObject(jsonStr)
        val resArr = root.getJSONArray("resolution")
        val width = resArr.getInt(0)
        val height = resArr.getInt(1)
        val tireRadius = root.optDouble("tire_radius_m", 0.3505).toFloat()

        // Driving
        val drv = root.getJSONObject("driving")
        val drvBase = parseThemedFile(drv.getJSONObject("base"))
        val drvWheels = drv.getJSONObject("wheels")
        val fl = parseWheelProjection(drvWheels.getJSONObject("fl"))
        val rl = parseWheelProjection(drvWheels.getJSONObject("rl"))
        val drvSprites = parseWheelSprites(drv.getJSONObject("wheel_sprites"))
        val drvGlows = mutableMapOf<String, ThemedLayer>()
        val drvGlowsObj = drv.getJSONObject("glows")
        drvGlowsObj.keys().forEach { key ->
            drvGlows[key] = parseThemedLayer(drvGlowsObj.getJSONObject(key))
        }

        // Cruising
        val cru = root.getJSONObject("cruising")
        val cruBase = parseThemedFile(cru.getJSONObject("base"))
        val heroWheel = parseWheelProjection(cru.getJSONObject("hero_wheel"))
        val cruSprites = parseWheelSprites(cru.getJSONObject("wheel_sprites"))
        val dollyObj = cru.getJSONObject("dolly")
        val dollyRes = dollyObj.getJSONArray("resolution")
        val dolly = DollySpec(
            durationMs = dollyObj.optLong("duration_ms", 200L),
            width = dollyRes.getInt(0),
            height = dollyRes.getInt(1),
            darkFrames = parseStringList(dollyObj.getJSONArray("dark")),
            lightFrames = parseStringList(dollyObj.getJSONArray("light")),
        )

        // Cabin
        val cab = root.getJSONObject("cabin")
        val cabBase = parseThemedFile(cab.getJSONObject("base"))
        val anchors = mutableMapOf<String, Pair<Float, Float>>()
        val anchorsObj = cab.getJSONObject("anchors")
        anchorsObj.keys().forEach { key ->
            val arr = anchorsObj.getJSONArray(key)
            anchors[key] = arr.getDouble(0).toFloat() to arr.getDouble(1).toFloat()
        }
        val cabGlows = mutableMapOf<String, CroppedLayer>()
        val cabGlowsObj = cab.getJSONObject("glows")
        cabGlowsObj.keys().forEach { key ->
            cabGlows[key] = parseCroppedLayer(cabGlowsObj.getJSONObject(key))
        }

        // Parked
        val prk = root.getJSONObject("parked")
        val prkBase = parseThemedFile(prk.getJSONObject("base"))
        val closures = mutableMapOf<String, ThemedLayer>()
        val closuresObj = prk.getJSONObject("closures")
        closuresObj.keys().forEach { key ->
            closures[key] = parseThemedLayer(closuresObj.getJSONObject(key))
        }
        val xray = mutableMapOf<String, CroppedLayer>()
        val xrayObj = prk.getJSONObject("xray")
        xrayObj.keys().forEach { key ->
            xray[key] = parseCroppedLayer(xrayObj.getJSONObject(key))
        }

        return V3Manifest(
            version = root.optString("version", "3.0"),
            paint = root.optString("paint", BUNDLED_PACK_ID),
            width = width,
            height = height,
            tireRadiusM = tireRadius,
            driving = DrivingSpec(drvBase, fl, rl, drvSprites, drvGlows),
            cruising = CruisingSpec(cruBase, heroWheel, cruSprites, dolly),
            cabin = CabinSpec(cab.optString("native_drive", "rhd"), cabBase, anchors, cabGlows),
            parked = ParkedSpec(prkBase, closures, xray),
        )
    }

    private fun parseThemedFile(obj: JSONObject): ThemedFile =
        ThemedFile(dark = obj.getString("dark"), light = obj.getString("light"))

    private fun parseCroppedLayer(obj: JSONObject): CroppedLayer {
        val c = obj.getJSONArray("crop")
        return CroppedLayer(
            file = obj.getString("file"),
            x = c.getInt(0),
            y = c.getInt(1),
            w = c.getInt(2),
            h = c.getInt(3),
        )
    }

    private fun parseThemedLayer(obj: JSONObject): ThemedLayer =
        ThemedLayer(
            dark = parseCroppedLayer(obj.getJSONObject("dark")),
            light = parseCroppedLayer(obj.getJSONObject("light")),
        )

    private fun parseWheelProjection(obj: JSONObject): WheelProjection {
        val c = obj.getJSONArray("center")
        val u = obj.getJSONArray("u")
        val v = obj.getJSONArray("v")
        return WheelProjection(
            centerX = c.getDouble(0).toFloat(),
            centerY = c.getDouble(1).toFloat(),
            uX = u.getDouble(0).toFloat(),
            uY = u.getDouble(1).toFloat(),
            vX = v.getDouble(0).toFloat(),
            vY = v.getDouble(1).toFloat(),
            side = obj.optString("side", "L"),
        )
    }

    private fun parseWheelSprites(obj: JSONObject): WheelSpriteSet {
        val dark = obj.getJSONObject("dark")
        val light = obj.getJSONObject("light")
        return WheelSpriteSet(
            size = obj.optInt("size", 256),
            blurThresholdKmh = obj.optDouble("blur_threshold_kmh", 30.0).toFloat(),
            darkSpin = dark.getString("spin"),
            darkBlur = dark.getString("blur"),
            lightSpin = light.getString("spin"),
            lightBlur = light.getString("blur"),
        )
    }

    private fun parseStringList(arr: org.json.JSONArray): List<String> =
        (0 until arr.length()).map { arr.getString(it) }
}
