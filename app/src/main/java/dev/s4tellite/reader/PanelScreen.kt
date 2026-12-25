package dev.s4tellite.reader

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Rect
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.Surface
import androidx.car.app.AppManager
import androidx.car.app.CarContext
import androidx.car.app.Screen
import androidx.car.app.SurfaceCallback
import androidx.car.app.SurfaceContainer
import androidx.car.app.model.Action
import androidx.car.app.model.ActionStrip
import androidx.car.app.model.CarIcon
import androidx.car.app.model.Header
import androidx.car.app.model.ItemList
import androidx.car.app.model.ListTemplate
import androidx.car.app.model.Pane
import androidx.car.app.model.PaneTemplate
import androidx.car.app.model.ParkedOnlyOnClickListener
import androidx.car.app.model.Row
import androidx.car.app.model.Template
import androidx.car.app.navigation.model.NavigationTemplate
import androidx.core.graphics.drawable.IconCompat
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.Observer

private fun parked(title: String, onClick: () -> Unit): Action = Action.Builder().setTitle(title)
    .setOnClickListener(ParkedOnlyOnClickListener.create { onClick() }).build()

private fun Screen.parkedIcon(icon: Int, onClick: () -> Unit): Action = Action.Builder()
    .setIcon(CarIcon.Builder(IconCompat.createWithResource(carContext, icon)).build())
    .setOnClickListener(ParkedOnlyOnClickListener.create { onClick() }).build()

// Real host rows provide rotary targets. Returning from a panel restores focus in this menu.
internal class PanelPicker(context: CarContext, private val session: VgateSession) : Screen(context), DefaultLifecycleObserver {
    private var lastRunning = session.running

    init {
        lifecycle.addObserver(this)
        projectedFrame.observe(this) {
            if (session.running != lastRunning) invalidate()
        }
    }

    override fun onStart(owner: LifecycleOwner) {
        session.showMenu()
    }

    override fun onGetTemplate(): Template {
        lastRunning = session.running
        val list = ItemList.Builder()
        for (panel in Panel.entries) {
            list.addItem(Row.Builder().setTitle(panel.title).setBrowsable(true)
                .setOnClickListener(ParkedOnlyOnClickListener.create {
                    savePreferredPanel(carContext, panel)
                    screenManager.push(PanelScreen(carContext, session, panel))
                }).build())
        }
        list.addItem(Row.Builder().setTitle(carContext.getString(R.string.preview)).setBrowsable(true)
            .setEnabled(!session.running)
            .setOnClickListener(ParkedOnlyOnClickListener.create {
                if (!session.running) screenManager.push(PanelScreen(carContext, session, Panel.first, preview = true))
            }).build())
        val header = Header.Builder().setStartHeaderAction(Action.APP_ICON).setTitle("s4tellite · Parked")
            .addEndHeaderAction(parkedIcon(R.drawable.ic_original_grid) {
                screenManager.push(TemperatureScreen(carContext, session, null))
            })
            .addEndHeaderAction(parked("Vgate") { screenManager.push(TemperatureScreen(carContext, session, Page.OVERVIEW)) })
        return ListTemplate.Builder().setHeader(header.build()).setSingleList(list.build()).build()
    }
}

