package org.simplejavamail.smtpconnectionpool;

import jakarta.mail.Session;
import org.bbottema.clusteredobjectpool.core.ResourceClusters;
import org.bbottema.clusteredobjectpool.core.ClusterConfig;
import org.bbottema.clusteredobjectpool.core.ResourcePoolSelection;
import org.bbottema.clusteredobjectpool.core.api.ResourceKey;
import org.bbottema.genericobjectpool.ClaimOptions;
import org.bbottema.genericobjectpool.ExpirationPolicy;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.TimeoutException;
import java.util.function.Supplier;
import java.util.function.Predicate;

import static org.simplejavamail.smtpconnectionpool.SmtpTransportLease.leaseOrThrow;

public class SmtpConnectionPoolClustered<ClusterKey> extends ResourceClusters<ClusterKey, Session, SessionTransport> {
    public SmtpConnectionPoolClustered(final SmtpClusterConfig<ClusterKey> smtpClusterConfig) {
        super(smtpClusterConfig.getConfigBuilder().build());
    }

    /**
     * Registers the addressed pool with an explicit authentication choice and its cluster's default sizing and expiration.
     * A non-null supplier provides the current OAuth2 token when a physical connection opens or reconnects. A null supplier
     * uses ordinary Jakarta Mail authentication. Neither choice reads the legacy pool OAuth token properties or changes the Session.
     * Connected reuse does not call the supplier; configured eager allocation may open connections during registration.
     * <p>
     * Register before the first claim. Duplicate registration fails without replacing the existing pool's authentication.
     * The choice belongs to the exact cluster/Session registration, so one Session can have distinct choices in different clusters.
     * Retirement does not change another registration or close an application-owned supplier. A caller-held retired selection, lease
     * or resource may keep its old registration and callback reachable until released. Retired selections cannot claim from a replacement
     * registration; retirement does not promise immediate erasure of caller-held references. Existing registration overloads and implicit
     * claims retain their legacy property-based authentication behavior.
     * <p>
     * Explicit authentication requires the built-in SMTP allocator, including its cancellation and observer configurations.
     * A custom allocator factory must use the existing registration API and manage its own connection behavior.
     *
     * @param key the existing cluster/pool key identifying the Session; must not be null or contain a null Session
     * @param oauth2AccessTokenProvider thread-safe supplier of nonblank tokens, or null for ordinary Session authentication;
     *                                 a failed, null or blank result fails preparation without credential fallback
     * @throws IllegalArgumentException if the pool is already registered
     * @throws IllegalStateException if a custom allocator factory cannot honor the explicit choice
     * @since 4.5.0
     */
    public void registerResourcePool(final ResourceKey<ClusterKey, Session> key,
            @Nullable final Supplier<String> oauth2AccessTokenProvider) {
        final SmtpPoolRegistration<ClusterKey> registration =
                SmtpPoolRegistration.capture(key, oauth2AccessTokenProvider, getClusterConfig().getAllocatorFactory());
        final ClusterConfig<ClusterKey, Session, SessionTransport> defaults = getClusterConfig(registration.getClusterKey());
        super.registerResourcePool(registration, defaults.getDefaultExpirationPolicy(),
                defaults.getDefaultCorePoolSize(), defaults.getDefaultMaxPoolSize());
    }

    /**
     * Registers an explicit authentication choice with this pool's own expiration and sizing.
     * Authentication, callback ownership and compatibility follow {@link #registerResourcePool(ResourceKey, Supplier)}.
     * The existing expiration and core/max-size requirements still apply, and a rejected registration does not replace an existing pool.
     *
     * @param key the existing cluster/pool key identifying the Session; must not be null or contain a null Session
     * @param expirationPolicy expiration policy for this registration
     * @param coreSize number of connections to keep available, subject to the existing eager-allocation behavior
     * @param maxSize maximum concurrent connections for this registration
     * @param oauth2AccessTokenProvider thread-safe supplier of nonblank tokens, or null for ordinary Session authentication
     * @throws IllegalArgumentException if the pool is already registered or its size configuration is invalid
     * @throws IllegalStateException if a custom allocator factory cannot honor the explicit choice
     * @since 4.5.0
     */
    public void registerResourcePool(final ResourceKey<ClusterKey, Session> key,
            final ExpirationPolicy<SessionTransport> expirationPolicy, final int coreSize, final int maxSize,
            @Nullable final Supplier<String> oauth2AccessTokenProvider) {
        final SmtpPoolRegistration<ClusterKey> registration =
                SmtpPoolRegistration.capture(key, oauth2AccessTokenProvider, getClusterConfig().getAllocatorFactory());
        super.registerResourcePool(registration, expirationPolicy, coreSize, maxSize);
    }

    /**
     * Claims one transport exclusively from the addressed pool.
     */
    public SmtpTransportLease claimTransport(final ResourceKey<ClusterKey, Session> resourceKey) throws InterruptedException {
        return leaseOrThrow(claimResourceFromPool(resourceKey));
    }

