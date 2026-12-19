# Marşrut Studiyası: notes for Claude

Android app `com.marsrut.studio` built from native Kotlin views (no XML layouts, no WebView). `build.sh` drives aapt2, kotlinc, javac and d8 directly; there is no Gradle.

## Scope

Claude works on the route editor: the workspace UI, the map and its bottom dock, dialogs, the routing/search/Gemini clients, and the route file codecs. The maintainer owns the simulation engine and edits it in this same working tree, often while Claude works:

- `src/com/marsrut/studio/{hook,ipc,service,engine,model}/` and `native/`
- `SimEngineDialogs.kt`
- `MainActivity.kt` from the section "Root & LSPosed Simulation Engine Controls" to the end
- the engine groups of the Ayarlar tab (`buildSettingsSegment` in `WorkspaceScreens.kt`)
- `build.sh`, `AndroidManifest.xml`, `MarsrutStudiyasi.apk`

Leave those files byte-for-byte as they are, renames included. When UI code moves, keep its old name working for the engine caller: a `@Deprecated` forwarder in another file (like the three at the end of `BakCodec.kt`), or a one-line private member inside `MainActivity` (like `activeProfile()` and the permission checks).

## Where things live

UI code sits flat in package `com.marsrut.studio`; the sub-packages are the engine.

- `MainActivity.kt`: the map overlay, the bottom dock's route card, every `WorkspaceCallbacks` handler, and the activity results. It delegates to `MapOverlayBuilder` (what the map draws for the current state), `UndoHistory`, `WorkspaceOps` (active profile and route lookups, first-launch workspace, file import), `SafFiles` (file-picker documents), `AppPermissions` and `DeviceLocation`.
- The bottom dock shows one `DockMode` at a time (`MainActivity.dock`). The Optimal preview, the route editor and the A → B planner are controllers in their own files (`OptimalPreviewController`, `RouteEditorController`, `NavPlannerController`); each owns its state, panel and map gestures and reaches the screen through `DockHost`. The dock's buttons and chip strips come from `DockKit`. `NavPlannerController` also holds the Konum tab's point handlers; the engine calls it makes (point simulation, playing and stopping the A → B route) stay in `MainActivity` behind `NavPlannerHost`.
- `WorkspaceScreens.kt`: top bar, drawer, FAB, `render()`, Ayarlar tab. The other tabs are `LocationsTab`, `RoutesTab` and `FileTab`; they share builders from `WorkspaceKit` and the `LiveControlCard`.
- Route helpers: `RouteOps`, `RouteGeometry`, `RouteFormat`, `InputParsers`. File formats: `BakCodec` (.bak), `GpxGeoJsonCodec`, `AppStateJson`. `WorkspaceStore` saves `workspace.json`.

## How the UI updates

- After changing workspace data, call `refreshWorkspaceAndMap()`. It schedules the save (`WorkspaceStore.markDirty`, 400 ms debounce), syncs the engine, and marks what is on screen for one redraw after the current event. The redraw is deferred, so code right after the call still sees the old views.
- `WorkspaceScreens.render()` returns early while its `structKey` is unchanged, because status broadcasts call it several times a second. Anything new that a tab shows must go into `structKey`, or it appears only when something else changes.
- While the map is open the workspace list is not redrawn; `closeMapOverlay()` redraws it.
- To change what the dock shows, set `dock`. Entering a mode leaves the previous one; leaving a mode is `dock = DockMode.RouteCard`.
- Network and other slow work runs on a `LatestTask` channel, one per kind of request (fields in `MainActivity` and the dock controllers). Launching again drops the older result. `cancel()` drops the result when the screen state moves on without a new request. Results arrive on the main thread. Read `state` and other screen fields before `launch`, never inside the work lambda.
- Build views from the design system: colours from `ThemePalette.of(theme)`, text sizes from `TextSize`, buttons from `UiKit.makeChipButton`, rows from `makeSettingsRow` / `makeToggleRow`, sheets from `UiKit.Sheet` / `showActionSheet`, sizes through `UiKit.dp`. Each kind of element has one style across all screens.
- UI text is Azerbaijani; code comments and commit messages are English.

## Checking a change

The APK builds only on the phone (Termux), because `build.sh` links the native libraries against Android system libraries. The maintainer builds and tests there. Off the phone, type-check everything:

```bash
CP=sdk/android_framework.jar:sdk/android_location.jar:sdk/android_wifi.jar:sdk/android_core.jar:sdk/android.jar  # build.sh's SDK_CP
kotlinc -jvm-target 11 -nowarn -cp "$CP" -d "$(mktemp -d)" $(find src -name '*.kt') $(find src -name '*.java') 2>&1 | grep 'error:'
```

The baseline is no output, so any error line is new. A run takes about two minutes. Kotlin 2.1.0 (`/usr/local/bin/kotlinc`) crashes on JDK 25: run it with `JAVA_HOME=/usr/lib/jvm/java-21-openjdk-arm64`, and check that it exits 0, because a crash prints no `error:` line.

That command resolves Java symbols but does not check Java bodies, and the engine's LSPosed classes need the Xposed API stubs. When Java changes, also compile the stubs into a jar and run `javac` the way `build.sh` does:

```bash
O=$(mktemp -d); mkdir -p $O/stubs $O/classes
javac -nowarn -cp "$CP" -d $O/stubs $(find stubs -name '*.java') && (cd $O/stubs && jar cf ../stubs.jar .)
kotlinc -jvm-target 11 -nowarn -cp "$CP:$O/stubs.jar" -d $O/classes $(find src -name '*.kt') $(find src -name '*.java')
javac -source 11 -target 11 -nowarn -implicit:none -cp "$CP:$O/stubs.jar:$O/classes:/opt/kotlin-2.1.0/lib/kotlin-stdlib.jar" -d $O/classes $(find src -name '*.java') 2>&1 | grep error
```

The stubs are compile-only: LSPosed refuses a module whose APK contains `de.robv.android.xposed` classes, and `build.sh` stops if any reach the dex.

## Committing

Stage files by explicit path, then confirm with `git diff --cached --name-only` that only your files are staged: the maintainer's engine edits sit uncommitted in the same tree. When `MainActivity.kt` is staged, also confirm its engine section is unchanged; this prints nothing when it is:

```bash
f=src/com/marsrut/studio/MainActivity.kt; m='Root & LSPosed Simulation Engine Controls'
diff <(git show "HEAD:$f" | sed -n "/$m/,\$p") <(git show ":$f" | sed -n "/$m/,\$p")
```

Push each finished stage to `main` without waiting to be asked. End the report with what was type-checked and what still needs a test on the phone.
