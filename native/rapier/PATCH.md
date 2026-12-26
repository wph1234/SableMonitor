# Rapier profiling patch

The [patch](../patches/rapier-profiling.patch) targets [ryanhcode/rapier](https://github.com/ryanhcode/rapier)
at `38e92f117590862481a53df6fc69a5d893e29186`. Follow the [build guide](../BUILD.md) to apply it
alongside the [Sable patch](../sable_rapier/PATCH.md). [`src/profiling.rs`](src/profiling.rs)
is a copy of the module the patch adds and exports from `src/lib.rs`.

## Slots and sampling

Sable writes a unique nonzero slot into each tracked body's `RigidBody::user_data`. Rapier stores
four counters per slot in process-wide arrays of relaxed atomics. Of the 65,536 slots, slot 0
represents untagged work and the remaining 65,535 are available to the host.

`profiling::set_enabled(true)` allocates the arrays on first use (about 1.5 MiB). When sampling
is off, both guards check a flag and skip the clock and slot lookups. Existing counters remain
available for a final read. Sable also enables Rapier's `profiler` feature for stage timings,
which run independently of this switch.

## Narrow phase

In `src/geometry/narrow_phase.rs`, `NarrowPhase::compute_contacts` creates a `PairGuard` for
each collider pair it visits. Dropping the guard records elapsed time even on early exits.
`pairs` counts visits, so a pair can appear several times in one tick. Sensor intersections in
`compute_intersections` are outside this measurement.

| Endpoint slots | How a visit lasting `t` nanoseconds contributes |
|---|---|
| Same slot | Add `t` to `narrow_ns` and increment `pairs` once. |
| Different slots | Give the first slot `floor(t / 2)` and the second the remaining time. Increment `pairs` for each slot. |

The same rules apply to slot 0. For a pair against terrain, the sub-level receives roughly half
the time and one pair. The global `TOTAL_PAIRS` counter increments once per visit, even when two
slots receive credit.

## Solver

Both serial and parallel solves call `IslandSolver::init_and_solve` in
`src/dynamics/solver/island_solver.rs`. Each solver owns a growable `profile_slots: Vec<u32>`.
When sampling is enabled, `island_guard` clears this buffer, retaining its capacity, and collects
every tagged member's slot before starting the timer. The guard borrows only the slot slice,
leaving the solver free to mutate the bodies. Islands with no tagged members skip the timer.

On drop, the guard splits `t` nanoseconds among all `n` tagged members. Each receives
`floor(t / n)` in `solver_ns`, and the first `t % n` members each receive one extra nanosecond.
The shares sum to the full measured time. Slot 0 receives no solver share. Each tagged slot's
`island_max` records the largest island it joined during the sample window, including untagged
members in the size.

The equal split estimates each body's share of the solve. Rapier can group independent bodies
in one island, so `island_max` alone cannot tell you how many bodies touched a sub-level.

## Reading counters

Wait for the physics workers using a slot to finish before draining it. While sampling is active,
Sable calls `take_slot` once per owned slot at each tick boundary. Each scene drains once more
after sampling stops. Releasing a slot always drains it before reuse.

| Function | Effect |
|---|---|
| `take_slot(slot)` | Reads and clears one slot in constant time. Returns `None` for an empty or invalid slot or an uninitialized store. |
| `take_filtered(owner)` | Scans the full slot range and drains only slots accepted by the predicate. |
| `take()` | Scans and drains all slots, returning nonempty samples. |
| `reset()` | Clears all four per-slot counters across the table. |
| `take_total_pairs()` | Reads and clears the separate global visit count. |

## Tests

Run the two profiling tests from the root of the patched Rapier checkout. This workspace
resolves its own dependencies and may need network access even after vendoring Sable's crates.

```bash
cargo +nightly-2026-01-29 test --release --lib -p rapier3d \
  --features simd-nightly,parallel,profiler profiling::test::
```

- `attributes_time_to_body_slots` steps two overlapping balls and checks both slots' pair counts
  and narrow-phase timings, the combined solver time and the island size.
- `large_island_credits_every_tag_and_preserves_elapsed_time` splits 1,003 ns among 32 tagged
  members of a 33-body island. It checks every share, the exact sum, the full island size and
  the exclusion of slot 0.