    /**
     * Borrows a transport using the cluster's load balancer to pick a pool with room. When they are all busy,
     * the claim can wait for any member within the configured timeout.
     */
    public SmtpTransportLease claimTransportFromCluster(final ClusterKey clusterKey) throws InterruptedException {
        return leaseOrThrow(claimResourceFromCluster(clusterKey));
    }

    /**
     * Addressed-pool counterpart of {@link SmtpConnectionPool#claimTransport(Session, ClaimOptions)}, with the same
     * cancellation, timeout and cooperative-provider contract. Existing cluster selection and Session identity stay unchanged.
     *
     * @since 4.1.0
     */
    public SmtpTransportLease claimTransport(final ResourceKey<ClusterKey, Session> resourceKey, final ClaimOptions options)
            throws InterruptedException {
        return leaseOrThrow(claimResourceFromPool(resourceKey, options));
    }

    /**
     * Borrows a transport from a cluster pool with room. One budget covers registration, load balancing, waiting for
     * any eligible pool and preparing the connection.
     *
     * @since 4.1.0
     */
    public SmtpTransportLease claimTransportFromCluster(final ClusterKey clusterKey, final ClaimOptions options)
            throws InterruptedException {
        return leaseOrThrow(claimResourceFromCluster(clusterKey, options));
    }

    /**
     * Picks a registered SMTP destination with room to borrow or open a connection. If every pool is busy, selection
     * can wait within the cluster timeout. The selection itself opens or borrows no connection.
     *
     * <p>Use this when your application needs to inspect {@link SmtpTransportSelection#getSession() the selected Session}
     * before doing other work. For example, an application that limits how many emails it sends through each SMTP server
     * can identify the selected server, wait until its own rate limiter permits another send, and only then borrow a connection.
     * The pool itself does not implement rate limiting or manage the application's intervening work.</p>
     *
     * <p>When ready, call {@link SmtpTransportSelection#claimTransport()} to borrow from that same registration.
     * Selection does not reserve capacity. If you are ready to borrow immediately, use
     * {@link #claimTransportFromCluster(Object)} to select and acquire in one call.</p>
     *
     * <p>Selection requires an already registered pool and uses the cluster timeout.</p>
     */
    public SmtpTransportSelection selectTransportFromCluster(final ClusterKey clusterKey) throws InterruptedException {
        return selectionOrThrow(selectPoolFromCluster(clusterKey));
    }

    /**
     * Lists the SMTP destinations your application can consider, without opening or borrowing a connection.
     * For example, you can inspect each selected Session and decide whether to try another server after a connection
     * failure. This method does not try the servers or resend emails for you.
     * <p>
     * The immutable list contains each current registration once. The load balancer chooses the first from pools
     * with room. If all pools are busy, selection can wait within the supplied budget. Other available destinations
     * precede busy ones without advancing the shared load-balancing position.
     * Later registrations do not enter this list, and retiring a registration makes its later claims fail rather
     * than silently use a replacement.
     * <p>
     * When ready, use {@link SmtpTransportSelection#claimTransport(ClaimOptions)} on a selected destination.
     * Each claim has its own timeout budget, capped by any positive cluster timeout. Supply the remaining application budget
     * if selection and acquisition must share a deadline. A selection reserves no capacity and needs no closing.
     * Waiting for a busy pool does not itself establish that its SMTP server is unavailable.
     *
     * @param clusterKey the cluster whose registered SMTP destinations should be considered
     * @param options cancellation and timeout controls for selection, not for subsequent connection claims
     * @return the current destinations in selection order
     * @throws IllegalStateException if the selection times out or the cluster has no registered pool
     * @throws InterruptedException if selection is interrupted
     * @see ResourceClusters#selectPoolCandidates(Object, ClaimOptions)
     * @since 4.4.0
     */
    public List<SmtpTransportSelection> selectTransportCandidates(final ClusterKey clusterKey, final ClaimOptions options)
            throws InterruptedException {
        return selectTransportCandidates(clusterKey, options, session -> true);
    }

    /**
     * Choose where to start when some SMTP destinations are temporarily ineligible. For example, prefer a relay
     * whose application-managed cooldown has ended.
     * <p>
     * The predicate applies to the first choice. If all eligible pools are busy, selection waits within the supplied
     * budget. The returned list still contains every captured registration. If the predicate excludes them all,
     * selection returns that list without waiting or advancing the load balancer. Run the signal from
     * {@link #eligibilitySignal(Object)} after updating the state read by the predicate.
     *
     * @param clusterKey the cluster whose registered SMTP destinations should be considered
     * @param options cancellation and timeout controls for selection
     * @param eligible which Sessions can be considered for the first choice. Keep this check quick and side-effect free.
     * @return the captured registrations as an immutable list
     * @throws IllegalStateException if selection times out or the cluster has no registered pool
     * @throws InterruptedException if selection is interrupted
     */
    public List<SmtpTransportSelection> selectTransportCandidates(final ClusterKey clusterKey, final ClaimOptions options,
            final Predicate<Session> eligible) throws InterruptedException {
        final List<ResourcePoolSelection<Session, SessionTransport>> candidates = selectPoolCandidates(clusterKey, options, eligible);
        if (candidates == null) {
            throw selectionTimeout();
        }
        final List<SmtpTransportSelection> selections = new ArrayList<>();
        for (final ResourcePoolSelection<Session, SessionTransport> candidate : candidates) {
            selections.add(new SmtpTransportSelection(candidate));
        }
        return Collections.unmodifiableList(selections);
    }

