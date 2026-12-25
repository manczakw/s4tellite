package dev.s4tellite.reader

import android.Manifest.permission.BLUETOOTH_CONNECT
import android.app.AlertDialog
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.content.SharedPreferences
import android.content.pm.PackageManager.PERMISSION_GRANTED
import android.net.Uri
import android.os.Bundle
import android.provider.Settings
import android.text.InputType
import android.view.View
import android.view.WindowInsets
import android.widget.Button
import android.widget.CheckBox
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.result.contract.ActivityResultContracts
import androidx.car.app.connection.CarConnection
import java.util.Locale

open class SetupActivity : ComponentActivity() {
    private var denied = false
    private val panelChanged = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
        if (key == START_PANEL) showPreferredPanel()
    }
    private val requestAccess = registerForActivityResult(ActivityResultContracts.RequestPermission()) { allowed ->
        denied = !allowed
        refreshPairing()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        denied = savedInstanceState?.getBoolean("denied") == true
        setContentView(R.layout.setup)
        findViewById<TextView>(R.id.subtitle).text = getString(R.string.subtitle, BuildConfig.VERSION_NAME)
        findViewById<TextView>(R.id.steps).text = getString(R.string.steps, getString(R.string.app_name))
        findViewById<Button>(R.id.first_panel).setOnClickListener {
            choosePanel(this, R.string.choose_start, preferredPanel(this)) { panel ->
                savePreferredPanel(this, panel)
            }
        }
        findViewById<CheckBox>(R.id.auto_connect).apply {
            isChecked = cockpitSettings.getBoolean(AUTO_CONNECT, true)
            setOnCheckedChangeListener { _, checked ->
                cockpitSettings.edit().putBoolean(AUTO_CONNECT, checked).apply()
            }
        }
        findViewById<CheckBox>(R.id.beside_buttons).apply {
            visibility = if (BuildConfig.COCKPIT_SURFACE) View.VISIBLE else View.GONE
            isChecked = cockpitSettings.getBoolean(BESIDE_BUTTONS, true)
            setOnCheckedChangeListener { _, checked ->
                cockpitSettings.edit().putBoolean(BESIDE_BUTTONS, checked).apply()
            }
        }
        val mirror = findViewById<Button>(R.id.mirror)
        findViewById<Button>(R.id.motion_test).setOnClickListener {
            startActivity(Intent(this, MotionTestActivity::class.java))
        }
        findViewById<Button>(R.id.atf_colours).setOnClickListener { editAtfColours() }
        mirror.setOnClickListener { startActivity(Intent(this, CockpitActivity::class.java)) }
        val preview = findViewById<Button>(R.id.preview)
        preview.setOnClickListener {
            startActivity(Intent(this, CockpitActivity::class.java).putExtra(CockpitActivity.EXTRA_DEMO, true))
        }
        projectedFrame.observe(this) { frame: PanelFrame? ->
            val live = frame != null && !frame.demo && frame.values.isNotEmpty()
            mirror.visibility = if (live) View.VISIBLE else View.GONE
            preview.visibility = if (live) View.GONE else View.VISIBLE
        }
        val scroll = findViewById<View>(R.id.setup)
        scroll.setOnApplyWindowInsetsListener { view, insets ->
            val safe = insets.getInsets(WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout())
            view.setPadding(safe.left, safe.top, safe.right, safe.bottom)
            WindowInsets.CONSUMED
        }
        scroll.requestApplyInsets()

        CarConnection(applicationContext).type.observe(this) { type ->
            findViewById<TextView>(R.id.projection).setText(
                if (type == CarConnection.CONNECTION_TYPE_PROJECTION) R.string.connected else R.string.disconnected
            )
        }
        liveStatus.observe(this) { status -> findViewById<TextView>(R.id.session).text = status }
        activeReport.observe(this) { showReport(it) }
        findViewById<Button>(R.id.copy_report).setOnClickListener {
            val text = findViewById<TextView>(R.id.report).text.toString()
            getSystemService(ClipboardManager::class.java).setPrimaryClip(
                ClipData.newPlainText(getString(R.string.report_title), text)
            )
            if (android.os.Build.VERSION.SDK_INT < 33) {
                Toast.makeText(this, R.string.copied, Toast.LENGTH_SHORT).show()
            }
        }
        findViewById<Button>(R.id.clear_report).setOnClickListener {
            AlertDialog.Builder(this).setMessage(R.string.confirm_clear)
                .setNegativeButton(android.R.string.cancel, null)
                .setPositiveButton(R.string.clear_report) { _, _ ->
                    clearReport()
                    showReport(activeReport.value)
                }.show()
        }
    }

    private fun editAtfColours() {
        val bands = TemperatureBands.atfFor(cockpitSettings.getString(ATF_BANDS, null))
        val row = LinearLayout(this).apply {
            val inset = (20 * resources.displayMetrics.density).toInt()
            setPadding(inset, 0, inset, 0)
        }
        fun field(label: Int, value: Int) = EditText(this).apply {
            val column = LinearLayout(this@SetupActivity).apply { orientation = LinearLayout.VERTICAL }
            row.addView(column, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
            id = View.generateViewId()
            column.addView(TextView(context).also {
                it.setText(label)
                it.labelFor = id
            })
            inputType = InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_SIGNED
            setText(String.format(Locale.ROOT, "%d", value))
            column.addView(this)
        }
        val fields = listOf(field(R.string.atf_green, bands.green), field(R.string.atf_yellow, bands.yellow),
            field(R.string.atf_red, bands.red))
        val dialog = AlertDialog.Builder(this).setTitle(R.string.atf_colours)
            .setMessage(R.string.atf_hint).setView(row)
            .setNegativeButton(android.R.string.cancel, null)
            .setNeutralButton(R.string.atf_reset) { _, _ -> cockpitSettings.edit().remove(ATF_BANDS).apply() }
            .setPositiveButton(R.string.save, null).show()
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
            val personal = TemperatureBands.personalAtf(fields.joinToString(",") { it.text.toString() })
            if (personal == null) {
                dialog.setMessage(getString(R.string.atf_error))
            } else {
                cockpitSettings.edit().putString(ATF_BANDS, personal.encode()).apply()
                dialog.dismiss()
            }
        }
    }

    private fun showReport(current: String?) {
        val text = current ?: savedReport()
        findViewById<TextView>(R.id.report).text = text.ifEmpty { getString(R.string.no_report) }
        findViewById<Button>(R.id.copy_report).visibility = if (text.isEmpty()) View.GONE else View.VISIBLE
        findViewById<Button>(R.id.clear_report).visibility =
            if (current == null && text.isNotEmpty()) View.VISIBLE else View.GONE
    }

    private fun showPreferredPanel() {
        findViewById<Button>(R.id.first_panel).text = getString(R.string.panel_picker, preferredPanel(this).title)
    }

    override fun onStart() {
        super.onStart()
        cockpitSettings.registerOnSharedPreferenceChangeListener(panelChanged)
        showPreferredPanel()
    }

    override fun onStop() {
        cockpitSettings.unregisterOnSharedPreferenceChangeListener(panelChanged)
        super.onStop()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        outState.putBoolean("denied", denied)
        super.onSaveInstanceState(outState)
    }

    override fun onResume() {
        super.onResume()
        refreshPairing()
    }

    private fun refreshPairing() {
        val status = findViewById<TextView>(R.id.pairing)
        val action = findViewById<Button>(R.id.access)
        action.visibility = View.VISIBLE
        if (checkSelfPermission(BLUETOOTH_CONNECT) != PERMISSION_GRANTED) return offerAccess(status, action)
        // Check the bond only. The car session owns the Bluetooth socket.
        try {
            pairedVgate(this)
            status.setText(R.string.paired)
            action.visibility = View.GONE
            pairingReady.value = true
        } catch (_: IllegalStateException) {
            status.setText(R.string.check_bluetooth)
            action.setText(R.string.bluetooth_settings)
            action.setOnClickListener { startActivity(Intent(Settings.ACTION_BLUETOOTH_SETTINGS)) }
        } catch (_: SecurityException) {
            offerAccess(status, action)
        }
    }

    private fun offerAccess(status: TextView, action: Button) {
        if (denied && !shouldShowRequestPermissionRationale(BLUETOOTH_CONNECT)) {
            status.setText(R.string.permission_settings)
            action.setText(R.string.app_settings)
            action.setOnClickListener {
                startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$packageName")))
            }
        } else {
            status.setText(R.string.permission_needed)
            action.setText(R.string.allow)
            action.setOnClickListener { requestAccess.launch(BLUETOOTH_CONNECT) }
        }
    }
}
