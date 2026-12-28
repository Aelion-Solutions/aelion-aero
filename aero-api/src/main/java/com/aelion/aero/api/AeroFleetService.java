package com.aelion.aero.api;

import java.util.Collection;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.function.Consumer;

/**
 * Shared fleet bridge registered by Aero on Bukkit/Paper backends.
 *
 * <p>First-party plugins (Signs, NPCs, …) obtain this service from Bukkit
 * {@code ServicesManager} and must <strong>not</strong> carry their own panel tokens.
 * Aero owns panel credentials and a background-refreshed fleet cache.
 *
 * <h2>Lifecycle</h2>
 * <ul>
 *   <li>Registered on Aero enable with {@code ServicePriority.Normal}.</li>
 *   <li>Unregistered on Aero disable.</li>
 *   <li>If {@link #isConfigured()} is {@code false}, list methods return empty
 *       collections and {@link #connectPlayer} returns {@code false}.</li>
 * </ul>
 *
 * <h2>Caching</h2>
 * {@link #listServers()} and {@link #listGroups()} return the last snapshot and never perform
 * I/O. Aero refreshes that snapshot in the background (about every 2&nbsp;s). Call
 * {@link #refresh()} to force a blocking panel round-trip; do not call it from the game thread.
 *
 * <p>Published as {@code com.aelion.aero:aero-api} on GitHub Packages.
 *
 * @see FleetServerSnapshot
 * @see FleetGroupSnapshot
 */
public interface AeroFleetService {

    /**
     * Whether Aero has a usable panel URL, server id, and token.
     *
     * @return {@code true} if fleet queries against the panel can succeed;
     *         {@code false} if config is incomplete (lists will be empty)
     */
    boolean isConfigured();

    /**
     * Force a blocking panel refresh of servers and groups.
     *
     * <p>Must not run on the Bukkit/Paper primary thread. Concurrent refreshes are
     * single-flight (a second call is skipped while one is in progress). Failures are
     * logged by Aero; subsequent list calls may still return the last successful snapshot
     * (or empty if none).
     */
    void refresh();

    /**
     * Same-owner fleet servers from the last Aero snapshot.
     *
     * <p>Does not trigger I/O. The returned list is unmodifiable; elements are
     * immutable snapshots and must not be mutated.
     *
     * @return fleet servers, never {@code null} (empty when unconfigured, not yet refreshed, or on error)
     */
    List<FleetServerSnapshot> listServers();

    /**
     * Same-owner server groups (with member snapshots) from the last Aero snapshot.
     *
     * <p>Does not trigger I/O. The returned list is unmodifiable; member lists
     * inside each group are also unmodifiable.
     *
     * @return fleet groups, never {@code null} (empty when unconfigured, not yet refreshed, or on error)
     */
    List<FleetGroupSnapshot> listGroups();

    /**
     * Request a proxy transfer for an online player to the named proxy backend.
     *
     * <p>Uses the BungeeCord plugin-messaging {@code Connect} subchannel (also accepted by
     * Velocity’s legacy BungeeCord channel). {@code proxyServerName} should be the name
     * registered on the proxy — typically {@link FleetServerSnapshot#proxyName()}, not the
     * panel display name when those differ.
     *
     * @param playerId        Bukkit player UUID; must be online on this backend
     * @param proxyServerName server name as known to Velocity/Bungee (trimmed); blank is rejected
     * @return {@code true} if the Connect message was sent;
     *         {@code false} if the player is offline, arguments are invalid, or messaging failed
     */
    boolean connectPlayer(UUID playerId, String proxyServerName);

    /**
     * Kick an online player on this backend with an optional message.
     *
     * <p>Blank or {@code null} {@code message} uses a default kick reason.
     *
     * @param playerId Bukkit player UUID
     * @param message  kick reason shown to the player; may be blank
     * @return {@code true} if the player was online and kicked; {@code false} otherwise
     */
    boolean kickPlayer(UUID playerId, String message);

    /**
     * Transfer an online player to a fleet server resolved by panel id or display name.
     *
     * <p>Resolves via {@link #listServers()}, then {@link #connectPlayer} with
     * {@link FleetServerSnapshot#proxyName()}. Proxy-routed only (BungeeCord Connect).
     *
     * @param playerId       Bukkit player UUID; must be online on this backend
     * @param serverIdOrName panel server id or display name
     * @return {@code true} if Connect was sent; {@code false} if unresolved / offline / failed
     */
    boolean transferToServer(UUID playerId, String serverIdOrName);

    /**
     * Transfer an online player to a joinable member of a fleet group.
     *
     * <p>Picks the joinable member with the lowest {@link FleetServerSnapshot#currentPlayers()}
     * (name tie-break), then Connects.
     *
     * @param playerId      Bukkit player UUID; must be online on this backend
     * @param groupIdOrName panel group id or display name
     * @return {@code true} if Connect was sent; {@code false} if no joinable member / offline / failed
     */
    boolean transferToGroup(UUID playerId, String groupIdOrName);

