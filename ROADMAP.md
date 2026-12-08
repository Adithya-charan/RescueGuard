# Roadmap: not built yet

Nothing in this file exists in the app. Do not present it as working.

## Needed before any real use

- Testing on real phones from several makers, including the Bluetooth mesh; background and battery
  behaviour.
- Hosted HTTPS server, secret storage, rotation of any key that has been shared in chat or email.
- Named officer and rescuer accounts with multi-factor sign-in. Today a shared enrolment code grants
  each role; the Team ID, officer name and PIN are not separate accounts.
- Revocation that reaches offline phones. Today the server refuses revoked devices, but a phone offline
  keeps trusting a certificate until it expires.
- Independent security review of the protocol and key handling.
- Forward secrecy for encrypted messages.
- Data retention and deletion policy; privacy notice reviewed for the countries of use.
- Reviewed Telugu and Hindi translations; accessibility testing.

## RescuePath AI and the satellite features (not started)

| Piece | What is missing |
|---|---|
| Sentinel-1/2 imagery | A Copernicus account created by the project owner, and a download pipeline |
| Flood extent (U-Net) | A trained model or labelled training data, PyTorch, and an accuracy report |
| Photo analysis (Gemma 3 4B) | The model weights and a machine that can run them; human verification already exists in the app |
| Flood polygons in PostGIS | Depends on the model |
| Hazard-aware routing | OSM road graph (OSMnx/NetworkX), hazard weighting, offline route cache |
| Rescue Opportunity Window, Silent Zone Intelligence as a model | Today "quiet areas" is a simple rule: no message heard for 3 hours |
| Risk scores (ARIE) | Request order is a fixed rule: unaccepted, then trapped/medical/injured, then newest |

The historical Vijayawada flood imagery named as the starting point has not been downloaded.

## Other

- Road-aware routing and travel time (distances shown are straight lines).
- True 3D terrain. MapLibre Native for Android tilts the map but does not raise the ground.
- Team registration and requesting extra teams from inside the app.
- A register of people, needed before "unaccounted for" can be counted.
- Verified shelter capacity and opening status from an authority source.
- Official alert feeds outside India (CAP per country), IMD, NASA FIRMS.
- Full-size photo upload; only small previews travel today.
- Wi-Fi Direct or LoRa transport alongside BLE.
- iOS client and web dashboard.
