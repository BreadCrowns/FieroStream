# FieroStream

3-Camera Android Live Streamer + Pit-Wall Remote Director, built for **Pixel 10 Pro XL** (in-car motorsports / track-day streaming).

## Features
- **3-Camera OpenGL ES Compositor**:
  - **Cam 1**: Phone Camera (`Camera2`, hot-swappable Front / Back)
  - **Cam 2 & Cam 3**: 2× USB UVC Cameras (`libausbc` / `libuvc` — action cams in UVC mode, HDMI-to-UVC capture dongles, or 170° automotive UVC cameras) with per-camera rotation (0°/90°/180°/270°) and mirror/flip.
  - **Layouts**: Fullscreen, Picture-in-Picture (1 or 2 PiPs), 2-Up Split, 3-Up Grid.
- **Walkie Radio + Cockpit Audio Mixer**:
  - Supports **Bluetooth HFP/SCO** (from a BT transmitter paired to the phone) *or* **USB Audio / 3.5mm Line-In** (recommended for zero-latency, high-clarity radio comms via a USB audio dongle on the hub), mixed with the phone's internal mic.
  - Note: Android Bluetooth A2DP is output-only; BT transmitters sending audio *to* the phone must use HFP/SCO.
- **Transparent HTML Overlay**:
  - Offscreen hardware-accelerated `WebView` composited above all cameras.
  - Remotely change the overlay URL, toggle visibility, reload, or push live JSON data via `window.onDirectorData(...)`.
- **YouTube RTMP(S) + Adaptive Bitrate + Local Backup**:
  - Hardware `MediaCodec` H.264/AAC encoding pushed to `rtmp://` or `rtmps://` (YouTube Live), with optional local MP4 backup recording.
- **Remote Director (Pit Wall)**:
  - Outbound WebSocket (`ws://` / `wss://`) from the phone to `director-server`, controllable from any browser.

---

## Hardware Setup (Recommended)
1. **Pixel 10 Pro XL** mounted in-car with good airflow.
2. **Powered USB-C PD Hub** (essential so 2× UVC cameras don't brown out the phone's USB-C port, and keeps the phone charged).
3. **2× USB UVC Cameras** (configure action cams to UVC/Webcam mode, or use MJPEG-capable 170° automotive UVC cams to stay within USB bus bandwidth).
4. **Walkie Radio Input**:
   - *Wired (Best)*: Walkie 3.5mm/K-plug speaker-out → attenuator/line-in → **USB Audio Dongle** plugged into the USB-C hub.
   - *Wireless*: Walkie → **Bluetooth HFP/SCO transmitter** paired to the Pixel.

---

## Running the Remote Director Server
```bash
cd director-server
npm install
npm run dev
```
Open `http://localhost:8080` in your browser (or deploy to a VPS/Cloudflare/Railway with `wss://` so the phone can connect over cellular).

## Building the Android App
Open `FieroStream/android-streamer` in **Android Studio** (Ladybug or newer), sync Gradle, and deploy to your Pixel 10 Pro XL over ADB.
