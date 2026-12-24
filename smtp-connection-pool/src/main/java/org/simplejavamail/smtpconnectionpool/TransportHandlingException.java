package org.simplejavamail.smtpconnectionpool;

@SuppressWarnings("WeakerAccess")
public class TransportHandlingException extends RuntimeException {
	/** Preserves the generated serial form of the published 3.1.0 class. */
	private static final long serialVersionUID = 3444648245448996656L;

	TransportHandlingException(String msg, Throwable cause) {
		super(msg, cause);
	}

	/** Preserve ordinary failures. Callbacks in other JVM languages can also throw undeclared exceptions. */
	static RuntimeException propagate(final String operation, final Throwable failure) {
		if (failure instanceof Error) {
			throw (Error) failure;
		}
		return failure instanceof RuntimeException ? (RuntimeException) failure : new TransportHandlingException(operation, failure);
	}
}