    /**
     * Move players to one member of a fleet group that has room for all of them.
     *
     * <p>If no member has room, they wait in the join queue as one entry, led by the first player:
     * when that player leaves the queue, everyone does. The future then completes with
     * {@code QUEUED} right away. A player who fails to connect does not bring the others back.
     *
     * <p>On a backend, Aero asks the proxy to do this and only players on this backend are moved. If
     * the proxy cannot answer because nobody is left here, players who are gone count as connected
     * and {@link GroupTransferResult#server()} is {@code null}. If it takes too long, the status is
     * {@code UNCONFIRMED}. Without a proxy that runs a matching Aero version it is
     * {@code UNSUPPORTED}.
     *
     * @param players       players to move, leader first
     * @param groupIdOrName panel group id or display name
     * @return future with the outcome; it never completes exceptionally and may complete on a
     *         network thread
     */
    default CompletableFuture<GroupTransferResult> transferTogether(
            Collection<UUID> players, String groupIdOrName) {
        return CompletableFuture.completedFuture(GroupTransferResult.of(
                GroupTransferResult.Status.UNSUPPORTED, players, GroupTransferResult.PlayerOutcome.NOT_MOVED));
    }

    /**
     * Move players to one specific server, but only if it has room for all of them.
     *
     * <p>Never queues and never picks another server. Players who are already there count as
     * connected and need no extra slot.
     *
     * <p>On a backend, Aero asks the proxy to do this and only players on this backend are moved. If
     * the proxy cannot answer because nobody is left here, players who are gone count as connected
     * and {@link GroupTransferResult#server()} is {@code null}. If it takes too long, the status is
     * {@code UNCONFIRMED}. Without a proxy that runs a matching Aero version it is
     * {@code UNSUPPORTED}.
     *
     * @param players         players to move
     * @param proxyServerName server name as known to the proxy
     * @return future with the outcome; it never completes exceptionally and may complete on a
     *         network thread
     */
    default CompletableFuture<GroupTransferResult> connectTogether(
            Collection<UUID> players, String proxyServerName) {
        return CompletableFuture.completedFuture(GroupTransferResult.of(
                GroupTransferResult.Status.UNSUPPORTED, players, GroupTransferResult.PlayerOutcome.NOT_MOVED));
    }

    /**
     * Take a player out of the join queue. If they lead players who were queued together, all of them
     * leave; otherwise the others keep their place. Only proxies have a queue.
     *
     * @param playerId player to remove
     * @return {@code true} if the player was queued
     */
    default boolean leaveJoinQueue(UUID playerId) {
        return false;
    }

    /**
     * What the panel uses a server for. Only proxies know this; backends return {@code UNKNOWN}.
     * A server that is not running is reported as {@code BACKEND}, whatever it is used for.
     *
     * @param proxyServerName server name as known to the proxy
     * @return role, never {@code null}
     */
    default ServerRole serverRole(String proxyServerName) {
        return ServerRole.UNKNOWN;
    }

    /**
     * Returns the latest atomic fleet snapshot (servers, groups, and fetch timestamp).
     *
     * <p>Never performs I/O.
     *
     * @return current fleet snapshot, never {@code null}
     */
    default FleetSnapshot snapshot() {
        return new FleetSnapshot(listServers(), listGroups(), 0L);
    }

    /**
     * Subscribe to platform-neutral fleet snapshot updates without polling.
     *
     * <p>Listeners are invoked whenever Aero receives a non-304 changed snapshot from the panel.
     * On Bukkit/Paper backends listeners may run on the Aero I/O thread; plugins that touch Bukkit
     * world/entity APIs should either hop to the primary thread or listen to the Bukkit
     * {@code AeroFleetUpdateEvent} instead.
     *
     * @param listener snapshot consumer; {@code null} is ignored
     */
    default void addFleetListener(Consumer<FleetSnapshot> listener) {
    }

    /**
     * Unsubscribe a previously registered fleet snapshot listener.
     *
     * @param listener listener previously passed to {@link #addFleetListener(Consumer)}
     */
    default void removeFleetListener(Consumer<FleetSnapshot> listener) {
    }

    /**
     * Override whether this local server is advertised as joinable to the panel and lobby signs.
     *
     * <p>Triggers a coalesced early status report so signs and the panel update within milliseconds.
     * Active graceful drain still forces the effective joinable status to {@code false}.
     *
     * @param joinable {@code true} to allow joins, {@code false} to mark this server unjoinable
     */
    default void setLocalJoinable(boolean joinable) {
    }

    /**
     * Clear any manual joinability override set via {@link #setLocalJoinable(boolean)}, restoring
     * default automatic capacity and drain checks.
     */
    default void clearLocalJoinable() {
    }

