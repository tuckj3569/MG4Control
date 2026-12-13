package com.mg4.control.service

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.content.SharedPreferences
import android.os.IBinder
import android.os.Parcel
import android.os.ParcelFileDescriptor
import android.os.PowerManager
import android.os.SystemClock
import android.provider.Settings
import android.system.Os
import android.system.OsConstants
import android.system.StructPollfd
import com.mg4.control.debug.AppLogger
import com.mg4.control.util.FirmwareInfo
import com.mg4.control.util.GarageMode
import java.io.ByteArrayOutputStream
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/** Ferme le premier panneau SAIC du démarrage et peut relayer les suivants. */
internal class SaicHvacPanel(context: Context) {
    companion object {
        private const val TAG = "MG4_HVAC_SAIC"
        private const val PREFS = "mg4_settings"
        private const val KEY = "hide_saic_hvac_at_startup"
        private const val KEY_POPUP = "replace_saic_hvac_panel"
        private const val KEY_DEMARRAGE_FERME = "saic_hvac_closed_boot"
        const val KEYCODE = 0x120
        private const val TITRE = "hvac page"
        private const val DELAI_MAX_MS = 1_500L
        private const val LECTURE_MAX_MS = 400L
        private const val SONDE_MS = 400L
        private const val FAST_CHECK_MS = 12L
        private const val FRAME_BUDGET_MS = 16.0
        private const val ATTENTE_MS = 1_000L
        private const val TX_FERMER = 2
        private const val SYSTEM_UI = "com.android.systemui"
        private val SERVICE by lazy { ComponentName(SYSTEM_UI, "$SYSTEM_UI.StartActivityService") }
        private val INTERFACES = setOf(
            "$SYSTEM_UI.IStartActivityService", // SWI133, SWI165 et certaines versions de SWI68
            "com.saicmotor.sdk.external.IPageService", // SWI68 : closeHvac
        )
        private val ENTETE = Regex("""(?m)^\h*Window #\d+\h+""")
        private val FENETRE = Regex("""Window\{\S+\s+u\d+ ${Regex.escape(TITRE)}\}:""")
        private val CADRE = Regex("""(?m)^\h*mFrame=\[(-?\d+),(-?\d+)\]\[(-?\d+),(-?\d+)\]""")
        private val PAQUET = Regex("""\bpackage=com\.android\.systemui(?:\s|$)""")

        fun supported(): Boolean = when (FirmwareInfo.getGeneration()) {
            FirmwareInfo.Gen.SWI133, FirmwareInfo.Gen.SWI165, FirmwareInfo.Gen.SWI68 -> true
            else -> false
        }

        fun isOn(ctx: Context): Boolean {
            val prefs = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            // Le remplacement déjà choisi avant la séparation des options reste actif.
            return prefs.getBoolean(KEY, prefs.getBoolean(KEY_POPUP, false))
        }

        fun isPopupOn(ctx: Context): Boolean =
            ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getBoolean(KEY_POPUP, false)

        fun setOn(ctx: Context, on: Boolean) {
            ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putBoolean(KEY, on).apply()
            AppLogger.i(TAG, "Fermeture du panneau SAIC au démarrage : ${if (on) "activée" else "désactivée"}")
        }

        fun setPopupOn(ctx: Context, on: Boolean) {
            // Fige le choix principal hérité avant de modifier l'ancien réglage de remplacement.
            ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
                .putBoolean(KEY, isOn(ctx)).putBoolean(KEY_POPUP, on).apply()
            AppLogger.i(TAG, "Remplacement des panneaux SAIC suivants : ${if (on) "activé" else "désactivé"}")
        }

        /** Mesure de latence d'interception HVAC (Gate 1A : objectif ≤ 16 ms). */
        internal data class LatencyRecord(
            val triggerToCloseMs: Double,
            val withinOneFrame: Boolean,
            val usedPreboundBinder: Boolean,
        )

        @Volatile
        var lastLatencyMs: Double? = null
            private set

        @Volatile
        var withinFrameHits: Int = 0
            private set

        @Volatile
        var totalIntercepts: Int = 0
            private set

        internal fun recordLatency(startNanos: Long, endNanos: Long, prebound: Boolean): LatencyRecord {
            val ms = ((endNanos - startNanos).coerceAtLeast(0L)) / 1_000_000.0
            val ok = ms <= FRAME_BUDGET_MS
            lastLatencyMs = ms
            totalIntercepts++
            if (ok) withinFrameHits++
            return LatencyRecord(ms, ok, prebound)
        }

        internal fun resetLatencyForTest() {
            lastLatencyMs = null
            withinFrameHits = 0
            totalIntercepts = 0
        }

        /** SystemUI garde la vue attachée et la fait glisser au-dessus de l'écran pour la cacher. */
        internal fun estVisible(dump: String): Boolean = ENTETE.split(dump).any { bloc ->
            if (!FENETRE.matches(bloc.lineSequence().firstOrNull()?.trim().orEmpty())) return@any false
            if (!PAQUET.containsMatchIn(bloc) || "mDisplayId=0 " !in bloc ||
                "mHasSurface=true " !in bloc || "isReadyForDisplay()=true " !in bloc ||
                "mViewVisibility=0x0 " !in bloc || "mObscured=true" in bloc ||
                "mPolicyVisibility=false" in bloc) return@any false
            val cadre = CADRE.find(bloc) ?: return@any false
            val (gauche, haut, droite, bas) = cadre.groupValues.drop(1).map { it.toIntOrNull() ?: return@any false }
            droite > maxOf(gauche, 0) && bas > maxOf(haut, 0)
        }
    }

