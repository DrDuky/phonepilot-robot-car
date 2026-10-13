package com.example.serialterminal

// Chinese texts for the app (UI, messages made by the app, and the board's usual messages).
// tr() returns the Chinese text, or the English text itself when there is no translation.
object Zh {
    private const val N = """([-+]?[0-9.]+)"""

    val exact: Map<String, String> = mapOf(
        // screen
        "Connect" to "连接", "Disconnect" to "断开", "Cancel" to "取消", "Not connected" to "未连接",
        "Connected" to "已连接", "Connected (Bluetooth)" to "已连接（蓝牙）", "Disconnected" to "已断开", "Cancelled" to "已取消",
        "Drive speed" to "行驶速度", "Obstacle stop" to "避障距离", "Stepper speed" to "步进电机速度",
        "Auto-level: off" to "自动调平：关", "Auto-level: on" to "自动调平：开",
        "Tilt: off" to "倾斜：关", "Tilt: waiting for sensor…" to "倾斜：等待传感器…",
        "Command (newline is added)" to "命令（自动添加换行）", "Send" to "发送",
        "Scroll: on" to "滚动：开", "Scroll: off" to "滚动：关", "Voice" to "语音", "Commands" to "命令", "Clear" to "清除",
        "Baud" to "波特率", "Copy" to "复制", "Copied" to "已复制", "Close" to "关闭", "Download" to "下载",
        "Commands (tap to use)" to "命令（点击使用）", "The app crashed last time" to "应用上次崩溃了",
        "Auto-adjust: on" to "自动微调：开", "Voice: on" to "语音：开", "Voice: paused" to "语音：暂停", "Auto-adjust: off" to "自动微调：关", "Auto-adjust: ?" to "自动微调：？",
        // status
        "Microphone permission denied" to "麦克风权限被拒绝", "Bluetooth permission denied" to "蓝牙权限被拒绝",
        "Turn Bluetooth on, then tap Connect" to "请先打开蓝牙，然后点击“连接”",
        "Searching for the robot (TestRobot)…" to "正在搜索机器人（TestRobot）…", "Found the robot, connecting…" to "找到机器人，正在连接…",
        "Bluetooth is not accepting writes to the robot. Try disconnecting and connecting again." to "蓝牙无法向机器人写入数据。请断开后重新连接。",
        "Voice off" to "语音已关闭", "Wait for the model download to finish" to "请等待模型下载完成",
        "Voice model is still downloading" to "语音模型仍在下载",
        "This phone has no gyroscope or accelerometer: turns will use the wheels only" to "这部手机没有陀螺仪或加速度计：转弯将只使用车轮",
        "This phone has no compass sensor" to "这部手机没有指南针传感器",
        "auto-level on" to "自动调平已开启",
        // quick buttons
        "Left" to "左转", "Stop" to "停止", "Right" to "右转", "Forward" to "前进", "Backward" to "后退（掉头）", "Hole sensors" to "防坑传感器", "Hole limit" to "防坑限值", "Sensors off" to "关闭传感器", "Sensors on" to "开启传感器", "Restart sensors" to "重启传感器", "Hole auto" to "自动防坑限值",
        "Distance" to "距离", "Square to wall" to "对正墙面", "Zero here" to "此处设为零", "Align" to "对齐",
        "North" to "朝北", "Face heading" to "朝向航向", "Heading" to "航向",
        "Calibrate all" to "全部校准", "Calibrate stepper" to "校准步进电机", "Calibrate wheels" to "校准车轮",
        "Calibrate compass" to "校准指南针", "Auto-adjust" to "自动微调", "Look straight" to "平视",
        "Look at angle" to "看向角度", "Step" to "步进", "Step stop" to "步进停止",
        // stepper calibration / compass
        "Stepper calibration: keep the phone still" to "步进电机校准：请保持手机不动",
        "Stepper calibration: looking straight first" to "步进电机校准：先平视",
        "Back to straight" to "回到平视",
        "90° test: the phone sensor was not steady" to "90° 测试：手机传感器不稳定",
        "the phone sensor is not steady" to "手机传感器不稳定",
        "the phone did not tilt. Check the stepper's wiring and power" to "手机没有倾斜。请检查步进电机的接线和电源",
        "Wall direction not saved: the phone is not looking straight. Look straight and run q again" to "墙面方向未保存：手机没有平视。请先平视，再运行 q",
        "Wall direction not saved: no steady compass reading" to "墙面方向未保存：指南针读数不稳定",
        "Compass: no reading yet. Keep the robot still for a second" to "指南针：还没有读数。请让机器人静止一秒",
        "Compass: no steady reading. Keep the robot still and try again" to "指南针：读数不稳定。请让机器人保持静止，然后重试",
        "Face north: looking straight first" to "朝北：先平视",
        "Compass calibration: looking straight, then one full turn on the spot" to "指南针校准：先平视，然后原地转一整圈",
        "Compass calibration: no steady reading. Keep the robot still and try again" to "指南针校准：读数不稳定。请让机器人保持静止，然后重试",
        "Compass calibration: no steady reading after the first turn" to "指南针校准：第一次转弯后读数不稳定",
        "the heading counts the same way as the robot turns" to "航向的计数方向与机器人转向相同",
        "the heading counts the opposite way, so the app reverses it" to "航向的计数方向相反，应用会将其反转",
        // auto-level
        "Auto-level stopped: the phone did not tilt after 3 corrections. Check the stepper's wiring and power, then try the 'Step +90°' button." to
            "自动调平已停止：修正 3 次后手机仍没有倾斜。请检查步进电机的接线和电源，然后试试“步进”按钮。",
        // board
        "=== Calibration ===" to "=== 校准 ===", "=== Calibration done ===" to "=== 校准完成 ===",
        "Calibration cancelled." to "校准已取消。", "Keep the robot still..." to "请让机器人保持静止…",
        "--- Facing the wall squarely ---" to "--- 正对墙面 ---", "Facing the wall squarely = 0 deg." to "已正对墙面 = 0°。",
        "Back to 0 deg (facing the wall)..." to "回到 0°（正对墙面）…",
        "--- Step 1: wheel diameter (ultrasonic) ---" to "--- 第 1 步：车轮直径（超声波）---",
        "Turning around to go back to the start point..." to "正在掉头，回到起点…",
        "Turning to face the wall again..." to "正在转回，重新面对墙面…",
        "Saved: these are loaded again every time the board starts." to "已保存：每次开机都会重新载入。",
        "Distance drive ready." to "距离驱动已就绪。", "This direction is now 0 deg." to "这个方向现在是 0°。",
        "Stepper done." to "步进电机完成。", "Stepper stopped by user." to "步进电机已被用户停止。",
        "Turn stopped by user." to "转弯已被用户停止。", "Already looking straight." to "已经是平视。",
        "Bluetooth connection lost: stopped." to "蓝牙连接丢失：已停止。",
        "(auto-adjust is off: no correction after the move)" to "（自动微调已关闭：移动后不修正）",
        "The robot only goes forward." to "机器人只能向前走。",
        "Time limit reached during the turn." to "转弯超时。",
        "Auto-adjust ON: the heading is corrected after each move (saved)." to "自动微调已开启：每次移动后都会修正航向（已保存）。",
        "Auto-adjust OFF: no correction after moves (saved). 'a' still aligns." to "自动微调已关闭：移动后不修正（已保存）。“a”仍可对齐。",
        "No echo: check the wiring, or nothing within range." to "没有回波：请检查接线，或范围内没有物体。",
        // command list (the Commands button)
        "Driving and turning" to "行驶与转弯",
        "Drive forward that many cm, then stop. Example: f 30" to "向前行驶指定的厘米数，然后停止。例：f 30",
        "Turn around 180°, then drive forward that many cm. This is the \"Backward\" button. Example: b 25" to "先掉头 180°，再向前行驶指定的厘米数。这就是“后退”按钮。例：b 25",
        "Force: drive straight backward that many cm, without turning around. The hole and obstacle stops do not work backward (nothing looks behind the robot), so keep the way clear. Example: b f 25" to "强制：不掉头，直线后退指定的厘米数。后退时防坑和障碍停车不起作用（车后没有传感器），请保持后方畅通。例：b f 25",
        "Turn left on the spot by that many degrees. The phone's gyro measures the turn. Example: l 90" to "原地向左转指定的度数，由手机陀螺仪测量转角。例：l 90",
        "Turn right on the spot by that many degrees. Example: r 90" to "原地向右转指定的度数。例：r 90",
        "Stop everything now. Any command sent while the robot is moving also stops it." to "立即停止一切动作。机器人移动时发送任何命令也会让它停止。",
        "Set the drive speed, 5-60 cm/s. Example: v 30" to "设置行驶速度，5-60 厘米/秒。例：v 30",
        "Show the drive speed." to "显示行驶速度。",
        "Obstacle stop: the robot brakes when something is closer than this in front of it (3-200 cm). o 0 turns it off. Example: o 20" to "避障：前方有物体比这个距离更近时机器人会刹车（3-200 厘米）。o 0 为关闭。例：o 20",
        "Show the obstacle stop distance." to "显示避障距离。",
        "Show what the two hole sensors (VL53L0X, one in front of each wheel) read right now, in mm: \"floor\" or \"NO FLOOR\". Use it to pick the limits. Nothing moves." to "显示两个防坑传感器（VL53L0X，每个车轮前方一个）现在的读数（毫米）：“地面”或“无地面”。用它来选择限值。不会移动。",
        "Turn the hole stop on or off (saved). When it is on, the robot brakes and backs up 5 cm if a hole sensor sees no floor while driving forward, and it will not start a drive at an edge. x 0 = off, x 1 = on." to "开关防坑停车（会保存）。开启时，向前行驶中只要有防坑传感器看不到地面，机器人就会刹车并后退 5 厘米，并且在边缘处不会开始行驶。x 0 = 关，x 1 = 开。",
        "Show the hole limits in mm (left and right sensor). A reading above the limit means no floor." to "显示防坑限值（毫米，左右传感器）。读数高于限值表示没有地面。",
        "Set the hole limits automatically: the robot averages the floor distance of both sensors for 1 second (keep it over the floor) and sets each limit to that average plus a margin (default 20 mm, or the number you give). It then does this again at every power-on, so start the robot over the floor. Typing the limits yourself with j turns this off. Saved. Example: j a 30" to "自动设置防坑限值：机器人对两个传感器测到的地面距离取 1 秒平均（请保持在地面上），再把每个限值设为平均值加一个余量（默认 20 毫米，或你给的数字）。之后每次开机都会重新测量，所以请在地面上开机。用 j 手动输入限值会关闭此功能。已保存。例：j a 30",
        "Set the hole limits in mm (saved). One number sets both sensors, two numbers set left then right. Use x to read the floor distance, then set the limit a bit above it. Example: j 60 70" to "设置防坑限值（毫米，已保存）。一个数字同时设置两个传感器，两个数字依次设置左、右。用 x 读取地面距离，再把限值设得略高一点。例：j 60 70",
        "Hole stop is ON (saved)." to "防坑停车已开启（已保存）。", "Hole stop is OFF (saved)." to "防坑停车已关闭（已保存）。",
        "Hole stop is on. ('x 0' = off)" to "防坑停车已开启。（x 0 = 关闭）", "Hole stop is off. ('x 1' = on)" to "防坑停车已关闭。（x 1 = 开启）",
        "Turn auto-adjust on or off. When it is on, the robot checks its heading with the gyro after each drive or turn and corrects it slowly. g 1 = on, g 0 = off, g 2 = only show." to "开关自动微调。开启后，机器人每次行驶或转弯后会用陀螺仪检查航向并缓慢修正。g 1 = 开，g 0 = 关，g 2 = 仅显示状态。",
        "Show the straight-driving PID values (how strongly it steers back onto a straight line)." to "显示直行 PID 参数（它拉回直线时转向的力度）。",
        "Set the straight-driving PID values. Example: p 60 20 8" to "设置直行 PID 参数。例：p 60 20 8",
        "Direction and zero" to "方向与零点",
        "Call the direction the robot faces now 0°. Nothing moves." to "把机器人当前朝向设为 0°，不会移动。",
        "Face the wall in front squarely. The robot turns from -20° to +20°, measures the distance at each step, turns to where the wall is nearest, and that direction becomes 0°. Needs a flat wall 35-150 cm away. The app also saves the wall's compass heading." to "正对前方的墙面。机器人从 -20° 转到 +20°，每一步测量距离，转到离墙最近的方向，该方向成为 0°。需要 35-150 厘米外的平整墙面。应用还会保存这面墙的指南针航向。",
        "Align: turn to the closest axis (0°, 90°, 180° or 270° from zero)." to "对齐：转到最近的轴（距零点 0°、90°、180° 或 270°）。",
        "Turn to face an absolute direction, measured from zero. Example: a 45" to "转到某个绝对方向（从零点算起）。例：a 45",
        "Compass (magnetic north)" to "指南针（磁北）",
        "Turn to face magnetic north, using the phone's compass. The phone looks straight first. Makes up to 3 turns until it is within 3°." to "用手机指南针转向磁北。手机先平视。最多转 3 次，直到误差在 3° 以内。",
        "Turn to a compass heading. 90 = east, 180 = south, -90 = west. Example: n 90" to "转到某个指南针航向。90 = 东，180 = 南，-90 = 西。例：n 90",
        "Show the compass heading and the magnetic field strength (about 25-65 µT is normal). Nothing moves." to "显示指南针航向和磁场强度（约 25-65 µT 为正常）。不会移动。",
        "Calibrate the compass. The robot turns once around on the spot (four quarter turns) and learns its own magnetic offset and which way the heading counts. Run it once, away from metal." to "校准指南针。机器人原地转一整圈（四个四分之一圈），学习自身的磁偏移和航向的计数方向。请在远离金属处运行一次。",
        "Flip the compass side. Use it if n ends up 90° or 180° off." to "翻转指南针方向。如果 n 的结果偏了 90° 或 180°，就用它。",
        "Calibration and settings" to "校准与设置",
        "Calibrate everything: the stepper, then the compass, then the wheels. Face a flat wall 35-150 cm away with room to spin. The robot squares to the wall first and returns to that direction at the end." to "全部校准：先步进电机，再指南针，最后车轮。请面对 35-150 厘米外的平整墙面，并留出转动空间。机器人先对正墙面，结束时回到该方向。",
        "Calibrate only the stepper: how many degrees the phone tilts per stepper degree." to "只校准步进电机：步进电机每转 1°，手机倾斜多少度。",
        "Calibrate only the wheels: wheel diameter and track width. Face a wall 35-150 cm away." to "只校准车轮：车轮直径和轮距。请面对 35-150 厘米外的墙。",
        "Set the wheel diameter by hand. Example: d 6.05" to "手动设置车轮直径。例：d 6.05",
        "Show the wheel diameter." to "显示车轮直径。",
        "Set the track width (distance between the wheels) by hand. Example: w 13.8" to "手动设置轮距（两个车轮之间的距离）。例：w 13.8",
        "Show the track width." to "显示轮距。",
        "Forget the saved settings (diameter, track width, speeds). They go back to the defaults." to "清除已保存的设置（直径、轮距、速度），恢复默认值。",
        "Phone tilt (stepper)" to "手机倾斜（步进电机）",
        "Tilt the phone that many degrees MORE (up is +, down is -). The phone's sensor finishes the move, so the angle is real. Example: m 90" to "把手机再多倾斜指定的度数（向上为 +，向下为 -）。最后由手机传感器完成修正，所以角度是真实的。例：m 90",
        "Tilt the phone TO an angle: 0 = straight, 90 = up, -90 = down. Example: m a 45" to "把手机倾斜到某个角度：0 = 平视，90 = 向上，-90 = 向下。例：m a 45",
        "Look straight (0°)." to "平视（0°）。",
        "Call the stepper's current position \"straight\". Nothing moves." to "把步进电机当前位置当作“平视”，不会移动。",
        "Tell the board the position counter is this many degrees from straight, with no movement. Use it if the board lost track of the stepper. Example: m s 0" to "告诉主板位置计数器距平视有多少度，不会移动。主板弄丢步进电机位置时使用。例：m s 0",
        "Set how far the stepper may turn from straight, 60-120°. The app sets it for you after the stepper calibration. m l shows it." to "设置步进电机离平视最多能转多远，60-120°。步进电机校准后应用会自动设置。m l 显示当前值。",
        "Set the stepper speed, 1-15 RPM. Example: m v 8" to "设置步进电机速度，1-15 RPM。例：m v 8",
        "Show the stepper speed." to "显示步进电机速度。",
        "Stop the stepper and release the coils." to "停止步进电机并释放线圈。",
        "Other" to "其他",
        "Manual: set motor 1 power, -255 to 255. Example: 1 120" to "手动：设置电机 1 的功率，-255 到 255。例：1 120",
        "Manual: set motor 2 power, -255 to 255. Example: 2 -80" to "手动：设置电机 2 的功率，-255 到 255。例：2 -80",
        "Encoder check: push the robot by hand and watch the counts. Send any key to stop." to "编码器检查：用手推动机器人并观察计数。发送任意键停止。",
        "Sleep or wake the motor driver." to "让电机驱动休眠或唤醒。",
        "Read the ultrasonic distance in front, in cm." to "读取前方的超声波距离（厘米）。",
        "Ask the board to print its own short command list in the log." to "让主板在日志里打印它自己的简短命令列表。",
        "Tap a command to put it in the box. You can then add a value and press Send." to "点击一个命令把它放进输入框，然后可以补上数值再按“发送”。"
    )

