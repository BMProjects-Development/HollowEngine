<p align="center">
  <img src="https://raw.githubusercontent.com/HollowHorizon/HollowEngine/refs/heads/dev/docs/assets/titles/welcome.webp"
       style="background-color: #110E11; padding: 0 20%; width: 100%; box-sizing: border-box;" alt="Logo">
  <h1 align="center">Hollow Engine</h1>
</p>

<p align="center">
  <a href="https://github.com/HollowHorizon/HollowEngine/commits/"><img src="https://img.shields.io/github/commit-activity/t/HollowHorizon/HollowEngine?style=for-the-badge&labelColor=a39774&color=ccac4b" alt="Commits"></a>
  <a href="https://github.com/HollowHorizon/HollowEngine/stargazers"><img src="https://img.shields.io/github/stars/HollowHorizon/HollowEngine.svg?style=for-the-badge&labelColor=a39774&color=ccac4b" alt="Stars"></a>
  <a href="https://github.com/HollowHorizon/HollowEngine/graphs/contributors"><img src="https://img.shields.io/github/contributors/HollowHorizon/HollowEngine.svg?style=for-the-badge&labelColor=a39774&color=ccac4b" alt="Contributors"></a>
  <a href="https://github.com/HollowHorizon/HollowEngine/releases"><img src="https://img.shields.io/github/downloads/HollowHorizon/HollowEngine/total?style=for-the-badge&labelColor=a39774&color=ccac4b" alt="Downloads"></a>
  <a href="https://discord.gg/qKpPhkwGCY"><img src="https://img.shields.io/discord/1081609215484887051?style=for-the-badge&label=Discord&logo=discord&logoColor=d9e0ee&labelColor=a39774&color=ccac4b" alt="Discord"></a>
  <img src="https://img.shields.io/codefactor/grade/github/bmprojects-development/hollowengine?style=for-the-badge&labelColor=a39774&color=ccac4b" alt="CodeFactor">
</p>

---

## Introduction

HollowEngine is a content creation engine for Minecraft. It combines Kotlin scripting, visual programming, and tools for building NPCs, events, gameplay systems, and interactive experiences.

### Contact & Links

