# OpenDeckGTG offline road maps

Branch `maps` holds the per-state road maps the app downloads (PermitNavi → Maps).
Kept out of `main` so the app source stays small.

- `maps/index.json` — list of states: code, name, file, size, bbox (1e-5 deg).
- `maps/XX.bin.gz` — roads of one state: motorway, trunk, primary, secondary, tertiary and their links.
- Data © OpenStreetMap contributors, ODbL. Extract of 2026-12-14.
- `maps/pack.py` makes a `.bin.gz` from an `osl-osm-roads` JSON file (3 m simplification).

Binary format (big endian, gzip): `OSR1`, int32 string count, strings (u16 length + UTF-8),
int32 bbox lat0 lon0 lat1 lon1, int32 way count, then per way: u8 class (index in the list above with links),
varint ref string index + 1 (0 = none), varint point count, points as zigzag varint deltas of lat, lon in 1e-5 deg.
