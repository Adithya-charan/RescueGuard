"""Adapters for global public data. Every answer names its source and fetch time; a failed source says so."""
from __future__ import annotations

import time
from datetime import datetime, timezone
from threading import Lock
from typing import Any, Callable

import httpx

from .config import get_settings

CONTACT_FREE_AGENT = "RescueGridAI-prototype/0.2"  # deliberately carries no personal contact details
_client = httpx.Client(timeout=25, headers={"User-Agent": CONTACT_FREE_AGENT}, follow_redirects=True)
_cache: dict[str, tuple[float, Any]] = {}
_lock = Lock()


class SourceError(RuntimeError):
    def __init__(self, code: str, detail: str = ""):
        super().__init__(detail or code)
        self.code = code


def utc_now() -> str:
    return datetime.now(timezone.utc).isoformat(timespec="seconds")


def cached(key: str, ttl: int, load: Callable[[], Any]) -> Any:
    now = time.monotonic()
    with _lock:
        hit = _cache.get(key)
    if hit and hit[0] > now:
        return hit[1]
    value = load()
    with _lock:
        if len(_cache) > 2000:
            _cache.clear()
        _cache[key] = (now + ttl, value)
    return value


def _json(method: str, url: str, **kwargs) -> Any:
    try:
        response = _client.request(method, url, **kwargs)
    except httpx.HTTPError as exc:
        # Never include the exception text: it can contain the URL with an API key.
        raise SourceError("UNREACHABLE", type(exc).__name__) from None
    if response.status_code in (400, 401, 403) and "key" in response.text.lower():
        raise SourceError("KEY_REJECTED")
    if response.status_code == 429:
        raise SourceError("RATE_LIMITED")
    if response.status_code >= 400:
        raise SourceError("HTTP_ERROR", str(response.status_code))
    try:
        return response.json()
    except ValueError:
        raise SourceError("BAD_RESPONSE") from None


# ------------------------------------------------------------------ weather

def _openweather(lat: float, lon: float) -> dict:
    key = get_settings().openweather_api_key
    if not key:
        raise SourceError("NOT_CONFIGURED")
    params = {"lat": lat, "lon": lon, "units": "metric", "appid": key}
    now = _json("GET", "https://api.openweathermap.org/data/2.5/weather", params=params)
    forecast = _json("GET", "https://api.openweathermap.org/data/2.5/forecast", params=params)
    steps = [
        {
            "time": item["dt"],
            "tempC": item["main"]["temp"],
            "rainMm": item.get("rain", {}).get("3h", 0.0),
            "windMs": item["wind"]["speed"],
            "text": item["weather"][0]["description"],
        }
        for item in forecast.get("list", [])[:16]
    ]
    return {
        "place": now.get("name") or "",
        "observed": {
            "time": now["dt"],
            "tempC": now["main"]["temp"],
            "humidity": now["main"]["humidity"],
            "windMs": now["wind"]["speed"],
            "rain1hMm": now.get("rain", {}).get("1h"),
            "text": now["weather"][0]["description"],
        },
        "forecast": steps,
        "rainNext24hMm": round(sum(s["rainMm"] for s in steps[:8]), 1),
        "source": "OpenWeather",
        "fetchedAt": utc_now(),
    }


def _windy(lat: float, lon: float) -> dict:
    key = get_settings().windy_api_key
    if not key:
        raise SourceError("NOT_CONFIGURED")
    data = _json(
        "POST",
        "https://api.windy.com/api/point-forecast/v2",
        json={"lat": lat, "lon": lon, "model": "gfs", "parameters": ["wind", "windGust", "precip"],
              "levels": ["surface"], "key": key},
    )
    return {"times": data.get("ts", [])[:16], "gustMs": data.get("gust-surface", [])[:16],
            "source": "Windy (GFS)", "fetchedAt": utc_now()}


def weather(lat: float, lon: float) -> dict:
    lat, lon = round(lat, 2), round(lon, 2)  # ~1 km: enough for weather, less precise about the person

    def load() -> dict:
        result: dict[str, Any] = {"sources": {}}
        for name, fetch in (("openweather", _openweather), ("windy", _windy)):
            try:
                result[name] = fetch(lat, lon)
                result["sources"][name] = "OK"
            except SourceError as exc:
                result[name] = None
                result["sources"][name] = exc.code
            except (KeyError, IndexError, TypeError):
                result[name] = None
                result["sources"][name] = "BAD_RESPONSE"
        return result

    return cached(f"wx:{lat}:{lon}", 600, load)


def geocode(query: str) -> list[dict]:
    key = get_settings().openweather_api_key
    if not key:
        raise SourceError("NOT_CONFIGURED")

    def load() -> list[dict]:
        rows = _json("GET", "https://api.openweathermap.org/geo/1.0/direct",
                     params={"q": query, "limit": 5, "appid": key})
        return [{"name": r["name"], "state": r.get("state", ""), "country": r.get("country", ""),
                 "lat": r["lat"], "lon": r["lon"]} for r in rows]

    return cached(f"geo:{query.lower()}", 86400, load)


# ------------------------------------------------------------------ global disaster feeds

_GDACS_TYPES = {"EQ": "Earthquake", "FL": "Flood", "TC": "Cyclone", "WF": "Wildfire", "VO": "Volcano",
                "DR": "Drought", "TS": "Tsunami"}


