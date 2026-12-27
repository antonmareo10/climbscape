# Climbscape

**Legendary cycling climbs as table-top 3D reliefs you can ride, compare and lay on your own table.**
A native PICO OS 6 app built with the PICO Spatial SDK (Kotlin, Native Spatial SDK track).

**Demo video (2:37, real emulator capture with the app's own sound):** https://youtu.be/h1SHO77D0j0

![The Angliru relief in a volumetric window](docs/images/relief-angliru.jpg)

Six climbs from open data: Alto de l'Angliru, Lagos de Covadonga, Alpe d'Huez, Mont Ventoux (Bédoin),
Col du Tourmalet and Passo dello Stelvio. Each one is a real terrain model with the road coloured by gradient,
so you can see in a glance where it hurts and how the road fights the mountain.

## What you can do

| | |
|---|---|
| **Atlas** (planar window) | Pick a climb; read length, climbing, average and steepest gradients and summit height; tap the gradient-coloured profile to move the rider. |
| **3D relief** (volumetric window) | The terrain and the road at table scale. Drag to turn it; look at the road and pinch to jump the rider there (a one-line hint says so until you try it). Vertical scale: true 1×, 1.5×, 2× or 3×. |
| **Ride it** | Set your power in W/kg and watch a rider climb at 60× speed, with live km, altitude, gradient of the next 100 m and time. Times come from a physics model, not a guess. A soft chime plays from the rider at the start and a bell rings from the summit flag on arrival, as spatial sound. |
| **Compare** | Open a second climb in its own volumetric window, optionally at the same scale (same width and same height scale), and race both riders on the same clock. |
| **Table mode** | A Mixed (passthrough) Full Space stage. Plane detection picks a table, then a bed, then any furniture-height surface within 4 m, and lays the relief on it (up to 1.1 m wide) with its lowest edge towards you, so you can walk around the mountain. Pinch the road there too. |

| Atlas + relief | Table mode on a detected surface |
|---|---|
| ![Atlas and relief side by side](docs/images/atlas-and-relief.jpg) | ![The relief placed on the bed found by plane detection](docs/images/table-mode.jpg) |

| Compare: Angliru vs Alpe d'Huez | Stelvio, auto-oriented so the low edge faces you |
|---|---|
| ![Two reliefs racing](docs/images/compare-ride.jpg) | ![Stelvio relief](docs/images/relief-stelvio.jpg) |

All images are screenshots of the app running in the official PICO OS 6 emulator.

## PICO platform features used

- **Multi-window**: a planar atlas plus one or two volumetric reliefs, opened and closed with `SpatialNavigator`
  and placed relative to each other (`Placement.left` / `Placement.right`). The relief is the default window
  and opens its atlas beside it.
- **Volumetric 3D content**: glTF terrain and road models, a heightfield collision mesh for hit testing,
  attachment panels (summit label, info panel) and a custom ECS `System` that moves the riders every frame.
- **Full Space + passthrough**: `Stage` opened with `StageStyle.Mixed`; the windows are minimized while the stage
  is open and restored when you leave.
- **Scene understanding**: `PlaneTrackingManager` with semantic labels, behind the `com.picovr.permission.SPATIAL_DATA`
  runtime permission. Tables win, then beds, then any furniture-height horizontal surface within 4 m; if nothing is found
  (or the permission is denied) the relief floats at table height in front of you and says why.
- **Eye and hand input**: gaze + pinch on the 3D road (`detectSpatialTapGesture`, converted from view space into
  the terrain's local space) and pinch-drag to rotate (`detectSpatialDragGesture`).
- **PICO design system**: `SegmentControl`, buttons and colour scheme on the system glass material.
- **Comfort details**: reliefs are tilted 18° towards you and turned so their lowest edge faces you; vertical
  exaggeration is capped (28 cm of relief in a window, 45 cm on a table) so the summit stays low in the volume.

## Install and test

Tested on the PICO OS 6 emulator (PICO CLI 1.0.1). Built for PICO OS 6 devices, but not yet run on a headset.
Table mode has been tested only in the emulator's bedroom, where it picks the bed.

1. Download `climbscape-1.0.1.apk` from the [latest release](../../releases/latest).
2. Install it: `adb install climbscape-1.0.1.apk`
3. Launch **Climbscape** from the app library, or run
   `adb shell am start -n io.github.antonmareo10.climbscape/.platform.LaunchActivity`

In the emulator the mouse is your gaze and a left click is a pinch.

Suggested test path (about 3 minutes):

1. The Angliru relief opens in front of you and the atlas opens to its left. The hint under the relief shows the two gestures.
2. In the atlas, press **Ride it**: the yellow rider climbs and the info panel under the relief updates.
3. Pinch on the road in the 3D relief: the rider jumps to that point. Pinch-drag the relief to turn it.
4. Move the **W/kg** slider and watch the estimated time change. Try **2×** and **3×** vertical scale.
5. Press **Compare…** and pick **Alpe d'Huez**: a second relief opens to the right (PICO OS places it, and in the
   emulator it opens about 70° to the right; turn to see it or move it). Press **Ride it** to race both.
6. Press **Table mode** and allow **Spatial Data**. In the emulator's bedroom the relief lands on the bed.
   Walk around it, then press **Leave table mode**: the windows come back.

## Build from source

Requirements: JDK 21 (used for development), Android SDK 35, and the PICO Spatial SDK 6.3.4 from PICO's Maven repository (see
`settings.gradle.kts`).

