package com.example.serialterminal

import android.app.PendingIntent
import android.Manifest
import android.content.BroadcastReceiver
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import com.hoho.android.usbserial.driver.UsbSerialPort
import com.hoho.android.usbserial.driver.UsbSerialProber
import com.hoho.android.usbserial.util.SerialInputOutputManager
import org.json.JSONArray
import org.json.JSONObject
import org.vosk.Model
import org.vosk.Recognizer
import org.vosk.android.RecognitionListener
import org.vosk.android.SpeechService
import java.io.BufferedInputStream
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.util.Locale
import java.util.zip.ZipInputStream
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.min
import kotlin.math.sqrt

/**
 * Minimal USB serial terminal for an Arduino (tested design target: UNO R4 Minima).
 * Receives text from the board, and sends typed commands followed by a newline.
 */
class MainActivity : AppCompatActivity(), SerialInputOutputManager.Listener {

    companion object {
        private const val ACTION_USB_PERMISSION = "com.example.serialterminal.USB_PERMISSION"
        private const val MAX_LOG_CHARS = 20000

        // Offline speech model (Vosk, runs on the phone, no Google). Downloaded once.
        private const val MODEL_URL = "https://alphacephei.com/vosk/models/vosk-model-small-en-us-0.15.zip"
        private const val MODEL_DIR = "vosk-model"
        private const val MODEL_URL_ZH = "https://alphacephei.com/vosk/models/vosk-model-small-cn-0.22.zip"
        private const val MODEL_DIR_ZH = "vosk-model-cn"
        private const val CATCHPHRASE_ZH = "请"
        private const val DEFAULT_CM = 30f  // "go forward" with no distance

        // While voice is on, a command is only obeyed if the phrase contains this word
        // (e.g. "please turn left"). "Stop" is always obeyed, with or without it.
        private const val CATCHPHRASE = "please"

        // Only these words can be recognized, which makes the small model far more accurate.
        private val VOICE_WORDS = listOf(
            "please", "obstacle", "phone", "look", "up", "down", "straight", "center", "home", "align", "turn", "left", "right", "go", "forward", "forwards", "ahead", "back", "backward",
            "backwards", "reverse", "drive", "move", "stop", "brake", "halt", "freeze", "coast",
            "stepper", "rotate", "half", "full", "degrees", "degree", "speed", "rpm", "release",
            "distance", "centimeters", "centimeter", "meters", "meter", "minus", "negative",
            "counterclockwise", "help", "commands",
            "zero", "one", "two", "three", "four", "five", "six", "seven", "eight", "nine",
            "ten", "eleven", "twelve", "thirteen", "fourteen", "fifteen", "sixteen",
            "seventeen", "eighteen", "nineteen", "twenty", "thirty", "forty", "fifty",
            "sixty", "seventy", "eighty", "ninety", "hundred"
        )
        private val VOICE_GRAMMAR: String = JSONArray(VOICE_WORDS + "[unk]").toString()

        // Quick-command buttons: label to command sent (a newline is added).
        // Edit this list to change the buttons. Each inner list is one row.
        // "Backward" turns the robot around 180° and then drives forward that far (b). "b f 25" (Commands list) drives
        // straight backward without turning. The robot only backs up by itself for 5 cm after a hole stop.
        // A number in braces, like "l {90}", is a value you can change: the button asks for it first.
        private val QUICK_ROWS = listOf(
            listOf("Left" to "l {90}", "Stop" to "0", "Right" to "r {90}"),
            listOf("Forward" to "f {25}", "Backward" to "b {25}", "Distance" to "u"),
            listOf("Hole sensors" to "x", "Hole limit" to "j {60}", "Hole auto" to "j a {20}"),
            listOf("Sensors off" to "x 0", "Sensors on" to "x 1", "Restart sensors" to "x r"),
            listOf("Square to wall" to "q", "Zero here" to "z", "Align" to "a"),
            listOf("North" to "n", "Face heading" to "n {90}", "Heading" to "nh"),
            listOf("Calibrate all" to "c", "Calibrate stepper" to "cs", "Calibrate wheels" to "cw"),
            listOf("Calibrate compass" to "nc", "Auto-adjust" to "g", "Look straight" to "m h"),
            listOf("Look at angle" to "m a {45}", "Step" to "m {90}", "Step stop" to "m x")
        )

        // The "Commands" button: groups of commands with an explanation each. Tapping a command puts its text in the
        // input box (it is only sent when you press Send).
        private val COMMAND_GROUPS = listOf(
            "Driving and turning" to listOf(
                Cmd("f <cm>", "f ", "Drive forward that many cm, then stop. Example: f 30"),
                Cmd("b <cm>", "b ", "Turn around 180°, then drive forward that many cm. This is the \"Backward\" button. Example: b 25"),
                Cmd("b f <cm>", "b f ", "Force: drive straight backward that many cm, without turning around. The hole and obstacle stops do not work backward (nothing looks behind the robot), so keep the way clear. Example: b f 25"),
                Cmd("l <deg>", "l ", "Turn left on the spot by that many degrees. The phone's gyro measures the turn. Example: l 90"),
                Cmd("r <deg>", "r ", "Turn right on the spot by that many degrees. Example: r 90"),
                Cmd("0", "0", "Stop everything now. Any command sent while the robot is moving also stops it."),
                Cmd("v <cm/s>", "v ", "Set the drive speed, 5-60 cm/s. Example: v 30"),
                Cmd("v", "v", "Show the drive speed."),
                Cmd("o <cm>", "o ", "Obstacle stop: the robot brakes when something is closer than this in front of it (3-200 cm). o 0 turns it off. Example: o 20"),
                Cmd("o", "o", "Show the obstacle stop distance."),
                Cmd("x", "x", "Show what the two hole sensors (VL53L0X, one in front of each wheel) read right now, in mm: \"floor\" or \"NO FLOOR\". Use it to pick the limits. Nothing moves."),
                Cmd("x <0/1>", "x ", "Turn the hole stop AND the two hole sensors on (1) or off (0) (saved; off = the VL53L0X chips are switched off). When it is on, the robot brakes and backs up 5 cm if a hole sensor sees no floor while driving forward, and it will not start a drive at an edge. x 0 = off, x 1 = on."),
                Cmd("x r", "x r", "Restart both hole sensors (use it if a sensor is stuck at 8191 mm)."),
                Cmd("j", "j", "Show the hole limits in mm (left and right sensor). A reading above the limit means no floor."),
                Cmd("j a [mm]", "j a ", "Set the hole limits automatically: the robot averages the floor distance of both sensors for 1 second (keep it over the floor) and sets each limit to that average plus a margin (default 20 mm, or the number you give). It then does this again at every power-on, so start the robot over the floor. Typing the limits yourself with j turns this off. Saved. Example: j a 30"),
                Cmd("j <mm> [mm]", "j ", "Set the hole limits in mm (saved). One number sets both sensors, two numbers set left then right. Use x to read the floor distance, then set the limit a bit above it. Example: j 60 70"),
                Cmd("g", "g", "Turn auto-adjust on or off. When it is on, the robot checks its heading with the gyro after each drive or turn and corrects it slowly. g 1 = on, g 0 = off, g 2 = only show."),
                Cmd("p", "p", "Show the straight-driving PID values (how strongly it steers back onto a straight line)."),
                Cmd("p <P> <I> <D>", "p ", "Set the straight-driving PID values. Example: p 60 20 8")
            ),
            "Direction and zero" to listOf(
                Cmd("z", "z", "Call the direction the robot faces now 0°. Nothing moves."),
                Cmd("q", "q", "Face the wall in front squarely. The robot turns from -20° to +20°, measures the distance at each step, turns to where the wall is nearest, and that direction becomes 0°. Needs a flat wall 35-150 cm away. The app also saves the wall's compass heading."),
                Cmd("a", "a", "Align: turn to the closest axis (0°, 90°, 180° or 270° from zero)."),
                Cmd("a <deg>", "a ", "Turn to face an absolute direction, measured from zero. Example: a 45")
            ),
            "Compass (magnetic north)" to listOf(
                Cmd("n", "n", "Turn to face magnetic north, using the phone's compass. The phone looks straight first. Makes up to 3 turns until it is within 3°."),
                Cmd("n <deg>", "n ", "Turn to a compass heading. 90 = east, 180 = south, -90 = west. Example: n 90"),
                Cmd("nh", "nh", "Show the compass heading and the magnetic field strength (about 25-65 µT is normal). Nothing moves."),
                Cmd("nc", "nc", "Calibrate the compass. The robot turns once around on the spot (four quarter turns) and learns its own magnetic offset and which way the heading counts. Run it once, away from metal."),
                Cmd("nf", "nf", "Flip the compass side. Use it if n ends up 90° or 180° off.")
            ),
            "Calibration and settings" to listOf(
                Cmd("c", "c", "Calibrate everything: the stepper, then the compass, then the wheels. Face a flat wall 35-150 cm away with room to spin. The robot squares to the wall first and returns to that direction at the end."),
                Cmd("cs", "cs", "Calibrate only the stepper: how many degrees the phone tilts per stepper degree."),
                Cmd("cw", "cw", "Calibrate only the wheels: wheel diameter and track width. Face a wall 35-150 cm away."),
                Cmd("d <cm>", "d ", "Set the wheel diameter by hand. Example: d 6.05"),
                Cmd("d", "d", "Show the wheel diameter."),
                Cmd("w <cm>", "w ", "Set the track width (distance between the wheels) by hand. Example: w 13.8"),
                Cmd("w", "w", "Show the track width."),
                Cmd("k", "k", "Forget the saved settings (diameter, track width, speeds). They go back to the defaults.")
            ),
            "Phone tilt (stepper)" to listOf(
                Cmd("m <deg>", "m ", "Tilt the phone that many degrees MORE (up is +, down is -). The phone's sensor finishes the move, so the angle is real. Example: m 90"),
                Cmd("m a <deg>", "m a ", "Tilt the phone TO an angle: 0 = straight, 90 = up, -90 = down. Example: m a 45"),
                Cmd("m h", "m h", "Look straight (0°)."),
                Cmd("m z", "m z", "Call the stepper's current position \"straight\". Nothing moves."),
                Cmd("m s <deg>", "m s ", "Tell the board the position counter is this many degrees from straight, with no movement. Use it if the board lost track of the stepper. Example: m s 0"),
                Cmd("m l <deg>", "m l ", "Set how far the stepper may turn from straight, 60-120°. The app sets it for you after the stepper calibration. m l shows it."),
                Cmd("m v <rpm>", "m v ", "Set the stepper speed, 1-15 RPM. Example: m v 8"),
                Cmd("m v", "m v", "Show the stepper speed."),
                Cmd("m x", "m x", "Stop the stepper and release the coils.")
            ),
            "Other" to listOf(
                Cmd("1 <speed>", "1 ", "Manual: set motor 1 power, -255 to 255. Example: 1 120"),
                Cmd("2 <speed>", "2 ", "Manual: set motor 2 power, -255 to 255. Example: 2 -80"),
                Cmd("e", "e", "Encoder check: push the robot by hand and watch the counts. Send any key to stop."),
                Cmd("s", "s", "Sleep or wake the motor driver."),
                Cmd("u", "u", "Read the ultrasonic distance in front, in cm."),
                Cmd("h", "h", "Ask the board to print its own short command list in the log.")
            )
        )
    }

    private lateinit var usbManager: UsbManager

    private var port: UsbSerialPort? = null
    private var ioManager: SerialInputOutputManager? = null

    private lateinit var baudInput: EditText
    private lateinit var connectButton: Button
    private lateinit var statusText: TextView
    private lateinit var logScroll: ScrollView
    private lateinit var logText: TextView
    private lateinit var sendInput: EditText
    private lateinit var sendButton: Button
    private lateinit var clearButton: Button
    private lateinit var commandsButton: Button
    private lateinit var voiceButton: Button
    private lateinit var scrollButton: Button
    private var autoScroll = true
    private lateinit var speedSeek: SeekBar
    private lateinit var speedValue: TextView
    private lateinit var driveSeek: SeekBar
    private lateinit var driveValue: TextView
    private lateinit var obstacleSeek: SeekBar
    private lateinit var obstacleValue: TextView
    private lateinit var levelButton: Button
    private lateinit var tiltText: TextView

