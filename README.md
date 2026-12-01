\# AirGlide – A BLE Gesture-Control Device



\*\*Developer:\*\* Collins Kipkorir  

\*\*Project Type:\*\* Hardware and Software Integration  

\*\*Development Status:\*\* In Progress



\## 1. Project Overview



AirGlide is a Bluetooth Low Energy (BLE) gesture-control device designed to enable hands-free interaction with a smartphone through simple hand gestures.



The system uses a gesture recognition sensor connected to an ESP32 microcontroller to detect directional hand movements. These gestures are translated into commands and transmitted wirelessly to an Android companion application using BLE.



AirGlide is intended for situations where conventional touchscreen interaction is inconvenient, including environments where users have occupied hands or limited ease of hand movement.



Potential applications include motorcycle riding, mechanical work, cooking, household activities, and everyday smartphone interaction.



\## 2. Project Objectives



\- Develop a gesture-based input system using an ESP32 microcontroller.

\- Detect and interpret directional hand gestures.

\- Establish wireless communication between the hardware and an Android smartphone.

\- Develop an Android application capable of processing gesture commands.

\- Demonstrate hands-free smartphone interaction through gesture recognition.



\## 3. System Architecture



AirGlide consists of two main components:



\### A. Hardware and Firmware



The hardware component uses an ESP32 microcontroller and an APDS-9960 gesture recognition sensor.



The firmware is developed using Arduino IDE and handles gesture detection, command interpretation, and Bluetooth Low Energy communication.



\### B. Android Companion Application



The Android application is developed using Kotlin in Android Studio.



It receives commands from the AirGlide device through BLE and performs supported smartphone functions.



\## 4. Gesture Controls



The current gesture-control implementation includes:



| Gesture | Function |

|---|---|

| Right | Answer incoming calls |

| Left | Reject or end calls |

| Up | Increase volume |

| Down | Decrease volume |



The application also incorporates call-priority handling and media-control functionality.



\## 5. Technologies Used



\*\*Hardware\*\*

\- ESP32 microcontroller

\- APDS-9960 gesture recognition sensor



\*\*Software\*\*

\- Arduino IDE

\- C++

\- Android Studio

\- Kotlin

\- Bluetooth Low Energy (BLE)

\- Android SDK



\## 6. Testing and Implementation



The Android companion application has been implemented and tested on multiple Android devices, including a Redmi Note 14 and an iTel smartphone running Android 15.



Testing confirmed successful application installation and operation across both devices, including the implemented smartphone interaction features.



The hardware and firmware integration remains under development as the project progresses towards a complete physical prototype.



\## 7. Repository Structure



```text

AirGlide/

│

├── Arduino-Firmware/

│   └── AirGlide\_pass\_plus\_back\_v1.ino

│

├── Android-App/

│   └── Android Studio Project Files

│

└── README.md

```



\## 8. Development Status



AirGlide is an ongoing hardware and software integration project. The Android companion application has undergone implementation and cross-device testing, while further hardware integration, physical prototyping, and system refinement remain part of the development process.



\## 9. Developer



\*\*Collins Kipkorir\*\*



Project: AirGlide – A BLE Gesture-Control Device

