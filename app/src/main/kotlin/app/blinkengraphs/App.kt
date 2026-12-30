package app.blinkengraphs

import android.Manifest
import android.app.ActivityManager
import android.app.Application
import android.app.ApplicationExitInfo
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.system.OsConstants
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.core.content.edit
import app.blinkengraphs.LookupStore.Companion.quoted
import app.blinkengraphs.core.Check
import app.blinkengraphs.core.ChosenTarget
import app.blinkengraphs.core.Defaults
import app.blinkengraphs.core.IpVersion
import app.blinkengraphs.core.Link
import app.blinkengraphs.core.LinkKind
import app.blinkengraphs.core.Measurements
import app.blinkengraphs.core.Probe
import app.blinkengraphs.core.Recents
import app.blinkengraphs.core.Redactor
import app.blinkengraphs.core.Report
import app.blinkengraphs.core.Snapshot
import app.blinkengraphs.core.TargetJudge
import app.blinkengraphs.core.TargetOptions
import app.blinkengraphs.core.TargetPlan
import app.blinkengraphs.core.Theme
import app.blinkengraphs.core.ThemeCatalog
import app.blinkengraphs.core.parseJson
import app.blinkengraphs.lookups.InternetProvider
import app.blinkengraphs.lookups.LookupLog
import app.blinkengraphs.lookups.Outline
import app.blinkengraphs.lookups.Recog
import app.blinkengraphs.lookups.tidy
import app.blinkengraphs.net.LinkWatcher
import app.blinkengraphs.net.LookupSockets
import app.blinkengraphs.net.quietly
import java.io.File
import java.time.Instant
import java.time.format.DateTimeFormatter
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

class App : Application() {
    /** Made when the screen first asks, so a process started for anything else does nothing. */
    val model by lazy { AppModel(this) }

    override fun onCreate() {
        super.onCreate()
        // The system keeps that a crash happened, not where. This stays on the device until the person shares a report.
        val before = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, e ->
            quietly { File(filesDir, AppModel.CRASH_FILE).writeText("app ${BuildConfig.VERSION_NAME}, ${Instant.now()}\n${e.stackTraceToString().take(16_384)}\n") }
            before?.uncaughtException(thread, e)
        }
    }
}

/** The target's four views. */
enum class TargetView(val label: String) { CONNECTION("Connection"), DOMAIN("Domain"), EMAIL("Email"), SERVICES("Services") }
enum class Appearance(val label: String) { SYSTEM("System"), LIGHT("Light"), DARK("Dark") }

