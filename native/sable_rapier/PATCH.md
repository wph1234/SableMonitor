# Sable Rapier profiling patch

The [patch](../patches/sable-rapier-profiling.patch) targets Sable `mc1.21.1-2.0.6-neoforge`.
It connects [Rapier's per-body counters](../rapier/PATCH.md) to Sable's sub-levels and publishes
one snapshot per scene for Java. See the [build guide](../BUILD.md) for checkout, patching and
dependency setup.

All paths below are relative to `sable_rapier/src/main/rust/` in the Sable checkout.

| File | Change |
|---|---|
| `rapier/Cargo.toml` | Uses the sibling Rapier checkout at `../../../../../../rapier/crates/rapier3d` and enables `simd-nightly`, `parallel` and `profiler`. |
| `Cargo.lock` and `.cargo/config.toml` | Record the local Rapier dependency and `web-time`, and direct Cargo to `vendor/` for registry crates. |
| `rapier/src/lib.rs` | Manages the shared slot pool, tags bodies, records substeps and exposes two JNI methods. |
| `rapier/src/scene.rs` | Tracks slot owners and keeps the current and last completed tick for each scene. |

## Slot lifetime

`createSubLevel` calls `SableSceneData::alloc_profile_slot` and writes the slot index to
`RigidBody::user_data`. The scene's `profile_slot_of` map holds one `ProfileSlot` owner per
tracked runtime ID. Repeated requests for the same ID in that scene return the same index.

All scenes share one pool because Rapier's counters are process-wide. `alloc_slot` reuses a
free index first, then allocates up to 65,535 nonzero slots. If the pool is full, the new body
uses slot 0 and has no individual report. Only dynamic sub-levels receive tags. Kinematic
contraptions, boxes and ropes also use slot 0. A **runtime ID of 0** is valid and can own a
nonzero slot.

`removeSubLevel` waits for the simulation write lock, removes the body and drops its slot owner.
Scene teardown also drops any remaining owners. `ProfileSlot::drop` calls `take_slot` to discard
unpublished counters before returning the index to the pool, even when sampling is off.
This prevents a new owner in any scene from inheriting the previous body's work.

## Tick snapshots

Each `PhysicsScene` keeps a `Mutex<ProfileState>`. A call to `Rapier3D.tick` publishes the
preceding tick before the next set of substeps runs.

1. Rapier resets its stage counters on every `PhysicsPipeline::step`. After each substep,
   `Rapier3D.step` adds the timings to `GlobalAccum` and increments `current_substeps`.
   `note_sampling` remembers whether sampling was on at either end of the substep.
2. At the tick boundary, `should_drain_samples` checks the current switch and the scene's
   remembered state. The scene drains while enabled and once after stopping, even if sampling
   stopped before the first `tick`. Further disabled ticks skip the slot walk. Stage timings
   continue to accumulate and publish.
3. When a drain is due, `take_profile_samples` walks only this scene's `profile_slot_of` map
   under the scene data read lock. It calls `take_slot` for each owner and captures each
   nonempty sample together with its runtime ID.
4. If any substeps ran, `finish_tick` publishes the totals, substep count and captured records
   as `ProfileState::last`, then resets the in-progress totals. A tick with no substeps keeps
   the previous snapshot, as happens when physics is paused.

`ProfileTick::samples` stores `(i32, SlotSample)` pairs. JNI reads the captured IDs directly.
Removing a body or reusing its slot after publication leaves the snapshot unchanged.

## JNI contract

The native symbols must match the package and method names in
[`NativePhysicsProfile.java`](../../src/main/java/dev/wphuujmhu/sablemonitor/natives/NativePhysicsProfile.java).

- `setEnabled0(boolean enabled)` switches per-sub-level sampling for all scenes.
- `takeProfile0(long sceneHandle)` reads the scene's last published snapshot without consuming
  it. Repeated reads return the same values until the next publication.

The returned `double[]` contains nine header values followed by five values per record.

| Index | Value |
|---|---|
| 0 | `step_ms`, the total elapsed time of the physics steps |
| 1–6 | `broad_ms`, `narrow_ms`, `island_ms`, `solver_ms`, `ccd_ms`, `update_ms` |
| 7 | `substeps`, the number of `step` calls |
| 8 | `recordCount` |
| `9 + 5 * i` through `13 + 5 * i` | Runtime ID, `narrow_ns`, `solver_ns`, `pairs`, `island_max` for record `i`, starting at 0 |

Java converts the per-body nanoseconds to milliseconds. These estimates can include concurrent
work on several threads. Use them to rank sub-levels and the header timings to measure elapsed
time for the scene.

## Tests

The Rust test `drains_once_after_stopping_per_scene` checks that each scene tracks its own
final drain across stop and restart. After setting up `vendor/`, run it from the Rust workspace.

```bash
cargo test --release --locked --offline --lib -p sable_rapier drains_once_after_stopping_per_scene
```

The [standalone JNI tests](../tests/NativePhysicsProfile.java) check snapshot stability after
slot reuse, pending counters across scenes and removal while disabled. They also check a
32-body island over two substeps and stopping before the first tick followed by a restart.
