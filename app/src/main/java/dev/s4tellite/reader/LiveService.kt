package dev.s4tellite.reader

import android.content.Intent
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import androidx.car.app.CarAppService
import androidx.car.app.CarContext
import androidx.car.app.Screen
import androidx.car.app.ScreenManager
import androidx.car.app.Session
import androidx.car.app.connection.CarConnection
import androidx.car.app.constraints.ConstraintManager
import androidx.car.app.model.Action
import androidx.car.app.model.CarIcon
import androidx.car.app.model.GridItem
import androidx.car.app.model.GridTemplate
import androidx.car.app.model.Header
import androidx.car.app.model.ItemList
import androidx.car.app.model.ListTemplate
import androidx.car.app.model.Pane
import androidx.car.app.model.PaneTemplate
import androidx.car.app.model.ParkedOnlyOnClickListener
import androidx.car.app.model.Row
import androidx.car.app.model.Template
import androidx.car.app.model.Toggle
import androidx.car.app.validation.HostValidator
import androidx.core.graphics.drawable.IconCompat
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LiveData
import androidx.lifecycle.MutableLiveData
import androidx.lifecycle.Observer
import java.util.concurrent.Executors

internal val liveStatus = MutableLiveData("Open the app on the MMI")
internal val pairingReady = MutableLiveData<Boolean>()
internal val projectedFrame = MutableLiveData<PanelFrame?>()

open class LiveService : CarAppService() {
    override fun createHostValidator(): HostValidator = HostValidator.Builder(this)
        .addAllowedHosts(androidx.car.app.R.array.hosts_allowlist_sample)
        .build()

    override fun onCreateSession(): Session = VgateSession()
}

// The car session owns the link. Moving between its pages never opens another socket.
internal class VgateSession : Session(), DefaultLifecycleObserver {
    val monitor = Monitor()
    // The transparent car asset contains no readings.
    val vehicle by lazy {
        vehicleBitmap(carContext, small = true)?.let { CarIcon.Builder(IconCompat.createWithBitmap(it)).build() }
    }
    private val main = Handler(Looper.getMainLooper())
    private val worker = Executors.newSingleThreadExecutor()
    private var active: LiveSession? = null
    private lateinit var launch: CockpitLaunch
    private lateinit var diagnostics: PhoneReport
    @Volatile private var selected = PollProfile.menu
    @Volatile private var visible = false
    private var polling = false
    private val closeHidden = Runnable { if (!visible) stop() }
    private var projection: LiveData<Int>? = null
    private val disconnect = Observer<Int> { type ->
        if (!visible && type == CarConnection.CONNECTION_TYPE_NOT_CONNECTED) stop()
    }
    var screen: Screen? = null
    val running get() = active != null
    private val expire = Runnable { refresh() }
    private var lastDraw = 0L
    private val draw = Runnable { refresh() }

    fun setPanel(panel: Panel) {
        selected = PollProfile.dashboard(panel)
        carContext.cockpitSettings.edit().putString(LAST_PANEL, panel.name).apply()
    }

    fun showMenu() {
        selected = PollProfile.menu
    }

    fun showDiagnostics(page: Page?) {
        selected = PollProfile.diagnostics(page)
    }

    fun recordFrame(panel: Panel, frame: PanelFrame, layout: StripSpace) {
        if (running) diagnostics.recordFrame(panel, frame, layout, SystemClock.elapsedRealtime())
    }

    init {
        lifecycle.addObserver(this)
        // Clear an earlier setup failure without initiating a connection from the phone.
        pairingReady.observe(this) { ready ->
            if (ready && !running && monitor.setupFailed) stop()
        }
    }

    override fun onCreateScreen(intent: Intent): Screen {
        launch = CockpitLaunch(preferredPanel(carContext), carContext.cockpitSettings.getBoolean(AUTO_CONNECT, true))
        if (launch.automatic) setPanel(launch.first) else showMenu()
        val menu = PanelPicker(carContext, this)
        if (!launch.automatic) return menu
        // The host pushes the returned screen. Preload the menu underneath for OEM Back.
        carContext.getCarService(ScreenManager::class.java).push(menu)
        return PanelScreen(carContext, this, launch.first)
    }

