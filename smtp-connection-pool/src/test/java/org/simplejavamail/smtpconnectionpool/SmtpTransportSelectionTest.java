package org.simplejavamail.smtpconnectionpool;

import jakarta.mail.Session;
import org.bbottema.clusteredobjectpool.core.api.ResourceKey.ResourceClusterAndPoolKey;
import org.bbottema.genericobjectpool.ClaimControl;
import org.bbottema.genericobjectpool.ClaimOptions;
import org.bbottema.genericobjectpool.AllocationContext;
import org.bbottema.genericobjectpool.util.Timeout;
import jakarta.mail.Transport;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.util.Properties;
import java.util.concurrent.CancellationException;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static java.util.concurrent.TimeUnit.MILLISECONDS;
import static java.util.concurrent.TimeUnit.SECONDS;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class SmtpTransportSelectionTest {

    @Test
    void zeroClusterWaitStillAllowsOneConnectionAttemptAndImmediateReuse() throws Exception {
        final SmtpClusterConfig<String> config = SmtpClaimCancellationTest.configuration(true);
        config.getConfigBuilder().claimTimeout(new Timeout(0, SECONDS));
        final SmtpConnectionPoolClustered<String> immediate = new SmtpConnectionPoolClustered<>(config);
        final AtomicInteger waits = new AtomicInteger();
        final ClaimOptions options = ClaimOptions.withTimeout(2, SECONDS).onCapacityWait(waits::incrementAndGet);
        try {
            final Session session = registerSession(immediate);
            final SmtpTransportSelection selected = immediate.selectTransportFromCluster("cluster", options);
            try (SmtpTransportLease held = selected.claimTransportWithContext(options.start())) {
                assertSame(session, held.getSession());
                assertThrows(IllegalStateException.class, () -> selected.claimTransport(options));
                final String timeout = "Timed out waiting for an available SMTP transport during destination selection. No connection was borrowed.";
                assertEquals(timeout, assertThrows(IllegalStateException.class,
                        () -> immediate.selectTransportFromCluster("cluster", options)).getMessage());
                assertEquals(timeout, assertThrows(IllegalStateException.class,
                        () -> immediate.selectTransportCandidates("cluster", options)).getMessage());
                assertThrows(IllegalStateException.class, () -> immediate.claimTransportFromCluster("cluster", options));
                assertEquals(0, waits.get());
            }
            try (SmtpTransportLease reused = immediate.claimTransportFromCluster("cluster", options)) {
                assertSame(session, reused.getSession());
            }
            assertEquals(1, creations.get());
        } finally {
            immediate.shutDown().get(5, SECONDS);
        }
    }

    @Test
    void selectOnePermittedSessionAndRejectAStaleRegistration() throws Exception {
        final Session first = registerSession();
        final Session second = registerSession();
        final ClaimOptions options = ClaimOptions.withTimeout(1, SECONDS);
        final SmtpTransportSelection selected = pool.selectTransportFromCluster("cluster", options, session -> session != first);
        assertSame(second, selected.getSession());
        assertEquals(true, selected.isCurrent());
        pool.shutdownPool(second).get(5, SECONDS);
        pool.registerResourcePool(new ResourceClusterAndPoolKey<>("cluster", second));
        assertEquals(false, selected.isCurrent());
        assertThrows(IllegalStateException.class, () -> pool.selectTransportFromCluster("cluster", options, session -> false));
        assertEquals(0, creations.get());
    }

    @Test
    void startedContextReachesPhysicalSetupWithTheSameIdentity() throws Exception {
        final AtomicReference<AllocationContext> observed = new AtomicReference<>();
        final SmtpClusterConfig<String> configuration = SmtpClaimCancellationTest.configuration(true);
        configuration.withTransportConnectionObserver(new TransportConnectionObserver() {
            @Override public Attempt connectionStarting(final Session session, final Transport transport, final AllocationContext context) {
                observed.set(context);
                return Attempt.NONE;
            }
        });
        final SmtpConnectionPoolClustered<String> observedPool = new SmtpConnectionPoolClustered<>(configuration);
        final Session session = mock(Session.class);
        when(session.getProperties()).thenReturn(new Properties());
        final Transport transport = new AbortableTestTransport(session);
        when(session.getTransport()).thenReturn(transport);
        final AllocationContext context = ClaimOptions.withoutTimeout().start();
        try {
            observedPool.registerResourcePool(new ResourceClusterAndPoolKey<>("observed", session));
            try (SmtpTransportLease lease = observedPool.selectTransportFromCluster("observed").claimTransportWithContext(context)) {
                assertSame(session, lease.getSession());
                assertSame(context.getClaimIdentity(), observed.get().getClaimIdentity());
            }
        } finally {
            observedPool.shutDown().get(5, SECONDS);
        }
    }

    private final SmtpConnectionPoolClustered<String> pool = new SmtpConnectionPoolClustered<>(SmtpClaimCancellationTest.configuration(true));
    private final AtomicInteger creations = new AtomicInteger();

    @AfterEach
    void close() throws Exception {
        pool.shutDown().get(5, SECONDS);
    }

    @Test
    void capacityObservationNeverConnectsOrAdvancesSelection() throws Exception {
        final Session first = registerSession();
        final Session second = registerSession();
        final AtomicInteger signals = new AtomicInteger();
        try (AutoCloseable ignored = pool.onCapacityChange("cluster", signals::incrementAndGet)) {
            assertEquals(true, pool.hasCapacity("cluster"));
            assertEquals(0, creations.get());
            final SmtpTransportSelection pinned = pool.selectTransportFromCluster("cluster");
            assertSame(first, pinned.getSession());
            try (SmtpTransportLease held = pinned.claimTransport()) {
                assertEquals(false, pinned.hasCapacity());
                assertEquals(true, pool.hasCapacity("cluster"));
                assertSame(second, pool.selectTransportFromCluster("cluster").getSession());
                assertSame(second, pool.selectTransportFromCluster("cluster").getSession());
                assertEquals(1, creations.get());
            }
            assertEquals(true, pinned.hasCapacity());
            assertEquals(1, signals.get());
        }
    }

    @Test
    void selectsSessionsWithoutCreatingTransportsAndClaimsInAnyOrder() throws Exception {
        final Session first = registerSession();
        final Session second = registerSession();
        final SmtpTransportSelection one = pool.selectTransportFromCluster("cluster");
        final SmtpTransportSelection two = pool.selectTransportFromCluster("cluster", ClaimOptions.withoutTimeout());
        assertSame(first, one.getSession());
        assertSame(second, two.getSession());
        assertEquals(0, creations.get());
        try (SmtpTransportLease lease = two.claimTransport(ClaimOptions.withoutTimeout())) {
            assertSame(second, lease.getSession());
        }
        try (SmtpTransportLease lease = one.claimTransport()) {
            assertSame(first, lease.getSession());
        }
        assertSame(first, pool.selectTransportFromCluster("cluster").getSession());
        assertEquals(2, creations.get());
    }

    @Test
    void cancellationAndTimeoutDoNotPoisonTheSelectionOrReplaceALease() throws Exception {
        final Session session = registerSession();
        final SmtpTransportSelection selected = pool.selectTransport(new ResourceClusterAndPoolKey<>("cluster", session));
        final ClaimControl control = new ClaimControl();
        control.requestCancellation();
        final ClaimOptions cancelled = ClaimOptions.withoutTimeout().withClaimControl(control);
        assertThrows(CancellationException.class, () -> selected.claimTransport(cancelled));
        assertThrows(CancellationException.class, () -> selected.claimTransportWithContext(cancelled.start()));
        assertThrows(IllegalStateException.class, () -> selected.claimTransportWithContext(ClaimOptions.withTimeout(0, SECONDS).start()));
        assertThrows(CancellationException.class, () -> pool.selectTransportFromCluster("cluster", cancelled));
        assertEquals(0, creations.get());
        final SmtpTransportLease held = selected.claimTransport();
        try {
            assertThrows(IllegalStateException.class, () -> selected.claimTransport(ClaimOptions.withTimeout(20, MILLISECONDS)));
        } finally {
            held.release();
        }
        try (SmtpTransportLease reused = selected.claimTransport()) {
            assertSame(held.getTransport(), reused.getTransport());
            assertNotSame(held, reused);
        }
        assertEquals(1, creations.get());
    }

    @Test
    void retiredSelectionCannotClaimFromReplacementRegistration() throws Exception {
        final Session session = registerSession();
        final ResourceClusterAndPoolKey<String, Session> key = new ResourceClusterAndPoolKey<>("cluster", session);
        final SmtpTransportSelection old = pool.selectTransport(key, ClaimOptions.withoutTimeout());
        pool.shutdownPool(session).get(5, SECONDS);
        pool.registerResourcePool(key);
        assertThrows(IllegalStateException.class, old::claimTransport);
        assertThrows(IllegalStateException.class, () -> old.claimTransportWithContext(ClaimOptions.withoutTimeout().start()));
        assertEquals(0, creations.get());
        try (SmtpTransportLease current = pool.selectTransport(key).claimTransport()) {
            assertSame(session, current.getSession());
        }
    }

    @Test
    void absentAndTimedOutSelectionsDoNotRegisterOrCreateTransports() {
        final Session session = Session.getInstance(new Properties());
        assertThrows(IllegalStateException.class, () -> pool.selectTransport(new ResourceClusterAndPoolKey<>("missing", session)));
        assertThrows(IllegalStateException.class, () -> pool.selectTransportFromCluster("missing", ClaimOptions.withTimeout(0, SECONDS)));
        assertEquals(0, creations.get());
        assertEquals(0, pool.countLiveResources());
    }

    private Session registerSession() throws Exception {
        return registerSession(pool);
    }

    private Session registerSession(final SmtpConnectionPoolClustered<String> cluster) throws Exception {
        final Session session = mock(Session.class);
        when(session.getProperties()).thenReturn(new Properties());
        when(session.getTransport()).thenAnswer(ignored -> {
            creations.incrementAndGet();
            return new AbortableTestTransport(session);
        });
        cluster.registerResourcePool(new ResourceClusterAndPoolKey<>("cluster", session));
        return session;
    }
}
