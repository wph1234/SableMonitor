# Sable Monitor

[![build](https://github.com/wph1234/SableMonitor/actions/workflows/build.yml/badge.svg)](https://github.com/wph1234/SableMonitor/actions/workflows/build.yml)

Find which [Sable](https://github.com/ryanhcode/sable) sub-levels cost the most physics time.
Sable Monitor measures contact generation and constraint solving inside Rapier, then ranks
sub-levels in chat. You can inspect a result, teleport to it or manage it by UUID.

[中文摘要](#中文摘要) · [Native profiling](native/README.md) · [Build guide](native/BUILD.md)

## Installation

The current source version is `0.6.0-alpha-sable2.0.6`. It targets Minecraft 1.21.1,
NeoForge 21.1.264 and Java 21. Install **Sable 2.0.6** separately alongside the Sable Monitor
JAR. The mod requires that exact Sable version. Simulated is optional and enables `toggleLock`.

The [build workflow](.github/workflows/build.yml) bundles a patched **Windows x86_64** DLL in
the JAR. The platform that matters for profiling is the machine running physics, either the
dedicated server or the single-player host. The JAR loads the DLL automatically.

If the JAR lacks a matching library or loading fails, Sable falls back to its own library.
Physics profiling is then unavailable. You can still use the [UUID actions](#sub-level-actions).

## Find expensive sub-levels

All commands require permission level 2. Sampling applies to all dimensions. The listings and
actions use the dimension where the command runs.

1. Run `/sablemonitor profile start` and let physics run for a few ticks.
2. Run `/sablemonitor dump` to see the latest completed tick and up to ten sampled sub-levels,
   ranked by `collision + physics`. Repeat the command to check whether a spike persists.
3. Use `/sablemonitor sublevels <selector>` to narrow the list to a UUID or a Sable selector
   such as `@v` (the sub-level you are looking at) or `@e` (all). This also shows up to ten results.
4. Run `/sablemonitor profile stop` when finished. Both listings require sampling to be on.

This example shows one named sub-level with illustrative timings.

```text
Physics step(s) 0.164 ms/tick (2 substep(s), 0.082 ms/substep)
[broad 0.003 ms | collision 0.009 ms | islands 0.001 ms | physics 0.147 ms | ccd 0.000 ms]
collision*  physics*    total*   pairs  island
Cargo lift
[TP] [TH] [RM] [TL] [DEL]
0.004ms     0.060ms   0.064ms    9       2
```

### Reading the timings

`Physics step(s)` is the elapsed time spent in Rapier across all substeps of that tick.
The next line shows broad-phase detection, narrow-phase contacts, island construction,
constraint solving and continuous collision detection (CCD).

| Column | How to interpret it |
|---|---|
| `collision*` | Share of time spent processing collider pairs. A pair against another sub-level or terrain gives this sub-level half the time. |
| `physics*` | Share of solver time, divided equally among all tracked bodies in each island. |
| `total*` | Sum of the two shares, used for ranking. |
| `pairs` | Pair evaluations across all substeps. The same pair can count more than once. |
| `island` | Largest solver group this body belonged to during the tick, including untracked bodies. Rapier can group unrelated bodies together. |

The starred columns estimate relative cost. Work on different threads can overlap, so adding
the rows can give a different number from the elapsed time at the top. A sub-level without
samples for this tick may be absent from the list.

## Sub-level actions

Hover over the name or UUID to see position, size, speed and UUID. Click it to copy the UUID.
Use the buttons in chat or type `/sablemonitor actions <uuid> <action>`. These actions work
even when sampling is off. Run teleport commands as a player so they have a position to use.

| Button | Action | Effect |
|---|---|---|
| `[TP]` | `teleportTo` | Teleport yourself to the selected sub-level. |
| `[TH]` | `teleportHere` | Move the sub-level and its connected group to you, keeping their relative positions. |
| `[RM]` | `resetMomentum` | Stop linear and angular motion for the sub-level and its connected group. |
| `[TL]` | `toggleLock` | Toggle the selected sub-level's lock. The button is visible even when Simulated is absent, but the command requires Simulated. |
| `[DEL]` | `delete` | Fill the chat input with the command to delete the sub-level and its connected group. |

**Deletion is permanent and creates no backup.** Review the command before pressing Enter.
The other buttons run immediately. Group actions follow the connections Sable can resolve
when the command runs. The `island` column cannot tell you which sub-levels an action will affect.

## Server logging

Add `-Dsablemonitor.profile=true` to the server JVM arguments to start sampling automatically.
To log the Overworld snapshot every 20 ticks, supply both flags together.

```text
-Dsablemonitor.profile=true -Dsablemonitor.profile.log=true
```

Each log entry describes one tick and identifies sub-levels by runtime ID. The logging schedule
is set at startup and continues if you stop sampling with the command.

## Building from source

With JDK 21, run `bash ./gradlew build` on Unix or `.\gradlew.bat build` on Windows. A fresh checkout
produces a Java-only JAR. Gradle packages native libraries already present in the resources
directory.

For a profiling build, follow the [native build and test guide](native/BUILD.md) before running
Gradle. The [native overview](native/README.md) explains how Rapier attributes time and how
Sable publishes a snapshot for each dimension.

## License and attribution

- Sable Monitor's own code uses the MIT license. See [LICENSE](LICENSE).
- The bundled DLL and standalone release attachment contain modified third-party code.
  - `sable_rapier` originates from **Sable**, © RyanHCode and Sable contributors, under
    [PolyForm Shield 1.0.0](https://polyformproject.org/licenses/shield/1.0.0).
    Every copy of the DLL must carry that license text or URL and this attribution.
  - Rapier, Parry, nalgebra and simba use Apache-2.0, © Dimforge and contributors.
    The [Rapier patch notes](native/rapier/PATCH.md) describe the source changes.
  - See [Third-Party Notices](THIRD-PARTY-NOTICES.md) for the linked crates and
    [licenses](licenses/) for the license texts.

Sable Monitor requires Sable and provides instrumentation for it. It does not reimplement
Sable's functionality or serve as a substitute under PolyForm Shield's noncompete term.
It is independent of the Sable author and has no official endorsement.

## 中文摘要

- Minecraft 1.21.1、NeoForge、Java 21。请单独安装 **Sable 2.0.6**。自动构建的 JAR 内含
  Windows x86_64 原生库，运行物理模拟的服务器或单人游戏主机需要匹配的原生库才能采样。
- 命令需要 2 级权限。执行 `/sablemonitor profile start`，等待几个游戏刻，再用
  `/sablemonitor dump` 查看当前维度最近一个完整游戏刻的开销排名，最多显示 10 个子世界。
  用 `/sablemonitor sublevels @v` 查看准星指向的子世界，结束时执行 `/sablemonitor profile stop`。
- `collision` 和 `physics` 分别是分摊的碰撞检测和约束求解耗时。多个线程可能同时工作，
  因此各行相加可能超过实际耗时。`island` 表示本刻最大的求解组规模，无法据此判断连接关系。
- 点击名称或 UUID 可复制 UUID。`[TH]`、`[RM]` 和 `[DEL]` 会影响 Sable 当时识别出的整个连接组。
  `[DEL]` 会先填入命令，**回车后永久删除，不会创建备份**。其他按钮立即执行。`[TL]` 需要 Simulated。
- 本项目自身代码采用 MIT 许可。原生库包含修改过的 Sable 和 Rapier 代码，
  需遵守 PolyForm Shield 1.0.0 的非竞争条款及相关许可要求。分发时请随附
  [许可文本](licenses/)和[第三方声明](THIRD-PARTY-NOTICES.md)。
