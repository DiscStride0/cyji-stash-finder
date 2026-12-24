# Cyji Stash Finder

Meteor Client addon for Minecraft 1.21.11. Made by cyji.

## Build

Needs JDK 21 and an internet connection (the first build downloads Minecraft and Meteor).

- Windows: `gradlew.bat build`
- Linux / macOS: `./gradlew build`

The jar is `build/libs/cyji-stash-finder-1.0.0.jar`. Put it in `.minecraft/mods` next to Fabric Loader
(0.18.2 or newer) and Meteor Client for 1.21.11.

No JDK? Upload this folder to a GitHub repository (include the hidden `.github` folder). The Actions
tab builds it and offers the jar as a download.

## Use

1. Wear an elytra (spares in your inventory are swapped in automatically). No rockets needed.
2. Open the Meteor GUI, category **World**, module **Cyji Stash Finder**.
3. Paste your Discord webhook into **webhook-url** and press **Send test report**.
4. Turn the module on. It turns on Stash Finder for you and turns off Elytra Fly.

## What it does

| Situation | Behaviour |
|---|---|
| Old chunks around you, no clear trail | Flies away from 0,0 |
| No old chunks nearby | Mapping mode: spiral, waiting for chunks to load |
| Long thin run of old chunks with new chunks on both sides | Follows it |
| Trail splits | Takes the branch best lined up with its heading |
| Trail ends | Lands |
| Stash Finder hit | Flies there, lands, renders it, posts to Discord, carries on |
| Low health, or worn elytra with no spare | Lands and turns off |

## Test this first

- **Chunk detection is a heuristic.** It reads block palettes. Leave `show-chunks` on (red = old,
  green = new) and check it where you know the answer: fly out into fresh terrain, then look back at
  chunks you generated before a restart. Anti-xray or unusual server software can break it.
  Chunks you have already seen keep their first colour (saved in `meteor-client/cyji-stash-finder`).
- **Flight** is velocity-controlled (no rockets), like VolytraFly. Start with low speeds. If you get
  rubberbanded, lower `search-speed`, `follow-speed` and `acceleration`.
- **Render distance:** a trail must be narrower than what you can see, or it just looks like old
  terrain. Keep your render distance high.
- **Nether:** set `cruise-y` to suit (above the roof if the server allows it). Flying through caverns
  is not handled well.

## Stash Finder notes

Its own settings decide what counts as a stash (`minimum-storage-count`, block list). Stashes it
saved in earlier sessions are reported when you load them again and this addon has not reported them.
Shulker count means placed shulker boxes only. Barrels are drawn but not counted in the message.
The "suspected owner" is a guess from sign text.

## Credits

Flight approach and mapping spiral based on
[VolytraFly](https://github.com/Volizray/VolytraFly-Addon) by Volizray (CC0). `SurveyPath.java` is
taken from it. VolytraFly targets a newer Minecraft version, so the rest is rewritten for 1.21.11.
Its full autonav (route planner, highways, map clicking) is not included; this addon steers to
waypoints and climbs over obstacles.
