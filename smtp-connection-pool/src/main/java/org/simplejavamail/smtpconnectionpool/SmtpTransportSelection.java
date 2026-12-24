package org.simplejavamail.smtpconnectionpool;

import jakarta.mail.Session;
import org.bbottema.clusteredobjectpool.core.ResourcePoolSelection;
import org.bbottema.genericobjectpool.ClaimOptions;
import org.bbottema.genericobjectpool.AllocationContext;
import org.jetbrains.annotations.NotNull;

import java.util.Optional;
import java.util.concurrent.TimeoutException;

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

    /**
     * Is this Session still registered with its original pool? Check before associating application
     * settings with this selection if you replace pools while sends are waiting. Retirement can still
     * happen before you borrow the connection, and a retired selection cannot use its replacement.
     *
     * @since 5.1.0
     */
    public boolean isCurrent() {
        return selected.isCurrent();
    }

    /** Returns the selected pool's Session without creating or connecting a transport. */
    @NotNull
    public Session getSession() {
        return selected.getPoolKey();
    }

    /**
     * Try to borrow from the relay you chose. Say you prepared a message for this Session and another
     * sender got the last connection. You can now defer the job instead of waiting for that sender.
     * Opening a connection or checking an idle one still takes time and can fail.
     *
     * @return an exclusive lease to release or invalidate, or empty if the selected pool is full
     * @throws TimeoutException if the acquisition budget expires
     * @throws InterruptedException if interrupted
     */
    @NotNull
    public Optional<SmtpTransportLease> tryClaimTransport(@NotNull final ClaimOptions options)
            throws InterruptedException, TimeoutException {
        return selected.tryClaim(options).map(SmtpTransportLease::new);
    }

    /**
     * Continue an acquisition that another layer started. Like {@link #tryClaimTransport(ClaimOptions)},
     * this skips waiting for a place and preserves cancellation. Connection observers see the original claim identity.
     *
     * @return an exclusive lease, or empty if the selected pool is full
     * @throws TimeoutException if the remaining budget expires
     * @throws InterruptedException if interrupted
     */
    @NotNull
    public Optional<SmtpTransportLease> tryClaimTransportWithContext(@NotNull final AllocationContext context)
            throws InterruptedException, TimeoutException {
        return selected.tryClaimWithContext(context).map(SmtpTransportLease::new);
    }

    /**
     * Wait for room at this relay without opening or borrowing a connection. Use this when another step,
     * such as obtaining permission to send, must happen before you borrow. A competing sender may still win.
     *
     * @return true if room was observed, false when the wait expires or a zero-wait cluster is full
     * @throws IllegalStateException if the selected pool is retired
     * @throws InterruptedException if interrupted
     */
    public boolean awaitCapacity(@NotNull final ClaimOptions options) throws InterruptedException {
        return selected.awaitCapacity(options);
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
     * any positive cluster timeout. A zero cluster wait tries once for a place and leaves the caller's budget
     * available for connection setup. Supply a remaining timeout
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