    private val app = context.applicationContext
    private val prefs = app.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
    private val demarrage = Demarrage(prefs)
    private val ecran = app.getSystemService(PowerManager::class.java)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val appui = Channel<Long>(Channel.CONFLATED)
    private var surveillance: Job? = null
    private var appuiLong = false
    private val changement = SharedPreferences.OnSharedPreferenceChangeListener { _, cle ->
        if (cle == KEY || cle == KEY_POPUP) actualiser()
    }
    @Volatile private var windowManager: IBinder? = null

    /** Liaison persistante pré-établie vers SystemUI StartActivityService (supprime le coût bindService à chaud). */
    @Volatile private var cachedBinder: IBinder? = null
    @Volatile private var cachedInterface: String? = null
    @Volatile private var persistentBound = false
    private val persistentConn = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName, binder: IBinder) {
            scope.launch(Dispatchers.IO) {
                val iface = runCatching { binder.interfaceDescriptor }.getOrNull()
                if (iface != null && iface in INTERFACES) {
                    cachedBinder = binder
                    cachedInterface = iface
                    AppLogger.i(TAG, "Liaison persistante SystemUI prête ($iface)")
                } else {
                    AppLogger.w(TAG, "Liaison persistante SystemUI : interface inconnue ($iface)")
                }
            }
        }

        override fun onServiceDisconnected(name: ComponentName) {
            cachedBinder = null
            cachedInterface = null
            AppLogger.w(TAG, "Liaison persistante SystemUI déconnectée")
        }

        override fun onBindingDied(name: ComponentName) {
            cachedBinder = null
            cachedInterface = null
            persistentBound = false
            AppLogger.w(TAG, "Liaison persistante SystemUI morte → reconnexion")
            if (autorise()) prebindSystemUi()
        }

        override fun onNullBinding(name: ComponentName) {
            cachedBinder = null
            cachedInterface = null
            persistentBound = false
        }
    }

    private val wakeListener = object : VehicleContextBus.Listener {
        override fun onSuspendWake(sleepDurationMs: Long) {
            if (!autorise()) return
            val alive = cachedBinder?.isBinderAlive == true
            if (!alive) {
                AppLogger.i(TAG, "Réveil Suspend-to-RAM : reconnexion SystemUI StartActivityService")
                unbindPersistent()
                prebindSystemUi()
            }
        }
    }

    fun demarrer() {
        prefs.registerOnSharedPreferenceChangeListener(changement)
        VehicleContextBus.addListener(wakeListener)
        actualiser()
    }

    fun stop() {
        prefs.unregisterOnSharedPreferenceChangeListener(changement)
        VehicleContextBus.removeListener(wakeListener)
        unbindPersistent()
        scope.cancel()
    }

    private fun prebindSystemUi() {
        if (persistentBound && cachedBinder?.isBinderAlive == true) return
        val ok = runCatching {
            app.bindService(Intent().setComponent(SERVICE), persistentConn, Context.BIND_AUTO_CREATE)
        }.getOrDefault(false)
        persistentBound = ok
        if (!ok) AppLogger.w(TAG, "Pré-liaison SystemUI StartActivityService refusée")
    }

    private fun unbindPersistent() {
        if (persistentBound) {
            runCatching { app.unbindService(persistentConn) }
            persistentBound = false
        }
        cachedBinder = null
        cachedInterface = null
    }

    fun actualiser() {
        if (!autorise()) {
            surveillance?.cancel()
            surveillance = null
            unbindPersistent()
            appui.tryReceive()
            appuiLong = false
            return
        }
        prebindSystemUi()
        if (surveillance?.isActive == true) return
        AppLogger.i(TAG, "Surveillance du panneau SAIC active (${FirmwareInfo.getGeneration()})")
        surveillance = scope.launch { observer() }
    }

    /** La touche accélère la prochaine lecture. Le bandeau et les firmwares sans signal passent par la sonde. */
    fun touche(down: Boolean, long: Boolean) {
        if (down) {
            appuiLong = long
            return
        }
        val ignorer = appuiLong || long
        appuiLong = false
        if (!ignorer && surveillance?.isActive == true && !VehicleContextBus.inReverseYield) {
            val triggerNanos = SystemClock.elapsedRealtimeNanos()
            AppLogger.i(TAG, "Touche clim relâchée (fast-path)")
            appui.trySend(triggerNanos)
        }
    }

    private fun autorise() = isOn(app) && !GarageMode.isOn(app) && supported()

    /** Une tentative par ouverture confirmée, même si plusieurs sondes voient la même fenêtre. */
    internal class Ouvertures {
        private var visible = false

        fun nouvelle(valeur: Boolean?): Boolean {
            if (valeur == null) return false
            val ouverture = valeur && !visible
            visible = valeur
            return ouverture
        }
    }

    internal enum class Action { AUCUNE, FERMER, REMPLACER }

    /** Le compteur Android survit aux relances de MG4Control et ne change pas avec l'écran. */
    internal class Demarrage(private val prefs: SharedPreferences) {
        fun attendPremiereFermeture(compteur: Int): Boolean =
            compteur >= 0 && prefs.getInt(KEY_DEMARRAGE_FERME, -1) != compteur

        fun confirmerFermeture(compteur: Int) {
            if (compteur >= 0) prefs.edit().putInt(KEY_DEMARRAGE_FERME, compteur).apply()
        }

        fun action(compteur: Int, popup: Boolean): Action = when {
            attendPremiereFermeture(compteur) -> Action.FERMER
            popup -> Action.REMPLACER
            else -> Action.AUCUNE
        }
    }

    private fun compteurDemarrage(): Int {
        val compteur = runCatching { Settings.Global.getInt(app.contentResolver, Settings.Global.BOOT_COUNT, -1) }
            .getOrDefault(-1)
        if (compteur < 0) AppLogger.w(TAG, "Compteur de démarrage Android indisponible, fermeture au démarrage indisponible")
        return compteur
    }

    private suspend fun observer() {
        val ouvertures = Ouvertures()
        val compteur = compteurDemarrage()
        var derniereErreur: String? = null
        var premiereLecture = true
        var pendingTriggerNanos: Long? = null
        while (currentCoroutineContext().isActive && autorise()) {
            // Fermeture seule déjà faite : plus de sondes jusqu'à un changement d'option.
            if (demarrage.action(compteur, isPopupOn(app)) == Action.AUCUNE) {
                AppLogger.i(TAG, "Aucune fermeture en attente, panneaux suivants conservés")
                return
            }
            if (ecran?.isInteractive != true || VehicleContextBus.inReverseYield) {
                ouvertures.nouvelle(false)
                appui.tryReceive()
                pendingTriggerNanos = null
                delay(ATTENTE_MS)
                continue
            }
            val lecture = withContext(Dispatchers.IO) { runCatching { panneauVisible() } }
            val erreur = lecture.exceptionOrNull()?.let { it.cause?.message ?: it.message ?: it.javaClass.simpleName }
            if (erreur != null && erreur != derniereErreur) AppLogger.w(TAG, "Lecture du panneau SAIC : $erreur")
            val visible = lecture.getOrNull()
            if (visible != null && (premiereLecture || derniereErreur != null)) {
                AppLogger.i(TAG, "Lecture du panneau SAIC disponible")
                premiereLecture = false
            }
            derniereErreur = erreur
            if (ouvertures.nouvelle(visible) && autorise()) {
                val triggerNanos = pendingTriggerNanos ?: SystemClock.elapsedRealtimeNanos()
                pendingTriggerNanos = null
                val action = demarrage.action(compteur, isPopupOn(app))
                if (action == Action.AUCUNE) return
                val fermetureSeule = action == Action.FERMER
                AppLogger.i(TAG, if (fermetureSeule)
                    "Première ouverture du panneau SAIC au démarrage Android #$compteur, fermeture seule"
                    else "Panneau SAIC visible, tentative de remplacement")
                when (withTimeoutOrNull(DELAI_MAX_MS) { remplacer(compteur, triggerNanos) }) {
                    null -> AppLogger.w(TAG, "Panneau SAIC : remplacement expiré")
                    false -> AppLogger.w(TAG, "Panneau SAIC conservé, remplacement indisponible")
                    true -> AppLogger.i(TAG, if (fermetureSeule)
                        "Premier panneau SAIC fermé sans ouvrir le pop-up MG4Control"
                        else "Panneau SAIC relayé par MG4Control")
                }
            }
            // La demande physique et la mise en page de SystemUI sont asynchrones.
            val raccourci = withTimeoutOrNull(if (visible == null) ATTENTE_MS else SONDE_MS) { appui.receive() }
            if (raccourci != null) {
                pendingTriggerNanos = raccourci
                // Fast-path : si la liaison persistante est déjà chaude, ferme immédiatement puis vérifie sous 12 ms.
                val preBinder = cachedBinder?.takeIf { it.isBinderAlive }
                val preIface = cachedInterface
                if (preBinder != null && preIface != null && isPopupOn(app) && !demarrage.attendPremiereFermeture(compteur)) {
                    val closed = withContext(Dispatchers.IO) { fermer(preBinder, preIface) }
                    if (closed) {
                        val rec = recordLatency(raccourci, SystemClock.elapsedRealtimeNanos(), prebound = true)
                        AppLogger.i(
                            TAG,
                            "[LATENCY] hardkey fast-close=%.2f ms (<=16ms=%s, prebound=%s)"
                                .format(java.util.Locale.US, rec.triggerToCloseMs, rec.withinOneFrame, rec.usedPreboundBinder)
                        )
                        HvacPopupOverlay.toggle(app)
                        pendingTriggerNanos = null
                    }
                }
                delay(FAST_CHECK_MS)
            }
        }
    }

    private suspend fun remplacer(compteur: Int, triggerNanos: Long): Boolean {
        val preBinder = cachedBinder?.takeIf { it.isBinderAlive }
        val preIface = cachedInterface
        if (preBinder != null && preIface != null) {
            val ok = executeReplace(compteur, preBinder, preIface, triggerNanos, prebound = true)
            if (ok) return true
            // Fallback sur une liaison fraîche si la liaison en cache a échoué
            cachedBinder = null
            cachedInterface = null
        }

        val connexion = CompletableDeferred<IBinder?>()
        val service = object : ServiceConnection {
            override fun onServiceConnected(name: ComponentName, binder: IBinder) { connexion.complete(binder) }
            override fun onServiceDisconnected(name: ComponentName) { connexion.complete(null) }
            override fun onBindingDied(name: ComponentName) { connexion.complete(null) }
            override fun onNullBinding(name: ComponentName) { connexion.complete(null) }
        }
        val lie = runCatching { app.bindService(Intent().setComponent(SERVICE), service, Context.BIND_AUTO_CREATE) }
            .getOrDefault(false)
        if (!lie) {
            AppLogger.w(TAG, "Service de fermeture SAIC injoignable")
            return false
        }
        try {
            val binder = connexion.await() ?: return false
            val interfaceSaic = withContext(Dispatchers.IO) { runCatching { binder.interfaceDescriptor }.getOrNull() }
            if (interfaceSaic == null || interfaceSaic !in INTERFACES) {
                AppLogger.w(TAG, "Interface de fermeture SAIC inconnue : $interfaceSaic")
                return false
            }
            return executeReplace(compteur, binder, interfaceSaic, triggerNanos, prebound = false)
        } finally {
            runCatching { app.unbindService(service) }
        }
    }

    private suspend fun executeReplace(
        compteur: Int,
        binder: IBinder,
        interfaceSaic: String,
        triggerNanos: Long,
        prebound: Boolean,
    ): Boolean {
        if (demarrage.attendPremiereFermeture(compteur)) {
            return withContext(Dispatchers.IO) {
                val ferme = autorise() && fermer(binder, interfaceSaic)
                if (ferme) {
                    demarrage.confirmerFermeture(compteur)
                    val rec = recordLatency(triggerNanos, SystemClock.elapsedRealtimeNanos(), prebound)
                    AppLogger.i(
                        TAG,
                        "[LATENCY] startup-close=%.2f ms (<=16ms=%s, prebound=%s)"
                            .format(java.util.Locale.US, rec.triggerToCloseMs, rec.withinOneFrame, rec.usedPreboundBinder)
                    )
                }
                ferme
            }
        }
        // 4-Tier Display Priority (Tier 3 — Active Keeper Countdown):
        // When Car Keeper countdown is active, close the stock SAIC panel without opening
        // HvacPopupOverlay so the driver stays on the 15 s live-editable Keeper countdown screen.
        if (PreClimate.etat?.phase == PreClimate.Phase.COUNTDOWN) {
            return withContext(Dispatchers.IO) {
                val closed = autorise() && !VehicleContextBus.inReverseYield && fermer(binder, interfaceSaic)
                if (closed) {
                    val rec = recordLatency(triggerNanos, SystemClock.elapsedRealtimeNanos(), prebound)
                    AppLogger.i(
                        TAG,
                        "[LATENCY] keeper-countdown-suppress=%.2f ms (<=16ms=%s, prebound=%s)"
                            .format(java.util.Locale.US, rec.triggerToCloseMs, rec.withinOneFrame, rec.usedPreboundBinder)
                    )
                }
                closed
            }
        }
        return HvacPopupOverlay.remplacerPanneauSaic(app, { autorise() && isPopupOn(app) && !VehicleContextBus.inReverseYield }) {
            withContext(Dispatchers.IO) {
                val ok = autorise() && isPopupOn(app) && !VehicleContextBus.inReverseYield && fermer(binder, interfaceSaic)
                if (ok) {
                    val rec = recordLatency(triggerNanos, SystemClock.elapsedRealtimeNanos(), prebound)
                    AppLogger.i(
                        TAG,
                        "[LATENCY] panel-replace=%.2f ms (<=16ms=%s, prebound=%s)"
                            .format(java.util.Locale.US, rec.triggerToCloseMs, rec.withinOneFrame, rec.usedPreboundBinder)
                    )
                }
                ok
            }
        }
    }

    /** Les deux interfaces connues ferment le panneau avec la transaction synchrone 2. */
    private fun fermer(binder: IBinder, interfaceSaic: String): Boolean {
        val message = Parcel.obtain()
        val reponse = Parcel.obtain()
        return try {
            message.writeInterfaceToken(interfaceSaic)
            check(binder.transact(TX_FERMER, message, reponse, 0))
            reponse.readException()
            AppLogger.i(TAG, "Fermeture du panneau SAIC demandée ($interfaceSaic)")
            true
        } catch (e: Exception) {
            AppLogger.w(TAG, "Fermeture du panneau SAIC refusée : ${e.javaClass.simpleName} ${e.message}")
            false
        } finally {
            message.recycle()
            reponse.recycle()
        }
    }

    /** Diagnostic ciblé de WindowManager, borné et lu hors du fil principal. */
    private fun panneauVisible(): Boolean {
        val wm = windowManager?.takeIf { it.isBinderAlive } ?: checkNotNull(
            Class.forName("android.os.ServiceManager").getMethod("getService", String::class.java)
                .invoke(null, "window") as? IBinder
        ) { "WindowManager injoignable" }.also { windowManager = it }
        val (lecture, ecriture) = ParcelFileDescriptor.createPipe()
        val dump = lecture.use { entree ->
            ecriture.use { wm.dumpAsync(it.fileDescriptor, arrayOf("-a", TITRE)) }
            checkNotNull(lireDiagnostic(entree)) { "délai ou taille limite de la lecture WindowManager" }
        }
        check("Permission Denial" !in dump) { "lecture de WindowManager refusée" }
        check("WINDOW MANAGER WINDOWS" in dump || "Bad window command, or no windows match: $TITRE" in dump) {
            "format de diagnostic WindowManager inconnu"
        }
        return estVisible(dump)
    }

    private fun lireDiagnostic(entree: ParcelFileDescriptor): String? {
        val fin = SystemClock.elapsedRealtime() + LECTURE_MAX_MS
        val fd = entree.fileDescriptor
        val evenement = StructPollfd().apply {
            this.fd = fd
            events = OsConstants.POLLIN.toShort()
        }
        val sondes = arrayOf(evenement)
        val octets = ByteArrayOutputStream()
        val bloc = ByteArray(4096)
        while (octets.size() < 64 * 1024) {
            val reste = fin - SystemClock.elapsedRealtime()
            if (reste <= 0 || Os.poll(sondes, reste.toInt()) == 0) return null
            val taille = Os.read(fd, bloc, 0, bloc.size)
            if (taille == 0) return octets.toString(Charsets.UTF_8.name())
            octets.write(bloc, 0, taille)
        }
        return null
    }
}