- [CurseForge](https://www.curseforge.com/minecraft/mc-mods/hollowengine) - Published builds grouped by Minecraft version and loader
- [Telegram Channel (Ru Only)](https://t.me/hollowengine) - Devlogs and announcements
- [Discord Community](https://discord.gg/qKpPhkwGCY) - Help and updates
- [Documentation](https://0mods.team/) - Guides and API reference
- [AI Wiki Assistant](https://deepwiki.com/HollowHorizon/HollowEngine) - Interactive help

## What It Provides

- In-game IDE with syntax highlighting, code analysis, dockable tool windows, an embedded game viewport, a console (commands and Kotlin), and file previews
- Kotlin Scripting with full access to the game's classes without having to re-enter the game, including client/server-side scripts, startup scripts, shared scripts, and `.mixin.kts` mixin scripts
- Optional Narrative addon with visual story graphs, dialogues, resumable Kotlin stages, and cutscenes
- Advanced model system (.gltf, .glb, .obj, .fbx, .bbmodel, .geo.json)
- Animator with layers and a visual state graph editor
- VFX system with a particle editor, renderers, sub-emitters, glow, and sky effects
- Shader graph: node-based `.material` editor connected to VFX and previews
- Advanced UI framework that includes a Compose-like DSL, a CSS-like styling system (HSS with imports and theme variables), 3D transformations, masks, effects, and a reusable node graph canvas
- NPC tooling with models, textures, animations, interactions, and trades
- Scene and camera tooling for cinematic workflows
- Embedded asset, resource pack, and datapack loading
- Addons in a universal jar (Fabric and NeoForge), including addons embedded in other mods, and project import/export
- MCP server addon that lets AI agents inspect and drive the running game

## Current Platform Support

- Minecraft `1.21.1`
- Fabric
- NeoForge
- Kotlin `2.4.0`

## Project Layout

- `runtime/`: main engine, UI, gameplay integration, tests
- `bridge/`: shared compatibility layer (bootstrap <---> bridge <---> runtime)
- `bootstrap/`: shared bootstrap code and resources
- `bootstrap-fabric/`: Fabric bootstrap implementation
- `bootstrap-neoforge/`: NeoForge bootstrap implementation
- `addons/compiler/`: scripting compiler addon
- `addons/compiler/schema/`: Kotlin compiler plugin for component schemas
- `addons/narrative/`: story graphs, dialogue, and cutscene addon

## Quick Start

1. Install the HollowEngine jar into your `mods/` folder. One jar covers both Fabric and NeoForge.
2. If you use scripting, install `HollowEngineCompiler-*.jar` as well. Addons work from `mods/` like any other mod, or from `hollowengine/addons/` if you prefer to keep them apart. If both folders contain the same addon id, the newest version is selected at startup.
3. For stories and cutscenes, install `HollowEngineNarrative-*.jar` and add `hollowengine-narrative` to **Depends on addons** in the project settings.
4. Start Minecraft.
5. Open the in-game editor and begin creating content.

## Build From Source

Use the Gradle wrapper from the repository root:

- `.\gradlew.bat buildAndCollect` - build enabled bootstrap platforms and collect outputs into `merged/`
- `.\gradlew.bat test` - run JVM tests
- `.\gradlew.bat buildAddons` - build and collect every addon, including the compiler
- `.\gradlew.bat developmentJar` - build `build/development/HollowEngine-<minecraft>-<version>-dev.jar` for compiling external addons

`build` also produces the development jar, and `buildAndCollect` copies it into `merged/`. It exposes engine classes (including `common.addons` and UI), the bridge, and bundled libraries directly on the compile classpath. Use it as `compileOnly` with Mojang/Parchment mappings and the Kotlin version used by HE. Install the regular universal jar in the game; the development jar is only for compilation.

For an addon tied to a mod, use the [addon template](addons/template/README.md). Its entrypoint is compiled into the mod jar and HE activates it only when that mod is installed. Independent addons continue to use the separate format-3 jar.

### IntelliJ IDEA

> [!NOTE]
> In IntelliJ IDEA 2026.1, calls such as `component.schema()` may be marked unresolved even when Gradle builds successfully. The editor loads only bundled K2 compiler plugins by default. To enable component schema support, open **Find Action** (`Ctrl+Shift+A` on Windows/Linux), select **Registry...**, turn off `kotlin.k2.only.bundled.compiler.plugins.enabled`, and reload the Gradle project. This setting applies to the whole IDE.

## License

This project is licensed under the Creative Commons Attribution-NonCommercial-ShareAlike 4.0 International License.

## Other

<div align = center>
<a href="https://www.star-history.com/?repos=HollowHorizon%2FHollowEngine&type=date&legend=top-left">
 <picture>
   <source media="(prefers-color-scheme: dark)" srcset="https://api.star-history.com/chart?repos=HollowHorizon/HollowEngine&type=date&theme=dark&legend=top-left&sealed_token=mg1yo5gPS_6Pv-pnckCZgik91hdi3ebpXVBFuykmMUHnJr_NRp5xsLA9DkXgCwxX5b2xdzhdGFyX97I_56WCBkSPLjA_ZO3g7OH3vnwdggSBVo81MdfGrg" />
   <source media="(prefers-color-scheme: light)" srcset="https://api.star-history.com/chart?repos=HollowHorizon/HollowEngine&type=date&legend=top-left&sealed_token=mg1yo5gPS_6Pv-pnckCZgik91hdi3ebpXVBFuykmMUHnJr_NRp5xsLA9DkXgCwxX5b2xdzhdGFyX97I_56WCBkSPLjA_ZO3g7OH3vnwdggSBVo81MdfGrg" />
   <img alt="Star History Chart" src="https://api.star-history.com/chart?repos=HollowHorizon/HollowEngine&type=date&legend=top-left&sealed_token=mg1yo5gPS_6Pv-pnckCZgik91hdi3ebpXVBFuykmMUHnJr_NRp5xsLA9DkXgCwxX5b2xdzhdGFyX97I_56WCBkSPLjA_ZO3g7OH3vnwdggSBVo81MdfGrg" />
 </picture>
</a>
</div>
