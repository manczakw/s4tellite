package dev.s4tellite.reader

import android.Manifest.permission.BLUETOOTH_CONNECT
import android.app.AlertDialog
import android.content.Intent
import android.content.pm.PackageManager.PERMISSION_GRANTED
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.LayerDrawable
import android.net.Uri
import android.os.Bundle
import android.provider.Settings
import android.view.Gravity
import android.view.View
import android.view.WindowInsets
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.activity.ComponentActivity
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.contract.ActivityResultContracts
import androidx.car.app.connection.CarConnection
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.Observer

private enum class PhoneTab(val title: String, val icon: PhoneIcon) {
    GARAGE("Garage", PhoneIcon.CAR), TRACK("Track", PhoneIcon.TRACK),
    DIAGNOSTICS("Diagnostics", PhoneIcon.REPORT), MMI("MMI", PhoneIcon.MMI)
}

// The MMI owns the socket. The foreground phone consumes the same filtered frames.
open class SetupActivity : ComponentActivity() {
    internal val renderer by lazy { CockpitRenderer(this) }
    private lateinit var body: LinearLayout
    private lateinit var scroll: ScrollView
    private lateinit var nav: LinearLayout
    private lateinit var badge: TextView
    private var selected = PhoneTab.GARAGE
    private var garage: PhoneGarage? = null
    private var track: PhoneTrack? = null
    private var diagnostics: PhoneDiagnostics? = null
    private var config: PhoneConfig? = null
    private var cutaway = false
    private var garageYaw = PhoneGarage.DEFAULT_YAW
    private var trackMode = 0
    private var reportGroup = 0
    private var previewPanel = Panel.first
    private val source by lazy { MotionSource.get(this) }
    private val motionObserver = Observer<MotionPanel> { track?.update(frame, it) }
    private val frame get() = projectedFrame.value?.takeUnless { it.demo }
    private var chart: ((PanelFrame?) -> Unit)? = null
    private val frameObserver = Observer<PanelFrame?> {
        updateLinks()
        garage?.update(frame)
        track?.update(frame, source.snapshot)
        chart?.invoke(frame)
    }
    private val reportObserver = Observer<PhoneReport?> { diagnostics?.update(it) }
    private val back = object : OnBackPressedCallback(false) {
        override fun handleOnBackPressed() = select(PhoneTab.GARAGE)
    }

    private var denied = false
    private var projecting: Boolean? = null
    private var projectionLink: TextView? = null
    private var vgateLink: TextView? = null
    private var pairing = R.string.checking
    private var access = 0
    private val requestAccess = registerForActivityResult(ActivityResultContracts.RequestPermission()) { allowed ->
        denied = !allowed
        refreshPairing()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        denied = savedInstanceState?.getBoolean("denied") == true
        cutaway = savedInstanceState?.getBoolean("cutaway") == true
        garageYaw = savedInstanceState?.getFloat("garageYaw", garageYaw) ?: garageYaw
        trackMode = savedInstanceState?.getInt("mode") ?: 0
        reportGroup = savedInstanceState?.getInt("group") ?: 0
        previewPanel = savedInstanceState?.getString("preview")?.let { Panel.saved(it) } ?: preferredPanel(this)

        val root = phoneBox().apply {
            setBackgroundColor(PHONE_BG)
            setOnApplyWindowInsetsListener { view, insets ->
                val safe = insets.getInsets(WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout())
                view.setPadding(safe.left, safe.top, safe.right, safe.bottom)
                WindowInsets.CONSUMED
            }
        }
        root.item(mast())
        body = phoneBox().apply { setPadding(dp(18), dp(3), dp(18), dp(14)) }
        scroll = ScrollView(this).apply {
            addView(body)
            isVerticalScrollBarEnabled = false
        }
        root.item(scroll, height = 0, weight = 1f)
        root.item(View(this).apply { setBackgroundColor(PHONE_LINE) }, height = 1)
        nav = phoneBox(horizontal = true)
        PhoneTab.entries.forEach { tab ->
            nav.item(phoneText(tab.title, 11).apply {
                gravity = Gravity.CENTER
                compoundDrawablePadding = dp(5)
                setPadding(0, dp(10), 0, dp(8))
                minHeight = dp(64)
                setOnClickListener { if (selected == tab) scroll.smoothScrollTo(0, 0) else select(tab) }
            }, weight = 1f)
        }
        root.item(nav)
        setContentView(root)
        root.requestApplyInsets()
        onBackPressedDispatcher.addCallback(this, back)
        val restored = savedInstanceState?.getString("tab")
        select(PhoneTab.entries.firstOrNull { it.name == restored } ?: PhoneTab.GARAGE)
        CarConnection(applicationContext).type.observe(this) { type ->
            projecting = type == CarConnection.CONNECTION_TYPE_PROJECTION
            updateLinks()
        }
    }

