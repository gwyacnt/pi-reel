# Pi Reel

A personal Android swipe feed for videos stored on your Raspberry Pi. Point the Pi at your clip folders, connect your phone, and browse a shuffled feed over your LAN.

[![Backend checks](https://github.com/gwyacnt/pi-reel/actions/workflows/checks.yml/badge.svg)](https://github.com/gwyacnt/pi-reel/actions/workflows/checks.yml)
[![Latest release](https://img.shields.io/github/v/release/gwyacnt/pi-reel?label=release)](https://github.com/gwyacnt/pi-reel/releases/latest)
[![APK downloads](https://img.shields.io/github/downloads/gwyacnt/pi-reel/total?label=downloads)](https://github.com/gwyacnt/pi-reel/releases)
[![Open issues](https://img.shields.io/github/issues/gwyacnt/pi-reel)](https://github.com/gwyacnt/pi-reel/issues)

## Demo

![Illustrated Pi Reel walkthrough showing swipe navigation, seeking, and switching between two clip folders](docs/demo.gif)

*Illustrated walkthrough with sample clips.*

- **Swipe up or down** to browse the shuffled feed. Clips autoplay and loop.
- **Tap the video** to pause or resume. Tap or drag the seek bar to jump within a clip.
- **Tap Profiles** to switch folders. Pi Reel remembers your selection.
- **Rotate the phone** to watch in portrait or landscape.

## How it works

The Python server recursively scans each configured folder and returns a shuffled catalog. The Android app streams the selected clip over HTTP. The server supports byte ranges for seeking and rescans the library when the app reloads the feed or starts a new shuffle. The app is designed for personal use and connects directly to the Pi.

## Set up the Raspberry Pi

Install Git and Python 3.9 or newer, then run:

```sh
git clone https://github.com/gwyacnt/pi-reel.git
cd pi-reel/backend
cp config.example.json config.json
nano config.json
python3 server.py --config config.json
```

Set each profile’s `name` and `path` in [the example config](backend/config.example.json). Use a stable, unique `id` for each profile. Paths can be absolute or relative to `config.json`. The process needs read access to clips and search access to their directories. An existing config with `media_root` serves a single library.

The default port is 8787. Keep it on a trusted LAN or private VPN. Anyone who can reach the backend can stream its clips.

### Keep the server running

Use [the example systemd unit](backend/pi-reel.service.example) to start the backend at boot and keep it running after you close SSH. Copy it to `/etc/systemd/system/pi-reel.service` and update `User`, `RequiresMountsFor`, and `WorkingDirectory` for your Pi. Stop any manually started instance, then run:

```sh
sudo systemctl daemon-reload
sudo systemctl enable --now pi-reel.service
sudo systemctl status pi-reel.service
```

Restart the service after editing `config.json` with `sudo systemctl restart pi-reel.service`.

## Connect Android

1. Download `Pi-Reel.apk` from [the latest release](https://github.com/gwyacnt/pi-reel/releases/latest) and install it on Android 6.0 or newer.
2. On the same network as your Pi, open the app and tap **Connect server**.
3. Enter your Pi’s address, for example `http://192.168.1.50:8787`.

The server discovers MP4, M4V, WebM, MKV, MOV, and 3GP files. Playback depends on your phone’s codec support. An MP4 with H.264 video and AAC audio is a good starting format.

## Build and test

Open the project in Android Studio or use JDK 17, Gradle 8.9, and Android SDK Platform 35.

```sh
gradle :app:assembleDebug
python3 -m unittest discover -s backend
```

Gradle writes the APK to `app/build/outputs/apk/debug/app-debug.apk`. Use [GitHub Issues](https://github.com/gwyacnt/pi-reel/issues) to report bugs or suggest features.
