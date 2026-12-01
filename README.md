# SecureCam — encrypted wireless webcam (Android → Windows)

Turns an Android phone into a webcam for a Windows PC over LAN or Internet, 100 % on free tiers.
Media is **WebRTC P2P with DTLS-SRTP**; the signaling server only relays SDP.

```
Phone (APK) ──WSS──▶ Cloudflare Worker + Durable Object ◀──WSS── PC (EXE)
      └──────────── WebRTC media, P2P (LAN host candidates preferred) ───────────┘
```

## Repo layout
```
signaling/   Cloudflare Worker (TypeScript) + wrangler.toml
receiver/    Windows app (Python, aiortc, PySide6, pyvirtualcam) + PyInstaller spec + tests
android/     Kotlin + Compose + CameraX + WebRTC
assets/      icon.svg (master), app.ico, png/ (generated)
scripts/     generate_icons.py - builds every icon for both platforms (Pillow + numpy)
.github/workflows/  build-android.yml  build-windows.yml  deploy-signaling.yml
```

## 1. Deploy the free signaling server (once)
1. Push this repo to GitHub.
2. Cloudflare dashboard → create a free account → **My Profile → API Tokens → Create Token** using the *Edit Cloudflare Workers* template. Copy the token and your **Account ID**.
3. GitHub repo → **Settings → Secrets and variables → Actions → Secrets**: add `CLOUDFLARE_API_TOKEN` and `CLOUDFLARE_ACCOUNT_ID`.
4. **Actions → Deploy signaling server → Run workflow.** Your server is `wss://securecam-signaling.<your-subdomain>.workers.dev`.
5. GitHub repo → **Settings → Secrets and variables → Actions → Variables**: add `SIGNALING_URL` = that `wss://…` URL. Builds bake it in as the default (it can also be typed into either app).

### Optional TURN (strict mobile carrier NAT)
Set as Worker **secrets** (Cloudflare dashboard → Worker → Settings, or `npx wrangler secret put NAME` in `signaling/`):
- Metered.ca or any TURN: `TURN_URLS` (comma-separated), `TURN_USERNAME`, `TURN_CREDENTIAL`
- Cloudflare Calls TURN: `CF_TURN_KEY_ID`, `CF_TURN_API_TOKEN` (short-lived credentials are minted per session)

The server hands these to both peers at join time, so the apps need no TURN configuration.

## 2. Get the binaries
Push to `main` (or run the workflows manually), then either:
- **Releases** page → newest `build-xxxxxxx` (tags like `v1.0.0` make normal releases) → `SecureCam.apk` and `SecureCamReceiver.exe`, or
- **Actions → run → Artifacts**.

APKs are signed with the debug key unless you add `ANDROID_KEYSTORE_BASE64`, `ANDROID_KEYSTORE_PASSWORD`, `ANDROID_KEY_ALIAS`, `ANDROID_KEY_PASSWORD` secrets.

