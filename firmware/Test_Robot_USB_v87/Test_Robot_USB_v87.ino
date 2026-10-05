#include <Stepper.h>   // 28BYJ-48 stepper (comes with the Arduino IDE)
#include <EEPROM.h>    // saved settings (built into the board core)
#include <Wire.h>      // I2C for the two VL53L0X sensors (built into the board core)
#include <Adafruit_VL53L0X.h>   // "Adafruit VL53L0X": install it from Sketch > Include Library > Manage Libraries (with its dependencies)

// One wheel's speed controller. Defined at the very top, before any function,
// because the Arduino IDE adds its own function declarations above the first
// function and they need to know this type.
struct WheelCtl {
  float v;          // measured speed, counts/s (smoothed)
  float integ;      // accumulated speed error
  long  prev;       // count at the last update
};

// =====================================================================
//  Link: everything the sketch prints and reads goes through "Link" (USB serial, 9600 baud).
//  Used by the Serial Terminal app over the USB cable.
// =====================================================================
class UsbLink : public Stream {
 public:
  void begin() { Serial.begin(9600); }

  // ---- Print (only while a USB host has the port open: a host that does not read could block the board)
  size_t write(uint8_t c) override {
    if (usbUp) Serial.write(c);
    return 1;
  }
  size_t write(const uint8_t *b, size_t n) override {
    for (size_t i = 0; i < n; i++) write(b[i]);
    return n;
  }

  // ---- Stream
  int available() override { return usbUp ? Serial.available() : 0; }
  int read() override { return usbUp ? Serial.read() : -1; }
  int peek() override { return usbUp ? Serial.peek() : -1; }
  void flush() override {}

  // Checks whether a USB host is connected (every 200 ms). Called once per pollSerial() pass.
  void service() {
    unsigned long now = millis();
    if (now - lastUsbCheck > 200) { lastUsbCheck = now; usbUp = (bool)Serial; }
  }

 private:
  bool usbUp = false;
  unsigned long lastUsbCheck = 0;
};
UsbLink Link;


// =====================================================================
//  Distance-based driving: two 12PPR hall-encoder TT motors + DRV8833
//  Written for the Arduino Uno R4 Minima
// =====================================================================
//
//  WIRING
//    Battery +  -> VM          Battery -  -> DRV8833 GND (left)
//    DRV8833 GND (right) -> Arduino GND   (all grounds shared)
//    STBY -> D8
//    AIN1 -> D9    AIN2 -> D10    Motor 1 (LEFT):   the motor on the robot's LEFT side, on the BO1/BO2 outputs
//    BIN1 -> D5    BIN2 -> D6     Motor 2 (RIGHT):  the motor on the robot's RIGHT side, on the AO1/AO2 outputs
//    Motor 1 (left) encoder:   -> D2 and D4
//    Motor 2 (right) encoder:  -> D3 and D7
//    Encoder 5V -> 5V, GND -> GND
//    HC-SR04: VCC -> 5V   GND -> GND   TRIG -> D11   ECHO -> D12
//             (mounted at the front, facing forward)
//    Gyro: none on the robot any more. The phone's own gyroscope is used: the
//             Serial Terminal app streams the robot's turning angle to the
//             board as lines like "H12.34" (about 100 per second) over the same
//             USB cable. Mount the phone upright (portrait) on the robot.
//             Until the app is connected the robot still works, but turns and
//             heading hold fall back to wheel counting.
//    28BYJ-48 stepper on a ULN2003 board (separate from the two drive motors):
//             IN1 -> A0   IN2 -> A1   IN3 -> A2   IN4 -> A3
//             ULN2003 + -> 5V   - -> GND   (all grounds shared)
//    2 x VL53L0X hole sensors (one in front of each wheel): VIN -> 5V, GND -> GND, SDA -> A4, SCL -> A5,
//             XSHUT: left sensor -> D1, right sensor -> D13
//
//  USB version: talks to the Serial Terminal app (or the Arduino Serial Monitor) over the
//  USB cable. Needs the Arduino library "Adafruit VL53L0X" (Sketch > Include Library > Manage Libraries).
//
//  SERIAL MONITOR: 9600 baud (any line-ending setting works)
//    f 30     drive forward 30 cm
//    b 25     turn around (180 degrees), then drive forward 25 cm (the app's "Backward" button)
//    b f 25   force: drive straight backward 25 cm without turning (no hole or obstacle stop: nothing looks behind the robot)
//    l 90     turn left 90 degrees (in place)
//    r 90     turn right 90 degrees (in place)
//    1 120    manual: motor 1 at speed 120 (0..255)
//    2 80     manual: motor 2 at speed 80
//    0        stop everything (move, turn, calibration, stepper)
//    e        encoder check (push robot by hand, any key to stop)
//    s        sleep / wake the driver
//    h        show this list
//    u        read the ultrasonic distance
//    z        set the direction the robot faces now as 0 degrees
//    a        align: turn to the closest axis (0, 90, 180 or 270 degrees)
//    a 45     turn to face 45 degrees (measured from the 0 direction)
//    c        calibrate everything automatically: wheel diameter (ultrasonic,
//             face a flat wall 35-150 cm away), then track width (gyro, spins)
//    o 20     stop the robot if something is within 20 cm in front while it
//             drives forward (3-200, default 15; o 0 = off; o = show). Nothing
//             is printed except when it stops. u still reads the distance on request.
//    g        toggle the automatic heading correction after each drive/turn
//             (g 1 = on, g 0 = off; saved; 'a' align still always corrects)
//    k        forget the saved settings and the learned braking distances
//             (back to the values in this sketch)
//    y t a b  (used by the app) load learned braking values: turn deg, left cm, right cm
//    x        hole sensors: show them   x 0 = off (sensors switched off)   x 1 = on   x r = restart them
//    j 60 70  hole limits in mm, left and right (j 60 = both; j = show)
//    j a 20   limits = average floor distance of the last second + 20 mm (also done at every power-up)
//    p 60 20 8  straight-driving heading PID (P I D; p = show)
//    q        face the wall in front squarely (that direction becomes 0 degrees)
//    d 6.05   wheel diameter in cm   w 13.8  track width in cm   (d / w = show)
//    v 30     drive speed for both motors, in cm/s (5-60, default 25)
//    m 90     stepper: turn 90 degrees forward   (m -90 = backward)
//    (the stepper never goes more than 90 degrees from straight, up or down)
//    m a 30   stepper: look 30 degrees up from straight (m a -20 = down)
//    m h      stepper: go back to straight (the default position)
//    m z      stepper: call this position "straight"
//    m v 10   stepper speed in RPM (1-15, default 10)
//    m x      stepper: release the coils (stops it, lets it cool)
//  Sending anything during a move stops it immediately.
//
//  SAVED SETTINGS: wheel diameter, track width, drive speed, obstacle distance and stepper RPM
//  are saved in the board's flash whenever they change (d, w, v, m v, and a
//  successful c) and loaded again at power-up. The values at the top of this
//  sketch are only the defaults for a board with nothing saved. If you edit
//  the defaults and want them used, send 'k' once after uploading.
//
//  FIRST-TIME SETUP (do this before using f/b/l/r):
//    1. Send "1 100": motor 1 must turn so the robot would go FORWARD.
//       If not, set INVERT_1 = true. Repeat with "2 100" and INVERT_2.
//    2. Send "e" and push the robot forward by hand: both counts must
//       go UP. If one goes down, set its ENC_FLIP = true.
//    3. Measure the track width (centre of one wheel to the other).
// =====================================================================

// ---------- Robot measurements ----------
const float WHEEL_DIAMETER_CM = 6.6;   // yellow TT wheel: 66 mm x 26 mm wide; change it live with 'd 6.05'
const float TRACK_WIDTH_CM    = 16.1;  // measured centre to centre; change it live with 'w 13.8'
const float GEAR_RATIO        = 48.0;  // measured: 1152 counts per wheel turn = 1:48 (datasheet said 1:90)

// ---------- Direction fixes ----------
const bool INVERT_1   = true;   // motor 1 (left) runs backward on positive speed
const bool INVERT_2   = false;  // motor 2 (right) runs backward on positive speed
const bool ENC_FLIP_1 = true;   // motor 1 (left) count goes down when moving forward
const bool ENC_FLIP_2 = false;  // motor 2 (right) count goes down when moving forward

// ---------- Motion tuning ----------
// The robot follows a SPEED profile: speed up, cruise, then slow down so it
// arrives at a crawl. Each wheel's speed is measured with its encoder and
// its power adjusted to match; if a wheel is too fast it is actively braked.
float cruiseCms = 25.0;         // cruise speed, cm per second (change it live with "v 30")
const float CRUISE_MIN = 5.0, CRUISE_MAX = 60.0;
const float CREEP_CMS  = 4.0;   // arrival speed for the last few mm
const float ACCEL_CMS2 = 80.0;  // how quickly it speeds up (cm/s per second)
const float DECEL_CMS2 = 40.0;  // how quickly it slows down (lower = gentler, more precise)
const float MAX_RPM    = 272.0; // wheel RPM at full power (same speed as before, 1:48 math)
const int   MIN_PWM    = 90;    // power for the kick-start / lowest useful power
const int   PWM_OFFSET = 50;    // power where the wheels just begin to turn
const float KV         = 0.04;  // speed correction (PWM per count/s of error)
const float KI_V       = 0.25;  // removes leftover speed error over time
const float KSYNC      = 15.0;  // keeps both wheels in step (drives straight)
const float STOP_EARLY_CM = 0.3;  // first guess of how far a wheel rolls after braking
                                  // (the robot learns the real value as it drives)
const unsigned long STALL_MS = 1000;  // give up if no movement for this long

// ---------- Gyro settings ----------
// (the gyro is the phone's: see the header)
// Straight driving is a PID controller on the heading error h (degrees, + = drifted right).
// The steering is in wheel counts/s: P * h + I * (sum of h over time) + D * (turning rate, deg/s).
//   P: pushes back in proportion to how far off line it is (too high: it snakes left and right)
//   I: removes a steady pull to one side (one motor slightly stronger); the sum is limited
//   D: damps the swing, so it settles instead of overshooting (too high: jittery)
// Change them live with the 'p' command (e.g. "p 60 20 8"); they go back to these values on restart.
float headKp = 60.0;
float headKi = 20.0;
float headKd = 8.0;
const float HEAD_I_LIMIT = 12.0;  // the sum of h is kept within +/- this many degree-seconds
const float TURN_MAX_DPS = 120.0; // fastest turning speed, degrees per second
const float TURN_CREEP_DPS = 15.0;// turning speed for the last few degrees
const float TURN_ACCEL   = 400.0; // how quickly turns speed up (deg/s per second)
const float TURN_DECEL   = 250.0; // how quickly turns slow down (lower = more precise)
// Auto-adjust turns (the small corrections after a move): slow and smooth, and only when the error is big enough
const float ADJUST_MAX_DPS   = 25.0;  // fastest speed of a correction turn, degrees per second
const float ADJUST_ACCEL     = 60.0;  // how gently a correction speeds up (deg/s per second)
const float ADJUST_DECEL     = 50.0;  // how gently a correction slows down
const float ADJUST_TOLERANCE = 1.0;   // no correction when the heading is within this many degrees
const int   ADJUST_PASSES    = 3;     // at most this many correction turns per move
bool gentleTurn = false;              // true while turnGyro makes an auto-adjust correction

// ---------- Settling (how long it waits after braking before measuring/adjusting) ----------
// Lower = faster adjustments after a move. If a turn or drive ends with a wobble or the
// heading correction measures too early, raise these.
const unsigned long BRAKE_HOLD_MS = 80;    // wheels held braked after a stop
const unsigned long SETTLE_MS     = 50;    // quiet time before measuring the result
// (Don't go much lower: the phone's angle arrives ~30 ms late, and the wheels need a moment to stop.)

// ---------- Kick-start ----------
const int KICK_PWM   = 254;
const int KICK_MS    = 40;
const int KICK_BELOW = 150;

// ---------- Derived ----------
// Counting both edges (rise and fall) of A = 2 counts per pulse
const float COUNTS_PER_REV = 12.0 * 2.0 * GEAR_RATIO;
float wheelDiameterCm = WHEEL_DIAMETER_CM;                // current value (changed with 'd')
float CM_PER_COUNT = (PI * WHEEL_DIAMETER_CM) / COUNTS_PER_REV;