    /**
     * Returns the current manual joinability override, or {@code null} if automatic checks apply.
     *
     * @return manual joinable override, or {@code null}
     */
    default Boolean getLocalJoinable() {
        return null;
    }

    /**
     * Set a plugin-reported game state for this local server (e.g. {@code "LOBBY"},
     * {@code "STARTING"}, {@code "INGAME"}, {@code "ENDING"}, {@code "MAINTENANCE"}).
     *
     * <p>Values are normalized (trimmed, uppercased, whitespace collapsed to {@code '_'}) and
     * bounded to 32 characters. Blank or {@code null} values clear the state. Triggers a coalesced
     * early status report to the panel.
     *
     * @param state game state label, or {@code null} / blank to clear
     */
    default void setLocalState(String state) {
    }

    /**
     * Clear any plugin-reported game state set via {@link #setLocalState(String)}.
     */
    default void clearLocalState() {
    }

    /**
     * Returns the normalized plugin-reported game state for this local server, or {@code null} if unset.
     *
     * @return local state, or {@code null}
     */
    default String getLocalState() {
        return null;
    }

    /**
     * Atomically update this backend server's game state, joinability, and optional game group /
     * map metadata, triggering a coalesced early status report to the panel.
     *
     * <p>String values are sanitized and bounded:
     * <ul>
     *   <li>{@code gameState}: trimmed, uppercased, whitespace collapsed to {@code '_'}, max 32
     *       characters; {@code null} or blank clears the state.</li>
     *   <li>{@code gameGroup}: trimmed, control characters stripped, max 64 characters;
     *       {@code null} or blank clears it.</li>
     *   <li>{@code mapName}: trimmed, control characters stripped, max 64 characters;
     *       {@code null} or blank clears it.</li>
     * </ul>
     *
     * <p>Active graceful drain still forces the effective joinable status to {@code false}.
     * On proxy implementations (Velocity / BungeeCord) where backends own minigame state, this
     * method enforces {@code api.whitelist} and performs a safe no-op.
     *
     * @param gameState game state label (e.g. {@code "LOBBY"}, {@code "STARTING"},
     *                  {@code "INGAME"}), or {@code null} / blank to clear
     * @param joinable  whether this server should accept new player joins
     * @param gameGroup optional logical game group / mode label, or {@code null} / blank to clear
     * @param mapName   optional active arena / map name, or {@code null} / blank to clear
     */
    default void updateGameState(String gameState, boolean joinable, String gameGroup, String mapName) {
    }

    /**
     * Convenience overload of {@link #updateGameState(String, boolean, String, String)} without a
     * custom game group override.
     *
     * @param gameState game state label, or {@code null} / blank to clear
     * @param joinable  whether this server should accept new player joins
     * @param mapName   optional active arena / map name, or {@code null} / blank to clear
     */
    default void updateGameState(String gameState, boolean joinable, String mapName) {
        updateGameState(gameState, joinable, null, mapName);
    }

    /**
     * Mark a configured startup readiness signal as satisfied for this backend server.
     *
     * <p>When the startup readiness gate is enabled and waiting on {@code requireSignals},
     * calling this method clears the named signal. Once server boot completes with all required
     * plugins enabled and all required signals satisfied, the server transitions to {@code READY}
     * and begins accepting player joins. Calling this after the gate has already entered
     * {@code FAILED} has no effect.
     *
     * <p>On proxy implementations (Velocity / BungeeCord), this method enforces
     * {@code api.whitelist} and performs a safe no-op.
     *
     * @param signal configured readiness signal name (trimmed, non-blank)
     */
    default void markReady(String signal) {
    }

    /**
     * Immediately and irreversibly fail the startup readiness gate for this backend server.
     *
     * <p>Transitions the readiness gate to {@code FAILED} with the given reason, marks the server
     * unjoinable, pushes status to the panel, and executes the configured failure action
     * ({@code shutdown} or {@code block}). Has no effect when the readiness gate is disabled.
     *
     * <p>On proxy implementations (Velocity / BungeeCord), this method enforces
     * {@code api.whitelist} and performs a safe no-op.
     *
     * @param reason human-readable diagnostic reason for the readiness failure
     */
    default void failReadiness(String reason) {
    }

    /**
     * Returns whether this server has passed the startup readiness gate (or whether the gate is
     * disabled).
     *
     * @return {@code true} when state is {@code READY} or {@code DISABLED};
     *         {@code false} when state is {@code PENDING} or {@code FAILED}
     */
    default boolean isReadinessGatePassed() {
        return true;
    }

    /**
     * Returns the current startup readiness gate state name ({@code "DISABLED"}, {@code "PENDING"},
     * {@code "READY"}, or {@code "FAILED"}).
     *
     * @return current readiness state label, never {@code null}
     */
    default String readinessState() {
        return "DISABLED";
    }
}
