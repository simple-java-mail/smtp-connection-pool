package org.simplejavamail.smtpconnectionpool;

import jakarta.mail.Session;
import org.bbottema.clusteredobjectpool.core.ResourcePoolSelection;
import org.bbottema.genericobjectpool.ClaimOptions;
import org.bbottema.genericobjectpool.AllocationContext;
import org.jetbrains.annotations.NotNull;

import static org.simplejavamail.smtpconnectionpool.SmtpTransportLease.leaseOrThrow;

/**
 * A selected SMTP destination, without a borrowed connection. See
 * {@link SmtpConnectionPoolClustered#selectTransportFromCluster(Object)} for when to select before borrowing.
 * Holding this selection neither keeps the pool alive nor reserves capacity.
 * There is nothing to close; only the eventual {@link SmtpTransportLease} needs release or invalidation.
 */
public final class SmtpTransportSelection {

    private final ResourcePoolSelection<Session, SessionTransport> selected;

    SmtpTransportSelection(final ResourcePoolSelection<Session, SessionTransport> selected) {
        this.selected = selected;
    }

    /**
     * Can this pool lend an idle transport or start opening one? The check applies to the original registration.
     * Another caller can take the available place before you claim it.
     */
    public boolean hasCapacity() {
        return selected.hasCapacity();
    }

    /** Returns the selected pool's Session without creating or connecting a transport. */
    @NotNull
    public Session getSession() {
        return selected.getPoolKey();
    }

    /**
     * Borrows from the original registration using its configured timeout, without running cluster selection again.
     * If that registration has retired, the claim fails even if another pool now uses the same Session.
     */
    @NotNull
    public SmtpTransportLease claimTransport() throws InterruptedException {
        return leaseOrThrow(selected.claim());
    }

    /**
     * Cancellable acquisition from the original registration. The acquisition budget starts now and is capped by
     * the cluster timeout; selecting and intervening application work do not consume it. Supply a remaining timeout
     * here to keep everything within one application deadline. Timeout throws {@link IllegalStateException},
     * cancellation throws {@link java.util.concurrent.CancellationException}; no failover is attempted.
     */
    @NotNull
    public SmtpTransportLease claimTransport(@NotNull final ClaimOptions options) throws InterruptedException {
        return leaseOrThrow(selected.claim(options));
    }

    /**
     * Continues an already-started claim against this original registration, preserving its identity, cancellation
     * and elapsed budget. The configured pool timeout can shorten, but never restart, that budget. Use this when
     * coordinating work across pool layers; ordinary callers can use {@link #claimTransport(ClaimOptions)}.
     *
     * @since 4.4.0
     */
    @NotNull
    public SmtpTransportLease claimTransportWithContext(@NotNull final AllocationContext context) throws InterruptedException {
        return leaseOrThrow(selected.claimWithContext(context));
    }

}