// ---------- Pins ----------
const int STBY = 8;
const int TRIG = 11, ECHO = 12;     // HC-SR04 ultrasonic sensor
// Hole (cliff) sensors: two VL53L0X distance sensors on the I2C bus (SDA = A4, SCL = A5), one in front of each drive wheel,
// looking down at the floor. They measure the distance to the floor in mm; when it becomes bigger than the threshold
// (an edge or a hole), the robot stops. XSHUT lets the board give them different I2C addresses at start-up.
const int TOF_XSHUT_L = 1;          // left sensor (in front of motor 1, the robot's left)
const int TOF_XSHUT_R = 13;         // right sensor (in front of motor 2, the robot's right)
const uint8_t TOF_ADDR[2] = {0x30, 0x31};
Adafruit_VL53L0X tof[2];
bool tofOk[2] = {false, false};     // true when the sensor answered at start-up
uint16_t tofMm[2] = {0, 0};         // latest reading, mm (8190 or more = nothing in range)
unsigned long tofAt[2] = {0, 0};    // when each sensor last gave a reading
byte tofBad[2] = {0, 0};            // readings in a row above the threshold
int holeThr[2] = {100, 100};        // per sensor, mm: a reading above this means no floor. Set with 'j 60 70' (saved)
bool holeAuto = true;               // true: the limits are measured again at every power-on (floor average + holeMargin). Set by 'j a'
int holeMargin = 20;                // mm added to the average floor distance
const int HOLE_FLOOR_MAX_MM = 100;  // the floor average is always under this: readings of 100 mm or more are not counted as floor
const float HOLE_BACKUP_CM = 5.0;   // after a hole stop the robot backs up this far, straight back
bool holeStale = false;             // why the last hole stop happened: true = a sensor stopped answering
const int AIN1 = 9, AIN2 = 10;    // motor 1 = the robot's LEFT motor
const int BIN1 = 5, BIN2 = 6;     // motor 2 = the robot's RIGHT motor
// Each motor's encoder is wired to the motor it belongs to: motor 1 (left) to D2/D4,
// motor 2 (right) to D3/D7. (Reading them the other way round makes the wheels
// run away and a wheel "stall".)
const int ENC1_A = 2, ENC1_B = 4;   // A must be an interrupt pin
const int ENC2_A = 3, ENC2_B = 7;   // A must be an interrupt pin

// 28BYJ-48 stepper on a ULN2003. The Stepper library wants the pins in the
// order IN1, IN3, IN2, IN4 for this motor.
const int STEP_IN1 = A0, STEP_IN2 = A1, STEP_IN3 = A2, STEP_IN4 = A3;
const int STEPPER_STEPS_PER_REV = 2048;   // full steps per output-shaft turn
const int STEPPER_MAX_RPM = 15;           // faster than this stalls the motor
const float STEPPER_LIMIT_DEG = 90.0;     // never goes further than this from straight, either way (start-up value)
float stepperLimitDeg = STEPPER_LIMIT_DEG; // the app sets it ("m l 98") so the PHONE reaches 90 degrees: 90 / learned gain
int stepperRpm = 10;
Stepper stepper(STEPPER_STEPS_PER_REV, STEP_IN1, STEP_IN3, STEP_IN2, STEP_IN4);

float trackWidthCm = TRACK_WIDTH_CM;  // current track width (changed with 'w')
int speed1 = 0, speed2 = 0;

// Obstacle stop: while driving forward, the HC-SR04 is checked every 60 ms and the
// robot brakes if something is this close. 0 = off. Nothing is printed except when it stops.
float stopCm = 15.0;                 // change it live with 'o 20'
bool holeStop = true;                // stop when a hole sensor sees no floor (change it live with 'x 0' / 'x 1')
bool obstacleSuspended = false;      // true during the wall calibration (it drives close to a wall)
unsigned long lastObsMs = 0;
byte obsHits = 0;

// Auto-adjust: after each drive or turn, check the heading with the gyro and make small
// correction turns until it is within 1 degree. 'g' toggles it. Saved in flash.
bool autoAdjust = true;
const int ADJ_ADDR = 80;                   // after the Settings and stepper-position blocks
const uint32_t ADJ_MAGIC = 0xAD100001;

void saveAdjust() {
  uint32_t m = ADJ_MAGIC;
  uint8_t v = autoAdjust ? 1 : 0;
  EEPROM.put(ADJ_ADDR, m);
  EEPROM.put(ADJ_ADDR + 4, v);
  uint8_t h = holeStop ? 1 : 0;
  EEPROM.put(ADJ_ADDR + 5, h);
  uint16_t t0 = holeThr[0], t1 = holeThr[1];
  EEPROM.put(ADJ_ADDR + 6, t0);
  EEPROM.put(ADJ_ADDR + 8, t1);
  uint8_t au = holeAuto ? 1 : 0;
  EEPROM.put(ADJ_ADDR + 10, au);
  uint8_t mg = (uint8_t)holeMargin;
  EEPROM.put(ADJ_ADDR + 11, mg);
}

// Learned stopping distances (how far a turn / each wheel rolls on after braking).
// The board does not store them: whenever they change noticeably it prints a line
// "[learned <turn deg> <left cm> <right cm>]", the Serial Terminal app saves it, and the app
// sends it back with the 'y' command each time it connects. (-1 = not learned yet.)
extern float turnCoast, coast1, coast2;    // defined further down
float savedTurn = -99, savedC1 = -99, savedC2 = -99;   // what the app was told last

void reportLearnedIfChanged() {
  float c1 = coast1 < 0 ? -1 : coast1 * CM_PER_COUNT;
  float c2 = coast2 < 0 ? -1 : coast2 * CM_PER_COUNT;
  if (fabs(turnCoast - savedTurn) < 0.2 && fabs(c1 - savedC1) < 0.1 && fabs(c2 - savedC2) < 0.1) return;
  savedTurn = turnCoast; savedC1 = c1; savedC2 = c2;
  Link.print(F("[learned "));
  Link.print(turnCoast, 2); Link.print(' ');
  Link.print(c1, 2); Link.print(' ');
  Link.print(c2, 2);
  Link.println(F("]"));
}

void forgetLearned() {
  turnCoast = 2.0;
  coast1 = coast2 = -1;
  savedTurn = savedC1 = savedC2 = -99;
}

void loadAdjust() {
  uint32_t m = 0;
  EEPROM.get(ADJ_ADDR, m);
  if (m != ADJ_MAGIC) return;                // nothing saved: stay on
  uint8_t v = 1;
  EEPROM.get(ADJ_ADDR + 4, v);
  autoAdjust = (v != 0);
  uint8_t h = 1;
  EEPROM.get(ADJ_ADDR + 5, h);
  holeStop = (h != 0);                       // an unwritten byte (255) means on
  uint16_t t0 = 0xFFFF, t1 = 0xFFFF;
  EEPROM.get(ADJ_ADDR + 6, t0);
  EEPROM.get(ADJ_ADDR + 8, t1);
  if (t0 >= 1 && t0 <= 2000) holeThr[0] = t0;   // unwritten (0xFFFF) keeps the default
  if (t1 >= 1 && t1 <= 2000) holeThr[1] = t1;
  uint8_t au = 255, mg = 255;
  EEPROM.get(ADJ_ADDR + 10, au);
  EEPROM.get(ADJ_ADDR + 11, mg);
  holeAuto = (au != 0);                      // an unwritten byte (255) means on
  if (mg <= 250) holeMargin = mg;
}

// Gyro (the phone's, streamed by the app as "H<angle>" lines)
bool  gyroOk = false;        // true while the phone's angle keeps arriving
float gyroAngle = 0;         // rotation since gyroStart(), degrees (right = positive)
float gyroSign = 1;          // the phone already sends right = positive; corrected automatically if not
bool  gyroSignChecked = false;
const int GYRO_SIGN_ADDR = ADJ_ADDR + 13;   // saved direction of the phone's angle: 1 = right is +, 2 = reversed, 255 = not checked yet

// The first turn checks the phone's direction (see checkGyroSign). It is saved, so after a restart the robot
// steers by the gyro at once instead of only counting wheels (which drifts) until the next turn.
void loadGyroSign() {
  uint8_t g = 255;
  EEPROM.get(GYRO_SIGN_ADDR, g);
  if (g == 1 || g == 2) {
    gyroSign = (g == 1) ? 1.0f : -1.0f;
    gyroSignChecked = true;
  }
}
void forgetGyroSign() {                     // used when the heading goes badly wrong: check again at the next turn
  uint8_t g = 255;
  EEPROM.put(GYRO_SIGN_ADDR, g);
  gyroSign = 1;
  gyroSignChecked = false;
}
float turnCoast = 2.0;       // learned: degrees a turn rolls on after braking
float absAngleRaw = 0;       // total rotation since start-up or 'z' (raw sign)
float prevPhoneAngle = 0;    // last angle received from the phone
bool  phoneBase = false;     // true once a first angle has arrived (after a gap, start again)
unsigned long lastHMs = 0;   // when the last angle arrived
float coast1 = -1, coast2 = -1;   // learned coast distance per wheel, in counts
bool awake = true;

// =====================================================================
//  Encoders (own interrupt code)
// =====================================================================
volatile long rawCount1 = 0;
volatile long rawCount2 = 0;

// Runs on every change of A. If A and B differ, the wheel turns one way;
// if they match, it turns the other way.
void isr1() {
  if (digitalRead(ENC1_A) != digitalRead(ENC1_B)) rawCount1++;
  else rawCount1--;
}

void isr2() {
  if (digitalRead(ENC2_A) != digitalRead(ENC2_B)) rawCount2++;
  else rawCount2--;
}

long readRaw(volatile long &c) {
  noInterrupts();
  long v = c;
  interrupts();
  return v;
}

long count1() { long c = readRaw(rawCount1); return ENC_FLIP_1 ? -c : c; }
long count2() { long c = readRaw(rawCount2); return ENC_FLIP_2 ? -c : c; }

void resetCounts() {
  noInterrupts();
  rawCount1 = 0;
  rawCount2 = 0;
  interrupts();
}

// =====================================================================
//  Input from USB (works with any line-ending setting)
// =====================================================================
// The phone streams its turning angle as short lines ("H12.34") on the same
// cable as the commands. pollSerial() sorts everything arriving: angle lines
// update the heading, any other line is a command for handleCommand().
char buf[24];                // the command that is ready to run
bool cmdReady = false;
char pend[3][24];            // commands that arrived while another was waiting
byte pendN = 0;
char lineBuf[24];            // the line being received
byte lineLen = 0;
unsigned long lineLastChar = 0;

void finishLine() {
  lineBuf[lineLen] = '\0';
  lineLen = 0;
  if (lineBuf[0] == 'H' && (lineBuf[1] == '-' || lineBuf[1] == '.' || (lineBuf[1] >= '0' && lineBuf[1] <= '9'))) {
    float a = atof(lineBuf + 1);
    if (!gyroOk) {
      phoneBase = false;                       // start again after a gap
      Link.println(F("Phone gyro connected."));
    }
    if (phoneBase) {
      float d = a - prevPhoneAngle;
      gyroAngle += d;                          // rotation during the current move
      absAngleRaw += d;                        // rotation since start-up / 'z'
    }
    prevPhoneAngle = a;
    phoneBase = true;
    lastHMs = millis();
    gyroOk = true;
    return;
  }
  // A leftover piece of an angle line (e.g. "-298.53"): never a real command, ignore it
  char c0 = lineBuf[0];
  if (c0 == '-' || c0 == '.' || (c0 >= '0' && c0 <= '9' && strchr(lineBuf, '.'))) return;
  if (!cmdReady) { strcpy(buf, lineBuf); cmdReady = true; }
  else if (pendN < 3) strcpy(pend[pendN++], lineBuf);   // keep up to 3 more commands instead of losing them
}

void pollSerial() {
  Link.service();
  while (Link.available()) {
    char c = Link.read();
    lineLastChar = millis();
    if (c == '\n' || c == '\r') {
      if (lineLen > 0) finishLine();
    } else if (lineLen < sizeof(lineBuf) - 1) {
      lineBuf[lineLen++] = c;
    }
  }
  // "No line ending" in the Serial Monitor: finish a command after 100 ms of quiet
  if (lineLen > 0 && lineBuf[0] != 'H' && millis() - lineLastChar > 100) finishLine();
  if (gyroOk && millis() - lastHMs > 500) {
    gyroOk = false;
    phoneBase = false;
    Link.println(F("Phone gyro lost (is the app still connected and on screen?)."));
  }
}

// True if the user sent a command: used to stop a move that is running
bool userStopped = false;                // set when a command interrupted something that was running: long jobs (calibration, align...) then end instead of going on to their next step
bool userAbort() { pollSerial(); if (cmdReady) userStopped = true; return cmdReady; }

