"""Published hazard areas and map tiles.

Only outlines that a source actually publishes are returned: nothing here draws, widens or guesses an area.
Outlines are thinned (never moved by more than ~200 m) so that a phone can download and draw them.
"""
from __future__ import annotations

import logging
import re
import time
import xml.etree.ElementTree as ET
from collections import OrderedDict
from datetime import datetime, timedelta, timezone
from threading import Lock

import httpx

from . import providers
from .config import get_settings
from .providers import SourceError, cached, utc_now

# httpx logs full request URLs at INFO, and the tile URL carries the API key.
logging.getLogger("httpx").setLevel(logging.WARNING)

_SACHET = "https://sachet.ndma.gov.in/cap_public_website"
_GDACS_GEOMETRY = "https://www.gdacs.org/gdacsapi/api/polygons/getgeometry"
_GDACS_EVENT = re.compile(r"^gdacs-(EQ|FL|TC|WF|VO|DR|TS)-(\d{1,10})$")
_CAP = {"cap": "urn:oasis:names:tc:emergency:cap:1.2"}
_IST = timezone(timedelta(hours=5, minutes=30))
TOLERANCE = 0.002  # degrees, about 200 m


# ------------------------------------------------------------------ geometry

def simplify(ring: list, tolerance: float = TOLERANCE) -> list:
    """Douglas-Peucker on [lon, lat] points; a closed ring stays closed with at least four points."""
    points = [[round(float(p[0]), 4), round(float(p[1]), 4)] for p in ring]
    if len(points) <= 8:
        return points
    keep = [False] * len(points)
    keep[0] = keep[-1] = True
    # A closed ring starts and ends on the same point, so split it at the point furthest from the start.
    far = max(range(len(points)), key=lambda i: (points[i][0] - points[0][0]) ** 2 + (points[i][1] - points[0][1]) ** 2)
    keep[far] = True
    stack = [(0, far), (far, len(points) - 1)]
    while stack:
        first, last = stack.pop()
        ax, ay = points[first]
        bx, by = points[last]
        dx, dy = bx - ax, by - ay
        length = (dx * dx + dy * dy) ** 0.5
        worst, index = 0.0, -1
        for i in range(first + 1, last):
            px, py = points[i]
            if length == 0:
                distance = ((px - ax) ** 2 + (py - ay) ** 2) ** 0.5
            else:
                distance = abs(dy * px - dx * py + bx * ay - by * ax) / length
            if distance > worst:
                worst, index = distance, i
        if worst > tolerance:
            keep[index] = True
            stack.append((first, index))
            stack.append((index, last))
    thinned = [p for p, wanted in zip(points, keep) if wanted]
    if len(thinned) < 4:
        step = max(1, len(points) // 6)
        thinned = points[::step]
        if thinned[-1] != points[-1]:
            thinned.append(points[-1])
    return thinned


def _simplify_geometry(geometry: dict) -> dict | None:
    kind, coordinates = geometry.get("type"), geometry.get("coordinates")
    if kind == "Polygon":
        return {"type": kind, "coordinates": [simplify(r) for r in coordinates]}
    if kind == "MultiPolygon":
        return {"type": kind, "coordinates": [[simplify(r) for r in polygon] for polygon in coordinates]}
    return None  # points and lines are not areas


def _collection(features: list, source: str, **extra) -> dict:
    return {"type": "FeatureCollection", "features": features, "source": source, "fetchedAt": utc_now(), **extra}


# ------------------------------------------------------------------ GDACS event outlines

def _gdacs_kind(event_type: str, cls: str, label: str) -> str | None:
    """Which published polygons are real areas worth drawing."""
    if cls in ("Poly_Affected", "Poly_area"):
        return "affected"
    if event_type == "TC":
        if cls == "Poly_Cones":
            return "forecast"  # uncertainty of the predicted track, not an observed area
        if cls in ("Poly_Green", "Poly_Orange", "Poly_Red") and label.endswith("km/h"):
            return "wind"
    if event_type == "EQ" and cls.startswith("Poly_SMPInt_"):
        try:
            if float(cls.rsplit("_", 1)[1]) >= 4.5:
                return "shaking"
        except ValueError:
            return None
    return None


def gdacs_outline(event: str, episode: int) -> dict:
    match = _GDACS_EVENT.match(event)
    if not match:
        raise SourceError("UNKNOWN_EVENT")
    event_type, event_id = match.groups()

    def load() -> dict:
        data = providers._json("GET", _GDACS_GEOMETRY,
                               params={"eventtype": event_type, "eventid": event_id, "episodeid": episode})
        features = []
        for item in data.get("features", []):
            properties = item.get("properties", {})
            cls = str(properties.get("Class", ""))
            label = str(properties.get("polygonlabel", ""))
            kind = _gdacs_kind(event_type, cls, label)
            if kind is None:
                continue
            geometry = _simplify_geometry(item.get("geometry", {}))
            if geometry is None:
                continue
            level = cls.removeprefix("Poly_") if kind == "wind" else str(properties.get("alertlevel", ""))
            features.append({"type": "Feature", "geometry": geometry,
                             "properties": {"kind": kind, "level": level.upper(), "label": label}})
        return _collection(features, "GDACS")

    return cached(f"outline:{event}:{episode}", 1800, load)


# ------------------------------------------------------------------ official warnings (India, NDMA SACHET)

def _ist(value: str) -> datetime | None:
    """Reads "Sat Dec 05 00:29:00 IST 2026"."""
    parts = str(value).split()
    if len(parts) != 6 or parts[4] != "IST":
        return None
    try:
        return datetime.strptime(" ".join(parts[:4] + parts[5:]), "%a %b %d %H:%M:%S %Y").replace(tzinfo=_IST)
    except ValueError:
        return None


def warnings() -> dict:
    def load() -> dict:
        try:
            data = providers._json("GET", f"{_SACHET}/FetchAllAlertDetails")
        except SourceError as exc:
            return {"warnings": [], "sources": {"NDMA SACHET": exc.code}, "fetchedAt": utc_now()}
        found, now = [], datetime.now(timezone.utc)
        for item in data if isinstance(data, list) else []:
            try:
                lon, lat = (float(v) for v in str(item["centroid"]).split(","))
                start, end = _ist(item.get("effective_start_time")), _ist(item.get("effective_end_time"))
                if end is not None and end < now:
                    continue
                found.append({
                    "id": str(int(item["identifier"])),
                    "source": "NDMA SACHET",
                    "sender": str(item.get("alert_source", "")),
                    "event": str(item.get("disaster_type", "")),
                    "severity": str(item.get("severity", "")),
                    "color": str(item.get("severity_color", "")).lower(),
                    "area": str(item.get("area_description", ""))[:300],
                    "message": str(item.get("warning_message", ""))[:600],
                    "language": str(item.get("actual_lang", "")),
                    "start": start.isoformat() if start else "",
                    "end": end.isoformat() if end else "",
                    "lat": lat,
                    "lon": lon,
                })
            except (KeyError, ValueError, TypeError):
                continue
        return {"warnings": found, "sources": {"NDMA SACHET": "OK"}, "fetchedAt": utc_now()}

    result = cached("warnings", 600, load)
    if result["sources"]["NDMA SACHET"] != "OK":
        providers._cache.pop("warnings", None)
    return result


def _xml(url: str) -> ET.Element:
    try:
        response = providers._client.get(url)
    except httpx.HTTPError as exc:
        raise SourceError("UNREACHABLE", type(exc).__name__) from None
    if response.status_code >= 400:
        raise SourceError("HTTP_ERROR", str(response.status_code))
    # A document type declaration has no business in a warning and is how XML bombs are built.
    if len(response.content) > 8_000_000 or b"<!DOCTYPE" in response.content[:2000]:
        raise SourceError("BAD_RESPONSE")
    try:
        return ET.fromstring(response.content)
    except ET.ParseError:
        raise SourceError("BAD_RESPONSE") from None


def _ring(text: str) -> list:
    """CAP writes "lat,lon lat,lon ..."; GeoJSON wants [lon, lat]."""
    ring = []
    for pair in text.split():
        lat, _, lon = pair.partition(",")
        ring.append([float(lon), float(lat)])
    return ring


def warning_outline(identifier: int) -> dict:
    def load() -> dict:
        headline = instruction = description = ""
        try:
            alert = _xml(f"{_SACHET}/FetchXMLFile?identifier={identifier}")
            blocks = alert.findall("cap:info", _CAP)
            english = [b for b in blocks if (b.findtext("cap:language", "", _CAP) or "").lower().startswith("en")]
            for block in (english or blocks)[:1]:
                headline = (block.findtext("cap:headline", "", _CAP) or "").strip()[:600]
                instruction = (block.findtext("cap:instruction", "", _CAP) or "").strip()[:600]
                description = (block.findtext("cap:description", "", _CAP) or "").strip()[:600]
        except SourceError:
            pass  # the outline is still useful without the wording
        features = []
        for node in _xml(f"{_SACHET}/FetchPolygonXMLFile?identifier={identifier}").iter():
            if node.tag.rsplit("}", 1)[-1] != "polygon" or not node.text:
                continue
            try:
                ring = _ring(node.text)
            except ValueError:
                continue
            if len(ring) >= 4:
                features.append({"type": "Feature", "geometry": {"type": "Polygon", "coordinates": [simplify(ring)]},
                                 "properties": {"kind": "warning", "level": "", "label": ""}})
        return _collection(features, "NDMA SACHET", headline=headline, instruction=instruction,
                           description=description)

    return cached(f"warning:{identifier}", 1800, load)


# ------------------------------------------------------------------ weather map tiles (key stays here)

TILE_LAYERS = ("precipitation_new", "clouds_new", "wind_new")
_tiles: OrderedDict[str, tuple[float, bytes]] = OrderedDict()
_tiles_lock = Lock()


def weather_tile(layer: str, z: int, x: int, y: int) -> bytes:
    if layer not in TILE_LAYERS or not 0 <= z <= 9 or not 0 <= x < 2 ** z or not 0 <= y < 2 ** z:
        raise SourceError("UNKNOWN_TILE")
    key = get_settings().openweather_api_key
    if not key:
        raise SourceError("NOT_CONFIGURED")
    name, now = f"{layer}/{z}/{x}/{y}", time.monotonic()
    with _tiles_lock:
        hit = _tiles.get(name)
    if hit and hit[0] > now:
        return hit[1]
    try:
        response = providers._client.get(f"https://tile.openweathermap.org/map/{name}.png", params={"appid": key})
    except httpx.HTTPError as exc:
        raise SourceError("UNREACHABLE", type(exc).__name__) from None
    if response.status_code in (401, 403):
        raise SourceError("KEY_REJECTED")
    if response.status_code >= 400:
        raise SourceError("HTTP_ERROR", str(response.status_code))
    with _tiles_lock:
        _tiles[name] = (now + 600, response.content)
        while len(_tiles) > 400:
            _tiles.popitem(last=False)
    return response.content
