"""Parsing of published hazard areas, with the sources replaced by small fixtures (no network)."""
import pytest

from app import hazards, providers


def test_simplify_keeps_shape_and_closure():
    square = [[0, 0]] + [[x / 100, 0] for x in range(1, 101)] + [[1, y / 100] for y in range(1, 101)]
    square += [[1 - x / 100, 1] for x in range(1, 101)] + [[0, 1 - y / 100] for y in range(1, 101)]
    thinned = hazards.simplify(square)
    assert len(thinned) < 12
    assert thinned[0] == thinned[-1]
    assert [1.0, 1.0] in thinned and [1.0, 0.0] in thinned and [0.0, 1.0] in thinned


def test_only_published_areas_are_returned(monkeypatch):
    ring = [[[10, 10], [11, 10], [11, 11], [10, 10]]]
    monkeypatch.setattr(providers, "_json", lambda *a, **k: {"features": [
        {"properties": {"Class": "Point_Centroid"}, "geometry": {"type": "Point", "coordinates": [10, 10]}},
        {"properties": {"Class": "Poly_Global"}, "geometry": {"type": "Polygon", "coordinates": ring}},
        {"properties": {"Class": "Poly_Affected", "alertlevel": "Orange"},
         "geometry": {"type": "Polygon", "coordinates": ring}},
    ]})
    providers._cache.clear()
    result = hazards.gdacs_outline("gdacs-FL-123", 1)
    assert [f["properties"]["kind"] for f in result["features"]] == ["affected"]
    assert result["features"][0]["properties"]["level"] == "ORANGE"
    with pytest.raises(providers.SourceError):
        hazards.gdacs_outline("gdacs-FL-123/../x", 1)


def test_warnings_drop_expired_and_read_indian_time(monkeypatch):
    item = {"identifier": 5, "centroid": "80.6,16.5", "severity_color": "Orange", "severity": "ALERT",
            "disaster_type": "Flood", "area_description": "Test district", "alert_source": "Test SDMA",
            "effective_start_time": "Sat Dec 05 00:00:00 IST 2026",
            "effective_end_time": "Sat Dec 05 06:00:00 IST 2099"}
    old = dict(item, identifier=6, effective_end_time="Mon Jan 01 06:00:00 IST 2001")
    monkeypatch.setattr(providers, "_json", lambda *a, **k: [item, old, {"broken": True}])
    providers._cache.clear()
    result = hazards.warnings()
    assert [w["id"] for w in result["warnings"]] == ["5"]
    warning = result["warnings"][0]
    assert (warning["lat"], warning["lon"], warning["color"]) == (16.5, 80.6, "orange")
    assert warning["end"].endswith("+05:30")
    providers._cache.clear()


def test_cap_polygon_is_lat_lon_swapped():
    assert hazards._ring("16.5,80.6 16.6,80.7") == [[80.6, 16.5], [80.7, 16.6]]


def test_tiles_are_bounded():
    for layer, z, x, y in (("temp_new", 1, 0, 0), ("wind_new", 12, 0, 0), ("wind_new", 2, 4, 0)):
        with pytest.raises(providers.SourceError):
            hazards.weather_tile(layer, z, x, y)