// Throws away a waiting command (the one that just stopped a move)
// (Only a finished command is dropped. A half-received angle line must stay, or its
// other half would later be mistaken for a command.)
void flushInput() {
  pollSerial();
  cmdReady = false;
  pendN = 0;
}

// Returns true when a command is ready in 'buf'
bool readLine() {
  pollSerial();
  if (!cmdReady && pendN > 0) {            // the next waiting command
    strcpy(buf, pend[0]);
    for (byte i = 1; i < pendN; i++) strcpy(pend[i - 1], pend[i]);
    pendN--;
    cmdReady = true;
  }
  if (cmdReady) { cmdReady = false; return true; }
  return false;
}

// =====================================================================
//  Motor drive (fast decay + kick-start)
// =====================================================================
// Uno R4 Minima: motor pins only ever use analogWrite (a pin that has
// used PWM ignores digitalWrite on the R4), and the value 255 is never
// used, because on this board it did not act as a steady HIGH.
const int PWM_MAX = 254;

void pinLow(int pin)  { analogWrite(pin, 0); }
void pinHigh(int pin) { analogWrite(pin, PWM_MAX); }

// Fast decay: PWM one input, hold the other at 0. More PWM = faster.
void driveRaw(int in1, int in2, bool invert, int speed) {
  speed = constrain(speed, -PWM_MAX, PWM_MAX);
  if (invert) speed = -speed;
  if (speed > 0) {
    pinLow(in2);
    analogWrite(in1, speed);
  } else if (speed < 0) {
    pinLow(in1);
    analogWrite(in2, -speed);
  } else {
    pinLow(in1);
    pinLow(in2);                      // coast
  }
}

void drive1(int s) { driveRaw(AIN1, AIN2, INVERT_1, s); speed1 = s; }
void drive2(int s) { driveRaw(BIN1, BIN2, INVERT_2, s); speed2 = s; }

bool needsKick(int current, int target) {
  bool starting  = (current == 0 && target != 0);
  bool reversing = (current > 0 && target < 0) || (current < 0 && target > 0);
  return (starting || reversing) && abs(target) < KICK_BELOW;
}

// Sets both motors, with a kick when starting or reversing at low speed
void setSpeeds(int t1, int t2) {
  t1 = constrain(t1, -255, 255);
  t2 = constrain(t2, -255, 255);
  bool k1 = needsKick(speed1, t1);
  bool k2 = needsKick(speed2, t2);
  if (k1 || k2) {
    bool rev1 = k1 && speed1 != 0;
    bool rev2 = k2 && speed2 != 0;
    if (rev1) drive1(0);
    if (rev2) drive2(0);
    if (rev1 || rev2) delay(50);
    if (k1) driveRaw(AIN1, AIN2, INVERT_1, t1 > 0 ? KICK_PWM : -KICK_PWM);
    if (k2) driveRaw(BIN1, BIN2, INVERT_2, t2 > 0 ? KICK_PWM : -KICK_PWM);
    delay(KICK_MS);
  }
  drive1(t1);
  drive2(t2);
}

// Active brake: both inputs HIGH shorts the motor, stopping it quickly
void brakeWheel(int in1, int in2) {
  pinHigh(in1);
  pinHigh(in2);
}

// =====================================================================
//  Phone gyro (see pollSerial). The phone removes its own gyro drift.
// =====================================================================
void gyroStart() {
  gyroAngle = 0;
}

// Reads whatever the phone has sent. Call it often.
void gyroUpdate() {
  pollSerial();
}

// Like delay(), but keeps measuring rotation meanwhile
void gyroWait(unsigned long ms) {
  unsigned long t = millis();
  while (millis() - t < ms) { gyroUpdate(); delay(2); }
}

// Rotation since gyroStart() in degrees: positive = turned right (clockwise)
float heading() { return gyroSign * gyroAngle; }

// Wraps an angle into -180..180
float wrap180(float a) {
  while (a > 180)   a -= 360;
  while (a <= -180) a += 360;
  return a;
}

// Direction the robot faces, in degrees: 0 = the start-up / 'z' direction,
// positive = to the right (clockwise). Range -180..180.
float absHeading() { return wrap180(gyroSign * absAngleRaw); }

// Same, but not wrapped: keeps counting past 360 (used to aim turns exactly)
float totalHeading() { return gyroSign * absAngleRaw; }

// During a turn the commanded direction is known, so if the gyro reads the
// opposite way, the phone's direction is reversed: correct it once.
void checkGyroSign(int dir) {
  if (gyroSignChecked || fabs(gyroAngle) < 15) return;
  gyroSignChecked = true;
  if (heading() * dir < 0) {
    gyroSign = -gyroSign;
    Link.println(F("  (the phone's turn direction was reversed: corrected automatically.)"));
  }
  uint8_t g = (gyroSign > 0) ? 1 : 2;
  EEPROM.put(GYRO_SIGN_ADDR, g);              // remember it for the next start
}

void brake() {
  brakeWheel(AIN1, AIN2);
  brakeWheel(BIN1, BIN2);
  gyroWait(BRAKE_HOLD_MS);
  drive1(0);
  drive2(0);
}

// =====================================================================
//  Obstacle stop
// =====================================================================
// True when something has been within stopCm for two checks in a row (one stray
// echo is ignored). Takes a reading at most every 60 ms and waits at most 9 ms for
// an echo (about 150 cm), so it barely slows the drive loop.
bool obstacleCheck(float *cmOut) {
  if (stopCm <= 0 || obstacleSuspended) return false;
  unsigned long now = millis();
  if (now - lastObsMs < 60) return false;
  lastObsMs = now;
  digitalWrite(TRIG, LOW);
  delayMicroseconds(2);
  digitalWrite(TRIG, HIGH);
  delayMicroseconds(10);
  digitalWrite(TRIG, LOW);
  unsigned long us = pulseIn(ECHO, HIGH, 9000);
  float d = (us == 0) ? -1 : us * 0.0343 / 2.0;
  if (d > 2 && d <= stopCm) obsHits++; else obsHits = 0;
  if (obsHits >= 2) {
    obsHits = 0;
    *cmOut = d;
    return true;
  }
  return false;
}

// Start (or restart) both hole sensors: both off, then wake one at a time and give each its own I2C address.
void tofStart() {
  Wire.end(); Wire.begin();
  tofOk[0] = tofOk[1] = false; tofBad[0] = tofBad[1] = 0;
  pinMode(TOF_XSHUT_L, OUTPUT); digitalWrite(TOF_XSHUT_L, LOW);
  pinMode(TOF_XSHUT_R, OUTPUT); digitalWrite(TOF_XSHUT_R, LOW);
  delay(10);
  const int xs[2] = {TOF_XSHUT_L, TOF_XSHUT_R};
  for (int i = 0; i < 2; i++) {
    pinMode(xs[i], INPUT);                 // release XSHUT: the sensor wakes up at the default address 0x29
    delay(10);
    if (tof[i].begin(TOF_ADDR[i], false, &Wire)) {      // starts it and moves it to its own address
      tof[i].setMeasurementTimingBudgetMicroSeconds(20000);   // 20 ms per measurement (fast, enough to see an edge)
      tof[i].startRangeContinuous(25);                        // keeps measuring on its own, every 25 ms
      tofOk[i] = true;
      tofAt[i] = millis();
    }
  }
  Wire.setClock(400000);
}

// Switch both hole sensors off completely (XSHUT low = the chips sleep).
void tofSleep() {
  pinMode(TOF_XSHUT_L, OUTPUT); digitalWrite(TOF_XSHUT_L, LOW);
  pinMode(TOF_XSHUT_R, OUTPUT); digitalWrite(TOF_XSHUT_R, LOW);
  tofOk[0] = tofOk[1] = false; tofBad[0] = tofBad[1] = 0;
}

// Read whichever sensor has a new measurement ready (both measure on their own in the background).
void holePoll() {
  for (int i = 0; i < 2; i++) {
    if (!tofOk[i]) continue;
    if (!tof[i].isRangeComplete()) continue;          // nothing new yet
    uint16_t mm = tof[i].readRange();                 // 0xFFFF (or a very big number) = nothing in range
    tofMm[i] = mm;
    tofAt[i] = millis();
    if (mm > holeThr[i]) { if (tofBad[i] < 255) tofBad[i]++; } else tofBad[i] = 0;
  }
}

// Before a forward move: wait (at most 150 ms) until each sensor has given 2 fresh readings, and forget old ones.
// tofBad then counts how many of those fresh readings were above the limit.
void holeWarmupOnce() {
  for (int i = 0; i < 2; i++) tofBad[i] = 0;
  unsigned long last[2] = {tofAt[0], tofAt[1]};
  byte fresh[2] = {0, 0};
  unsigned long t0 = millis();
  while (millis() - t0 < 150) {
    holePoll();
    for (int i = 0; i < 2; i++) if (tofAt[i] != last[i]) { last[i] = tofAt[i]; if (fresh[i] < 255) fresh[i]++; }
    if ((fresh[0] >= 2 || !tofOk[0]) && (fresh[1] >= 2 || !tofOk[1])) break;
  }
}

// Same, but if a sensor then shows "no floor" (or is not answering), restart both sensors once and read again.
// A sensor that is stuck at 8191 comes back this way; a real hole still reads "no floor" after the restart.
// The restart is done at most once every 3 seconds.
unsigned long lastTofRestart = 0;
void holeWarmup() {
  holeWarmupOnce();
  bool bad = false;
  for (int i = 0; i < 2; i++) if (!tofOk[i] || tofBad[i] >= 2 || millis() - tofAt[i] > 250) bad = true;
  if (bad && holeStop && (lastTofRestart == 0 || millis() - lastTofRestart > 3000)) {
    tofStart();
    lastTofRestart = millis();
    holeWarmupOnce();
  }
}

// Which sensor sees no floor right now (0 = left, 1 = right), or -1 when both see the floor.
// A sensor that did not start, or has stopped answering, counts as "no floor" (the safe choice).
int holeNow() {
  unsigned long now = millis();
  for (int i = 0; i < 2; i++) {
    if (!tofOk[i] || now - tofAt[i] > 250) { holeStale = true; return i; }
    if (tofBad[i] >= 2) { holeStale = false; return i; }   // 2 readings in a row above the limit (one stray reading is ignored)
  }
  return -1;
}

// True when a sensor has read "no floor" 2 times in a row (about 40 ms), or has stopped answering.
bool holeCheck(int *which) {
  if (!holeStop) return false;
  holePoll();
  unsigned long now = millis();
  for (int i = 0; i < 2; i++) {
    if (!tofOk[i] || now - tofAt[i] > 250) { holeStale = true; *which = i; return true; }
    if (tofBad[i] >= 2) { holeStale = false; tofBad[i] = 0; *which = i; return true; }
  }
  return false;
}

void reportHole(int which, bool moving) {
  Link.print(F("Hole ahead ("));
  Link.print(which == 0 ? F("left") : F("right"));
  if (holeStale) {
    Link.print(F(" sensor is not answering)"));
    Link.println(moving ? F(": stopped. ('x' shows the sensors, 'x 0' turns the hole stop off)") : F(": not moving. ('x' shows the sensors, 'x 0' turns the hole stop off)"));
  } else {
    Link.print(F(" sensor reads "));
    Link.print(tofMm[which]);
    Link.print(F(" mm, limit "));
    Link.print(holeThr[which]);
    Link.println(moving ? F(" mm): stopped.") : F(" mm): not moving."));
  }
}

void holeBackOff();

