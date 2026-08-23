# MW DamageDealt Estimator

Client-side Minecraft 1.8.9 Forge mod for Hypixel Mega Walls. It estimates how
much damage each player has dealt and shows the totals per team as an overlay.

The server never tells the client who hit whom, so the mod matches up the two
things it can see: a player's swing animation, with where they were standing
and looking, and another player's health dropping. The best-matching swing gets
credited. Everything below follows from that.

## Features

- **Melee damage**, attributed per player and summed per team
- **Bow damage.** Arrows carry their shooter in the spawn packet, so hits are
  credited correctly whenever the archer is loaded on your client. When the
  shooter cannot be established — typically a shot from outside tracking range
  — the damage is discarded rather than blamed on someone standing nearby
- **Absorption is counted.** Damage soaked by yellow hearts used to disappear
  from the totals entirely
- **Only damage to players counts.** Mobs and withers are ignored
- Teammates are never credited for damage to each other, and team colours come
  from the scoreboard

### Overlay

`O` cycles: team totals → team totals with every player → off. Tracking keeps
running while the overlay is off.

`P` opens a screen where you drag the overlay to wherever you want it. Arrow
keys nudge it a pixel at a time, and text parked on the right half of the
screen right-aligns itself. The position is saved to
`config/mwdamagedealt.properties` as a fraction of the screen, so it stays put
across resolution and GUI scale changes.

### Chat report

`K` sends the current team totals to party chat. Three second cooldown, and the
message is trimmed to fit.

### Resetting

- Hold `I` for one second to clear all stats
- Automatic reset when deathmatch starts

## ⚠️ Limitations ⚠️

- **Damage is estimated, not reported.** Simultaneous hits, knockback and lag
  all cost accuracy
- **Roughly 75 blocks.** The server only sends entity data within its tracking
  range, so damage further away is invisible to any client-side mod. This is a
  server-side limit and cannot be worked around by a mod
- **Your own team reads high.** Within that 75 block radius, the players
  standing nearest you are usually your own teammates, so their hits are seen
  far more consistently than the enemy's. Comparing your team's total against
  another team's is rough at best — the gap is partly a measure of who you
  spent the game standing next to
- **Ability and skill damage is not counted** — only melee and bow
- Splash potion damage is not attributed

## Sample

<img width="896" height="748" alt="sample" src="https://github.com/user-attachments/assets/58968c87-2381-4ec5-b680-9252d5dfae15" />

## Download

[Download MW-DamageDealt-Estimator](https://github.com/Haiselita/MW-DamageDealt-Estimator/releases)

- Minecraft 1.8.9
- Forge

## Building

Requires JDK 8. Gradle 4.5 with ForgeGradle 2.1 does not run on newer JDKs.

```
JAVA_HOME=/path/to/jdk8 ./gradlew build
```

The jar lands in `build/libs/`.

## Disclaimer

This mod does not modify gameplay mechanics. It does not provide combat
advantages such as auto-aim, hitbox changes or damage manipulation. It reads
information the client already has and displays it.

All damage values are estimated client-side and are not official game values.

Not affiliated with or endorsed by Hypixel. Use at your own risk.

## Licence

Copyright (c) 2025 haiselita. See [LICENCE.md](LICENCE.md).
