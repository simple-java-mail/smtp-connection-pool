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
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.ValueSource;

import java.util.Properties;
import java.util.stream.Stream;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static java.util.concurrent.TimeUnit.MILLISECONDS;
import static java.util.concurrent.TimeUnit.NANOSECONDS;
import static java.util.concurrent.TimeUnit.SECONDS;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.clearInvocations;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.spy;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class SmtpTransportSelectionTest {

    @Test
    void aDispatcherCanDeferWhenTheRelayIsBusyAndStillSeeSetupTimeouts() throws Exception {
        final Session session = registerSession();
        final AtomicInteger waits = new AtomicInteger();
        final ClaimOptions options = ClaimOptions.withTimeout(3, SECONDS).onCapacityWait(waits::incrementAndGet);
        final ClaimOptions expired = ClaimOptions.withTimeout(0, SECONDS);
        final SmtpTransportSelection selected = pool.trySelectTransportFromCluster("cluster", options).get();
        assertSame(session, selected.getSession());
        assertEquals(0, creations.get());
        try (SmtpTransportLease held = selected.tryClaimTransport(options).get()) {
            assertSame(session, held.getSession());
            assertFalse(pool.trySelectTransportFromCluster("cluster", options).isPresent());
            assertFalse(selected.tryClaimTransportWithContext(options.start()).isPresent());
            assertThrows(java.util.concurrent.TimeoutException.class, () -> selected.tryClaimTransport(expired));
            assertThrows(java.util.concurrent.TimeoutException.class, () -> pool.trySelectTransportFromCluster("cluster", expired));
            assertEquals(0, waits.get());
        }
        assertTrue(selected.awaitCapacity(options));
        assertFalse(pool.trySelectTransportFromCluster("cluster", options, ignored -> false).isPresent());
        try (SmtpTransportLease next = selected.tryClaimTransport(options).get()) {
            assertSame(session, next.getSession());
        }
        assertEquals(1, creations.get());
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void stoppedSelectionCannotReportBusyOrDiscardAnIdleConnection(final boolean full) throws Exception {
        registerSession();
        final SmtpTransportSelection selected = pool.selectTransportFromCluster("cluster");
        final SmtpTransportLease held = selected.claimTransport();
        final Transport original = held.getTransport();
        final ClaimControl cancel = new ClaimControl();
        final AllocationContext budget = controlledBudget(cancel);
        doReturn(false).when(budget).isTimedOut();
        final AtomicBoolean claiming = new AtomicBoolean();
        // Stop between the generic claim's initial check and its lock handoff.
        doAnswer(call -> {
            claiming.set(true);
            return call.callRealMethod();
        }).when(budget).onCancellation(any());
        doAnswer(call -> {
            final long left = (long) call.callRealMethod();
            if (claiming.get()) {
                cancel.requestCancellation();
            }
            return left;
        }).when(budget).getRemainingTime(NANOSECONDS);
        try {
            if (!full) {
                held.release();
            }
            assertThrows(CancellationException.class, () -> selected.tryClaimTransportWithContext(budget));
        } finally {
            if (held.isActive()) {
                held.release();
            }
        }
        try (SmtpTransportLease next = selected.claimTransport()) {
            assertSame(original, next.getTransport());
        }
    }

    private static AllocationContext controlledBudget(final ClaimControl cancel) {
        final AllocationContext budget = spy(ClaimOptions.withTimeout(5, SECONDS).withClaimControl(cancel).start());
        doReturn(budget).when(budget).limitedTo(any());
        return budget;
    }

    static Stream<Arguments> stops() {
        return Stream.of(CancellationException.class, TimeoutException.class, InterruptedException.class)
                .flatMap(stop -> Stream.of(Arguments.of(false, false, stop), Arguments.of(false, true, stop),
                        Arguments.of(true, false, stop), Arguments.of(true, true, stop)));
    }

    @ParameterizedTest
    @MethodSource("stops")
    void observerCanStopAFreshConnectionOrReconnect(final boolean reconnect, final boolean token,
                                                     final Class<? extends Exception> expected) throws Exception {
        final ClaimControl cancel = new ClaimControl();
        final AllocationContext budget = controlledBudget(cancel);
        final AtomicBoolean stopping = new AtomicBoolean();
        final TransportConnectionObserver.Attempt observation = mock(TransportConnectionObserver.Attempt.class);
        final SmtpClusterConfig<String> config = SmtpClaimCancellationTest.configuration(false);
        config.withTransportConnectionObserver(new TransportConnectionObserver() {
            @Override
            public Attempt connectionStarting(final Session session, final Transport transport, final AllocationContext context) {
                if (!stopping.get()) {
                    return Attempt.NONE;
                }
                if (expected == TimeoutException.class) {
                    doReturn(true).when(budget).isTimedOut();
                } else if (expected == InterruptedException.class) {
                    Thread.currentThread().interrupt();
                } else {
                    cancel.requestCancellation();
                }
                return observation;
            }
        });

        final SmtpConnectionPoolClustered<String> cluster = new SmtpConnectionPoolClustered<>(config);
        final Session session = mock(Session.class);
        final Transport transport = mock(Transport.class);
        final Properties properties = new Properties();
        if (token) {
            properties.setProperty(SmtpConnectionPool.OAUTH2_TOKEN_PROPERTY, "test");
        }
        when(session.getProperties()).thenReturn(properties);
        when(session.getTransport()).thenReturn(transport);
        try {
            cluster.registerResourcePool(new ResourceClusterAndPoolKey<>("test", session));
            final SmtpTransportSelection selected = cluster.selectTransportFromCluster("test");
            if (reconnect) {
                // isConnected() stays false, so reuse requires a second connect.
                selected.claimTransport().release();
                if (token) {
                    verify(transport).connect(null, "test");
                } else {
                    verify(transport).connect();
                }
                clearInvocations(transport);
            }
            stopping.set(true);
            assertThrows(expected, () -> selected.tryClaimTransportWithContext(budget));
            verify(observation).abandoned();
            verify(observation, never()).connected();
            verify(observation, never()).failed(any());
            verify(transport, never()).connect();
            verify(transport, never()).connect(any(), any());
            verify(transport).close();
            assertTrue(selected.hasCapacity());
        } finally {
            cluster.shutDown().get(5, SECONDS);
        }
    }

    static Stream<Arguments> interruptedNotifications() {
        return Stream.of(false, true).flatMap(reconnect -> Stream.of(false, true).flatMap(token ->
                Stream.of(false, true).flatMap(afterConnect -> Stream.of(false, true)
                        .map(throwAfterWait -> Arguments.of(reconnect, token, afterConnect, throwAfterWait)))));
    }

    @ParameterizedTest
    @MethodSource("interruptedNotifications")
    void abandoningSetupIsFinalEvenIfTheObserverClearsTheInterrupt(final boolean reconnect, final boolean token,
            final boolean afterConnect, final boolean throwAfterWait) throws Exception {
        final Session session = mock(Session.class);
        final Transport transport = mock(Transport.class);
        final Transport replacement = mock(Transport.class);
        final Properties properties = new Properties();
        if (token) {
            properties.setProperty(SmtpConnectionPool.OAUTH2_TOKEN_PROPERTY, "test");
        }
        when(session.getProperties()).thenReturn(properties);
        when(session.getTransport()).thenReturn(transport, replacement);

        final AtomicBoolean stopping = new AtomicBoolean();
        final TransportConnectionObserver.Attempt observation = mock(TransportConnectionObserver.Attempt.class);
        final AtomicInteger consumed = new AtomicInteger();
        doAnswer(call -> {
            try {
                new CountDownLatch(0).await();
            } catch (InterruptedException stopped) {
                consumed.incrementAndGet();
            }
            if (throwAfterWait) {
                throw new IllegalStateException("observation failed");
            }
            return null;
        }).when(observation).abandoned();
        final SmtpClusterConfig<String> config = SmtpClaimCancellationTest.configuration(false);
        config.withTransportConnectionObserver(new TransportConnectionObserver() {
            @Override
            public Attempt connectionStarting(final Session selected, final Transport connection, final AllocationContext context) {
                if (!stopping.get()) {
                    return Attempt.NONE;
                }
                if (!afterConnect) {
                    Thread.currentThread().interrupt();
                }
                return observation;
            }
        });
        final SmtpConnectionPoolClustered<String> cluster = new SmtpConnectionPoolClustered<>(config);
        try {
            cluster.registerResourcePool(new ResourceClusterAndPoolKey<>("test", session));
            final SmtpTransportSelection selected = cluster.selectTransportFromCluster("test");
            if (reconnect) {
                selected.claimTransport().release();
                clearInvocations(transport);
            }
            if (afterConnect) {
                final Transport provider = doAnswer(call -> {
                    Thread.currentThread().interrupt();
                    return null;
                }).when(transport);
                if (token) {
                    provider.connect(null, "test");
                } else {
                    provider.connect();
                }
            }
            stopping.set(true);
            assertThrows(InterruptedException.class, () -> selected.tryClaimTransport(ClaimOptions.withTimeout(5, SECONDS))
                    .ifPresent(SmtpTransportLease::release));
            assertEquals(1, consumed.get());
            verify(observation).abandoned();
            verify(observation, never()).connected();
            verify(observation, never()).failed(any());
            verify(transport, org.mockito.Mockito.times(afterConnect && !token ? 1 : 0)).connect();
            verify(transport, org.mockito.Mockito.times(afterConnect && token ? 1 : 0)).connect(null, "test");
            verify(transport).close();
            stopping.set(false);
            try (SmtpTransportLease next = selected.claimTransport(ClaimOptions.withTimeout(5, SECONDS))) {
                assertSame(replacement, next.getTransport());
            }
        } finally {
            Thread.interrupted();
            cluster.shutDown().get(5, SECONDS);
        }
    }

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
        assertTrue(selected.isCurrent());
        pool.shutdownPool(second).get(5, SECONDS);
        pool.registerResourcePool(new ResourceClusterAndPoolKey<>("cluster", second));
        assertFalse(selected.isCurrent());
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
            assertTrue(pool.hasCapacity("cluster"));
            assertEquals(0, creations.get());
            final SmtpTransportSelection pinned = pool.selectTransportFromCluster("cluster");
            assertSame(first, pinned.getSession());
            try (SmtpTransportLease held = pinned.claimTransport()) {
                assertFalse(pinned.hasCapacity());
                assertTrue(pool.hasCapacity("cluster"));
                assertSame(second, pool.selectTransportFromCluster("cluster").getSession());
                assertSame(second, pool.selectTransportFromCluster("cluster").getSession());
                assertEquals(1, creations.get());
            }
            assertTrue(pinned.hasCapacity());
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