// Measure the floor distance of both sensors for 1 s (robot over the floor) and set each limit to its average + margin (mm).
// Returns false (limits unchanged) when a sensor gave too few valid readings. talk = print the result.
bool holeAverage(long margin, bool talk) {
  holeWarmup();
  unsigned long sum[2] = {0, 0};
  unsigned int cnt[2] = {0, 0};
  uint16_t lo[2] = {65535, 65535}, hi[2] = {0, 0};
  unsigned long last[2] = {tofAt[0], tofAt[1]};
  unsigned long t0 = millis();
  while (millis() - t0 < 1000) {
    if (talk) gyroUpdate();                // keep reading the phone's heading lines
    holePoll();
    for (int i = 0; i < 2; i++) {
      if (!tofOk[i] || tofAt[i] == last[i]) continue;
      last[i] = tofAt[i];
      if (tofMm[i] < HOLE_FLOOR_MAX_MM) {  // only readings under 100 mm count as floor (this also ignores an edge or "nothing in range")
        sum[i] += tofMm[i]; cnt[i]++;
        if (tofMm[i] < lo[i]) lo[i] = tofMm[i];
        if (tofMm[i] > hi[i]) hi[i] = tofMm[i];
      }
    }
  }
  bool good = true;
  for (int i = 0; i < 2; i++) if (cnt[i] < 8) good = false;
  for (int i = 0; talk && i < 2; i++) {
    Link.print(i == 0 ? F("Left:  ") : F("Right: "));
    if (cnt[i] < 8) { Link.println(F("not enough floor readings under 100 mm (is the sensor over the floor?)")); continue; }
    Link.print(F("average "));
    Link.print((int)(sum[i] / cnt[i]));
    Link.print(F(" mm ("));
    Link.print(lo[i]);
    Link.print(F("-"));
    Link.print(hi[i]);
    Link.print(F(", "));
    Link.print(cnt[i]);
    Link.println(F(" readings)"));
  }
  if (!good) { if (talk) Link.println(F("Limits not changed.")); return false; }
  for (int i = 0; i < 2; i++) holeThr[i] = constrain((long)(sum[i] / cnt[i]) + margin, 1, 2000);
  if (!talk) return true;
  Link.print(F("Hole limits (saved) = average + "));
  Link.print(margin);
  Link.print(F(" mm: left "));
  Link.print(holeThr[0]);
  Link.print(F(", right "));
  Link.println(holeThr[1]);
  return true;
}

void reportObstacle(float cm) {
  Link.print(F("Obstacle "));
  Link.print(cm, 1);
  Link.println(F(" cm ahead: stopped."));
}

// =====================================================================
//  Distance moves
// =====================================================================
// Returns the power for one wheel, or -1 to mean "brake this wheel now"
int wheelPower(WheelCtl &w, float want, float vmax, float dt, bool allowBrake) {
  float err = want - w.v;

  // Much too fast (e.g. while slowing down): brake actively this cycle.
  // Lowering the power alone only lets the wheel coast, which is slow.
  if (allowBrake && w.v > want * 1.25f + 150) return -1;

  float out = PWM_OFFSET + (want / vmax) * (PWM_MAX - PWM_OFFSET)  // estimate
            + KV * err + KI_V * w.integ;                             // correction
  if (out > 0 && out < PWM_MAX) w.integ += err * dt;                 // anti-windup
  return (int)constrain(out, 0.0f, (float)PWM_MAX);
}

// Moves both wheels by 'target' counts. dir1/dir2 = +1 forward, -1 back.
bool stoppedByEdge = false;               // set when a move ended early because of a hole or an obstacle (not by the user)
bool moveCounts(long target, int dir1, int dir2) {
  stoppedByEdge = false;
  if (userStopped) return false;           // the user already stopped this job: do not start another move
  flushInput();
  resetCounts();
  gyroStart();
  if (holeStop && dir1 > 0 && dir2 > 0) holeWarmup();    // fresh readings from both hole sensors before driving forward
  // Straight move (both wheels same direction): the gyro keeps it straight
  bool straight = (dir1 == dir2);
  bool holdHeading = straight && gyroOk;

  // Profile values in counts and seconds
  const float vmax   = MAX_RPM / 60.0 * COUNTS_PER_REV;   // counts/s at full power
  const float cruise = cruiseCms / CM_PER_COUNT;
  const float creep  = CREEP_CMS  / CM_PER_COUNT;
  const float accel  = ACCEL_CMS2 / CM_PER_COUNT;
  const float decel  = DECEL_CMS2 / CM_PER_COUNT;

  // How far each wheel rolls after it is braked (learned, see the end)
  if (coast1 < 0) coast1 = STOP_EARLY_CM / CM_PER_COUNT;
  if (coast2 < 0) coast2 = STOP_EARLY_CM / CM_PER_COUNT;
  long stopAt1 = target - (long)coast1;
  long stopAt2 = target - (long)coast2;

  // Kick once to get the wheels moving
  setSpeeds(MIN_PWM * dir1, MIN_PWM * dir2);

  WheelCtl w1 = {0, 0, 0}, w2 = {0, 0, 0};
  float vcmd = creep;                      // profile speed right now
  bool done1 = false, done2 = false;
  long backLimit = (long)(2.0 / CM_PER_COUNT);
  unsigned long back1 = 0, back2 = 0;
  long last1 = 0, last2 = 0;
  unsigned long moved1 = millis(), moved2 = millis();
  unsigned long startTime = millis(), lastPrint = 0, lastStep = millis();
  float hSum = 0, hPrev = 0, hRate = 0;   // heading PID: sum, last heading, turning rate (smoothed)
  bool hStarted = false;
  unsigned long timeLimit = 3000 + (unsigned long)(target * CM_PER_COUNT / CREEP_CMS * 1000);

  while (!(done1 && done2)) {
    gyroUpdate();

    if (dir1 > 0 && dir2 > 0) {          // hole check on every pass (fast), not only every 10 ms
      int hs;
      if (holeCheck(&hs)) { brake(); reportHole(hs, true); holeBackOff(); stoppedByEdge = true; return false; }
    }

    // Run the controller every 10 ms
    unsigned long now = millis();
    if (now - lastStep < 10) continue;
    float dt = (now - lastStep) / 1000.0;
    lastStep = now;

    long p1 = count1() * dir1;           // progress of each wheel
    long p2 = count2() * dir2;

    // Measured speeds (counts/s), smoothed
    w1.v = 0.6f * w1.v + 0.4f * (p1 - w1.prev) / dt;  w1.prev = p1;
    w2.v = 0.6f * w2.v + 0.4f * (p2 - w2.prev) / dt;  w2.prev = p2;

    if (userAbort()) {                   // user abort
      brake();
      flushInput();
      Link.println(F("Move stopped by user."));
      return false;
    }

    if (dir1 > 0 && dir2 > 0) {          // driving forward: watch for obstacles
      float oc;
      if (obstacleCheck(&oc)) { brake(); reportObstacle(oc); stoppedByEdge = true; return false; }
    }

    if (now - lastPrint >= 250) {        // live progress
      lastPrint = now;
      Link.print(F("  target ")); Link.print(target);
      Link.print(F("   left "));   Link.print(p1);
      Link.print(F("   right "));  Link.print(p2);
      Link.print(F("   speed "));  Link.print(vcmd * CM_PER_COUNT, 1);
      Link.println(F(" cm/s"));
    }

    if (now - startTime > timeLimit) {   // safety time limit
      brake();
      Link.println(F("Time limit reached: the wheels never reached the target."));
      return false;
    }

    // Wrong-direction check (sustained, more than 2 cm)
    if (p1 < -backLimit) { if (!back1) back1 = now; } else back1 = 0;
    if (p2 < -backLimit) { if (!back2) back2 = now; } else back2 = 0;
    bool wrong1 = back1 && now - back1 > 300;
    bool wrong2 = back2 && now - back2 > 300;
    if (wrong1 || wrong2) {
      brake();
      Link.print(wrong1 ? F("LEFT") : F("RIGHT"));
      Link.println(F(" wheel moved the wrong way during the move."));
      Link.println(F("Send 'e' and push the robot FORWARD by hand:"));
      Link.print(wrong1 ? F("  - Left") : F("  - Right"));
      Link.print(F(" count goes UP   -> encoder is fine, flip "));
      Link.println(wrong1 ? F("INVERT_1") : F("INVERT_2"));
      Link.print(wrong1 ? F("  - Left") : F("  - Right"));
      Link.print(F(" count goes DOWN -> flip "));
      Link.println(wrong1 ? F("ENC_FLIP_1") : F("ENC_FLIP_2"));
      return false;
    }

    // Stall check
    if (p1 != last1) { last1 = p1; moved1 = now; }
    if (p2 != last2) { last2 = p2; moved2 = now; }
    bool stall1 = !done1 && now - moved1 > STALL_MS;
    bool stall2 = !done2 && now - moved2 > STALL_MS;
    if (stall1 || stall2) {
      brake();
      Link.print(stall1 ? F("LEFT") : F("RIGHT"));
      Link.println(F(" wheel not counting: check its encoder wiring, or the wheel is stuck."));
      return false;
    }

    // Straight move: both wheels brake at the same moment, when the average of the two
    // reaches the stopping point (so one wheel never keeps running after the other has stopped).
    // Other moves: each wheel brakes when it reaches its own stopping point.
    if (straight) {
      float avgStop = target - (coast1 + coast2) / 2.0f;
      if (!(done1 && done2) && (p1 + p2) / 2.0f >= avgStop) {
        done1 = done2 = true;
        brakeWheel(AIN1, AIN2); brakeWheel(BIN1, BIN2);
        speed1 = speed2 = 0;
      }
    } else {
      if (!done1 && p1 >= stopAt1) { done1 = true; brakeWheel(AIN1, AIN2); speed1 = 0; }
      if (!done2 && p2 >= stopAt2) { done2 = true; brakeWheel(BIN1, BIN2); speed2 = 0; }
    }

    // Speed profile: the fastest speed from which it can still slow down
    // to a crawl before the target, capped at the cruise speed
    float remaining = target - (p1 + p2) / 2.0f;
    float vStop = sqrt(2.0f * decel * max(remaining, 0.0f)) + creep;
    float vTarget = min(cruise, vStop);
    vcmd = (vTarget < vcmd) ? vTarget : min(vTarget, vcmd + accel * dt);

    // Keep the robot straight / both wheels in step. With the gyro, steer
    // by the heading (it also corrects slip). Without it, keep the wheel
    // counts equal: the wheel ahead is asked to go a bit slower.
    float sync;
    // Steer by the gyro only once its direction has been checked (the first turn does that). Until then a gyro that
    // reports left/right the wrong way would push the robot into a turn, so the wheel counts keep it straight.
    if (holdHeading && gyroSignChecked) {
      float h = heading();                 // + = drifted right
      if (fabs(h) > 25) {
        brake();
        Link.println(F("Heading is off by more than 25 degrees: stopped."));
        Link.println(F("If the robot steered the wrong way, the phone angle sign may be wrong: it will be checked again at the next turn."));
        forgetGyroSign();
        return false;
      }
      if (!hStarted) { hPrev = h; hStarted = true; }
      hRate = 0.7f * hRate + 0.3f * (h - hPrev) / dt;              // turning rate, smoothed
      hPrev = h;
      if (now - startTime > 300) hSum = constrain(hSum + h * dt, -HEAD_I_LIMIT, HEAD_I_LIMIT);   // not during the start-up kick
      sync = (headKp * h + headKi * hSum + headKd * hRate) * dir1;   // drifted right -> left wheel slower
    } else {
      sync = KSYNC * (p1 - p2);
    }
    // Never ask a wheel for less than 70% of the crawl speed while the move is running: at the very low speeds near the
    // end, a wheel told to go slower than that stalls and stops early, and the robot swings round.
    const float minWant = (straight ? 0.7f : 0.0f) * creep;
    float want1 = max(vcmd - sync, minWant);
    float want2 = max(vcmd + sync, minWant);

    bool allowBrake = now - startTime > 300;   // not during the start-up kick
    if (!done1) {
      int pw = wheelPower(w1, want1, vmax, dt, allowBrake);
      if (pw < 0) brakeWheel(AIN1, AIN2); else drive1(pw * dir1);
    }
    if (!done2) {
      int pw = wheelPower(w2, want2, vmax, dt, allowBrake);
      if (pw < 0) brakeWheel(BIN1, BIN2); else drive2(pw * dir2);
    }
  }

  brake();

  // Learn: compare where each wheel really stopped with the target and
  // adjust how early it brakes next time (half of the error each move)
  gyroWait(SETTLE_MS);
  long final1 = count1() * dir1;
  long final2 = count2() * dir2;
  float maxCoast = 8.0 / CM_PER_COUNT;
  coast1 = constrain(coast1 + 0.7f * (final1 - target), 0.0f, maxCoast);
  coast2 = constrain(coast2 + 0.7f * (final2 - target), 0.0f, maxCoast);
  reportLearnedIfChanged();
  Link.print(F("  (next time: left brakes "));
  Link.print(coast1 * CM_PER_COUNT, 1);
  Link.print(F(" cm early, right "));
  Link.print(coast2 * CM_PER_COUNT, 1);
  Link.println(F(" cm early)"));
  return true;
}

// Right after a hole stop: back straight up HOLE_BACKUP_CM so the robot is away from the edge.
// This is the only time the robot drives backward (a straight 5 cm). There is no hole or obstacle check
// while going backward (no sensors behind the robot).
void holeBackOff() {
  Link.print(F("Backing up "));
  Link.print(HOLE_BACKUP_CM, 0);
  Link.println(F(" cm from the edge..."));
  long target = (long)(HOLE_BACKUP_CM / CM_PER_COUNT);
  if (moveCounts(target, -1, -1)) reportResult();
  for (int i = 0; i < 2; i++) tofBad[i] = 0;
}

