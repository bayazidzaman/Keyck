package com.keyck.android.ui

import android.app.Activity
import android.app.AlertDialog
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.graphics.Color
import android.graphics.Typeface
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.view.Gravity
import android.view.View
import android.widget.Button
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.TextView
import android.widget.Toast
import com.keyck.android.R
import com.keyck.android.backend.BackendSelector
import com.keyck.android.backend.KeyckAccessibilityService
import com.keyck.android.net.KeyckService
import com.keyck.android.security.CertStore

class MainActivity : Activity() {
    private lateinit var certStore: CertStore

    private lateinit var pairBadge: TextView
    private lateinit var statusLine: TextView
    private lateinit var pairTitle: TextView
    private lateinit var qrBtn: Button
    private lateinit var unpairBtn: Button

    // Mode card views
    private lateinit var activeModeLabel: TextView
    private lateinit var activeModePill: TextView
    private lateinit var modeHintText: TextView
    private lateinit var segAuto: Button
    private lateinit var segRoot: Button
    private lateinit var segStd: Button
    private lateinit var stdOptionsBox: LinearLayout
    private lateinit var rClickLongBtn: Button
    private lateinit var rClickBackBtn: Button
    private lateinit var mClickOffBtn: Button
    private lateinit var mClickHomeBtn: Button
    private lateinit var mClickRecentsBtn: Button
    private lateinit var scrollValueLabel: TextView
    private lateinit var a11ySetupBox: LinearLayout
    private lateinit var a11yBankNote: TextView

    private lateinit var overlayDot: TextView
    private lateinit var overlaySub: TextView
    private lateinit var daemonDot: TextView
    private lateinit var daemonSub: TextView
    private lateinit var phoneCtrlDot: TextView
    private lateinit var phoneCtrlSub: TextView
    private lateinit var batteryDot: TextView
    private lateinit var batterySub: TextView
    private lateinit var autostartSub: TextView

    private val statusReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            val st = intent.getStringExtra(KeyckService.EXTRA_STATUS)
            if (st != null) statusLine.text = st
            refreshPairCard()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        actionBar?.hide()
        window.statusBarColor = UiTheme.BG_CANVAS
        window.navigationBarColor = UiTheme.BG_CANVAS

        certStore = CertStore(this)
        ensureServiceStarted()

