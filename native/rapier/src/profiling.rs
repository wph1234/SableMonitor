//! Opt-in per-rigid-body profiling for the physics step.
//!
//! This module is added on top of `rapier3d` (fork at
//! `https://github.com/ryanhcode/rapier`, rev pinned by Sable). It answers one question:
//! *which body is burning the physics budget?*
//!
//! # Attribution model
//!
//! Rapier has no notion of a "sub-level", so the host (Sable's `sable_rapier` crate) tags each
//! rigid body it cares about by writing a dense `slot` index into [`RigidBody::user_data`].
//! A body with `user_data == 0` is "untagged" and everything about it is charged to slot `0`
//! (i.e. "the rest of the world").
//!
//! Two sample points are instrumented:
//!
//! * **narrow phase** — one guarded region per collider pair in
//!   `NarrowPhase::compute_contacts`. When the two colliders belong to different slots the cost is
//!   split 50/50 between them (including the untagged slot `0`); when both belong to the same slot
//!   the whole cost goes to it. The pair is counted for every slot involved, so a sub-level resting
//!   on the ground still reports that pair.
//! * **solver** — one guarded region in `IslandSolver::init_and_solve`, split evenly among
//!   all tagged bodies in that solve. Each solver reuses its own slot buffer.
//!
//! Timers are only taken when profiling is enabled, and accumulation is done with relaxed atomics
//! into fixed-size slot arrays, so the parallel (rayon) code paths never lock.
//!
//! # Cost when enabled
//!
//! One `Instant::now()` pair per collider pair and per island. For Sable's voxel colliders a pair
//! costs microseconds, so the relative overhead is well under a percent, but do not leave it on
//! forever.
//!
//! # `std` requirement
//!
//! This module uses `std::time::Instant` and `std::sync::OnceLock`; it is compiled from the
//! crate root behind `cfg(feature = "std")`. Sable builds rapier with default features, so it is
//! always available there.

use crate::alloc_prelude::*;
use crate::dynamics::{IslandManager, RigidBodyHandle, RigidBodySet};
use std::sync::OnceLock;
use std::sync::atomic::{AtomicBool, AtomicU32, AtomicU64, Ordering};
use std::time::Instant;

/// Maximum number of distinct bodies that can be tracked simultaneously.
///
/// Slot `0` is reserved for "untagged" work, so hosts should start allocating at `1`... but
/// `0` is also a perfectly fine slot for a real body, it just shares the bucket with the world.
pub const MAX_SLOTS: usize = 1 << 16;

static ENABLED: AtomicBool = AtomicBool::new(false);
static TOTAL_PAIRS: AtomicU32 = AtomicU32::new(0);
static STORE: OnceLock<Store> = OnceLock::new();

struct Store {
    narrow_ns: Box<[AtomicU64]>,
    solver_ns: Box<[AtomicU64]>,
    pairs: Box<[AtomicU32]>,
    island_max: Box<[AtomicU32]>,
}

impl Store {
    fn new() -> Self {
        let u64s = || -> Box<[AtomicU64]> {
            (0..MAX_SLOTS)
                .map(|_| AtomicU64::new(0))
                .collect::<Vec<_>>()
                .into_boxed_slice()
        };
        let u32s = || -> Box<[AtomicU32]> {
            (0..MAX_SLOTS)
                .map(|_| AtomicU32::new(0))
                .collect::<Vec<_>>()
                .into_boxed_slice()
        };

        Store {
            narrow_ns: u64s(),
            solver_ns: u64s(),
            pairs: u32s(),
            island_max: u32s(),
        }
    }
}

#[inline(always)]
fn store() -> &'static Store {
    STORE.get_or_init(Store::new)
}

/// Whether profiling samples are currently being recorded.
#[inline(always)]
pub fn is_enabled() -> bool {
    ENABLED.load(Ordering::Relaxed)
}

/// Turns profiling on or off.
///
/// Enabling pre-allocates the slot tables on the calling thread so that the first physics step
/// does not pay for a ~1.5 MiB allocation.
pub fn set_enabled(enabled: bool) {
    if enabled {
        let _ = store();
        ENABLED.store(true, Ordering::Relaxed);
    } else {
        ENABLED.store(false, Ordering::Relaxed);
    }
}

/// One slot's accumulated numbers, as produced by [`take`].
#[derive(Copy, Clone, Debug, Default)]
pub struct SlotSample {
    /// The slot index the host wrote into `RigidBody::user_data`.
    pub slot: u32,
    /// Approximate narrow-phase nanoseconds attributed to this slot.
    pub narrow_ns: u64,
    /// Approximate solver nanoseconds attributed to this slot.
    pub solver_ns: u64,
    /// Number of collider pairs this slot participated in.
    pub pairs: u32,
    /// Largest island (in bodies) this slot was seen in.
    pub island_max: u32,
}