void reportResult() {
  delay(SETTLE_MS / 2);                  // let it settle after braking
  Link.print(F("Done. Left wheel: "));
  Link.print(count1() * CM_PER_COUNT, 1);
  Link.print(F(" cm   Right wheel: "));
  Link.print(count2() * CM_PER_COUNT, 1);
  Link.println(F(" cm"));
}

// After any rotation: checks the heading with the gyro and makes small
// correction turns until the robot faces goalTotal (within 1 degree)
const float HEADING_TOLERANCE = 1.0;
// gentle = true (auto-adjust after a move): slow, smooth, within ADJUST_TOLERANCE, at most ADJUST_PASSES turns
// gentle = false ('a' align): normal speed, within HEADING_TOLERANCE, up to 3 turns
bool correctHeading(float goalTotal, bool gentle) {
  if (!gyroOk) return true;
  if (gentle && !gyroSignChecked) return true;   // the gyro's direction is not checked yet: no automatic correction
  const float tol = gentle ? ADJUST_TOLERANCE : HEADING_TOLERANCE;
  const int passes = gentle ? ADJUST_PASSES : 3;
  gyroWait(SETTLE_MS);                      // let it settle first
  for (int pass = 0; pass < passes; pass++) {
    if (userStopped) return false;
    float err = goalTotal - totalHeading();
    if (fabs(err) <= tol) return true;
    Link.print(F("Gyro correction: "));
    Link.print(err > 0 ? F("right ") : F("left "));
    Link.print(fabs(err), 1);
    Link.println(F(" deg"));
    gentleTurn = gentle;
    bool ok = turnGyro(err);
    gentleTurn = false;
    if (!ok) return false;                  // stopped by the user or failed
    gyroWait(SETTLE_MS);
  }
  return fabs(goalTotal - totalHeading()) <= tol;
}

void driveDistance(float cm) {           // positive = forward, negative = backward (no turning around)
  if (cm == 0) return;
  if (cm > 0 && holeStop) {                // already at an edge (or a sensor is not working): do not start
    holeWarmup();
    int hs = holeNow();
    if (hs >= 0) { reportHole(hs, false); return; }
  }
  long target = (long)(fabs(cm) / CM_PER_COUNT);
  int dir = cm > 0 ? 1 : -1;

  Link.print(cm > 0 ? F("Forward ") : F("Backward "));
  Link.print(fabs(cm), 1);
  Link.println(F(" cm..."));

  float startHeading = totalHeading();   // keep facing this way
  if (!gyroOk) Link.println(F("Note: no phone angle (gyro) arriving: steering by wheel counts only, no correction after the move."));
  else if (!gyroSignChecked) Link.println(F("Note: gyro direction not checked yet: steering by wheel counts only, no correction after the move. Do one turn of 15 deg or more (r 90) to enable the gyro."));
  if (moveCounts(target, dir, dir)) {
    reportResult();
    if (gyroOk) {
      Link.print(F("Gyro: heading changed by "));
      Link.print(heading(), 1);
      Link.println(F(" deg during the move"));
      if (!autoAdjust) {
        Link.println(F("(auto-adjust is off: no correction after the move)"));
      } else if (correctHeading(startHeading, true)) {
        Link.print(F("Heading now off by "));
        Link.print(totalHeading() - startHeading, 1);
        Link.println(F(" deg"));
      }
    }
  } else if (stoppedByEdge && gyroOk && autoAdjust) {   // stopped by a hole or an obstacle: still face the start direction
    if (correctHeading(startHeading, true)) {
      Link.print(F("Heading now off by "));
      Link.print(totalHeading() - startHeading, 1);
      Link.println(F(" deg"));
    }
  }
}

// Turns using the GYRO: stops when the robot has actually turned the
// requested angle, no matter how the wheels slip. Positive = right.
bool turnGyro(float deg) {
  if (userStopped) return false;           // the user already stopped this job: do not start another turn
  int dir = deg > 0 ? 1 : -1;
  float goal = fabs(deg);

  flushInput();
  resetCounts();
  gyroStart();

  const float vmax = MAX_RPM / 60.0 * COUNTS_PER_REV;
  // wheel speed (counts/s) that turns the robot 1 degree per second
  const float k = (PI * trackWidthCm / 360.0) / CM_PER_COUNT;

  setSpeeds(MIN_PWM * dir, -MIN_PWM * dir);   // kick

  WheelCtl w1 = {0, 0, 0}, w2 = {0, 0, 0};
  float vcmd = TURN_CREEP_DPS;                // turning speed, deg/s
  unsigned long startTime = millis(), lastStep = millis(), lastPrint = 0;
  unsigned long timeLimit = 3000 + (unsigned long)(goal / TURN_CREEP_DPS * 1000);
  long last1 = 0, last2 = 0;
  unsigned long moved1 = millis(), moved2 = millis();

  while (true) {
    gyroUpdate();
    unsigned long now = millis();
    if (now - lastStep < 10) continue;
    float dt = (now - lastStep) / 1000.0;
    lastStep = now;

    checkGyroSign(dir);
    float turned = heading() * dir;            // degrees in the right direction
    long p1 = count1() * dir;                  // left wheel forward for a right turn
    long p2 = count2() * -dir;                 // right wheel backward
    w1.v = 0.6f * w1.v + 0.4f * (p1 - w1.prev) / dt;  w1.prev = p1;
    w2.v = 0.6f * w2.v + 0.4f * (p2 - w2.prev) / dt;  w2.prev = p2;

    if (userAbort()) { brake(); flushInput(); Link.println(F("Turn stopped by user.")); return false; }

    if (now - lastPrint >= 250) {
      lastPrint = now;
      Link.print(F("  turned ")); Link.print(turned, 1);
      Link.print(F(" of ")); Link.print(goal, 0);
      Link.print(F(" deg   speed ")); Link.print(vcmd, 0); Link.println(F(" deg/s"));
    }

    if (now - startTime > timeLimit) { brake(); Link.println(F("Time limit reached during the turn.")); return false; }

    if (p1 != last1) { last1 = p1; moved1 = now; }
    if (p2 != last2) { last2 = p2; moved2 = now; }
    if (now - moved1 > STALL_MS || now - moved2 > STALL_MS) {
      brake();
      Link.println(F("A wheel stopped turning during the turn: check the wheels and encoders."));
      return false;
    }

    // Arrived (minus the learned roll-on)
    // (for small turns, use at most a third of the angle as roll-on)
    if (turned >= goal - min(turnCoast, goal / 3.0f)) break;

    // Speed profile on the remaining angle
    float remaining = goal - turned;
    const float decel = gentleTurn ? ADJUST_DECEL : TURN_DECEL;
    const float accel = gentleTurn ? ADJUST_ACCEL : TURN_ACCEL;
    const float maxDps = gentleTurn ? ADJUST_MAX_DPS : TURN_MAX_DPS;
    float vStop = sqrt(2.0f * decel * max(remaining, 0.0f)) + TURN_CREEP_DPS;
    float vTarget = min(maxDps, vStop);
    vcmd = (vTarget < vcmd) ? vTarget : min(vTarget, vcmd + accel * dt);

    // Both wheels at the same speed (opposite directions)
    float want = vcmd * k;
    float sync = KSYNC * (p1 - p2);
    bool allowBrake = now - startTime > 300;
    int pw1 = wheelPower(w1, max(want - sync, 0.0f), vmax, dt, allowBrake);
    int pw2 = wheelPower(w2, max(want + sync, 0.0f), vmax, dt, allowBrake);
    if (pw1 < 0) brakeWheel(AIN1, AIN2); else drive1(pw1 * dir);
    if (pw2 < 0) brakeWheel(BIN1, BIN2); else drive2(-pw2 * dir);
  }

  brake();
  gyroWait(SETTLE_MS);

  // Learn how far turns roll on after braking (half the error each time)
  float final = heading() * dir;
  // Learn from every turn of 3 degrees or more, stronger from bigger ones. (Tiny turns are
  // mostly the start-up kick, and when the roll-on is capped at a third of a small turn the
  // result says nothing about the roll-on itself.)
  if (goal >= 3 && turnCoast <= goal / 3.0f) {
    float gain = goal >= 20 ? 0.7f : 0.4f;
    turnCoast = constrain(turnCoast + gain * (final - goal), 0.0f, 30.0f);
    reportLearnedIfChanged();
  }
  Link.print(F("Done. Gyro: turned "));
  Link.print(final, 1);
  Link.print(F(" deg  (next time: brakes "));
  Link.print(turnCoast, 1);
  Link.println(F(" deg early)"));
  return true;
}

bool turnDegrees(float deg) {            // positive = right. Returns false if it was stopped or failed
  Link.print(deg > 0 ? F("Turn right ") : F("Turn left "));
  Link.print(fabs(deg), 0);
  Link.println(F(" deg..."));

  if (gyroOk) {                          // accurate: stop on the gyro angle
    float startHeading = totalHeading();
    float goalHeading  = startHeading + deg;
    if (!turnGyro(deg)) return false;
    if (autoAdjust) correctHeading(goalHeading, true);   // fix any over- or undershoot
    Link.print(F("Final: turned "));
    Link.print(fabs(totalHeading() - startHeading), 1);
    Link.println(F(" deg"));
    return true;
  }

  // No gyro: turn by wheel distance (depends on the track width)
  float arcCm = PI * trackWidthCm * fabs(deg) / 360.0;
  long target = (long)(arcCm / CM_PER_COUNT);
  int dir = deg > 0 ? 1 : -1;
  if (!moveCounts(target, dir, -dir)) return false;
  reportResult();
  return true;
}

// Auto-calibrates the track width: turns a full circle each way and
// compares the rotation the gyro measured with how far the wheels rolled
bool calibrateTrackWidth() {
  if (!gyroOk) {
    Link.println(F("No phone gyro: track width skipped. Connect the app (phone upright on the robot) and try again."));
    return false;
  }
  Link.println(F("--- Step 2: track width (gyro) ---"));
  Link.println(F("Keep the robot still..."));
  delay(500);

  float widthSum = 0;
  for (int i = 0; i < 2; i++) {
    int dir = (i == 0) ? 1 : -1;           // right, then left
    float arcCm = PI * trackWidthCm;       // one full turn
    long target = (long)(arcCm / CM_PER_COUNT);

    Link.println(i == 0 ? F("Full turn right...") : F("Full turn left..."));
    gyroStart();
    if (!moveCounts(target, dir, -dir)) { Link.println(F("Track width calibration stopped.")); return false; }
    gyroWait(400);                          // include any final roll
    checkGyroSign(dir);

    // How far each wheel really rolled, and how far the robot really turned
    float rolled = (fabs(count1()) + fabs(count2())) / 2.0 * CM_PER_COUNT;
    float turned = fabs(gyroAngle);
    if (turned < 90) { Link.println(F("The gyro measured almost no turn. Is it mounted flat?")); return false; }

    // A wheel rolling 'rolled' cm turns the robot 'turned' degrees when the
    // wheels are this far apart:
    float width = rolled * 360.0 / (PI * turned);
    Link.print(F("  wheels rolled ")); Link.print(rolled, 2);
    Link.print(F(" cm, gyro measured ")); Link.print(turned, 1);
    Link.print(F(" deg -> width ")); Link.print(width, 2);
    Link.println(F(" cm"));
    widthSum += width;
    delay(500);
  }

  float width = widthSum / 2;
  if (width < trackWidthCm * 0.6 || width > trackWidthCm * 1.6) {
    Link.println(F("Track width result doesn't make sense. Not changed."));
    return false;
  }
  trackWidthCm = width;
  Link.print(F("Track width: ")); Link.print(trackWidthCm, 2); Link.println(F(" cm"));
  return true;
}

// =====================================================================
//  Encoder check
// =====================================================================
void encoderCheck() {
  setSpeeds(0, 0);
  resetCounts();
  flushInput();
  Link.println(F("--- Encoder check: push the robot forward by hand. Any key to stop ---"));
  while (!userAbort()) {
    Link.print(F("Left: "));  Link.print(count1());
    Link.print(F(" ("));      Link.print(count1() * CM_PER_COUNT, 1);
    Link.print(F(" cm)   Right: ")); Link.print(count2());
    Link.print(F(" ("));      Link.print(count2() * CM_PER_COUNT, 1);
    Link.println(F(" cm)"));
    gyroWait(250);
  }
  flushInput();
  Link.println(F("--- Encoder check stopped ---"));
}

