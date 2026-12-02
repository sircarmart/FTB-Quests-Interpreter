# FTB Quests Interpreter

A client-side Minecraft mod that automatically translates [FTB Quests](https://www.curseforge.com/minecraft/mc-mods/ftb-quests-forge) into the language you selected in Minecraft's settings. It works with any modpack, with no pre-made translations needed.

> **Status:** early development. Nothing is translated yet.

## How it works

- When you open the quest book, the quest text you see is sent to a free online translation service, translated into your game language, and cached on your computer. Next time it loads instantly.
- Formatting (colours, images, page breaks, links) is preserved.
- Quest files are never modified. In FTB Quests editing mode you always see the original text.
- Client-only: servers don't need it, and you can join servers without it.

**Privacy note:** quest text (and only quest text) is sent to the configured translation service.

## Supported versions

| Minecraft | Loader | FTB Quests |
|---|---|---|
| 1.19.2 | Forge 43.x | 1902.5.x |

NeoForge support is planned.

## Building

Requires JDK 17+ (Gradle downloads a Java 17 toolchain automatically if needed).

```sh
./gradlew build                      # jar in forge-1.19.2/build/libs/
./gradlew :forge-1.19.2:runClient    # dev client with FTB Quests
./gradlew :core:test                 # unit tests (no Minecraft needed)
```

## Project layout

- `core/`: pure Java translation engine (formatting protection, providers, cache). It has no Minecraft dependency.
- `forge-1.19.2/`: Forge adapter (mixin into FTB Quests, config, client events).

## License

[MIT](LICENSE)
