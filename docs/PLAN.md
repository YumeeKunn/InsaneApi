# InsaneApi — Data Format, Index & Build Plan

Goal: client mod (Fabric). Keybind → menu → "InsaneApi". ON karte hi player ke **loaded chunks**
ka pura block-level data file mein save hoga — bina koi block mine kiye, server ko kuch bheje bina.
Sirf wahi chunks jo server ne client ko bheje hain (loaded radius).

Model (tumhari requirements ke hisaab se):
- Har dump-start = **ek nayi session file**.
- Files ke **bahar ek index.json** — har file ka naam, usme kaha se kaha tak data hai (range), counts, start/end entry.
- Start par mod index padh ke check karega kaha tak data pehle se stored hai, screen par message dega, phir sirf naye/missing (aur agar re-verify ON hai to badle hue) chunks is nayi file mein jayenge — purana data **rewrite nahi** hoga.
- Leave/stop par file finalize + index mein **end entry**.
- Dump ke dauran screen ke side par **live feed** — normal Minecraft font + MC text colors (JSON text jaisa style) mein lines scroll hongi (toggle-able). Koi hacker/green terminal style nahi.

Insane SMP wale bedrock-ginti format se advance: yeh **har block type, har coordinate, full state** dega.

## 1. Files — naam aur jagah

```
<gamedir>/insane-api/
  index.json                                      <- BAHAR wala index (saari files ki list + ranges + hashes)
  <serverSlug>_<yyyymmdd-hhmmss>.json.gz          <- ek dump session ki file (har start = nayi file)
  <...>.part                                      <- recording ke dauran (finalize par rename)
  <...>_snapshot.json.gz                          <- saari session files fold karke clean current-state (export se)
e.g. insane-api/playmc_20261206-143022.json.gz
```

- Gzip ON. Recording `.part` pe, complete hone par final naam (aadhi file final naam par kabhi nahi).
- index.json bhi atomic write (temp + rename) — har update par.

## 2. Stored format (v1) — palette mode (lossless)

Game khud chunks ko palette mein rakhta hai, hum wahi format use karenge. **Har block ka exact data recover ho sakta hai**, par file chhoti rehti hai.

```
Header
  format: "insaneapi/session/v1"
  minecraftVersion, dataVersion, dimension(s), modVersion
  dumpedAt (ISO time), server/world identity, playerPos (start wala), renderDistance
  chunkEntryCount, totalNonAirBlocks

chunks[]  — har record hue chunk ki entry (ek session file mein ek chunk ek baar; andar hi badla to dobara entry, later jeetega)
  dimension, chunkX, chunkZ, revInFile
  minY (-64 overworld), sections (24), sectionHeight (16)
  heightmap: optional MOTION_BLOCKING[256]
  blockEntities[]: {x,y,z absolute, type, nbt{...whatever client has}}
  sections[] — per Y-section (present flag ke saath; missing != air)
    sectionY (-4..19), present: true/false
    palette[]: [ "minecraft:air", "minecraft:stone",
                 {"id":"minecraft:oak_stairs","props":{"facing":"north","half":"bottom","shape":"straight"}} ]
    data — per-section auto-pick, jo chhota hoga wahi store (teeno lossless):
      - single-state (saara air / saara stone): palette akela, data bilkul nahi
      - sparse:  "blocks":[{lx,ly,lz,p}...] sirf non-air entries (air = list mein nahi)
      - packed:  "packed":{"bits":n,"data":"<base64, 4096 indices>"} (dense sections ke liye)
    biomes: optional, section ke unique biomes
```

Example (ek section ka chhota hissa):
```json
{"dimension":"minecraft:overworld","chunkX":6,"chunkZ":-2,"sections":[
  {"sectionY":-4,"present":true,
   "palette":["minecraft:air","minecraft:stone",{"id":"minecraft:diamond_ore"}],
   "blocks":[{"lx":3,"ly":11,"lz":5,"p":2},{"lx":3,"ly":11,"lz":6,"p":1}]}]}
```
`p:2` matlab palette[2] = diamond ore, absolute coord = (6*16+3, -64+(-4*16)+11, -2*16+5) = (99,-117,-27).

## 3. Bahar wala File Index (index.json)