// =====================================================================
//  Saved settings (the board's built-in flash, survives unplugging)
// =====================================================================
void applyDiameter(float value);          // defined further down

struct Settings {
  uint32_t magic;
  float    diameter, track, cruise;
  int16_t  rpm;
  float    stop;
};
const uint32_t SETTINGS_MAGIC = 0xB07C0003;

void saveSettings() {
  Settings st = { SETTINGS_MAGIC, wheelDiameterCm, trackWidthCm, cruiseCms, (int16_t)stepperRpm, stopCm };
  EEPROM.put(0, st);
}

// Returns true if saved settings were found and loaded
bool loadSettings() {
  Settings st;
  EEPROM.get(0, st);
  if (st.magic != SETTINGS_MAGIC) return false;
  if (!(st.diameter >= 2 && st.diameter <= 20)) return false;     // also rejects NaN
  if (!(st.track >= 5 && st.track <= 40)) return false;
  if (!(st.cruise >= CRUISE_MIN && st.cruise <= CRUISE_MAX)) return false;
  if (st.rpm < 1 || st.rpm > STEPPER_MAX_RPM) return false;
  if (!(st.stop >= 0 && st.stop <= 200)) return false;
  applyDiameter(st.diameter);
  trackWidthCm = st.track;
  cruiseCms = st.cruise;
  stepperRpm = st.rpm;
  stopCm = st.stop;
  return true;
}

// Back to the values written at the top of the sketch, and forget the saved ones
void forgetSettings() {
  applyDiameter(WHEEL_DIAMETER_CM);
  trackWidthCm = TRACK_WIDTH_CM;
  cruiseCms = 25.0;
  stepperRpm = 10;
  stopCm = 15.0;
  stepper.setSpeed(stepperRpm);
  forgetLearned();
  Settings blank = { 0xFFFFFFFF, 0, 0, 0, 0, 0 };
  EEPROM.put(0, blank);
  Link.println(F("Saved settings cleared. Using the values from the top of the sketch."));
}

// =====================================================================
//  28BYJ-48 stepper
// =====================================================================
void stepperRelease() {                    // all coils off: no heat, no holding torque
  digitalWrite(STEP_IN1, LOW); digitalWrite(STEP_IN2, LOW);
  digitalWrite(STEP_IN3, LOW); digitalWrite(STEP_IN4, LOW);
}

// Where the stepper is, in steps from "straight" (the phone looking straight
// ahead). Up is positive. The motor has no sensor, so this is counted, and it
// is saved in flash after every move so it survives unplugging.
long stepperPos = 0;
const int POS_ADDR = 64;                   // after the Settings block
const uint32_t POS_MAGIC = 0x57E90001;
const bool AUTO_STRAIGHT_AT_STARTUP = false; // true = look straight each time the board starts

void saveStepperPos() {
  uint32_t m = POS_MAGIC;
  EEPROM.put(POS_ADDR, m);
  EEPROM.put(POS_ADDR + 4, stepperPos);
}

void loadStepperPos() {
  uint32_t m = 0;
  EEPROM.get(POS_ADDR, m);
  if (m != POS_MAGIC) { stepperPos = 0; return; }
  EEPROM.get(POS_ADDR + 4, stepperPos);
  if (labs(stepperPos) > 20L * STEPPER_STEPS_PER_REV) stepperPos = 0;   // nonsense: ignore
}

float stepperDeg() { return stepperPos * 360.0 / STEPPER_STEPS_PER_REV; }

// Moves the stepper by a number of steps (negative = backward). Any serial
// input aborts it. The gyro keeps tracking meanwhile, so the heading stays right.
void stepperSteps(long steps) {
  if (steps == 0) return;
  // Never go past +/- STEPPER_LIMIT_DEG from straight
  const long limit = (long)(stepperLimitDeg * STEPPER_STEPS_PER_REV / 360.0 + 0.5);
  long goal = constrain(stepperPos + steps, -limit, limit);
  if (goal != stepperPos + steps) {
    Link.print(F("Stepper limit: it never goes past "));
    Link.print(stepperLimitDeg, 0);
    Link.println(F(" deg from straight, either way."));
    steps = goal - stepperPos;
    if (steps == 0) return;
  }
  int dir = steps > 0 ? 1 : -1;
  long total = labs(steps);

  Link.print(F("Stepper "));
  Link.print(steps * 360.0 / STEPPER_STEPS_PER_REV, 1);
  Link.print(F(" deg ("));
  Link.print(total);
  Link.print(F(" steps) at "));
  Link.print(stepperRpm);
  Link.println(F(" RPM..."));

  flushInput();
  stepper.setSpeed(stepperRpm);
  bool stopped = false;
  for (long i = 0; i < total; i++) {
    stepper.step(dir);
    stepperPos += dir;
    if ((i & 3) == 0) {                    // check often: the phone streams its angle
      gyroUpdate();
      if (userAbort()) { stopped = true; flushInput(); break; }
    }
  }
  stepperRelease();
  saveStepperPos();
  Link.println(stopped ? F("Stepper stopped by user.") : F("Stepper done."));
  Link.print(F("Looking "));
  Link.print(stepperDeg(), 1);
  Link.println(F(" deg from straight (+ = up)."));
}

long degToSteps(float deg) {
  return (long)(deg * STEPPER_STEPS_PER_REV / 360.0 + (deg >= 0 ? 0.5 : -0.5));
}

void stepperStraight() {                   // back to the default position
  if (stepperPos == 0) { Link.println(F("Already looking straight.")); return; }
  stepperSteps(-stepperPos);
}

// "m 90", "m -45" (relative), "m a 30" (absolute from straight), "m h" (straight),
// "m z" (this is straight), "m v 8" (speed), "m x" (release)
void handleStepper(const char *in) {
  in++;                                    // skip the 'm'
  while (*in == ' ') in++;
  char c = tolower(*in);

  if (c == 'x') {
    stepperRelease();
    Link.println(F("Stepper released."));
    return;
  }
  if (c == 'h') { stepperStraight(); return; }
  if (c == 'z') {
    stepperPos = 0;
    saveStepperPos();
    Link.println(F("This position is now 'straight' (the default)."));
    return;
  }
  if (c == 'l') {                          // "m l 98": how far from straight the stepper may turn (until restart)
    in++;
    while (*in == ' ') in++;
    if (*in != '\0') {
      float v = constrain(atof(in), 60.0f, 120.0f);
      bool changed = fabs(v - stepperLimitDeg) > 0.5f;
      stepperLimitDeg = v;
      if (!changed) return;                // (the app sends this on every connection: stay quiet if nothing changed)
    }
    Link.print(F("Stepper limit: "));
    Link.print(stepperLimitDeg, 1);
    Link.println(F(" deg from straight, either way."));
    return;
  }
  if (c == 's') {                          // "m s 30": the position counter now says 30 deg from straight (no movement)
    in++;
    while (*in == ' ') in++;
    if (*in == '\0') { Link.println(F("Add the angle, e.g. 'm s 30'.")); return; }
    float d = constrain(atof(in), -stepperLimitDeg, stepperLimitDeg);
    stepperPos = degToSteps(d);
    saveStepperPos();
    Link.print(F("Position set to "));
    Link.print(stepperDeg(), 1);
    Link.println(F(" deg from straight (the stepper did not move)."));
    return;
  }
  if (c == 'a') {
    in++;
    while (*in == ' ') in++;
    if (*in == '\0') {
      Link.print(F("Looking "));
      Link.print(stepperDeg(), 1);
      Link.println(F(" deg from straight. Use e.g. 'm a 30' (up) or 'm a -20' (down)."));
      return;
    }
    float goal = constrain(atof(in), -3600.0f, 3600.0f);
    stepperSteps(degToSteps(goal) - stepperPos);
    return;
  }
  if (c == 'v') {
    in++;
    while (*in == ' ') in++;
    if (*in == '\0') {
      Link.print(F("Stepper speed is "));
      Link.print(stepperRpm);
      Link.println(F(" RPM. Change it with e.g. 'm v 8'."));
      return;
    }
    stepperRpm = constrain((int)atof(in), 1, STEPPER_MAX_RPM);
    Link.print(F("Stepper speed set to "));
    Link.print(stepperRpm);
    Link.println(F(" RPM (saved)."));
    stepper.setSpeed(stepperRpm);
    saveSettings();
    return;
  }
  if (*in == '\0') {
    Link.println(F("Add degrees, e.g. 'm 90' or 'm -90'. Also 'm a 30', 'm h', 'm z', 'm v 8', 'm x'."));
    return;
  }
  float deg = atof(in);
  if (deg == 0) { Link.println(F("Add degrees, e.g. 'm 90' or 'm -90'.")); return; }
  stepperSteps(degToSteps(constrain(deg, -3600.0f, 3600.0f)));
}

// =====================================================================
//  Commands
// =====================================================================
// =====================================================================
//  Wheel diameter
// =====================================================================
void applyDiameter(float value) {
  // Keep the learned stopping distances the same in cm
  float oldCmPerCount = CM_PER_COUNT;
  wheelDiameterCm = value;
  CM_PER_COUNT = (PI * wheelDiameterCm) / COUNTS_PER_REV;
  if (coast1 > 0) coast1 *= oldCmPerCount / CM_PER_COUNT;
  if (coast2 > 0) coast2 *= oldCmPerCount / CM_PER_COUNT;
}

void setDiameter(float value) {
  applyDiameter(value);
  Link.print(F("Wheel diameter set to "));
  Link.print(wheelDiameterCm, 2);
  Link.println(F(" cm (saved)."));
  saveSettings();
}

// =====================================================================
//  HC-SR04 ultrasonic sensor
// =====================================================================
// One reading in cm, or -1 if there was no echo
float readDistanceOnce() {
  digitalWrite(TRIG, LOW);
  delayMicroseconds(2);
  digitalWrite(TRIG, HIGH);
  delayMicroseconds(10);
  digitalWrite(TRIG, LOW);
  unsigned long us = pulseIn(ECHO, HIGH, 30000);   // time out after ~5 m
  if (us == 0) return -1;
  return us * 0.0343 / 2.0;                         // speed of sound, there and back
}

// Median of 15 readings: ignores the odd bad echo. Returns -1 on failure.
float readDistance() {
  float v[15];
  int n = 0;
  for (int i = 0; i < 15; i++) {
    float d = readDistanceOnce();
    if (d > 0) v[n++] = d;
    delay(60);                                      // let echoes die out
  }
  if (n < 8) return -1;
  for (int i = 1; i < n; i++) {                     // sort
    float x = v[i];
    int j = i - 1;
    while (j >= 0 && v[j] > x) { v[j + 1] = v[j]; j--; }
    v[j + 1] = x;
  }
  return v[n / 2];
}

// Median of 5 quick readings (-1 if there are fewer than 3 echoes)
float readDistanceFast() {
  float v[5];
  int n = 0;
  for (int i = 0; i < 5; i++) {
    float d = readDistanceOnce();
    if (d > 0) v[n++] = d;
    delay(50);
  }
  if (n < 3) return -1;
  for (int i = 1; i < n; i++) {
    float x = v[i];
    int j = i - 1;
    while (j >= 0 && v[j] > x) { v[j + 1] = v[j]; j--; }
    v[j + 1] = x;
  }
  return v[n / 2];
}

float det3(float a, float b, float c, float d, float e, float f, float g, float h, float i) {
  return a * (e * i - f * h) - b * (d * i - f * g) + c * (d * h - e * g);
}

