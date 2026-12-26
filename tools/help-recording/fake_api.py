"""Stand-in for the DynamicONE Driver / Mobile API, used ONLY to record the in-app help videos (docs/35).

It answers the debug app over HTTPS on localhost with invented data (no real driver, customer, plate or
container), so the videos show the screens drivers really use without touching production. It is never part
of the app and never a model for the backend: shapes follow the app's DTOs, behaviour is the bare minimum
for one import trip (terminal pick-up, unloading, empty return).

    python fake_api.py --cert cert.pem --key key.pem [--port 7443] [--lang tr] [--help-dir <repo>/help]

Reset the scenario without restarting: GET /__reset (optionally ?lang=ru to change the account language)
"""
from __future__ import annotations

import argparse
import hashlib
import json
import re
import ssl
import sys
import threading
from datetime import datetime, timedelta, timezone
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from pathlib import Path
from urllib.parse import parse_qs, urlparse

DRIVER = "/api/driver/v1"
MOBILE = "/api/mobile/v1"
LOCK = threading.Lock()


def utc(offset_minutes: int = 0) -> str:
    return (datetime.now(timezone.utc) + timedelta(minutes=offset_minutes)).strftime("%Y-%m-%dT%H:%M:%SZ")


class Scenario:
    """One import trip of an invented driver."""

    def __init__(self, lang: str):
        self.lang = lang
        self.reset()

    def reset(self):
        self.version = 1
        self.assignment = "Confirmed"
        self.trip_status = "Assigned"
        self.stops = [
            {"id": "stop-1", "sequence": 1, "activity": "Pickup", "status": "Planned", "location": "Baltic Container Terminal",
             "address": "Terminal Gate 2, Gdansk", "latitude": 54.3812, "longitude": 18.7135, "plannedArrivalUtc": utc(40),
             "reference": "REL-48213"},
            {"id": "stop-2", "sequence": 2, "activity": "Unload", "status": "Planned", "location": "Nordwind Logistics",
             "address": "Magazynowa 12, Poznan", "latitude": 52.4064, "longitude": 16.9252, "plannedArrivalUtc": utc(300),
             "reference": "PO-77120"},
            {"id": "stop-3", "sequence": 3, "activity": "EmptyReturn", "status": "Planned", "location": "Baltic Container Terminal",
             "address": "Empty Depot, Gdansk", "latitude": 54.3790, "longitude": 18.7102, "plannedArrivalUtc": utc(620),
             "reference": None},
        ]
        self.slots = [
            self._slot("s1-container", "Container", "stop-1", True),
            self._slot("s1-interchange", "Interchange", "stop-1", True),
            self._slot("s2-cmr", "Cmr", "stop-2", True),
            self._slot("s3-interchange", "Interchange", "stop-3", True),
            self._slot("other", "Other", None, False),
        ]
        self.receipts = []
        self.messages = [
            {"id": "m-1", "driverId": "driver-1", "tripId": None, "direction": "ToDriver", "createdAtUtc": utc(-35), "readAtUtc": None,
             "senderDisplayName": "Planning",
             "body": {"tr": "Günaydın. Konteyner hazır, terminalde 2 numaralı kapıyı kullanın.",
                      "en": "Good morning. The container is ready, use gate 2 at the terminal.",
                      "pl": "Dzień dobry. Kontener jest gotowy, proszę użyć bramy nr 2.",
                      "ru": "Доброе утро. Контейнер готов, используйте ворота № 2."}},
        ]

    @staticmethod
    def _slot(key, type_, stop_id, required):
        return {"slot": key, "type": type_, "label": type_, "stopId": stop_id, "containerId": None, "required": required,
                "state": "Missing" if required else "NotRequired", "documentId": None, "fileName": None, "reviewNote": None, "revision": None}

    # --- views -------------------------------------------------------------------------------------------------

    def location(self, stop):
        return {"stopId": stop["id"], "name": stop["location"], "latitude": stop["latitude"], "longitude": stop["longitude"],
                "coordinateStatus": "Available"}

    def current_stop(self):
        return next((s for s in self.stops if s["status"] not in ("Completed", "Skipped")), None)

    def summary(self):
        current = self.current_stop()
        return {"id": "trip-1", "tripNumber": "TRP-2026-1842", "orderNumber": "ORD-55017", "status": self.trip_status,
                "assignmentStatus": self.assignment, "vehicleRegistration": "PZ 4821X", "vehicleCompanyCode": "DYNA88",
                "assignedFromUtc": utc(-60), "origin": self.location(self.stops[0]), "destination": self.location(self.stops[-1]),
                "nextStop": self.location(current) if current else None}

    def detail(self):
        return {"trip": self.summary(), "instructions": None, "stops": self.stops,
                "containers": [{"id": "cont-1", "number": "DEMU 482173 5", "sealNumber": None}]}

    def execution(self):
        actions = []
        if self.assignment == "Active" and self.trip_status == "Assigned":
            actions.append({"code": "Start", "label": "Start", "stopId": None, "containerId": None, "canExecute": True, "blockingDocumentSlots": []})
        if self.trip_status == "InProgress":
            stop = self.current_stop()
            if stop:
                blocking = [s["slot"] for s in self.slots if s["stopId"] == stop["id"] and s["required"] and s["state"] in ("Missing", "Rejected")]
                actions.append({"code": "CompleteStop", "label": "Complete stop", "stopId": stop["id"], "containerId": None,
                                "canExecute": not blocking, "blockingDocumentSlots": blocking, "stopName": stop["location"]})
            actions.append({"code": "Problem", "label": "Report a problem", "stopId": None, "containerId": None, "canExecute": True,
                            "blockingDocumentSlots": []})
        return {"tripId": "trip-1", "version": f"v{self.version}", "status": self.trip_status, "workflow": "TripActions",
                "availableActions": actions, "documents": self.slots, "trailerConfirmationRequired": False}

    # --- commands ----------------------------------------------------------------------------------------------

    def accept(self):
        if self.assignment == "Confirmed":
            self.assignment = "Active"
            self.version += 1

    def act(self, body):
        code = body.get("action")
        if code == "Start" and self.trip_status == "Assigned":
            self.accept()
            self.trip_status = "InProgress"
            self.stops[0]["status"] = "EnRoute"
        elif code == "CompleteStop":
            stop = next((s for s in self.stops if s["id"] == body.get("stopId")), None)
            if stop is None:
                return 400, "invalid_action"
            if any(s["stopId"] == stop["id"] and s["required"] and s["state"] in ("Missing", "Rejected") for s in self.slots):
                return 409, "required_documents_missing"
            stop["status"] = "Completed"
            stop["actualDepartureUtc"] = utc()
            nxt = self.current_stop()
            if nxt:
                nxt["status"] = "EnRoute"
            else:
                self.trip_status = "Completed"
                self.assignment = "Completed"
        elif code not in ("Problem", "Rest"):
            return 400, "invalid_action"
        self.version += 1
        self.receipts.insert(0, {"id": f"r-{len(self.receipts) + 1}", "action": code, "stopId": body.get("stopId"), "containerId": None,
                                 "note": body.get("note"), "receivedAtUtc": utc(), "observedAtUtc": body.get("observedAtUtc"),
                                 "latitude": None, "longitude": None, "accuracyMeters": None})
        return 200, None

    def upload(self, slot_key):
        slot = next((s for s in self.slots if s["slot"] == slot_key), None)
        if slot is None:
            return False
        number = sum(1 for s in self.slots if s["documentId"]) + 1
        slot.update(state="PendingReview", documentId=f"doc-{number}", fileName=f"doc-{number}.jpg", revision=f"rev-{number}")
        self.version += 1
        return True

    def message_list(self):
        return [dict(m, body=m["body"].get(self.lang, m["body"]["en"]) if isinstance(m["body"], dict) else m["body"]) for m in self.messages]


