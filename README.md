# AgroLedger

**Offline-first Android application for small farms and independent growers.**

AgroLedger brings growing seasons, crop records, production expenses and harvests into a single local ledger. It is designed for small-scale agricultural operations in Belarus, with a Russian-language interface and accounting in BYN.

![Platform: Android 8.0+](https://img.shields.io/badge/Android-8.0%2B-3DDC84?logo=android&logoColor=white)
![Language: Kotlin](https://img.shields.io/badge/Kotlin-7F52FF?logo=kotlin&logoColor=white)
![UI: Jetpack Compose](https://img.shields.io/badge/Jetpack%20Compose-4285F4?logo=jetpackcompose&logoColor=white)
![Storage: Room](https://img.shields.io/badge/Storage-Room%20%2F%20SQLite-286546)
![Status: In development](https://img.shields.io/badge/Status-In%20development-orange)

[Features](#features) · [Architecture](#architecture) · [Testing](#testing) · [Getting started](#getting-started) · [Roadmap](#roadmap)

## Screenshots

<table>
  <tr>
    <th>Crop overview</th>
    <th>Production cycle</th>
    <th>Operations journal</th>
  </tr>
  <tr>
    <td align="center"><img src="docs/screenshots/01-overview.png" width="240" alt="Crop overview with growing areas, harvest totals and expenses"></td>
    <td align="center"><img src="docs/screenshots/02-production-cycle.png" width="240" alt="Production cycle details with harvest and expense totals"></td>
    <td align="center"><img src="docs/screenshots/03-journal.png" width="240" alt="Operations journal with filters and season totals"></td>
  </tr>
</table>

*Screenshots from a development build with demonstration data. The interface is currently being refined and may differ from the default branch.*

## Features

- **Season management:** create, edit, select, complete and archive growing seasons.
- **Crop catalog:** manage crops, varieties and season-specific production cycles with growing areas.
- **Expense tracking:** record, edit and delete expenses; manage categories and distinguish production from selling costs.
- **Harvest tracking:** record individual collections, track total harvested mass and manage harvest completion.
- **Operations journal:** browse expenses and harvests, filter records and view calculated totals.
- **Local persistence:** store farm records in Room and retain the selected working season using DataStore. Core workflows do not require a backend or an internet connection.

## Tech stack

| Area | Technologies |
| --- | --- |
| Language and platform | Kotlin, Android SDK (min SDK 26) |
| UI | Jetpack Compose, Material 3, Navigation 3 |
| State management | ViewModel, SavedStateHandle, MVVM, unidirectional data flow |
| Asynchronous programming | Kotlin Coroutines, Flow, StateFlow |
| Data persistence | Room, SQLite, Preferences DataStore |
| Dependency injection | Hilt, KSP |
| Serialization | Kotlinx Serialization (navigation keys) |
| Testing | JUnit 4, kotlinx-coroutines-test, AndroidX Test, Room Testing, Compose UI Testing, Hilt Testing |
| Build and version control | Gradle Kotlin DSL, Version Catalog, Git |

## Architecture

AgroLedger uses a single-Activity, single-Gradle-module architecture with feature-oriented presentation packages and separate domain and data layers. Screen state is managed by ViewModels, while repositories expose reactive data through Flow.

```mermaid
flowchart TD
    UI[Compose UI] -->|User actions| VM[ViewModel]
    VM -->|UI state| UI
    VM --> D[Domain models, validation and repository contracts]
    R[Data repositories] -.->|Implement contracts| D
    R --> DB[(Room / SQLite)]
    R --> DS[(Preferences DataStore)]
    H[Hilt] -.-> VM
    H -.-> R
```

| Layer | Responsibility |
| --- | --- |
| Presentation (`feature/`, `ui/`) | Screens, navigation, user actions and UI state |
| Domain (`domain/`) | Business rules, validation, models and repository interfaces |
| Data (`data/`) | DAOs, repository implementations, entity mapping, transactions and local settings |
| Dependency injection (`di/`) | Binding implementations and providing shared dependencies |

The full architecture and domain model are documented in [ARCHITECTURE.md](ARCHITECTURE.md). Product requirements and acceptance scenarios are maintained in [PROJECT_CONTEXT.md](PROJECT_CONTEXT.md) (Russian).

## Engineering highlights

- **Data integrity:** Room uses seven entities and explicit schema migrations from version 1 through version 4. Transactional writes protect related records and business invariants.
- **Exact arithmetic:** money is stored in integer kopecks, mass in grams and area in square metres. Input validation rejects unsupported precision and overflow rather than silently rounding values.
- **State and navigation:** Navigation 3 uses serializable route keys; ViewModels and SavedStateHandle support state preservation across screen recreation.
- **Business constraints:** the application accounts for season status, harvest completion and stale edits, requiring explicit confirmation where necessary.
- **Reactive UI:** repository streams drive screen state and derived totals, keeping the journal and production-cycle details consistent with stored records.

## Testing

The repository contains JVM unit tests and Android instrumented tests for the following areas:

| Test scope | Examples |
| --- | --- |
| Domain validation | Money, mass and area conversion; precision, overflow and date constraints |
| ViewModels and presentation | Form validation, filtering, state updates and error handling |
| Local data | Repository integration, Room migrations and DataStore persistence |
| UI and navigation | Production workflows, form restoration after rotation and write-operation safeguards |

Test sources: [JVM tests](app/src/test) · [Instrumented tests](app/src/androidTest) · [Room schema history](app/schemas)

## Getting started

### Requirements

- Android Studio with support for the project's Android Gradle Plugin.
- JDK 21 for the Gradle daemon (configured in the repository).
- Android SDK 37 to compile; an emulator or device running Android 8.0 / API 26 or higher.

The project uses the checked-in Gradle Wrapper. Exact dependency versions are maintained in [libs.versions.toml](gradle/libs.versions.toml) and the [app build configuration](app/build.gradle.kts).

### Build and run

```bash
git clone https://github.com/kiznaiwer/AgroLedger.git
cd AgroLedger
```

Open the project in Android Studio, sync Gradle, select an emulator or connected device, and run the `app` configuration. The current local workflows do not require API keys or a Firebase project.

### Gradle commands

| Task | macOS / Linux | Windows (PowerShell) |
| --- | --- | --- |
| Build debug APK | `./gradlew :app:assembleDebug` | `.\gradlew.bat :app:assembleDebug` |
| Run JVM unit tests | `./gradlew :app:testDebugUnitTest` | `.\gradlew.bat :app:testDebugUnitTest` |
| Run instrumented tests | `./gradlew :app:connectedDebugAndroidTest` | `.\gradlew.bat :app:connectedDebugAndroidTest` |
| Run lint | `./gradlew :app:lintDebug` | `.\gradlew.bat :app:lintDebug` |

Instrumented tests require a running emulator or connected Android device. The debug APK is generated under `app/build/outputs/apk/debug/` after a successful build.

## Development workflow

This is a personal Android project developed with AI-assisted engineering. Product requirements and architectural decisions are documented; implementation tasks are scoped with explicit acceptance criteria, followed by code review and verification. The workflow is described in [AGENTS.md](AGENTS.md).

## Roadmap

The project is under active development. Season, crop, expense and harvest workflows are implemented in source code. The following capabilities are planned, not presented as completed:

- UI/UX refinement and navigation improvements.
- Sales tracking, write-offs and stock balances.
- Financial and production analytics.
- Versioned JSON backup and restore.
- CSV export (optional).

## Author

[Alexey Krivenok — GitHub](https://github.com/kiznaiwer)
