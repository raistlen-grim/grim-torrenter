package com.grimtorrenter.engine.piece;

import java.util.OptionalInt;
import java.util.function.IntPredicate;

/**
 * Both arguments are plain IntPredicates, not a peer.PeerConnection or anything from the torrent
 * package - keeps selection strategies testable and reusable with no dependency on either. See
 * design_docs/0016.
 */
public interface PieceSelectionStrategy {

    /**
     * Called with PieceManager's lock held.
     *
     * @param peerCanServe whether this peer could be asked for something in the piece now - in
     *     TorrentSession, the peer has it and it has a block nobody else is fetching
     * @param inFlight whether any block of the piece is currently being fetched from any peer,
     *     which only the caller knows (design_docs/0080). With a received block, this is what
     *     makes a piece "started" (design_docs/0117)
     */
    OptionalInt selectNextPiece(PieceManager manager, IntPredicate peerCanServe, IntPredicate inFlight);
}
