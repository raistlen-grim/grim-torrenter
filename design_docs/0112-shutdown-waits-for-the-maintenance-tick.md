# 0112 - Shutdown waits for the maintenance tick

Status: Accepted (2026-12-29). Revises the shutdown behaviour of the maintenance scheduler in
[[0054-seeding-limits]] and [[0056-watch-folder]]. Follows the DHT save fix in
[[0028-magnet-links-and-dht]] (2026-12-29 addendum).

## Problem

`TorrentEngine.shutdown()` began with `maintenanceScheduler.shutdownNow()` and carried on at
once. `shutdownNow()` interrupts the scheduler's thread and returns; it does not wait. A tick
that was already running therefore ran alongside the rest of `shutdown()`, and could finish
after it. The ticks that run on that thread write to disk and change engine state:

- the seeding-limit check pauses a torrent and writes its state marker;
- the lifetime-stats flush and transfer sampling write their files;
- the watch-folder scan moves files and adds sessions.

So a tick could write into the config directory after the engine had reported itself stopped,
or add a session after `shutdown()` had already copied the session list, leaving that session
running and never closed. The interrupt made it worse in the common case: a tick caught in a
file write failed with `ClosedByInterruptException` and logged an ERROR for work it would
have finished in milliseconds.

This was found by reading, after the DHT save race, not from an observed failure.

## Decision

`shutdown()` first calls `stopMaintenance()`:

1. `maintenanceScheduler.shutdown()`: no new tick starts, the running one carries on.
2. `awaitTermination` for `SHUTDOWN_MAINTENANCE_GRACE` (2 seconds).
3. Only if that times out: log a warning and `shutdownNow()` to interrupt the stuck tick.

Everything else in `shutdown()` (closing sessions, the final writes, the STOPPED announces,
closing the DHT node) runs after that, so in the normal case nothing else is touching engine
state by then.

## Alternatives considered

- **Keep `shutdownNow()` and add `awaitTermination`.** Closes the race, but still interrupts a
  healthy tick mid-write on every unlucky shutdown.
- **Wait without a bound.** A stuck tick would hold the process until the container runtime
  kills it, and the sessions' final flush and STOPPED announces would never run.
- **A lock per writer, as for the DHT save.** That fix suited one writer on a thread the
  engine does not own. Here the engine owns the single thread, so waiting for it covers every
  task at once, including ones added later.

## Stability

- **Bounded.** Shutdown waits at most 2s here, 3s for STOPPED announces (0081) and 2s for the
  DHT receive loop, inside a container runtime's default 10s stop grace period.
- **Every exit path.** If the thread calling `shutdown()` is itself interrupted while waiting,
  the scheduler is interrupted, the flag is restored and the rest of `shutdown()` still runs.
- **After a timeout** the stuck tick has been interrupted but may not have ended, so the old
  race is possible again in that case only. It is logged.
- **Not covered.** Work a tick hands to its own thread is outside this wait: the blocklist
  reload thread, and the DHT refresh thread (whose save is handled in 0028).
- No new threads, locks or growth. Nothing on the hot path (0007).

## Thin frontend

No implication: nothing in the REST or WebSocket surface changes.

## Testing

`TorrentEngineTest.shutdownLeavesNoMaintenanceThreadRunning` checks that the scheduler has
terminated when `shutdown()` returns. It checks the outcome and does not stage a slow tick, so
the 2s timeout path has no automated coverage.