Har session file ki ek entry. Start par entry banti hai, leave/stop par end-entry bharta hai.
Isi se start-time coverage check hota hai ("kaha se kaha tak pehle se data hai").

```json
{
  "format":"insaneapi-index/v1",
  "recordings":[
    {"id":"20261206-143022",
     "file":"playmc_20261206-143022.json.gz",
     "server":"play.example.com:25565","mcVersion":"26.3",
     "startedAt":"2026-12-06T14:30:22Z","endedAt":null,"status":"recording",
     "dimensions":{
       "minecraft:overworld":{"chunkRange":{"minX":-30,"maxX":30,"minZ":-30,"maxZ":30},
                             "yRange":[-64,319],"chunkCount":625,"blockCount":1234567}}},
    {"id":"20261206-210105","file":"playmc_20261206-210105.json.gz","server":"play.example.com:25565",
     "startedAt":"...","endedAt":"2026-12-06T21:40:00Z","status":"finalized","dimensions":{...}}
  ],
  "coverage":{   // start-check ke liye server+dimension wise union
    "play.example.com:25565|minecraft:overworld":{
      "ranges":[{"minX":-30,"maxX":30,"minZ":-30,"maxZ":30}],
      "chunkHashes":{"12,-8":"9f3ac2e17b","13,-8":"c41d09aa77"}}}
}
```

- `status`: `recording` (chal raha hai) / `finalized` (saaf band hua) / `partial` (crash — `.part` bacha).
- `chunkCount` + bbox area dono hain, taaki holes (L-shape walk) pakde jayein — bbox area > chunkCount matlab beech mein gaps hain.
- `chunkHashes`: re-verify mode ke liye (section 8). Har finalized session par update hota hai. Size chhota (625 chunks ≈ 30 KB).

## 4. Andar wala Block Index (derived, optional)

Insaan ke padhne ke liye view — Insane SMP bedrock list jaisa, par **saare block types** ke liye.
File mein default store **nahi** hota (akela stone-coordinates wala hissa hi file ko double kar dega); palette se kabhi bhi banta hai,
chaho to alag `*_blockindex.json` export milega (common blocks exclude option ke saath).

```json
"blockIndex": {"minecraft:diamond_ore": [[99,-117,-27], ...], "minecraft:chest": [[102,-60,14], ...]}
```

Absolute coords, derived. Stored truth palette format rehta hai.

## 5. Menu modes (dump se pehle user choose karega)

1. **Palette (default, recommended)** — lossless, compact, gzip ke saath manageable size.
2. **Detailed list** — har non-air block `{x,y,z,block,state{...}}` explicit. Bilkul wahi jo tumne bola ("konse block kahan hai"), par file bahut badi (section 6).
3. **Filtered** — sirf chosen blocks (ores, chests, spawner, beds... user tick karega) — sabse chhoti, fast.

Toggles: live feed on/off (section 9), re-verify covered chunks on/off (section 8), blockEntities on/off, block-index export on/off, "common blocks exclude karo".

## 6. Per-chunk size aur bulk storage (space kam, detail pura)

Ek chunk = 16x384x16 = 98,304 positions, 24 sections. Size terrain pe depend karta hai.
Neeche per-chunk **gzipped** averages hain (rough, typical overworld):

| Terrain | Reason | Size/chunk (gzip) |
|---|---|---|
| Ocean / flat | zyada air+water, palette chhota | ~5-10 KB |
| Plains + caves | stone dominant, kuch air pockets | ~15-30 KB |
| Mountain / lush cave | palette bada, zyada variety | ~30-60 KB |
| Storage room (bahut chests) | blockEntities ka NBT bada | 60-150 KB+ |

Bulk total (render-distance 12 = 625 chunks, packed mode):
- plains/caves average ~20 KB/chunk -> **~12 MB per session file**
- Detailed-list mode hota to wahi ~75-150 MB (isiliye avoid)

