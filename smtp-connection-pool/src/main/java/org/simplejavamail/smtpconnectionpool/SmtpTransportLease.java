package org.simplejavamail.smtpconnectionpool;

import edu.umd.cs.findbugs.annotations.SuppressFBWarnings;
import jakarta.mail.Session;
import jakarta.mail.Transport;
import org.bbottema.genericobjectpool.PoolableObject;
import org.jetbrains.annotations.NotNull;

import java.util.Optional;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.atomic.AtomicReference;

/**
 * An exclusive claim on one pooled SMTP transport.
 *
 * <p>A lease must end exactly once: call {@link #release()} after a healthy use so the transport can be reused,
 * or {@link #invalidate()} after a connection-level failure so it is closed and removed from the pool.</p>
 */
public final class SmtpTransportLease implements AutoCloseable {

    /** Terminal lifecycle states for an exclusive claim. */
    public enum State {
        /** The caller still owns the physical transport exclusively. */
        ACTIVE,
        /** The physical transport was returned to the pool as reusable. */
        RELEASED,
        /** The physical transport was removed from the pool as unusable or uncertain. */
        INVALIDATED
    }

    @NotNull private final PoolableObject<SessionTransport> claimedTransport;
    @NotNull private final AtomicReference<State> state = new AtomicReference<>(State.ACTIVE);
    private final Optional<TransportCancellation> cancellation;

    /** Wraps an already claimed pool object as an exclusive SMTP lease. */
    @SuppressFBWarnings(value = "EI_EXPOSE_REP2", justification = "A lease deliberately owns the claimed pool handle until its terminal outcome.")
    public SmtpTransportLease(@NotNull final PoolableObject<SessionTransport> claimedTransport) {
        this.claimedTransport = claimedTransport;
        cancellation = claimedTransport.getAllocatedObject().getAbortAction()
                .map(action -> () -> requestAbort(action));
    }

    static SmtpTransportLease leaseOrThrow(final PoolableObject<SessionTransport> claimed) {
        if (claimed == null) {
            throw new IllegalStateException("Timed out waiting for an available SMTP transport");
        }
        return new SmtpTransportLease(claimed);
    }

    /**
     * Returns physical-abort control only when the configured provider supports it. This handle belongs to this lease
     * generation: retaining it after release cannot abort another borrower's connection.
     *
     * @return optional secondary cancellation capability
     * @since 4.1.0
     */
    @NotNull
    public Optional<TransportCancellation> getCancellation() {
        return cancellation;
    }

    /**
     * Acknowledges eventual disposal of this physical pool object, including a cleanup failure. Healthy release does
     * not dispose the object, so this stage may remain pending until a later borrower invalidates it or the pool shuts
     * down. It is neither email completion nor proof that arbitrary caller code has stopped using the transport.
     *
     * @return a detached completion stage that cannot cancel the pool's own cleanup
     * @since 4.1.0
     */
    @NotNull
    public CompletionStage<Void> getDisposalCompletion() {
        return claimedTransport.getDisposalCompletion();
    }

    /** Returns the Session/Transport pair owned by this lease. */
    @NotNull
    public SessionTransport getSessionTransport() {
        return claimedTransport.getAllocatedObject();
    }

    /** Returns the Jakarta Mail Session associated with the physical transport. */
    @NotNull
    public Session getSession() {
        return getSessionTransport().getSession();
    }

    /** Returns the physical Jakarta Mail transport owned exclusively by this lease. */
    @NotNull
    public Transport getTransport() {
        return getSessionTransport().getTransport();
    }

    /** Returns the current lifecycle state. */
    @NotNull
    public State getState() {
        return state.get();
    }

    /** Returns whether neither terminal operation has run yet. */
    public boolean isActive() {
        return state.get() == State.ACTIVE;
    }

    /**
     * Returns the healthy transport to the pool. Subsequent terminal calls are ignored.
     *
     * @return whether this call ended the lease
     */
    public boolean release() {
        if (state.compareAndSet(State.ACTIVE, State.RELEASED)) {
            try {
                claimedTransport.release();
                return true;
            } catch (RuntimeException | Error releaseFailure) {
                state.set(State.INVALIDATED);
                invalidateAfterFailure(releaseFailure);
                throw releaseFailure;
            }
        }
        return false;
    }

    /**
     * Removes an unhealthy transport from the pool. Subsequent terminal calls are ignored.
     *
     * @return whether this call ended the lease
     */
    public boolean invalidate() {
        if (state.compareAndSet(State.ACTIVE, State.INVALIDATED)) {
            claimedTransport.invalidate();
            return true;
        }
        return false;
    }

    /**
     * A try-with-resources lease is treated as healthy unless the caller invalidates it first.
     */
    @Override
    public void close() {
        release();
    }

    private boolean requestAbort(final Runnable action) {
        // Winning this transition consumes the generation before any physical side effect can race with release.
        if (!state.compareAndSet(State.ACTIVE, State.INVALIDATED)) {
            return false;
        }
        try {
            action.run();
        } catch (Throwable abortFailure) {
            // The state already records INVALIDATED. No later caller can perform this handoff for us.
            invalidateAfterFailure(abortFailure);
            throw TransportHandlingException.propagate("Unable to abort the SMTP transport", abortFailure);
        }
        claimedTransport.invalidate();
        return true;
    }

    private void invalidateAfterFailure(final Throwable primaryFailure) {
        try {
            claimedTransport.invalidate();
        } catch (Throwable invalidationFailure) {
            if (primaryFailure != invalidationFailure) {
                primaryFailure.addSuppressed(invalidationFailure);
            }
        }
    }
}