        val pad = UiTheme.dp(this, 18)
        val scroll = ScrollView(this).apply {
            setBackgroundColor(UiTheme.BG_CANVAS)
            fitsSystemWindows = true
        }

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(pad, UiTheme.dp(this@MainActivity, 20), pad, pad)
        }
        scroll.addView(root)

        // Header
        val headerRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val titleCol = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }
        titleCol.addView(TextView(this).apply {
            text = "Keyck"
            setTextColor(UiTheme.TEXT_PRIMARY)
            textSize = 26f
            typeface = Typeface.DEFAULT_BOLD
        })
        titleCol.addView(TextView(this).apply {
            text = "Wireless PC ↔ Android mouse & keyboard"
            setTextColor(UiTheme.TEXT_MUTED)
            textSize = 13f
        })
        headerRow.addView(titleCol)
        headerRow.addView(TextView(this).apply {
            text = "TLS 1.3"
            setTextColor(UiTheme.ACCENT_GREEN)
            textSize = 11f
            typeface = Typeface.DEFAULT_BOLD
            background = UiTheme.pill(this@MainActivity, UiTheme.ACCENT_GREEN_PILL, UiTheme.ACCENT_GREEN)
            setPadding(UiTheme.dp(this@MainActivity, 10), UiTheme.dp(this@MainActivity, 4),
                UiTheme.dp(this@MainActivity, 10), UiTheme.dp(this@MainActivity, 4))
        })
        root.addView(headerRow)
        addGap(root, 14)

        // --- CARD 1: Connection & Pairing ---
        val connCard = makeCard()
        val connTop = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        pairTitle = TextView(this).apply {
            text = "Checking pairing..."
            setTextColor(UiTheme.TEXT_PRIMARY)
            textSize = 16f
            typeface = Typeface.DEFAULT_BOLD
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }
        pairBadge = TextView(this).apply {
            text = "—"
            textSize = 11f
            typeface = Typeface.DEFAULT_BOLD
            setPadding(UiTheme.dp(this@MainActivity, 10), UiTheme.dp(this@MainActivity, 4),
                UiTheme.dp(this@MainActivity, 10), UiTheme.dp(this@MainActivity, 4))
        }
        connTop.addView(pairTitle)
        connTop.addView(pairBadge)
        connCard.addView(connTop)

        statusLine = TextView(this).apply {
            text = KeyckService.currentStatus
            setTextColor(UiTheme.TEXT_MUTED)
            textSize = 13f
            setPadding(0, UiTheme.dp(this@MainActivity, 6), 0, UiTheme.dp(this@MainActivity, 12))
        }
        connCard.addView(statusLine)

        qrBtn = makeButton("Scan QR Code on PC", UiTheme.ACCENT_GREEN_BG)
        qrBtn.setOnClickListener {
            ensureServiceStarted()
            startActivity(Intent(this, QrScannerActivity::class.java))
        }
        connCard.addView(qrBtn)

        unpairBtn = makeButton("Unpair PC", UiTheme.ACCENT_RED_BG).apply {
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = UiTheme.dp(this@MainActivity, 8) }
            setOnClickListener { confirmUnpair() }
        }
        connCard.addView(unpairBtn)
        root.addView(connCard)
        addGap(root, 12)

        // --- CARD 2: Live Control Mode (Auto / Full / Standard) ---
        val modeCard = makeCard()
        val modeTop = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        activeModeLabel = TextView(this).apply {
            text = "Mode: checking..."
            setTextColor(UiTheme.TEXT_PRIMARY)
            textSize = 15f
            typeface = Typeface.DEFAULT_BOLD
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }
        activeModePill = TextView(this).apply {
            text = "AUTO"
            textSize = 10f
            typeface = Typeface.DEFAULT_BOLD
            setPadding(UiTheme.dp(this@MainActivity, 8), UiTheme.dp(this@MainActivity, 3),
                UiTheme.dp(this@MainActivity, 8), UiTheme.dp(this@MainActivity, 3))
        }
        modeTop.addView(activeModeLabel)
        modeTop.addView(activeModePill)
        modeCard.addView(modeTop)

        modeHintText = TextView(this).apply {
            text = ""
            setTextColor(UiTheme.TEXT_MUTED)
            textSize = 12f
            setPadding(0, UiTheme.dp(this@MainActivity, 4), 0, UiTheme.dp(this@MainActivity, 10))
        }
        modeCard.addView(modeHintText)

        // Segmented override: Auto / Full / Standard (live switch, no restart!)
        val segRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        segAuto = makeSmallSegButton("Auto") { selectMode(BackendSelector.OVERRIDE_AUTO) }
        segRoot = makeSmallSegButton("Full") { selectMode(BackendSelector.OVERRIDE_ROOT) }
        segStd = makeSmallSegButton("Standard") { selectMode(BackendSelector.OVERRIDE_ACCESSIBILITY) }
        segRow.addView(segAuto, segLp(0, 4))
        segRow.addView(segRoot, segLp(4, 4))
        segRow.addView(segStd, segLp(4, 0))
        modeCard.addView(segRow)

        // Plain-language setup box for Standard (No Root) mode
        a11ySetupBox = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = UiTheme.roundedCard(this@MainActivity, UiTheme.ACCENT_AMBER_PILL, UiTheme.ACCENT_AMBER, 10)
            setPadding(UiTheme.dp(this@MainActivity, 12), UiTheme.dp(this@MainActivity, 10),
                UiTheme.dp(this@MainActivity, 12), UiTheme.dp(this@MainActivity, 10))
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = UiTheme.dp(this@MainActivity, 10) }
        }
        a11ySetupBox.addView(TextView(this).apply {
            text = "Turn on Phone Control for no-root mode"
            setTextColor(UiTheme.ACCENT_AMBER)
            textSize = 13f
            typeface = Typeface.DEFAULT_BOLD
        })
        a11ySetupBox.addView(TextView(this).apply {
            text = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                "If the switch is greyed out (\"Restricted setting\"), open App Info → ⋮ (top right) → Allow restricted settings, then come back."
            } else {
                "Open settings below and switch Keyck on."
            }
            setTextColor(UiTheme.TEXT_PRIMARY)
            textSize = 12f
            setPadding(0, UiTheme.dp(this@MainActivity, 4), 0, UiTheme.dp(this@MainActivity, 8))
        })
        val setupBtns = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        setupBtns.addView(makeSmallButton("Turn on Phone Control", UiTheme.ACCENT_GREEN_BG) {
            openAccessibilitySettings()
        }, segLp(0, 4))
        setupBtns.addView(makeSmallButton("Open App Info", UiTheme.ACCENT_NEUTRAL_BG) {
            openAppInfo()
        }, segLp(4, 0))
        a11ySetupBox.addView(setupBtns)
        modeCard.addView(a11ySetupBox)

        // Standard mode options (right-click, middle-click, scroll step, honest typing & banking notes)
        stdOptionsBox = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = UiTheme.dp(this@MainActivity, 12) }
        }
        stdOptionsBox.addView(TextView(this).apply {
            text = "Right-click action"
            setTextColor(UiTheme.TEXT_MUTED)
            textSize = 12f
        })
        val rcRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, UiTheme.dp(this@MainActivity, 4), 0, UiTheme.dp(this@MainActivity, 8))
        }
        rClickLongBtn = makeSmallSegButton("Long-press") {
            BackendSelector.setRightClickMode(this, "long_press"); refreshStandardOptions()
        }
        rClickBackBtn = makeSmallSegButton("Back") {
            BackendSelector.setRightClickMode(this, "back"); refreshStandardOptions()
        }
        rcRow.addView(rClickLongBtn, segLp(0, 4))
        rcRow.addView(rClickBackBtn, segLp(4, 0))
        stdOptionsBox.addView(rcRow)

        stdOptionsBox.addView(TextView(this).apply {
            text = "Middle-click action"
            setTextColor(UiTheme.TEXT_MUTED)
            textSize = 12f
        })
        val mcRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, UiTheme.dp(this@MainActivity, 4), 0, UiTheme.dp(this@MainActivity, 8))
        }
        mClickOffBtn = makeSmallSegButton("Off") {
            BackendSelector.setMiddleClickMode(this, "off"); refreshStandardOptions()
        }
        mClickHomeBtn = makeSmallSegButton("Home") {
            BackendSelector.setMiddleClickMode(this, "home"); refreshStandardOptions()
        }
        mClickRecentsBtn = makeSmallSegButton("Recents") {
            BackendSelector.setMiddleClickMode(this, "recents"); refreshStandardOptions()
        }
        mcRow.addView(mClickOffBtn, segLp(0, 4))
        mcRow.addView(mClickHomeBtn, segLp(4, 4))
        mcRow.addView(mClickRecentsBtn, segLp(4, 0))
        stdOptionsBox.addView(mcRow)

        scrollValueLabel = TextView(this).apply {
            text = "Scroll step: ${BackendSelector.getScrollDistancePx(this@MainActivity)} px"
            setTextColor(UiTheme.TEXT_MUTED)
            textSize = 12f
        }
        stdOptionsBox.addView(scrollValueLabel)
        val scrollSeek = SeekBar(this).apply {
            max = 320 // 80..400 px
            progress = (BackendSelector.getScrollDistancePx(this@MainActivity) - 80).coerceIn(0, 320)
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(sb: SeekBar?, value: Int, fromUser: Boolean) {
                    val px = 80 + value
                    scrollValueLabel.text = "Scroll step: $px px"
                    if (fromUser) BackendSelector.setScrollDistancePx(this@MainActivity, px)
                }
                override fun onStartTrackingTouch(sb: SeekBar?) {}
                override fun onStopTrackingTouch(sb: SeekBar?) {}
            })
        }
        stdOptionsBox.addView(scrollSeek)

        stdOptionsBox.addView(TextView(this).apply {
            text = "Standard mode: mouse works fully. Typing is basic and may not work perfectly in every app. For perfect typing, use Full mode (root)."
            setTextColor(UiTheme.TEXT_MUTED)
            textSize = 11.5f
            setPadding(0, UiTheme.dp(this@MainActivity, 8), 0, 4)
        })

        a11yBankNote = TextView(this).apply {
            text = "Note: Some banking apps may show a warning while Phone Control is on. You can turn it off temporarily anytime."
            setTextColor(UiTheme.ACCENT_AMBER)
            textSize = 11.5f
            setPadding(0, UiTheme.dp(this@MainActivity, 4), 0, 0)
        }
        stdOptionsBox.addView(a11yBankNote)
        modeCard.addView(stdOptionsBox)

        root.addView(modeCard)
        addGap(root, 12)

        // --- CARD 3: Health Checklist ---
        val healthCard = makeCard()
        healthCard.addView(TextView(this).apply {
            text = "Device readiness"
            setTextColor(UiTheme.TEXT_MUTED)
            textSize = 12f
            typeface = Typeface.DEFAULT_BOLD
        })
        addGap(healthCard, 8)

        val (ovRow, ovDot, ovSub) = makeHealthRow("Overlay permission", "Checking...") {
            if (Settings.canDrawOverlays(this)) {
                Toast.makeText(this, "Already enabled.", Toast.LENGTH_SHORT).show()
            } else {
                startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                    Uri.parse("package:$packageName")))
            }
        }
        overlayDot = ovDot; overlaySub = ovSub
        healthCard.addView(ovRow)
        addGap(healthCard, 8)

        val (dmRow, dmDot, dmSub) = makeHealthRow("Full Mode (Root helper)", "Checking...") {
            restartRootDaemonAsync()
        }
        daemonDot = dmDot; daemonSub = dmSub
        healthCard.addView(dmRow)
        addGap(healthCard, 8)

        val (pcRow, pcDot, pcSub) = makeHealthRow("Phone Control (No-Root)", "Checking...") {
            openAccessibilitySettings()
        }
        phoneCtrlDot = pcDot; phoneCtrlSub = pcSub
        healthCard.addView(pcRow)
        addGap(healthCard, 8)

        val (btRow, btDot, btSub) = makeHealthRow("Battery: No restrictions", "Checking...") {
            requestIgnoreBatteryOptimizations()
        }
        batteryDot = btDot; batterySub = btSub
        healthCard.addView(btRow)
        addGap(healthCard, 8)

        val (asRow, _, asSub) = makeHealthRow("HyperOS / Background keep-alive", "Autostart ON · Lock in Recents · Pop-up Allow") {
            openHyperOsAutostart()
        }
        autostartSub = asSub
        healthCard.addView(asRow)
        root.addView(healthCard)
        addGap(root, 12)

        // --- CARD 4: Quick Actions ---
        val actCard = makeCard()
        val actRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        actRow.addView(makeButton("Restart Full Helper", UiTheme.ACCENT_BLUE_BG).apply {
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                marginEnd = UiTheme.dp(this@MainActivity, 6)
            }
            setOnClickListener { restartRootDaemonAsync() }
        })
        val restartSvcBtn = makeButton("Restart Service", UiTheme.ACCENT_NEUTRAL_BG).apply {
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                marginStart = UiTheme.dp(this@MainActivity, 6)
            }
        }
        restartSvcBtn.setOnClickListener {
            statusLine.text = "Restarting service..."
            val stopIntent = Intent(this, KeyckService::class.java).apply {
                action = KeyckService.ACTION_USER_STOP
            }
            startService(stopIntent)
            restartSvcBtn.postDelayed({
                val svc = Intent(this, KeyckService::class.java)
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) startForegroundService(svc)
                else startService(svc)
            }, 350)
        }
        actRow.addView(restartSvcBtn)
        actCard.addView(actRow)
        addGap(actCard, 8)
        actCard.addView(makeButton("Send Phone Clipboard to PC", UiTheme.ACCENT_NEUTRAL_BG).apply {
            setOnClickListener {
                val sent = KeyckService.sendPhoneClipboardNow(true)
                Toast.makeText(
                    this@MainActivity,
                    if (sent) "Sent clipboard to PC." else "No text copied (or PC disconnected).",
                    Toast.LENGTH_SHORT
                ).show()
            }
        })
        actCard.addView(TextView(this).apply {
            text = "PC → Phone copies when crossing over. Phone → PC copies when returning to PC (HyperOS: allow Background pop-up) or tap above."
            setTextColor(UiTheme.TEXT_MUTED)
            textSize = 11.5f
            setPadding(0, UiTheme.dp(this@MainActivity, 6), 0, 0)
        })
        root.addView(actCard)
        addGap(root, 12)

        // --- CARD 5: About & Optional Support ---
        val aboutCard = makeCard()
        aboutCard.addView(TextView(this).apply {
            text = "About Keyck"
            setTextColor(UiTheme.TEXT_MUTED)
            textSize = 12f
            typeface = Typeface.DEFAULT_BOLD
        })
        addGap(aboutCard, 6)
        aboutCard.addView(TextView(this).apply {
            text = "Keyck v1.0.0 · Free & open source (MIT)"
            setTextColor(UiTheme.TEXT_PRIMARY)
            textSize = 13.5f
            typeface = Typeface.DEFAULT_BOLD
        })
        aboutCard.addView(TextView(this).apply {
            text = "Created by Bayazid Zaman. Zero locked features, zero ads. Optional support via Bangla QR:"
            setTextColor(UiTheme.TEXT_MUTED)
            textSize = 11.5f
            setPadding(0, UiTheme.dp(this@MainActivity, 4), 0, UiTheme.dp(this@MainActivity, 10))
        })

        val qrFrame = LinearLayout(this).apply {
            gravity = Gravity.CENTER
            background = UiTheme.roundedCard(this@MainActivity, Color.WHITE, UiTheme.BORDER_CARD, 12)
            val p = UiTheme.dp(this@MainActivity, 6)
            setPadding(p, p, p, p)
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                gravity = Gravity.CENTER_HORIZONTAL
            }
        }
        val qrSize = UiTheme.dp(this, 152)
        qrFrame.addView(ImageView(this).apply {
            setImageResource(R.drawable.bangla_donate_qr)
            scaleType = ImageView.ScaleType.FIT_CENTER
            contentDescription = "Bangla QR — Bayazid Zaman / Keyck (kothbel)"
            layoutParams = LinearLayout.LayoutParams(qrSize, qrSize)
        })
        aboutCard.addView(qrFrame)
        aboutCard.addView(TextView(this).apply {
            text = "Bayazid Zaman · Keyck\nMerchant name: kothbel (purely optional)"
            setTextColor(UiTheme.TEXT_MUTED)
            textSize = 11.5f
            gravity = Gravity.CENTER
            setPadding(0, UiTheme.dp(this@MainActivity, 8), 0, 0)
        })
        root.addView(aboutCard)

        setContentView(scroll)
    }

    override fun onResume() {
        super.onResume()
        statusLine.text = KeyckService.currentStatus
        checkLiveStates()
        val filter = IntentFilter(KeyckService.ACTION_STATUS)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            registerReceiver(statusReceiver, filter, Context.RECEIVER_NOT_EXPORTED)
        } else {
            registerReceiver(statusReceiver, filter)
        }
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) {
            // Android allows reading clipboard cleanly when Keyck has focus
            KeyckService.sendPhoneClipboardNow(false)
        }
    }

    override fun onPause() {
        try { unregisterReceiver(statusReceiver) } catch (_: Throwable) {}
        super.onPause()
    }

    private fun selectMode(override: String) {
        BackendSelector.setModeOverride(this, override)
        Thread { KeyckService.reloadBackendOnService() }.start()
        checkLiveStates()
    }

    private fun refreshPairCard() {
        val paired = certStore.isPaired
        if (paired) {
            pairTitle.text = certStore.pairedPcName
            pairBadge.text = "PAIRED"
            pairBadge.setTextColor(UiTheme.ACCENT_GREEN)
            pairBadge.background = UiTheme.pill(this, UiTheme.ACCENT_GREEN_PILL, UiTheme.ACCENT_GREEN)
            qrBtn.visibility = View.GONE
            unpairBtn.visibility = View.VISIBLE
            (unpairBtn.layoutParams as? LinearLayout.LayoutParams)?.topMargin = 0
        } else {
            pairTitle.text = "No PC paired yet"
            pairBadge.text = "UNPAIRED"
            pairBadge.setTextColor(UiTheme.ACCENT_AMBER)
            pairBadge.background = UiTheme.pill(this, UiTheme.ACCENT_AMBER_PILL, UiTheme.ACCENT_AMBER)
            qrBtn.text = "Scan QR Code on PC"
            qrBtn.background = UiTheme.roundedButton(this, UiTheme.ACCENT_GREEN_BG)
            qrBtn.visibility = View.VISIBLE
            unpairBtn.visibility = View.GONE
        }
    }

    private fun refreshModeButtons(rootAlive: Boolean) {
        val ov = BackendSelector.getModeOverride(this)
        styleSeg(segAuto, ov == BackendSelector.OVERRIDE_AUTO)
        styleSeg(segRoot, ov == BackendSelector.OVERRIDE_ROOT)
        styleSeg(segStd, ov == BackendSelector.OVERRIDE_ACCESSIBILITY)

        val a11yAlive = KeyckAccessibilityService.isConnected()
        val resolved = BackendSelector.resolveMode(this, rootAlive)

        when (resolved) {
            BackendSelector.ResolvedMode.FULL_ROOT -> {
                activeModeLabel.text = "Mode: Full (Root)"
                activeModeLabel.setTextColor(UiTheme.ACCENT_GREEN)
                activeModePill.text = if (ov == BackendSelector.OVERRIDE_AUTO) "AUTO" else "MANUAL"
                activeModePill.setTextColor(UiTheme.ACCENT_GREEN)
                activeModePill.background = UiTheme.pill(this, UiTheme.ACCENT_GREEN_PILL, UiTheme.ACCENT_GREEN)
                modeHintText.text = "Best experience: full mouse, hover, shortcuts, and Ridmik Bengali typing."
                a11ySetupBox.visibility = View.GONE
                stdOptionsBox.visibility = View.GONE
            }
            BackendSelector.ResolvedMode.STANDARD_ACCESSIBILITY -> {
                activeModeLabel.text = "Mode: Standard (No Root)"
                activeModeLabel.setTextColor(UiTheme.ACCENT_BLUE)
                activeModePill.text = if (ov == BackendSelector.OVERRIDE_AUTO) "AUTO" else "MANUAL"
                activeModePill.setTextColor(UiTheme.ACCENT_BLUE)
                activeModePill.background = UiTheme.pill(this, UiTheme.BG_CARD_ALT, UiTheme.ACCENT_BLUE)
                modeHintText.text = "Exact edge crossing, tap, drag, scroll, and normal-field typing without root."
                a11ySetupBox.visibility = View.GONE
                stdOptionsBox.visibility = View.VISIBLE
            }
            BackendSelector.ResolvedMode.NEEDS_SETUP, null -> {
                activeModeLabel.text = "Mode: Setup needed"
                activeModeLabel.setTextColor(UiTheme.ACCENT_AMBER)
                activeModePill.text = "OFF"
                activeModePill.setTextColor(UiTheme.ACCENT_AMBER)
                activeModePill.background = UiTheme.pill(this, UiTheme.ACCENT_AMBER_PILL, UiTheme.ACCENT_AMBER)
                modeHintText.text = if (ov == BackendSelector.OVERRIDE_ROOT) {
                    "Full helper is not running yet. Tap Restart Full Helper below."
                } else {
                    "Turn on Phone Control below to use Keyck without root."
                }
                a11ySetupBox.visibility = if (ov == BackendSelector.OVERRIDE_ROOT) View.GONE else View.VISIBLE
                stdOptionsBox.visibility = if (ov == BackendSelector.OVERRIDE_ACCESSIBILITY) View.VISIBLE else View.GONE
            }
        }

        if (a11yAlive) {
            phoneCtrlDot.setTextColor(UiTheme.ACCENT_GREEN)
            phoneCtrlSub.text = "On — ready for no-root mode"
            phoneCtrlSub.setTextColor(UiTheme.TEXT_MUTED)
        } else {
            phoneCtrlDot.setTextColor(UiTheme.TEXT_MUTED)
            phoneCtrlSub.text = if (rootAlive) "Off (not needed in Full mode)" else "Off — tap to turn on"
            phoneCtrlSub.setTextColor(if (rootAlive) UiTheme.TEXT_MUTED else UiTheme.ACCENT_AMBER)
        }

        refreshStandardOptions()
    }

    private fun refreshStandardOptions() {
        val rc = BackendSelector.getRightClickMode(this)
        styleSeg(rClickLongBtn, rc != "back")
        styleSeg(rClickBackBtn, rc == "back")

        val mc = BackendSelector.getMiddleClickMode(this)
        styleSeg(mClickOffBtn, mc == "off")
        styleSeg(mClickHomeBtn, mc == "home")
        styleSeg(mClickRecentsBtn, mc == "recents")
    }

    private fun styleSeg(btn: Button, selected: Boolean) {
        btn.background = if (selected) {
            UiTheme.roundedCard(this, UiTheme.ACCENT_BLUE_BG, UiTheme.ACCENT_BLUE, 8)
        } else {
            UiTheme.roundedCard(this, UiTheme.BG_CARD_ALT, UiTheme.BORDER_CARD, 8)
        }
        btn.setTextColor(if (selected) Color.WHITE else UiTheme.TEXT_MUTED)
    }

    private fun confirmUnpair() {
        AlertDialog.Builder(this)
            .setTitle("Unpair PC?")
            .setMessage("Remove ${certStore.pairedPcName}? You can scan a QR code anytime to pair again.")
            .setPositiveButton("Unpair") { _, _ ->
                certStore.unpair()
                KeyckService.unpairOnService()
                refreshPairCard()
                Toast.makeText(this, "Unpaired.", Toast.LENGTH_SHORT).show()
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun checkLiveStates() {
        refreshPairCard()
        val hasOverlay = Settings.canDrawOverlays(this)
        overlayDot.setTextColor(if (hasOverlay) UiTheme.ACCENT_GREEN else UiTheme.ACCENT_AMBER)
        overlaySub.text = if (hasOverlay) "Granted — cursor can appear over apps" else "Missing — tap to grant"
        overlaySub.setTextColor(if (hasOverlay) UiTheme.TEXT_MUTED else UiTheme.ACCENT_AMBER)

        val pm = getSystemService(Context.POWER_SERVICE) as? android.os.PowerManager
        val ignoringBattery = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M && pm != null) {
            pm.isIgnoringBatteryOptimizations(packageName)
        } else true
        batteryDot.setTextColor(if (ignoringBattery) UiTheme.ACCENT_GREEN else UiTheme.ACCENT_AMBER)
        batterySub.text = if (ignoringBattery) "Unrestricted — stays alive in background" else "Restricted — tap to allow always running"
        batterySub.setTextColor(if (ignoringBattery) UiTheme.TEXT_MUTED else UiTheme.ACCENT_AMBER)

        Thread {
            val alive = BackendSelector.isRootDaemonAlive()
            runOnUiThread {
                daemonDot.setTextColor(if (alive) UiTheme.ACCENT_GREEN else UiTheme.TEXT_MUTED)
                daemonSub.text = if (alive) "Running — best experience active" else "Not running (optional if using no-root)"
                daemonSub.setTextColor(UiTheme.TEXT_MUTED)
                refreshModeButtons(alive)
            }
        }.start()
    }

    private fun ensureServiceStarted() {
        if (!KeyckService.isRunning) {
            val svc = Intent(this, KeyckService::class.java)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) startForegroundService(svc)
            else startService(svc)
        }
    }

    private fun restartRootDaemonAsync() {
        daemonSub.text = "Restarting..."
        daemonSub.setTextColor(UiTheme.ACCENT_BLUE)
        Thread {
            var code = -1
            var err = ""
            try {
                val p = Runtime.getRuntime().exec(arrayOf("su", "-c", "/data/adb/service.d/keyck-daemon.sh"))
                val buf = ByteArray(256)
                val n = p.errorStream.read(buf)
                if (n > 0) err = String(buf, 0, n).trim()
                code = p.waitFor()
                Thread.sleep(300)
            } catch (t: Throwable) {
                err = t.message ?: "exec error"
            }
            runOnUiThread {
                if (code != 0) {
                    daemonDot.setTextColor(UiTheme.ACCENT_AMBER)
                    daemonSub.text = "Could not start ($code)${if (err.isEmpty()) "" else ": $err"}"
                    daemonSub.setTextColor(UiTheme.ACCENT_AMBER)
                } else {
                    KeyckService.reloadBackendOnService()
                    checkLiveStates()
                }
            }
        }.start()
    }

    private fun openAccessibilitySettings() {
        try {
            startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
        } catch (_: Throwable) {
            Toast.makeText(this, "Open Settings → Accessibility → Keyck", Toast.LENGTH_LONG).show()
        }
    }

    private fun openAppInfo() {
        try {
            startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$packageName")))
        } catch (_: Throwable) {}
    }

    private fun requestIgnoreBatteryOptimizations() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            try {
                val pm = getSystemService(Context.POWER_SERVICE) as? android.os.PowerManager
                if (pm != null && pm.isIgnoringBatteryOptimizations(packageName)) {
                    Toast.makeText(this, "Already set to No restrictions.", Toast.LENGTH_SHORT).show()
                    return
                }
                startActivity(Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS,
                    Uri.parse("package:$packageName")))
            } catch (_: Throwable) {
                openAppInfo()
            }
        }
    }

    private fun openHyperOsAutostart() {
        val candidates = arrayOf(
            Intent().setComponent(ComponentName(
                "com.miui.securitycenter",
                "com.miui.permcenter.autostart.AutoStartManagementActivity")),
            Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$packageName"))
        )
        for (i in candidates) {
            try {
                startActivity(i)
                autostartSub.text = "Ensure Autostart is ON for reboot"
                return
            } catch (_: Throwable) {}
        }
        Toast.makeText(this, "Enable Autostart & No Battery Restriction in Settings.", Toast.LENGTH_LONG).show()
    }

    private fun makeCard(): LinearLayout {
        val p = UiTheme.dp(this, 16)
        return LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = UiTheme.roundedCard(this@MainActivity)
            setPadding(p, p, p, p)
        }
    }

    private fun makeButton(label: String, bg: Int): Button = Button(this).apply {
        text = label
        setTextColor(Color.WHITE)
        background = UiTheme.roundedButton(this@MainActivity, bg)
        isAllCaps = false
        textSize = 14f
        typeface = Typeface.DEFAULT_BOLD
        gravity = Gravity.CENTER
        setPadding(UiTheme.dp(this@MainActivity, 14), UiTheme.dp(this@MainActivity, 11),
            UiTheme.dp(this@MainActivity, 14), UiTheme.dp(this@MainActivity, 11))
    }

    private fun makeSmallButton(label: String, bg: Int, onClick: () -> Unit): Button = Button(this).apply {
        text = label
        setTextColor(Color.WHITE)
        background = UiTheme.roundedButton(this@MainActivity, bg, 8)
        isAllCaps = false
        textSize = 12f
        typeface = Typeface.DEFAULT_BOLD
        setPadding(UiTheme.dp(this@MainActivity, 8), UiTheme.dp(this@MainActivity, 8),
            UiTheme.dp(this@MainActivity, 8), UiTheme.dp(this@MainActivity, 8))
        setOnClickListener { onClick() }
    }

    private fun makeSmallSegButton(label: String, onClick: () -> Unit): Button = Button(this).apply {
        text = label
        isAllCaps = false
        textSize = 12.5f
        typeface = Typeface.DEFAULT_BOLD
        setPadding(UiTheme.dp(this@MainActivity, 6), UiTheme.dp(this@MainActivity, 8),
            UiTheme.dp(this@MainActivity, 6), UiTheme.dp(this@MainActivity, 8))
        setOnClickListener { onClick() }
    }

    private fun segLp(startDp: Int, endDp: Int): LinearLayout.LayoutParams =
        LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
            marginStart = UiTheme.dp(this@MainActivity, startDp)
            marginEnd = UiTheme.dp(this@MainActivity, endDp)
        }

    private fun makeHealthRow(title: String, subtitle: String, onClick: () -> Unit): Triple<LinearLayout, TextView, TextView> {
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = UiTheme.roundedCard(this@MainActivity, UiTheme.BG_CARD_ALT, UiTheme.BORDER_CARD, 10)
            setPadding(UiTheme.dp(this@MainActivity, 12), UiTheme.dp(this@MainActivity, 10),
                UiTheme.dp(this@MainActivity, 12), UiTheme.dp(this@MainActivity, 10))
            setOnClickListener { onClick() }
        }
        val dot = TextView(this).apply {
            text = "●"
            textSize = 13f
            setTextColor(UiTheme.ACCENT_BLUE)
            setPadding(0, 0, UiTheme.dp(this@MainActivity, 10), 0)
        }
        val col = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }
        col.addView(TextView(this).apply {
            text = title
            setTextColor(UiTheme.TEXT_PRIMARY)
            textSize = 14f
            typeface = Typeface.DEFAULT_BOLD
        })
        val sub = TextView(this).apply {
            text = subtitle
            setTextColor(UiTheme.TEXT_MUTED)
            textSize = 12f
        }
        col.addView(sub)
        row.addView(dot)
        row.addView(col)
        row.addView(TextView(this).apply {
            text = "›"
            setTextColor(UiTheme.TEXT_MUTED)
            textSize = 20f
        })
        return Triple(row, dot, sub)
    }

    private fun addGap(parent: LinearLayout, dpSize: Int) {
        parent.addView(View(this).apply {
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, UiTheme.dp(this@MainActivity, dpSize))
        })
    }
}
