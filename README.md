<p align="center">
  <img src="docs/images/banner.jpg" alt="RescueGrid AI: when networks fail, phones become the rescue network" width="100%">
</p>

<p align="center">
  <a href="https://github.com/Adithya-charan/RescueGuard/releases/latest"><img src="https://img.shields.io/badge/Download-Android%20APK-0F9D8A?style=for-the-badge&logo=android&logoColor=white" alt="Download the Android APK"></a>
</p>

<p align="center">
  <img src="https://img.shields.io/badge/Android-8.0%2B-3DDC84?logo=android&logoColor=white" alt="Android 8.0+">
  <img src="https://img.shields.io/badge/Kotlin-Jetpack%20Compose-7F52FF?logo=kotlin&logoColor=white" alt="Kotlin and Jetpack Compose">
  <img src="https://img.shields.io/badge/Bluetooth%20LE-mesh-0082FC?logo=bluetooth&logoColor=white" alt="Bluetooth LE mesh">
  <img src="https://img.shields.io/badge/FastAPI-Python-009688?logo=fastapi&logoColor=white" alt="FastAPI">
  <img src="https://img.shields.io/badge/NeonDB-PostGIS-00E599?logo=postgresql&logoColor=white" alt="NeonDB with PostGIS">
  <img src="https://img.shields.io/badge/status-prototype-FCA311" alt="Status: prototype">
</p>

<p align="center">
  <a href="#-how-an-sos-travels">How it works</a> ·
  <a href="#-one-app-three-roles">The app</a> ·
  <a href="#-what-works-today">What works today</a> ·
  <a href="#-try-it">Try it</a> ·
  <a href="#-run-it-yourself">Run it yourself</a> ·
  <a href="#-team-syntax-squad">Team</a>
</p>

> [!WARNING]
> **A prototype, not an emergency service.** Delivery is never guaranteed. If you are in danger, call
> your local emergency number.

---

## 🌊 The problem

Floods, earthquakes and cyclones often take the mobile network with them. People who are trapped cannot
call, and rescuers cannot see who needs help first.

