# Native physics profiling

Sable steps many sub-levels together in a single Rapier scene. Rapier's stage timers tell us how
long the scene took. Two additional timers let Sable Monitor estimate each sub-level's share of
contact processing and constraint solving.

See the [build and test guide](BUILD.md) to produce a JAR with profiling support, or the
[command guide](../README.md#find-expensive-sub-levels) to interpret a dump in game.

## Sources

Use both patches from the same Sable Monitor checkout. The [build workflow](../.github/workflows/build.yml)
applies them to these upstream revisions.

| Component | Upstream revision | Local changes |
|---|---|---|
| [Rapier](https://github.com/ryanhcode/rapier) | `38e92f117590862481a53df6fc69a5d893e29186` | [Patch](patches/rapier-profiling.patch) · [Timers and counters](rapier/PATCH.md) |
| [Sable](https://github.com/ryanhcode/sable) | `mc1.21.1-2.0.6-neoforge` | [Patch](patches/sable-rapier-profiling.patch) · [Scene state and JNI](sable_rapier/PATCH.md) |

Sable's Rust workspace pins `nightly-2026-01-29` and builds the patched `rapier3d` with
`simd-nightly`, `parallel` and `profiler`. The last feature pulls in `web-time` and enables
Rapier's stage timers. The runtime sampling switch controls the two per-body timers separately
from those stage timers.

[`rapier/src/profiling.rs`](rapier/src/profiling.rs) is a reference copy of the module added by
the Rapier patch. When changing this module, keep the patch and the copy in sync. CI builds
from the patches.

## How time is shared

Sable assigns each tracked sub-level a slot in a process-wide table and writes that slot to
`RigidBody::user_data`. All dimensions share 65,535 nonzero slots. Slot 0 covers terrain,
other untagged bodies and any new sub-levels created while the pool is full. It has no row in
the report.

| Timer | What it measures | Attribution |
|---|---|---|
| `PairGuard` in `NarrowPhase::compute_contacts` | One visit to a collider pair, including early exits | Split time between different slots, including slot 0. Credit a shared slot once. Count one visit for each participating slot. |
| `IslandGuard` in `IslandSolver::init_and_solve` | One island solve with tracked bodies | Split time equally among all tagged members. Each solver reuses a growable buffer for their slots. Record the full island size for each member. |

For example, if a sub-level's contact with terrain takes 8 µs, it receives 4 µs of `collision`
and one pair. If an island containing two tracked bodies and one untagged body takes 60 µs to
solve, each tracked body receives 30 µs of `physics` and records an island size of at least 3.
The equal split estimates the cost per body. Rapier can group unrelated bodies into one island.

These timers measure elapsed time on workers that may run concurrently. Rank sub-levels by
`collision + physics`. Use the scene's `step_ms` to assess the overall physics cost. The stage
timings shown in chat cover selected parts of the step and can differ in sum from `step_ms`.

## From a physics step to a chat row

1. Each `Rapier3D.step` adds Rapier's stage timings to the scene's current tick and increments
   its substep count. While sampling is enabled, the workers also accumulate per-slot counters.
2. The next `Rapier3D.tick` collects the preceding tick's samples with `take_slot` for each
   slot the scene owns. Each sample is stored with the body's **runtime ID**. A tick with no
   substeps leaves the previous snapshot available.
3. [`NativePhysicsProfile.take`](../src/main/java/dev/wphuujmhu/sablemonitor/natives/NativePhysicsProfile.java)
   reads the snapshot through `takeProfile0` without clearing it, converts nanoseconds to
   milliseconds and sorts the entries. [`dump`](../src/main/java/dev/wphuujmhu/sablemonitor/command/SableMonitorCommand.java)
   resolves the captured IDs against currently loaded sub-levels in the command's dimension
   and skips missing entries.

Slot reuse cannot change the runtime ID in a published snapshot. Removing a body or disposing
of its scene clears any **unpublished** counters before another body can acquire the slot,
even while sampling is off.

When sampling stops, each scene collects pending samples once, including work done before its
first `tick`. Further ticks skip the per-slot scan until sampling resumes. Stage totals continue
to update, so a later tick with physics steps can publish a snapshot with no sub-level rows.

## Testing and packaging

The [standalone JNI tests](tests/NativePhysicsProfile.java) load the freshly built DLL without
Minecraft. They check slot reuse within and across scenes, a 32-body island over two substeps
and stopping before the first tick. The Windows x86_64 CI job runs these checks before uploading
the DLL. See [BUILD.md](BUILD.md) for local Rust tests and the JNI commands.

The Linux CI job packages the tested Windows DLL into the JAR at
`natives/sable_rapier/sable_rapier_x86_64_windows.dll`. On a `v*` tag, the workflow publishes
both the JAR and a separate DLL. [`PatchedNatives`](../src/main/java/dev/wphuujmhu/sablemonitor/natives/PatchedNatives.java)
looks for a matching resource inside the JAR and extracts it under `.sable/natives/`. Keep the
DLL paired with the Sable version and profiling patches used to build it.

## Attribution

The native library contains modified third-party code. Sable's `sable_rapier` is licensed under
[PolyForm Shield 1.0.0](../licenses/PolyForm-Shield-1.0.0.txt), © RyanHCode and Sable contributors.
Rapier, Parry, nalgebra and simba use [Apache-2.0](../licenses/Apache-2.0.txt), © Dimforge and
contributors. Every distribution of the DLL must carry the Sable license text or URL and
attribution.

Gradle includes [LICENSE](../LICENSE), [Third-Party Notices](../THIRD-PARTY-NOTICES.md) and the
[license texts](../licenses/) under `META-INF/` in the JAR. After updating native dependencies,
use [`tools/notices.py`](tools/notices.py) to refresh the generated crate table.
