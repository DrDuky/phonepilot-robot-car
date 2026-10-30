# PhonePilot Robot Car

A small robot car that is driven and steered by an Android phone. The phone is the robot's gyroscope, its
microphone and its remote control, all over a single USB cable.

An Arduino Uno R4 runs the motors and sensors. The Android app (a USB serial terminal written in Kotlin) streams
the phone's gyroscope to the board, which uses it with PID control to drive straight and turn accurately. The app
also takes voice commands, offline.

![Wiring](docs/robot_wiring_v87.png)

## Features

- Per-wheel PID speed control with encoder motors, and gyro-based heading hold using the phone's gyroscope
- Straight moves and accurate turns (`f 50`, `r 90`), with automatic correction back to the start heading
- HC-SR04 ultrasonic sensor stops the robot at obstacles
- Two VL53L0X time-of-flight sensors stop it at holes and table edges
- A 28BYJ-48 stepper tilts the phone mount, and Auto-level keeps the phone upright
- Self-calibration of wheel diameter and track width against a wall
- Offline voice commands in English and Chinese (Vosk)
- Android app with quick buttons, sliders, a command list and a live log

## Hardware

| Part | Notes |
|---|---|
| Arduino Uno R4 (Minima or WiFi) | main controller |
| DRV8833 motor driver + 2 encoder TT motors | drive wheels |
| HC-SR04 ultrasonic sensor | obstacle detection (D11 / D12) |
| 2 x VL53L0X (I2C, A4 / A5) | hole sensors; XSHUT on D1 and D13, addresses 0x30 / 0x31 |
| 28BYJ-48 stepper + ULN2003 driver | phone tilt (A0-A3) |
| Android phone with USB host (OTG) | gyroscope, voice, controller |
| Battery holder, 100 nF capacitor across battery + / GND | power |

The full wiring is in [`docs/robot_wiring_v87.svg`](docs/robot_wiring_v87.svg) (and `.png`). The robot body is
3D printed.

## Repository layout

```
firmware/Test_Robot_USB_v87/   Arduino sketch (open the .ino in the Arduino IDE)
android-app/                   Android Studio project (Serial Terminal app 4.36)
docs/                          wiring diagram
```

## Firmware

1. Open `firmware/Test_Robot_USB_v87/Test_Robot_USB_v87.ino` in the Arduino IDE.
2. Install the **Adafruit VL53L0X** library (Sketch > Include Library > Manage Libraries). `Stepper`, `EEPROM` and
   `Wire` are built in.
3. Select the Arduino Uno R4 board and upload.

## Android app

1. Open the `android-app` folder in Android Studio and let Gradle sync.
2. Plug in the phone (USB debugging on) and press Run, or build an APK from Build > Generate App Bundles or APKs.
3. Connect the Uno R4 to the phone with a USB-C cable or an OTG adapter, tap **Connect** (9600 baud) and accept the
   USB permission prompt.

Mount the phone upright (portrait) with the front camera facing forward and keep the screen on. The phone must
support USB host (OTG) mode. The DC motors need their own supply on the DRV8833 VM pin.

## Commands

| Command | What it does |
|---|---|
| `f 50` | drive forward 50 cm (stops at a hole or obstacle) |
| `b 25` | turn around 180 degrees, then drive forward 25 cm |
| `b f 25` | drive straight backward 25 cm |
| `l 90` / `r 90` | turn left / right |
| `0` | stop everything |
| `c` | calibrate wheel diameter and track width against a wall |
| `a` / `z` | align to the closest axis / set the current direction as 0 degrees |
| `x` | show hole sensor readings (`x 0` off, `x 1` on, `x r` restart) |
| `j a 20` | set hole limits from the floor average + 20 mm |
| `o <cm>` / `v <cm/s>` | obstacle stop distance / drive speed |

The app's **Commands** button lists every command.

## Built with

C++ (Arduino), Kotlin (Android), [usb-serial-for-android](https://github.com/mik3y/usb-serial-for-android),
[Vosk](https://alphacephei.com/vosk/) for offline speech recognition, Adafruit VL53L0X library.
