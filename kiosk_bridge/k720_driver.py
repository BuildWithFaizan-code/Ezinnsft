"""K720 / K730 / K750 Card Dispenser & RF610 RFID driver.

Supports:
1. Windows 32-bit K720_Dll.dll via ctypes (COM serial or USB HID)
2. Cross-platform raw K720 serial protocol via pyserial (if installed)
3. Real-time Simulator mode for testing without physical hardware
"""

from __future__ import annotations

import ctypes
import os
import platform
import time
import uuid
from dataclasses import dataclass, asdict
from pathlib import Path
from typing import Any, Callable, Dict, Optional

try:
    import serial  # type: ignore
except ImportError:
    serial = None


def _decode_k720_sensor_states(states: bytes) -> Dict[str, Any]:
    """Decode the 4-byte AP sensor response from K720/K750."""
    s0, s1, s2, s3 = states[0], states[1], states[2], states[3]

    machine_map = {
        0x30: "IDLE",
        0x31: "PREPARING_OR_BOX_ENOUGH",
        0x32: "PREPARE_CARD_FAILED",
        0x34: "COMMAND_CANNOT_EXECUTE",
        0x38: "RECYCLE_BOX_FULL",
        0x39: "RECYCLE_FULL_AND_BOX_ENOUGH",
    }
    action_map = {
        0x30: "FREE",
        0x31: "RECYCLE_CARD_FAILED",
        0x32: "SEND_CARD_FAILED",
        0x34: "RECYCLING_CARD",
        0x38: "SENDING_CARD",
    }
    box_map = {
        0x30: "NORMAL",
        0x31: "LOW_CARDS",
        0x32: "CARD_JAM",
        0x34: "DOUBLE_CARD",
        0x38: "BOX_FULL_OR_EMPTY",
        0x39: "CARD_BOX_FULL",
    }
    pos_map = {
        0x30: "NO_CARD_IN_CHANNEL",
        0x31: "AT_PICKUP_SLOT",
        0x32: "AT_SENSOR_2",
        0x33: "AT_RF_READ_POSITION",
        0x34: "AT_SENSOR_3",
        0x35: "AT_OUTSIDE_SLOT",
        0x36: "AT_SENSOR_2_3",
        0x37: "AT_SENSOR_1_2_3",
    }

    return {
        "rawHex": " ".join(f"{b:02X}" for b in states),
        "machineState": machine_map.get(s0, f"UNKNOWN_0x{s0:02X}"),
        "actionState": action_map.get(s1, f"UNKNOWN_0x{s1:02X}"),
        "cardBoxState": box_map.get(s2, f"UNKNOWN_0x{s2:02X}"),
        "cardPosition": pos_map.get(s3, f"UNKNOWN_0x{s3:02X}"),
        "cardAtPickup": s3 in (0x31, 0x35),
        "cardAtReader": s3 == 0x33,
        "hasError": (s0 in (0x32, 0x34)) or (s1 in (0x31, 0x32)) or (s2 in (0x32, 0x34)),
    }


@dataclass
class K720State:
    connected: bool = False
    mode: str = "simulator"  # dll_com | dll_usb | raw_serial | simulator
    port: str = "COM1"
    baudRate: int = 9600
    macAddr: int = 0
    firmwareVersion: str = "SIM_K750_V2.00"
    lastCardUid: str = ""
    lastBlockData: str = ""
    sendCount: int = 0
    recycleCount: int = 0
    sensor: Optional[Dict[str, Any]] = None
    lastError: Optional[str] = None

    def to_dict(self) -> Dict[str, Any]:
        return asdict(self)