**Kam space + zyada detail ka tareeka (design):**
1. **Palette = full detail**: har state id + saare props (facing/half/waterlogged/age...) palette mein. Indices lossless. -> exact chunk wapas ban sakta hai. Detail loss blocks ke liye = zero.
2. **Per-section hybrid encoding**: single-state = data zero; sparse section (upar ki hawa) = non-air list; dense section (underground) = packed base64 indices. Har section apna sabse chhota form legi.
3. **Gzip** poori file pe (java.util.zip, koi native dep nahi).
4. **Index (block->coords) derived hai, stored nahi**: file mein default store nahi hoga. Palette se kabhi bhi regenerate ho sakti hai; chaho to alag `*_blockindex.json` export milega.
5. **Honest limit**: unopened chest ka inventory client pe aata hi nahi (server nahi bhejta) — blockEntity mein type/pos + jo NBT aaya (sign text aadi) milega, andar ka samaan nahi. Ye data client pe hai hi nahi, isliye dump mein bhi nahi aayega.

## 7. Dump pipeline (perf + correctness)

1. Button dabte hi main thread par chunks ki **snapshot list** (refs) lo — palette immutable hoti hai loaded chunk mein, safe hai.
2. Background thread par ek-ek chunk serialize karke gzip stream mein likho. Progress bar (chunks done / total). Cancel button.
3. Checkpoint flush har ~30 sec / ~100 chunks (crash par bounded loss).
4. `present:false` sections alag se mark — missing data aur air mein farak rahega (galat "sab air hai" conclusion nahi hoga).
5. Dimension player ke current dimension se. Singleplayer/multiplayer dono.
6. Naam/version header mein — baad mein tool isko seed/world ke saath compare kar sakta hai (jaise Insane SMP verify).
7. Har event (chunk saved / notable block / rate) feed-queue mein bhejta hai — foreground thread sirf draw karega (section 9).

## 8. Session lifecycle — start check, leave, end entry

### Start (rejoin ke baad dump ON)
1. index.json padho → is server/world + dimension ki coverage ranges dekho.
2. **Screen message**: "▶ Recording started · file: <...>.part · Pehle se covered: chunks (-30..30, -30..30), 625 chunks · Sirf naye/missing record honge". (Chat + actionbar + feed line teeno jagah.)
3. index mein **nayi entry** banao (status: recording, startedAt, file naam).
4. Nayi session file `...json.gz.part` kholo, header likho.

### Skip rule — purana data rewrite nahi hoga
Chunk load hote hi check:
- coverage range ke **andar** hai → default **skip** (record nahi). Range-based check, fast.
- Range ke **bahar** hai → record.
- **Re-verify toggle ON** hai to: covered chunks ka bhi hash banta hai, index ke `chunkHashes` se compare — same = skip, **badla = is nayi file mein record**. Hashing sasta hai; mehenga serialize sirf tab hota hai jab sach mein badla ho. (Tumhara "badla ho to capture" wala case yahi cover karta hai.) Iske saath do aur space-bachane wale rules hain: (1) flowing paani/lava ki states hash mein normalize hoti hain (level ignore) — sirf paani behne se duplicate revision nahi banta; (2) ek chunk maximum har 60 second mein ek baar rewrite hota hai (revision cooldown) — border par load/unload churn se duplicate spam khatam. Stop dabane par loaded chunks ka final state cooldown bypass karke capture hota hai.
- Ek session ke andar hi chunk badla (player ne mine kiya): unload/stop/checkpoint par re-hash → badla to is file mein ek aur entry (fold karne par later entry jeetega).

### Leave / stop par (end entry)
1. Pending queue flush.
2. File mein **footer** (chunks, blocks, endedAt, ranges) likho, stream band, `.part` → final naam rename.
3. index.json update: is entry ka `endedAt`, `status: finalized`, final counts + ranges. (**Yahi end entry hai jo tumne manga tha.**)
4. Screen message: "■ Recording ended · <file> · 625 chunks · 1,234,567 blocks saved".
5. `coverage` update: ranges union + recorded chunks ke hashes (agyi baar ke check ke liye).

### Crash hua to
- `.part` file aur index mein entry `status: recording` hi rahegi. Next launch par mod notice karega ("ek partial recording mili"): option (a) finalize as partial (footer likh ke rename, status=partial), (b) usi file mein resume karke aage likho.
- Checkpoint flush (section 7) ki wajah se loss hamesha bounded rahega.