/// Reads **and clears** the accumulated samples.
///
/// Call this once per game tick; it is the wrong thing to call from inside the physics step.
pub fn take() -> Vec<SlotSample> {
    take_filtered(|_| true)
}

/// Drains one slot after its physics workers have finished. The owner must drain it
/// before returning the slot to the pool, even if sampling has since been disabled.
pub fn take_slot(slot: u32) -> Option<SlotSample> {
    let s = STORE.get()?;
    let i = slot as usize;
    if i >= MAX_SLOTS
        || (s.narrow_ns[i].load(Ordering::Relaxed) == 0
            && s.solver_ns[i].load(Ordering::Relaxed) == 0
            && s.pairs[i].load(Ordering::Relaxed) == 0
            && s.island_max[i].load(Ordering::Relaxed) == 0)
    {
        return None;
    }

    Some(SlotSample {
        slot,
        narrow_ns: s.narrow_ns[i].swap(0, Ordering::Relaxed),
        solver_ns: s.solver_ns[i].swap(0, Ordering::Relaxed),
        pairs: s.pairs[i].swap(0, Ordering::Relaxed),
        island_max: s.island_max[i].swap(0, Ordering::Relaxed),
    })
}

/// Reads and clears only the slots accepted by `owner`, leaving every other slot untouched.
///
/// This is what lets several `PhysicsScene`s share one sample table: each scene consumes its own
/// slots when its tick ends, and the other dimensions keep accumulating theirs.
pub fn take_filtered<F>(owner: F) -> Vec<SlotSample>
where
    F: Fn(u32) -> bool,
{
    (0..MAX_SLOTS as u32)
        .filter(|&slot| owner(slot))
        .filter_map(take_slot)
        .collect()
}

/// Reads **and clears** the number of collider pairs evaluated since the last call.
///
/// The per-slot pairs counters double count (one pair credits both endpoints), so this is the
/// only place the real pair count is available.
pub fn take_total_pairs() -> u32 {
    TOTAL_PAIRS.swap(0, Ordering::Relaxed)
}

/// Clears every slot without returning anything.
pub fn reset() {
    let s = store();
    for i in 0..MAX_SLOTS {
        s.narrow_ns[i].store(0, Ordering::Relaxed);
        s.solver_ns[i].store(0, Ordering::Relaxed);
        s.pairs[i].store(0, Ordering::Relaxed);
        s.island_max[i].store(0, Ordering::Relaxed);
    }
}

#[inline(always)]
fn slot_of(bodies: &RigidBodySet, handle: Option<RigidBodyHandle>) -> u32 {
    let raw = handle
        .and_then(|h| bodies.get(h))
        .map(|rb| rb.user_data as u64)
        .unwrap_or(0);

    raw.min((MAX_SLOTS - 1) as u64) as u32
}

/// RAII timer for one collider pair in the narrow phase.
///
/// Drop records the elapsed time, so early `return` / `break` inside the pair loop is safe.
pub struct PairGuard {
    start: Option<Instant>,
    a: u32,
    b: u32,
}

impl Drop for PairGuard {
    fn drop(&mut self) {
        let Some(start) = self.start else {
            return;
        };

        let ns = start.elapsed().as_nanos() as u64;
        let s = store();
        let (sa, sb) = (self.a as usize, self.b as usize);

        TOTAL_PAIRS.fetch_add(1, Ordering::Relaxed);
        s.pairs[sa].fetch_add(1, Ordering::Relaxed);

        if sa == sb {
            s.narrow_ns[sa].fetch_add(ns, Ordering::Relaxed);
        } else {
            s.pairs[sb].fetch_add(1, Ordering::Relaxed);
            s.narrow_ns[sa].fetch_add(ns / 2, Ordering::Relaxed);
            s.narrow_ns[sb].fetch_add(ns - ns / 2, Ordering::Relaxed);
        }
    }
}

/// Starts timing one collider pair.
///
/// Pass the handles that are already computed in `NarrowPhase::compute_contacts`
/// (`rb_handle1` / `rb_handle2`); they are `Option`, world-attached colliders are `None`.
#[inline]
pub fn pair_guard(
    bodies: &RigidBodySet,
    a: Option<RigidBodyHandle>,
    b: Option<RigidBodyHandle>,
) -> PairGuard {
    if !is_enabled() {
        return PairGuard {
            start: None,
            a: 0,
            b: 0,
        };
    }

    PairGuard {
        start: Some(Instant::now()),
        a: slot_of(bodies, a),
        b: slot_of(bodies, b),
    }
}

/// Borrows the solver's scratch buffer so the solve can still mutate the bodies.
pub(crate) struct IslandGuard<'a> {
    start: Instant,
    tags: &'a [u32],
    island_len: u32,
}

impl Drop for IslandGuard<'_> {
    fn drop(&mut self) {
        let ns = self.start.elapsed().as_nanos() as u64;
        record_island(store(), self.tags, self.island_len, ns);
    }
}

