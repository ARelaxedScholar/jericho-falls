# Help Map Your Earphones for Jericho Falls

Thank you for helping add or complete support for your Moondrop wireless earbuds in **Jericho Falls**!

Jericho Falls is a 100% free, open-source, clean-room companion app. Because we never guess Bluetooth opcodes or copy third-party code, every button, ANC mode, battery reading, and EQ curve must be backed by a real packet capture from physical hardware.

This takes **10 seconds** with the in-app **Lightspeed Auto-Mapper** (or ~5 minutes for a full HCI capture) and requires **zero coding**.

---

## Hardware Safety & Privacy First

- **Never** start a firmware update (OTA) or factory reset while capturing. Jericho Falls only supports safe runtime settings.
- **Do not** share your Moondrop account password or tokens. Bluetooth HCI logs only contain local Bluetooth traffic between your phone and your earbuds.
- If you want to hide your Bluetooth MAC address before posting publicly, note it when sending or use `jericho sniff --trace-out`, which strips MAC addresses automatically.

---

## Option A: One-Tap In-App Lightspeed Auto-Mapper (Recommended, 10 Seconds)

Start here for any unsupported or partially supported Moondrop model. No Developer Options, no `adb`, and no PC needed.

1. Install **Jericho Falls** (`app-release.apk`) from [GitHub Releases](https://github.com/ARelaxedScholar/jericho-falls/releases/latest) and connect your earbuds to your phone.
2. Open **Settings** (gear icon) and scroll to the **Help Map My Earbuds** card.
3. Tap **Probe, Copy Report & Open GitHub**.
   - The **read-only** probe uses the active protocol, not the model name or reported feature list. Jericho Falls strips your Bluetooth MAC address, copies the report to your clipboard, and opens the [Device Mapping issue form](https://github.com/ARelaxedScholar/jericho-falls/issues/new?template=device-mapping.yml).
4. On GitHub, long-press the **Report** box, tap **Paste**, and tap **Submit**.

*(If the browser did not open, tap **Copy Sanitized Report** in the same card and paste it into the [Device Mapping issue form](https://github.com/ARelaxedScholar/jericho-falls/issues/new?template=device-mapping.yml).)*

---

## Option B: Full Android HCI Snoop Capture (For Write Commands & Custom PEQ)

If we already have your read-only probe and need to map **write** commands (Custom PEQ saving, ANC switching, Game Mode, or Touch Remapping) from the official Moondrop app, capture an HCI snoop log:

### Step 1: Enable Bluetooth HCI Snoop Logging
1. On your Android phone, open **Settings -> About phone** and tap **Build number** 7 times to unlock Developer options (skip if already unlocked).
2. Go to **Settings -> System -> Developer options**.
3. Find **Enable Bluetooth HCI snoop log** and set it to **Enabled** (or **Enabled - Filtered** if that is the only option; plain **Enabled** is best).
4. **Important:** Turn your phone's Bluetooth **Off**, wait 3 seconds, then turn it **Back On**. (Logging only starts cleanly after a Bluetooth toggle.)

### Step 2: Run the 5-Minute Action Checklist
Connect your earbuds, open the official Moondrop app, and perform each action below in order. **Pause 2 to 3 seconds between each tap** and jot down the rough order (or screen-record your phone so timestamps are easy to read):

1. **Check Firmware & Battery:**
   - Open the device home screen so the app reads firmware version and battery.
   - Put **one earbud** (e.g., the right bud) inside the charging case, wait 3 seconds, and note what the app displays (`In Case`, `Offline`, or `%`). Take it back out.
2. **Switch Every ANC Mode (in exact order):**
   - Tap **Off (Normal)** -> pause 2s
   - Tap **ANC (Noise Canceling)** -> pause 2s
   - Tap **Transparency (Ambient)** -> pause 2s
   - Tap **Wind Reduction** (if your model has it) -> pause 2s
3. **Switch Every Gain Level (if supported):**
   - Tap **High** -> pause 2s -> **Medium** -> pause 2s -> **Low** -> pause 2s.
4. **Save a Known Custom PEQ Curve (very helpful!):**
   - Select **Custom EQ**.
   - Set **Band 1** to a known easy-to-spot value:
     - Frequency: `100 Hz`
     - Gain: `+3.0 dB`
     - Q: `1.0`
     - Filter type: `Peaking (PK)`
   - Leave the other bands at `0.0 dB` and tap **Save / Apply**.
5. **Toggle Game Mode (if supported):**
   - Turn **Game Mode ON** -> pause 2s -> turn **Game Mode OFF**.
6. **Remap Touch Controls (if supported):**
   - Set **Left Long Press** to **Volume Down** (or note whatever you picked).
   - Set **Right Long Press** to **Volume Up** (or note whatever you picked).
   - Change them back to your preferred bindings afterward if you want.

### Step 3: Pull the Bluetooth Log

**With a PC/Mac/Linux (using `adb`):**
1. Enable **USB debugging** in Developer options and plug your phone into your computer.
2. Run:
   ```bash
   adb bugreport bugreport.zip
   ```
3. Find and extract the Bluetooth snoop file inside `bugreport.zip`:
   ```bash
   unzip -l bugreport.zip | grep -i btsnoop
   ```
   (Usually at `FS/data/misc/bluetooth/logs/btsnoop_hci.log` or `btsnoop_hci.cfa`.)

**Without a PC (directly on your phone):**
1. Go to **Settings -> Developer options -> Take bug report -> Interactive report -> Report**.
2. Wait 1 to 2 minutes for the notification **Bug report captured**, tap it, and save or share the `.zip` file.
3. Extract `btsnoop_hci.log` from inside the `.zip` (or send the `FS/data/misc/bluetooth/logs/` folder).

*(Remember to turn **Enable Bluetooth HCI snoop log** back **Off** in Developer options when you are done.)*

---

## Option C: Quick Capture on Linux (No Android Phone Needed)

If your earbuds are paired to a Linux computer:

1. Grab your earbuds' MAC address and advertised Bluetooth services:
   ```bash
   bluetoothctl devices
   bluetoothctl info AA:BB:CC:DD:EE:FF > device_info.txt
   ```
2. Run the built-in Protocol Lab sniffer (creates a sanitized JSON trace with no MAC address):
   ```bash
   cargo run -p jericho-cli -- sniff \
     --profile st2-rfcomm \
     --mac AA:BB:CC:DD:EE:FF \
     --trace-out trace.json
   ```
3. Send `device_info.txt` and `trace.json`.

---

## Submission Template (Copy & Fill In)

Send this filled-out template along with your `btsnoop_hci.log` (or `trace.json` + `device_info.txt`):

```text
Earbud Model:        (e.g., Moondrop Space Travel 2 / Golden Ages 2 / Robin / Ultrasonic)
Firmware Version:    (e.g., 1.6.0, shown in the official app)
Phone / OS:          (e.g., Android 15 / Linux BlueZ)
Capture File:        (attached btsnoop_hci.log or trace.json)

Actions Performed (in exact order):
1. Battery + single-bud in case: (which bud was docked, what the app showed)
2. ANC modes tapped: (e.g., Off -> ANC -> Transparency)
3. Gain levels tapped: (e.g., High -> Medium -> Low)
4. Custom PEQ saved: (e.g., Band 1 = 100 Hz, +3.0 dB, Q 1.0, PK)
5. Game Mode toggled: (On -> Off)
6. Touch remaps: (e.g., Left Long Press = Vol Down, Right Long Press = Vol Up)

Notes / Quirks:
(anything unusual you noticed)
```

Every capture directly helps unlock verified, zero-guesswork support for your earphones in Jericho Falls. Thank you!