### Server/world identity
- Multiplayer = server address; singleplayer = world save ka naam. Per-recording identity yahi hai.
- Limit (honest): same address par server apni world reset/regenerate kar de to client auto-detect nahi kar sakta — menu mein "coverage reset / nayi recording" option hoga.

### Snapshot export
"Export snapshot": is server ki saari session files ko time-order mein fold karke ek clean file (har chunkKey ka latest entry) — share / analyze / seed-compare ke liye.

## 9. Live feed overlay (Minecraft font style, toggle-able)

Dump ke dauran jo chunks/blocks store ho rahe hain, unki lines screen ke side par scroll hongi
(nayi line neeche, purani upar gayab). **Style bilkul simple Minecraft jaisa hoga** — game ka default font,
JSON text components wale normal MC colors (safed/gray/gold/aqua) aur text shadow. Koi hacker green
terminal / monospace font **nahi** — bilkul chat/tooltip jaisa vanilla look. Menu mein ON/OFF toggle, setting save hoti hai.

Line examples (yeh sab MC colors mein render hoga):
```
§6▶ Recording shuru · playmc_...part
  §7pehle se covered chunks skip honge
§fChunk 108,-27 saved §8· 48,213 blocks
§b+ Diamond Ore §f@ (1732,-54,-421)
§e+ Chest §f@ (1736,64,-419)
§8RATE 1.2M blocks/s · 214/625 chunks
```

### Kaise chalega (perf-safe, warna game freeze hoga)
- Har block print **nahi** hoga (lakhs/sec impossible + freeze). Rules:
  1. Har **record hue chunk** par 1 summary line.
  2. **Notable blocks** (config set: ores, chest, spawner, bed, ancient debris...) jab record hon — individual line, gold/aqua color mein highlight.
  3. Counter line har ~0.5 sec: blocks/sec + chunks done/total + queue depth (gray mein).
  4. Spawn cap ~15 lines/sec — zyada notable aaye to coalesce ("+14 more ores"). Bounded queue, load par drop-oldest.
- Render: game ke **default font** se text (koi custom font file nahi) — 26.x mein `Component.literal(...)` + `withStyle(ChatFormatting...)`, <=1.21.11 mein Yarn wala equivalent. Text shadow ON (vanilla jaisa). Side panel (config: right/left), halki translucent background (tooltip jaisi) ya sirf shadow text. Purani lines alpha fade. Max ~12 lines visible.
- Version split (HUD layer): 26.x mein `HudElementRegistry`, <=1.21.11 mein `HudRenderCallback` (26.1 mein purana hata diya gaya) — Stonecutter conditional.
- Toggle OFF = feed gayab, queue bypass, zero cost.

## 10. Build roadmap

- **M1 (core, 26.3)**: Stonecutter project setup; keybind (Right Shift) → Screen menu; dump engine (snapshot → async → palette format); session files + bahar index.json (coverage check, start/end entry, disconnect save, crash recovery); live feed overlay (MC font style). 26.3 official names (ClientLevel, ChunkSection, paletted container) — pehle verify karna padega 26.1 storage change ke baad API kaisa hai.
- **M2 (multi-version)**: Stonecutter nodes add karo — 1.21.11, 1.21.8, 1.21.4, 1.21.1, 26.1, 26.2, 26.3. Har version ke liye chunk-reading code conditional (Yarn <=1.21.11 vs Mojang 26.x, Java 21 vs 25, HUD API split).
- **M3 (optional extras)**: ESP highlight render, minimap, seed-compare tool jo is dump ko seed se verify kare, compact (purani superseded entries hatao).

## 11. Tumse confirm chahiye (build se pehle)

1. Default dump mode **Palette** theek hai, ya tum **Detailed list** hi default chahte ho (badi file)?
2. **Re-verify covered chunks (hash)** default ON rakhu (badle hue purane chunks bhi capture honge) ya OFF (sirf range-skip, fast)?
3. **Live feed** (MC font/colors, koi hacker-green nahi) default ON theek hai? Side right rakhu?
4. Include **blockEntities** (chest type/pos, sign text jo client pe hai) default ON?
5. File **.json.gz** theek hai, ya plain **.json** chahiye (bada par bina unzip tools ke khule)?
