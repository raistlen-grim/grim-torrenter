# 0117 - Rarest-first piece selection

Status: Accepted (2026-12-31), all four steps under "Build order" are written (see "As built" at the end); released as 0.15.0.
Carries out the "sequential now, rarest-first later" plan of [[0009-phased-scope]] through the
strategy seam [[0016-piece-and-storage]] left for it. The three questions at the end were
answered on acceptance.

## The problem

Every download asks for the lowest-numbered piece a peer has
(`SequentialPieceSelectionStrategy`). That was the Phase 1 choice, and it has three costs:

- **A piece only one peer holds is fetched last.** If that peer leaves first, the download
  can no longer finish. This is the usual road to the Library's "Can't finish yet. N pieces are
  not held by any connected peer."
- **Everyone downloading in order holds the same pieces.** Two such peers have nothing to give
  each other, so the swarm leans entirely on its seeds. We are a poor peer to others while
  downloading, and get less back from peers that reward uploads.
- **Peers all converge on the same piece.** [[0080-cross-peer-request-coordination]] stops two
  peers being asked for the same block, but every connection still starts its search at the
  same index.

It is listed in `TECH_DEBT.md` ("Protocol completeness") and in the README's known
limitations.

## Decisions

### 1. Count how many connected peers hold each piece

A new class in the `piece` package, `PieceAvailability<P>`, generic over the peer key in the
same way `InFlightBlocks<O>` is, so `piece` still does not depend on `peer` (0016).

- `have(peer, piece)` - the peer announced one piece.
- `replace(peer, pieces)` - the peer sent a bitfield; `pieces` is everything it now holds.
- `remove(peer)` - the connection closed.
- `countOf(piece)` - how many peers hold it.

It keeps, per peer, the set of pieces it has **already counted** for that peer. Every update
is applied as the difference from that set, and `remove` subtracts exactly that set. So the
counts are right whatever a peer sends: a repeated Have, a second bitfield, or a Have for a
piece number the torrent does not have (ignored) cannot count twice or leave a count behind.

`TorrentSession` calls it from the three places it already handles these events: the `Have`
and `Bitfield` cases of `handleMessage`, and where a connection leaves `connections`.

**It exists only while the torrent is incomplete.** A seeding torrent chooses no pieces, and on
a seedbox most torrents are seeding. The session creates it when a download starts and fills
it from the connections it already has (each `PeerConnection` keeps its own piece set), and
drops it when the last wanted piece verifies. Un-skipping a file on a finished torrent takes
the same path as a fresh start. That rebuild is also the recovery path should the counts
ever be suspected wrong.

### 2. Choose the rarest piece, within the rules that already exist

`RarestFirstPieceSelectionStrategy`, a second implementation of `PieceSelectionStrategy`.
Among the pieces the peer can serve (the predicate the session already passes: the peer has
it, and it has a block nobody else is fetching), in this order:

1. **File priority tier first**, as now: every HIGH piece before any MEDIUM, every MEDIUM
   before any LOW, never a skipped one ([[0075-file-priorities]]). Rarity never overrides what
   the user asked for.
2. **A piece already started before a new one.** Otherwise each connection opens its own
   piece, and many half-done pieces are worth nothing to other peers until they verify.
   "Started" means a block has been received or is in flight.
3. **The fewest peers holding it.**
4. **Ties broken at random.** Without this, every peer in a swarm that sees the same counts
   picks the same piece.

One exception: **until the first four pieces are complete, rule 3 is skipped** and a piece is
picked at random. A rare piece is by definition held by few (often slow) peers, and a client
with no complete piece has nothing to upload. This is what other clients do.

The strategy interface gains one argument so the session can say which pieces have a block in
flight, which only it knows (`InFlightBlocks`):

```java
OptionalInt selectNextPiece(PieceManager manager, IntPredicate peerCanServe, IntPredicate inFlight);
```

The sequential strategy ignores the new argument. The random source is passed to the
strategy's constructor so tests can fix it.

### 3. Rarest-first becomes the only behaviour; sequential stays in the code

`PieceManager`'s default strategy changes to rarest-first. `SequentialPieceSelectionStrategy`
is kept: tests use it for a predictable order, and it is what a "download in order" option
would use. No setting is added now (question 1 below).

### 4. A cheaper "is this peer interesting?"

`updateInterest` runs on every Have from every peer and calls the full selection only to learn
whether *any* piece is wanted. It gets its own `PieceManager.wantsAnyOf(peerHasPiece)`, which
stops at the first match. Today the sequential scan already walks every incomplete piece when
no file is HIGH; rarest-first must always walk them all, so the frequent caller should not pay
for it.

### 5. What does not change

- **Endgame** (0080): duplicate requests at the very end use the same selection, now in
  rarity order. No rule changes.
- **Block requests and the pipeline** (0080): rule 2 keeps a connection's pipeline on one piece
  until its blocks are all claimed, as the index order did by accident before.
- **Choking and uploads** ([[0025-seeding-and-upload-logic]]): untouched.
- **The REST API and the UI: nothing.** No field, no setting.

## Alternatives considered

- **Keep the counts inside `PieceManager`.** Rejected: it would have to remember what each
  peer had been counted for, which means holding peer identity in the one class 0016 kept
  free of peers. A separate class holds that and `PieceManager` stays as it is.
- **No stored counts; add up every peer's piece set on each selection.** Rejected: selection
  runs once per block requested, so the cost would be peers x pieces every time. (`eta()` does
  exactly this, but once per tick.)
- **Buckets of pieces by count**, so the rarest is found without a scan. Rejected for now: a
  good deal more code for a cost that decision 4 already keeps to the request path. Worth
  returning to only if profiling a very large torrent shows the scan.
