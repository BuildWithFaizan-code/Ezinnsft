"""ITL Cash Device (NV9/NV10/NV200/Spectral Payout/NV4000) driver.

Connects to ITL's official CashDevice-RestAPI server (default http://localhost:5000)
from ITL_SDK_Package_v3.2.4, polls /api/CashDevice/GetDeviceStatus every 200ms,
and streams live CashEventResponse / DeviceStatusResponse events over WebSocket.
Also supports real-time Simulator mode for testing without physical hardware.
"""

from __future__ import annotations

import json
import threading
import time
import urllib.error
import urllib.parse
import urllib.request
from dataclasses import dataclass, field, asdict
from typing import Any, Callable, Dict, List, Optional


@dataclass
class ITLState:
    connected: bool = False
    mode: str = "simulator"  # rest_api | simulator
    baseUrl: str = "http://localhost:5000"
    comPort: str = "COM5"
    sspAddress: int = 0
    currency: str = "USD"
    minorUnitDivisor: int = 100  # ITL reports 500 for $5.00 when divisor=100
    deviceId: str = ""
    deviceModel: str = "SIM_SPECTRAL_PAYOUT"
    deviceState: str = "DISCONNECTED"
    acceptorEnabled: bool = False
    payoutEnabled: bool = False
    targetAmount: float = 0.0
    insertedAmount: float = 0.0
    dispensedAmount: float = 0.0
    lastEvent: str = ""
    levels: List[Dict[str, Any]] = field(default_factory=list)
    lastError: Optional[str] = None

    def to_dict(self) -> Dict[str, Any]:
        return asdict(self)


