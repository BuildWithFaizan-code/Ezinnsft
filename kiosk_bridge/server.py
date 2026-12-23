"""Local Kiosk Hardware Bridge (WebSocket + HTTP) for EZinn Hotel Kiosk.

Zero external dependencies (Python 3.9+ stdlib only):
- Serves WebSocket (RFC 6455) on ws://localhost:8765/ws for real-time browser I/O
- Serves HTTP REST on http://localhost:8765/health, /status, /command (with CORS)
- Wraps:
  * K720 / K730 / K750 Card Dispenser (Windows K720_Dll.dll / serial / simulator)
  * ITL Cash In/Out (ITL CashDevice-RestAPI / simulator)
  * ID Scanner & Receipt Printer event adapters (ready for KR160 & Masung DLLs)
"""

from __future__ import annotations

import argparse
import asyncio
import base64
import hashlib
import json
import struct
import time
import uuid
from typing import Any, Dict, Optional, Set

from itl_driver import ITLDriver
from k720_driver import K720Driver

WS_GUID = "258EAFA5-E914-47DA-95CA-C5AB0DC85B11"


class KioskBridgeServer:
    def __init__(self, auto_simulate: bool = True) -> None:
        self._loop: Optional[asyncio.AbstractEventLoop] = None
        self._clients: Set[asyncio.StreamWriter] = set()
        self._k720 = K720Driver(emit=self._emit_from_thread)
        self._itl = ITLDriver(emit=self._emit_from_thread)
        self._id_scanner_state: Dict[str, Any] = {
            "connected": True,
            "mode": "simulator",
            "status": "READY",
            "lastScan": None,
        }
        self._printer_state: Dict[str, Any] = {
            "connected": True,
            "mode": "browser_and_bridge",
            "status": "READY",
            "lastReceipt": None,
        }

        if auto_simulate:
            self._k720.connect(simulate=True)
            self._itl.connect(simulate=True)

    def _emit_from_thread(self, event: str, data: Dict[str, Any]) -> None:
        if self._loop is None:
            return
        asyncio.run_coroutine_threadsafe(self.broadcast(event, data), self._loop)

    async def broadcast(self, event: str, data: Dict[str, Any]) -> None:
        if not self._clients:
            return
        msg = json.dumps(
            {
                "type": "event",
                "event": event,
                "timestamp": int(time.time() * 1000),
                "data": data,
            }
        )
        dead: list[asyncio.StreamWriter] = []
        frame = self._encode_ws_frame(msg.encode("utf-8"))
        for writer in list(self._clients):
            try:
                writer.write(frame)
                await writer.drain()
            except Exception:
                dead.append(writer)
        for writer in dead:
            self._clients.discard(writer)

    def snapshot(self) -> Dict[str, Any]:
        return {
            "bridgeVersion": "1.0.0",
            "cardDispenser": self._k720.state.to_dict(),
            "cashDevice": self._itl.state.to_dict(),
            "idScanner": self._id_scanner_state,
            "receiptPrinter": self._printer_state,
        }

    def execute_action_sync(self, action: str, params: Dict[str, Any]) -> Any:
        # --- System / Snapshot ---
        if action == "get_snapshot":
            return self.snapshot()

        # --- K720 Card Dispenser ---
        if action == "card_connect":
            return self._k720.connect(
                port=str(params.get("port", "COM1")),
                baud_rate=int(params.get("baudRate", 9600)),
                mac_addr=int(params.get("macAddr", 0)),
                usb_mode=bool(params.get("usbMode", False)),
                simulate=bool(params.get("simulate", False)),
            )
        if action == "card_disconnect":
            return self._k720.disconnect()
        if action == "card_status":
            return self._k720.query_sensor()
        if action == "card_send_cmd":
            cmd = str(params.get("cmd", "AP")).upper()
            return self._k720.send_cmd(cmd)
        if action == "card_read_uid":
            return {"uid": self._k720.read_s50_uid(), "status": self._k720.state.to_dict()}
        if action == "card_write_room":
            return self._k720.write_room_key(
                room_number=str(params.get("roomNumber", "402")),
                guest_name=str(params.get("guestName", "GUEST")),
            )
        if action == "card_issue":
            return self._k720.issue_room_card(
                room_number=str(params.get("roomNumber", "402")),
                guest_name=str(params.get("guestName", "GUEST")),
            )
        if action == "card_accept_front":
            return self._k720.accept_and_read_front_card()
        if action == "card_recycle":
            cmd = "DB" if params.get("toBox") else "CP"
            return self._k720.send_cmd(cmd)
        if action == "card_reset":
            return self._k720.send_cmd("RS")

        # --- ITL Cash In / Out ---
        if action == "cash_connect":
            return self._itl.connect(
                base_url=str(params.get("baseUrl", "http://localhost:5000")),
                com_port=str(params.get("comPort", "COM5")),
                ssp_address=int(params.get("sspAddress", 0)),
                currency=str(params.get("currency", "USD")),
                minor_unit_divisor=int(params.get("minorUnitDivisor", 100)),
                username=str(params.get("username", "admin")),
                password=str(params.get("password", "password")),
                simulate=bool(params.get("simulate", False)),
            )
        if action == "cash_disconnect":
            return self._itl.disconnect()
        if action == "cash_start_payin":
            return self._itl.start_payin(
                target_amount=float(params.get("targetAmount", 0)),
                currency=params.get("currency"),
            )
        if action == "cash_stop_payin":
            return self._itl.stop_payin()
        if action == "cash_dispense":
            return self._itl.dispense_value(
                amount=float(params.get("amount", 0)),
                currency=params.get("currency"),
            )
        if action == "cash_levels":
            return self._itl.get_levels()
        if action == "sim_cash_insert":
            return self._itl.simulate_note_insert(float(params.get("amount", 50)))
        if action == "sim_cash_reject":
            return self._itl.simulate_note_reject(str(params.get("reason", "Note rejected")))

        # --- ID Scanner (Adapter ready for KR160 DLL) ---
        if action in ("id_scan_start", "sim_id_scan"):
            scan_data = {
                "fullName": str(params.get("fullName", "Aarav Mehta")),
                "email": str(params.get("email", "aarav.mehta@example.com")),
                "phone": str(params.get("phone", "+1 (555) 234-8890")),
                "documentNumber": str(params.get("documentNumber", f"P{uuid.uuid4().hex[:7].upper()}")),
                "nationality": str(params.get("nationality", "IND")),
                "expiryDate": str(params.get("expiryDate", "2031-08-19")),
                "documentType": str(params.get("documentType", "PASSPORT")),
                "source": "simulator" if action == "sim_id_scan" else "scanner",
                "timestamp": int(time.time() * 1000),
            }
            self._id_scanner_state["lastScan"] = scan_data
            self._emit_from_thread("id_scan_result", scan_data)
            self._emit_from_thread(
                "log",
                {
                    "device": "id_scanner",
                    "level": "info",
                    "message": f"ID captured: {scan_data['fullName']} ({scan_data['documentNumber']})",
                },
            )
            return scan_data

        # --- Receipt Printer (Adapter ready for Masung Windows DLL) ---
        if action == "receipt_print":
            receipt = {
                "receiptId": f"RCP-{uuid.uuid4().hex[:6].upper()}",
                "guestName": str(params.get("guestName", "Valued Guest")),
                "roomNumber": str(params.get("roomNumber", "Suite 402")),
                "paymentMethod": str(params.get("paymentMethod", "Cash")),
                "amountPaid": float(params.get("amountPaid", 0)),
                "changeDispensed": float(params.get("changeDispensed", 0)),
                "cardUid": str(params.get("cardUid", "")),
                "printedAt": int(time.time() * 1000),
            }
            self._printer_state["lastReceipt"] = receipt
            self._emit_from_thread("receipt_printed", receipt)
            self._emit_from_thread(
                "log",
                {
                    "device": "receipt_printer",
                    "level": "info",
                    "message": f"Receipt queued/printed: {receipt['receiptId']} for {receipt['roomNumber']}",
                },
            )
            return receipt

        raise ValueError(f"Unknown action: {action}")

    async def handle_connection(
        self, reader: asyncio.StreamReader, writer: asyncio.StreamWriter
    ) -> None:
        try:
            raw_head = await reader.readuntil(b"\r\n\r\n")
        except Exception:
            writer.close()
            return

        head_text = raw_head.decode("utf-8", errors="replace")
        lines = head_text.split("\r\n")
        if not lines:
            writer.close()
            return

        request_line = lines[0].split(" ")
        if len(request_line) < 2:
            writer.close()
            return
        method, path = request_line[0].upper(), request_line[1]

        headers: Dict[str, str] = {}
        for line in lines[1:]:
            if ":" in line:
                k, v = line.split(":", 1)
                headers[k.strip().lower()] = v.strip()

        if headers.get("upgrade", "").lower() == "websocket":
            await self._handle_websocket(reader, writer, headers)
            return

        await self._handle_http(reader, writer, method, path, headers)

    async def _handle_http(
        self,
        reader: asyncio.StreamReader,
        writer: asyncio.StreamWriter,
        method: str,
        path: str,
        headers: Dict[str, str],
    ) -> None:
        content_length = int(headers.get("content-length", "0") or "0")
        body = b""
        if content_length > 0:
            body = await reader.readexactly(content_length)

        status = "200 OK"
        payload: Dict[str, Any] = {"ok": True}

        try:
            if method == "OPTIONS":
                await self._send_http(writer, "204 No Content", b"")
                return
            if method == "GET" and path.startswith("/health"):
                payload = {"ok": True, "service": "ezinn-kiosk-bridge"}
            elif method == "GET" and path.startswith("/status"):
                payload = {"ok": True, "data": self.snapshot()}
            elif method == "POST" and path.startswith("/command"):
                req_json = json.loads(body.decode("utf-8") or "{}")
                action = str(req_json.get("action", ""))
                params = req_json.get("params") or {}
                result = await self._loop.run_in_executor(
                    None, self.execute_action_sync, action, params
                )
                payload = {"ok": True, "data": result}
            else:
                status = "404 Not Found"
                payload = {"ok": False, "error": f"Unknown route {method} {path}"}
        except Exception as exc:
            status = "400 Bad Request"
            payload = {"ok": False, "error": str(exc)}

        await self._send_http(writer, status, json.dumps(payload).encode("utf-8"))

    async def _send_http(
        self, writer: asyncio.StreamWriter, status: str, body: bytes
    ) -> None:
        resp_headers = (
            f"HTTP/1.1 {status}\r\n"
            "Content-Type: application/json\r\n"
            "Access-Control-Allow-Origin: *\r\n"
            "Access-Control-Allow-Methods: GET, POST, OPTIONS\r\n"
            "Access-Control-Allow-Headers: Content-Type, Authorization\r\n"
            f"Content-Length: {len(body)}\r\n"
            "Connection: close\r\n\r\n"
        ).encode("utf-8")
        writer.write(resp_headers + body)
        await writer.drain()
        writer.close()

    async def _handle_websocket(
        self,
        reader: asyncio.StreamReader,
        writer: asyncio.StreamWriter,
        headers: Dict[str, str],
    ) -> None:
        ws_key = headers.get("sec-websocket-key", "")
        accept = base64.b64encode(
            hashlib.sha1((ws_key + WS_GUID).encode("utf-8")).digest()
        ).decode("ascii")
        handshake = (
            "HTTP/1.1 101 Switching Protocols\r\n"
            "Upgrade: websocket\r\n"
            "Connection: Upgrade\r\n"
            f"Sec-WebSocket-Accept: {accept}\r\n\r\n"
        ).encode("utf-8")
        writer.write(handshake)
        await writer.drain()

        self._clients.add(writer)
        snapshot_msg = json.dumps(
            {
                "type": "event",
                "event": "snapshot",
                "timestamp": int(time.time() * 1000),
                "data": self.snapshot(),
            }
        )
        writer.write(self._encode_ws_frame(snapshot_msg.encode("utf-8")))
        await writer.drain()

        try:
            while True:
                opcode, data = await self._read_ws_frame(reader)
                if opcode == 0x8:  # Close
                    break
                if opcode == 0x9:  # Ping -> Pong
                    writer.write(self._encode_ws_frame(data, opcode=0xA))
                    await writer.drain()
                    continue
                if opcode != 0x1:  # Text frame only
                    continue

                req = json.loads(data.decode("utf-8"))
                req_id = req.get("id")
                action = str(req.get("action", ""))
                params = req.get("params") or {}
                try:
                    result = await self._loop.run_in_executor(
                        None, self.execute_action_sync, action, params
                    )
                    resp = {"type": "response", "id": req_id, "ok": True, "data": result}
                except Exception as exc:
                    resp = {"type": "response", "id": req_id, "ok": False, "error": str(exc)}
                writer.write(self._encode_ws_frame(json.dumps(resp).encode("utf-8")))
                await writer.drain()
        except Exception:
            pass
        finally:
            self._clients.discard(writer)
            try:
                writer.close()
            except Exception:
                pass

    @staticmethod
    def _encode_ws_frame(payload: bytes, opcode: int = 0x1) -> bytes:
        header = bytearray([0x80 | opcode])
        length = len(payload)
        if length < 126:
            header.append(length)
        elif length < 65536:
            header.append(126)
            header.extend(struct.pack("!H", length))
        else:
            header.append(127)
            header.extend(struct.pack("!Q", length))
        return bytes(header) + payload

    @staticmethod
    async def _read_ws_frame(reader: asyncio.StreamReader) -> tuple[int, bytes]:
        b1, b2 = await reader.readexactly(2)
        opcode = b1 & 0x0F
        masked = bool(b2 & 0x80)
        length = b2 & 0x7F
        if length == 126:
            length = struct.unpack("!H", await reader.readexactly(2))[0]
        elif length == 127:
            length = struct.unpack("!Q", await reader.readexactly(8))[0]
        mask_key = await reader.readexactly(4) if masked else b""
        payload = bytearray(await reader.readexactly(length))
        if masked:
            for i in range(length):
                payload[i] ^= mask_key[i % 4]
        return opcode, bytes(payload)

    async def serve(self, host: str, port: int) -> None:
        self._loop = asyncio.get_running_loop()
        server = await asyncio.start_server(self.handle_connection, host, port)
        print(f"EZinn Kiosk Hardware Bridge listening on ws://{host}:{port}/ws and http://{host}:{port}")
        async with server:
            await server.serve_forever()


def main() -> None:
    parser = argparse.ArgumentParser(description="EZinn Kiosk Local Hardware Bridge")
    parser.add_argument("--host", default="0.0.0.0", help="Bind host (default 0.0.0.0)")
    parser.add_argument("--port", type=int, default=8765, help="Port (default 8765)")
    parser.add_argument(
        "--no-sim",
        action="store_true",
        help="Do not auto-connect in simulator mode on startup",
    )
    args = parser.parse_args()

    bridge = KioskBridgeServer(auto_simulate=not args.no_sim)
    try:
        asyncio.run(bridge.serve(args.host, args.port))
    except KeyboardInterrupt:
        print("\nBridge stopped.")


if __name__ == "__main__":
    main()