fn record_island(s: &Store, tags: &[u32], island_len: u32, ns: u64) {
    let count = tags.len() as u64;
    let share = ns / count;
    let remainder = (ns % count) as usize;
    for (i, &slot) in tags.iter().enumerate() {
        // Assign leftover whole nanoseconds too, so the shares sum to the measured time.
        let credit = share + u64::from(i < remainder);
        s.solver_ns[slot as usize].fetch_add(credit, Ordering::Relaxed);
        s.island_max[slot as usize].fetch_max(island_len, Ordering::Relaxed);
    }
}

/// Sable assigns one unique nonzero slot per sub-level body. Each member occurs once.
#[inline]
pub(crate) fn island_guard<'a>(
    islands: &IslandManager,
    island_id: usize,
    bodies: &RigidBodySet,
    tags: &'a mut Vec<u32>,
) -> Option<IslandGuard<'a>> {
    if !is_enabled() {
        return None;
    }

    let members = islands.island(island_id).bodies();
    tags.clear();
    for handle in members {
        let slot = slot_of(bodies, Some(*handle));
        if slot != 0 {
            tags.push(slot);
        }
    }

    if tags.is_empty() {
        return None;
    }
    Some(IslandGuard {
        start: Instant::now(),
        tags,
        island_len: members.len() as u32,
    })
}

#[cfg(test)]
mod test {
    use super::*;
    use crate::dynamics::{
        CCDSolver, ImpulseJointSet, IntegrationParameters, IslandManager, MultibodyJointSet,
        RigidBodyBuilder,
    };
    use crate::geometry::{ColliderBuilder, ColliderSet, DefaultBroadPhase, NarrowPhase};
    use crate::math::Vector;
    use crate::pipeline::PhysicsPipeline;

    #[test]
    fn large_island_credits_every_tag_and_preserves_elapsed_time() {
        let s = Store::new();
        let tags: Vec<u32> = (1..=32).collect();
        record_island(&s, &tags, 33, 1003);
        let mut total = 0;
        for slot in 1..=32 {
            let credit = s.solver_ns[slot].load(Ordering::Relaxed);
            assert!((31..=32).contains(&credit));
            assert_eq!(s.island_max[slot].load(Ordering::Relaxed), 33);
            total += credit;
        }
        assert_eq!(total, 1003);
        assert_eq!(s.solver_ns[0].load(Ordering::Relaxed), 0);
    }

    /// Two overlapping, tagged dynamic bodies must show up with narrow-phase time, solver time and
    /// contact pairs, and must be reported as sharing an island.
    #[test]
    fn attributes_time_to_body_slots() {
        reset();
        set_enabled(true);

        let mut bodies = RigidBodySet::new();
        let mut colliders = ColliderSet::new();
        let mut islands = IslandManager::new();
        let mut broad_phase = DefaultBroadPhase::new();
        let mut narrow_phase = NarrowPhase::new();
        let mut impulse_joints = ImpulseJointSet::new();
        let mut multibody_joints = MultibodyJointSet::new();
        let mut ccd = CCDSolver::new();
        let mut pipeline = PhysicsPipeline::new();

        // Slots are written through `user_data`, exactly like the host does for a sub-level.
        for (slot, x) in [(1u64, -0.2f32), (2u64, 0.2f32)] {
            let mut rb = RigidBodyBuilder::dynamic()
                .translation(Vector::new(x, 0.0, 0.0))
                .build();
            rb.user_data = slot as u128;

            let handle = bodies.insert(rb);
            colliders.insert_with_parent(ColliderBuilder::ball(0.5).build(), handle, &mut bodies);
        }

        let params = IntegrationParameters::default();

        for _ in 0..10 {
            pipeline.step(
                Vector::new(0.0, -9.81, 0.0),
                &params,
                &mut islands,
                &mut broad_phase,
                &mut narrow_phase,
                &mut bodies,
                &mut colliders,
                &mut impulse_joints,
                &mut multibody_joints,
                &mut ccd,
                &(),
                &(),
            );
        }

        let samples = take();
        set_enabled(false);
        reset();

        let one = samples
            .iter()
            .find(|s| s.slot == 1)
            .expect("slot 1 sampled");
        let two = samples
            .iter()
            .find(|s| s.slot == 2)
            .expect("slot 2 sampled");

        assert!(one.pairs > 0, "slot 1 should have contact pairs");
        assert!(two.pairs > 0, "slot 2 should have contact pairs");
        assert!(one.narrow_ns > 0, "narrow-phase time attributed to slot 1");
        assert!(two.narrow_ns > 0, "narrow-phase time attributed to slot 2");
        assert!(
            one.solver_ns + two.solver_ns > 0,
            "solver time attributed to the island"
        );
        assert!(one.island_max >= 2, "island should contain both bodies");
    }
}