    /**
     * Lists the SMTP destinations your application can consider, using the cluster's normal timeout.
     * See {@link #selectTransportCandidates(Object, ClaimOptions)} for selection and borrowing semantics.
     */
    public List<SmtpTransportSelection> selectTransportCandidates(final ClusterKey clusterKey) throws InterruptedException {
        return selectTransportCandidates(clusterKey, ClaimOptions.withoutTimeout());
    }

    /**
     * Pick a relay without waiting for a connection to come back. For example, a dispatcher can leave its next
     * job in the outbox when every relay is busy. Selection opens no connection. To borrow only if the selected
     * relay still has room, use {@link SmtpTransportSelection#tryClaimTransport(ClaimOptions)}.
     *
     * @return the selected relay, or empty when the cluster has no room
     * @throws TimeoutException if the time for inspecting the cluster expires
     * @throws InterruptedException if interrupted
     */
    @NotNull
    public Optional<SmtpTransportSelection> trySelectTransportFromCluster(final ClusterKey clusterKey,
            @NotNull final ClaimOptions options) throws InterruptedException, TimeoutException {
        return trySelectTransportFromCluster(clusterKey, options, session -> true);
    }

    /**
     * Restrict the immediate choice to relays your application permits. Keep the predicate quick and free
     * of side effects, as it runs during load balancing. A missing or empty cluster still fails.
     *
     * @return the selected relay, or empty when every relay is busy or excluded
     * @throws TimeoutException if the selection budget expires
     * @throws InterruptedException if interrupted
     */
    @NotNull
    public Optional<SmtpTransportSelection> trySelectTransportFromCluster(final ClusterKey clusterKey,
            @NotNull final ClaimOptions options, @NotNull final Predicate<Session> eligible)
            throws InterruptedException, TimeoutException {
        return trySelectPoolFromCluster(clusterKey, options, eligible).map(SmtpTransportSelection::new);
    }

    /**
     * Cancellable, time-bounded counterpart of {@link #selectTransportFromCluster(Object)}. A timeout throws
     * {@link IllegalStateException}; cancellation throws {@link java.util.concurrent.CancellationException}.
     * The subsequent {@link SmtpTransportSelection#claimTransport(ClaimOptions)} starts its own acquisition budget.
     */
    public SmtpTransportSelection selectTransportFromCluster(final ClusterKey clusterKey, final ClaimOptions options)
            throws InterruptedException {
        return selectionOrThrow(selectPoolFromCluster(clusterKey, options));
    }

    /**
     * Choose one SMTP server from those your application currently allows. For example, a dispatcher
     * can exclude servers undergoing maintenance while the rest keep sending. If all permitted servers
     * are busy, selection waits for room. Set the cluster's claim timeout to zero for a single check.
     * <p>
     * When a server comes back into service, run the signal from {@link #eligibilitySignal(Object)}
     * so waiting callers can consider it immediately. Only an actual claim opens or borrows a connection.
     *
     * @param clusterKey the cluster in which to select an SMTP server
     * @param options the caller's timeout and cancellation controls
     * @param eligible which registered Sessions may serve this request. Keep this check quick and side-effect free.
     * @return the selected destination
     * @throws IllegalStateException if selection times out or no registered destination qualifies
     * @throws InterruptedException if selection is interrupted
     * @since 5.1.0
     */
    public SmtpTransportSelection selectTransportFromCluster(final ClusterKey clusterKey, final ClaimOptions options,
            final Predicate<Session> eligible) throws InterruptedException {
        return selectionOrThrow(selectPoolFromCluster(clusterKey, options, eligible));
    }

    /**
     * Addressed counterpart of {@link #selectTransportFromCluster(Object)}: selects an already registered Session without
     * borrowing a connection or advancing the cluster's load balancer. If you are ready to borrow immediately, use
     * {@link #claimTransport(ResourceKey)} instead.
     */
    public SmtpTransportSelection selectTransport(final ResourceKey<ClusterKey, Session> resourceKey) throws InterruptedException {
        return selectionOrThrow(selectPool(resourceKey));
    }

    /** Cancellable, time-bounded addressed counterpart of {@link #selectTransportFromCluster(Object, ClaimOptions)}. */
    public SmtpTransportSelection selectTransport(final ResourceKey<ClusterKey, Session> resourceKey, final ClaimOptions options)
            throws InterruptedException {
        return selectionOrThrow(selectPool(resourceKey, options));
    }

    private static SmtpTransportSelection selectionOrThrow(final ResourcePoolSelection<Session, SessionTransport> selected) {
        if (selected == null) {
            throw selectionTimeout();
        }
        return new SmtpTransportSelection(selected);
    }

    private static IllegalStateException selectionTimeout() {
        return new IllegalStateException("Timed out waiting for an available SMTP transport during destination selection. "
                + "No connection was borrowed.");
    }
}
