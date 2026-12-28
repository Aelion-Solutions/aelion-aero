package com.aelion.aero.api;

import java.util.Collection;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;

/**
 * Immutable outcome of moving several players together.
 *
 * @see AeroFleetService#transferTogether(Collection, String)
 */
public final class GroupTransferResult {

    /** Outcome for the players as a whole. */
    public enum Status {
        /**
         * The proxy switched everyone to {@link GroupTransferResult#server()}. They can join there a
         * moment later, so that server may not list them yet.
         */
        CONNECTED,
        /** A server was picked, but at least one player did not get there. */
        PARTIAL,
        /** No server has room for everyone yet; they wait in the join queue as one entry. */
        QUEUED,
        /** There are more players than any server in question can hold. */
        TOO_LARGE,
        /** Nobody was moved: the target is unknown, full or closed, and queueing was not possible. */
        NO_CAPACITY,
        /**
         * The proxy took the request but did not answer in time. Players may still be on their way,
         * so do not move them another way.
         */
        UNCONFIRMED,
        /** This Aero implementation cannot move players together. */
        UNSUPPORTED
    }

    /** Outcome for a single player. */
    public enum PlayerOutcome {
        /** The player is on the target server. */
        CONNECTED,
        /** The target server did not accept the player. */
        FAILED,
        /** The player is not connected to this proxy. */
        OFFLINE,
        /** The player waits in the join queue. */
        QUEUED,
        /** The player stayed where they were. */
        NOT_MOVED
    }

    private final Status status;
    private final String server;
    private final Map<UUID, PlayerOutcome> players;

    /**
     * @param status  overall outcome
     * @param server  proxy name of the target server, or {@code null} if none was picked
     * @param players outcome per player
     */
    public GroupTransferResult(Status status, String server, Map<UUID, PlayerOutcome> players) {
        this.status = status;
        this.server = server;
        this.players = players == null
                ? Collections.<UUID, PlayerOutcome>emptyMap()
                : Collections.unmodifiableMap(new LinkedHashMap<UUID, PlayerOutcome>(players));
    }

    /**
     * Result with the same outcome for every player and no target server.
     *
     * @param status  overall outcome
     * @param players players in question; may be {@code null}
     * @param outcome outcome of each player
     * @return the result
     */
    public static GroupTransferResult of(Status status, Collection<UUID> players, PlayerOutcome outcome) {
        Map<UUID, PlayerOutcome> outcomes = new LinkedHashMap<UUID, PlayerOutcome>();
        if (players != null) {
            for (UUID player : players) {
                outcomes.put(player, outcome);
            }
        }
        return new GroupTransferResult(status, null, outcomes);
    }

    /**
     * @return overall outcome
     */
    public Status status() {
        return status;
    }

    /**
     * @return proxy name of the server the players were sent to, or {@code null} if none was picked
     */
    public String server() {
        return server;
    }

    /**
     * @return unmodifiable outcome per player, in the order they were passed in
     */
    public Map<UUID, PlayerOutcome> players() {
        return players;
    }
}