```
./gradlew assembleRelease
```

The climb assets in `app/src/main/assets/climbs/` are prebuilt. To rebuild them, download the Copernicus DEM
GLO-30 tiles that cover the climbs and run:

```
python tools/build_climbs.py <dem_tiles_dir> app/src/main/assets
```

## Data, method and limits

- **Terrain**: Copernicus DEM GLO-30, © DLR e.V. 2010-2014 and © Airbus Defence and Space GmbH 2014-2018,
  provided under COPERNICUS by the European Union and ESA.
- **Roads**: © OpenStreetMap contributors, available under the Open Database License (ODbL 1.0). The route
  files in `data/gpx/` and the route data derived from them are offered under the ODbL.
- Elevation is sampled from the DEM every 20 m and smoothed over 200 m, so figures can differ a little from
  published climb sheets.
- Ride times use a steady-state power model (gravity, rolling resistance and air drag, with air density falling
  with altitude) for a 70 kg rider on an 8 kg bike: Crr 0.004, CdA 0.32 m², 97.6 % drivetrain efficiency, solved on
  every ~100 m segment (`RideModel.kt`). Wind, road surface, pacing and fatigue are not modelled:
  it is an estimate, not a prediction.

## How it was built

Climbscape was made by Antonio González Fernández with **Claude Code** (Anthropic's coding agent, running
Claude Opus 5.5) and the **PICO CLI 1.0.1**. The agent proposed the concept, wrote the Kotlin app and the Python
data pipeline, and tested every change itself: it built and installed the APK, drove the emulator with
`pico-cli interact` (clicking buttons through accessibility), took screenshots with `pico-cli capture`, read
logcat, and iterated on what it saw. The PICO SDK reference bundled with the CLI was its main documentation;
Claude Code also launched **Claude Fable 5.2** sub-agents to read and summarise that reference and the hackathon
rules, and to review the submission. `pico-cli interact` cannot perform 3D gestures, so the tap-on-road and
drag-to-rotate gestures were tested with real mouse clicks in the emulator window. No AI-generated images, video
or audio are used in the app or the demo video; the two sounds are synthesised from sine waves by
`tools/make_sounds.py`. Screenshots, logs and the fixes from those test loops are in
[docs/agent-loop](docs/agent-loop/README.md).

## Licence

Code: MIT (see `LICENSE`). Data: see "Data, method and limits" above.