/** Everything the screen draws and every choice the person makes. Main thread only. */
class AppModel(private val context: Context, /** False for demo data, which stands still. */ val live: Boolean = true) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private fun asset(name: String) = context.assets.open(name).use { it.readBytes().decodeToString() }
    private fun spec(name: String) = asset("spec/$name")

    val defaults = Defaults(parseJson(spec("defaults.json")), parseJson(spec("check-up.json")))
    val licences: String by lazy {
        listOf(
            "blinkengraphs" to asset("LICENSE"), "Recog, for naming services" to Recog.license, "RE2/J" to asset("re2j.txt"), "Brotli" to asset("brotli.txt"),
            "Kotlin, kotlinx, AndroidX and Material Icons" to asset("Apache-2.0.txt"),
        ).joinToString("\n\n\n") { (name, text) -> "$name\n\n${text.trim()}" }
    }

    // MARK: The person's choices, kept between launches

    private val kept = context.getSharedPreferences("settings", Context.MODE_PRIVATE)
    private val home = ChosenTarget.of(defaults.presets.first { it.host != Probe.GATEWAY }, defaults.presets)
    var target by mutableStateOf(kept.getString("target", null)?.let { ChosenTarget.of(it, defaults.presets) } ?: home)
        private set
    var options by mutableStateOf(readOptions())
        private set
    var recents by mutableStateOf(Recents(kept.getString("recents", null).orEmpty().lines().mapNotNull { ChosenTarget.of(it, defaults.presets) }, defaults.recentTargets))
        private set
    var appearance by mutableStateOf(Appearance.entries.firstOrNull { it.name == kept.getString("appearance", null) } ?: Appearance.SYSTEM)
        private set
    private var lightTheme by mutableStateOf(kept.getString("themeLight", null) ?: defaults.lightTheme)
    private var darkTheme by mutableStateOf(kept.getString("themeDark", null) ?: defaults.darkTheme)
    var view by mutableStateOf(TargetView.CONNECTION)

    val plan: TargetPlan get() = TargetPlan(target, options, defaults)
    val isDefault get() = target == home && options == TargetOptions() && recents.typed.isEmpty()

    fun use(new: ChosenTarget) {
        target = new
        recents = recents.using(new)
        kept.edit { putString("target", new.text); putString("recents", recents.typed.joinToString("\n") { it.text }) }
        replan()
    }

    fun forget(old: ChosenTarget) { recents = recents.without(old); kept.edit { putString("recents", recents.typed.joinToString("\n") { it.text }) } }

    fun set(new: TargetOptions) {
        options = new
        kept.edit {
            putString("via", new.via); putInt("interval", new.intervalMs); putString("version", new.version?.text)
            putStringSet("off", new.off.map { it.text }.toSet()); putInt("port", new.port ?: 0)
        }
        replan()
    }

    private fun readOptions() = TargetOptions(
        kept.getString("via", null) ?: Probe.AUTO, kept.getInt("interval", 1000).takeIf { it in defaults.intervalsMs } ?: 1000,
        kept.getString("version", null)?.let(IpVersion::named), Check.entries.filter { it.text in kept.getStringSet("off", null).orEmpty() }.toSet(),
        kept.getInt("port", 0).takeIf { it in 1..65535 },
    )

    fun reset() {
        target = home
        recents = recents.copy(typed = emptyList())
        kept.edit { remove("target"); remove("recents") }
        set(TargetOptions())
    }

    fun set(new: Appearance) { appearance = new; kept.edit { putString("appearance", new.name) } }

    // MARK: Themes

    private val themeFiles = File(context.filesDir, "themes")
    private val shipped = ThemeCatalog.of(
        Theme.blinkengraphs(spec("tokens/blinkengraphs.tokens.json"), spec("tokens/blinkengraphs.light.tokens.json")),
        context.assets.list("spec/tokens/themes").orEmpty().map { spec("tokens/themes/$it") },
    )
    var themes by mutableStateOf(themeFiles.listFiles().orEmpty().sortedBy { it.name }.fold(shipped) { c, f -> runCatching { c.adding(f.readText()).first }.getOrDefault(c) })
        private set

    fun theme(isDark: Boolean): Theme = themes.theme(if (isDark) darkTheme else lightTheme)
    fun choose(theme: String, isDark: Boolean) {
        if (isDark) darkTheme = theme else lightTheme = theme
        kept.edit { putString(if (isDark) "themeDark" else "themeLight", theme) }
    }

    /** Throws [Theme.Refused]; whatever it throws, nothing changes. */
    fun addTheme(text: String) {
        val (with, theme) = themes.adding(text)
        themeFiles.mkdirs()
        File(themeFiles, "${theme.id}.tokens.json").writeText(text)
        themes = with
    }

    fun removeTheme(id: String) { File(themeFiles, "$id.tokens.json").delete(); themes = themes.without(id) }

    // MARK: What is measured

    /** Android 17 and later ask before an app reaches the local network. */
    private val lanPermission = if (Build.VERSION.SDK_INT >= 37) Manifest.permission.ACCESS_LOCAL_NETWORK else null
    private fun has(permission: String) = context.checkSelfPermission(permission) == PackageManager.PERMISSION_GRANTED
    fun lanAllowed() = lanPermission?.let(::has) ?: true
    val lanRequest: Array<String> = listOfNotNull(lanPermission).toTypedArray()

    private val watcher: LinkWatcher by lazy { LinkWatcher(context) { engine.linksChanged(); scope.launch { linksChanged() } } }
    private val engine: Engine by lazy { Engine(defaults, RealWire(defaults), plan, watcher::route, ::lanAllowed) }

    var snapshot by mutableStateOf(Measurements(defaults, plan, Engine.SETTLE_S).judge(now(), 0.0))
    var names by mutableStateOf<Map<String, String>>(emptyMap())
    var addresses by mutableStateOf<Set<String>>(emptySet())
    var kinds by mutableStateOf(listOf(LinkKind.WIFI, LinkKind.CELLULAR))
    var wifiName by mutableStateOf<String?>(null)
    var provider by mutableStateOf<String?>(null)
    val lookups = LookupStore(scope)
    val services = ServiceStore(scope, ::lanAllowed)
    val speed = SpeedTest(scope, defaults)
    private var isStarted = false

    fun start() {
        if (!live || isStarted) return
        isStarted = true
        watcher.start()
        watcher.want(options.via)
        engine.start()
    }

    fun stop() {
        if (!isStarted) return
        isStarted = false
        speed.cancel()
        engine.stop()
        watcher.stop()
    }

    private fun replan() {
        if (!live) return
        if (isStarted) watcher.want(options.via)
        engine.setPlan(plan)
    }

    private fun linksChanged() {
        kinds = watcher.kinds
        wifiName = watcher.wifiName?.tidy?.ifEmpty { null }
    }

    /** After the person answers a permission request: the OS tells callbacks registered from then on. */
    fun permissionChanged() { if (isStarted) { stop(); start() } }

    /** The Wi-Fi network's name can be shown, once the person lets the OS tell it. */
    val canAskWifiName get() = live && wifiName == null && snapshot.link?.let { it.kind == LinkKind.WIFI && !it.vpn } == true && !has(Manifest.permission.ACCESS_FINE_LOCATION)

    fun testSpeed() = speed.start(watcher.route(options.via)?.network) { snapshot }

    /** Where to connect for the target; the router is known by its address on this network. */
    val targetAddress: String? get() = if (target.isGateway) snapshot.link?.gateway else target.host

    /** Pulled down: the open view's lookups again. */
    suspend fun reload() {
        val above = lookups.loadAbove(target, again = true)
        when (view) {
            TargetView.CONNECTION -> if (!target.isLocal) lookups.loadAddress(target.host, target.isPreset, again = true)
            else null
            TargetView.DOMAIN -> LookupStore.name(target)?.let { lookups.loadDomain(it, LookupStore.webPort(target), again = true) } ?: if (LookupStore.isPlace(target)) lookups.loadPlace(target, again = true) else null
            TargetView.EMAIL -> LookupStore.name(target)?.let { lookups.loadEmail(it, again = true) } ?: if (LookupStore.isPlace(target)) lookups.loadMail(target, again = true) else null
            TargetView.SERVICES -> targetAddress?.takeIf { services.sweep(target) != null }?.let { services.start(target, it) }
        }?.join()
        above?.join()
    }

    // MARK: The provider's name

    /** Each connection's last known network number: the name matters most when it is down and nothing can be looked up. */
    private val numbers = mutableMapOf<String, String>()
    private val registered = mutableStateMapOf<String, String>()
    private val asked = mutableMapOf<String, Double>()

    private fun nameProvider(s: Snapshot) {
        val key = s.link?.key?.takeIf { s.plan.options.via == Probe.AUTO }
        // IPv4's first: IPv6 can come through a tunnel broker.
        IpVersion.entries.firstNotNullOfOrNull { s.public[it]?.asn }?.let { asn -> key?.let { numbers[it] = asn } }
        val asn = numbers[key]
        provider = asn?.let { InternetProvider.known(it) ?: registered[it] }
        if (asn == null || provider != null || now() - (asked[asn] ?: 0.0) < 300) return
        asked[asn] = now()
        scope.launch { LookupSockets.network(asn)?.let(InternetProvider::name)?.let { registered[asn] = it } }
    }

    // Last, because the first value is handled before the constructor goes on, and that reads every property above.
    init {
        if (live) {
            scope.launch { engine.snapshot.collect { snapshot = it; nameProvider(it) } }
            scope.launch { engine.names.collect { names = it } }
            scope.launch { engine.addresses.collect { addresses = it } }
        }
    }

    // MARK: Report

    /** A plain-text snapshot for a bug report, with why the app last ended where that was a fault, what each view shows, and every lookup behind it. */
    fun report(redact: Boolean): String {
        val s = snapshot
        val header = listOfNotNull(
            "app ${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE})", "spec ${BuildConfig.SPEC}", "Android ${Build.VERSION.RELEASE} (${Build.VERSION.SDK_INT})",
            "target ${s.target.text}", "no check of the target has answered".takeIf { s.shown == TargetJudge.Shown.Waiting },
        )
        val probes = s.plan.schedule.map { it.probe }
        val measured = Report(
            Instant.now(), header, s.findings, facts(s.link), probes.map { Report.Row(it, s.stats[it], s.notSent[it]) },
            probes.mapNotNull { p -> s.hops[p]?.let { p to it } }, names, probes.filter { it.literalFamily != null }.map { it.host }.toSet(),
        ).text(redact) + exits() + "\n" + shown(s)
        // Last, because it can be the longest by far.
        val requests = "\nRequests and replies, oldest first" + (if (redact) ", replies left out" else "") + "\n\n"
        val whole = measured + requests + LookupLog.shared.text(s.target.host, replies = !redact, limit = MOST_REPORT - measured.length - requests.length) + "\n"
        if (!redact) return whole
        val own = s.public.values.flatMap { listOfNotNull(it.address, it.dns, it.https) }.toSet() - s.target.host
        return own.fold(whole) { text, address -> text.replace(address, Redactor(emptySet()).address(address)) }
    }

    private fun shown(s: Snapshot): String {
        val views = listOf(TargetView.CONNECTION to Outline.text(mapOf("provider" to provider, "publicAddress" to s.public, "speedTest" to speed.state))) + lookups.outline(s.target, Instant.now()) +
            listOfNotNull(services.sweep(s.target)?.let { TargetView.SERVICES to listOfNotNull(it.headline(s.target.name, ServiceStore.ALLOW_LAN)?.quoted, Outline.text(it)).joinToString("\n") })
        return "What each view shows  (- is absent or not known yet)\n" + views.groupBy({ it.first }, { it.second }).map { (view, texts) -> "\n${view.label}\n${texts.joinToString("\n")}\n" }.joinToString("")
    }

    private fun facts(link: Link?): List<Pair<String, String>> = if (link == null) listOf("Path" to "Down") else listOfNotNull(
        "Path" to "Up", "Via" to link.name, "Supports" to listOfNotNull("IPv4".takeIf { link.ipv4 }, "IPv6".takeIf { link.ipv6 }).joinToString(),
        "Gateway" to (link.gateway ?: "—"), if (link.metered) "Metered" to "yes" else null, if (lanAllowed()) null else "Local network" to "not allowed",
    )

    private val ApplicationExitInfo.isFault get() = endedForMemory || reason in setOf(
        ApplicationExitInfo.REASON_CRASH, ApplicationExitInfo.REASON_CRASH_NATIVE, ApplicationExitInfo.REASON_ANR, ApplicationExitInfo.REASON_INITIALIZATION_FAILURE,
    )

    /**
     * Only on screen: ending an app nobody sees to free memory is how Android works. A device that can't tell memory was why says
     * SIGKILL instead (https://developer.android.com/reference/android/app/ActivityManager#isLowMemoryKillReportSupported()).
     */
    private val ApplicationExitInfo.endedForMemory get() = importance <= ActivityManager.RunningAppProcessInfo.IMPORTANCE_VISIBLE &&
        (reason == ApplicationExitInfo.REASON_LOW_MEMORY ||
            reason == ApplicationExitInfo.REASON_SIGNALED && status == OsConstants.SIGKILL && !ActivityManager.isLowMemoryKillReportSupported())

    private fun exits(): String {
        val exits = context.getSystemService(ActivityManager::class.java)?.getHistoricalProcessExitReasons(null, 0, 20).orEmpty().filter { it.isFault }.take(5)
        val crash = File(context.filesDir, CRASH_FILE).takeIf { it.exists() }?.readText()
        return exits.joinToString("") { "\n== ended ${DateTimeFormatter.ISO_INSTANT.format(Instant.ofEpochMilli(it.timestamp))}: ${if (it.endedForMemory) "for memory, while on screen" else it.description ?: "reason ${it.reason}"}\n" } +
            (crash?.let { "\n== last crash\n$it" } ?: "")
    }

    companion object {
        /** A share is one Binder call, as a copy is (`ui/Actions.kt`). */
        const val MOST_REPORT = 200_000
        const val CRASH_FILE = "crash.txt"
        const val PRIVACY = "https://github.com/reconbot/blinkengraphs-android/blob/main/PRIVACY.md"
        fun now() = System.currentTimeMillis() / 1000.0
    }
}
