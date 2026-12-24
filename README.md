[![APACHE v2 License](https://img.shields.io/badge/license-apachev2-blue.svg?style=flat)](LICENSE-2.0.txt)
[![Latest Release](https://img.shields.io/maven-central/v/org.simplejavamail/smtp-connection-pool.svg?style=flat)](https://central.sonatype.com/artifact/org.simplejavamail/smtp-connection-pool)
[![Javadocs](https://www.javadoc.io/badge/org.simplejavamail/smtp-connection-pool.svg)](https://www.javadoc.io/doc/org.simplejavamail/smtp-connection-pool)
[![Codacy](https://img.shields.io/codacy/grade/dd513d3737cd4f82bfbabe01558c4878.svg?style=flat)](https://app.codacy.com/gh/simple-java-mail/smtp-connection-pool)

# smtp-connection-pool

`smtp-connection-pool` keeps Jakarta Mail `Transport` connections open and leases each physical connection exclusively to one caller at a time. It supports lazy or eager allocation, bounded waiting, expiration, and clusters of SMTP servers.

It does not build messages or decide how SMTP works. The selected Jakarta Mail provider still owns authentication, TLS, EHLO, PIPELINING, CHUNKING, response parsing, and the actual send.

Version `4.0.0` expands the project beyond its direct API with optional Jakarta Mail and Camel integrations. Existing users can keep the same `org.simplejavamail:smtp-connection-pool` dependency and direct API.

## Start here: executable demos

The best introduction is the non-published [demo project](smtp-connection-pool-demo/README.md). Every example runs against a real dummy SMTP server on a random port and asserts message delivery, physical connection reuse, and clean shutdown.

| Runnable example | Integration shown | Verified result |
| --- | --- | --- |
| [DirectPoolDemo](smtp-connection-pool-demo/src/main/java/org/simplejavamail/smtpconnectionpool/demo/DirectPoolDemo.java) | Direct leases, release, forced failure, invalidation, and recovery | 3 messages over 1 connection; then replacement after a dropped connection |
| [SimpleJavaMailDemo](smtp-connection-pool-demo/src/main/java/org/simplejavamail/smtpconnectionpool/demo/SimpleJavaMailDemo.java) | Simple Java Mail as a higher-level library built directly on the pool | 3 messages over 1 connection |
| [BatchModuleDemo](smtp-connection-pool-demo/src/main/java/org/simplejavamail/smtpconnectionpool/demo/BatchModuleDemo.java) | Standalone Simple Java Mail batch callbacks over caller-created Jakarta Mail messages | 3 messages over 1 connection |
| [JakartaMailDemo](smtp-connection-pool-demo/src/main/java/org/simplejavamail/smtpconnectionpool/demo/JakartaMailDemo.java) | Plain Jakarta Mail with `smtppool` | 3 messages over 1 connection |
| [SpringDemo](smtp-connection-pool-demo/src/main/java/org/simplejavamail/smtpconnectionpool/demo/SpringDemo.java) | Spring `JavaMailSenderImpl` with `smtppool` | 3 messages over 1 connection |
| [CamelDemo](smtp-connection-pool-demo/src/main/java/org/simplejavamail/smtpconnectionpool/demo/CamelDemo.java) | Camel with the separate `smtppool:` adapter | 3 messages over 1 connection |

Run the complete executable suite with JDK 21:

```shell
mvn -pl smtp-connection-pool-demo -am test
```

Or run `DemoLauncher` or any individual demo directly from IntelliJ. The demo is built and tested with the rest of the project, but is deliberately excluded from Maven Central. `BatchModuleDemo` uses the supported standalone path-2 API published in Simple Java Mail 9.3.0 through [#698](https://github.com/bbottema/simple-java-mail/issues/698).

## Choose one orchestration owner

Start by deciding whether you need a pool at all. Then choose the one layer that should own it:

| Option | Best when | Orchestration owner | Lease handling | Pooling/clustering |
| --- | --- | --- | --- | --- |
| No pool: `withOpenConnection` / simple batch | One sequential unit of work | Application / Simple Java Mail | Not applicable | No |
| Simple Java Mail `Mailer` + `batch-module` | Using `EmailBuilder` and `Mailer` | Simple Java Mail | Automatic | Yes |
| Standalone `batch-module` facade | Creating `MimeMessage` objects while wanting managed callbacks and futures | Batch facade | Automatic | Yes |
| Direct `smtp-connection-pool` | Needing exact claim, failure, and shutdown control | Application | Explicit lease | Yes |
| Jakarta `smtppool` provider | Plain Jakarta Mail or Spring owns `Transport` calls | Provider | Mapped to `connect` / `close` | Yes |
| Camel `smtppool:` adapter | Camel owns endpoints and component lifecycle | Camel adapter / provider | Automatic | Yes |

> **Exactly one component owns the physical connection pool. Never place `batch-module` or a direct pool around an `smtppool` transport.**

The complete chooser, ownership model, and examples live in Simple Java Mail's [SMTP connection pooling and batch orchestration guide](https://www.simplejavamail.org/smtp-connection-pooling.html).

The pooled choices reduce to three integration paths, not three abstraction levels inside this repository.

| Path | Choose it when | Who manages the pool | Status |
| --- | --- | --- | --- |
| **1. Use the pool directly** | Your application or a higher-level library needs clustering, explicit leases, and complete failure/shutdown control. Simple Java Mail itself belongs here. | Your application or library | Available; explicit `SmtpTransportLease` is available since 4.0.0 |
| **2. Use Simple Java Mail's `batch-module` directly** | You create Jakarta Mail messages yourself but want Simple Java Mail's asynchronous batch engine and a safe callback API without adopting `EmailBuilder` and `Mailer`. | Simple Java Mail's batch API | Available since Simple Java Mail 9.3.0 through [#698](https://github.com/bbottema/simple-java-mail/issues/698) |
| **3. Use it as a Jakarta Mail `Transport`** | Plain Jakarta Mail, Spring, or Camel already obtains and closes `Transport` instances. | `PooledTransport` | Available since 4.0.0 through [#10](https://github.com/simple-java-mail/smtp-connection-pool/issues/10) |

Simple Java Mail stays on path 1 internally. Path 2 is a narrower public API over part of its batch engine. Path 3 presents the pool as a normal Jakarta Mail transport protocol.

The architecture, ownership rules, and five flow diagrams are in [PRODUCT-VISION.md](PRODUCT-VISION.md).

## Artifacts

All three published modules are released together at one version. Maven Central also receives the shared `smtp-connection-pool-parent` POM required by Maven; it is build metadata, not a fourth application dependency.

| Artifact | Purpose | Java |
| --- | --- | --- |
| `org.simplejavamail:smtp-connection-pool` | Direct and clustered pool APIs plus `SmtpTransportLease` | 8+ |
| `org.simplejavamail:smtp-connection-pool-jakarta-provider` | Discoverable `smtppool` Jakarta Mail provider and Session-scoped lifecycle registry | 8+ |
| `org.simplejavamail:smtp-connection-pool-camel` | Optional Camel Mail selection adapter; pooling remains in the provider module | 17+ (Camel 4.22) |

### JPMS module names

Starting with 4.0.1, every published JAR declares a stable `Automatic-Module-Name`:

| Artifact | Module name |
| --- | --- |
| `smtp-connection-pool` | `org.simplejavamail.smtpconnectionpool` |
| `smtp-connection-pool-jakarta-provider` | `org.simplejavamail.smtpconnectionpool.jakarta` |
| `smtp-connection-pool-camel` | `org.simplejavamail.smtpconnectionpool.camel` |

The transitive object-pool chain is stable as well: `generic-object-pool` declares
`org.bbottema.genericobjectpool`, and `clustered-object-pool` declares
`org.bbottema.clusteredobjectpool`. The build inspects every packaged manifest and compiles a real
module-path consumer requiring all five names.

The repository also contains `smtp-connection-pool-demo`. It is an example project tested with every build, not a fourth published module, and is explicitly excluded from Maven Central.

The provider module lets Jakarta Mail, Spring, and Camel obtain pooled `Transport` instances; it does not speak SMTP itself. Applications still supply Angus Mail or another compatible SMTP `Transport` provider. Each underlying `Transport` must represent one reusable physical connection—do not hide a second connection pool beneath this one.

## Path 1: use the pool directly

```xml
<dependency>
    <groupId>org.simplejavamail</groupId>
    <artifactId>smtp-connection-pool</artifactId>
    <version>5.2.0</version>
</dependency>
```

Create a Session normally, then claim one exclusive lease. The public `SmtpConnectionPool` object manages separate connection pools keyed by
Session; its constructor sets manager defaults without supplying a first Session. A claim or explicit registration identifies that Session's pool.
Closing an active lease releases it; invalidate it first when a failure makes the connection uncertain.

```java
SmtpConnectionPool pool = new SmtpConnectionPool(new SmtpClusterConfig<Session>());

try (SmtpTransportLease lease = pool.claimTransport(session)) {
    try {
        Session selectedSession = lease.getSession();
        Transport transport = lease.getTransport();
        transport.sendMessage(message, message.getAllRecipients());
    } catch (MessagingException | RuntimeException failure) {
        lease.invalidate();
        throw failure;
    }
}

// Application shutdown: wait until active leases return and connections close.
pool.shutDown().get();
```

`claimTransport` can block and throws `InterruptedException`. Preserve the thread's interruption policy. The default pool is lazy, has a maximum of four physical connections per Session, and makes an available transport eligible for expiration ten seconds after its last claim.

For partial-recipient failures, an advanced integration may release rather than invalidate only when the delegate is demonstrably still connected. Unknown failures should be treated conservatively.

### Stop a job that is waiting for a connection

Use the original `claimTransport(session)` unless the job needs cancellation or its own acquisition budget. For example,
a user stops an export while every SMTP connection is busy: the export should leave the queue without closing another
job's connection or shutting down the pool.

```java
ClaimControl control = new ClaimControl();
ClaimOptions options = ClaimOptions.withTimeout(30, TimeUnit.SECONDS)
    .withClaimControl(control);

// On the job's worker:
try (SmtpTransportLease lease = pool.claimTransport(session, options)) {
    // Send using this lease; invalidate it on an uncertain transport failure, as above.
}

// From the job's Stop handler, on another thread:
control.requestCancellation();
```

Both types come from `org.bbottema.genericobjectpool`. Creating a control does not request cancellation. A cancelled
claim throws `CancellationException`; budget expiry throws `IllegalStateException`, matching the original SMTP-pool
timeout result. Thread interruption remains `InterruptedException`. The same options work with clustered keyed and
load-balanced claims.

The budget starts before registration and selection, includes waiting and connection preparation, and is capped by a
positive cluster timeout. A zero cluster timeout tries once for a place, leaving the caller's budget available to open
or validate the connection. A total budget of `ClaimOptions.withTimeout(0, SECONDS)` expires before connection setup begins.
The deadline is cooperative. A running credential supplier, authenticator,
DNS lookup or unsupported provider operation must return before the claim can settle. Late transports are disposed,
not handed out. Keep provider connection/read/write timeouts configured as well.

Once a lease is handed out, its acquisition control no longer owns it. Retaining or requesting that control cannot revoke
the lease or affect its next borrower. The [stopped-job demo](smtp-connection-pool-demo/src/main/java/org/simplejavamail/smtpconnectionpool/demo/ClaimCancellationDemo.java)
runs this scenario against a local SMTP server and then reuses the same connection for a healthy send.

### Optional physical abort of an owned lease

Physical abort needs provider support. The pool has no built-in Angus abort adapter. An integration that owns a capable
physical provider can supply a `TransportCancellationSupport` through `SmtpClusterConfig.withTransportCancellationSupport(...)`.
Its `createAbortAction(transport)` is called before connect and returns `Optional<Runnable>`: empty for unsupported
transports, or a quick, thread-safe, latched abort action covering this transport's current and replacement sockets.
Configure this before building the pool; it replaces the allocator factory. The caller-owned Session is never modified.

```java
Optional<TransportCancellation> cancellation = lease.getCancellation();
if (cancellation.isPresent() && cancellation.get().request()) {
    // Observe the actual send/connect operation exiting, and then its cleanup:
    lease.getDisposalCompletion().toCompletableFuture().get();
}
```

An effective request atomically marks the lease unusable before invoking the provider. A racing `close()` cannot release
that connection as healthy, and an old lease's handle cannot abort a new borrower. An unsupported capability is absent,
not a successful no-op. This API does not mean a message was unsent: keep the actual sending operation's result, including
an accepted final reply that arrived before a late request.

Disposal acknowledgement is separate from operation completion and preserves cleanup failures. It may remain pending
after a healthy release until the physical object is eventually retired. Cancelling the returned stage cannot cancel the
pool's cleanup. A raw borrowed `Transport` does not let the pool infer when arbitrary caller code has stopped using it.

| Provider / route | Cancel pending pool waiting | Abort physical connect/send |
| --- | --- | --- |
| Angus plain SMTP | Yes, with claim options | Not built in; observed when the provider returns |
| Angus STARTTLS or implicit TLS | Yes, with claim options | Not built in; TLS/socket replacement needs a provider-owned hook |
| Angus HTTP/SOCKS proxy routing | Yes, with claim options | Not built in; routing and proxy authentication remain provider-owned |
| Custom provider with configured cancellation support | Yes | Only within that provider's documented capability; must cover replacement sockets |
| Unsupported custom provider | Yes | No; the optional lease capability is absent |
| Jakarta `smtppool`, Spring and Camel integration | Existing interruptible waiting | No per-send control property; existing provider ownership stays unchanged |

See [the Angus integration boundary](docs/transport-cancellation.md) for why `Transport.close()` is not an abort adapter.

### Clustered pools

```java
SmtpClusterConfig<UUID> config = new SmtpClusterConfig<>();
config.getConfigBuilder()
        .defaultCorePoolSize(0)
        .defaultMaxPoolSize(10)
        .loadBalancingStrategy(new RandomAccessLoadBalancing<>())
        .claimTimeout(new Timeout(30, SECONDS));

SmtpConnectionPoolClustered<UUID> pool = new SmtpConnectionPoolClustered<>(config);

ResourceClusterAndPoolKey<UUID, Session> server =
        new ResourceClusterAndPoolKey<>(clusterId, session);
try (SmtpTransportLease lease = pool.claimTransport(server)) {
    lease.getTransport().sendMessage(message, message.getAllRecipients());
}
```

Clusters and pools are created on demand. Use `registerResourceCluster` or `registerResourcePool` when a cluster or server needs different sizing, expiration, or load-balancing behavior.

### OAuth2 tokens

Bind a thread-safe token supplier to a Session's pool registration before the first claim. The allocator obtains a token
only when it opens or reconnects a physical transport; connected reuse does not call it again:

```java
SmtpConnectionPool pool = new SmtpConnectionPool(new SmtpClusterConfig<Session>());
ResourcePoolKey<Session> key = new ResourcePoolKey<>(session);
pool.registerResourcePool(key, tokenProvider::getAccessToken);
```

The supplier owns caching and refresh and must return a nonblank token. A throwing supplier or a null/blank result fails
preparation without falling back to another credential source. A fixed token can use a constant supplier. The explicit
overload accepts null to select ordinary Session authentication, even if old pool OAuth properties remain on the Session:

```java
pool.registerResourcePool(key, null);
```

Choose one registration for a key; the second example is an alternative, not a replacement operation on an active pool.
The same overloads are available on `SmtpConnectionPoolClustered`, using a `ResourceClusterAndPoolKey`, and alongside explicit
expiration/core/max settings. Each exact registration owns its authentication choice without changing Session properties.
Existing duplicate-registration behavior remains; changing credentials does not reauthenticate an already-connected transport.
After actual resource retirement the manager drops its registration state. A caller-held retired selection or lease can still
retain its old objects, but stale selections cannot make the pool invoke an old supplier or claim a replacement registration;
this API does not promise heap erasure.

Ordinary callers need no authentication argument. Existing registration overloads and implicit first claims retain legacy
property-based OAuth behavior, including `OAUTH2_TOKEN_PROPERTY` and `OAUTH2_TOKEN_PROVIDER_PROPERTY`. Explicit token-supplier
overloads ignore those properties. This permits integrations to keep caller entries untouched without reviving old credentials.

OAuth authentication keeps the selected Jakarta Mail provider's normal username resolution. An SMTP or STARTTLS connection
uses `mail.smtp.user`, while SMTPS uses `mail.smtps.user`; a value for an inactive protocol does not select another account.
Provider URL and mail-wide username fallbacks retain their ordinary meaning. The allocator passes only the current token
explicitly and does not rewrite the Session's username properties.

If a token supplier throws, the pool closes the transport it was preparing. The
`TransportHandlingException` keeps the supplier's failure as its cause, including checked
exceptions thrown by code in other JVM languages. A later claim can open a fresh connection.

## Path 2: Simple Java Mail `batch-module`

This path is deliberately delivered in Simple Java Mail, not in this repository. [Simple Java Mail #698](https://github.com/bbottema/simple-java-mail/issues/698) added a public callback API in Simple Java Mail 9.3.0 for applications that already create Jakarta Mail messages but want asynchronous execution, clustering, and safe release/invalidate handling without adopting the full `EmailBuilder`/`Mailer` API.

```xml
<dependency>
    <groupId>org.simplejavamail</groupId>
    <artifactId>batch-module</artifactId>
    <version>9.3.0</version>
</dependency>
```

```java
try (BatchTransportExecutor<String> batch =
             BatchTransportExecutor.<String>builder().build()) {
    batch.registerSession("outbound", session);
    batch.execute("outbound", (selectedSession, transport) -> {
        MimeMessage message = new MimeMessage(selectedSession);
        // populate recipients, subject, and content
        transport.sendMessage(message, message.getAllRecipients());
        return null;
    });
}
```

`BatchTransportExecutor` uses `SmtpTransportLease` internally and remains separate from `smtppool`. It releases after a successful callback, invalidates after an escaping failure, and owns only the default executor it creates. [BatchModuleDemo](smtp-connection-pool-demo/src/main/java/org/simplejavamail/smtpconnectionpool/demo/BatchModuleDemo.java) runs this exact path against a real dummy SMTP server.

## Path 3: use it as a Jakarta Mail `Transport`

Add the provider plus a physical Jakarta Mail implementation:

```xml
<dependency>
    <groupId>org.simplejavamail</groupId>
    <artifactId>smtp-connection-pool-jakarta-provider</artifactId>
    <version>5.2.0</version>
</dependency>
<dependency>
    <groupId>org.eclipse.angus</groupId>
    <artifactId>angus-mail</artifactId>
    <version>2.0.5</version>
</dependency>
```

The provider registers only `smtppool`; it never replaces or pretends to be `smtp` or `smtps`.

```java
Properties properties = new Properties();
properties.setProperty(SmtpPoolProperties.DELEGATE_PROTOCOL, "smtp"); // default
Session session = Session.getInstance(properties);

Transport transport = session.getTransport("smtppool");
transport.connect(host, port, username, password); // claims and connects if needed
try {
    transport.sendMessage(message, message.getAllRecipients());
} finally {
    transport.close(); // releases a healthy lease; invalidates an unhealthy one
}

Future<?> shutdown = SmtpPoolRegistry.shutdown(session); // graceful
shutdown.get();
```

Graceful shutdown stops new claims and waits for active leases. If a bounded wait expires, `shutdownNow(session)` invalidates active leases and returns the same completion handle, which completes only after physical `Transport.close()` calls finish. A Session can be reused only after that shutdown completes and `SmtpPoolRegistry.restart(session)` is called explicitly.

When credentials or OAuth tokens rotate for the same endpoint, a new credential-isolated pool becomes current and the superseded pool drains. Its retained credential material is cleared as soon as its last active lease finishes; inactive credential generations do not accumulate.

Spring uses the same provider by configuring `JavaMailSenderImpl` with protocol `smtppool`. Camel uses the separate adapter and `smtppool:` or `smtppools:` endpoint schemes:

```xml
<dependency>
    <groupId>org.simplejavamail</groupId>
    <artifactId>smtp-connection-pool-camel</artifactId>
    <version>5.2.0</version>
</dependency>
```

```java
to("smtppool://smtp.example.com:587"
        + "?username=user&password=secret&to=recipient@example.com");
```

See the [provider reference](smtp-connection-pool-jakarta-provider/README.md) and [Camel reference](smtp-connection-pool-camel/README.md) for configuration, programmatic delegate selection, credential rotation, and shutdown semantics.

## Build and verification

Build the complete project with JDK 21 and Maven. The original pool and Jakarta provider still run on Java 8; the Camel and demo modules require Java 17.

```shell
mvn clean verify
```

Verification runs all module tests, the real-server demo smoke tests, SpotBugs, Javadocs, and a checksum-pinned japicmp comparison with SMTP Connection Pool `5.1.0`. CircleCI also compiles and tests the original pool plus Jakarta provider on an actual JDK 8. Its JDK 21 release job versions and publishes all public modules together while leaving out the demo.

## Related custom transports

[Simple Java Mail #699](https://github.com/bbottema/simple-java-mail/issues/699) may produce a faster physical transport. If it implements Jakarta Mail's synchronous `Transport` contract with one reusable physical session per instance, it can be selected beneath these paths just like Angus. If it instead uses Simple Java Mail's `CustomMailer`, it owns its own lifecycle and must not be stacked on this pool.

## Current release

`5.2.0` (24 December 2026)

- [#43](https://github.com/simple-java-mail/smtp-connection-pool/issues/43) lets a dispatcher move to other work while a relay is busy. [Try immediate selection and borrowing](#keep-dispatching-while-a-relay-is-busy) and wait at a selected relay when that is useful.
- If cancellation, timeout or interruption wins during setup, the pool retires the transport before calling the provider. A failed abort still retires its lease.
- Uses [Clustered Object Pool 5.2.0](https://github.com/bbottema/clustered-object-pool/releases/tag/5.2.0) and [Generic Object Pool 2.9.0](https://github.com/bbottema/generic-object-pool/releases/tag/2.9.0). Core and the Jakarta provider retain Java 8 support. The Camel adapter requires Java 17.

See [the release history](RELEASE.txt) for earlier releases.

## Waiting for SMTP capacity

An outbox can wait for room before fetching the next message. An idle transport counts, and so does room to open
a connection. A pool that keeps zero connections warm can accept work immediately. The first send still has to connect.

```java
try (CapacitySubscription changes = pool.onCapacityChange(clusterKey, dispatcher::wakeUp)) {
    if (pool.hasCapacity(clusterKey)) {
        dispatcher.wakeUp();
    }
    dispatcher.runUntilStopped();
}
```

Keep the wake-up function quick and recheck when your dispatcher runs. A check leaves the connections available
to other borrowers. A returned `SmtpTransportSelection` stays with its original Session, and its `hasCapacity()`
checks that registration.

Combined claims and cluster-wide selection prefer eligible Sessions with room. When every eligible pool is busy,
they wait for capacity within the configured budget. If you have a custom load balancer that needs to know which
Session is the primary even while it is full, use `cycleAvailable(members, available)` to see the full membership
alongside the Sessions with room. See [Clustered Object Pool 5.2.0](https://github.com/bbottema/clustered-object-pool/releases/tag/5.2.0).

Use `selectTransportCandidates(clusterKey, options, eligible)` to choose where to start when some Sessions are
temporarily ineligible. For example, prefer a relay whose application-managed cooldown has ended. The predicate
applies to the first choice, and the list still contains every captured registration. If none qualify, the list
is returned without advancing load balancing. Check eligibility before trying another candidate.
See [#40](https://github.com/simple-java-mail/smtp-connection-pool/issues/40).

If you only need one destination, `selectTransportFromCluster(clusterKey, options, eligible)` applies the same
filter to the choice. It throws `IllegalStateException` if no registered Session qualifies. For example, one relay
may be temporarily offline while the others are busy. You can let waiting callers consider the relay as soon
as it is back in service.

```java
Set<Session> offline = ConcurrentHashMap.newKeySet();
offline.add(relay);
Runnable reconsider = pool.eligibilitySignal(clusterId);

// In your sending worker
SmtpTransportSelection selected = pool.selectTransportFromCluster(
    clusterId, claimOptions, session -> !offline.contains(session));

// In the thread managing relay availability
offline.remove(relay);
reconsider.run();
```

Obtain the signal after registering the cluster and before starting selection. Calling it wakes both single
and candidate-list selectors to check their own filters again within the original time limit. If the application
removes and recreates the cluster, capture a new signal. Use `selected.isCurrent()` when looking up settings by
Session to detect retired registrations. Retirement can still happen before you borrow the connection.

## Selecting a destination before borrowing

Usually, `claimTransportFromCluster(...)` selects an SMTP destination and borrows a connection in one call. Separate those steps
when your application needs to inspect the selected Session before doing other work, without holding a connection during that work.

For example, an application that limits how many emails it sends through each SMTP server can identify the selected server, wait
until its own rate limiter permits another send, and only then borrow a connection. The pool itself does not implement rate limiting.

Here, `waitForApplicationRateLimit(...)` represents your application's limiter, not a pool-library method:

```java
SmtpTransportSelection selected = pool.selectTransportFromCluster("company", claimOptions);
waitForApplicationRateLimit(selected.getSession()); // No connection is borrowed during this wait.
try (SmtpTransportLease lease = selected.claimTransport(claimOptions)) {
    // Use lease.getTransport(); invalidate it if the connection fails.
}
```

Register the pools before selecting. The load balancer chooses among pools with room and waits if they are all busy.
Selection opens no connection. The later claim uses the same registration. If it has been retired, the claim fails even
when another pool has been registered for the same Session. Use `selectTransport(resourceKey, claimOptions)` to select
a particular registration.

Selection and acquisition have separate timeout budgets, both capped by any positive cluster timeout. Pass the remaining application
deadline when claiming if intervening application work must count toward a total deadline. A selection is not a lease and needs no cleanup;
it holds neither capacity nor a live-connection guarantee. If you are ready to borrow immediately, the combined claim
can reconsider another pool when a competing borrower takes the available connection first.
See [#35](https://github.com/simple-java-mail/smtp-connection-pool/issues/35).

## Keep dispatching while a relay is busy

Say your dispatcher has separate queues for invoices and newsletters. It can leave a newsletter queued
when all its relays are occupied and move on to invoices. Selection and borrowing can each lose a race.
Check both before taking the job.

```java
ClaimOptions options = ClaimOptions.withTimeout(5, SECONDS);
Optional<SmtpTransportSelection> relay = pool.trySelectTransportFromCluster("newsletters", options);
if (!relay.isPresent()) {
    return;
}
Optional<SmtpTransportLease> available = relay.get().tryClaimTransport(options);
if (!available.isPresent()) {
    return;
}
try (SmtpTransportLease lease = available.get()) {
    sendNextNewsletter(lease);
}
```

Your `sendNextNewsletter` code handles the job and invalidates the lease on a connection failure.
Closing a healthy lease returns it to its original pool. The cluster applies its normal strategy. An optional
third argument to selection can restrict the eligible Sessions. An empty selection means no eligible relay
has room. An empty claim means the selected pool was full. Neither result represents an SMTP refusal.

Each step gets its own budget. A new connection can still need authentication and an idle connection may need
a health check. An expired budget throws `java.util.concurrent.TimeoutException`. Cancellation and connection
failures reach the caller. If you already prepared work for this Session, `relay.get().awaitCapacity(remaining)`
can wait for room without borrowing. Pass the remaining time to each step and check the claim result again.
The original registration stays pinned even if another pool later uses the same Session.

## Considering another SMTP destination

`selectTransportCandidates(...)` gives your application an ordered list of registered SMTP destinations without opening
or borrowing connections. Use it when you want to consider another server after a connection failure. It does not implement
a failover policy: your application decides which failures justify another destination and when to stop.

After registering the Sessions as shown under **Clustered pools**, select the list and claim from a chosen destination:

```java
List<SmtpTransportSelection> candidates = pool.selectTransportCandidates(clusterId, claimOptions);
SmtpTransportSelection selected = candidates.get(0);
Session selectedSession = selected.getSession(); // Inspect destination-specific configuration before borrowing.

try (SmtpTransportLease lease = selected.claimTransport(claimOptions)) {
    // Use lease.getTransport(); keep the usual send-failure invalidation handling.
}
```

If opening the connection throws `SmtpConnectionException`, inspect its original provider exception through `getCause()`.
An unreachable server, rejected credentials and an expired certificate are all connection-setup failures, but they need
not have the same remedy. Only consider the next selection when your application permits it. This exception does not
represent pool-capacity waiting, credential lookup, provider selection or a failed email submission; existing callers can
still catch `TransportHandlingException`.

Do not treat every acquisition failure as an outage. A healthy pool can simply be busy. Selection timeout throws
`IllegalStateException`; cancellation and interruption retain their existing contracts. Once `sendMessage(...)` begins,
deciding whether it is safe to retry the email is a separate application responsibility: losing a reply does not prove that
the server rejected the message.

The immutable list contains each captured registration once. The load balancer chooses the first from pools with room.
Available alternatives come before busy ones. Ordering those alternatives leaves the shared load-balancing position
alone. Later registrations stay outside this list. A claim through a retired selection fails even if the same key
has been registered again.
Selections reserve no capacity and need no closing. Each claim has its own budget, capped by any positive cluster timeout; pass
the remaining application budget if the complete operation must fit one deadline.

## Observing connections and pausing automatic top-up

Install a `TransportConnectionObserver` before constructing a direct pool when you want connection metrics or control
over creating spare connections. It watches the provider's connection setup, not email submissions or delivery.

This example counts connection results. The separate flag lets application code pause automatic top-up; the callbacks
do not invent a recovery policy or automatically change the flag:

```java
AtomicBoolean automaticTopUp = new AtomicBoolean(true);
AtomicInteger opened = new AtomicInteger();
AtomicInteger failed = new AtomicInteger();
AtomicInteger abandoned = new AtomicInteger();

TransportConnectionObserver observer = new TransportConnectionObserver() {
    @Override
    public boolean isBackgroundConnectionAllowed(Session session) {
        return automaticTopUp.get();
    }

    @Override
    public Attempt connectionStarting(Session session, Transport transport) {
        return new Attempt() {
            @Override
            public void connected() {
                opened.incrementAndGet();
            }

            @Override
            public void failed(Throwable failure) {
                failed.incrementAndGet();
            }

            @Override
            public void abandoned() {
                abandoned.incrementAndGet();
            }
        };
    }
};

SmtpClusterConfig<UUID> config = new SmtpClusterConfig<UUID>()
    .withTransportConnectionObserver(observer);
// Configure pool sizes and register Sessions as in the clustered-pool example above.
SmtpConnectionPoolClustered<UUID> pool = new SmtpConnectionPoolClustered<>(config);

automaticTopUp.set(false); // Application decides not to open spare connections right now.
// Borrowing healthy connections and explicit claims can still proceed.
automaticTopUp.set(true);  // Maintenance can resume automatic top-up on a later pass.
```

The flag in this example covers every Session in this pool. To control destinations separately, keep thread-safe state
for each Session and consult it in `isBackgroundConnectionAllowed(...)`. Only a nonzero configured core pool size causes
automatic top-up. Returning `false` postpones it without an allocation failure or retained capacity reservation; existing
connections, expiration and disposal are unchanged. An allocation already underway may still finish.

`connectionStarting(...)` runs after credentials are obtained, just before the provider's connect call. Its returned
`Attempt` receives one result: `connected`, `failed`, or `abandoned` when cancellation, interruption or a timeout ends the
claim during setup. For example, if the caller cancels a controlled claim while your observer runs, the pool reports
`abandoned` and skips the provider call. If your observer catches an `InterruptedException` while
recording an abandonment, the controlled claim still reports the interruption and discards the transport.
This applies to reconnects too. Abandonment alone says nothing about the health of the SMTP server.
An already-connected transport can be reused without reporting a new connection attempt.

When you need to associate connection setup with a particular caller, override
`connectionStarting(Session, Transport, AllocationContext)`. Its context carries the opaque `getClaimIdentity()` from
`ClaimOptions.start()`, preserved through narrowed pool budgets. Start and register that identity before calling
`selected.claimTransportWithContext(context)`, and remove the registration in `finally` after the claim settles.
Background allocation and legacy uncontrolled claims supply `null`; they must not be attributed to another active caller.
The default overload delegates to the original two-argument callback, so existing observers keep working.

The `connected` callback reports physical setup, not successful lease handoff. Cancellation or retirement can still
discard that connection before the claim returns. An integration deciding whether its caller recovered should wait
until it has accepted the returned lease; an already-connected reused lease can establish recovery too.

Callbacks may run on claiming threads or the maintenance worker. Keep them quick and thread-safe, and do not retain,
connect, send through or close the supplied transport. Avoid logging raw Sessions, connection URLs or credential-bearing
exceptions. Runtime exceptions from observation callbacks are logged and ignored; one from the background-permission
check postpones top-up instead. No pool bookkeeping lock is held during these calls.

`withTransportConnectionObserver(...)` and `withTransportCancellationSupport(...)` retain each other's settings regardless
of call order. Both replace a custom allocator factory, so choose the standard hooks or supply your own factory rather
than assuming the two are combined. Defaults remain unchanged when no observer is installed. These APIs are available
from 4.4.0; the Jakarta Mail provider and Camel paths do not gain new configuration options.