    private val log = StringBuilder()
    private val quickButtons = mutableListOf<Button>()

    // Offline voice recognition state
    private var voskModel: Model? = null
    private var voiceLang = "en"  // "en" or "zh"
    private val isZh get() = voiceLang == "zh"
    private val modelDir get() = if (isZh) MODEL_DIR_ZH else MODEL_DIR
    private val modelUrl get() = if (isZh) MODEL_URL_ZH else MODEL_URL
    private val catchphrase get() = if (isZh) CATCHPHRASE_ZH else CATCHPHRASE
    private var speechService: SpeechService? = null
    private var activeRecognizer: Recognizer? = null
    private var listening = false      // the microphone is open right now
    private var voiceWanted = false    // the user switched voice on (it pauses in the background)
    private var downloading = false

    private val micPermission = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        if (granted) startVoice() else setStatus("Microphone permission denied")
    }

    private val usbReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            when (intent.action) {
                ACTION_USB_PERMISSION -> {
                    val granted = intent.getBooleanExtra(UsbManager.EXTRA_PERMISSION_GRANTED, false)
                    if (granted) {
                        connect()
                    } else {
                        setStatus("USB permission denied")
                    }
                }
                UsbManager.ACTION_USB_DEVICE_DETACHED -> {
                    if (port != null) {
                        disconnect()
                        setStatus("Device unplugged")
                    }
                }
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        installCrashReporter()
        setContentView(R.layout.activity_main)
        // The phone is the robot's gyro, so the screen must stay on and the app in front
        window.addFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)

        usbManager = getSystemService(Context.USB_SERVICE) as UsbManager

        baudInput = findViewById(R.id.baudInput)
        connectButton = findViewById(R.id.connectButton)
        statusText = findViewById(R.id.statusText)
        logScroll = findViewById(R.id.logScroll)
        logScroll.setOnTouchListener { _, _ -> lastTouchAt = SystemClock.elapsedRealtime(); false }
        logText = findViewById(R.id.logText)
        sendInput = findViewById(R.id.sendInput)
        sendButton = findViewById(R.id.sendButton)
        clearButton = findViewById(R.id.clearButton)
        commandsButton = findViewById(R.id.commandsButton)
        voiceButton = findViewById(R.id.voiceButton)
        scrollButton = findViewById(R.id.scrollButton)
        speedSeek = findViewById(R.id.speedSeek)
        speedValue = findViewById(R.id.speedValue)
        driveSeek = findViewById(R.id.driveSeek)
        driveValue = findViewById(R.id.driveValue)
        obstacleSeek = findViewById(R.id.obstacleSeek)
        obstacleValue = findViewById(R.id.obstacleValue)
        levelButton = findViewById(R.id.levelButton)
        // Keep the controls to at most 40% of the screen so the log always has room
        val controlsScroll = findViewById<ScrollView>(R.id.controlsScroll)
        controlsScroll.post {
            val max = (resources.displayMetrics.heightPixels * 0.40f).toInt()
            if (controlsScroll.height > max) {
                controlsScroll.layoutParams = controlsScroll.layoutParams.apply { height = max }
            }
        }
        tiltText = findViewById(R.id.tiltText)
        tiltGain = getSharedPreferences("prefs", MODE_PRIVATE).getFloat("tiltGain", 1f)
        loadCompassPrefs()
        gainLearned = getSharedPreferences("prefs", MODE_PRIVATE).contains("tiltGain")
        levelButton.setOnClickListener {
            if (!levelOn) targetPitch = 0f   // tapping Auto-level on always means: level the phone (0°), not an old target
            setAutoLevel(!levelOn)
            // Remember the choice for the next connection
            getSharedPreferences("prefs", MODE_PRIVATE).edit().putBoolean("autoLevel", levelOn).apply()
        }

        uiZh = getSharedPreferences("prefs", MODE_PRIVATE).getBoolean("uiZh", false)
        langButton = findViewById(R.id.langButton)
        // The five buttons in the bottom row use a slightly smaller text so that every name fits ("Commands", ...)
        for (b in listOf(scrollButton, voiceButton, commandsButton, clearButton, langButton)) b.textSize = 11f
        langButton.setOnClickListener {
            uiZh = !uiZh
            getSharedPreferences("prefs", MODE_PRIVATE).edit().putBoolean("uiZh", uiZh).apply()
            applyLanguage()
        }
        buildQuickButtons()

        connectButton.setOnClickListener {
            if (port == null) connect() else {
                disconnect()
                setStatus("Disconnected")
            }
        }
        sendButton.setOnClickListener { sendText() }
        sendInput.setOnEditorActionListener { _, actionId, _ ->
            if (actionId == EditorInfo.IME_ACTION_SEND) {
                sendText()
                true
            } else {
                false
            }
        }
        clearButton.setOnClickListener {
            log.setLength(0)
            logText.text = ""
        }
        commandsButton.setOnClickListener { showCommandList() }
        scrollButton.setOnClickListener {
            autoScroll = !autoScroll
            scrollButton.text = t(if (autoScroll) "Scroll: on" else "Scroll: off")
            // Turning it back on jumps to the newest line
            if (autoScroll) logScroll.post { logScroll.fullScroll(View.FOCUS_DOWN) }
        }
        voiceButton.setOnClickListener { startVoice() }
        voiceLang = getSharedPreferences("prefs", MODE_PRIVATE).getString("voiceLang", "en") ?: "en"
        applyLanguage()
        voiceButton.setOnLongClickListener {
            showVoiceMenu()
            true
        }

        // Slider is 0..14, which maps to 1..15 RPM. The command is sent when you let go.
        // Obstacle stop distance: 0 = off, 3..100 cm. Sent as "o <cm>" when you let go.
        obstacleSeek.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(seekBar: SeekBar, progress: Int, fromUser: Boolean) {
                obstacleValue.text = if (progress < 3) "off" else "$progress cm"
            }

            override fun onStartTrackingTouch(seekBar: SeekBar) {}

            override fun onStopTrackingTouch(seekBar: SeekBar) {
                val cm = if (seekBar.progress < 3) 0 else seekBar.progress
                sendCommand("o $cm")
            }
        })

        // Drive speed slider is 0..55, which maps to 5..60 cm/s. Sent as "v <cm/s>" on release.
        driveSeek.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(seekBar: SeekBar, progress: Int, fromUser: Boolean) {
                driveValue.text = "${progress + 5} cm/s"
            }

            override fun onStartTrackingTouch(seekBar: SeekBar) {}

            override fun onStopTrackingTouch(seekBar: SeekBar) {
                sendCommand("v ${seekBar.progress + 5}")
            }
        })

        speedSeek.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(seekBar: SeekBar, progress: Int, fromUser: Boolean) {
                speedValue.text = "${progress + 1} RPM"
            }

            override fun onStartTrackingTouch(seekBar: SeekBar) {}

            override fun onStopTrackingTouch(seekBar: SeekBar) {
                sendCommand("m v ${seekBar.progress + 1}")
            }
        })

        val filter = IntentFilter().apply {
            addAction(ACTION_USB_PERMISSION)
            addAction(UsbManager.ACTION_USB_DEVICE_DETACHED)
        }
        ContextCompat.registerReceiver(this, usbReceiver, filter, ContextCompat.RECEIVER_NOT_EXPORTED)

        setConnected(false)
        showPreviousCrash()
    }

    // ---------------------------------------------------------------- crash report

    private fun crashFile() = File(filesDir, "last_crash.txt")

    // Saves the stack trace of any crash so it can be shown the next time the app opens.
    private fun installCrashReporter() {
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, error ->
            try {
                crashFile().writeText("Thread: ${thread.name}\n${Log.getStackTraceString(error)}")
            } catch (_: Throwable) {}
            previous?.uncaughtException(thread, error)
        }
    }

    private fun showPreviousCrash() {
        val file = crashFile()
        if (!file.exists()) return
        val text = try { file.readText() } catch (_: Exception) { return }
        file.delete()

        AlertDialog.Builder(this)
            .setTitle("The app crashed last time")
            .setMessage(text.take(6000))
            .setPositiveButton("Copy") { _, _ ->
                val clipboard = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                clipboard.setPrimaryClip(ClipData.newPlainText("crash", text))
                Toast.makeText(this, t("Copied"), Toast.LENGTH_SHORT).show()
            }
            .setNegativeButton("Close", null)
            .show()
    }

    override fun onDestroy() {
        super.onDestroy()
        unregisterReceiver(usbReceiver)
        stopListening()
        try { voskModel?.close() } catch (_: Exception) {}
        voskModel = null
        disconnect()
    }

    // ---------------------------------------------------------------- connection

    // Any error while connecting is shown in the status line and the log instead of crashing.
    private fun connect() {
        try {
            connectInner()
        } catch (e: Throwable) {
            try { port?.close() } catch (_: Exception) {}
            port = null
            ioManager = null
            setConnected(false)
            setStatus("Connect error: ${e.javaClass.simpleName}: ${e.message}")
            appendLog("Connect error:\n${Log.getStackTraceString(e)}\n")
        }
    }

    private fun connectInner() {
        if (port != null) return

        val driver = UsbSerialProber.getDefaultProber().findAllDrivers(usbManager).firstOrNull()
        if (driver == null) {
            setStatus("No USB serial device found. Plug the Arduino in with a USB-C OTG cable.")
            return
        }

        val device = driver.device
        if (!usbManager.hasPermission(device)) {
            requestUsbPermission(device)
            return
        }

        val connection = usbManager.openDevice(device)
        if (connection == null) {
            setStatus("Could not open the USB device")
            return
        }

        val baud = baudInput.text.toString().toIntOrNull() ?: 9600
        val serialPort = driver.ports[0]
        try {
            serialPort.open(connection)
            // The R4's native USB port ignores baud, and some phones reject these
            // control requests ("ControlTransfer failed"), so each one is optional.
            try {
                serialPort.setParameters(baud, 8, UsbSerialPort.STOPBITS_1, UsbSerialPort.PARITY_NONE)
            } catch (e: Exception) { appendLog("[setParameters skipped: ${e.message}]\n") }
            // Arduino native-USB boards usually only talk once the host asserts DTR
            try { serialPort.setDTR(true) } catch (e: Exception) { appendLog("[DTR skipped: ${e.message}]\n") }
            try { serialPort.setRTS(true) } catch (e: Exception) { appendLog("[RTS skipped: ${e.message}]\n") }
        } catch (e: Exception) {
            try { serialPort.close() } catch (_: Exception) {}
            setStatus("Open failed: ${e.message}")
            return
        }

        port = serialPort
        ioManager = SerialInputOutputManager(serialPort, this).also { it.start() }

        setConnected(true)
        yawCW = 0.0
        startMotion()
        levelHandler.postDelayed({ sendLearned() }, 3000)   // (also sent when the board restarts)
        levelHandler.postDelayed({ sendLimit() }, 3300)
        levelHandler.postDelayed({ sendCommand("g 2", quiet = true) }, 3600)   // ask the board whether Auto-adjust is on
        // Auto-level does NOT start by itself when you connect, unless the phone is tilted more than 90° (see below)
        // The board restarts when the port opens, so give it a few seconds before correcting.
        // ...but only when connected at 9600 baud.
        if (baud == 9600) {
            // Auto-level stays OFF on connect, unless the phone is tilted more than 90° from level
            // (then it is levelled once, and switches itself off when level). Checked for up to 3 s,
            // until the phone is still enough to give a steady tilt reading.
            val tConnect = SystemClock.elapsedRealtime()
            levelHandler.postDelayed(object : Runnable {
                override fun run() {
                    if (port == null || levelOn) return
                    val p = recentPitch()
                    if (p == null && SystemClock.elapsedRealtime() - tConnect < 3000) { levelHandler.postDelayed(this, 250); return }
                    if (p != null && abs(p) > 90f) {
                        targetPitch = 0f   // level to 0°, not an old target such as -90°
                        setAutoLevel(true)
                        levelWaitUntil = SystemClock.elapsedRealtime() + 1000
                        levelAutoStarted = true   // switches itself off once the phone is within tolerance
                    }
                }
            }, 1000)
            seedYawWhenReady()
        }
        setStatus("Connected at $baud baud")
    }

    private fun disconnect() {
        // Tell the robot to stop, then release the line cleanly (DTR/RTS low) before closing the port,
        // so the board does not stay stuck on a half-open USB connection.
        if (port != null && ioManager != null) {
            try { ioManager?.writeAsync("0\n".toByteArray(Charsets.UTF_8)) } catch (_: Exception) {}
            try { Thread.sleep(60) } catch (_: Exception) {}
        }
        ioManager?.let {
            it.setListener(null)
            it.stop()
        }
        ioManager = null
        try { port?.setDTR(false) } catch (_: Exception) {}
        try { port?.setRTS(false) } catch (_: Exception) {}
        try { port?.close() } catch (_: Exception) {}
        port = null
        setConnected(false)
    }

    private fun requestUsbPermission(device: UsbDevice) {
        val flags = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) PendingIntent.FLAG_MUTABLE else 0
        val intent = Intent(ACTION_USB_PERMISSION).setPackage(packageName)
        val pendingIntent = PendingIntent.getBroadcast(this, 0, intent, flags)
        usbManager.requestPermission(device, pendingIntent)
    }

    // ---------------------------------------------------------------- serial I/O

    override fun onNewData(data: ByteArray) {
        lastRxAt = SystemClock.elapsedRealtime()
        val text = String(data, Charsets.UTF_8)
        if (text.contains("Final: turned") || text.contains("stopped by user") || text.contains("Time limit") || text.contains("A wheel stopped") || text.contains("Turn stopped")) turnEndedAt = lastRxAt
        scanBoardLines(text)
        if (text.contains("Calibration done") || text.contains("Calibration cancelled") ||
            text.contains("stopped by user") || text.contains("calibration stopped", ignoreCase = true)
        ) motionBusy = false
        if (text.contains("Facing the wall squarely = 0 deg")) levelHandler.postDelayed({ saveWallHeading() }, 1200)   // after the robot has settled
        runOnUiThread { val shown = displayText(text); if (shown.isNotEmpty()) appendLog(shown) }
    }

    override fun onRunError(e: Exception) {
        runOnUiThread {
            disconnect()
            setStatus("Connection lost: ${e.message}")
        }
    }

    private fun sendText() {
        val text = sendInput.text.toString()
        if (text.isEmpty()) { hideKeyboard(); return }
        if (sendCommand(text)) sendInput.text.clear()
        hideKeyboard()
    }

    // The keyboard closes every time Send is pressed
    private fun hideKeyboard() {
        try {
            val imm = getSystemService(Context.INPUT_METHOD_SERVICE) as android.view.inputmethod.InputMethodManager
            imm.hideSoftInputFromWindow(sendInput.windowToken, 0)
        } catch (_: Exception) {}
        sendInput.clearFocus()
    }

    // ---- Learned braking values: the board reports "[learned <turn deg> <left cm> <right cm>]",
    // the app keeps them, and sends them back ("y ...") every time it connects.
    private val rxLine = StringBuilder()
    private val learnedRegex = Regex("""\[learned (-?\d+(?:\.\d+)?) (-?\d+(?:\.\d+)?) (-?\d+(?:\.\d+)?)]""")

    private fun scanBoardLines(text: String) {
        for (ch in text) {
            if (ch == '\n') {
                val line = rxLine.toString().trim()
                rxLine.setLength(0)
                learnedRegex.find(line)?.let { m ->
                    getSharedPreferences("prefs", MODE_PRIVATE).edit()
                        .putString("learned", "${m.groupValues[1]} ${m.groupValues[2]} ${m.groupValues[3]}")
                        .apply()
                }
                // The board just (re)started: give it the saved values again
                if (line.contains("Distance drive ready")) runOnUiThread { sendLearned(); levelHandler.postDelayed({ sendLimit() }, 300); levelHandler.postDelayed({ sendCommand("g 2", quiet = true) }, 600) }
                if (line.startsWith("Auto-adjust ON") || line.startsWith("Auto-adjust OFF")) runOnUiThread { adjustOn = line.startsWith("Auto-adjust ON"); adjustButton?.text = adjustText() }
            } else if (ch != '\r' && rxLine.length < 200) {
                rxLine.append(ch)
            }
        }
    }

    private fun sendLearned() {
        val saved = getSharedPreferences("prefs", MODE_PRIVATE).getString("learned", null) ?: return
        if (port != null) sendCommand("y $saved")
    }

    // Sends one command plus a newline. Returns true if it was sent.
    private fun sendCommand(text: String, quiet: Boolean = false): Boolean {
        // Angle tracking: the app keeps the phone's angle (0 = straight, up is +). "m 90" means 90 degrees MORE,
        // "m a 45" means go TO 45, "m h" means straight. The phone's sensor drives the stepper there (one-shot Auto-level),
        // so the angle really is reached, and the tracked angle is the target, not the stepper's step count.
        if (!quiet && port != null && motionRunning && !stepCalRunning) {
            val t = text.trim()
            val rel = Regex("^m\\s+(-?\\d+(\\.\\d+)?)$", RegexOption.IGNORE_CASE).find(t)
            val abs0 = Regex("^m\\s+a\\s+(-?\\d+(\\.\\d+)?)$", RegexOption.IGNORE_CASE).find(t)
            val newT: Float? = when {
                rel != null -> (if (levelOn) targetPitch else trackedAngle) + rel.groupValues[1].toFloat()
                abs0 != null -> abs0.groupValues[1].toFloat()
                t.equals("m h", ignoreCase = true) -> 0f
                else -> null
            }
            if (newT != null) {
                val from = if (levelOn) targetPitch else trackedAngle
                val to = newT.coerceIn(-90f, 90f)
                trackedAngle = to
                targetPitch = to
                attempts = 0; gaveUp = false; noEffect = 0; pendingActive = false
                levelWaitUntil = 0L
                // After the move the phone's sensor adjusts the angle itself: one-shot Auto-level that switches itself off
                if (!levelOn) {
                    setAutoLevel(true)
                    if (levelOn) levelAutoStarted = true
                }
                // The motor turns by steps in one go (the gain says how far the stepper must turn). Then Auto-level (switched on for this move if it was off) adjusts the small rest with the sensor.
                if (abs(to - from) > 0.01f) {
                    // only 90% of the way by steps: if the gain is a bit off, the phone stops short and the sensor finishes from below (no overshoot)
                    val d = 0.9f * (to - from) / (if (gainLearned) tiltGain else 1f)
                    sendCommand(String.format(Locale.US, "m %.2f", d), quiet = true)
                    val rpm = speedSeek.progress + 1
                    levelWaitUntil = SystemClock.elapsedRealtime() + 300 + (abs(d) / (6f * rpm) * 1000f).toLong() + 700
                }
                if (log.isNotEmpty() && log.last() != '\n') log.append('\n')
                appendLog("> $text\n[angle ${"%+.1f".format(Locale.US, from)}° → ${"%+.1f".format(Locale.US, to)}°]\n")
                return true
            }
        }
        // Compass commands (the board does not know them): n = face magnetic north, nh = show heading, nc = calibrate, nf = flip side
        if (!quiet) {
            val cc = text.trim().lowercase()
            val nDeg = Regex("^n\\s+(-?\\d+(\\.\\d+)?)$").find(cc)
            if (cc == "n" || cc == "nh" || cc == "nc" || cc == "nf" || nDeg != null) {
                if (log.isNotEmpty() && log.last() != '\n') log.append('\n')
                appendLog("> $text\n")
                if (nDeg != null) { faceNorth(norm180(nDeg.groupValues[1].toFloat())); return true }
                when (cc) {
                    "n" -> faceNorth()
                    "nh" -> showHeading()
                    "nc" -> calibrateCompass()
                    else -> {
                        compassOffset = if (compassOffset < 0f) 90f else -90f
                        getSharedPreferences("prefs", MODE_PRIVATE).edit().putFloat("compassOffset", compassOffset).apply()
                        calLog("Compass side flipped (offset ${compassOffset.toInt()}°). Try n again")
                    }
                }
                return true
            }
        }
        // "c" first calibrates the stepper (phone tilt per stepper degree), then runs the wheel calibration
        if (!quiet && !stepCalSkip && text.trim().equals("c", ignoreCase = true)) {
            startStepperCalibration()
            return true
        }

        // "cs" = stepper calibration only, "cw" = wheel calibration only (the board only knows "c")
        if (!quiet && !stepCalSkip && text.trim().equals("cs", ignoreCase = true)) {
            startStepperCalibration(withWheels = false)
            return true
        }
        if (!quiet && !stepCalSkip && text.trim().equals("cw", ignoreCase = true)) {
            runWheelCalibration()
            return true
        }
        val io = ioManager
        if (port == null || io == null) {
            Toast.makeText(this, t("Not connected"), Toast.LENGTH_SHORT).show()
            return false
        }

        try {
            // "m a 90" means the PHONE looks 90 degrees up: the stepper turns 90 / gain degrees
            var outText = text
            if (!levelOn && gainLearned) {
                Regex("^m\\s+a\\s+(-?\\d+(\\.\\d+)?)$").find(text.trim())?.let {
                    outText = String.format(Locale.US, "m a %.1f", it.groupValues[1].toFloat() / tiltGain)
                }
                // a plain "m 90" also means the phone tilts 90 degrees: the stepper turns 90 / |gain| (direction unchanged)
                if (!quiet) Regex("^m\\s+(-?\\d+(\\.\\d+)?)$").find(text.trim())?.let {
                    outText = String.format(Locale.US, "m %.1f", it.groupValues[1].toFloat() / abs(tiltGain))
                }
            }
            io.writeAsync((outText + "\n").toByteArray(Charsets.UTF_8))
        } catch (e: Exception) {
            setStatus("Send failed: ${e.message}")
            return false
        }

        if (text.trim().equals("k", ignoreCase = true)) {
            getSharedPreferences("prefs", MODE_PRIVATE).edit().remove("learned").apply()
        }

        // A drive/turn/align/calibrate is running: auto-level must not interrupt it
        if (text.trim().firstOrNull()?.lowercaseChar()?.let { it in "fblacet12q" } == true) {
            motionBusy = true
            // Calibration has long silent pauses (countdown, waiting for the gyro), so wait for
            // its "done"/"cancelled" message instead of a short silence.
            busyQuietMs = if (text.trim().startsWith("c", ignoreCase = true)) 20000L else 1200L
            lastRxAt = SystemClock.elapsedRealtime()
        }

        if (!quiet) {   // Auto-level's own small corrections are not echoed (they would flood the log)
            if (log.isNotEmpty() && log.last() != '\n') log.append('\n')
            appendLog("> $text\n")
        }
        return true
    }

    // ---------------------------------------------------------------- UI helpers

    // A quick button whose command has a value in braces, e.g. "l {90}", asks for the value first (the number in braces is the suggestion)
    private fun askValueAndSend(label: String, template: String) {
        val m = Regex("\\{(-?[0-9.]*)\\}").find(template) ?: run { sendCommand(template); return }
        val input = EditText(this).apply {
            inputType = android.text.InputType.TYPE_CLASS_NUMBER or android.text.InputType.TYPE_NUMBER_FLAG_DECIMAL or android.text.InputType.TYPE_NUMBER_FLAG_SIGNED
            setText(m.groupValues[1])
            setSelection(text.length)
        }
        val dialog = AlertDialog.Builder(this)
            .setTitle(t(label))
            .setMessage(template.replace(m.value, "…"))
            .setView(input)
            .setPositiveButton(t("Send")) { _, _ ->
                val v = input.text.toString().trim()
                if (v.isNotEmpty() && v != "-" && v != ".") sendCommand(template.replace(m.value, v))
            }
            .setNegativeButton(t("Cancel"), null)
            .create()
        dialog.window?.setSoftInputMode(android.view.WindowManager.LayoutParams.SOFT_INPUT_STATE_VISIBLE)
        dialog.show()
    }

    // Auto-adjust (the board's heading correction after each move): the board says "Auto-adjust ON/OFF" when it changes
    // and answers "g 2" with its state, so the button always shows what the board really does
    private var adjustOn: Boolean? = null
    private var adjustButton: Button? = null

    private fun adjustText() = t(when (adjustOn) { true -> "Auto-adjust: on"; false -> "Auto-adjust: off"; null -> "Auto-adjust: ?" })

    private fun buildQuickButtons() {
        val panel = findViewById<LinearLayout>(R.id.quickPanel)
        val columns = QUICK_ROWS.maxOf { it.size }          // every row has the same number of equal columns
        val buttonHeight = (52 * resources.displayMetrics.density).toInt()
        for (row in QUICK_ROWS) {
            // not baseline aligned: buttons with two lines of text would otherwise sit higher or lower than their neighbours
            val rowLayout = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; isBaselineAligned = false }
            for ((label, command) in row) {
                val button = Button(this).apply {
                    text = t(label)
                    isAllCaps = false
                    textSize = 13f
                    maxLines = 2
                    gravity = android.view.Gravity.CENTER
                    if (command == "g") {   // Auto-adjust works like Auto-level: it shows on/off and a tap switches it
                        adjustButton = this
                        text = adjustText()
                        setOnClickListener { sendCommand(if (adjustOn == true) "g 0" else "g 1") }
                    } else setOnClickListener { if (command.contains("{")) askValueAndSend(label, command) else sendCommand(command) }
                }
                quickButtons.add(button)
                rowLayout.addView(button, LinearLayout.LayoutParams(0, buttonHeight, 1f))
            }
            repeat(columns - row.size) {   // a short row: empty cells keep the buttons the same size and in the same columns
                rowLayout.addView(android.view.View(this), LinearLayout.LayoutParams(0, buttonHeight, 1f))
            }
            panel.addView(
                rowLayout,
                LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                )
            )
        }
    }

    // ---------------------------------------------------------------- auto-level
    // Phone upright (portrait), front camera facing forward. Gravity gives the real tilt:
    // pitch = atan2(z, y), 0 = looking straight ahead, positive = looking up.
    // The app measures, sends the stepper a small correction ("m <deg>"), waits for it to
    // finish, measures again, and repeats until it is within LEVEL_TOL_DEG of the target.
    private class TiltSample(val t: Long, val pitch: Float, val mag: Float)

    private val LEVEL_TOL_DEG = 1.0f
    // Finish 0 to +0.5° above the target; at a 90° target the phone cannot go above 90°, so 0 to -0.5° is accepted instead
    private fun levelAtTop() = targetPitch >= 89.5f
    private fun levelLow() = if (levelAtTop()) -LEVEL_TOL_DEG else 0f
    private fun levelHigh() = if (levelAtTop()) 0f else LEVEL_TOL_DEG
    private fun levelMid() = (levelLow() + levelHigh()) / 2f
    private var levelOn = false
    private var targetPitch = 0f
    private var tiltGain = 1f          // phone degrees per stepper degree (sign included), learned
    private var gainLearned = false
    private var levelWaitUntil = 0L
    private var pendingActive = false
    private var pendingCmd = 0f
    private var pendingBefore = 0f
    private var boost = 1f             // grows when small corrections do nothing (gear backlash)
    private var attempts = 0
    private var gaveUp = false
    private var noEffect = 0           // corrections in a row that did not tilt the phone at all
    private var needSync = false       // when Auto-level starts: set the board's position counter from the phone's real tilt
    private val tiltSamples = ArrayDeque<TiltSample>()
    private val sensorManager by lazy { getSystemService(Context.SENSOR_SERVICE) as SensorManager }
    private val levelHandler = Handler(Looper.getMainLooper())
    @Volatile private var motionBusy = false
    @Volatile private var lastRxAt = 0L
    @Volatile private var busyQuietMs = 1200L   // how long the board must be silent before auto-level may act

    // ---- Phone gyro: the robot's turning angle, streamed to the board as "H<deg>" lines.
    // The gyro measures rotation about the phone's own axes; the robot turns about the
    // vertical, which is the direction of gravity (the "up" vector), so rotation is projected on it.
    // Clockwise (a right turn) is positive. Drift is removed by learning the gyro's offset
    // whenever the phone is still.
    private var upX = 0f
    private var upY = 0f
    private var upZ = 0f
    private var upInit = false
    private var yawCW = 0.0
    private var biasDps = 0.0
    private var biasN = 0
    private var stillSamples = 0
    private var gyroLastNs = 0L
    private var motionRunning = false
    private var streamCount = 0

    private val gyroListener = object : SensorEventListener {
        override fun onSensorChanged(e: SensorEvent) {
            if (!upInit) return
            val ns = e.timestamp
            if (gyroLastNs == 0L) { gyroLastNs = ns; return }
            val dt = (ns - gyroLastNs) * 1e-9
            gyroLastNs = ns
            if (dt <= 0.0 || dt > 0.1) return
            val n = sqrt(upX * upX + upY * upY + upZ * upZ)
            if (n < 1f) return
            val rateUp = Math.toDegrees(
                ((e.values[0] * upX + e.values[1] * upY + e.values[2] * upZ) / n).toDouble()
            )
            // Standing still: learn the offset (a running average first, then a slow one)
            if (abs(rateUp) < 2.0) stillSamples++ else stillSamples = 0
            if (stillSamples > 50) {
                val alpha = maxOf(1.0 / (biasN + 1), 0.002)
                biasDps += alpha * (rateUp - biasDps)
                if (biasN < 100000) biasN++
            }
            yawCW += -(rateUp - biasDps) * dt
        }

        override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) {}
    }

    // Every 10 ms: send the current turning angle to the board
    private val streamTick = object : Runnable {
        override fun run() {
            if (!motionRunning) return
            val io = ioManager
            if (io != null && port != null && biasN >= 20) {
                try { io.writeAsync(String.format(Locale.US, "H%.2f\n", yawCW).toByteArray()) }
                catch (_: Exception) {}
            }
            if (!levelOn && ++streamCount % 10 == 0) {   // every 0.2 s: the phone's tilt (up is +) and the turn angle
                val nowT = SystemClock.elapsedRealtime()
                val recent = tiltSamples.filter { nowT - it.t <= 300 }
                val tilt = if (recent.size >= 3) String.format(Locale.US, "Phone angle %+.1f°", recent.map { it.pitch }.average()) else "Phone angle …"
                tiltText.text = t(if (biasN >= 20) String.format(Locale.US, "%s   yaw %+.1f°", tilt, yawCW)
                                else "$tilt   (gyro: keep the phone still…)")
            }
            levelHandler.postDelayed(this, 10)
        }
    }

    // Both phone sensors run while connected (and the app is in front)
    private fun startMotion() {
        if (motionRunning) return
        val acc = sensorManager.getDefaultSensor(Sensor.TYPE_ACCELEROMETER)
        val gyro = sensorManager.getDefaultSensor(Sensor.TYPE_GYROSCOPE)
        if (acc == null || gyro == null) {
            setStatus("This phone has no gyroscope or accelerometer: turns will use the wheels only")
            return
        }
        upInit = false
        gyroLastNs = 0L
        stillSamples = 0
        tiltSamples.clear()
        sensorManager.registerListener(tiltListener, acc, SensorManager.SENSOR_DELAY_GAME)
        sensorManager.registerListener(gyroListener, gyro, 5000)   // 200 Hz
        magSamples.clear()
        sensorManager.getDefaultSensor(Sensor.TYPE_MAGNETIC_FIELD)?.let { sensorManager.registerListener(magListener, it, SensorManager.SENSOR_DELAY_GAME) }
        motionRunning = true
        levelHandler.post(streamTick)
    }

    private fun stopMotion() {
        motionRunning = false
        levelHandler.removeCallbacks(streamTick)
        try { sensorManager.unregisterListener(tiltListener) } catch (_: Exception) {}
        try { sensorManager.unregisterListener(gyroListener) } catch (_: Exception) {}
        try { sensorManager.unregisterListener(magListener) } catch (_: Exception) {}
    }

    private val tiltListener = object : SensorEventListener {
        override fun onSensorChanged(e: SensorEvent) {
            val gx = e.values[0]; val gy = e.values[1]; val gz = e.values[2]
            val mag = sqrt(gx * gx + gy * gy + gz * gz)
            val pitch = Math.toDegrees(atan2(gz.toDouble(), gy.toDouble())).toFloat()
            if (!upInit) { upX = gx; upY = gy; upZ = gz; upInit = true }
            else { upX += 0.1f * (gx - upX); upY += 0.1f * (gy - upY); upZ += 0.1f * (gz - upZ) }
            tiltSamples.addLast(TiltSample(SystemClock.elapsedRealtime(), pitch, mag))
            while (tiltSamples.size > 60) tiltSamples.removeFirst()
        }

        override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) {}
    }

    private val levelTick = object : Runnable {
        override fun run() {
            if (!levelOn) return
            try { levelStep() } catch (e: Exception) { setStatus("Auto-level error: ${e.message}") }
            levelHandler.postDelayed(this, 100)
        }
    }

    private var trackedAngle = 0f   // the phone's angle as the app tracks it (0 = straight, up is +)
    private var levelAutoStarted = false   // true when Auto-level was started by connecting (not by tapping)

    private fun setAutoLevel(on: Boolean) {
        levelAutoStarted = false   // a manual toggle (or a plain switch-off) cancels the "stop when level" behaviour
        if (on) {
            if (port == null) {
                Toast.makeText(this, t("Not connected"), Toast.LENGTH_SHORT).show()
                return
            }
            if (!motionRunning) startMotion()
            if (!motionRunning) return
            levelOn = true
            attempts = 0; gaveUp = false; pendingActive = false; levelWaitUntil = 0L
            boost = 1f; noEffect = 0; needSync = true
            if (log.isNotEmpty() && log.last() != '\n') log.append('\n')
            appendLog("[${t("auto-level on")}]\n")
            resumeLevel()
        } else {
            levelOn = false
            pauseLevel()
            tiltText.text = t("Tilt: off")
        }
        levelButton.text = t(if (levelOn) "Auto-level: on" else "Auto-level: off")
    }

    // ---- Stepper calibration, the first part of the "c" command. The phone's gravity sensor measures how many
    // degrees the phone really tilts per stepper degree (the gain). Then the usual wheel calibration runs.
    private var stepCalRunning = false
    private var stepCalSkip = false
    private var stepCalWheels = true   // false for "cs": stepper only

    private fun finishStepperCal() {
        if (stepCalWheels) {
            stepCalRunning = false
            calibrateCompass { runWheelCalibration() }   // the compass is calibrated between the stepper and the wheels
        } else stepCalRunning = false
    }

    private fun recentPitch(): Float? {
        val now = SystemClock.elapsedRealtime()
        val s = tiltSamples.filter { now - it.t <= 400 }
        if (s.size < 4) return null
        if (abs(s.map { it.mag }.average().toFloat() - 9.81f) > 1.0f) return null   // being carried or shaken
        return s.map { it.pitch }.average().toFloat()
    }

    private fun calLog(msg: String) {
        if (log.isNotEmpty() && log.last() != '\n') log.append('\n')
        appendLog("[${t(msg)}]\n")
        setStatus(msg)
    }

    private fun runWheelCalibration() {
        stepCalRunning = false
        stepCalSkip = true
        try { sendCommand("c") } finally { stepCalSkip = false }
    }

    // Look straight (0°) with Auto-level, which switches itself off once the phone is level (at most 20 s), then call then()
    private fun levelStraight(then: () -> Unit) {
        targetPitch = 0f
        setAutoLevel(true)
        if (!levelOn) { then(); return }
        levelAutoStarted = true
        val t0 = SystemClock.elapsedRealtime()
        levelHandler.postDelayed(object : Runnable {
            override fun run() {
                if (!levelOn || SystemClock.elapsedRealtime() - t0 > 20000) {
                    if (levelOn) setAutoLevel(false)
                    trackedAngle = 0f
                    then()
                } else levelHandler.postDelayed(this, 200)
            }
        }, 300)
    }

    private fun startStepperCalibration(withWheels: Boolean = true) {
        if (stepCalRunning) return
        stepCalWheels = withWheels
        if (port == null || !motionRunning) {
            if (withWheels) runWheelCalibration() else setStatus("Not connected")
            return
        }
        stepCalRunning = true
        if (levelOn) setAutoLevel(false)
        calLog("Stepper calibration: keep the phone still")
        val rpm = speedSeek.progress + 1
        fun waitMs(deg: Float) = 900L + (abs(deg) / (6f * rpm) * 1000f).toLong()
        fun fail(why: String) {
            calLog("Stepper calibration failed: $why." + if (stepCalWheels) " Going on with the wheels." else "")
            finishStepperCal()
        }
        val h = levelHandler
        fun measure() { h.postDelayed({
            val p0 = recentPitch()
            if (p0 == null) { fail("the phone sensor is not steady"); return@postDelayed }
            sendCommand("m 30", quiet = true)
            h.postDelayed({
                val p1 = recentPitch()
                if (p1 == null) { fail("the phone sensor is not steady"); return@postDelayed }
                sendCommand("m -60", quiet = true)
                h.postDelayed({
                    val p2 = recentPitch()
                    sendCommand("m 30", quiet = true)   // back to where it started
                    if (p2 == null) { fail("the phone sensor is not steady"); return@postDelayed }
                    h.postDelayed({
                        val k1 = (p1 - p0) / 30f
                        val k2 = (p2 - p1) / -60f
                        val k = if (abs(p2 - p1) > 3f) k2 else k1   // the longer move is the more accurate one
                        if (abs(k) !in 0.1f..10f || (abs(p1 - p0) < 1f && abs(p2 - p1) < 1f)) {
                            fail("the phone did not tilt. Check the stepper's wiring and power")
                            return@postDelayed
                        }
                        tiltGain = k
                        gainLearned = true
                        getSharedPreferences("prefs", MODE_PRIVATE).edit().putFloat("tiltGain", tiltGain).apply()
                        sendLimit()
                        calLog(String.format(Locale.US, "Stepper calibrated: the phone tilts %.2f° per stepper degree (90° of tilt = %.1f° of stepper)", k, 90f / abs(k)))
                        // Test at 90° too: turn the stepper as far as 90° of phone tilt needs, read the real angle, then go back
                        val d = (90f / k).coerceIn(-110f, 110f)
                        calLog(String.format(Locale.US, "Testing 90°: stepper %+.1f°", d))
                        sendCommand(String.format(Locale.US, "m %.1f", d), quiet = true)
                        h.postDelayed({
                            val p3 = recentPitch()
                            sendCommand(String.format(Locale.US, "m %.1f", -d), quiet = true)   // back to straight
                            if (p3 == null) {
                                calLog("90° test: the phone sensor was not steady")
                            } else {
                                val reached = p3 - p0
                                val k90 = reached / d
                                if (abs(reached) > 5f && abs(k90) in 0.1f..10f) {
                                    tiltGain = k90      // the gain over the whole range, backlash included
                                    getSharedPreferences("prefs", MODE_PRIVATE).edit().putFloat("tiltGain", tiltGain).apply()
                                    sendLimit()
                                    calLog(String.format(Locale.US, "90° test: the phone reached %+.1f° (aimed at +90°). Gain over the full range: %.2f", reached, k90))
                                } else {
                                    calLog(String.format(Locale.US, "90° test: the phone only moved %+.1f°. Check the stepper", reached))
                                }
                            }
                            // after the 90° test: level back to 0° with the sensor (counting steps alone does not return exactly)
                            h.postDelayed({
                                calLog("Back to straight")
                                levelStraight { finishStepperCal() }
                            }, waitMs(abs(d)) + 300)
                        }, waitMs(abs(d)))
                    }, waitMs(30f) + 300)
                }, waitMs(60f))
            }, waitMs(30f))
        }, 600) }

        // First look straight (0°) with Auto-level, which switches itself off once the phone is level
        targetPitch = 0f
        calLog("Stepper calibration: looking straight first")
        setAutoLevel(true)
        if (!levelOn) { measure(); return }
        levelAutoStarted = true
        val t0 = SystemClock.elapsedRealtime()
        h.postDelayed(object : Runnable {
            override fun run() {
                if (!levelOn || SystemClock.elapsedRealtime() - t0 > 20000) {
                    if (levelOn) setAutoLevel(false)
                    measure()
                } else h.postDelayed(this, 200)
            }
        }, 300)
    }

    // ---- Compass: the phone's magnetometer gives magnetic north. "n" turns the robot to face it.
    // The phone tilts about its own X axis, so X stays horizontal at any tilt: its compass direction is
    // measured (tilt-compensated with gravity) and the robot's front is 90° from it (compassOffset).
    private class MagSample(val t: Long, val x: Float, val y: Float, val z: Float)
    private val magSamples = ArrayDeque<MagSample>()
    private var magBX = 0f              // the robot's own magnetic offset (motors, battery), found by "nc"; valid with the phone looking straight
    private var magBZ = 0f
    private var wallHeading = Float.NaN   // the compass heading of the wall direction found by q/c (NaN = none saved): yaw 0 means this direction
    private var compassSign = 1f      // +1: the heading grows when the robot turns right; -1: it grows the other way (found by nc)
    private var compassOffset = -90f    // robot front = phone X heading + this (-90: the phone's right side is the robot's right)
    @Volatile private var turnEndedAt = 0L
    private var compassBusy = false
    private var magCollect = false
    private var magMin = FloatArray(2)
    private var magMax = FloatArray(2)

    private val magListener = object : SensorEventListener {
        override fun onSensorChanged(e: SensorEvent) {
            magSamples.addLast(MagSample(SystemClock.elapsedRealtime(), e.values[0], e.values[1], e.values[2]))
            while (magSamples.size > 100) magSamples.removeFirst()
            if (magCollect) {
                magMin[0] = min(magMin[0], e.values[0]); magMax[0] = maxOf(magMax[0], e.values[0])
                magMin[1] = min(magMin[1], e.values[2]); magMax[1] = maxOf(magMax[1], e.values[2])
            }
        }

        override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) {}
    }

    private fun loadCompassPrefs() {
        val p = getSharedPreferences("prefs", MODE_PRIVATE)
        magBX = p.getFloat("magBX", 0f)
        magBZ = p.getFloat("magBZ", 0f)
        compassOffset = p.getFloat("compassOffset", -90f)
        compassSign = p.getFloat("compassSign", 1f)
        wallHeading = p.getFloat("wallHeading", Float.NaN)
    }

    // The turn angle (yaw) that goes with a compass heading: 0 = the saved wall direction, or magnetic north when none is saved
    private fun yawFromHeading(h: Float): Double = norm180(h - (if (wallHeading.isNaN()) 0f else wallHeading)).toDouble()

    // Called after the board has squared up to the wall (q, or the start of c): the compass heading of the robot now is the wall direction.
    // It is only remembered, the robot is not turned back to it later.
    private fun saveWallHeading() {
        val pitch = recentPitch()
        if (pitch == null || abs(pitch) > 3f) { calLog("Wall direction not saved: the phone is not looking straight. Look straight and run q again"); return }
        val r = compassReading()
        if (r == null) { calLog("Wall direction not saved: no steady compass reading"); return }
        wallHeading = r[0]
        getSharedPreferences("prefs", MODE_PRIVATE).edit().putFloat("wallHeading", wallHeading).apply()
        calLog(String.format(Locale.US, "Wall direction saved: compass heading %.1f°. From now on 0° means this direction, also after reconnecting (the robot is not turned back to it)", wallHeading) + fieldNote(r[1]))
    }

    private fun norm180(a: Float): Float {
        var x = ((a % 360f) + 360f) % 360f
        if (x > 180f) x -= 360f
        return x
    }

    // The robot's magnetic heading (0 = north, clockwise +) and the field strength in µT, from the last second of readings
    private fun compassReading(): FloatArray? {
        val now = SystemClock.elapsedRealtime()
        val s = magSamples.filter { now - it.t <= 1000 }
        if (s.size < 10 || !upInit) return null
        val mx = s.map { it.x }.average().toFloat() - magBX
        val my = s.map { it.y }.average().toFloat()
        val mz = s.map { it.z }.average().toFloat() - magBZ
        val r = FloatArray(9)
        if (!SensorManager.getRotationMatrix(r, null, floatArrayOf(upX, upY, upZ), floatArrayOf(mx, my, mz))) return null
        var h = compassSign * (Math.toDegrees(atan2(r[0].toDouble(), r[3].toDouble())).toFloat() + compassOffset)
        h = ((h % 360f) + 360f) % 360f
        return floatArrayOf(h, sqrt(mx * mx + my * my + mz * mz))
    }

    private fun fieldNote(b: Float) = if (b < 20f || b > 80f) "  (field ${"%.0f".format(Locale.US, b)} µT is not normal: the compass is disturbed)" else ""

    // Sends a turn and waits for the board's "Final: turned..." (or a stop message), then 1.5 s for the robot and the compass to settle
    private fun turnAndWait(cmd: String, then: () -> Unit) {
        turnEndedAt = 0L
        sendCommand(cmd, quiet = true)
        val t0 = SystemClock.elapsedRealtime()
        levelHandler.postDelayed(object : Runnable {
            override fun run() {
                if (turnEndedAt > 0L || SystemClock.elapsedRealtime() - t0 > 25000) {
                    magSamples.clear()
                    levelHandler.postDelayed({ then() }, 1500)
                } else levelHandler.postDelayed(this, 200)
            }
        }, 300)
    }

    private fun compassReady(): Boolean {
        if (port == null || !motionRunning) { setStatus("Not connected"); return false }
        if (sensorManager.getDefaultSensor(Sensor.TYPE_MAGNETIC_FIELD) == null) { setStatus("This phone has no compass sensor"); return false }
        if (compassBusy || stepCalRunning) return false
        return true
    }

    // 0° should always mean magnetic north, also after a restart: the gyro angle is set to the compass heading
    // (only while the robot is standing still, so a turn in progress is never disturbed)
    private fun seedYawFromCompass() {
        if (compassBusy || levelOn) return
        val r = compassReading() ?: return
        yawCW = yawFromHeading(r[0])
        calLog(String.format(Locale.US, "Heading set from the compass: %.1f° (0 = %s)", r[0], if (wallHeading.isNaN()) "magnetic north" else "the saved wall direction") + fieldNote(r[1]))
    }

    // After connecting: wait until Auto-level has finished and the robot is still, then take 0° from the compass
    private fun seedYawWhenReady() {
        val t0 = SystemClock.elapsedRealtime()
        levelHandler.postDelayed(object : Runnable {
            override fun run() {
                val now = SystemClock.elapsedRealtime()
                if (port == null || now - t0 > 40000) return
                if (levelOn || compassBusy || !motionRunning || compassReading() == null) { levelHandler.postDelayed(this, 500); return }
                seedYawFromCompass()
            }
        }, 6000)
    }

    private fun showHeading() {
        val r = compassReading()
        if (r == null) calLog("Compass: no reading yet. Keep the robot still for a second")
        else calLog(String.format(Locale.US, "Compass: heading %.1f° (0 = magnetic north, clockwise +), field %.0f µT", r[0], r[1]) + fieldNote(r[1]))
    }

    private var faceTarget = 0f   // the compass heading "n" turns to (0 = north)

    private fun faceNorth(target: Float = 0f) {
        if (!compassReady()) return
        compassBusy = true
        faceTarget = target
        calLog(if (target == 0f) "Face north: looking straight first" else "Face heading ${target.toInt()}°: looking straight first")
        levelStraight { levelHandler.postDelayed({ northPass(1) }, 1500) }
    }

    private fun northPass(pass: Int) {
        val r = compassReading()
        if (r == null) { calLog("Compass: no steady reading. Keep the robot still and try again"); compassBusy = false; return }
        val d = norm180(faceTarget - r[0])
        if (abs(d) < 3f) {
            yawCW = yawFromHeading(r[0])   // the turn angle now follows the compass: 0 is the saved wall direction (or north)
            calLog(String.format(Locale.US, "Facing heading %.1f° (0 = magnetic north)", r[0]) + fieldNote(r[1]))
            compassBusy = false
            return
        }
        if (pass > 3) {
            calLog(String.format(Locale.US, "Stopped: still %.1f° off after 3 turns. The compass may be disturbed (motors, magnets). Try nc", d))
            compassBusy = false
            return
        }
        calLog(String.format(Locale.US, "Heading %.0f°: turning %s %.0f°", r[0], if (d > 0) "right" else "left", abs(d)) + fieldNote(r[1]))
        turnAndWait(String.format(Locale.US, "%s %.1f", if (d > 0) "r" else "l", abs(d))) { northPass(pass + 1) }
    }

    // The robot turns once around (four quarter turns) and the field's centre is its own magnetic offset.
    // The first quarter turn also shows which way the heading counts when the board turns "right".
    private fun calibrateCompass(then: () -> Unit = {}) {
        if (!compassReady()) { then(); return }
        compassBusy = true
        fun done() { compassBusy = false; then() }
        calLog("Compass calibration: looking straight, then one full turn on the spot")
        levelStraight {
            levelHandler.postDelayed({
                magMin = floatArrayOf(1e9f, 1e9f)
                magMax = floatArrayOf(-1e9f, -1e9f)
                magCollect = true
                compassSign = 1f
                val h0 = compassReading()?.get(0)
                fun finish() {
                    magCollect = false
                    val rx = magMax[0] - magMin[0]
                    val rz = magMax[1] - magMin[1]
                    if (rx < 10f || rz < 10f) {
                        calLog(String.format(Locale.US, "Compass calibration failed: the readings hardly changed (%.0f and %.0f µT). Did the robot turn?", rx, rz))
                    } else {
                        magBX = (magMax[0] + magMin[0]) / 2f
                        magBZ = (magMax[1] + magMin[1]) / 2f
                        getSharedPreferences("prefs", MODE_PRIVATE).edit().putFloat("magBX", magBX).putFloat("magBZ", magBZ).remove("wallHeading").apply()
                        wallHeading = Float.NaN   // the compass changed: the saved wall heading no longer fits (q or c saves it again)
                        val ratio = rx / rz
                        calLog(String.format(Locale.US, "Compass calibrated: offsets %.1f and %.1f µT, ranges %.0f and %.0f µT", magBX, magBZ, rx, rz) +
                            if (ratio < 0.7f || ratio > 1.43f) ". The ranges differ a lot: metal near the phone bends the field, so the heading may be off by several degrees" else "")
                    }
                    done()
                }
                if (h0 == null) {
                    magCollect = false
                    calLog("Compass calibration: no steady reading. Keep the robot still and try again")
                    done()
                    return@postDelayed
                }
                turnAndWait("r 90") {
                    val h1 = compassReading()?.get(0)
                    if (h1 == null) {
                        magCollect = false
                        calLog("Compass calibration: no steady reading after the first turn")
                        done()
                        return@turnAndWait
                    }
                    val dh = norm180(h1 - h0)
                    if (abs(dh) < 30f) {
                        magCollect = false
                        calLog(String.format(Locale.US, "Compass calibration failed: after a 90° right turn the heading changed only %.0f°. Is the phone's compass working, or is a magnet next to it?", dh))
                        done()
                        return@turnAndWait
                    }
                    compassSign = if (dh > 0f) 1f else -1f
                    getSharedPreferences("prefs", MODE_PRIVATE).edit().putFloat("compassSign", compassSign).apply()
                    calLog(String.format(Locale.US, "A right turn of 90° changed the heading by %+.0f°: %s", dh,
                        if (compassSign > 0f) "the heading counts the same way as the robot turns" else "the heading counts the opposite way, so the app reverses it"))
                    turnAndWait("r 90") { turnAndWait("r 90") { turnAndWait("r 90") { finish() } } }
                }
            }, 1500)
        }
    }

    private fun pauseLevel() {
        levelHandler.removeCallbacks(levelTick)
    }

    private fun resumeLevel() {
        if (!levelOn) return
        tiltSamples.clear()
        levelHandler.removeCallbacks(levelTick)
        levelHandler.post(levelTick)
    }

    // The stepper may turn 90 / gain degrees from straight, so that the PHONE can reach 90 degrees
    // (with a gain of 0.92 the phone only reaches 83 degrees when the stepper is at 90).
    private fun sendLimit() {
        if (!gainLearned || port == null) return
        val lim = (90f / abs(tiltGain)).coerceIn(80f, 110f)
        sendCommand(String.format(Locale.US, "m l %.1f", lim), quiet = true)
    }

    private fun levelStep() {
        val now = SystemClock.elapsedRealtime()
        while (tiltSamples.isNotEmpty() && now - tiltSamples.first().t > 400) tiltSamples.removeFirst()
        if (tiltSamples.size < 8) { tiltText.text = t("Tilt: waiting for sensor…"); return }

        val mean = tiltSamples.map { it.pitch }.average().toFloat()
        val sd = sqrt(tiltSamples.map { (it.pitch - mean) * (it.pitch - mean) }.average()).toFloat()
        val magOff = abs(tiltSamples.map { it.mag }.average().toFloat() - 9.81f)
        val steady = sd < 0.25f && magOff < 0.5f   // not being shaken or accelerated
        val err = targetPitch - mean
        // Started by connecting: finish slightly above the target (0 to +0.5° up). Otherwise: within ±0.5°.
        val inTol = (mean - targetPitch) in levelLow()..levelHigh()
        tiltText.text = t(String.format(
            Locale.US, "Tilt %+.2f°  target %+.1f°%s", mean, targetPitch,
            when {
                !steady -> "  (moving)"
                inTol -> "  ✓"
                else -> ""
            }
        ))
        if (port == null || now < levelWaitUntil || !steady) return
        if (motionBusy) {
            if (now - lastRxAt > busyQuietMs) motionBusy = false else return
        }
        // Learn from the previous correction: how far did the phone really tilt?
        if (pendingActive) {
            pendingActive = false
            val change = mean - pendingBefore
            if (abs(pendingCmd) >= 3f) {
                if (abs(change) < 0.3f) noEffect++ else noEffect = 0
                val k = change / pendingCmd
                if (abs(k) in 0.1f..10f) {
                    tiltGain = if (gainLearned) 0.5f * tiltGain + 0.5f * k else k
                    gainLearned = true
                    getSharedPreferences("prefs", MODE_PRIVATE).edit().putFloat("tiltGain", tiltGain).apply()
                    sendLimit()
                }
                boost = 1f
            } else {
                val expected = tiltGain * pendingCmd
                boost = if (abs(change) < 0.3f * abs(expected)) min(boost * 2f, 8f) else 1f
            }
        }

        // Once per Auto-level start: the board only counts steps, so its idea of where the stepper is
        // can be wrong (phone moved by hand, released coils). The phone's real tilt tells the truth:
        // tell the board where it is (no movement), so its 90-degree limit means 90 degrees from level.
        if (needSync && gainLearned) {
            needSync = false
            val theta = (mean / tiltGain).coerceIn(-90f, 90f)
            sendCommand(String.format(Locale.US, "m s %.1f", theta), quiet = true)
            levelWaitUntil = now + 500
            return
        }

        if (noEffect >= 3) {
            noEffect = 0
            setAutoLevel(false)
            val msg = "Auto-level stopped: the phone did not tilt after 3 corrections. Check the stepper's wiring and power, then try the 'Step +90°' button."
            if (log.isNotEmpty() && log.last() != '\n') log.append('\n')
            appendLog("[${t(msg)}]\n")
            setStatus(msg)
            return
        }

        // When started by connecting, aim for the middle of the allowed band, a quarter degree above the target
        val error = targetPitch - mean + levelMid()
        if (inTol) {
            attempts = 0; gaveUp = false
            if (levelAutoStarted) {
                trackedAngle = targetPitch
                setAutoLevel(false)
                setStatus(String.format(Locale.US, "Auto-level done: %+.2f° from the target", mean - targetPitch))
            }
            return
        }
        if (gaveUp && abs(error) < 1.5f) return
        gaveUp = false
        if (attempts >= 12) {
            gaveUp = true
            attempts = 0
            setStatus(String.format(Locale.US, "Auto-level: still %+.2f° off after 12 tries", error))
            return
        }

        val limit = if (gainLearned) 30f else 10f
        var cmd = (error / tiltGain * boost).coerceIn(-limit, limit)
        if (abs(cmd) < 0.09f) cmd = if (cmd < 0) -0.09f else 0.09f   // at least one motor step
        attempts++
        pendingActive = true
        pendingCmd = cmd
        pendingBefore = mean
        sendCommand(String.format(Locale.US, "m %.2f", cmd), quiet = true)
        val rpm = speedSeek.progress + 1
        levelWaitUntil = now + 700 + (abs(cmd) / (6f * rpm) * 1000f).toLong() + 500
        tiltSamples.clear()
    }

    // ---------------------------------------------------------------- voice

    // Tap to switch always-on voice on, tap again to switch it off.
    private fun startVoice() {
        if (voiceWanted) {
            voiceWanted = false
            stopListening()
            updateVoiceButton()
            setStatus("Voice off")
            return
        }
        if (port == null) {
            Toast.makeText(this, t("Not connected"), Toast.LENGTH_SHORT).show()
            return
        }
        if (downloading) {
            Toast.makeText(this, t("Voice model is still downloading"), Toast.LENGTH_SHORT).show()
            return
        }
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO)
            != PackageManager.PERMISSION_GRANTED
        ) {
            micPermission.launch(Manifest.permission.RECORD_AUDIO)
            return
        }
        when {
            voskModel != null -> beginListening()
            isModelInstalled() -> loadModelThenListen()
            else -> AlertDialog.Builder(this)
                .setTitle("Offline voice model")
                .setMessage(
                    "Voice commands run on this phone without any Google service. " +
                        "The speech model (about 40 MB) has to be downloaded once. Download it now?"
                )
                .setPositiveButton("Download") { _, _ -> downloadModel() }
                .setNegativeButton("Cancel", null)
                .show()
        }
    }

    private fun isModelInstalled(): Boolean =
        File(filesDir, "$modelDir/am/final.mdl").exists()

    // Downloads the model zip and unpacks it into the app's private storage.
    private fun downloadModel() {
        downloading = true
        setStatus("Downloading voice model…")
        val dirName = modelDir
        val urlText = modelUrl
        Thread {
            val temp = File(filesDir, "$dirName.tmp")
            try {
                temp.deleteRecursively()
                temp.mkdirs()
                val tempRoot = temp.canonicalPath + File.separator

                val connection = URL(urlText).openConnection() as HttpURLConnection
                connection.connectTimeout = 15000
                connection.readTimeout = 30000

                var written = 0L
                var lastShown = 0L
                val buffer = ByteArray(64 * 1024)

                ZipInputStream(BufferedInputStream(connection.inputStream)).use { zip ->
                    var entry = zip.nextEntry
                    while (entry != null) {
                        // Drop the zip's top-level folder name
                        val relative = entry.name.substringAfter('/', "")
                        if (relative.isNotEmpty()) {
                            val target = File(temp, relative)
                            if (!target.canonicalPath.startsWith(tempRoot)) {
                                throw IOException("Unsafe path in model zip")
                            }
                            if (entry.isDirectory) {
                                target.mkdirs()
                            } else {
                                target.parentFile?.mkdirs()
                                FileOutputStream(target).use { out ->
                                    while (true) {
                                        val n = zip.read(buffer)
                                        if (n < 0) break
                                        out.write(buffer, 0, n)
                                        written += n
                                    }
                                }
                                if (written - lastShown > 2_000_000) {
                                    lastShown = written
                                    val mb = written / 1_000_000
                                    runOnUiThread { setStatus("Downloading voice model… $mb MB") }
                                }
                            }
                        }
                        zip.closeEntry()
                        entry = zip.nextEntry
                    }
                }

                val finalDir = File(filesDir, dirName)
                finalDir.deleteRecursively()
                if (!temp.renameTo(finalDir)) throw IOException("Could not store the model")
                if (!isModelInstalled()) throw IOException("Model files look incomplete")

                runOnUiThread {
                    downloading = false
                    loadModelThenListen()
                }
            } catch (e: Exception) {
                temp.deleteRecursively()
                runOnUiThread {
                    downloading = false
                    setStatus("Model download failed: ${e.message}")
                }
            }
        }.start()
    }

    private fun loadModelThenListen() {
        setStatus("Loading voice model…")
        val dirName = modelDir
        Thread {
            try {
                val model = Model(File(filesDir, dirName).absolutePath)
                runOnUiThread {
                    voskModel = model
                    beginListening()
                }
            } catch (e: Exception) {
                // Remove a broken copy so the next tap offers the download again
                File(filesDir, dirName).deleteRecursively()
                runOnUiThread { setStatus("Voice model failed to load: ${e.message}") }
            }
        }.start()
    }

    private fun beginListening() {
        val model = voskModel ?: return
        if (listening) return
        try {
            // English is limited to the command words. Chinese runs free-form (the
            // command words are matched afterwards) because the grammar must use the
            // model's exact word segmentation.
            val recognizer = if (isZh) Recognizer(model, 16000.0f)
                             else Recognizer(model, 16000.0f, VOICE_GRAMMAR)
            val service = SpeechService(recognizer, 16000.0f)
            service.startListening(voiceListener)  // no timeout: keeps listening
            activeRecognizer = recognizer
            speechService = service
            voiceWanted = true
            setListening(true)
            showListeningStatus()
        } catch (e: Exception) {
            voiceWanted = false
            updateVoiceButton()
            setStatus("Voice start failed: ${e.message}")
        }
    }

    private fun showListeningStatus() {
        setStatus("Voice on: say \"$catchphrase\" and a command")
    }

    private fun stopListening() {
        val service = speechService ?: return
        speechService = null
        try { service.stop() } catch (_: Exception) {}
        try { service.shutdown() } catch (_: Exception) {}
        try { activeRecognizer?.close() } catch (_: Exception) {}
        activeRecognizer = null
        setListening(false)
        if (port != null) setStatus("Connected")
    }

    private fun setListening(value: Boolean) {
        listening = value
        updateVoiceButton()
    }

    private fun updateVoiceButton() {
        voiceButton.text = t(when {
            !voiceWanted -> "Voice"
            listening -> "Voice: on"
            else -> "Voice: paused"
        })
    }

    private val voiceListener = object : RecognitionListener {
        override fun onPartialResult(hypothesis: String?) {
            val text = JSONObject(hypothesis ?: "{}").optString("partial")
            if (text.isNotBlank()) runOnUiThread { setStatus("Hearing: $text") }
        }

        override fun onResult(hypothesis: String?) {
            val text = JSONObject(hypothesis ?: "{}").optString("text").trim()
            if (text.isBlank()) return
            runOnUiThread { handleVoiceResult(text) }
        }

        override fun onFinalResult(hypothesis: String?) {}

        override fun onError(exception: Exception?) {
            runOnUiThread {
                voiceWanted = false
                stopListening()
                updateVoiceButton()
                setStatus("Voice error: ${exception?.message}")
            }
        }

        override fun onTimeout() {}
    }

    // Always-on mode: obey a phrase only if it contains the catchphrase.
    // "Stop" is the exception and always works, because a stray stop is harmless.
    private fun handleVoiceResult(text: String) {
        val addressed: Boolean
        val phrase: String
        if (isZh) {
            // Chinese output has no real spaces between words, so match on the joined text
            val joined = text.replace(" ", "").replace("[unk]", "")
            addressed = CATCHPHRASE_ZH in joined
            phrase = joined.replace(CATCHPHRASE_ZH, "")
        } else {
            val words = text.lowercase().split(" ").filter { it.isNotEmpty() && it != "[unk]" }
            addressed = CATCHPHRASE in words
            phrase = words.filter { it != CATCHPHRASE }.joinToString(" ")
        }
        if (phrase.isBlank()) return

        if (addressed || parseVoice(phrase) == "0") {
            handleSpoken(listOf(phrase))
            if (listening) showListeningStatus()
        } else {
            setStatus("Ignored (say \"$catchphrase\"): $phrase")
        }
    }

    // Pause the microphone while the app is in the background, resume when it comes back.
    override fun onStop() {
        super.onStop()
        pauseLevel()
        stopMotion()
        stopListening()
        if (isFinishing) disconnect()   // the app is being closed: release the USB line now
    }

    override fun onStart() {
        super.onStart()
        if (port != null) startMotion()
        resumeLevel()
        if (voiceWanted && port != null && voskModel != null && !listening) beginListening()
    }

    // The recognizer returns several guesses, best first. Use the first one we understand.
    private fun handleSpoken(candidates: List<String>) {
        if (candidates.isEmpty()) return

        for (heard in candidates) {
            val command = parseVoice(heard) ?: continue
            if (log.isNotEmpty() && log.last() != '\n') log.append('\n')
            appendLog("Heard: \"$heard\"\n")
            sendCommand(command)
            return
        }

        if (log.isNotEmpty() && log.last() != '\n') log.append('\n')
        appendLog("Heard: \"${candidates[0]}\" (no matching command)\n")
    }

    // Turns a spoken phrase into a board command, or null if it isn't recognized.
    // Stop words are checked first so "stop" always wins over anything else in the phrase.
    private fun parseVoice(raw: String): String? {
        if (isZh) return parseChinese(raw)
        var t = raw.lowercase()
            .replace(Regex("-(?!\\d)"), " ")
            .replace(Regex("[^a-z0-9.\\- ]"), " ")
        t = numberWordsToDigits(t)

        val words = t.split(" ").filter { it.isNotEmpty() }.toSet()
        fun has(vararg w: String) = w.any { it in words }

        val num = Regex("-?\\d+(\\.\\d+)?").find(t)?.value
        val backwards = has("back", "backward", "backwards", "reverse", "counterclockwise", "minus", "negative")

        // Help
        if (has("help") || t.contains("command list") || t.contains("commands")) return "h"

        // Obstacle stop distance: "obstacle distance twenty" (0 = off)
        if (has("obstacle") && num != null) return "o ${num.toFloat().toInt().coerceIn(0, 200)}"

        // Ultrasonic reading: "distance"
        if (t.contains("distance")) return "u"

        // Phone tilt (the stepper), measured from the straight-ahead default:
        // "phone look straight"
        if (has("look") && has("straight", "center", "home")) return "m h"

        // Stepper: "stepper turn 90 degrees", "rotate 45 degrees back", "stepper speed 8"
        if (has("stepper", "rotate")) {
            if (has("stop", "release")) return "m x"
            if (has("speed", "rpm") && num != null) {
                return "m v ${num.toFloat().toInt().coerceIn(1, 15)}"
            }
            if (num != null) {
                val deg = abs(num.toFloat()).coerceAtMost(3600f)
                val signed = if (backwards || num.startsWith("-")) -deg else deg
                return String.format(Locale.US, "m %.1f", signed)
            }
            if (has("half")) return "m 180"
            return if (backwards) "m -360" else "m 360"
        }

        // Robot
        if (has("stop", "brake", "halt", "freeze")) return "0"
        if (has("speed") && num != null) return "v ${num.toFloat().toInt().coerceIn(5, 60)}"
        if (has("align")) return "a"
        if (has("left", "right")) {
            val deg = num?.let { abs(it.toFloat()).coerceIn(1f, 360f) } ?: 90f
            return String.format(Locale.US, "%s %.0f", if (has("left")) "l" else "r", deg)
        }

        // "go forward 50 centimeters", "back 1 meter", "forward 40" (cm), "go forward" (30 cm)
        val isForward = has("forward", "forwards", "ahead", "go", "drive", "move")
        if (isForward && !backwards) {   // the robot only goes forward
            val inMeters = has("meter", "meters", "metre", "metres")
            val cm = if (num != null) abs(num.toFloat()) * (if (inMeters) 100f else 1f) else DEFAULT_CM
            return String.format(Locale.US, "%s %.1f", "f", cm.coerceAtMost(500f))
        }
        return null
    }

    // Chinese phrase to board command. Works on the joined text, e.g. "前进五十厘米".
    private fun parseChinese(raw: String): String? {
        val t = raw.replace(" ", "")
        fun has(vararg w: String) = w.any { t.contains(it) }

        val num = zhNumber(t)
        val backwards = has("后退", "向后", "往后", "倒退", "后转", "反转", "逆时针", "负")

        if (has("帮助", "命令")) return "h"

        // 障碍距离二十 (0 = 关闭)
        if (has("障碍") && num != null) return "o ${num.coerceIn(0, 200)}"

        // Ultrasonic reading: "距离"
        if (has("距离")) return "u"

        // 手机看正前方
        if (has("手机", "看") && has("正前", "正", "平视", "回正", "复位")) return "m h"

        // Stepper: "步进转九十度", "旋转四十五度后退", "步进速度八"
        if (has("步进", "旋转")) {
            if (has("停", "释放")) return "m x"
            if (has("速度", "转速") && num != null) return "m v ${num.coerceIn(1, 15)}"
            if (num != null) {
                val deg = abs(num).coerceAtMost(3600).toFloat()
                return String.format(Locale.US, "m %.1f", if (backwards) -deg else deg)
            }
            if (has("半圈", "一半")) return "m 180"
            return if (backwards) "m -360" else "m 360"
        }

        // Robot
        if (has("停", "刹车", "制动")) return "0"
        if (has("速度", "转速") && num != null) return "v ${num.coerceIn(5, 60)}"
        if (has("对齐")) return "a"
        if (has("左", "右")) {
            val deg = num?.let { abs(it).coerceIn(1, 360) } ?: 90
            return "${if (has("左")) "l" else "r"} $deg"
        }

        val forward = has("前进", "向前", "往前", "前")
        if (forward && !backwards) {   // the robot only goes forward
            val mUnit = !has("厘米", "公分", "cm") && has("米")
            val cm = if (num != null) abs(num) * (if (mUnit) 100f else 1f) else DEFAULT_CM
            return String.format(Locale.US, "%s %.1f", "f", cm.coerceAtMost(500f))
        }
        return null
    }

    // First Chinese (or ASCII) number in the text: "五十" -> 50, "一百八十" -> 180, "两百" -> 200
    private fun zhNumber(text: String): Int? {
        val run = Regex("[零〇一二两三四五六七八九十百0-9]+").find(text)?.value ?: return null
        run.toIntOrNull()?.let { return it }
        val digits = mapOf('零' to 0, '〇' to 0, '一' to 1, '二' to 2, '两' to 2, '三' to 3,
            '四' to 4, '五' to 5, '六' to 6, '七' to 7, '八' to 8, '九' to 9)
        var total = 0
        var cur = 0
        var prevDigit = false
        for (ch in run) {
            val d = digits[ch] ?: if (ch in '0'..'9') ch - '0' else null
            when {
                d != null -> { cur = if (prevDigit) cur * 10 + d else d; prevDigit = true }
                ch == '十' -> { total += (if (cur == 0) 1 else cur) * 10; cur = 0; prevDigit = false }
                ch == '百' -> { total += (if (cur == 0) 1 else cur) * 100; cur = 0; prevDigit = false }
            }
        }
        return total + cur
    }

    // Long-press on Voice: help or language.
    private fun showVoiceMenu() {
        val items = arrayOf(
            "Voice commands (help)",
            (if (!isZh) "✓ " else "") + "English",
            (if (isZh) "✓ " else "") + "中文 (Chinese)"
        )
        AlertDialog.Builder(this)
            .setTitle("Voice")
            .setItems(items) { _, which ->
                when (which) {
                    0 -> showVoiceHelp()
                    1 -> setVoiceLanguage("en")
                    2 -> setVoiceLanguage("zh")
                }
            }
            .setNegativeButton("Close", null)
            .show()
    }

    private fun setVoiceLanguage(lang: String) {
        if (lang == voiceLang) return
        if (downloading) {
            Toast.makeText(this, t("Wait for the model download to finish"), Toast.LENGTH_SHORT).show()
            return
        }
        voiceWanted = false
        stopListening()
        try { voskModel?.close() } catch (_: Exception) {}
        voskModel = null
        voiceLang = lang
        getSharedPreferences("prefs", MODE_PRIVATE).edit().putString("voiceLang", lang).apply()
        updateVoiceButton()
        setStatus(
            if (isZh) "Voice language: 中文. Tap Voice to start (说“请”加命令)."
            else "Voice language: English. Tap Voice to start."
        )
    }

    // "ninety" -> "90", "one hundred eighty" -> "180", "forty five" -> "45"
    private fun numberWordsToDigits(text: String): String {
        val units = mapOf(
            "zero" to 0, "one" to 1, "two" to 2, "three" to 3, "four" to 4, "five" to 5,
            "six" to 6, "seven" to 7, "eight" to 8, "nine" to 9, "ten" to 10, "eleven" to 11,
            "twelve" to 12, "thirteen" to 13, "fourteen" to 14, "fifteen" to 15,
            "sixteen" to 16, "seventeen" to 17, "eighteen" to 18, "nineteen" to 19
        )
        val tens = mapOf(
            "twenty" to 20, "thirty" to 30, "forty" to 40, "fifty" to 50,
            "sixty" to 60, "seventy" to 70, "eighty" to 80, "ninety" to 90
        )

        val out = mutableListOf<String>()
        var acc = -1  // -1 means "not inside a number"
        for (word in text.split(" ").filter { it.isNotEmpty() }) {
            val u = units[word]
            val tn = tens[word]
            when {
                u != null -> acc = (if (acc < 0) 0 else acc) + u
                tn != null -> acc = (if (acc < 0) 0 else acc) + tn
                word == "hundred" -> acc = (if (acc < 0) 1 else acc) * 100
                else -> {
                    if (acc >= 0) {
                        out.add(acc.toString())
                        acc = -1
                    }
                    out.add(word)
                }
            }
        }
        if (acc >= 0) out.add(acc.toString())
        return out.joinToString(" ")
    }

    private fun showVoiceHelp() {
        val zhText = """
            开启后一直监听。每条命令都要加“请”，例如“请左转”、“请前进五十厘米”。
            只有“停”不需要“请”。

            小车
              左转 / 右转（默认 90 度，也可说“左转四十五度”）
              前进五十厘米 / 后退一米（走指定距离，不说距离就是 30 厘米）
              速度三十（行驶速度，厘米/秒，5 到 60）
              对齐（转到最近的方向）
              停 或 刹车

            手机俯仰
              手机看正前方：回到默认位置（平视）

            步进电机（说“步进”或“旋转”）
              步进前进 / 步进后退
              步进半圈
              旋转九十度 / 步进四十五度后退
              步进速度八
              步进停止

            传感器
              距离：读取超声波距离
              障碍距离二十（前方 20 厘米内有东西就停；零 = 关闭）

            其他
              帮助：打印板子的命令列表

            长按“Voice”可以切换语言。中文模型需要先下载一次（约 40 MB），之后离线运行。
            中文识别没有限制词表，所以比英文更容易听错；没有匹配的命令时不会发送任何东西。
        """.trimIndent()
        if (isZh) {
            AlertDialog.Builder(this).setTitle("语音命令").setMessage(zhText)
                .setPositiveButton("关闭", null).show()
            return
        }
        val text = """
            Voice stays on once you tap the button. Say "please" with every command,
            for example "please turn left" or "go forward fifty centimeters please".
            Only "stop" works without "please".

            Robot
              "turn left" / "turn right" (90 degrees; or "turn left 45 degrees")
              "go forward 50 centimeters" / "back 1 meter" (drives that distance;
                with no distance it drives 30 cm)
              "speed thirty" (drive speed in cm/s, 5 to 60)
              "align" (turn to the closest axis)
              "stop" or "brake"

            Phone tilt
              "phone look straight" goes back to the default, looking straight

            Stepper (say "stepper" or "rotate")
              "stepper forward" / "stepper back"
              "stepper half turn"
              "rotate 90 degrees" / "stepper 45 degrees back"
              "stepper speed 8"
              "stepper stop"

            Sensor
              "distance" reads the ultrasonic sensor
              "obstacle distance twenty" (stop if something is within 20 cm; zero = off)

            Other
              "help" prints the board's command list

            Tap Voice again to switch it off. It pauses while the app is in the background.
            It runs offline on the phone and only knows the words above. Say numbers as
            words ("ninety", "one hundred eighty"). Heard commands are shown in the log,
            and if nothing matches, nothing is sent.
        """.trimIndent()

        AlertDialog.Builder(this)
            .setTitle("Voice commands")
            .setMessage(text)
            .setPositiveButton("Close", null)
            .show()
    }

    // The Commands dialog: groups with a heading, each command in bold with its explanation under it. Tap one to use it.
    private fun showCommandList() {
        val dp = resources.displayMetrics.density
        fun px(v: Int) = (v * dp).toInt()
        val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(px(20), px(8), px(20), px(8)) }
        lateinit var dialog: AlertDialog
        box.addView(TextView(this).apply { text = t("Tap a command to put it in the box. You can then add a value and press Send."); setPadding(0, px(4), 0, px(8)) })
        for ((group, cmds) in COMMAND_GROUPS) {
            box.addView(TextView(this).apply {
                text = t(group)
                textSize = 17f
                setTypeface(typeface, android.graphics.Typeface.BOLD)
                setPadding(0, px(16), 0, px(4))
            })
            for (c in cmds) {
                val row = LinearLayout(this).apply {
                    orientation = LinearLayout.VERTICAL
                    setPadding(px(8), px(8), px(8), px(8))
                    val tv = android.util.TypedValue()
                    if (theme.resolveAttribute(android.R.attr.selectableItemBackground, tv, true)) setBackgroundResource(tv.resourceId)
                    setOnClickListener { dialog.dismiss(); insertCommand(c.insert) }
                }
                row.addView(TextView(this).apply {
                    text = c.display
                    textSize = 16f
                    typeface = android.graphics.Typeface.create(android.graphics.Typeface.MONOSPACE, android.graphics.Typeface.BOLD)
                })
                row.addView(TextView(this).apply { text = t(c.help); textSize = 14f; setPadding(0, px(2), 0, 0) })
                box.addView(row)
            }
        }
        val scroll = ScrollView(this).apply { addView(box) }
        dialog = AlertDialog.Builder(this)
            .setTitle(t("Commands"))
            .setView(scroll)
            .setNegativeButton(t("Close"), null)
            .create()
        dialog.show()
    }

    // Puts a command in the input box; the user finishes it (if needed) and presses Send.
    private fun insertCommand(text: String) {
        sendInput.setText(text)
        sendInput.setSelection(text.length)
        sendInput.requestFocus()
    }

    private var lastTouchAt = 0L   // when the log was last touched (the user may be scrolling it)

    private fun appendLog(text: String) {
        val scrollBefore = logScroll.scrollY

        log.append(text)
        if (log.length > MAX_LOG_CHARS) {
            log.delete(0, log.length - MAX_LOG_CHARS)
        }

        // The oldest text is cut off when the log gets long. That moves everything up, so a view that is
        // scrolled up must move up by the same height to keep showing the same lines.
        var removedPx = 0
        val cut = logText.length() + text.length - MAX_LOG_CHARS
        if (cut > 0) {
            val layout = logText.layout
            if (layout != null && logText.length() > 0) {
                removedPx = layout.getLineTop(layout.getLineForOffset(minOf(cut, logText.length() - 1)))
            }
        }

        // Append in place instead of replacing the whole text. Replacing the text of a
        // selectable TextView resets its selection, which makes the ScrollView jump to the top.
        logText.append(text)
        val shown = logText.editableText
        if (shown != null && shown.length > MAX_LOG_CHARS) {
            shown.delete(0, shown.length - MAX_LOG_CHARS)
        }

        if (autoScroll) {
            logScroll.post { logScroll.fullScroll(View.FOCUS_DOWN) }
        } else {
            // Scroll: off. Keep the view on the same lines. It is put back before the next frame is drawn (no flicker),
            // but not while the user is scrolling it by hand (their finger or the fling after it wins).
            val target = maxOf(0, scrollBefore - removedPx)
            fun restore() {
                if (SystemClock.elapsedRealtime() - lastTouchAt < 1500) return
                if (logScroll.scrollY != target) logScroll.scrollTo(0, target)
            }
            logScroll.viewTreeObserver.addOnPreDrawListener(object : android.view.ViewTreeObserver.OnPreDrawListener {
                override fun onPreDraw(): Boolean {
                    logScroll.viewTreeObserver.removeOnPreDrawListener(this)
                    restore()
                    return true
                }
            })
            logScroll.post { restore() }
        }
    }

    // ---- Language: the screen and the app's messages can be shown in Chinese (the button in the bottom row switches).
    // The board's own messages are translated line by line when they are usual ones; the others stay in English.
    private var uiZh = false
    private var statusEn = ""
    private lateinit var langButton: Button
    private val dispBuf = StringBuilder()    // the board's text until a line is complete (lines are translated whole)

    private fun t(en: String): String = if (uiZh) Zh.tr(en) else en

    private fun displayText(text: String): String {
        if (!uiZh) return text
        val out = StringBuilder()
        for (ch in text) {
            if (ch == '\n') {
                out.append(Zh.tr(dispBuf.toString().trimEnd('\r'))).append('\n')
                dispBuf.setLength(0)
            } else if (dispBuf.length < 300) dispBuf.append(ch)
        }
        return out.toString()
    }

    // Walks the screen and translates the fixed labels (the texts that code sets itself are handled where they are set)
    private fun translateViews(v: View) {
        if (v is ViewGroup) { for (i in 0 until v.childCount) translateViews(v.getChildAt(i)); return }
        if (v is TextView && v !is EditText && v !== statusText && v !== logText && v !== tiltText &&
            v !== connectButton && v !== levelButton && v !== scrollButton && v !== langButton && v !== voiceButton) {
            val key = (v.tag as? String) ?: v.text.toString()
            if (Zh.known(key)) { v.tag = key; v.text = t(key) }
        }
    }

    private fun applyLanguage() {
        dispBuf.setLength(0)
        langButton.text = if (uiZh) "English" else "中文"
        translateViews(window.decorView)
        sendInput.hint = t("Command (newline is added)")
        scrollButton.text = t(if (autoScroll) "Scroll: on" else "Scroll: off")
        levelButton.text = t(if (levelOn) "Auto-level: on" else "Auto-level: off")
        connectButton.text = t(if (port != null) "Disconnect" else "Connect")
        if (!levelOn) tiltText.text = t("Tilt: off")
        statusText.text = t(if (statusEn.isEmpty()) "Not connected" else statusEn)
        updateVoiceButton()
        val panel = findViewById<LinearLayout>(R.id.quickPanel)
        panel.removeAllViews()
        quickButtons.clear()
        adjustButton = null
        buildQuickButtons()
        quickButtons.forEach { it.isEnabled = port != null }
    }

    private fun setStatus(message: String) {
        statusEn = message
        statusText.text = t(message)
    }

    private fun setConnected(connected: Boolean) {
        connectButton.text = t(if (connected) "Disconnect" else "Connect")
        baudInput.isEnabled = !connected
        sendButton.isEnabled = connected
        sendInput.isEnabled = connected
        quickButtons.forEach { it.isEnabled = connected }
        if (!connected) { adjustOn = null; adjustButton?.text = adjustText() }
        speedSeek.isEnabled = connected
        levelButton.isEnabled = connected
        if (!connected && levelOn) setAutoLevel(false)
        if (!connected) stopMotion()
        driveSeek.isEnabled = connected
        obstacleSeek.isEnabled = connected
        voiceButton.isEnabled = connected
        if (!connected) {
            voiceWanted = false
            stopListening()
            updateVoiceButton()
        }
        if (!connected && statusText.text.isNullOrEmpty()) setStatus("Not connected")
    }
}

/** One entry in the command list: text shown, text inserted in the input box, description. */
data class Cmd(val display: String, val insert: String, val help: String)