    private fun mast() = phoneBox(horizontal = true).apply {
        gravity = Gravity.CENTER_VERTICAL
        minimumHeight = dp(54)
        setPadding(dp(18), 0, dp(6), 0)
        addView(ImageView(context).apply { setImageResource(R.mipmap.ic_s4tellite) }, dp(32), dp(32))
        item(phoneText(getText(R.string.wordmark), 23, bold = true).apply {
            letterSpacing = -.05f
            setPadding(dp(8), 0, 0, 0)
        }, weight = 1f)
        badge = phoneText("", 11, PHONE_MUTED, true).apply {
            setPadding(dp(8), dp(4), dp(8), dp(4))
            background = phoneSurface(PHONE_CARD, 6)
        }
        item(badge)
        addView(ImageView(context).apply {
            scaleType = ImageView.ScaleType.CENTER
            setImageDrawable(phoneIcon(PhoneIcon.INFO))
            contentDescription = getString(R.string.phone_help)
            setOnClickListener { help() }
        }, dp(48), dp(48))
    }

    private fun remember() {
        garage?.let {
            cutaway = it.cutaway
            garageYaw = it.yaw
        }
        track?.let { trackMode = it.mode }
        diagnostics?.let { reportGroup = it.group }
        config?.let { previewPanel = it.panel }
    }

    private fun select(tab: PhoneTab) {
        remember()
        garage?.active(false)
        if (track != null) source.removeObserver(motionObserver)
        if (diagnostics != null) activeReport.removeObserver(reportObserver)
        garage = null
        track = null
        diagnostics = null
        config = null
        vgateLink = null
        projectionLink = null
        body.removeAllViews()
        selected = tab
        back.isEnabled = tab != PhoneTab.GARAGE
        val accent = if (tab == PhoneTab.DIAGNOSTICS) PHONE_BLUE else PHONE_RED
        PhoneTab.entries.forEach { entry ->
            val label = nav.getChildAt(entry.ordinal) as TextView
            label.isSelected = tab == entry
            val color = if (label.isSelected) accent else PHONE_MUTED
            label.background = if (label.isSelected) LayerDrawable(arrayOf(ColorDrawable(accent))).apply {
                setLayerSize(0, dp(32), dp(2))
                setLayerGravity(0, Gravity.TOP or Gravity.CENTER_HORIZONTAL)
            } else null
            label.setTextColor(color)
            label.setCompoundDrawablesWithIntrinsicBounds(null, phoneIcon(entry.icon, color, 22), null, null)
        }
        when (tab) {
            PhoneTab.GARAGE -> garage = PhoneGarage(this, body, cutaway, garageYaw).also {
                it.update(frame)
                if (lifecycle.currentState == Lifecycle.State.RESUMED) it.active(true)
            }
            PhoneTab.TRACK -> {
                track = PhoneTrack(this, body, trackMode)
                track?.update(frame, source.snapshot)
                if (lifecycle.currentState == Lifecycle.State.RESUMED) source.observe(this, motionObserver)
            }
            PhoneTab.DIAGNOSTICS -> {
                diagnostics = PhoneDiagnostics(this, body, reportGroup)
                if (lifecycle.currentState == Lifecycle.State.RESUMED) activeReport.observe(this, reportObserver)
            }
            PhoneTab.MMI -> config = PhoneConfig(this, body, previewPanel)
        }
        updateLinks()
        scroll.scrollTo(0, 0)
    }

    override fun onSaveInstanceState(outState: Bundle) {
        remember()
        outState.putString("tab", selected.name)
        outState.putBoolean("cutaway", cutaway)
        outState.putFloat("garageYaw", garageYaw)
        outState.putInt("mode", trackMode)
        outState.putInt("group", reportGroup)
        outState.putString("preview", previewPanel.name)
        outState.putBoolean("denied", denied)
        super.onSaveInstanceState(outState)
    }

    internal fun connectionRow(): View = phoneBox(horizontal = true, card = selected == PhoneTab.MMI).apply {
        gravity = Gravity.CENTER_VERTICAL
        minimumHeight = dp(48)
        fun link(icon: PhoneIcon) = phoneText("", 12).apply {
            gravity = Gravity.CENTER
            setCompoundDrawablesWithIntrinsicBounds(phoneIcon(icon, PHONE_MUTED, 17), null, null, null)
            compoundDrawablePadding = dp(3)
            setPadding(dp(6), dp(5), dp(6), dp(5))
        }
        projectionLink = link(PhoneIcon.MMI).also { item(it, weight = 1.15f) }
        addView(View(context).apply { setBackgroundColor(PHONE_LINE) }, dp(1), dp(16))
        vgateLink = link(PhoneIcon.BLUETOOTH).also { item(it, weight = 1f) }
        setOnClickListener { connectionDetails() }
    }