internal class PanelScreen(
    context: CarContext, private val session: VgateSession, private var panel: Panel, preview: Boolean = false
) : Screen(context), DefaultLifecycleObserver, SurfaceCallback {
    private val renderer = CockpitRenderer(context)
    private val appManager = context.getCarService(AppManager::class.java)
    private var surface: Surface? = null
    private var visible = false
    private val area = Rect()
    private val stable = Rect()
    private var stripLayout = SurfaceStrip()
    private val besideButtons by lazy {
        carContext.cockpitSettings.getBoolean(BESIDE_BUTTONS, true) &&
            carContext.resources.configuration.layoutDirection == android.view.View.LAYOUT_DIRECTION_LTR
    }
    private var surfaceWidth = 0
    private var surfaceHeight = 0
    private var useSurface = BuildConfig.COCKPIT_SURFACE
    private val demo = if (preview) PanelFrame.demo() else null
    private val main = Handler(Looper.getMainLooper())
    private val source by lazy { MotionSource.get(carContext) }
    private val repaint = Runnable { refresh() }
    private var lastPaint = 0L
    private var lastDial: MotionPanel? = null
    private val redrawMotion = Observer<MotionPanel> {
        if (lastDial?.sameTrackDial(it) != true) requestMotionFrame()
    }
    private val phone by lazy { PhoneSource.get(carContext) }
    private var phoneStripVisible = false
    private val redrawPhone = Observer<PhoneVitals> { if (phoneStripVisible) refresh() }

    // The sticky battery read arrives synchronously. The first draw below uses it directly.
    private fun showPanel() {
        phoneStripVisible = false
        if (demo == null && visible && panel == Panel.EXTERIOR && surface?.isValid == true) {
            phone.observe(this, redrawPhone)
        } else {
            phone.removeObserver(redrawPhone)
        }
        refresh()
    }

    // Track receives independent phone and Vgate callbacks. Coalesce them before drawing.
    private fun requestMotionFrame() {
        if (!visible || !panel.usesMotion || main.hasCallbacks(repaint)) return
        val interval = if (useSurface) 50L else 500L
        main.postDelayed(repaint, (lastPaint + interval - SystemClock.elapsedRealtime()).coerceAtLeast(0L))
    }

    private fun observeMotion(enabled: Boolean) {
        if (demo != null || !panel.usesMotion) return
        if (enabled) source.observe(this, redrawMotion) else {
            source.removeObserver(redrawMotion)
            lastDial = null
            main.removeCallbacks(repaint)
        }
    }
    private val fallback = Runnable {
        if (visible && useSurface && surface?.isValid != true) usePane()
    }

    init {
        lifecycle.addObserver(this)
        if (demo == null) projectedFrame.observe(this) {
            if (panel.usesMotion) requestMotionFrame() else refresh()
        }
    }

    override fun onStart(owner: LifecycleOwner) {
        visible = true
        if (demo == null) session.setPanel(panel)
        observeMotion(true)
        if (useSurface) {
            try {
                appManager.setSurfaceCallback(this)
                main.postDelayed(fallback, 5000)
            } catch (_: SecurityException) {
                usePane()
            }
        }
        invalidate()
    }

    override fun onStop(owner: LifecycleOwner) {
        visible = false
        observeMotion(false)
        release()
    }

    private fun release() {
        main.removeCallbacks(fallback)
        if (useSurface) {
            try {
                appManager.setSurfaceCallback(null)
            } catch (_: SecurityException) {
                // A host can reject access before a surface is attached.
            }
        }
        clearSurface()
    }

    private fun usePane() {
        release()
        useSurface = false
        invalidate()
    }

    override fun onSurfaceAvailable(surfaceContainer: SurfaceContainer) {
        val incoming = surfaceContainer.surface ?: return
        if (!visible || !useSurface) {
            incoming.release()
            return
        }
        if (surface != null && (surfaceWidth != surfaceContainer.width || surfaceHeight != surfaceContainer.height)) {
            area.setEmpty()
            stable.setEmpty()
            stripLayout = SurfaceStrip()
        }
        surfaceWidth = surfaceContainer.width
        surfaceHeight = surfaceContainer.height
        if (surface !== incoming) surface?.release()
        surface = incoming
        showPanel()
    }

    override fun onSurfaceDestroyed(surfaceContainer: SurfaceContainer) = clearSurface()

    private fun clearSurface() {
        stripLayout = SurfaceStrip()
        lastDial = null
        phoneStripVisible = false
        phone.removeObserver(redrawPhone)
        surface?.release()
        surface = null
        area.setEmpty()
        stable.setEmpty()
    }

    override fun onStableAreaChanged(stableArea: Rect) {
        if (stable != stableArea) stripLayout = SurfaceStrip()
        stable.set(stableArea)
        refresh()
    }

    override fun onVisibleAreaChanged(visibleArea: Rect) {
        area.set(visibleArea)
        refresh()
    }

    private fun current(): PanelFrame {
        demo?.let { return it }
        if (panel.usesMotion) {
            val car = projectedFrame.value ?: session.monitor.frame(SystemClock.elapsedRealtime())
            return source.snapshot.applyTo(panel, car)
        }
        val car = session.monitor.frame(SystemClock.elapsedRealtime())
        return if (panel == Panel.EXTERIOR && useSurface) phone.snapshot.applyTo(panel, car) else car
    }

    private fun refresh() {
        if (!visible) return
        lastPaint = SystemClock.elapsedRealtime()
        if (!useSurface) return invalidate()
        val target = surface?.takeIf { it.isValid } ?: return
        try {
            val canvas = target.lockCanvas(null)
            val layout: StripSpace
            val frame: PanelFrame
            try {
                canvas.drawColor(Color.BLACK)
                val safe = Rect(0, 0, canvas.width, canvas.height)
                if (!area.isEmpty && !safe.intersect(area)) return
                // Clip each edge independently. A side inset must not discard the entire row.
                val body = Rect(safe)
                if (!stable.isEmpty && !body.intersect(stable)) return
                val gap = if (area.isEmpty) 0 else body.top - safe.top
                val band = if (besideButtons && !area.isEmpty && !stable.isEmpty && body == stable &&
                    canvas.clipBounds.contains(0, 0, canvas.width, canvas.height)) {
                    stripLayout.buttonBand(body.left, body.top, canvas.width - body.right, canvas.height - body.bottom)
                } else 0
                layout = stripLayout.layout(body.width(), body.height(), gap, !area.isEmpty || !stable.isEmpty, band)
                if (layout.mode == StripMode.RESERVED) body.top += layout.height
                val strip = if (layout.height == 0) null else
                    Rect(body.left, body.top - layout.height, body.left + layout.stripWidth, body.top)
                frame = current()
                renderer.draw(canvas, body, panel, frame, strip)
            } finally {
                target.unlockCanvasAndPost(canvas)
            }
            phoneStripVisible = layout.height > 0 && panel == Panel.EXTERIOR && demo == null
            if (panel.usesMotion) lastDial = frame.instruments
            if (demo == null) session.recordFrame(panel, frame, layout)
        } catch (_: Surface.OutOfResourcesException) {
            usePane()
        } catch (_: IllegalArgumentException) {
            // The host can withdraw a surface between isValid and lockCanvas.
            usePane()
        }
    }

    private fun turn(delta: Int) {
        observeMotion(false)
        panel = panel.step(delta)
        if (demo == null) {
            session.setPanel(panel)
            savePreferredPanel(carContext, panel)
            observeMotion(visible)
        }
        showPanel()
    }

    override fun onGetTemplate(): Template {
        if (!useSurface) return compact()
        // The host chooses button dimensions. Supplying no titles keeps even wide hosts in icon mode.
        val strip = ActionStrip.Builder()
            .addAction(parkedIcon(R.drawable.ic_panel_previous) { turn(-1) })
            .addAction(parkedIcon(R.drawable.ic_panel_next) { turn(1) })
        return NavigationTemplate.Builder().setActionStrip(strip.build()).build()
    }

    // Hosts without the experimental surface still receive real text and a smaller, single image.
    private fun compact(): Template {
        val frame = current()
        val bitmap = Bitmap.createBitmap(480, 240, Bitmap.Config.ARGB_8888)
        renderer.draw(Canvas(bitmap), Rect(0, 0, 480, 240), panel, frame)
        val pane = Pane.Builder().setImage(CarIcon.Builder(IconCompat.createWithBitmap(bitmap)).build())
        fun value(key: Channel, suffix: String = "°") = frame.values[key]?.let { "$it$suffix" } ?: "—"
        val engine = "Oil ${value(Channel.OIL)}   Coolant ${value(Channel.COOLANT)}"
        val second = "ATF* ${value(Channel.ATF)}   Charge ${frame.hotter?.let { "$it°" } ?: "—"}"
        val rows = when (panel) {
            Panel.TRACK -> {
                val gear = frame.values[Channel.GEAR_INDEX]?.takeUnless { it == 0 } ?: "—"
                val reading = frame.instruments.totalG?.asG() ?: frame.instruments.motion.status
                val boost = if (frame.demo) "+0.74 bar" else frame.boost.asBar()
                listOf("${value(Channel.RPM, " rpm")}   Gear index $gear   $reading", "Boost $boost   $second")
            }
            Panel.SIDE -> listOf("B1 ${value(Channel.COOLER_1)}   B2 ${value(Channel.COOLER_2)}",
                "Misfires · cycle   " + (1..6).joinToString(" / ") { frame.misfires[it]?.toString() ?: "—" })
            else -> listOf(engine, second)
        }
        // A changing row title consumes another template step on some hosts.
        val title = if (frame.demo) "DEMO · °C" else "s4tellite · Unverified"
        val secondLine = if (frame.demo) rows[1] else "${frame.status} · ${rows[1]}"
        pane.addRow(Row.Builder().setTitle(title).addText(rows[0]).addText(secondLine).build())
        pane.addAction(parked("Previous") { turn(-1) }).addAction(parked("Next") { turn(1) })
        val header = Header.Builder().setStartHeaderAction(Action.BACK)
        return PaneTemplate.Builder(pane.build()).setHeader(header.build()).build()
    }
}
