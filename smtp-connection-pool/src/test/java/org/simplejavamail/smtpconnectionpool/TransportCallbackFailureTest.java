package org.simplejavamail.smtpconnectionpool;

import jakarta.mail.Session;
import jakarta.mail.Transport;
import org.bbottema.genericobjectpool.PoolableObject;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.util.Optional;
import java.util.Properties;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class TransportCallbackFailureTest {
    private final IOException failure = new IOException("provider callback failed");

    @Test
    void failedTokenLookupClosesTheNewTransportAndRetainsBothCauses() throws Exception {
        final Session session = mock(Session.class);
        final Transport transport = mock(Transport.class);
        final IOException closeFailure = new IOException("close also failed");
        when(session.getTransport()).thenReturn(transport);
        when(session.getProperties()).thenReturn(new Properties());
        doAnswer(call -> { throw closeFailure; }).when(transport).close();
        final TransportAllocator allocator = new TransportAllocator(session, ignored -> Optional.empty(),
                TransportConnectionObserver.NONE, OAuth2TokenSource.explicit(() -> {
                    throw unchecked(failure);
                }));
        final TransportHandlingException caught = assertThrows(TransportHandlingException.class, allocator::allocate);
        assertSame(failure, caught.getCause());
        assertArrayEquals(new Throwable[]{closeFailure}, caught.getSuppressed());
        verify(transport).close();
    }

    @Test
    void failingAbortFactoryCannotOrphanTheTransport() throws Exception {
        final Session session = mock(Session.class);
        final Transport transport = mock(Transport.class);
        when(session.getTransport()).thenReturn(transport);
        final TransportAllocator allocator = new TransportAllocator(session, ignored -> { throw unchecked(failure); });
        assertSame(failure, assertThrows(TransportHandlingException.class, allocator::allocate).getCause());
        verify(transport).close();
    }

    @Test
    @SuppressWarnings("unchecked")
    void anAbortThatThrowsStillDisposesTheLeaseOnce() {
        final PoolableObject<SessionTransport> poolObject = mock(PoolableObject.class);
        when(poolObject.getAllocatedObject()).thenReturn(new SessionTransport(mock(Session.class), mock(Transport.class),
                Optional.of(() -> { throw unchecked(failure); })));
        final SmtpTransportLease lease = new SmtpTransportLease(poolObject);
        assertSame(failure, assertThrows(TransportHandlingException.class, () -> lease.getCancellation().get().request()).getCause());
        assertFalse(lease.release());
        assertFalse(lease.getCancellation().get().request());
        verify(poolObject).invalidate();
    }

    // Equivalent to throwing a checked exception from a JVM language without Java's throws restrictions.
    @SuppressWarnings("unchecked")
    private static <E extends Throwable> RuntimeException unchecked(final IOException problem) throws E {
        throw (E) problem;
    }
}