- **110 million** people were affected by 358 disasters in 2025 ([CRED / EM-DAT](https://files.emdat.be/reports/2025_EMDAT_report.pdf)).
- **Over 95%** of Puerto Rico's cell sites were out after Hurricane Maria ([US GAO](https://www.gao.gov/assets/gao-21-297.pdf)).
- **2.2 billion** people were still offline in 2025 ([ITU](https://www.itu.int/en/mediacentre/Pages/PR-2025-11-17-Facts-and-Figures.aspx)).

**RescueGrid AI** turns ordinary Android phones into a rescue network. An SOS hops from phone to phone over
Bluetooth until it reaches a rescuer, or any phone with internet that can pass it to the server.

## 📡 How an SOS travels

<p align="center">
  <img src="docs/images/sos-journey.png" alt="An SOS goes from a flooded roof, over Bluetooth to nearby phones, through any phone with internet, to the server and then to the rescue team" width="100%">
</p>

```mermaid
sequenceDiagram
    autonumber
    participant V as 🆘 Person without signal
    participant P as 📱 Phone nearby
    participant G as 📶 Phone with internet
    participant S as ☁️ Server
    participant T as 🚤 Rescue team
    V->>P: SOS over Bluetooth, signed and encrypted
    P->>G: Stored and passed on
    G->>S: Uploaded when online
    S-->>V: Signed receipt: "the control room has it"
    S->>T: Request appears in the queue
    T-->>V: Accepted → On the way → Rescued
```

A rescue phone within Bluetooth reach gets the request directly: **no internet needed at all.** Replies
travel back the same way.

## 📱 One app, three roles

<p align="center">
  <img src="docs/images/screens.png" alt="Three real screens: citizen SOS, rescue team dashboard and the world map" width="80%">
</p>

| 🧍 Citizen | 🚑 Rescue Team | 📊 Command Centre |
|---|---|---|
| One-tap SOS, no account | Queue of help requests | Dashboard of requests and reports |
| Rescue status and "I'm safe" | Accept → on the way → on scene → rescued | Signed warnings and notices |
| Nearby messages | Missions, team chat, broadcasts | Shelter occupancy |
| Map, weather, river and disaster information | Damage reports and relief supplies | Quiet areas: nothing heard for 3 hours |
| English, తెలుగు, हिन्दी | Share position with the team | Resource requests |

## ✅ What works today

We keep what has been seen working apart from what has only been built.

| Piece | State |
|---|---|
| SOS → accept → on the way → on scene → rescued, with receipts, over the internet | ✅ Seen on a real phone as the rescue team (test SOS sent from a computer) |
| Messages stored in NeonDB through the server | ✅ Seen |
| Bluetooth mesh between real phones | ✅ Links and carries messages; **speed, range and multi-hop not yet measured** |
| Mesh protocol: signing, encryption, relaying, expiry | 🧪 29 / 29 tests on a **simulated** radio |
| Command Centre | 🔧 Built, not yet tested from start to finish |
| Offline maps, photos, notifications, read aloud | 🔧 Built, not yet verified on a phone |
| Telugu and Hindi wording | 🛠 Needs review by native speakers |
| AI flood mapping, photo analysis, hazard-aware routing | ⏳ **Planned. No AI model is in the app yet** |

Details: [DEVELOPMENT_PROGRESS.md](DEVELOPMENT_PROGRESS.md) and [ROADMAP.md](ROADMAP.md).

## 🔐 Safety and privacy

- Every message is **signed** (ECDSA P-256). Help requests are **encrypted** (AES-256-GCM) to verified
  responders.
- If a phone knows no responder yet, it **asks before** sending openly, and leaves out name and phone number.
- Citizens need **no account**. Location goes with an SOS only if you allow it, and you can switch it off.
- Database password, API keys and the signing key stay **on the server**. The app holds public values only.
- Messages **expire**, relays are limited in hops, and each neighbour has rate limits.
- Not yet done: independent security audit, forward secrecy, revocation that reaches offline phones.

Wire format and rules: [protocol/rescuelink_v1.md](protocol/rescuelink_v1.md).

## 🧱 Architecture

```mermaid
flowchart LR
    subgraph APP["📱 One Android app"]
        UI["Citizen · Rescue · Command"]
        DB[("Room<br/>on the phone")]
        MESH["RescueLink<br/>Bluetooth LE mesh"]
        UI --- DB
        DB --- MESH
    end
    OTHER["📱 Other phones"]
    API["⚙️ FastAPI<br/>checks signatures,<br/>issues certificates and receipts"]
    PG[("NeonDB<br/>PostgreSQL + PostGIS")]
    FEEDS["🌍 USGS · GDACS · NASA<br/>Open-Meteo · OpenWeather"]
    TILES["📍 OpenStreetMap tiles"]
    MESH <--> OTHER
    DB <-->|"when online"| API
    API <--> PG
    FEEDS --> API
    TILES --> UI
```

## ⚡ Try it

1. Download the APK from [**Releases**](https://github.com/Adithya-charan/RescueGuard/releases/latest) on an
   Android 8.0 or newer phone. It is a debug-signed prototype build, so Android asks before installing.
2. Choose a language, then tap the status bar → **Turn on Bluetooth mesh** and allow *Nearby devices*.
3. Do the same on a second phone and send a nearby message.
4. For internet sync, run the server (below) and enter its address under **Profile → Connection and sync**.

The released APK trusts the team's server key. To use a server of your own, build the app from source.

## 🔧 Run it yourself

<details>
<summary><b>Server</b> (Python 3.11, from <code>backend</code>)</summary>

```powershell
python -m venv .venv
```

```powershell
.\.venv\Scripts\pip.exe install -r requirements.txt
```

Copy `.env.example` to `.env` and fill in `DATABASE_URL` and the API keys. Then create the authority key and
enrolment codes (this also writes the public key into `android/authority.properties`):

```powershell
.\.venv\Scripts\python.exe -m app.keys
```

```powershell
.\.venv\Scripts\python.exe -m alembic upgrade head
```

Start it from the repository root. **This project uses port 8010.**

```powershell
.\scripts\start_backend.ps1
```

That serves phones on the same Wi-Fi. For phones on other networks, a temporary public https link can be
opened in a second window. It needs `.tools\cloudflared\cloudflared.exe` (from the
[cloudflared releases](https://github.com/cloudflare/cloudflared/releases), renamed):

```powershell
.\scripts\start_public.ps1
```

Anyone who has that link can reach your server, and it changes at every start. It is for testing only; real
use needs proper HTTPS hosting.

</details>

<details>
<summary><b>Android app</b> (JDK 17, Android SDK 35, from <code>android</code>)</summary>

If you skipped the server's key step, copy `authority.properties.example` to `authority.properties`.

```powershell
.\gradlew.bat :app:assembleDebug
```

The APK is `app/build/outputs/apk/debug/app-debug.apk`. Install it with USB debugging on:

```powershell
adb install -r app\build\outputs\apk\debug\app-debug.apk
```

To let a USB-connected phone reach a server on the same computer:

```powershell
adb reverse tcp:8010 tcp:8010
```

The app accepts plain HTTP only for this phone and private network addresses (`127.x`, `10.x`, `192.168.x`,
`172.16-31.x`, `100.64-127.x`, `*.local`). Everything else must be HTTPS.

</details>

<details>
<summary><b>Roles and sign-in</b></summary>

- **Citizen:** no account. SOS works immediately.
- **Rescue team or control room:** Profile → *Rescue team and control room* → enter the enrolment code
  (`RESCUER_ENROLL_CODE` / `OFFICER_ENROLL_CODE` in your `backend/.env`). This needs the server once; the
  signed credential then works offline.
- Enrol at least one rescuer, and let citizen phones go online once, so SOS messages can be encrypted to that
  rescuer.

</details>

<details>
<summary><b>Tests</b></summary>

| Command | Folder | Covers |
|---|---|---|
| `.\gradlew.bat :mesh:test` | `android` | Mesh protocol over a **simulated** radio |
| `.\gradlew.bat :app:testDebugUnitTest` | `android` | App logic |
| `.\.venv\Scripts\python.exe -m pytest -q` | `backend` | Protocol interop and API, in a throwaway database schema |
| `.\scripts\e2e.ps1` | repository root | The app's HTTP client against a running server |
| `.\gradlew.bat :app:lintDebug` | `android` | Android static checks |

Radio tests on real phones are manual: [docs/BLE_FIELD_TEST.md](docs/BLE_FIELD_TEST.md).

</details>

## 📁 What is where

| Path | What it is |
|---|---|
| `android/app` | Kotlin + Jetpack Compose app: screens, Bluetooth transport, Room storage, sync |
| `android/mesh` | The mesh protocol in plain Kotlin, with simulated-radio tests |
| `backend` | FastAPI service, database migrations, world data adapters, tests |
| `protocol` | Wire format and test vectors shared by Kotlin and Python |
| `scripts` | Start the server, open a public link, end-to-end test |
| `docs` | Phone test checklist and images |

## 🌍 World data

Maps from OpenStreetMap (via OpenFreeMap), satellite pictures from EOX Sentinel-2 cloudless and NASA GIBS,
weather from OpenWeather, river flow from Open-Meteo (GloFAS), disaster events from GDACS, NASA EONET and
USGS, nearby services from Overpass. Official warning areas currently cover **India only** (NDMA SACHET).
Sources, licences and limits: [DATA_MANIFEST.md](DATA_MANIFEST.md) ·
libraries: [THIRD_PARTY_NOTICES.md](THIRD_PARTY_NOTICES.md).

## 🧭 What comes next

Measure and tune the mesh on many phones → test the Command Centre end to end → hosted server with named
accounts → AI flood mapping from Sentinel images, photo checks and hazard-aware rescue routes → warning
feeds for more countries.

## 👥 Team Syntax Squad

**INNOTHON 2026 · Team 31 · Idea 48**

| Jala Pavan | Aditya Charan | Iswarya S |
|:---:|:---:|:---:|

Computer Science and Engineering · VIT-AP University & KL University

---

<sub>Globe artwork drawn from <a href="https://www.naturalearthdata.com/">Natural Earth</a> land data (public
domain). Map screenshot © OpenStreetMap contributors. No open-source licence has been chosen yet: please ask
the team before reusing the code.</sub>