    private class Rule(val re: Regex, val f: (List<String>) -> String)
    private fun r(p: String, f: (List<String>) -> String) = Rule(Regex(p), f)

    private val rules: List<Rule> = listOf(
        // ---- messages made by the app
        r("Send failed: (.*)") { "发送失败：${it[1]}" },
        r("Connect error: (.*)") { "连接错误：${it[1]}" },
        r("Auto-level error: (.*)") { "自动调平出错：${it[1]}" },
        r("Auto-level done: $N° from the target") { "自动调平完成：与目标相差 ${it[1]}°" },
        r("Auto-level: still $N° off after 12 tries") { "自动调平：尝试 12 次后仍偏差 ${it[1]}°" },
        r("Stepper calibration failed: (.*?)\\.( Going on with the wheels\\.)?") {
            "步进电机校准失败：${tr(it[1])}。" + if (it[2].isNotEmpty()) "继续校准车轮。" else "" },
        r("Stepper calibrated: the phone tilts $N° per stepper degree \\(90° of tilt = $N° of stepper\\)") {
            "步进电机已校准：步进电机每转 1°，手机倾斜 ${it[1]}°（倾斜 90° = 步进电机 ${it[2]}°）" },
        r("Testing 90°: stepper $N°") { "测试 90°：步进电机 ${it[1]}°" },
        r("90° test: the phone reached $N° \\(aimed at \\+90°\\)\\. Gain over the full range: $N") {
            "90° 测试：手机达到 ${it[1]}°（目标 +90°）。全范围增益：${it[2]}" },
        r("90° test: the phone only moved $N°\\. Check the stepper") { "90° 测试：手机只转动了 ${it[1]}°。请检查步进电机" },
        r("Wall direction saved: compass heading $N°\\. From now on 0° means this direction, also after reconnecting \\(the robot is not turned back to it\\)(.*)") {
            "墙面方向已保存：指南针航向 ${it[1]}°。从现在起 0° 就是这个方向，重新连接后也一样（机器人不会转回去）${tr(it[2])}" },
        r("Heading set from the compass: $N° \\(0 = (.*)\\)(.*)") {
            "航向已由指南针设定：${it[1]}°（0 = ${if (it[2] == "magnetic north") "磁北" else "已保存的墙面方向"}）${tr(it[3])}" },
        r("Compass: heading $N° \\(0 = magnetic north, clockwise \\+\\), field $N µT(.*)") {
            "指南针：航向 ${it[1]}°（0 = 磁北，顺时针为正），磁场 ${it[2]} µT${tr(it[3])}" },
        r("Face heading $N°: looking straight first") { "朝向 ${it[1]}°：先平视" },
        r("Facing heading $N° \\(0 = magnetic north\\)(.*)") { "已朝向 ${it[1]}°（0 = 磁北）${tr(it[2])}" },
        r("Stopped: still $N° off after 3 turns\\. The compass may be disturbed \\(motors, magnets\\)\\. Try nc") {
            "已停止：转 3 次后仍偏差 ${it[1]}°。指南针可能受到干扰（电机、磁铁）。请试试 nc" },
        r("Heading $N°: turning (right|left) $N°(.*)") {
            "航向 ${it[1]}°：向${if (it[2] == "right") "右" else "左"}转 ${it[3]}°${tr(it[4])}" },
        r("Compass calibration failed: the readings hardly changed \\($N and $N µT\\)\\. Did the robot turn\\?") {
            "指南针校准失败：读数几乎没有变化（${it[1]} 和 ${it[2]} µT）。机器人转了吗？" },
        r("Compass calibration failed: after a 90° right turn the heading changed only $N°\\. Is the phone's compass working, or is a magnet next to it\\?") {
            "指南针校准失败：向右转 90° 后航向只变化了 ${it[1]}°。手机指南针是否正常，或旁边有磁铁？" },
        r("Compass calibrated: offsets $N and $N µT, ranges $N and $N µT(.*)") {
            "指南针已校准：偏移 ${it[1]} 和 ${it[2]} µT，范围 ${it[3]} 和 ${it[4]} µT" +
                if (it[5].isNotEmpty()) "。两个范围相差很大：手机附近的金属会扭曲磁场，航向可能偏差几度" else "" },
        r("A right turn of 90° changed the heading by $N°: (.*)") { "向右转 90° 使航向变化了 ${it[1]}°：${tr(it[2])}" },
        r("Compass side flipped \\(offset $N°\\)\\. Try n again") { "指南针方向已翻转（偏移 ${it[1]}°）。请再试 n" },
        // ---- tilt line
        r("Phone angle …") { "手机角度 …" },
        r("Phone angle $N°") { "手机角度 ${it[1]}°" },
        r("(.*)   yaw $N°") { "${tr(it[1])}   偏航 ${it[2]}°" },
        r("(.*)   \\(gyro: keep the phone still…\\)") { "${tr(it[1])}   （陀螺仪：请保持手机不动…）" },
        r("Tilt $N°  target $N°(.*)") {
            "倾斜 ${it[1]}°  目标 ${it[2]}°" + it[3].replace("(moving)", "（移动中）") },
        // ---- the disturbed-compass note
        r("  \\(field ([0-9]+) µT is not normal: the compass is disturbed\\)") { "  （磁场 ${it[1]} µT 不正常：指南针受到干扰）" },
        // ---- messages from the board
        r("Turn (right|left) ([0-9.]+) deg\\.\\.\\.") { "向${if (it[1] == "right") "右" else "左"}转 ${it[2]}°…" },
        r("\\s*turned $N of $N deg\\s+speed $N deg/s") { "  已转 ${it[1]} / ${it[2]}°   速度 ${it[3]}°/秒" },
        r("Done\\. Gyro: turned $N deg\\s+\\(next time: brakes $N deg early\\)") { "完成。陀螺仪：转了 ${it[1]}°（下次提前 ${it[2]}° 刹车）" },
        r("Final: turned $N deg") { "最终：转了 ${it[1]}°" },
        r("Gyro correction: (right|left) $N deg") { "陀螺仪修正：向${if (it[1] == "right") "右" else "左"} ${it[2]}°" },
        r("Forward $N cm\\.\\.\\.") { "前进 ${it[1]} 厘米…" },
        r("Done\\. Left wheel: $N cm\\s+Right wheel: $N cm") { "完成。左轮：${it[1]} 厘米   右轮：${it[2]} 厘米" },
        r("Gyro: heading changed by $N deg during the move") { "陀螺仪：移动中航向变化了 ${it[1]}°" },
        r("Heading now off by $N deg") { "现在航向偏差 ${it[1]}°" },
        r("Distance: $N cm") { "距离：${it[1]} 厘米" },
        r("Start distance: $N cm") { "起始距离：${it[1]} 厘米" },
        r("Wheel diameter: $N cm") { "车轮直径：${it[1]} 厘米" },
        r("Position set to $N deg from straight \\(the stepper did not move\\)\\.") { "位置已设为距平视 ${it[1]}°（步进电机没有移动）。" },
        r("Stepper limit: $N deg from straight, either way\\.") { "步进电机极限：距平视 ${it[1]}°，两个方向相同。" },
        r("Wall is $N deg to the right of straight ahead, $N cm away\\. Turning to face it\\.\\.\\.") { "墙在正前方右侧 ${it[1]}°，距离 ${it[2]} 厘米。正在转向它…" },
        r("Wall is $N deg to the left of straight ahead, $N cm away\\. Turning to face it\\.\\.\\.") { "墙在正前方左侧 ${it[1]}°，距离 ${it[2]} 厘米。正在转向它…" }
    )

    fun known(en: String) = exact.containsKey(en)

    fun tr(en: String): String {
        exact[en]?.let { return it }
        for (rule in rules) {
            val m = rule.re.matchEntire(en) ?: continue
            return rule.f(m.groupValues)
        }
        return en
    }
}