- **Strict rarest with no random first pieces and no random ties.** Rejected: slower to become
  useful to the swarm, and synchronises peers on the same piece.
- **Rarity ahead of file priority.** Rejected: the user set the priority.

## Stability

- **Memory.** One `int` per piece plus one bit per piece per connected peer, per *incomplete*
  torrent, freed on completion. A 20,000-piece torrent with 50 peers is about 200 KB. Nothing
  for seeding torrents. Bounded by pieces x `maxConnectionsPerTorrent`; no growth over time,
  because `remove` runs on the same path that already releases a connection's in-flight claims.
- **Hostile peers.** A peer can lie about what it has, as it can today. Saying it has
  everything raises every count by one and changes no ordering. Repeated or contradictory
  messages cannot corrupt the counts (decision 1). A peer cannot cause more than its own one
  bit per piece to be stored.
- **Concurrency** ([[0007-concurrency-model]]). Updates take the class's own `ReentrantLock`;
  no `synchronized`. Counts are read without that lock (an atomic array): the strategy runs
  under `PieceManager`'s lock and must not wait on a second one for every piece. A read that
  is one update stale only makes one pick slightly less rare. Lock order is one-way,
  `PieceManager` then nothing; `PieceAvailability` never calls out while holding its lock.
- **CPU.** One pass over the incomplete pieces per block requested, the same order of work
  as today when no file is HIGH. Decision 4 removes that pass from the per-Have path, so the
  total should go down, not up. Not measured.
- **Cleanup on every exit path.** The counts are dropped on completion, stop, error and
  removal with the rest of the session's download state. A connection that dies mid-handshake
  never sent a bitfield, so `remove` for it is a no-op.

## Thin frontend

No implication ([[0071-thin-frontend-as-a-standing-consideration]]): nothing is added to the
API. A later use is noted under "Left for later".

## Build order

1. `PieceAvailability` with its tests: repeated Have, bitfield replacing a bitfield, out-of-range
   piece, remove, rebuild from several peers.
2. `RarestFirstPieceSelectionStrategy` with tests on a fixed random source (tier beats rarity,
   started beats rarest, rarest wins, ties spread, the first-four rule), the interface change,
   and `wantsAnyOf`.
3. Wiring in `TorrentSession`, and the default strategy. Existing session tests that assert a
   piece order from a single fake peer will need the sequential strategy or a fixed random
   source; with one peer every count is equal and the order is now random.
4. One session test with two fake peers where only one holds a given piece: that piece is
   requested before the ones both hold.

## What can and cannot be checked by hand

A single well-seeded download will look the same as before. What should be visible on a
running instance: the pieces strip on a torrent's page fills in scattered cells, no longer
left to right, and a poorly seeded torrent picks up its single-holder pieces early. There is
no before-and-after measurement to be had on one machine; the case for this is the protocol's
own design, not a benchmark.

## Left for later

- **`eta()` could read "pieces nobody has" from the counts** and drop its own per-tick walk of
  every peer's piece set ([[0102-server-side-transfer-rates-eta-and-history]]). Small; kept
  out so this change touches one thing.
- **Availability as a figure** on a torrent's page (how many complete copies the connected
  peers hold between them). A new API field, so it needs its own decision.
- **"Download in order"** per torrent, for watching a file while it arrives. The
  qBittorrent-compatible API already accepts that option and ignores it
  ([[0107-qbittorrent-compatible-api]]).
- **Seeding-side counterparts** (super seeding, sending Have only for pieces a peer lacks).

## Questions, as answered (2026-12-31)

1. **No "download in order" setting now.** Nothing in the app plays a file while it downloads,
   so the option would have no use yet; the old strategy stays in the code for when it does.
2. **The random first four pieces are kept.**
3. **The README limitation is deleted outright** when this is released: "Pieces are requested
   in order, not rarest-first".

## As built (2026-12-31)

Where the code differs from, or adds to, the decisions above:

- **`PieceManager`'s own default stays sequential.** Decision 3 said its default would change.
  Rarest-first cannot be a default there, because it needs counts that only a session has.
  `TorrentSession` builds its `PieceManager` with the rarest-first strategy, which is every
  real download; a `PieceManager` made directly (the piece tests) is sequential as before.
- **The counts follow the DOWNLOADING state.** `TorrentSession.setState()` creates and fills
  them on the way into DOWNLOADING and drops them on the way to any other state, so there is
  one place and no exit path to miss. The strategy reads them through a small holder the
  session swaps (`HolderCounts`), because `PieceManager` is built before the session.
- **A count taken just as a connection closes** is undone by a check of `isClosed()` straight
  after it (`forgetIfClosed`). `closed` is set before the disconnect is handled, so one of the
  two always removes the peer.
- **"Is any block of this piece in flight?" is one lookup.** `InFlightBlocks` now keeps a
  block count per piece that has a claim (`anyInFlight`), changed only where a claim entry is
  added or removed. Asking block by block would have cost a lookup per block of every
  candidate piece on every selection. Bounded by the pieces with a claim; empty when none.
- **The random source** is a "random int below N" function, not a `Random`: the default uses
  each thread's own generator, and tests pass a fixed one.
- **"Four pieces complete"** counts every verified piece, including those found on disk at a
  restore or recheck, so a resumed download goes straight to rarest-first.
- **One existing session test assumed index order** and was changed:
  `filesReflectsPerFileDownloadProgressAcrossAPieceBoundary` paused its fake peer after the
  second answer, expecting pieces 0 and 1 to be the first two. It now holds back piece 2 by
  index. The other multi-piece tests offer one piece at a time. The two-peer test of step 4
  starts with four pieces on disk so that rarity applies from the first request.
- **Endgame** still calls the selection without in-flight information: every piece it
  considers is in flight by definition, so the "started" rule would not separate them.
