# How the agent built and checked Climbscape

Climbscape was written, built and tested by a coding agent, Claude Code (Claude Opus 5.5), with sub-agents on Claude Fable 5.2 for reading the SDK docs, checking the rules and reviewing the entry. Antonio González Fernández set the goal, approved the idea and published the entry.

Each loop went the same way: build with Gradle, install on the PICO OS 6 emulator with `adb`, open the app, take a screenshot with `pico-cli capture screenshot`, read the screenshot and `logcat`, change the code, and run it again.

All images on this page are real emulator screenshots taken during those loops. They have been cropped and labelled, and nothing else has been changed.

## 1. A relief seen straight on showed mostly its side wall

![Before and after: tilt and facing](01_tilt_and_face.jpg)

- **What the agent saw:** in the first builds the Angliru window showed a brown side wall and very little road.
- **What it changed:** reliefs are now tilted 18° towards the user (`WINDOW_TILT_DEG` in `ReliefVolume.kt`). Each climb also turns so that its lowest edge faces the user (`Climb.viewYaw`).
- **How it checked:** with new screenshots of every climb.

## 2. At 3× the Stelvio hid its own road

![Before and after: height cap](02_height_cap.jpg)

- **What the agent saw:** at 3× vertical scale the Stelvio became a tall wall, and the road ran up behind it.
- **What it changed:** each climb's vertical scale is now capped, so the relief stays at most 28 cm tall in a window (`cappedExaggeration`). The atlas tells the user when the cap is applied.
- **How it checked:** with new screenshots at 3×.
- **Version 1.0.1:** when two climbs are compared at the same scale, both now use the lower of their two capped values, so their heights can be compared too.

## 3. The windows did not come back after table mode

- **What the agent saw:** after leaving table mode, `logcat` showed that the atlas and relief windows stayed minimised.
- **What it found:** PICO OS only lets an app restore its windows while its Stage is still open. So `TableStage.leave()` now restores them before it calls `closeStage()`. In 1.0.1 it also retries when the Stage is closed some other way.
- **How it checked:** the log line `restore ClimbscapeRelief -> true`.

## 4. Was the relief really on a detected surface?

![Table mode on the emulator bed](03_table_on_bed.jpg)

The agent logged every plane that PICO's plane detection reported. The relief is placed on the best horizontal table or bed within 4 m. Here is one run from 27 Dec 2026 (shortened):

```
planes(57) state=RUNNING: ... BED/HORIZONTAL_DOWNWARD p=Vector3(x=-0.379, y=0.582, z=-2.967) bb=1.397x1.328 ...
table spot: TableSpot(top=Vector3(x=-0.379, y=0.582, z=-2.967), sizeM=1.1, found=true, what=bed) granted=true
```

Table mode has only been tested in the emulator's bedroom, not yet on a headset.

## 5. Testing hand gestures without a headset

`adb shell input tap` does not create a spatial tap in the emulator. So the agent tested the pinch on the road with real mouse clicks inside the emulator window. It then checked that the tap reached the right point on the climb:

```
tap view=Vector3(x=0.0764, y=-0.1812, z=0.0939) local=Vector3(x=0.0818, y=0.0733, z=-0.1568) -> d=2801.9
```

After that click the panel read `km 2.8 · 533 m · 17.7 %`, the real gradient of the Angliru at that point.

## 6. Spatial sound (1.0.1)

The start chime and the summit bell are short WAV files made by `tools/make_sounds.py`, which synthesises them from plain sine waves. They play from the rider and from the summit flag through `ObjectAudioComponent`, with inverse-square distance falloff.

The agent cannot hear the emulator, so it checked the Android audio mixer instead. When a ride starts, `dumpsys media.audio_flinger` shows one new track per relief on the `SPATIALIZER` output, marked `Spatial 1`.

## What the agent could not check

- It has not run the app on a PICO headset, so comfort, the real feel of hand input and real-room plane detection are still untested.
- Placement of the second window is decided by PICO OS. In the emulator's room the comparison relief opens about 70° to the right.