// Faces the wall in front squarely (the robot is at most about 20 degrees off). It turns from -20 to +20 degrees
// in 4 degree steps and measures the distance at each step (read from the gyro, so the steps need not be exact).
// The distance is shortest when the robot faces the wall straight on: a parabola fitted to the readings gives that
// direction, the robot turns to it and it becomes 0 degrees.
bool squareToWall() {
  if (!gyroOk) { Link.println(F("Squaring to the wall needs the phone's gyro.")); return false; }
  Link.println(F("--- Facing the wall squarely ---"));
  const int N = 11;
  const float STEP = 4.0, HALF = 20.0;
  float start = totalHeading();
  float hx[N], dy[N];                     // hx: heading from the start in tens of degrees
  int n = 0;
  for (int i = 0; i < N; i++) {
    if (userAbort()) { flushInput(); Link.println(F("Squaring to the wall stopped by user.")); return false; }
    correctHeading(start - HALF + i * STEP, false);
    float d = readDistanceFast();
    if (d > 0) { hx[n] = (totalHeading() - start) / 10.0; dy[n] = d; n++; }
  }
  if (n < 6) {
    Link.println(F("No clear wall found in front (too few echoes). Face a flat wall 35-150 cm away."));
    correctHeading(start, false);
    return false;
  }
  float S1 = 0, S2 = 0, S3 = 0, S4 = 0, T0 = 0, T1 = 0, T2 = 0;
  for (int i = 0; i < n; i++) {
    float u = hx[i], u2 = u * u;
    S1 += u; S2 += u2; S3 += u2 * u; S4 += u2 * u2;
    T0 += dy[i]; T1 += u * dy[i]; T2 += u2 * dy[i];
  }
  float S0 = n;
  float D = det3(S4, S3, S2, S3, S2, S1, S2, S1, S0);
  if (fabs(D) < 0.001) { Link.println(F("Could not fit the wall.")); correctHeading(start, false); return false; }
  float A = det3(T2, S3, S2, T1, S2, S1, T0, S1, S0) / D;
  float B = det3(S4, T2, S2, S3, T1, S1, S2, T0, S0) / D;
  float C = det3(S4, S3, T2, S3, S2, T1, S2, S1, T0) / D;
  float u0 = -B / (2.0 * A);
  if (A < 0.15 || fabs(u0) > 2.2) {
    Link.println(F("The wall is not clearly in front (the shortest distance was not found within 22 deg). Face a flat wall and try again."));
    correctHeading(start, false);
    return false;
  }
  float best = u0 * 10.0;                 // degrees from the start direction
  Link.print(F("Wall is "));
  Link.print(fabs(best), 1);
  Link.print(best > 0 ? F(" deg to the right of straight ahead, ") : F(" deg to the left of straight ahead, "));
  Link.print(C - B * B / (4.0 * A), 1);
  Link.println(F(" cm away. Turning to face it..."));
  correctHeading(start + best, false);
  gyroWait(SETTLE_MS);
  absAngleRaw = 0;
  Link.println(F("Facing the wall squarely = 0 deg."));
  return true;
}

// Drives 'cm' (negative = backward) and returns how far the encoders say
// the robot went, or -1 if the move failed
float calMove(float cm) {
  long target = (long)(fabs(cm) / CM_PER_COUNT);
  int dir = cm > 0 ? 1 : -1;
  if (!moveCounts(target, dir, dir)) return -1;
  delay(300);
  return (count1() + count2()) * dir / 2.0 * CM_PER_COUNT;
}

// Auto-calibrates the wheel diameter against a wall: drives forward and
// and back (it turns around and drives forward), compares the real distance (ultrasonic) with the encoder distance
bool calibrateDiameter() {
  const float MOVE_CM = 20.0;
  Link.println(F("--- Step 1: wheel diameter (ultrasonic) ---"));
  delay(500);

  float d0 = readDistance();
  if (d0 < 0) { Link.println(F("No echo: wheel diameter skipped. Check the sensor and that it faces a wall.")); return false; }
  Link.print(F("Start distance: ")); Link.print(d0, 1); Link.println(F(" cm"));
  if (d0 < 35 || d0 > 150) {
    Link.println(F("Wall must be 35-150 cm away: wheel diameter skipped."));
    return false;
  }

  // Forward
  float enc1 = calMove(MOVE_CM);
  if (enc1 < 0) { Link.println(F("Diameter calibration stopped.")); return false; }
  float d1 = readDistance();
  if (d1 < 0) { Link.println(F("No echo after moving forward. Diameter calibration stopped.")); return false; }

  // Back to the start: the robot only goes forward, so it turns around (it now faces the start point)
  // and drives forward the same distance, then turns around again to face the wall
  Link.println(F("Turning around to go back to the start point..."));
  if (!turnDegrees(180)) { Link.println(F("Diameter calibration stopped.")); return false; }
  float enc2 = calMove(MOVE_CM);
  if (enc2 < 0) { Link.println(F("Diameter calibration stopped.")); return false; }
  Link.println(F("Turning to face the wall again..."));
  if (!turnDegrees(180)) { Link.println(F("Diameter calibration stopped.")); return false; }
  float d2 = readDistance();
  if (d2 < 0) { Link.println(F("No echo after coming back. Diameter calibration stopped.")); return false; }

  float real1 = d0 - d1;
  float real2 = d2 - d1;
  Link.print(F("Forward:  encoders ")); Link.print(enc1, 2);
  Link.print(F(" cm, sensor "));        Link.print(real1, 2); Link.println(F(" cm"));
  Link.print(F("Back:     encoders ")); Link.print(enc2, 2);
  Link.print(F(" cm, sensor "));        Link.print(real2, 2); Link.println(F(" cm"));

  if (enc1 + enc2 <= 0.1) { Link.println(F("The encoders counted no distance. Not changed.")); return false; }
  float ratio = (real1 + real2) / (enc1 + enc2);
  if (ratio < 0.7 || ratio > 1.3) {
    Link.println(F("Results don't make sense (more than 30% off). Not changed."));
    Link.println(F("Make sure the robot drives straight at a flat wall and nothing moves in front of it."));
    return false;
  }
  applyDiameter(wheelDiameterCm * ratio);
  Link.print(F("Wheel diameter: ")); Link.print(wheelDiameterCm, 2); Link.println(F(" cm"));
  return true;
}

// One command for all calibration: wheel diameter first (the track width
// calculation uses it), then track width. Skips a step if its sensor is missing.
void calibrateAll() {
  Link.println(F("=== Calibration ==="));
  Link.println(F("Put the robot on the floor, facing a flat wall 35-150 cm away,"));
  Link.println(F("with room to spin. Starting in 3 seconds (send any key to cancel)..."));
  flushInput();
  unsigned long t = millis();
  while (millis() - t < 3000) {
    if (userAbort()) { flushInput(); Link.println(F("Calibration cancelled.")); return; }
  }

  // The direction the robot faces now (towards the wall) becomes 0 degrees.
  // The robot turns around and drives forward to come back (it never drives backward).
  if (gyroOk) {
    Link.println(F("Keep the robot still..."));
    absAngleRaw = 0;
    if (!squareToWall()) {
      if (userStopped) { brake(); Link.println(F("Calibration stopped.")); return; }
      Link.println(F("Could not square up to the wall: the direction it faces now is 0 deg."));
    }
  }

  obstacleSuspended = true;                 // the wall test drives close to the wall
  bool diaOk   = calibrateDiameter();
  obstacleSuspended = false;
  if (userStopped) { brake(); Link.println(F("Calibration stopped.")); if (diaOk) saveSettings(); return; }
  bool widthOk = calibrateTrackWidth();
  if (userStopped) { brake(); Link.println(F("Calibration stopped.")); if (diaOk) saveSettings(); return; }

  if (gyroOk) {                               // back to the starting direction: facing the wall squarely
    Link.println(F("Back to 0 deg (facing the wall)..."));
    correctHeading(0, false);
  }

  Link.println(F("=== Calibration done ==="));
  Link.print(F("  Wheel diameter: ")); Link.print(wheelDiameterCm, 2);
  Link.println(diaOk ? F(" cm  (calibrated)") : F(" cm  (not changed)"));
  Link.print(F("  Track width:    ")); Link.print(trackWidthCm, 2);
  Link.println(widthOk ? F(" cm  (calibrated)") : F(" cm  (not changed)"));
  if (diaOk || widthOk) {
    saveSettings();
    Link.println(F("Saved: these are loaded again every time the board starts."));
  }
}

// =====================================================================
//  Align: face an absolute direction
// =====================================================================
// target < -900 means "the closest axis" (0, 90, 180 or 270 degrees)
void alignTo(float target) {
  if (!gyroOk) {
    Link.println(F("Aligning needs the phone's gyro: connect the Serial Terminal app."));
    return;
  }
  float h = absHeading();
  float goal = (target < -900) ? round(h / 90.0) * 90.0 : target;
  float diff = wrap180(goal - h);          // shortest way round

  Link.print(F("Facing ")); Link.print(h, 1);
  Link.print(F(" deg, turning to ")); Link.print(wrap180(goal), 0);
  Link.println(F(" deg"));

  correctHeading(totalHeading() + diff, false);
  Link.print(F("Now facing ")); Link.print(absHeading(), 1);
  Link.println(F(" deg"));
}

void printHelp() {
  Link.println(F("Commands:"));
  Link.println(F("  f 30   forward 30 cm"));
  Link.println(F("  b 25   turn around, then forward 25 cm   b f 25  straight backward 25 cm (forced)"));
  Link.println(F("  l 90   turn left 90 deg    r 90   turn right 90 deg"));
  Link.println(F("  1 120  motor 1 speed       2 80  motor 2 speed"));
  Link.println(F("  0      stop                e      encoder check"));
  Link.println(F("  s      sleep / wake        h      this list"));
  Link.println(F("  w 13.8 set track width     w      show track width"));
  Link.println(F("  d 6.05 set wheel diameter  d      show wheel diameter"));
  Link.println(F("  u      ultrasonic reading  c      calibrate everything"));
  Link.println(F("  z      this direction = 0  a      align to closest axis"));
  Link.println(F("  a 45   face 45 degrees"));
  Link.println(F("  q      face the wall in front squarely (that becomes 0 deg)"));
  Link.println(F("  v 30   drive speed (cm/s)  v      show drive speed"));
  Link.println(F("  o 20   obstacle stop (cm)  o 0    obstacle stop off"));
  Link.println(F("  x      hole sensors (VL53L0X): show them (x 0 stop off, x 1 on)"));
  Link.println(F("  j 60 70  hole limits in mm, left and right (j 60 = both, j = show)"));
  Link.println(F("  j a    measure the floor now and at every power-on: limits = average + margin (j a 30 = 30 mm margin)"));
  Link.println(F("  g      toggle auto-adjust after moves (g 1 on, g 0 off, g 2 show)"));
  Link.println(F("  k      forget saved settings"));
  Link.println(F("  m 90   stepper 90 deg      m -90  stepper backward"));
  Link.println(F("  m v 8  stepper RPM (1-15)  m x    release stepper"));
  Link.println(F("  m a 30 look 30 deg up      m h    look straight (default)"));
  Link.println(F("  m z    this is straight"));
  Link.println(F("  m s 30 set the position counter to 30 deg (no movement)"));
  Link.println(F("  m l 98 stepper limit in deg from straight (the app sets it); m l shows it"));
  Link.println(F("  p 60 20 8  straight-driving PID (P I D)   p  show it"));
}

// Reads the number after the command letter; returns false if there is none
bool getNumber(const char *s, float &out) {
  s++;                                     // skip the letter
  while (*s == ' ') s++;
  if (*s == '\0') return false;
  out = atof(s);
  return true;
}