class ITLDriver:
    """Wrapper for ITL CashDevice-RestAPI + Simulator."""

    def __init__(self, emit: Optional[Callable[[str, Dict[str, Any]], None]] = None):
        self._emit = emit or (lambda _event, _data: None)
        self._state = ITLState(
            levels=[
                {"countryCode": "USD", "value": 500, "stored": 10},
                {"countryCode": "USD", "value": 1000, "stored": 10},
                {"countryCode": "USD", "value": 2000, "stored": 10},
                {"countryCode": "USD", "value": 5000, "stored": 5},
                {"countryCode": "USD", "value": 10000, "stored": 2},
            ]
        )
        self._token: Optional[str] = None
        self._poll_thread: Optional[threading.Thread] = None
        self._stop_event = threading.Event()
        self._lock = threading.Lock()

    @property
    def state(self) -> ITLState:
        return self._state

    def _log(self, message: str, level: str = "info") -> None:
        self._emit("log", {"device": "cash_device", "level": level, "message": message})

    def _broadcast_status(self) -> Dict[str, Any]:
        payload = self._state.to_dict()
        self._emit("cash_status", payload)
        return payload

    def _http(
        self,
        method: str,
        path: str,
        body: Any = None,
        auth: bool = True,
        timeout: float = 10.0,
    ) -> Any:
        url = f"{self._state.baseUrl.rstrip('/')}{path}"
        headers: Dict[str, str] = {"Content-Type": "application/json"}
        if auth and self._token:
            headers["Authorization"] = f"Bearer {self._token}"
        data = None if body is None else json.dumps(body).encode("utf-8")
        req = urllib.request.Request(url, data=data, headers=headers, method=method)
        try:
            with urllib.request.urlopen(req, timeout=timeout) as resp:
                raw = resp.read().decode("utf-8", errors="replace").strip()
                if not raw:
                    return None
                try:
                    return json.loads(raw)
                except json.JSONDecodeError:
                    return raw
        except urllib.error.HTTPError as exc:
            err_body = exc.read().decode("utf-8", errors="replace")
            raise RuntimeError(f"ITL HTTP {exc.code} on {path}: {err_body}") from exc
        except urllib.error.URLError as exc:
            raise RuntimeError(f"Cannot reach ITL REST API at {url}: {exc.reason}") from exc

    def connect(
        self,
        base_url: str = "http://localhost:5000",
        com_port: str = "COM5",
        ssp_address: int = 0,
        currency: str = "USD",
        minor_unit_divisor: int = 100,
        username: str = "admin",
        password: str = "password",
        simulate: bool = False,
    ) -> Dict[str, Any]:
        self.disconnect()
        self._state.baseUrl = base_url
        self._state.comPort = com_port
        self._state.sspAddress = ssp_address
        self._state.currency = currency
        self._state.minorUnitDivisor = max(1, int(minor_unit_divisor))
        self._state.lastError = None

        if simulate:
            self._state.mode = "simulator"
            self._state.connected = True
            self._state.deviceId = f"SIM_SPECTRAL_PAYOUT-{com_port}"
            self._state.deviceModel = "SIM_SPECTRAL_PAYOUT"
            self._state.deviceState = "IDLE"
            self._state.acceptorEnabled = False
            self._state.payoutEnabled = True
            self._log(f"Connected to ITL Cash Device SIMULATOR ({currency})")
            return self._broadcast_status()

        # 1. Authenticate -> Bearer Token (Manual p. 27)
        auth_resp = self._http(
            "POST",
            "/api/Users/Authenticate",
            {"Username": username, "Password": password},
            auth=False,
        )
        if not isinstance(auth_resp, dict) or not auth_resp.get("token"):
            raise RuntimeError(f"ITL Authenticate returned unexpected response: {auth_resp}")
        self._token = auth_resp["token"]

        # 2. OpenConnection (Manual p. 35-38)
        open_resp = self._http(
            "POST",
            "/api/CashDevice/OpenConnection",
            {
                "ComPort": com_port,
                "SspAddress": ssp_address,
                "EnableAcceptor": False,
                "EnableAutoAcceptEscrow": True,
                "EnablePayout": True,
            },
        )
        if not isinstance(open_resp, dict) or not open_resp.get("deviceID"):
            raise RuntimeError(f"ITL OpenConnection failed: {open_resp}")

        self._state.mode = "rest_api"
        self._state.connected = True
        self._state.deviceId = open_resp["deviceID"]
        self._state.deviceModel = str(open_resp.get("deviceModel", "ITL_DEVICE"))
        self._state.deviceState = str(open_resp.get("deviceState", "IDLE"))
        self._state.acceptorEnabled = bool(open_resp.get("acceptorEnabled", False))
        self._state.payoutEnabled = bool(open_resp.get("payoutEnabled", True))
        if isinstance(open_resp.get("allLevels"), list):
            self._state.levels = open_resp["allLevels"]

        self._start_polling()
        self._log(f"Connected to ITL {self._state.deviceId} via {base_url}")
        return self._broadcast_status()

    def disconnect(self) -> Dict[str, Any]:
        self._stop_event.set()
        if self._poll_thread and self._poll_thread.is_alive():
            self._poll_thread.join(timeout=1.5)
        self._poll_thread = None
        self._stop_event.clear()

        if self._state.mode == "rest_api" and self._state.connected and self._state.deviceId:
            try:
                did = urllib.parse.quote(self._state.deviceId)
                self._http("POST", f"/api/CashDevice/DisconnectDevice?deviceID={did}")
            except Exception:
                pass

        self._state.connected = False
        self._state.acceptorEnabled = False
        self._state.deviceState = "DISCONNECTED"
        return self._broadcast_status()

    def _start_polling(self) -> None:
        self._stop_event.clear()
        self._poll_thread = threading.Thread(target=self._poll_loop, daemon=True)
        self._poll_thread.start()

    def _poll_loop(self) -> None:
        while not self._stop_event.is_set():
            try:
                if self._state.mode == "rest_api" and self._state.connected and self._state.deviceId:
                    did = urllib.parse.quote(self._state.deviceId)
                    events = self._http(
                        "GET",
                        f"/api/CashDevice/GetDeviceStatus?deviceID={did}",
                        timeout=3.0,
                    )
                    if isinstance(events, list) and events:
                        self._handle_itl_events(events)
            except Exception as exc:
                self._state.lastError = str(exc)
                self._log(f"ITL poll error: {exc}", "error")
                time.sleep(1.0)
            time.sleep(0.2)

    def _handle_itl_events(self, events: List[Dict[str, Any]]) -> None:
        changed = False
        for ev in events:
            ev_type = ev.get("type", "")
            if ev_type == "DeviceStatusResponse":
                new_state = str(ev.get("stateAsString", ""))
                if new_state and new_state != self._state.deviceState:
                    self._state.deviceState = new_state
                    changed = True
                self._state.lastEvent = ev.get("message") or new_state
                self._emit("cash_event", ev)
            elif ev_type == "CashEventResponse":
                kind = str(ev.get("eventTypeAsString", ""))
                raw_val = float(ev.get("value", 0) or 0)
                amount = raw_val / self._state.minorUnitDivisor
                if kind in ("STORED", "STACKED", "VALUE_ADDED", "COIN_CREDIT"):
                    with self._lock:
                        self._state.insertedAmount = round(self._state.insertedAmount + amount, 2)
                    changed = True
                elif kind == "DISPENSED":
                    with self._lock:
                        self._state.dispensedAmount = round(self._state.dispensedAmount + amount, 2)
                    changed = True
                self._state.lastEvent = f"{kind}: {amount:.2f} {ev.get('countryCode', self._state.currency)}"
                self._log(f"ITL Event: {self._state.lastEvent}")
                self._emit(
                    "cash_event",
                    {**ev, "normalizedAmount": amount, "totalInserted": self._state.insertedAmount},
                )
        if changed:
            self._broadcast_status()

    def start_payin(self, target_amount: float, currency: Optional[str] = None) -> Dict[str, Any]:
        if not self._state.connected:
            self.connect(simulate=True)
        if currency:
            self._state.currency = currency
        with self._lock:
            self._state.targetAmount = round(float(target_amount), 2)
            self._state.insertedAmount = 0.0
            self._state.dispensedAmount = 0.0

        if self._state.mode == "rest_api":
            did = urllib.parse.quote(self._state.deviceId)
            self._http("POST", f"/api/CashDevice/EnableAcceptor?deviceID={did}")

        self._state.acceptorEnabled = True
        self._state.deviceState = "ACCEPTING"
        self._state.lastEvent = f"Waiting for cash: {self._state.targetAmount:.2f} {self._state.currency}"
        self._log(self._state.lastEvent)
        return self._broadcast_status()

    def stop_payin(self) -> Dict[str, Any]:
        if not self._state.connected:
            return self._broadcast_status()
        if self._state.mode == "rest_api":
            did = urllib.parse.quote(self._state.deviceId)
            self._http("POST", f"/api/CashDevice/DisableAcceptor?deviceID={did}")
        self._state.acceptorEnabled = False
        self._state.deviceState = "IDLE"
        self._state.lastEvent = "Acceptor disabled"
        self._log("ITL Acceptor disabled")
        return self._broadcast_status()

    def dispense_value(self, amount: float, currency: Optional[str] = None) -> Dict[str, Any]:
        if not self._state.connected:
            self.connect(simulate=True)
        curr = currency or self._state.currency
        raw_val = int(round(float(amount) * self._state.minorUnitDivisor))
        if raw_val <= 0:
            return self._broadcast_status()

        if self._state.mode == "simulator":
            self._state.deviceState = "DISPENSING"
            self._broadcast_status()
            self._state.dispensedAmount = round(self._state.dispensedAmount + float(amount), 2)
            self._state.deviceState = "IDLE"
            self._state.lastEvent = f"DISPENSED: {float(amount):.2f} {curr} (SIM)"
            self._emit(
                "cash_event",
                {
                    "type": "CashEventResponse",
                    "eventTypeAsString": "DISPENSED",
                    "value": raw_val,
                    "countryCode": curr,
                    "normalizedAmount": float(amount),
                    "message": self._state.lastEvent,
                },
            )
            self._log(self._state.lastEvent)
            return self._broadcast_status()

        did = urllib.parse.quote(self._state.deviceId)
        self._http("POST", f"/api/CashDevice/EnablePayout?deviceID={did}")
        self._http(
            "POST",
            f"/api/CashDevice/DispenseValue?deviceID={did}",
            {"Value": raw_val, "CountryCode": curr},
        )
        self._state.deviceState = "DISPENSING"
        self._state.lastEvent = f"Dispensing {float(amount):.2f} {curr}..."
        self._log(self._state.lastEvent)
        return self._broadcast_status()

    def get_levels(self) -> Dict[str, Any]:
        if not self._state.connected:
            self.connect(simulate=True)
        if self._state.mode == "rest_api":
            did = urllib.parse.quote(self._state.deviceId)
            resp = self._http("GET", f"/api/CashDevice/GetAllLevels?deviceID={did}")
            if isinstance(resp, dict) and isinstance(resp.get("levels"), list):
                self._state.levels = resp["levels"]
        return self._broadcast_status()

    def simulate_note_insert(self, amount: float) -> Dict[str, Any]:
        if not self._state.connected:
            self.connect(simulate=True)
        raw_val = int(round(float(amount) * self._state.minorUnitDivisor))
        self._handle_itl_events(
            [
                {"type": "DeviceStatusResponse", "stateAsString": "ACCEPTING", "message": "Accepting note"},
                {
                    "type": "CashEventResponse",
                    "eventTypeAsString": "ESCROW",
                    "value": raw_val,
                    "countryCode": self._state.currency,
                    "message": f"Note in escrow: {amount:.2f} {self._state.currency}",
                },
                {
                    "type": "CashEventResponse",
                    "eventTypeAsString": "STORED",
                    "value": raw_val,
                    "countryCode": self._state.currency,
                    "message": f"Note stored: {amount:.2f} {self._state.currency}",
                },
                {
                    "type": "DeviceStatusResponse",
                    "stateAsString": "ACCEPTING" if self._state.acceptorEnabled else "IDLE",
                    "message": "Ready",
                },
            ]
        )
        return self._broadcast_status()

    def simulate_note_reject(self, reason: str = "Channel Inhibit / Unrecognized Note") -> Dict[str, Any]:
        if not self._state.connected:
            self.connect(simulate=True)
        self._handle_itl_events(
            [
                {
                    "type": "CashEventResponse",
                    "eventTypeAsString": "REJECTED",
                    "value": 0,
                    "countryCode": self._state.currency,
                    "message": f"Note rejected: {reason}",
                }
            ]
        )
        return self._broadcast_status()
