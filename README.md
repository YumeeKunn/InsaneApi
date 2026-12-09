# InsaneApi

A client-side Fabric mod for Minecraft. Press **Left Shift or Right Shift** to open the menu, then start
recording: every chunk loaded by the server is read block-by-block (no mining needed) and
written to a `.json.gz` session file, with an external `index.json` tracking each file's
covered chunk range, counts and start/end entries.

## Features

- **Keybind menu** (Left Shift or Right Shift by default, rebindable in Controls)
- **Discord spawner alerts** — per-type toggles (skeleton/zombie/spider/trial); unticked types are never sent
- **Panel/server API** — set your own **Server URL** in the menu (change it any time, any server) and
  every detected spawner is POSTed to `{serverUrl}/api/spawner/report`
- **Session files** — one file per dump start, streamed gzip JSON:
  - `Palette` mode (default): full block states + properties in per-section palettes,
    sparse or packed indices — lossless, small files
  - `Detailed` mode: every non-air block explicit `{x,y,z,block,props}`
  - `Filtered` mode: only tracked blocks (ores, chests, spawners, ...)
- **External index** (`insane-api/index.json`): every file listed with its
  chunk range, counts, start/end times and status. On the next start the mod
  checks coverage and **skips already covered chunks** (no rewrite).
  Optional hash re-verification re-records changed chunks.
- **Safe saving**: atomic finalize on stop/disconnect, periodic checkpoints,
  crash recovery for partial files (`.part` -> `.partial.json.gz`).
- **Live feed overlay** (Minecraft font + vanilla colors, toggleable, ON by
  default): scrolling lines for saved chunks, notable blocks and the
  current write rate.
- **Block entities** included with their client-side NBT (chest type/position,
  sign text, ...). Note: unopened container inventories are not sent to the
  client by the server, so they cannot be captured.
- **Snapshot export**: fold all session files of the current server into one
  clean current-state file.

## Output files

```
insane-api/
  index.json                                          <- external file index
  <server>_<timestamp>.json.gz                       <- one dump session
  <server>_<timestamp>.json.gz.part                  <- while recording
  <server>_snapshot_<timestamp>.json.gz              <- folded export
```

Config lives in `config/insaneapi.json`.

## Panel / server API

Open the menu (Shift) and fill in:

| Field | Meaning |
|---|---|
| **Server URL** | Base URL of your panel, e.g. `http://127.0.0.1:3995` or `https://panel.example.com`. Saved in `config/insaneapi.json` and changeable at any time. |
| **API key (optional)** | Sent as the `X-Api-Key` header when your panel requires it. |
| **Send Spawners to Server** | Master switch for this channel (independent of the Discord toggles). |
| **Test Server Connection** | Sends one empty report so you can confirm the URL works. |

Request the mod makes (batched, max 25 spawners per call):

```http
POST {serverUrl}/api/spawner/report
Content-Type: application/json
X-Api-Key: <optional>
```
```json
{
  "source": "insaneapi",
  "dimension": "overworld",
  "spawners": [
    { "x": 40, "y": 30, "z": 40, "type": "Zombie",
      "entity": "minecraft:zombie", "chunk": [2, 2] }
  ]
}
```

The sender is asynchronous and paced, dedupes per spawner position for the
process lifetime, and retries once on HTTP 429.

## Building

Requires **JDK 25** (plus JDK 21 for the 1.21.11 target, auto-detected via Gradle toolchains)
and the included Gradle wrapper:

```bash
./gradlew build            # builds 26.3, 26.2 and 1.21.11 jars
./gradlew buildAndCollect  # also copies them to build/libs/1.0.0/
# jars: versions/<version>/build/libs/insaneapi-1.0.0+<version>.jar
```

## Versions

Built from one codebase with [Stonecutter](https://github.com/KikuGie/stonecutter):

- **26.3** — Fabric Loader 0.20.1, Fabric API 0.169.0+26.3 (JDK 25)
- **26.2** — Fabric Loader 0.20.1, Fabric API 0.161.1+26.2 (JDK 25)
- **1.21.11** — Fabric Loader 0.20.1, Fabric API 0.141.6+1.21.11 (JDK 21)

`./gradlew build` builds all three jars (`versions/<ver>/build/libs/`), or run
`./gradlew buildAndCollect` to gather them into `build/libs/1.0.0/`.
The sources are written for the active version (26.3); switch with
`./gradlew "Set active project to 26.3"` (or 26.2 / 1.21.11).

## License

MIT
