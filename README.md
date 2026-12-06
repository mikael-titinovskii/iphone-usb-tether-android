# iPhone USB tethering for Android (no root)

Experimental Android app that routes an iPhone's USB Ethernet interface through Android's `VpnService`, without root.

Tested with:

- Pixel 6a, Android 17 / SDK 37, unrooted
- iPhone 15,3, iOS 27.2.1
- Windows build host

Apple's USB tethering interfaces are private and undocumented. This project may break on other iOS or Android versions.

## How it works

1. Selects the iPhone's Apple USB Ethernet configuration and alternate setting.
2. Opens an authenticated lockdownd session through Apple's USB multiplexor.
3. Wraps the session in TLS using an existing Apple pairing record.
4. Answers ARP for the Android-side address.
5. Moves IPv4 packets between the USB Ethernet endpoints and a `VpnService` TUN interface.

No root is required. The app does not create a pairing record; it uses one already trusted by the iPhone.

## Requirements

- Android 10 or newer
- An Apple pairing record from a trusted Windows or macOS computer
- JDK 17
- Android SDK platform 35 and build-tools 35
- Android NDK 26.1.10909125
- `adb`

The build script currently expects the tools under paths used by the author (`$HOME/android-tools`). Adjust `SDK`, `NDK`, and `JAVA_HOME` in `build.sh` for your machine.

## Pairing record

Create the private file:

```bash
cp pairing/ApplePairRecord.java.template pairing/ApplePairRecord.java
```

Fill it with values from your trusted host's pairing record:

- `HostID`
- `SystemBUID`
- `HostCertificate`
- `HostPrivateKey`
- `DeviceCertificate`
- `RootCertificate`

The certificate and key values are base64-encoded PEM data.

`pairing/` is ignored by git. Never commit your pairing record or distribute an APK built with it: the APK contains the host private key and can impersonate your trusted host to that iPhone.

## Build

```bash
bash build.sh
adb install -r build/app-signed.apk
```

The build generates `ApplePairRecord.java` inside `build/gen/` from the private `pairing/` file. Without a private record it builds with empty placeholders and cannot authenticate.

## Run

1. On the iPhone, unlock it and enable Personal Hotspot.
2. Connect the iPhone to the Android device with a USB data cable.
3. Open **USB Tether Spike**.
4. Grant USB access and VPN consent when prompted.
5. Tap **Start iPhone USB VPN**.

For the cable-free test flow, including USB reset and the hidden no-charge setting:

```bash
bash run.sh vpn 20 10
```

`run.sh` auto-detects the adb device. Set `ADB_SERIAL` to choose one explicitly.

## Limitations

- IPv4 only.
- The no-charge command uses a hidden Android API and requires adb:
  `adb shell dumpsys usb limit-power-transfer port0 true`
- The app must be started manually after a reboot.
- Automatic mid-session mux recovery is not implemented; reset or replug the USB link if it becomes stale.
- The protocol implementation is based on observed iOS 27 behavior and is not a stable public API.
