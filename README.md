# 🫀 CardioScope — Smart Digital Stethoscope Telemedicine System

> A low-cost, smartphone-based digital stethoscope platform for real-time heart sound capture, AI-powered phonocardiogram (PCG) analysis, and remote doctor consultation via live video call.

---

## 📌 Project Overview

CardioScope transforms a standard Android smartphone into a clinical-grade digital stethoscope by combining:
- A **MAONO AU-400 lavalier microphone** connected via 3.5mm TRRS jack to capture heart sounds
- A **custom C++ DSP pipeline** (bandpass filter + amplifier) running at native speed via JNI
- An **AI inference backend** (ResNet18 trained on PhysioNet PCG data) for automated cardiac screening
- A **LiveKit-based real-time video call** so patients can consult doctors while sharing their heart sounds

The system is designed for low-resource settings where access to traditional stethoscopes and cardiologists is limited.

---

## 🏗️ System Architecture

```
┌─────────────────────────────────────────────────────────┐
│                    PATIENT ANDROID APP                   │
│  Mic (MAONO AU-400) → C++ DSP → Record WAV / Live Call  │
└────────────────┬───────────────────────┬────────────────┘
                 │ WAV Upload            │ LiveKit WebRTC
                 ▼                       ▼
┌────────────────────────┐   ┌──────────────────────────┐
│  Node.js Token Server  │   │   LiveKit Media Server   │
│  (AWS EC2 Port 3000)   │   │   (AWS EC2 Port 7880)    │
└────────────┬───────────┘   └──────────────────────────┘
             │ POST /analyze
             ▼
┌────────────────────────┐
│  Flask AI Server       │
│  ResNet18 Inference    │
│  (AWS EC2 Port 5001)   │
│  Output: Normal / AS   │
└────────────────────────┘
```

---

## ✨ Key Features

### 📱 Android App
| Feature | Details |
|---|---|
| **Live Stethoscope** | Real-time mic → DSP → earphone monitoring |
| **Record & Store** | WAV recordings saved locally on device |
| **AI Analysis** | Upload recording → get Normal/Abnormal result |
| **Video Call** | Patient ↔ Doctor live consultation via LiveKit |
| **Speaker Toggle** | Switch between earpiece and loudspeaker mid-call |
| **Waveform Visualizer** | Real-time PCG amplitude display |

### 🔬 Custom C++ DSP Engine (Oboe + JNI)
- **DC Blocker** — removes mic bias and ultraslow drift
- **8th-order Butterworth High-Pass** @ 50 Hz — rejects body rumble & breathing
- **8th-order Butterworth Low-Pass** @ 250 Hz — isolates cardiac frequency band
- **RMS Noise Gate** — suppresses background hiss between heartbeats (-55 dBFS threshold)
- **Per-sample Gain Smoothing** — 4.2× amplification with click-free ramping
- **Soft Clipper (Padé tanh)** — prevents digital clipping at 0.97 knee

### 🤖 AI Backend
- **Model**: ResNet18 fine-tuned on PhysioNet Challenge 2016 PCG dataset
- **Input**: 64-band Mel spectrogram (0–500 Hz, 4000 Hz sample rate)
- **Output**: Binary classification — `Normal` / `Aortic Stenosis (AS)`
- **Deployment**: Flask on AWS EC2

---

## 📂 Repository Structure