    private fun updateLinks() {
        val car = frame
        val live = car != null && car.values.isNotEmpty()
        val tag = when {
            selected == PhoneTab.DIAGNOSTICS -> "REPORT"
            selected == PhoneTab.MMI -> "SETUP"
            live -> "LIVE"
            else -> "OFFLINE"
        }
        if (badge.text != tag) {
            badge.text = tag
            badge.setTextColor(if (tag == "LIVE") PHONE_GREEN else PHONE_MUTED)
        }
        val aa = when (projecting) { true -> "On"; false -> "Off"; null -> "—" }
        val link = when {
            live -> "Live"
            car != null && car.status != "Off" -> car.status
            access != 0 -> "Setup"
            pairing == R.string.paired -> "Paired"
            else -> "—"
        }
        fun show(label: TextView?, text: String, on: Boolean) {
            if (label != null && label.text != text) {
                label.text = text
                label.setTextColor(if (on) PHONE_GREEN else PHONE_MUTED)
            }
        }
        show(projectionLink, getString(R.string.phone_aa, aa), projecting == true)
        show(vgateLink, getString(R.string.phone_vgate, link), live)
        garage?.access(if (live) 0 else access)
    }

    private fun help() {
        val choices = listOf(R.string.phone_connection, R.string.motion_test, R.string.parked,
            R.string.phone_notes, R.string.phone_credits)
        AlertDialog.Builder(this).setTitle("s4tellite  " + BuildConfig.VERSION_NAME)
            .setItems(choices.map { getString(it) }.toTypedArray()) { _, i ->
                when (i) {
                    0 -> connectionDetails()
                    1 -> phoneTest()
                    else -> AlertDialog.Builder(this).setTitle(choices[i])
                        .setMessage(when (i) {
                            2 -> getString(R.string.steps, getString(R.string.app_name))
                            3 -> getString(R.string.limits)
                            else -> getString(R.string.credits)
                        }).setPositiveButton(android.R.string.ok, null).show()
                }
            }.show()
    }

    private fun connectionDetails() {
        val projection = when (projecting) {
            true -> R.string.connected
            false -> R.string.disconnected
            null -> R.string.checking
        }
        AlertDialog.Builder(this).setTitle(R.string.phone_connection)
            .setMessage(listOf(getString(pairing), "Android Auto · " + getString(projection),
                "MMI · " + liveStatus.value.orEmpty().substringBefore(" · Press"),
                getString(R.string.phone_connect_hint)).joinToString("\n\n"))
            .setNegativeButton(android.R.string.cancel, null)
            .apply { if (access != 0) setPositiveButton(access) { _, _ -> allowAccess() } }
            .show()
    }

    override fun onResume() {
        super.onResume()
        refreshPairing()
        projectedFrame.observe(this, frameObserver)
        garage?.active(true)
        if (track != null) source.observe(this, motionObserver)
        if (diagnostics != null) activeReport.observe(this, reportObserver)
    }

    // Drop phone work even if Android pauses the handset before stopping its activity.
    // The projected panel owns its own observers and keeps using the shared sensor.
    override fun onPause() {
        garage?.active(false)
        projectedFrame.removeObserver(frameObserver)
        if (track != null) source.removeObserver(motionObserver)
        activeReport.removeObserver(reportObserver)
        super.onPause()
    }

    private fun refreshPairing() {
        fun needsAccess() = if (denied && !shouldShowRequestPermissionRationale(BLUETOOTH_CONNECT))
            R.string.permission_settings else R.string.permission_needed
        pairing = if (checkSelfPermission(BLUETOOTH_CONNECT) != PERMISSION_GRANTED) needsAccess() else try {
            pairedVgate(this)
            R.string.paired
        } catch (_: IllegalStateException) {
            R.string.check_bluetooth
        } catch (_: SecurityException) {
            needsAccess()
        }
        access = when (pairing) {
            R.string.paired -> 0
            R.string.check_bluetooth -> R.string.bluetooth_settings
            R.string.permission_settings -> R.string.app_settings
            else -> R.string.allow
        }
        pairingReady.value = pairing == R.string.paired
        updateLinks()
    }

    internal fun allowAccess() {
        when (access) {
            R.string.bluetooth_settings -> startActivity(Intent(Settings.ACTION_BLUETOOTH_SETTINGS))
            R.string.app_settings -> startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$packageName")))
            R.string.allow -> requestAccess.launch(BLUETOOTH_CONNECT)
        }
    }

    internal fun phoneTest() = startActivity(Intent(this, MotionTestActivity::class.java))

    internal fun preview(panel: Panel) = startActivity(Intent(this, CockpitActivity::class.java)
        .putExtra(CockpitActivity.EXTRA_DEMO, true).putExtra(CockpitActivity.EXTRA_PANEL, panel.name))

    internal fun viewMmi() {
        if (frame?.values.isNullOrEmpty()) preview(Panel.first)
        else startActivity(Intent(this, CockpitActivity::class.java))
    }

    internal fun temperature(index: Int) {
        chart = showTemperature(this, PhoneTemperature.entries[index]) { chart = null }
        chart?.invoke(frame)
    }
}
