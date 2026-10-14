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
}
