#include <Wire.h>
#include <BLEDevice.h>
#include <BLEServer.h>
#include <BLEUtils.h>
#include <BLE2902.h>
#include <SparkFun_APDS9960.h>

#define SERVICE_UUID      "6e4a1d10-7c3b-4f6a-9a21-3d5e8b9c0a11"
#define COMMAND_CHAR_UUID "6e4a1d11-7c3b-4f6a-9a21-3d5e8b9c0a11"

// Letters sent for each gesture.
const char LETTER_FOR_UP    = 'U';
const char LETTER_FOR_DOWN  = 'D';
const char LETTER_FOR_LEFT  = 'L';
const char LETTER_FOR_RIGHT = 'R';
const char LETTER_FOR_BACK  = 'B';

// Sensor strength.
const uint8_t GESTURE_GAIN = GGAIN_1X;
const uint8_t GESTURE_LED  = LED_DRIVE_12_5MA;

// Ignore new gestures for this long after one is sent (milliseconds).
const unsigned long COOLDOWN_MS = 400;

// Hold your palm over the sensor at least this long, then take it away,
// to send Back (milliseconds). Raise it if Back triggers by accident.
const unsigned long HOLD_MS = 1200;

// Print the "hand closeness" number every 2 seconds (for testing).
const bool SHOW_CLOSENESS = true;

SparkFun_APDS9960 apds = SparkFun_APDS9960();
BLECharacteristic *commandChar;
bool sensorOk = false;
unsigned long lastGestureTime = 0;
unsigned long lastBeat = 0;

class ServerCallbacks : public BLEServerCallbacks {
  void onConnect(BLEServer *server) {
    Serial.println("Phone connected");
  }
  void onDisconnect(BLEServer *server) {
    Serial.println("Phone disconnected");
    server->startAdvertising();
  }
};

void sendCommand(char c) {
  commandChar->setValue((uint8_t *)&c, 1);
  commandChar->notify();
  Serial.print("Sent: ");
  Serial.println(c);
}

void setup() {
  Serial.begin(115200);
  delay(1000);
  Wire.begin();

  if (apds.init() && apds.enableGestureSensor(false)) {
    apds.setGestureGain(GESTURE_GAIN);
    apds.setGestureLEDDrive(GESTURE_LED);
    sensorOk = true;
    Serial.println("Sensor ready.");
  } else {
    Serial.println("Sensor NOT ready. Typing still works.");
  }

  BLEDevice::init("AirGlide");
  BLEServer *server = BLEDevice::createServer();
  server->setCallbacks(new ServerCallbacks());
  BLEService *service = server->createService(SERVICE_UUID);
  commandChar = service->createCharacteristic(
    COMMAND_CHAR_UUID, BLECharacteristic::PROPERTY_NOTIFY);
  commandChar->addDescriptor(new BLE2902());
  service->start();

  BLEAdvertising *adv = BLEDevice::getAdvertising();
  adv->addServiceUUID(SERVICE_UUID);
  adv->setScanResponse(true);
  BLEDevice::startAdvertising();

  Serial.println("AirGlide is visible. Swipe, hold your palm, or type 1-6 / U D L R B.");
}

void loop() {
  // Typing in the Serial Monitor still works, for testing.
  if (Serial.available()) {
    char c = Serial.read();
    if (c >= 'a' && c <= 'z') c = c - 32;
    if ((c >= '1' && c <= '6') || c == 'U' || c == 'D' || c == 'L' ||
        c == 'R' || c == 'B') {
      sendCommand(c);
    }
  }

  // Real gestures from the sensor.
  if (sensorOk && apds.isGestureAvailable()) {
    unsigned long startedAt = millis();
    int gesture = apds.readGesture();
    unsigned long duration = millis() - startedAt;
    char letter = 0;

    switch (gesture) {
      case DIR_UP:    Serial.println("Swipe seen: UP");    letter = LETTER_FOR_UP;    break;
      case DIR_DOWN:  Serial.println("Swipe seen: DOWN");  letter = LETTER_FOR_DOWN;  break;
      case DIR_LEFT:  Serial.println("Swipe seen: LEFT");  letter = LETTER_FOR_LEFT;  break;
      case DIR_RIGHT: Serial.println("Swipe seen: RIGHT"); letter = LETTER_FOR_RIGHT; break;
      default:
        if (duration >= HOLD_MS) {
          Serial.print("Palm hold seen (");
          Serial.print(duration);
          Serial.println(" ms)");
          letter = LETTER_FOR_BACK;
        } else {
          Serial.println("Unclear swipe, ignored.");
        }
        break;
    }

    if (letter != 0 && millis() - lastGestureTime > COOLDOWN_MS) {
      lastGestureTime = millis();
      sendCommand(letter);
    }
  }

  // Closeness number, to check the sensor's idle reading.
  if (SHOW_CLOSENESS && sensorOk && millis() - lastBeat > 2000) {
    lastBeat = millis();
    uint8_t prox = 0;
    if (apds.readProximity(prox)) {
      Serial.print("Hand closeness = ");
      Serial.println(prox);
    }
  }
}