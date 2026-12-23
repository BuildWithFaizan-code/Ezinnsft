# EZinn Kiosk Hardware Bridge (`kiosk_bridge`)

A zero-dependency local Python bridge connecting the Flutter Web Kiosk (`Chrome` / `Edge`) to the physical kiosk hardware in real time over WebSocket (`ws://localhost:8765/ws`) and HTTP (`http://localhost:8765`).

## What It Supports Right Now
1. **Room Keycard Dispenser (`K720 / K730 / K750` + `RF610`)**
   - Uses `动态库/K720_Dll.dll` on Windows (32-bit Python for COM or USB HID), optional `pyserial` raw K720 protocol, or built-in Simulator mode.
   - Real-time sensor polling (`AP` / `K720_SensorQuery`), Mifare S50 UID read & room key write, dispense (`DC`), front intake (`FC8`), recycle (`CP` / `DB`), reset (`RS`).
2. **Cash In / Out (`ITL` Banknote Acceptor & Recycler)**
   - Connects to ITL's official `CashDevice-RestAPI.exe` (`http://localhost:5000` from `ITL通用开发资料/ITL_SDK_Package_v3.2.4.rar`), polls `GetDeviceStatus` every 200ms, and pushes live `ESCROW` / `STORED` / `DISPENSED` / `REJECTED` events over WebSocket.
   - Includes Simulator mode to test cash pay-in and change payout without physical notes.
3. **ID Scanner & Receipt Printer Adapters**
   - Ready-to-wire event channels (`id_scan_result`, `receipt_printed`) for `KR160` and `Masung` Windows DLLs once added.

---

## Quick Start

### 1. Testing Without Hardware (macOS or Windows)
```bash
python3 kiosk_bridge/server.py
```
Then run the Flutter Web app:
```bash
flutter run -d chrome
```
The bridge starts in **Simulator Mode** on `ws://localhost:8765/ws`. You can trigger real-time hardware inputs from either the **Live Hardware Console** inside the web app or the simulated actions in each check-in/out screen.

### 2. Testing With Real Kiosk Hardware (Windows)
1. **For K720/K750 Card Dispenser (`K720_Dll.dll`)**:
   - Install **32-bit Python 3.x for Windows** (required because `动态库/K720_Dll.dll` is a 32-bit Windows DLL).
   - Connect the K720/K750 via COM port (e.g. `COM1`) or USB HID.
2. **For ITL Cash Acceptor/Payout**:
   - Extract `ITL通用开发资料/ITL_SDK_Package_v3.2.4.rar`.
   - Run `CashDevice-RestAPI.exe` as Administrator (listens on `http://localhost:5000`).
3. **Start the Bridge**:
   ```cmd
   py -3.11-32 kiosk_bridge\server.py
   ```
4. **In the Flutter Web App**:
   - Open the **Hardware Console** (top-right pill) -> switch Card Dispenser & Cash Device from Simulator to **Real Hardware** (`COM` port / USB HID) and click **Connect**.