def _gdacs() -> list[dict]:
    data = _json("GET", "https://www.gdacs.org/gdacsapi/api/events/geteventlist/EVENTS4APP")
    events = []
    for feature in data.get("features", []):
        p, g = feature.get("properties", {}), feature.get("geometry", {})
        if g.get("type") != "Point" or str(p.get("iscurrent", "true")).lower() != "true":
            continue
        events.append({
            "id": f"gdacs-{p.get('eventtype')}-{p.get('eventid')}",
            "source": "GDACS",
            "type": _GDACS_TYPES.get(p.get("eventtype"), "Event"),
            "title": p.get("name") or p.get("description") or "Event",
            "country": p.get("country") or "",
            "lat": g["coordinates"][1],
            "lon": g["coordinates"][0],
            "level": str(p.get("alertlevel", "")).upper(),
            "time": p.get("todate") or p.get("fromdate"),
            "url": (p.get("url") or {}).get("report", ""),
            "episode": str(p.get("episodeid") or ""),  # needed to ask for the published outline
        })
    return events


def _eonet() -> list[dict]:
    data = _json("GET", "https://eonet.gsfc.nasa.gov/api/v3/events", params={"status": "open", "limit": 100, "days": 30})
    events = []
    for item in data.get("events", []):
        points = [g for g in item.get("geometry", []) if g.get("type") == "Point"]
        if not points:
            continue
        last = points[-1]
        events.append({
            "id": f"eonet-{item['id']}",
            "source": "NASA EONET",
            "type": (item.get("categories") or [{}])[0].get("title", "Event"),
            "title": item.get("title", "Event"),
            "country": "",
            "lat": last["coordinates"][1],
            "lon": last["coordinates"][0],
            "level": "",
            "time": last.get("date"),
            "url": item.get("link", ""),
        })
    return events


def _usgs() -> list[dict]:
    data = _json("GET", "https://earthquake.usgs.gov/earthquakes/feed/v1.0/summary/4.5_day.geojson")
    events = []
    for f in data.get("features", []):
        p, c = f["properties"], f["geometry"]["coordinates"]
        events.append({
            "id": f"usgs-{f['id']}",
            "source": "USGS",
            "type": "Earthquake",
            "title": f"M{p.get('mag')} {p.get('place')}",
            "country": "",
            "lat": c[1],
            "lon": c[0],
            "level": str(p.get("alert") or "").upper(),
            "time": datetime.fromtimestamp(p["time"] / 1000, timezone.utc).isoformat(timespec="seconds"),
            "url": p.get("url", ""),
        })
    return events


def disasters() -> dict:
    def load() -> dict:
        events: list[dict] = []
        sources: dict[str, str] = {}
        for name, fetch in (("GDACS", _gdacs), ("NASA EONET", _eonet), ("USGS", _usgs)):
            try:
                events.extend(fetch())
                sources[name] = "OK"
            except SourceError as exc:
                sources[name] = exc.code
            except (KeyError, IndexError, TypeError, ValueError):
                sources[name] = "BAD_RESPONSE"
        events.sort(key=lambda e: str(e.get("time") or ""), reverse=True)
        return {"events": events, "sources": sources, "fetchedAt": utc_now()}

    result = cached("disasters", 300, load)
    if all(v != "OK" for v in result["sources"].values()):
        _cache.pop("disasters", None)  # do not hold a total failure for five minutes
    return result


def river(lat: float, lon: float) -> dict:
    lat, lon = round(lat, 2), round(lon, 2)

    def load() -> dict:
        data = _json("GET", "https://flood-api.open-meteo.com/v1/flood",
                     params={"latitude": lat, "longitude": lon, "daily": "river_discharge", "forecast_days": 7})
        daily = data.get("daily", {})
        return {
            "dates": daily.get("time", []),
            "dischargeM3s": daily.get("river_discharge", []),
            "source": "Open-Meteo Flood API (GloFAS)",
            "note": "Modelled river discharge on a ~5 km grid. Not street flooding or water depth.",
            "fetchedAt": utc_now(),
        }

    return cached(f"river:{lat}:{lon}", 3600, load)


# ------------------------------------------------------------------ places (OpenStreetMap)

_OVERPASS = ("https://overpass-api.de/api/interpreter", "https://overpass.kumi.systems/api/interpreter")


def places(lat: float, lon: float, radius_m: int) -> dict:
    lat, lon = round(lat, 3), round(lon, 3)

    def load() -> dict:
        around = f"(around:{radius_m},{lat},{lon})"
        query = (
            "[out:json][timeout:20];("
            f"nwr{around}[amenity~'^(hospital|clinic|fire_station|police|shelter)$'][shelter_type!='public_transport'];"
            f"nwr{around}[emergency=assembly_point];"
            ");out center 150;"
        )
        error = SourceError("UNREACHABLE")
        # The free servers are often briefly busy: main, mirror, then the main one once more.
        for attempt, url in enumerate((*_OVERPASS, _OVERPASS[0])):
            if attempt == 2:
                time.sleep(2)
            try:
                data = _json("POST", url, data={"data": query})
                break
            except SourceError as exc:
                error = exc
        else:
            raise error
        found = []
        for item in data.get("elements", []):
            tags = item.get("tags", {})
            centre = item.get("center", item)
            if "lat" not in centre:
                continue
            found.append({
                "id": f"{item['type']}/{item['id']}",
                "kind": tags.get("amenity") or tags.get("emergency") or "place",
                "name": tags.get("name", ""),
                "phone": tags.get("phone") or tags.get("contact:phone", ""),
                "lat": centre["lat"],
                "lon": centre["lon"],
            })
        return {
            "places": found,
            "source": "OpenStreetMap contributors (ODbL), via Overpass",
            "note": "Mapped locations only. Not confirmed open, staffed or with capacity.",
            "fetchedAt": utc_now(),
        }

    return cached(f"places:{lat}:{lon}:{radius_m}", 3600, load)