void handleCommand(const char *in) {
  userStopped = false;
  while (*in == ' ') in++;
  char c = tolower(in[0]);
  float value = 0;
  bool hasValue = getNumber(in, value);

  if (!awake && c != 's' && c != 'h' && c != 'w' && c != 'd' && c != 'u' && c != 'z' && c != 'm' && c != 'v' && c != 'k' && c != 'o' && c != 'y' && c != 'g' && c != 'x' && c != 'j' && c != '0') {
    Link.println(F("Driver is asleep. Send 's' to wake it."));
    return;
  }

  switch (c) {
    case 'b': {                                // "b 25": turn around 180 degrees, then forward 25 cm.  "b f 25": straight backward 25 cm (forced, no turn)
      const char *bq = in + 1;
      while (*bq == ' ') bq++;
      bool force = (*bq == 'f' || *bq == 'F');
      if (force) bq++;
      char *be;
      float d = strtod(bq, &be);
      if (be == bq || d <= 0) {
        Link.println(F("Add a distance: 'b 25' turns around 180 deg, then drives forward 25 cm. 'b f 25' drives straight backward 25 cm without turning."));
        return;
      }
      if (force) {
        driveDistance(-d);                     // straight backward, no hole or obstacle stop (no sensors behind the robot)
      } else {
        Link.println(F("Turning around, then forward..."));
        if (turnDegrees(180)) driveDistance(d);
      }
      break;
    }

    case 'f':
    case 'l':
    case 'r':
      if (!hasValue || value <= 0) {
        Link.println(F("Add a positive number, e.g. 'f 30' or 'r 90'."));
        return;
      }
      if (c == 'f') driveDistance(value);
      if (c == 'r') turnDegrees(value);
      if (c == 'l') turnDegrees(-value);
      break;

    case '1':
    case '2':
      if (!hasValue) {
        Link.println(F("Add a speed, e.g. '1 120' or '2 80'."));
        return;
      }
      if (value < 0) { value = 0; Link.println(F("The robot only goes forward: a negative speed is set to 0.")); }
      if (c == '1') setSpeeds((int)value, speed2);
      else          setSpeeds(speed1, (int)value);
      Link.print(F("Motor 1: ")); Link.print(speed1);
      Link.print(F("   Motor 2: ")); Link.println(speed2);
      break;

    case '0':                                  // STOP everything: any running move, turn, calibration or stepper job ends
      setSpeeds(0, 0);
      brake();
      stepperRelease();
      flushInput();                            // forget commands that were waiting
      Link.println(F("Stopped everything."));
      break;

    case 'e':
      encoderCheck();
      break;

    case 'z':
      if (!gyroOk) { Link.println(F("No gyro found.")); break; }
      absAngleRaw = 0;
      Link.println(F("This direction is now 0 deg."));
      break;

    case 'a':
      alignTo(hasValue ? value : -999);
      break;

    case 'u': {
      float d = readDistance();
      if (d < 0) Link.println(F("No echo: check the wiring, or nothing within range."));
      else { Link.print(F("Distance: ")); Link.print(d, 1); Link.println(F(" cm")); }
      break;
    }

    case 'c':
      calibrateAll();
      break;

    case 'q':                                  // face the wall in front squarely: that direction becomes 0 deg
      squareToWall();
      break;

    case 'd':
      if (hasValue) {
        if (value < 2 || value > 20) {
          Link.println(F("Wheel diameter must be between 2 and 20 cm."));
          return;
        }
        setDiameter(value);
      } else {
        Link.print(F("Wheel diameter is "));
        Link.print(wheelDiameterCm, 2);
        Link.println(F(" cm. Change it with e.g. 'd 6.05'."));
      }
      break;

    case 'w':
      if (hasValue) {
        if (value < 5 || value > 40) {
          Link.println(F("Track width must be between 5 and 40 cm."));
          return;
        }
        trackWidthCm = value;
        Link.print(F("Track width set to "));
        Link.print(trackWidthCm, 2);
        Link.println(F(" cm (saved)."));
        saveSettings();
      } else {
        Link.print(F("Track width is "));
        Link.print(trackWidthCm, 2);
        Link.println(F(" cm. Change it with e.g. 'w 13.8'."));
      }
      break;

    case 'k':
      forgetSettings();
      break;

    case 'y': {                          // the app sends back what it saved: y <turn deg> <left cm> <right cm>
      char *e;
      float t = strtod(in + 1, &e);
      float a = strtod(e, &e);
      float b = strtod(e, &e);
      if (t >= 0 && t <= 30 && a >= -1 && a <= 8 && b >= -1 && b <= 8) {
        turnCoast = t;
        coast1 = a < 0 ? -1 : a / CM_PER_COUNT;
        coast2 = b < 0 ? -1 : b / CM_PER_COUNT;
        savedTurn = t; savedC1 = a; savedC2 = b;
        Link.println(F("Learned braking values loaded from the app."));
      } else {
        Link.println(F("Usage: y <turn deg> <left cm> <right cm> (the app sends this itself)."));
      }
      break;
    }

    case 'g':
      if (hasValue && value == 2) {            // "g 2": only report (the app asks after connecting)
      } else {
        bool before = autoAdjust;
        if (hasValue) autoAdjust = (value != 0);
        else autoAdjust = !autoAdjust;
        if (autoAdjust != before) saveAdjust();
      }
      Link.println(autoAdjust ? F("Auto-adjust ON: the heading is corrected after each move (saved).")
                                : F("Auto-adjust OFF: no correction after moves (saved). 'a' still aligns."));
      break;

    case 'o':
      if (hasValue) {
        stopCm = constrain(value, 0.0f, 200.0f);
        if (stopCm > 0 && stopCm < 3) stopCm = 3;
        if (stopCm > 0) { Link.print(F("Obstacle stop distance set to ")); Link.print(stopCm, 0); Link.println(F(" cm (saved).")); }
        else Link.println(F("Obstacle stop is off (saved)."));
        saveSettings();
      } else if (stopCm > 0) {
        Link.print(F("Obstacle stop distance is ")); Link.print(stopCm, 0);
        Link.println(F(" cm. Change it with e.g. 'o 20' ('o 0' = off)."));
      } else {
        Link.println(F("Obstacle stop is off. Turn it on with e.g. 'o 15'."));
      }
      break;

    case 'j': {                                // hole limits in mm: "j" shows, "j 60" both, "j 60 70" left then right
      const char *jq = in + 1;
      while (*jq == ' ') jq++;
      if (*jq == 'a' || *jq == 'A') {          // "j a" or "j a 30": average the floor for 1 s, limit = average + margin (mm)
        long margin = holeMargin;                // the saved margin, unless a number follows
        char *ae;
        long m = strtol(jq + 1, &ae, 10);
        if (ae != jq + 1) margin = constrain(m, 0, 250);
        if (holeAverage(margin, true)) {
          holeAuto = true;
          holeMargin = margin;
          saveAdjust();
          Link.print(F("Auto limits are ON (saved): measured again at every power-on, with the robot over the floor. Margin "));
          Link.print(holeMargin);
          Link.println(F(" mm."));
        }
        break;
      }
      char *je;
      long t1 = strtol(jq, &je, 10);
      if (je != jq) {
        jq = je;
        long t2 = strtol(jq, &je, 10);
        if (je == jq) t2 = t1;
        holeThr[0] = constrain(t1, 1, 2000);
        holeThr[1] = constrain(t2, 1, 2000);
        holeAuto = false;                        // typing the limits yourself turns the automatic measuring off
        saveAdjust();
        Link.print(F("Hole limits (saved, auto limits OFF): "));
      } else {
        Link.print(F("Hole limits: "));
      }
      Link.print(F("left "));
      Link.print(holeThr[0]);
      Link.print(F(" mm, right "));
      Link.print(holeThr[1]);
      Link.println(F(" mm. A reading above the limit = no floor."));
      Link.println(holeAuto ? F("Auto limits are ON (average floor + margin, measured at every power-on). 'j 60 70' = set them yourself.")
                            : F("Auto limits are OFF. 'j a' = measure the floor now and measure it at every power-on."));
      break;
    }

    case 'x': {                                // hole sensors: "x" shows them, "x 0" off, "x 1" on, "x r" restarts them
      { const char *xq = in + 1; while (*xq == ' ') xq++;
        if (*xq == 'r' || *xq == 'R') { tofStart(); Link.println(F("Hole sensors restarted.")); } }
      if (hasValue) {
        bool wasOn = holeStop;
        holeStop = (value != 0);
        saveAdjust();
        if (holeStop && !wasOn) tofStart();          // wake the sensors
        if (!holeStop) tofSleep();                   // switch the sensors off
        Link.println(holeStop ? F("Hole stop is ON, sensors on (saved).") : F("Hole stop is OFF, sensors switched off (saved)."));
      }
      if (!holeStop && !tofOk[0] && !tofOk[1]) { Link.println(F("Hole sensors are switched off. Send 'x 1' to switch them on.")); break; }
      holeWarmup();
      for (int i = 0; i < 2; i++) {
        Link.print(i == 0 ? F("Hole sensor left:  ") : F("Hole sensor right: "));
        if (!tofOk[i]) { Link.println(F("NOT FOUND (check the wiring, the XSHUT wire and the library)")); continue; }
        if (millis() - tofAt[i] > 250) { Link.println(F("not answering")); continue; }
        Link.print(tofMm[i]);
        Link.print(F(" mm  "));
        Link.print(tofMm[i] > holeThr[i] ? F("NO FLOOR") : F("floor"));
        Link.print(F("   (limit "));
        Link.print(holeThr[i]);
        Link.println(F(" mm)"));
      }
      if (!hasValue) Link.println(holeStop ? F("Hole stop is on. ('x 0' = off)") : F("Hole stop is off. ('x 1' = on)"));
      break;
    }

    case 'v':
      if (hasValue) {
        cruiseCms = constrain(value, CRUISE_MIN, CRUISE_MAX);
        Link.print(F("Drive speed set to "));
        Link.print(cruiseCms, 1);
        Link.println(F(" cm/s (saved)."));
        saveSettings();
      } else {
        Link.print(F("Drive speed is "));
        Link.print(cruiseCms, 1);
        Link.println(F(" cm/s. Change it with e.g. 'v 30' (5-60)."));
      }
      break;

    case 'm':
      handleStepper(in);
      break;

    case 'p': {                                // straight-driving PID: "p" shows, "p 60 20 8" sets P I D
      const char *q = in + 1;
      char *e;
      float kp = strtod(q, &e);
      if (e != q) {
        q = e;
        float ki = strtod(q, &e);
        if (e != q) {
          q = e;
          float kd = strtod(q, &e);
          if (e != q) {
            headKp = constrain(kp, 0.0f, 400.0f);
            headKi = constrain(ki, 0.0f, 200.0f);
            headKd = constrain(kd, 0.0f, 100.0f);
            Link.println(F("Straight-driving PID set (until restart)."));
          } else Link.println(F("Give all three numbers, e.g. 'p 60 20 8'."));
        } else Link.println(F("Give all three numbers, e.g. 'p 60 20 8'."));
      }
      Link.print(F("Straight-driving PID:  P ")); Link.print(headKp, 1);
      Link.print(F("   I ")); Link.print(headKi, 1);
      Link.print(F("   D ")); Link.println(headKd, 1);
      break;
    }

    case 's':
      awake = !awake;
      if (!awake) setSpeeds(0, 0);
      digitalWrite(STBY, awake ? HIGH : LOW);
      Link.println(awake ? F("Driver awake.") : F("Driver asleep."));
      break;

    case 'h':
    case '?':
      printHelp();
      break;

    default:
      Link.print(F("Unknown command: "));
      Link.println(in);
      printHelp();
  }
}

// =====================================================================
//  Setup / loop
// =====================================================================
void setup() {
  Link.begin();

  Link.println(F("Gyro: waiting for the phone (connect the Serial Terminal app)."));

  pinMode(STBY, OUTPUT);
  digitalWrite(STBY, HIGH);                // wake the DRV8833
  pinMode(AIN1, OUTPUT); pinMode(AIN2, OUTPUT);
  pinMode(BIN1, OUTPUT); pinMode(BIN2, OUTPUT);

  pinMode(TRIG, OUTPUT);
  digitalWrite(TRIG, LOW);
  pinMode(ECHO, INPUT);

  tofStart();

  pinMode(ENC1_A, INPUT_PULLUP); pinMode(ENC1_B, INPUT_PULLUP);
  pinMode(ENC2_A, INPUT_PULLUP); pinMode(ENC2_B, INPUT_PULLUP);
  attachInterrupt(digitalPinToInterrupt(ENC1_A), isr1, CHANGE);
  attachInterrupt(digitalPinToInterrupt(ENC2_A), isr2, CHANGE);

  setSpeeds(0, 0);

  if (loadSettings()) {
    Link.println(F("Loaded saved settings:"));
    Link.print(F("  wheel diameter ")); Link.print(wheelDiameterCm, 2);
    Link.print(F(" cm, track width ")); Link.print(trackWidthCm, 2);
    Link.print(F(" cm, drive speed ")); Link.print(cruiseCms, 1);
    Link.print(F(" cm/s, stepper ")); Link.print(stepperRpm);
    Link.print(F(" RPM, obstacle stop "));
    if (stopCm > 0) { Link.print(stopCm, 0); Link.println(F(" cm")); }
    else Link.println(F("off"));
  }
  stepper.setSpeed(stepperRpm);
  stepperRelease();                         // start with the coils off
  loadAdjust();
  loadGyroSign();
  if (!holeStop) tofSleep();                       // hole stop was left off: keep the sensors switched off
  else if (holeAuto) holeAverage(holeMargin, false);   // limits = average floor distance + margin (the robot must be over the floor)
  loadStepperPos();
  if (AUTO_STRAIGHT_AT_STARTUP && stepperPos != 0) {
    Link.println(F("Returning the phone to the straight position..."));
    stepperStraight();
  }

  Link.println(F("Distance drive ready."));
  printHelp();
}

void loop() {
  gyroUpdate();                 // keep track of the heading all the time
  if (speed1 > 0 && speed2 > 0) {           // manual forward drive ('1' and '2' commands)
    float oc;
    if (obstacleCheck(&oc)) { brake(); reportObstacle(oc); }
    int hs;
    if (holeCheck(&hs)) { brake(); reportHole(hs, true); holeBackOff(); }
  }
  if (readLine()) {
    handleCommand(buf);
  }
}
