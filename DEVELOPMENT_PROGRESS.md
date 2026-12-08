# Development progress

Last updated: 8 December 2026. Version 0.3.1: faster Bluetooth linking on top of the redesign and the
staff portals.

## Changed in 0.3.1

Phones advertise and search in Android's low-latency mode, the second phone waits 3 s instead of 8 s before
connecting, and a new link uses a short connection interval for its first 30 s. This should find and link
phones sooner at some battery cost. **Neither the speed nor the battery effect has been measured yet.**

## What has actually been verified

| Check | Result |
|---|---|
| Debug build (0.3.1, 8 December); lint | Build succeeds. Lint passed before the last few screen and sync fixes; not rerun since |
| Mesh protocol tests, **simulated radio** (0.3.1) | 29 / 29 pass |
| App unit tests (0.3.1) | 15 pass; 3 live-server tests skipped |
| End to end: app HTTP client → local server → Neon (throwaway schema) | 3 / 3 live tests pass (run before the sync-position fix) |
| Backend tests | 14 / 14, then API tests 7 / 7 after the sync-position fix (includes one new test) |
| Emulator (Android 14), upgrade over the previous build | No crash. Seen working: set PIN for an enrolled rescuer, Rescue home, map with alert circle and layer sheet, team chat screen, More, a test SOS arriving, accepting it |
| Real phone (Android 16) → server on the PC over Wi-Fi → Neon | After the saved server address was corrected: 8 messages (1 SOS, 6 chat, 1 status) stored in `rescuegrid.messages`, all uploaded by this phone; no crash in the log |
| Bluetooth on real phones | Inferred from the records, not watched: those 8 were written by other app installs and this phone had never synced, so they reached it over the mesh. The app showed 2 phones linked. The team later reported that the mesh works between phones but is slow (0.3.0) |
| Real phone as Rescue Team, over the internet (5 December, 0.3.0) | A test SOS sent from a computer: accept → on the way → on scene → rescued, with the control-room and rescuer receipts arriving back. Missions, a resource request (stored in Neon), a field notice received by a second device, and the map tab also worked |

## NOT verified

- A message written **on** the connected phone reaching Neon (all 8 stored ones were carried for others).
- Bluetooth range, delivery time, reliability, multi-hop and screen-off behaviour (see
  `docs/BLE_FIELD_TEST.md`). Never tested between two emulators.
- Not yet checked on a real phone since the redesign: welcome page, citizen screens beyond Home, Command
  Centre (phone and tablet), damage reports, SOS for someone else, supplies, position sharing, weather,
  shelters, events, offline maps, dark mode, Telugu, Hindi, large font sizes.
- Photos, camera, offline map download, notifications and read-aloud.
- Telugu and Hindi wording needs review by native speakers.
- No security audit, load test or TalkBack test.

## Known problems

| Problem | Detail |
|---|---|
| Database name lookup fails now and then | The server answers 503; the app keeps the message and retries |
| SOS and chat messages expire after 30 minutes | One that cannot reach the server (directly or through another phone) in that time is never stored |
| A saved server address overrides the built-in one | An app pointing at `127.0.0.1` cannot reach the computer; fix in Profile → Connectivity → Server address |
| Windy API key is rejected | Weather still works from OpenWeather |
| Shelter and hospital lookup is unreliable | Public OpenStreetMap query servers often fail |
| Some disaster feeds intermittently unreachable | GDACS and USGS seen from the development machine |
| Official warning areas cover India only | NDMA SACHET |
| 3D | Tilt, buildings and hill shading; no true 3D terrain |
| Rescue queue: "Show closed and expired" | Only the switch itself toggles, not its label |
| Accepted missions older than 30 minutes | Disappear from the queue and from the Home count; the Missions screen still shows them |
| Rescue Home number tiles | Do not open anything when tapped |

## Not built

Satellite AI, U-Net flood detection, Gemma photo analysis, hazard-aware routing (RescuePath), Rescue
Opportunity Window, team registration. See `ROADMAP.md`.

## Running it on a real phone

`scripts/start_backend.ps1` starts the server on this computer's network address, port 8010. Keep it
running, keep phones on the same Wi-Fi, and set that address in the app. The computer's address can
change; the script prints the current one.