## 3. Use it
**One-time on the PC:** install [OBS Studio](https://obsproject.com) (free) — it registers the *OBS Virtual Camera* driver that SecureCam feeds. OBS does not need to be running.

1. Run `SecureCamReceiver.exe` (SmartScreen: *More info → Run anyway*, the exe is unsigned). A QR code, Room ID and PIN appear.
2. Install the APK (allow “install unknown apps”), open it, tap **Scan QR code from PC**, confirm the server host, grant camera/mic.
3. In Zoom/Teams/Discord/Meet/OBS choose **OBS Virtual Camera**.

**Phone:** full-screen preview, floating status pill (`Connected (LAN|WAN)`, latency, bitrate, battery) and a control bar (switch camera, torch, mute, settings). QR scanning, manual pairing and settings open as bottom sheets.

**PC:** dashboard with live preview, a top bar (LAN/WAN, resolution, FPS, Virtual Camera ON/OFF) and a **Remote Control** panel that drives the phone: Front/Rear, flashlight, microphone mute, 720p/1080p, reconnect. Pairing (QR + Room ID + PIN) and Settings are pop-up modals.

### Background, tray and autostart
- **Android** streams from a foreground service (camera | microphone | dataSync) with a notification showing status plus *Switch camera* / *Disconnect*. Settings has a one-tap **Unrestricted battery use** request so streaming survives minimizing and screen-off.
- **Auto-start on device boot** and **Auto-reconnect to last paired PC** (Room ID/PIN kept in EncryptedSharedPreferences). Android 14+ forbids opening the camera from a boot receiver, so after a reboot you normally get a one-tap *Reconnect* notification instead of a silent start. The saved pairing only works while that PC session is still open (rooms are single-use and are destroyed on Disconnect).
- **Windows**: closing the window (X) hides it to the system tray and the virtual camera keeps running. Tray menu: Open Dashboard, Switch Camera, Toggle Flash, Disconnect, Exit Completely. **Settings → Start with Windows** writes `HKCU\...\Run` (no admin) and launches with `--minimized`. Only one copy runs at a time.

### Remote-control protocol (WebRTC DataChannel `control`)
Created by the phone on the same encrypted peer connection as the media; works over LAN and Internet. JSON text messages, max 2 KB:
```
PC -> phone   {"cmd":"switch_camera"} {"cmd":"toggle_flash"} {"cmd":"toggle_audio"}
              {"cmd":"set_resolution","value":"720p"|"1080p"} {"cmd":"reconnect"} {"cmd":"disconnect"}
phone -> PC   {"type":"status","activeCamera":"front"|"rear","flashOn":false,"flashAvailable":true,
               "audioMuted":false,"resolution":"720p"|"1080p","fps":30,"batteryLevel":87,
               "charging":false,"latencyMs":12,"bitrateKbps":3400}
```
The phone sends `status` on channel open, whenever any setting changes (from phone or PC) and every 5 s, so the PC buttons always mirror the phone. Unknown or malformed messages are ignored on both sides. The phone switches cameras by rebinding CameraX; the WebRTC connection stays up and the picture pauses for a moment.

### Icons
`python scripts/generate_icons.py` regenerates `assets/icon.svg`, `assets/app.ico` (16-256 px), `assets/png/*` and the whole Android set (adaptive icon with monochrome layer, legacy mipmaps, notification glyph). The output is committed; CI only regenerates if something is missing.

PC extras: optional playback of the phone mic on the PC speakers (route it to a virtual mic with VB-Cable if needed).

Hold the phone in landscape for a full-frame 16:9 image; portrait is letter-boxed.

## Security model
- Media: DTLS-SRTP end-to-end. Signaling: WSS only (plain HTTP/WS rejected; the app refuses non-`wss://`).
- Room ID = 128-bit random, single-use. PIN = random 6 digits (hashed with the room ID server-side, constant-time compare). 5 wrong PINs destroy the room.
- 1-to-1 only: a third peer gets `room_full`. Room state exists only in memory and is destroyed on `bye`, 30 s after a peer drops, after 10 min unpaired, after 12 h, or on stale heartbeat.
- The phone asks for confirmation (showing the server host) before streaming to a scanned QR, and deep links never start the camera.
- Limitation: a *malicious signaling server* could swap SDP fingerprints (MITM). Run your own Worker (as above) and you are the only operator.

## Free-tier notes
Durable Objects bill duration while a WebSocket is open; one live session is well inside the free allowance, but don’t leave rooms open 24/7. Public STUN is used; without TURN, some carrier-grade NATs will fail to connect over the Internet.

## Local development
- Signaling: `cd signaling && npm i && cp .dev.vars.example .dev.vars && npx wrangler dev` (use `ws://` only with `ALLOW_INSECURE=1`; the apps still require `wss://`, so test via a deployed Worker).
- Receiver: `cd receiver && pip install -r requirements.txt && python main.py` (`--minimized` starts in the tray; `--selftest` runs the headless smoke test CI uses; `python tests/test_logic.py && python tests/test_session.py` for unit tests)
- Android: open `android/` in Android Studio (or `gradle assembleDebug`); pass `-PSIGNALING_URL=wss://…` to bake a default.
"# secure-webcam" 
