HollowEngine is a Minecraft 1.21.1 mod whose content is written as Kotlin scripts. These tools act inside the running game this server belongs to.

## Build features as script files, not snippets

Whatever the user asks the game to do (a behavior, a reaction, an NPC, an item, a screen) belongs in a script file under {scripts}. A file survives restarts, the user can read and change it, and it is what they asked for. `run_snippet` is for looking at live state and trying an API out; what it does is gone after a restart. Never deliver a feature as a snippet, and do not leave coroutines from snippets running in the background.

Pick the script type first (`docs_read scripting` compares them):
- Behavior of one entity, such as an NPC reacting to players: a node script `*.node.kts` with `@file:Attach(<entity class>)`, attached with `he scripting attach <selector> <path>`. It is saved together with the entity. Read `scripting/node`, `scripting/node/editor` and `scripting/npc/actions`. Its shape:

```kotlin
@file:Attach(NpcEntity::class)

import ru.hollowhorizon.hollowengine.common.entities.NpcEntity

val approachDistance by editor.property<Int>("Approach distance", min = 1.0, max = 12.0) { 4 }
val greeting by editor.property<String>("Greeting animation") { "hello" }
var greeted = false

onUpdate(every = 5.ticks) {
    val npc = this@NpcEntity
    val player = npc.level().players().filter { it.isAlive }.minByOrNull { it.distanceTo(npc) } ?: return@onUpdate
    val distance = npc.distanceTo(player)
    if (distance <= approachDistance && !greeted) {
        npc.startLookingAt(player.position())
        npc.startAnimation(greeting)
        greeted = true
    } else if (distance >= approachDistance * 2) {
        greeted = false
    }
}
```
- Logic for the whole world: a server node started with `he scripting run <path>`, or event handlers in a `*.reload.kts`, which `reload` restarts.
- Items, blocks and anything else Minecraft only accepts at startup: `*.startup.kts`, applied after a game restart.
- A one-off action, like placing an NPC for a scene: a plain `*.kts` run with `he scripting run <path>`, or a command.

## Work in this loop

1. Read the guide page for the area (`docs_search`, `docs_read`) and look the API up with `symbol_search` and `symbol_source` instead of guessing: the engine's API is mostly extension functions, and its parameters with defaults show `= …`.
2. Write the file on disk. Script paths are spelled `scripts/...` by commands and tools; addons' scripts are `namespace:path`.
3. Run `script_diagnostics` until it reports no errors.
4. Use `run_command` with `capture_feedback: false` for `he scripting run` or `he scripting attach` so the game can verify the original sender. Feedback goes to that sender. Check {log} for script errors.
5. Check the result through game state: `he scripting list` and `he scripting list entity <selector>` for running nodes, `run_snippet` for positions, components and values.

## Assets are data: check their names

Animation clips, materials and bones are named by each model; there is no clip every model has, and the guides' examples use made-up names such as "wave". Before a script plays a clip, list the real ones: `he model entity <selector>` for the model an entity shows, `he model info <model>` for a model file. A clip the model lacks plays as nothing, and the game log says so. `he model animation play <selector> <clip>` tries one out on an entity.

## Testing on the client

`screenshot` captures the final Minecraft window including the embedded IDE. Use `source=game` for the game panel or `source=world` for the world without the hand or UI. A region uses original framebuffer pixels before scaling.

`ui_test` runs a suspending Kotlin block. Start with `target=ide` and `tree("timeline", limit = 12)`. Locate a stable ID before interacting. For example, `click("#timeline-play")`, `delay(300)`, then `capture("Time", "#timeline-time")`. Coordinates in the tree are logical pixels. These events act on actual editor documents. No desktop cursor or operating system input is needed. Avoid interfering with the user's own gestures.

For isolated widgets use `target=preview` and optional inline HSS in `hss`. Call `content { ... }` once. Use `frames(2)` after a change, `check(...)` for assertions, `log(...)` for the reply, and `capture()` when a picture helps. Preview frames advance the UI clock by 1/60 s. Code may start with imports. No widgets or coroutines need to survive the call.

`record_clip` writes a local MP4 up to 15 minutes long using Media and the FFmpeg executable. It returns a file path. For long takes use `action=start`, then `action=status` or `action=stop` to finish early and get the path. Check timing, frame count and audio with ffprobe, then inspect a few relevant frames. Enable `audio=true` only when game audio is requested and Windows process loopback is available. The capture excludes the microphone and unrelated apps.

Entities are picked with selectors, e.g. `@e[type=hollowengine:npc_entity,sort=nearest,limit=1]`.