class K720Driver:
    """Unified K720/K730/K750 driver with DLL, raw serial, and simulator modes."""

    def __init__(self, dll_path: Optional[str] = None, emit: Optional[Callable[[str, Dict[str, Any]], None]] = None):
        self._emit = emit or (lambda _event, _data: None)
        self._state = K720State(
            sensor=_decode_k720_sensor_states(bytes([0x30, 0x30, 0x30, 0x30]))
        )
        self._dll = None
        self._handle = None
        self._serial = None
        self._dll_path = self._resolve_dll_path(dll_path)

    def _resolve_dll_path(self, custom_path: Optional[str]) -> Optional[Path]:
        if custom_path and Path(custom_path).exists():
            return Path(custom_path)
        root = Path(__file__).resolve().parent.parent
        candidates = [
            root / "动态库" / "K720_Dll.dll",
            root / "Demo" / "K720_Dll.dll",
        ]
        for cand in candidates:
            if cand.exists():
                return cand
        return None

    @property
    def state(self) -> K720State:
        return self._state

    def _log(self, message: str, level: str = "info") -> None:
        self._emit("log", {"device": "card_dispenser", "level": level, "message": message})

    def _broadcast_status(self) -> Dict[str, Any]:
        payload = self._state.to_dict()
        self._emit("k720_status", payload)
        return payload

    def connect(
        self,
        port: str = "COM1",
        baud_rate: int = 9600,
        mac_addr: int = 0,
        usb_mode: bool = False,
        simulate: bool = False,
    ) -> Dict[str, Any]:
        self.disconnect()
        self._state.port = port
        self._state.baudRate = baud_rate
        self._state.macAddr = mac_addr
        self._state.lastError = None

        if simulate:
            return self._connect_simulator()

        is_windows = platform.system().lower() == "windows"
        if is_windows and self._dll_path is not None:
            try:
                self._load_dll()
                if usb_mode:
                    hid_handle = ctypes.c_void_p()
                    ret = self._dll.K720_USB_OpenRU(ctypes.byref(hid_handle))
                    if ret != 0 or not hid_handle.value:
                        raise RuntimeError(f"K720_USB_OpenRU failed with code {ret}")
                    self._handle = hid_handle
                    self._state.mode = "dll_usb"
                else:
                    port_bytes = port.encode("ascii")
                    handle = self._dll.K720_CommOpenWithBaud(port_bytes, baud_rate)
                    if not handle:
                        raise RuntimeError(f"K720_CommOpenWithBaud({port}, {baud_rate}) returned NULL")
                    self._handle = ctypes.c_void_p(handle)
                    self._state.mode = "dll_com"

                self._state.connected = True
                self._read_version_from_dll()
                self.query_sensor()
                self._log(f"Connected via {self._state.mode} ({port} @ {baud_rate})")
                return self._broadcast_status()
            except Exception as exc:
                self._state.lastError = f"DLL connect failed: {exc}"
                self._log(self._state.lastError, "error")
                raise

        if not usb_mode and serial is not None:
            try:
                self._serial = serial.Serial(port=port, baudrate=baud_rate, timeout=0.5)
                self._state.mode = "raw_serial"
                self._state.connected = True
                self._state.firmwareVersion = "RAW_SERIAL_K720"
                self.query_sensor()
                self._log(f"Connected via raw serial ({port} @ {baud_rate})")
                return self._broadcast_status()
            except Exception as exc:
                self._state.lastError = f"Serial connect failed: {exc}"
                self._log(self._state.lastError, "error")
                raise

        raise RuntimeError(
            "No Windows 32-bit K720_Dll.dll runtime or pyserial port available. "
            "Enable simulate=True to test in simulator mode."
        )

    def _connect_simulator(self) -> Dict[str, Any]:
        self._state.mode = "simulator"
        self._state.connected = True
        self._state.firmwareVersion = "SIM_TTCE_K750_V2.10"
        self._state.sensor = _decode_k720_sensor_states(bytes([0x30, 0x30, 0x30, 0x30]))
        self._log("Connected to K720/K750 SIMULATOR")
        return self._broadcast_status()

    def _load_dll(self) -> None:
        if self._dll is not None:
            return
        if self._dll_path is None:
            raise FileNotFoundError("K720_Dll.dll not found")
        dll_dir = str(self._dll_path.parent)
        if hasattr(os, "add_dll_directory"):
            os.add_dll_directory(dll_dir)
        try:
            self._dll = ctypes.WinDLL(str(self._dll_path))
        except OSError as exc:
            raise RuntimeError(
                f"Failed loading {self._dll_path}. Note: K720_Dll.dll is 32-bit, "
                f"so use 32-bit Python on Windows. ({exc})"
            ) from exc

        # Configure stdcall signatures matching 动态库/K720_Dll.h
        self._dll.K720_CommOpenWithBaud.argtypes = [ctypes.c_char_p, ctypes.c_uint]
        self._dll.K720_CommOpenWithBaud.restype = ctypes.c_void_p
        self._dll.K720_CommClose.argtypes = [ctypes.c_void_p]
        self._dll.K720_CommClose.restype = ctypes.c_int
        self._dll.K720_GetVersion.argtypes = [
            ctypes.c_void_p,
            ctypes.c_ubyte,
            ctypes.c_char_p,
            ctypes.c_char_p,
        ]
        self._dll.K720_GetVersion.restype = ctypes.c_int
        self._dll.K720_SendCmd.argtypes = [
            ctypes.c_void_p,
            ctypes.c_ubyte,
            ctypes.c_char_p,
            ctypes.c_int,
            ctypes.c_char_p,
        ]
        self._dll.K720_SendCmd.restype = ctypes.c_int
        self._dll.K720_SensorQuery.argtypes = [
            ctypes.c_void_p,
            ctypes.c_ubyte,
            ctypes.c_char_p,
            ctypes.c_char_p,
        ]
        self._dll.K720_SensorQuery.restype = ctypes.c_int
        self._dll.K720_GetCountSum.argtypes = [
            ctypes.c_void_p,
            ctypes.c_ubyte,
            ctypes.c_char_p,
            ctypes.c_char_p,
        ]
        self._dll.K720_GetCountSum.restype = ctypes.c_int
        self._dll.K720_S50DetectCard.argtypes = [ctypes.c_void_p, ctypes.c_ubyte, ctypes.c_char_p]
        self._dll.K720_S50DetectCard.restype = ctypes.c_int
        self._dll.K720_S50GetCardID.argtypes = [
            ctypes.c_void_p,
            ctypes.c_ubyte,
            ctypes.c_char_p,
            ctypes.c_char_p,
        ]
        self._dll.K720_S50GetCardID.restype = ctypes.c_int
        self._dll.K720_S50LoadSecKey.argtypes = [
            ctypes.c_void_p,
            ctypes.c_ubyte,
            ctypes.c_ubyte,
            ctypes.c_ubyte,
            ctypes.c_char_p,
            ctypes.c_char_p,
        ]
        self._dll.K720_S50LoadSecKey.restype = ctypes.c_int
        self._dll.K720_S50ReadBlock.argtypes = [
            ctypes.c_void_p,
            ctypes.c_ubyte,
            ctypes.c_ubyte,
            ctypes.c_ubyte,
            ctypes.c_char_p,
            ctypes.c_char_p,
        ]
        self._dll.K720_S50ReadBlock.restype = ctypes.c_int
        self._dll.K720_S50WriteBlock.argtypes = [
            ctypes.c_void_p,
            ctypes.c_ubyte,
            ctypes.c_ubyte,
            ctypes.c_ubyte,
            ctypes.c_char_p,
            ctypes.c_char_p,
        ]
        self._dll.K720_S50WriteBlock.restype = ctypes.c_int

        # USB HID variants
        self._dll.K720_USB_OpenRU.argtypes = [ctypes.POINTER(ctypes.c_void_p)]
        self._dll.K720_USB_OpenRU.restype = ctypes.c_int
        self._dll.K720_USB_CloseRU.argtypes = [ctypes.POINTER(ctypes.c_void_p)]
        self._dll.K720_USB_CloseRU.restype = ctypes.c_int
        self._dll.K720_USB_SendCmd.argtypes = [
            ctypes.c_void_p,
            ctypes.c_ubyte,
            ctypes.c_char_p,
            ctypes.c_int,
        ]
        self._dll.K720_USB_SendCmd.restype = ctypes.c_int
        self._dll.K720_USB_SensorQuery.argtypes = [
            ctypes.c_void_p,
            ctypes.c_ubyte,
            ctypes.c_char_p,
        ]
        self._dll.K720_USB_SensorQuery.restype = ctypes.c_int
        self._dll.K720_USB_S50DetectCard.argtypes = [ctypes.c_void_p, ctypes.c_ubyte]
        self._dll.K720_USB_S50DetectCard.restype = ctypes.c_int
        self._dll.K720_USB_S50GetCardID.argtypes = [
            ctypes.c_void_p,
            ctypes.c_ubyte,
            ctypes.c_char_p,
        ]
        self._dll.K720_USB_S50GetCardID.restype = ctypes.c_int
        self._dll.K720_USB_S50LoadSecKey.argtypes = [
            ctypes.c_void_p,
            ctypes.c_ubyte,
            ctypes.c_ubyte,
            ctypes.c_ubyte,
            ctypes.c_char_p,
        ]
        self._dll.K720_USB_S50LoadSecKey.restype = ctypes.c_int
        self._dll.K720_USB_S50ReadBlock.argtypes = [
            ctypes.c_void_p,
            ctypes.c_ubyte,
            ctypes.c_ubyte,
            ctypes.c_ubyte,
            ctypes.c_char_p,
        ]
        self._dll.K720_USB_S50ReadBlock.restype = ctypes.c_int
        self._dll.K720_USB_S50WriteBlock.argtypes = [
            ctypes.c_void_p,
            ctypes.c_ubyte,
            ctypes.c_ubyte,
            ctypes.c_ubyte,
            ctypes.c_char_p,
        ]
        self._dll.K720_USB_S50WriteBlock.restype = ctypes.c_int

    def _read_version_from_dll(self) -> None:
        if self._state.mode == "dll_com":
            ver = ctypes.create_string_buffer(24)
            rec = ctypes.create_string_buffer(512)
            ret = self._dll.K720_GetVersion(self._handle, self._state.macAddr, ver, rec)
            if ret == 0:
                self._state.firmwareVersion = ver.value.decode("ascii", errors="ignore").strip()

    def disconnect(self) -> Dict[str, Any]:
        if self._dll is not None and self._handle is not None:
            try:
                if self._state.mode == "dll_usb":
                    self._dll.K720_USB_CloseRU(ctypes.byref(self._handle))
                else:
                    self._dll.K720_CommClose(self._handle)
            except Exception:
                pass
        if self._serial is not None:
            try:
                self._serial.close()
            except Exception:
                pass
        self._handle = None
        self._serial = None
        self._state.connected = False
        return self._broadcast_status()

    def _ensure_connected(self) -> None:
        if not self._state.connected:
            self._connect_simulator()

    def send_cmd(self, cmd: str) -> Dict[str, Any]:
        self._ensure_connected()
        if self._state.mode == "simulator":
            return self._sim_send_cmd(cmd)
        if self._state.mode in ("dll_com", "dll_usb"):
            cmd_bytes = cmd.encode("ascii")
            if self._state.mode == "dll_usb":
                ret = self._dll.K720_USB_SendCmd(self._handle, self._state.macAddr, cmd_bytes, len(cmd_bytes))
            else:
                rec = ctypes.create_string_buffer(512)
                ret = self._dll.K720_SendCmd(self._handle, self._state.macAddr, cmd_bytes, len(cmd_bytes), rec)
            if ret != 0:
                raise RuntimeError(f"K720_SendCmd({cmd}) failed with code {ret}")
            self._log(f"TX K720 command: {cmd}")
            return self.query_sensor()
        if self._state.mode == "raw_serial":
            self._raw_send_cmd(cmd)
            return self.query_sensor()
        raise RuntimeError(f"Unsupported mode: {self._state.mode}")

    def query_sensor(self) -> Dict[str, Any]:
        self._ensure_connected()
        if self._state.mode == "simulator":
            return self._broadcast_status()
        if self._state.mode in ("dll_com", "dll_usb"):
            buf = ctypes.create_string_buffer(4)
            if self._state.mode == "dll_usb":
                ret = self._dll.K720_USB_SensorQuery(self._handle, self._state.macAddr, buf)
            else:
                rec = ctypes.create_string_buffer(512)
                ret = self._dll.K720_SensorQuery(self._handle, self._state.macAddr, buf, rec)
            if ret != 0:
                raise RuntimeError(f"K720_SensorQuery failed with code {ret}")
            self._state.sensor = _decode_k720_sensor_states(bytes(buf[:4]))
            return self._broadcast_status()
        if self._state.mode == "raw_serial":
            resp = self._raw_query("AP")
            if len(resp) >= 4:
                self._state.sensor = _decode_k720_sensor_states(resp[:4])
            return self._broadcast_status()
        return self._broadcast_status()

    def read_s50_uid(self) -> str:
        self._ensure_connected()
        if self._state.mode == "simulator":
            if not self._state.lastCardUid:
                self._state.lastCardUid = uuid.uuid4().hex[:8].upper()
            self._log(f"Read Mifare S50 UID (SIM): {self._state.lastCardUid}")
            self._broadcast_status()
            return self._state.lastCardUid

        if self._state.mode in ("dll_com", "dll_usb"):
            uid_buf = ctypes.create_string_buffer(8)
            if self._state.mode == "dll_usb":
                ret = self._dll.K720_USB_S50DetectCard(self._handle, self._state.macAddr)
                if ret != 0:
                    raise RuntimeError(f"S50DetectCard failed: {ret}")
                ret = self._dll.K720_USB_S50GetCardID(self._handle, self._state.macAddr, uid_buf)
            else:
                rec = ctypes.create_string_buffer(512)
                ret = self._dll.K720_S50DetectCard(self._handle, self._state.macAddr, rec)
                if ret != 0:
                    raise RuntimeError(f"S50DetectCard failed: {ret}")
                ret = self._dll.K720_S50GetCardID(self._handle, self._state.macAddr, uid_buf, rec)
            if ret != 0:
                raise RuntimeError(f"S50GetCardID failed: {ret}")
            uid = bytes(uid_buf[:4]).hex().upper()
            self._state.lastCardUid = uid
            self._log(f"Read Mifare S50 UID: {uid}")
            self._broadcast_status()
            return uid

        raise RuntimeError("S50 RFID requires Windows K720_Dll.dll or simulator mode")

    def write_room_key(
        self,
        room_number: str,
        guest_name: str = "GUEST",
        sector: int = 1,
        block: int = 0,
        key_hex: str = "FFFFFFFFFFFF",
    ) -> Dict[str, Any]:
        self._ensure_connected()
        payload_text = f"{room_number[:6]}|{guest_name[:8]}".ljust(16, " ")[:16]
        payload_bytes = payload_text.encode("ascii", errors="replace")

        if self._state.mode == "simulator":
            self._sim_send_cmd("FC7")
            uid = self.read_s50_uid()
            self._state.lastBlockData = payload_text.strip()
            self._log(f"Encoded S50 sector={sector} block={block} data='{self._state.lastBlockData}' (SIM)")
            return {
                "uid": uid,
                "roomNumber": room_number,
                "encodedText": self._state.lastBlockData,
                "sector": sector,
                "block": block,
            }

        self.send_cmd("FC7")
        time.sleep(0.3)
        uid = self.read_s50_uid()
        key_bytes = bytes.fromhex(key_hex)
        if self._state.mode == "dll_usb":
            ret = self._dll.K720_USB_S50LoadSecKey(
                self._handle, self._state.macAddr, sector, 0x30, key_bytes
            )
            if ret != 0:
                raise RuntimeError(f"S50LoadSecKey failed: {ret}")
            ret = self._dll.K720_USB_S50WriteBlock(
                self._handle, self._state.macAddr, sector, block, payload_bytes
            )
        else:
            rec = ctypes.create_string_buffer(512)
            ret = self._dll.K720_S50LoadSecKey(
                self._handle, self._state.macAddr, sector, 0x30, key_bytes, rec
            )
            if ret != 0:
                raise RuntimeError(f"S50LoadSecKey failed: {ret}")
            ret = self._dll.K720_S50WriteBlock(
                self._handle, self._state.macAddr, sector, block, payload_bytes, rec
            )
        if ret != 0:
            raise RuntimeError(f"S50WriteBlock failed: {ret}")

        self._state.lastBlockData = payload_text.strip()
        self._log(f"Encoded room key '{self._state.lastBlockData}' on UID {uid}")
        self._broadcast_status()
        return {
            "uid": uid,
            "roomNumber": room_number,
            "encodedText": self._state.lastBlockData,
            "sector": sector,
            "block": block,
        }

    def read_room_key(self, sector: int = 1, block: int = 0, key_hex: str = "FFFFFFFFFFFF") -> Dict[str, Any]:
        self._ensure_connected()
        if self._state.mode == "simulator":
            uid = self.read_s50_uid()
            if not self._state.lastBlockData:
                self._state.lastBlockData = "402|GUEST"
            return {"uid": uid, "encodedText": self._state.lastBlockData}

        uid = self.read_s50_uid()
        key_bytes = bytes.fromhex(key_hex)
        out_buf = ctypes.create_string_buffer(16)
        if self._state.mode == "dll_usb":
            ret = self._dll.K720_USB_S50LoadSecKey(
                self._handle, self._state.macAddr, sector, 0x30, key_bytes
            )
            if ret != 0:
                raise RuntimeError(f"S50LoadSecKey failed: {ret}")
            ret = self._dll.K720_USB_S50ReadBlock(
                self._handle, self._state.macAddr, sector, block, out_buf
            )
        else:
            rec = ctypes.create_string_buffer(512)
            ret = self._dll.K720_S50LoadSecKey(
                self._handle, self._state.macAddr, sector, 0x30, key_bytes, rec
            )
            if ret != 0:
                raise RuntimeError(f"S50LoadSecKey failed: {ret}")
            ret = self._dll.K720_S50ReadBlock(
                self._handle, self._state.macAddr, sector, block, out_buf, rec
            )
        if ret != 0:
            raise RuntimeError(f"S50ReadBlock failed: {ret}")
        decoded = bytes(out_buf[:16]).decode("ascii", errors="ignore").strip("\x00 ")
        self._state.lastBlockData = decoded
        self._broadcast_status()
        return {"uid": uid, "encodedText": decoded}

    def issue_room_card(self, room_number: str, guest_name: str = "GUEST") -> Dict[str, Any]:
        """Full real-time sequence: Move to RF -> Encode -> Dispense to pickup slot."""
        encoded = self.write_room_key(room_number=room_number, guest_name=guest_name)
        status = self.send_cmd("DC")
        return {"encoded": encoded, "status": status}

    def accept_and_read_front_card(self) -> Dict[str, Any]:
        """Enable front card intake (FC8), read UID & room block for Check-Out / Extend Stay."""
        status = self.send_cmd("FC8")
        card_data = self.read_room_key()
        return {"card": card_data, "status": status}

    def _sim_send_cmd(self, cmd: str) -> Dict[str, Any]:
        pos_byte = 0x30
        if cmd == "FC7":
            pos_byte = 0x33
            if not self._state.lastCardUid:
                self._state.lastCardUid = uuid.uuid4().hex[:8].upper()
        elif cmd in ("DC", "FC4", "FC0"):
            pos_byte = 0x31 if cmd in ("DC", "FC4") else 0x35
            self._state.sendCount += 1
        elif cmd == "FC8":
            pos_byte = 0x33
            if not self._state.lastCardUid:
                self._state.lastCardUid = uuid.uuid4().hex[:8].upper()
        elif cmd in ("CP", "DB"):
            pos_byte = 0x30
            self._state.recycleCount += 1
        elif cmd == "RS":
            pos_byte = 0x30
        elif cmd == "SIM_TAKE":
            pos_byte = 0x30

        self._state.sensor = _decode_k720_sensor_states(bytes([0x30, 0x30, 0x30, pos_byte]))
        self._log(f"SIM K720 command={cmd} -> {self._state.sensor['cardPosition']}")
        return self._broadcast_status()

    # --- Raw K720 serial protocol helpers (per k720 k730 k750通讯协议20180402.doc) ---
    @staticmethod
    def _build_frame(mac_addr: int, payload: bytes) -> bytes:
        addr_bytes = f"{mac_addr:02X}".encode("ascii")
        se_len = len(payload)
        len_bytes = bytes([(se_len >> 8) & 0xFF, se_len & 0xFF])
        body = b"\x02" + addr_bytes + len_bytes + payload + b"\x03"
        bcc = 0
        for b in body:
            bcc ^= b
        return body + bytes([bcc])

    def _raw_send_cmd(self, cmd: str) -> None:
        assert self._serial is not None
        frame = self._build_frame(self._state.macAddr, cmd.encode("ascii"))
        self._serial.write(frame)
        self._serial.flush()
        ack = self._serial.read(3)
        if not ack or ack[0] != 0x06:
            raise RuntimeError(f"Expected ACK (0x06), got {ack.hex()}")

    def _raw_query(self, cmd: str) -> bytes:
        assert self._serial is not None
        self._raw_send_cmd(cmd)
        addr_bytes = f"{self._state.macAddr:02X}".encode("ascii")
        self._serial.write(b"\x05" + addr_bytes)
        self._serial.flush()
        raw = self._serial.read(64)
        # Response: STX(1) + ADDR(2) + RELEN(2) + 'P'/'N'(1) + CM(1) + PM(1) + DATA(...) + ETX + BCC
        if len(raw) >= 10 and raw[5] == ord("P"):
            return raw[8:-2]
        return b""