    override fun onStart(owner: LifecycleOwner) {
        cancelClose()
        val now = SystemClock.elapsedRealtime()
        val action = launch.onShow(now, running)
        if (action == CockpitLaunch.Action.RESUME) {
            monitor.resume()
            diagnostics.resume(now)
        } else if (running) {
            // The elapsed-time deadline also applies if the main thread slept through the timer.
            stop()
        }
        visible = true
        if (action == CockpitLaunch.Action.CONNECT) start(automatic = true) else refresh()
    }

    override fun onStop(owner: LifecycleOwner) {
        visible = false
        val now = SystemClock.elapsedRealtime()
        if (!launch.onHide(now, running, polling)) return stop()
        diagnostics.pause(now)
        refresh()
        main.postDelayed(closeHidden, launch.pauseLimitMs)
        // The session lifecycle is stopped. Observe disconnect only until resume or close.
        projection = CarConnection(carContext.applicationContext).type
        projection?.observeForever(disconnect)
    }

    private fun cancelClose() {
        main.removeCallbacks(closeHidden)
        projection?.removeObserver(disconnect)
        projection = null
    }

    override fun onDestroy(owner: LifecycleOwner) {
        visible = false
        stop()
        worker.shutdownNow()
    }

    fun start(automatic: Boolean = false) {
        if (!visible || running) return
        val context = carContext.applicationContext
        diagnostics = PhoneReport(context, automatic)
        val settings = context.cockpitSettings
        val hint = settings.getInt("canProtocol", 0).takeIf { it == 6 || it == 8 }
        lateinit var job: LiveSession
        job = LiveSession(
            open = { openVgate(context) },
            selection = { if (visible) selected else PollProfile.paused }, protocolHint = hint,
            onProtocol = { number ->
                main.post {
                    if (active === job && (number == 6 || number == 8)) {
                        settings.edit().putInt("canProtocol", number).apply()
                    }
                }
            },
            report = { event ->
                val receivedAt = SystemClock.elapsedRealtime()
                main.post {
                    if (active === job) {
                        when (event) {
                            LiveEvent.FirstSweep -> polling = true
                            is LiveEvent.Retry -> polling = false
                            is LiveEvent.Stopped -> {
                                polling = false
                                active = null
                                launch.clear()
                                cancelClose()
                            }
                            else -> Unit
                        }
                        diagnostics.record(event, receivedAt)
                        monitor.update(event, receivedAt)
                        if (!visible && event is LiveEvent.Retry) return@post stop()
                        // Track already coalesces sensor and car frames at the surface. Avoid a
                        // second wait for a new RPM or pressure reply on its way to that queue.
                        when (event) {
                            is LiveEvent.Reading -> if (selected.panel == Panel.TRACK &&
                                (Channel.RPM in event.values || Channel.PRESSURE_A in event.values)
                            ) refresh() else requestFrame()
                            is LiveEvent.Sample, is LiveEvent.Misfire -> requestFrame()
                            else -> refresh()
                        }
                    }
                }
            }
        )
        active = job
        monitor.update(LiveEvent.Connecting, SystemClock.elapsedRealtime())
        refresh()
        worker.execute(job::run)
    }

    fun stop(byUser: Boolean = false) {
        cancelClose()
        polling = false
        if (byUser) launch.clear()
        val old = active
        active = null
        val now = SystemClock.elapsedRealtime()
        if (old != null) {
            old.cancel()
            diagnostics.record(LiveEvent.Stopped(if (byUser) "Stopped by user" else "MMI closed"), now)
        }
        monitor.update(LiveEvent.Stopped("Off · Press to connect"), now)
        refresh()
    }

    // Keep every reading for diagnostics, but coalesce bursts before drawing.
    private fun requestFrame() {
        val interval = if (screen == null) 80L else 500L
        val wait = interval - (SystemClock.elapsedRealtime() - lastDraw)
        if (wait <= 0) refresh() else if (!main.hasCallbacks(draw)) main.postDelayed(draw, wait)
    }

