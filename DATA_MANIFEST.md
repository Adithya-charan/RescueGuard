# Data sources

No data is bundled in the app or committed here; everything is fetched at run time. Check each
provider's current terms before public or commercial use.

| Data | Source | Who calls it | Licence / terms | Limits of the data |
|---|---|---|---|---|
| Base map | OpenFreeMap "liberty" style (OpenMapTiles schema), from OpenStreetMap | App | OSM data: ODbL; attribution shown on the map | Community mapped |
| Elevation shading | Terrain Tiles on AWS Open Data | App | Mixed open sources; see the Terrain Tiles attribution page | Coarse; shading only |
| Satellite mosaic | EOX "Sentinel-2 cloudless 2016" (`s2cloudless_3857`) | App | CC BY 4.0; "Sentinel-2 cloudless by EOX IT Services GmbH (contains modified Copernicus Sentinel data 2016)" | A 2016 picture of the land, **not** the current situation |
| Daily satellite picture | NASA GIBS, MODIS Terra true colour | App | NASA open data; acknowledge GIBS | About 250 m; clouds hide the ground |
| Rain, cloud and wind layers | OpenWeather map tiles | Server (the key never reaches the app) | OpenWeather terms; key required | Model estimates |
| Weather and place search | OpenWeather | Server | OpenWeather terms; key required | Forecasts are model output, not warnings |
| Wind forecast | Windy Point Forecast | Server | Windy API terms; key required | Currently rejected key |
| River discharge | Open-Meteo Flood API (GloFAS) | Server | CC BY 4.0; non-commercial free tier | ~5 km grid; not street flooding or depth |
| Official warnings and their areas (India) | NDMA SACHET (CAP) | Server | Government of India portal; confirm reuse terms with NDMA | India only; endpoints are those the public website uses, not a documented API |
| Disaster events and outlines | GDACS | Server | EU/UN service; attribute GDACS | Automated, may be revised; outlines exist only for some events |
| Natural events | NASA EONET | Server | NASA open data | Curated, can lag |
| Earthquakes (M4.5+, last day) | USGS | Server | US public domain | Preliminary values change |
| Hospitals, shelters, police, fire | OpenStreetMap via Overpass | Server | ODbL | Not confirmed open or staffed; may be missing |

Not integrated: IMD (no open API found without registration), NASA FIRMS and Copernicus/Sentinel
Hub (need the project's own accounts and keys).

Location sent to services: the server rounds coordinates before weather (~1 km) and places (~100 m)
requests. Map tile requests go straight from the phone and reveal the area being viewed to that service.
