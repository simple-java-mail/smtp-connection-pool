package org.simplejavamail.smtpconnectionpool;

import jakarta.mail.MessagingException;
import jakarta.mail.NoSuchProviderException;
import jakarta.mail.Session;
import jakarta.mail.Transport;
import org.bbottema.genericobjectpool.AllocationContext;
import org.bbottema.genericobjectpool.Allocator;
import org.bbottema.genericobjectpool.CancellationRegistration;
import org.jetbrains.annotations.NotNull;
import org.slf4j.Logger;

import java.util.Optional;

import static java.util.Objects.requireNonNull;
import static org.slf4j.LoggerFactory.getLogger;

/** Owns a new transport until preparation succeeds; the generic pool owns reuse and eventual disposal afterwards. */
class TransportAllocator extends Allocator<SessionTransport> {

	private static final Logger LOGGER = getLogger(TransportAllocator.class);

	@NotNull private final Session session;
	private final TransportCancellationSupport cancellationSupport;
	private final TransportConnectionObserver connectionObserver;
	private final OAuth2TokenSource tokenSource;

	TransportAllocator(@NotNull final Session session) {
		this(session, transport -> Optional.empty());
	}

	TransportAllocator(final Session session, final TransportCancellationSupport cancellationSupport) {
		this(session, cancellationSupport, TransportConnectionObserver.NONE);
	}

	TransportAllocator(final Session session, final TransportCancellationSupport cancellationSupport, final TransportConnectionObserver connectionObserver) {
		this(session, cancellationSupport, connectionObserver, OAuth2TokenSource.legacyProperties());
	}

	TransportAllocator(final Session session, final TransportCancellationSupport cancellationSupport,
			final TransportConnectionObserver connectionObserver, final OAuth2TokenSource tokenSource) {
		this.session = session;
		this.cancellationSupport = cancellationSupport;
		this.connectionObserver = connectionObserver;
		this.tokenSource = tokenSource;
	}

	@Override
	public boolean isBackgroundAllocationAllowed() {
		return connectionObserver.isBackgroundConnectionAllowed(session);
	}

	@NotNull
	@Override
	public SessionTransport allocate() {
		return prepareNewTransport(null);
	}

	/** Registers cooperative abort before any connection work, not after a lease has already been produced. */
	@NotNull
	@Override
	public SessionTransport allocate(final AllocationContext context) {
		return prepareNewTransport(context);
	}

	private SessionTransport prepareNewTransport(final AllocationContext context) {
		checkCancellation(context);
		final Transport transport = obtainTransport();
		try {
			checkCancellation(context);
			final Optional<Runnable> abortAction = requireNonNull(cancellationSupport.createAbortAction(transport), "abortAction");
			final SessionTransport prepared = new SessionTransport(session, transport, abortAction);
			try (CancellationRegistration ignored = registerAbort(prepared, context)) {
				connectTransport(transport, context);
				checkCancellation(context);
				return prepared;
			}
		} catch (Throwable preparationFailure) {
			// Until preparation returns, this method is the only owner that can close the transport.
			closeAfterFailedPreparation(transport, preparationFailure);
			throw TransportHandlingException.propagate("Unable to prepare the SMTP transport", preparationFailure);
		}
	}

	private Transport obtainTransport() {
		try {
			return session.getTransport();
		} catch (NoSuchProviderException failure) {
			throw new TransportHandlingException("Unable to obtain an SMTP transport from the configured Session", failure);
		}
	}

	@Override
	public void allocateForReuse(final SessionTransport sessionTransport) {
		prepareForReuse(sessionTransport, null);
	}

	/** The generic pool retains ownership and disposes the existing transport if reuse fails or cancellation wins. */
	@Override
	public void allocateForReuse(final SessionTransport sessionTransport, final AllocationContext context) {
		prepareForReuse(sessionTransport, context);
	}

	private void prepareForReuse(final SessionTransport prepared, final AllocationContext context) {
		try (CancellationRegistration ignored = registerAbort(prepared, context)) {
			if (canContinue(context) && !prepared.getTransport().isConnected() && canContinue(context)) {
				connectTransport(prepared.getTransport(), context);
			}
			checkCancellation(context);
		}
	}