```
MicFilter/
├── app/
│   ├── src/main/
│   │   ├── cpp/                    # Native C++ DSP
│   │   │   ├── AudioEngine.cpp     # Oboe I/O (Exclusive mode, Unprocessed preset)
│   │   │   ├── AudioEngine.h
│   │   │   ├── DspProcessor.cpp    # DSP chain: DC→HP→LP→Gate→Gain→Clip
│   │   │   ├── DspProcessor.h
│   │   │   ├── main.cpp            # JNI bridge
│   │   │   └── CMakeLists.txt
│   │   ├── java/com/micfilter/app/
│   │   │   ├── MainActivity.kt         # Listen Live + Record screen
│   │   │   ├── CallDoctorActivity.kt   # Patient video call
│   │   │   ├── DoctorCallActivity.kt   # Doctor video call
│   │   │   ├── DoctorDashboardActivity.kt
│   │   │   ├── RecordingsActivity.kt   # View/play stored recordings
│   │   │   ├── LoginActivity.kt
│   │   │   ├── ServerConfig.kt         # Centralized server URLs
│   │   │   └── VisualizerView.kt       # Real-time waveform view
│   │   └── res/layout/             # XML layouts
│   └── build.gradle
├── livekit-token-server/
│   └── server.js                   # Node.js: token gen + WAV upload + call mgmt
└── README.md
```

---

## 🛠️ Tech Stack

| Layer | Technology |
|---|---|
| Android App | Kotlin + Jetpack (AppCompat, ConstraintLayout, RecyclerView) |
| Audio I/O | [Oboe](https://github.com/google/oboe) (Exclusive mode, Unprocessed preset) |
| DSP | Custom C++17 IIR biquad cascade (JNI via NDK) |
| Video Call | [LiveKit Android SDK](https://github.com/livekit/client-sdk-android) |
| Token Server | Node.js + Express |
| AI Inference | Python Flask + PyTorch (ResNet18) |
| Cloud | AWS EC2 (Amazon Linux 2023) |
| Build | Gradle + CMake 3.22 |

---

## 🚀 Getting Started

### Prerequisites
- Android Studio (Hedgehog or newer)
- Android NDK (r25+)
- CMake 3.22+
- A physical Android device (API 24+)
- MAONO AU-400 lavalier mic (or any TRRS 3.5mm mono mic)

### Build & Run

```bash
# Clone the repo
git clone https://github.com/rohanBadve-cyber/cardioscope.git
cd cardioscope/MicFilter

# Open in Android Studio and sync Gradle
# OR build from command line:
./gradlew assembleDebug

# Install on connected device
adb install app/build/outputs/apk/debug/app-debug.apk
```

### Server Setup

```bash
# Token server (Node.js)
cd livekit-token-server
npm install
LIVEKIT_API_KEY=your_key LIVEKIT_API_SECRET=your_secret node server.js

# AI inference server
pip install flask torch torchaudio librosa
python ai_server.py
```

---

## 📡 API Endpoints (Token Server)

| Method | Endpoint | Description |
|---|---|---|
| POST | `/token` | Generate LiveKit room token |
| POST | `/call/initiate` | Notify doctor of incoming call |
| POST | `/call/end` | End a call session |
| POST | `/upload` | Upload WAV for AI analysis |
| DELETE | `/recordings/:id` | Delete a stored recording |

---

## 🔬 DSP Parameters (Locked)

| Parameter | Value | Reason |
|---|---|---|
| High-Pass cutoff | 50 Hz | Remove body rumble, breathing artifacts |
| Low-Pass cutoff | 250 Hz | Isolate S1/S2 cardiac sounds |
| Amplifier gain | 4.2× (+12.5 dB) | Compensate for lavalier mic sensitivity |
| Noise gate threshold | −55 dBFS | Suppress inter-beat silence hiss |
| Soft clip knee | 0.97 | Preserve dynamic range of quiet heart sounds |
| Oboe mode | Exclusive + Unprocessed | Bypass Android AGC/noise suppression |

---

## 📊 Dataset Collection

Heart sound recordings were collected from volunteer subjects using the app:

| Subject | Recordings |
|---|---|
| Rohan | 42 |
| Aryan | 8 |
| Harsh | 47 |
| Zayed | 42 |
| **Total** | **139** |

All recordings are 48kHz, mono, 16-bit PCM WAV, ~10–20 seconds each.

---

## 👨‍💻 Author

**Rohan Badve**  
[GitHub](https://github.com/rohanBadve-cyber)

---

## 📄 License

This project is for academic and research purposes.
