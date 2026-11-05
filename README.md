# PhoneDialer 📞

An accessible native Android default phone dialer application built with **Kotlin**, **Jetpack / AndroidX**, and **Android Telecom Framework**. 

PhoneDialer is designed with a focus on accessibility, voice interaction, intelligent contact searching, dual-SIM support, and emergency calling capabilities.

---

## ✨ Features

- **Full InCallService Integration**: Acts as an Android default dialer (`RoleManager.ROLE_DIALER`) handling active call management, incoming call UI, lock-screen overlays, and DTMF keypads.
- **Voice & TTS Integration**: Built-in TextToSpeech (TTS) engine and inter-app broadcast system (`com.example.interactive`) offering spoken feedback for screen states, dialing, searching, and incoming caller announcements.
- **T9 & Fuzzy Contact Search**: Tokenized search algorithm matching partial name initials (e.g., `"ar n"` → *"Aryavrat Narayan"*), full names, and phone numbers.
- **Dual-SIM & Audio Endpoint Control**: Support for multi-SIM calling and dynamic audio routing (Earphone, Speaker, Bluetooth, Wired Headset) utilizing API 34+ `CallEndpoint` and legacy Telecom routes.
- **SOS Emergency Calling**: Dedicated emergency dialer with persistent contact and default SIM configuration.
- **Contacts & Call History Management**: Full CRUD operations for contacts and call history integration via system ContentProviders.

---

## 🛠️ Tech Stack & Architecture

- **Language**: Kotlin
- **Min SDK**: 26 (Android 8.0) | **Target SDK**: 36 (Android 16)
- **UI Architecture**: AndroidX AppCompat, Material Design, ConstraintLayout, RecyclerView
- **Telephony & System**: `InCallService`, `TelecomManager`, `SubscriptionManager`, `AccountManager`
- **Speech**: `TextToSpeech`, `UtteranceProgressListener`
- **Data Persistence**: Android System `ContentResolver` (`ContactsContract`, `CallLog`) & `SharedPreferences`

---

## 🔒 Permissions Used

| Permission | Purpose |
| :--- | :--- |
| `CALL_PHONE` | Direct dialing and placing calls |
| `READ_PHONE_STATE` | Phone state and carrier / SIM detection |
| `READ_CONTACTS` / `WRITE_CONTACTS` | Contact list loading and contact management |
| `READ_CALL_LOG` / `WRITE_CALL_LOG` | Call history listing and entry management |
| `BIND_INCALL_SERVICE` | Operating as the primary in-call UI |
| `USE_FULL_SCREEN_INTENT` | Lock-screen incoming call display |
| `POST_NOTIFICATIONS` | Ongoing active call notifications |

---

## 🚀 Getting Started

### Prerequisites
- Android Studio Ladybug (2024.2.1) or newer
- JDK 11 or higher
- Android SDK 36

### Build & Run
1. **Clone the repository**:
   ```bash
   git clone https://github.com/your-username/PhoneDialer.git
   cd PhoneDialer
   ```
2. **Open in Android Studio**:
   Open the root directory in Android Studio and perform a Gradle Sync.
3. **Build the Debug APK**:
   ```bash
   ./gradlew assembleDebug
   ```
4. **Set as Default Dialer**:
   When launched for the first time, grant the requested permissions and accept the default dialer role prompt.

---

## 📄 License

This project is open source and available under the [MIT License](LICENSE).