	private static CancellationRegistration registerAbort(final SessionTransport prepared, final AllocationContext context) {
		if (context == null || !prepared.getAbortAction().isPresent()) {
			return () -> { };
		}
		return context.onCancellation(prepared.getAbortAction().get());
	}

	private void connectTransport(final Transport transport, final AllocationContext context) {
		if (!canContinue(context)) {
			return;
		}
		final String oauth2Token = tokenSource.resolve(session);
		if (!canContinue(context)) {
			return;
		}
		LOGGER.trace("opening transport connection...");
		final TransportConnectionObserver.Attempt observation = startObservation(transport, context);
		// The observer can outlast the claim. Leave disposal and the caller's stop reason
		// with the same owners as a stop during credential lookup.
		if (context != null && reportAbandonment(observation, context)) {
			return;
		}
		try {
			if (oauth2Token != null) {
				// The selected provider resolves its username normally; only the refreshed token is explicit.
				transport.connect(null, oauth2Token);
			} else {
				transport.connect();
			}
		} catch (MessagingException failure) {
			reportConnectionFailure(observation, failure, context);
			throw new SmtpConnectionException(failure);
		} catch (Throwable failure) {
			reportConnectionFailure(observation, failure, context);
			throw TransportHandlingException.propagate("SMTP provider failed during connection setup", failure);
		}
		if (!reportAbandonment(observation, context)) {
			notifyObservation(observation::connected);
		}
	}

	private static void reportConnectionFailure(final TransportConnectionObserver.Attempt observation, final Throwable failure,
			final AllocationContext context) {
		if (!reportAbandonment(observation, context)) {
			notifyObservation(() -> observation.failed(failure));
		}
	}

	private static boolean reportAbandonment(final TransportConnectionObserver.Attempt observation, final AllocationContext context) {
		final boolean interrupted = Thread.currentThread().isInterrupted();
		if (!interrupted && (context == null || !context.isCancellationRequested() && !context.isTimedOut())) {
			return false;
		}
		try {
			notifyObservation(observation::abandoned);
		} finally {
			// A callback can consume the interrupt. The controlled claim still needs it
			// at handoff to discard the transport and report InterruptedException.
			if (interrupted && context != null) {
				Thread.currentThread().interrupt();
			}
		}
		return true;
	}

	private TransportConnectionObserver.Attempt startObservation(final Transport transport, final AllocationContext context) {
		try {
			return requireNonNull(connectionObserver.connectionStarting(session, transport, context), "connection observation");
		} catch (Exception failure) {
			LOGGER.warn("Connection observation could not start; leaving the connection result unchanged", failure);
			return TransportConnectionObserver.Attempt.NONE;
		}
	}

	private static void notifyObservation(final Runnable notification) {
		try {
			notification.run();
		} catch (Exception failure) {
			LOGGER.warn("Connection observation failed; leaving the connection result unchanged", failure);
		}
	}

	private static boolean canContinue(final AllocationContext context) {
		checkCancellation(context);
		// Returning the prepared object lets the generic pool discard it and retain its normal timeout result.
		return context == null || !context.isTimedOut();
	}

	private static void checkCancellation(final AllocationContext context) {
		if (context != null) {
			context.throwIfCancellationRequested();
		}
	}

	private static void closeAfterFailedPreparation(final Transport transport, final Throwable primaryFailure) {
		try {
			transport.close();
		} catch (Throwable cleanupFailure) {
			if (cleanupFailure != primaryFailure) {
				primaryFailure.addSuppressed(cleanupFailure);
			}
		}
	}

	@Override
	public void deallocate(final SessionTransport sessionTransport) {
		LOGGER.trace("closing transport...");
		try {
			sessionTransport.getTransport().close();
		} catch (MessagingException failure) {
			throw new TransportHandlingException("Error while disposing the SMTP transport", failure);
		}
	}
}