class Handler(BaseHTTPRequestHandler):
    scenario: Scenario
    help_dir: Path | None = None
    protocol_version = "HTTP/1.1"

    def log_message(self, fmt, *args):
        sys.stderr.write("%s %s\n" % (self.command, self.path))

    # --- plumbing ----------------------------------------------------------------------------------------------

    def send_json(self, payload, status=200):
        data = json.dumps(payload, ensure_ascii=False).encode("utf-8")
        self.send_response(status)
        self.send_header("Content-Type", "application/json; charset=utf-8")
        self.send_header("Content-Length", str(len(data)))
        self.end_headers()
        self.wfile.write(data)

    def send_empty(self, status=204):
        self.send_response(status)
        self.send_header("Content-Length", "0")
        self.end_headers()

    def problem(self, status, code):
        data = json.dumps({"type": "about:blank", "title": code, "status": status, "code": code, "traceId": "recording"}).encode()
        self.send_response(status)
        self.send_header("Content-Type", "application/problem+json")
        self.send_header("Content-Length", str(len(data)))
        self.end_headers()
        self.wfile.write(data)

    def body(self) -> bytes:
        length = int(self.headers.get("Content-Length") or 0)
        return self.rfile.read(length) if length else b""

    def page(self, items):
        return {"items": items, "page": 1, "pageSize": 50, "hasMore": False}

    @staticmethod
    def tokens():
        return {"tokenType": "Bearer", "accessToken": "recording-access", "expiresIn": 3600, "refreshToken": "recording-refresh",
                "refreshTokenExpiresAtUtc": utc(60 * 24 * 30), "mustChangePassword": False}

    # --- routes ------------------------------------------------------------------------------------------------

    def do_GET(self):
        url = urlparse(self.path)
        path, s = url.path, self.scenario
        with LOCK:
            if path == "/__reset":
                lang = parse_qs(url.query).get("lang")
                if lang:
                    s.lang = lang[0]
                s.reset()
                return self.send_json({"reset": True, "lang": s.lang})
            if path in (f"{MOBILE}/me", f"{DRIVER}/me"):
                return self.send_json({"userId": "user-1", "employeeId": "emp-1", "driverId": "driver-1", "displayName": "Marek Kowalski",
                                       "preferredLanguageCode": s.lang, "languageCode": s.lang, "modules": ["driver"],
                                       "assignedVehicle": {"vehicleId": "veh-88", "companyCode": "DYNA88", "registrationNumber": "PZ 4821X"},
                                       "photoSha256": None, "jobTitle": None})
            if path == f"{DRIVER}/health":
                return self.send_json({"status": "Healthy", "apiVersion": "1", "checkedAtUtc": utc()})
            if path == f"{DRIVER}/trips":
                completed = parse_qs(url.query).get("includeCompleted", ["false"])[0] == "true"
                show = completed or s.trip_status != "Completed"
                return self.send_json(self.page([s.summary()] if show else []))
            if path == f"{DRIVER}/trips/trip-1":
                return self.send_json(s.detail())
            if path == f"{DRIVER}/trips/trip-1/stops":
                return self.send_json(s.stops)
            if path == f"{DRIVER}/trips/trip-1/execution":
                return self.send_json(s.execution())
            if path == f"{DRIVER}/trips/trip-1/actions":
                return self.send_json(self.page(s.receipts))
            if path == f"{DRIVER}/trips/trip-1/document-requirements":
                return self.send_json(s.slots)
            if path == f"{DRIVER}/trips/trip-1/documents":
                docs = [{"id": x["documentId"], "type": x["type"], "fileName": x["fileName"], "contentType": "image/jpeg", "submittedAtUtc": utc()}
                        for x in s.slots if x["documentId"]]
                return self.send_json(self.page(docs))
            if path == f"{DRIVER}/trips/trip-1/trailers":
                return self.send_json({"tripId": "trip-1", "version": f"v{s.version}", "plannedTrailerId": None, "confirmedTrailerId": None,
                                       "confirmedAtUtc": None, "canConfirm": False, "trailers": []})
            if path == f"{DRIVER}/messages":
                query = parse_qs(url.query)
                items = s.message_list()
                if "tripId" in query:
                    items = [m for m in items if m["tripId"] == query["tripId"][0]]
                return self.send_json(self.page(items))
            if path == f"{DRIVER}/assigned-vehicle/position":
                return self.send_json({"status": "Available", "vehicle": {"vehicleId": "veh-88", "companyCode": "DYNA88", "registrationNumber": "PZ 4821X"},
                                       "position": {"latitude": 54.3721, "longitude": 18.6386, "positionTimeUtc": utc(-2), "receivedAtUtc": utc(-2)}})
            if path == f"{MOBILE}/help/videos":
                return self.help_list(parse_qs(url.query).get("language", ["en"])[0])
            match = re.fullmatch(f"{MOBILE}/help/videos/([a-z0-9-]+)/content", path)
            if match:
                return self.help_content(match.group(1), parse_qs(url.query).get("language", ["en"])[0])
        self.problem(404, "not_found")

    def do_POST(self):
        path, s = urlparse(self.path).path, self.scenario
        raw = self.body()
        with LOCK:
            if path in (f"{MOBILE}/auth/login", f"{DRIVER}/auth/login", f"{MOBILE}/auth/refresh", f"{DRIVER}/auth/refresh"):
                return self.send_json(self.tokens())
            if path in (f"{MOBILE}/auth/logout", f"{DRIVER}/auth/logout", f"{MOBILE}/me/devices", f"{DRIVER}/me/devices"):
                return self.send_empty()
            if path == f"{DRIVER}/trips/trip-1/accept":
                s.accept()
                return self.send_json({"succeeded": True, "message": "OK"})
            if path == f"{DRIVER}/trips/trip-1/actions":
                status, code = s.act(json.loads(raw or b"{}"))
                if status != 200:
                    return self.problem(status, code)
                return self.send_json({"succeeded": True, "code": "recorded", "message": "Action recorded.", "version": f"v{s.version}"})
            if path == f"{DRIVER}/trips/trip-1/document-slots":
                match = re.search(rb'name="slot"\r\n(?:[^\r\n]+\r\n)*\r\n([^\r\n]+)\r\n', raw)
                if match and s.upload(match.group(1).decode()):
                    return self.send_json({"succeeded": True, "code": "recorded", "message": "Document stored.", "version": f"v{s.version}"})
                return self.problem(400, "invalid_slot")
            if re.fullmatch(f"{DRIVER}/messages/[^/]+/read", path):
                for m in s.messages:
                    if path.endswith(f"/{m['id']}/read"):
                        m["readAtUtc"] = utc()
                return self.send_empty()
            if path == f"{DRIVER}/messages":
                body = json.loads(raw or b"{}")
                s.messages.append({"id": f"m-{len(s.messages) + 1}", "driverId": "driver-1", "tripId": body.get("tripId"), "direction": "FromDriver",
                                   "createdAtUtc": utc(), "readAtUtc": None, "senderDisplayName": None, "body": body.get("body", "")})
                return self.send_json({"succeeded": True, "code": "recorded", "message": "Sent.", "version": None})
        self.problem(404, "not_found")

    def do_DELETE(self):
        self.body()
        self.send_empty()

    # --- help videos (docs/35), so the in-app screen can be tried against this server too ------------------------

    def help_videos(self, language):
        """(sort order, item, file) per video: the recording in [language], else English, else the first there is."""
        found = []
        if self.help_dir and self.help_dir.is_dir():
            for definition in sorted(self.help_dir.glob("*/definition.json")):
                data = json.loads(definition.read_text(encoding="utf-8"))
                languages = data.get("languages", {})
                videos = self.help_dir / "out" / "videos" / data["id"]
                pick = next((code for code in (language, "en", *languages) if code in languages and (videos / f"{code}.mp4").is_file()), None)
                if pick is None:
                    continue
                texts, content = languages[pick], (videos / f"{pick}.mp4").read_bytes()
                found.append((data.get("sortOrder", 0), {
                    "id": data["id"], "title": texts["title"], "summary": texts.get("summary"), "language": pick,
                    "durationSeconds": texts.get("durationSeconds"), "sizeBytes": len(content),
                    "sha256": hashlib.sha256(content).hexdigest().upper(), "steps": texts.get("steps", [])}, content))
        return sorted(found, key=lambda entry: entry[0])

    def help_list(self, language):
        self.send_json({"items": [item for _, item, _ in self.help_videos(language)]})

    def help_content(self, video_id, language):
        content = next((data for _, item, data in self.help_videos(language) if item["id"] == video_id and item["language"] == language), None)
        if content is None:
            return self.problem(404, "help_video_not_found")
        self.send_response(200)
        self.send_header("Content-Type", "video/mp4")
        self.send_header("Content-Length", str(len(content)))
        self.send_header("ETag", hashlib.sha256(content).hexdigest().upper())
        self.end_headers()
        self.wfile.write(content)


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("--cert", required=True)
    parser.add_argument("--key", required=True)
    parser.add_argument("--port", type=int, default=7443)
    parser.add_argument("--lang", default="tr")
    parser.add_argument("--help-dir")
    args = parser.parse_args()

    Handler.scenario = Scenario(args.lang)
    Handler.help_dir = Path(args.help_dir) if args.help_dir else None
    server = ThreadingHTTPServer(("127.0.0.1", args.port), Handler)
    context = ssl.SSLContext(ssl.PROTOCOL_TLS_SERVER)
    context.load_cert_chain(args.cert, args.key)
    server.socket = context.wrap_socket(server.socket, server_side=True)
    print(f"recording API on https://localhost:{args.port} (lang {args.lang})", flush=True)
    server.serve_forever()


if __name__ == "__main__":
    main()
