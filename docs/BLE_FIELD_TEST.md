# Bluetooth mesh field test

Nothing here has been run yet. Fill in the result column on real phones; do not mark a row as passed
from memory or from the simulated tests.

## Preparation

- 3 Android phones (A, B, C), Android 8 or newer, ideally from different makers.
- Install the same APK on all three. Choose a language and continue.
- A = citizen, B = relay (citizen), C = rescuer (enrol while the server is reachable).
- Give A internet once so it learns C's key, then switch off Wi-Fi and mobile data on all three.
- On each phone: tap the status bar → **Turn on Bluetooth mesh**, allow "Nearby devices".
- Turn off battery optimisation for the app on phones that stop it in the background.

Record for each run: phone model, Android version, distance, walls, screen on/off, time taken.
The mesh screen shows linked phones, frame size and radio events.

## Tests

| # | Step | Expected | Result |
|---|---|---|---|
| 1 | A and B, mesh on, 1 m apart | Each lists the other within about 30 s; frame size above 20 B | |
| 2 | A sends a nearby message | B shows it; A shows "Received by 1 nearby phone(s)" | |
| 3 | B and C only, then A and B only | Each pair links | |
| 4 | Relay: move C out of A's range, B in the middle. A sends SOS | C receives it through B; B cannot read it | |
| 5 | Receipt back: after 4 | A shows "Received by a rescue team" | |
| 6 | C taps Accept, then On the way | A shows the status and C's name | |
| 7 | Store and forward: A sends SOS with only B near; walk B to C later | C receives it | |
| 8 | Restart: force-stop B while it holds a message, reopen, bring near C | C still receives it | |
| 9 | No duplicates: leave all three linked for 10 min | Each message appears once; one notification | |
| 10 | Disconnect during transfer: turn B's Bluetooth off and on | Links return; message arrives | |
| 11 | Screen off for 15 min on B | B still relays (note any phone where it does not) | |
| 12 | Internet gateway: give only B internet | A's request reaches the server; A later shows "control room" | |
| 13 | Range: walk apart until the link drops, outdoors and through one wall | Record distances | |
| 14 | Battery: note percentage over 1 h with the mesh on | Record drain | |
| 15 | Four or more phones, if available | All receive an officer alert | |

## If a phone is not found

1. Check the mesh screen: "Visible to others" and "Searching" should both say On.
2. On Android 11 or older, Location must be switched on for Bluetooth searching.
3. Some phones cannot advertise; they can still connect to others but two such phones cannot meet.
4. Capture logs with the phone on USB:

```powershell
adb logcat -s RescueLink BluetoothGatt BtGatt.GattService
```