    private fun refresh() {
        main.removeCallbacks(draw)
        main.removeCallbacks(expire)
        val now = SystemClock.elapsedRealtime()
        lastDraw = now
        liveStatus.value = if (visible) monitor.status(now) else "Open the app on the MMI"
        projectedFrame.value = if (visible) monitor.frame(now) else null
        if (!visible) return
        screen?.invalidate()
        val remaining = monitor.expiresIn(now)
        if (remaining > 0) main.postDelayed(expire, remaining)
    }
}

internal class TemperatureScreen(
    context: CarContext,
    private val session: VgateSession,
    private val page: Page?
) : Screen(context), DefaultLifecycleObserver {
    init { lifecycle.addObserver(this) }

    override fun onStart(owner: LifecycleOwner) {
        session.screen = this
        session.showDiagnostics(page)
        invalidate()
    }

    override fun onStop(owner: LifecycleOwner) {
        if (session.screen === this) session.screen = null
    }

    private val artwork = GaugeArtwork()

    private fun open(target: Page) = ParkedOnlyOnClickListener.create {
        screenManager.push(TemperatureScreen(carContext, session, target))
    }

    private fun dashboard(now: Long): GridTemplate {
        val header = Header.Builder().setTitle("s4tellite · °C · Unverified")
            .setStartHeaderAction(Action.BACK)
            .addEndHeaderAction(Action.Builder().setTitle("Vgate").setOnClickListener(open(Page.OVERVIEW)).build())
            .build()
        val grid = ItemList.Builder()
        val limit = carContext.getCarService(ConstraintManager::class.java)
            .getContentLimit(ConstraintManager.CONTENT_LIMIT_TYPE_GRID)
        for (gauge in session.monitor.gauges(now).take(limit)) {
            grid.addItem(GridItem.Builder().setTitle(gauge.instrument.label)
                .setImage(artwork.icon(gauge), GridItem.IMAGE_TYPE_LARGE)
                .setOnClickListener(open(gauge.instrument.page)).build())
        }
        val template = GridTemplate.Builder().setHeader(header).setSingleList(grid.build())
        if (carContext.carAppApiLevel >= 8) template.setItemSize(GridTemplate.ITEM_SIZE_MEDIUM)
        return template.build()
    }

    override fun onGetTemplate(): Template {
        val now = SystemClock.elapsedRealtime()
        if (page == null) return dashboard(now)
        val monitor = session.monitor
        val header = Header.Builder().setTitle("${page.title} · Unverified")
            .setStartHeaderAction(Action.BACK)
            .build()
        val lines = monitor.rows(page, now)
        if (page == Page.OVERVIEW) {
            val pane = Pane.Builder()
            session.vehicle?.let { pane.setImage(it) }
            pane.addRow(Row.Builder().setTitle("Vgate").addText(monitor.status(now).substringBefore(" · Press")).build())
            val summary = Row.Builder().setTitle(if (monitor.showPeaks) "Peak temperatures" else "Temperatures")
            lines.forEach { summary.addText(it.text) }
            pane.addRow(summary.build())
            val link = if (session.running) {
                Action.Builder().setTitle("Stop").setOnClickListener { session.stop(byUser = true) }
            } else {
                Action.Builder().setTitle("Connect").setOnClickListener(ParkedOnlyOnClickListener.create { session.start() })
            }
            pane.addAction(link.build())
            pane.addAction(Action.Builder().setTitle(Page.HOME.title).setOnClickListener(open(Page.HOME)).build())
            return PaneTemplate.Builder(pane.build()).setHeader(header).build()
        }
        val items = ItemList.Builder()
        for (line in lines) {
            val row = Row.Builder().setTitle(line.title).addText(line.text)
            val destination = line.destination
            if (destination != null) row.setOnClickListener(open(destination)).setBrowsable(true)
            items.addItem(row.build())
        }
        if (page == Page.STATUS) {
            val toggle = Toggle.Builder { enabled ->
                monitor.showPeaks = enabled
                invalidate()
            }.setChecked(monitor.showPeaks).build()
            items.addItem(Row.Builder().setTitle("Show peaks").setToggle(toggle).build())
        }
        // The standard header Back and OEM key work on every page. Keep all six slots for data.
        return ListTemplate.Builder().setHeader(header).setSingleList(items.build()).build()
    }
}
