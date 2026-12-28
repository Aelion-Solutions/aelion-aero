package com.aelion.aero.api;

/**
 * What the panel uses a server for behind this proxy.
 *
 * @see AeroFleetService#serverRole(String)
 */
public enum ServerRole {
    /** Players land here when they join and when their server goes away. */
    LOBBY,
    /** Used like a lobby when no lobby is available. */
    TRY,
    /** Any other server, such as a game round. */
    BACKEND,
    /** The proxy does not know the server, or this Aero implementation does not know roles. */
    UNKNOWN
}
