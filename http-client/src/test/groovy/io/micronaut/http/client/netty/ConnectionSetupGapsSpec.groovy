package io.micronaut.http.client.netty

import io.micronaut.context.ApplicationContext
import io.micronaut.context.annotation.Requires
import io.micronaut.context.event.BeanCreatedEvent
import io.micronaut.context.event.BeanCreatedEventListener
import io.micronaut.http.client.DefaultHttpClientConfiguration
import io.micronaut.http.client.HttpClient
import io.micronaut.http.client.HttpVersionSelection
import io.netty.channel.Channel
import io.netty.channel.EventLoop
import io.netty.channel.EventLoopGroup
import jakarta.inject.Singleton
import reactor.core.publisher.Mono
import spock.lang.IgnoreIf
import spock.lang.Specification
import spock.lang.Timeout
import spock.lang.Unroll
import spock.util.concurrent.PollingConditions

import java.time.Duration
import java.util.concurrent.Callable
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CountDownLatch
import java.util.concurrent.ExecutionException
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

/**
 * Requests that wait for a connection whose setup does not finish, and connections that finish
 * their setup while the client closes.
 */
@Timeout(60)
class ConnectionSetupGapsSpec extends Specification {

    @Unroll
    def "requests that time out do not stay queued in the pool (pool #poolVersion)"() {
        given:
        def upstream = new ClientUpstreamLifetimeSpec.SilentUpstream(false)
        def ctx = ApplicationContext.run([
                'micronaut.http.client.plaintext-mode' : 'H2C',
                'micronaut.http.client.read-timeout'   : '30s',
                'micronaut.http.client.request-timeout': '4s',
                'micronaut.http.client.pool.version'   : poolVersion,
        ])
        def client = ctx.createBean(HttpClient, upstream.uri)

        when: 'requests that time out while the only connections wait for the server'
        def responses = (0..<100).collect { Mono.from(client.exchange("/")).toFuture() }

        then:
        new PollingConditions(timeout: 10, delay: 0.02).eventually {
            assert queued(client) == 100
        }
        new PollingConditions(timeout: 10).eventually {
            assert responses.every { it.isCompletedExceptionally() }
        }
        new PollingConditions(timeout: 5).eventually {
            assert queued(client) == 0
        }

        cleanup:
        client.close()
        ctx.close()
        upstream.close()

        where:
        poolVersion << ['V4_0', 'V4_9']
    }

    @Unroll
    def "closing the client fails #count requests queued on one event loop"() {
        given:
        def upstream = new ClientUpstreamLifetimeSpec.SilentUpstream(false)
        def ctx = ApplicationContext.run([
                'micronaut.http.client.plaintext-mode'          : 'H2C',
                'micronaut.http.client.read-timeout'            : '60s',
                'micronaut.http.client.pool.connection-locality': 'ENFORCED_ALWAYS',
                'micronaut.netty.event-loops.default.num-threads': 1,
        ])
        def client = ctx.createBean(HttpClient, upstream.uri)
        EventLoop loop = ctx.getBean(EventLoopGroup).next()

        when:
        List<CompletableFuture<?>> responses = loop.submit({
            (0..<count).collect { Mono.from(client.exchange("/")).toFuture() }
        } as Callable).get(30, TimeUnit.SECONDS)
        new PollingConditions(timeout: 10).eventually {
            assert !upstream.accepted.isEmpty()
            assert queued(client) == count
        }
        client.close()

        then:
        new PollingConditions(timeout: 15).eventually {
            assert responses.count { !it.isDone() } == 0
        }
        failedByClose(responses)

        cleanup:
        client.close()
        ctx.close()
        upstream.close()

        where:
        count << [100, 20_000]
    }

    def "a connection that is established while the client closes is closed too"() {
        given:
        def upstream = new ClientUpstreamLifetimeSpec.SilentUpstream(false)
        def ctx = ApplicationContext.run([
                'spec.name'                         : 'ConnectionSetupGapsSpec',
                'micronaut.http.client.read-timeout': '60s',
        ])
        def client = ctx.createBean(HttpClient, upstream.uri)
        def customizer = ctx.getBean(BlockingCustomizer)

        when: 'the client closes after the TCP connect, but before the pool knows the connection'
        def response = Mono.from(client.exchange("/")).toFuture()
        assert customizer.connected.await(10, TimeUnit.SECONDS)
        client.close()
        customizer.closed.countDown()

        then:
        new PollingConditions(timeout: 5).eventually {
            assert upstream.accepted.size() == 1
        }
        upstream.accepted.get(0).closeFuture().await(5, TimeUnit.SECONDS)
        new PollingConditions(timeout: 5).eventually {
            assert response.isCompletedExceptionally()
        }

        cleanup:
        customizer.closed.countDown()
        client.close()
        ctx.close()
        upstream.close()
    }

    def "closing a client that owns its event loop group fails all waiting requests"() {
        given:
        def upstream = new ClientUpstreamLifetimeSpec.SilentUpstream(false)
        def configuration = new DefaultHttpClientConfiguration()
        configuration.plaintextMode = HttpVersionSelection.PlaintextMode.H2C
        configuration.readTimeout = Duration.ofSeconds(60)
        def client = HttpClient.create(upstream.uri.toURL(), configuration)

        when:
        def responses = (0..<1000).collect { Mono.from(client.exchange("/")).toFuture() }
        new PollingConditions(timeout: 10).eventually {
            assert queued(client) == 1000
        }
        client.close()

        then:
        failedByClose(responses)

        cleanup:
        client.close()
        upstream.close()
    }

    @Unroll
    def "closing the client while an HTTP/3 connection is set up ends that attempt once (pool #poolVersion)"() {
        given:
        def udp = new DatagramSocket(0, InetAddress.getByName("127.0.0.1"))
        def ctx = ApplicationContext.run([
                'spec.name'                                                : 'ConnectionSetupGapsSpec',
                'micronaut.http.client.ssl.insecure-trust-all-certificates': true,
                'micronaut.http.client.alpn-modes'                         : ['h3'],
                'micronaut.http.client.read-timeout'                       : '60s',
                'micronaut.http.client.pool.version'                       : poolVersion,
                'micronaut.http.client.pool.max-pending-connections'       : 1,
        ])
        def client = ctx.createBean(HttpClient, URI.create("https://127.0.0.1:" + udp.localPort))
        def customizer = ctx.getBean(BlockingCustomizer)

        when: 'the pool shuts down before the initial error handler is in the pipeline'
        def responses = (0..<10).collect { Mono.from(client.exchange("/")).toFuture() }
        assert customizer.connected.await(10, TimeUnit.SECONDS)
        def pool = pool(client)
        // not client.close(), that also takes away the SSL context
        holder(client).shutdown()
        customizer.closed.countDown()

        then:
        failedByClose(responses)
        new PollingConditions(timeout: 5).eventually {
            assert pendingConnections(pool) == 0
        }

        when: 'a second report of the same failure would show up here'
        Thread.sleep(500)

        then:
        pendingConnections(pool) == 0
        customizer.connections.get() == 1

        cleanup:
        customizer.closed.countDown()
        client.close()
        ctx.close()
        udp.close()

        where:
        poolVersion << ['V4_0', 'V4_9']
    }

    @Unroll
    def "closing the client while the proxy does not answer the CONNECT ends the attempt (pool #poolVersion)"() {
        given:
        def proxy = new ClientUpstreamLifetimeSpec.SilentUpstream(false)
        def ctx = ApplicationContext.run([
                'micronaut.http.client.ssl.insecure-trust-all-certificates': true,
                'micronaut.http.client.proxy-type'                         : 'HTTP',
                'micronaut.http.client.proxy-address'                      : '127.0.0.1:' + proxy.uri.port,
                'micronaut.http.client.read-timeout'                       : '60s',
                'micronaut.http.client.pool.version'                       : poolVersion,
        ])
        def client = ctx.createBean(HttpClient, URI.create("https://example.com"))

        when:
        def responses = (0..<10).collect { Mono.from(client.exchange("/")).toFuture() }
        new PollingConditions(timeout: 10).eventually {
            assert proxy.accepted.size() == connections
        }
        def pool = pool(client)
        assert pendingConnections(pool) == connections
        client.close()

        then:
        failedByClose(responses)
        new PollingConditions(timeout: 5).eventually {
            assert pendingConnections(pool) == 0
        }
        proxy.accepted.every { it.closeFuture().await(5, TimeUnit.SECONDS) }

        cleanup:
        client.close()
        ctx.close()
        proxy.close()

        where:
        poolVersion | connections
        'V4_0'      | 4
        'V4_9'      | 1
    }

    // other systems may refuse a connect when the accept queue is full
    @IgnoreIf({ !os.linux })
    def "closing the client closes a plaintext HTTP/1 connection that is still connecting"() {
        given: 'a server whose accept queue is full, so that connects stay pending'
        def server = new ServerSocket(0, 1, InetAddress.getByName("127.0.0.1"))
        def fillers = []
        try {
            for (int i = 0; i < 20; i++) {
                def filler = new Socket()
                fillers.add(filler)
                filler.connect(server.localSocketAddress, 300)
            }
        } catch (SocketTimeoutException ignored) {
        }
        def ctx = ApplicationContext.run(['micronaut.http.client.connect-timeout': '60s'])
        def client = ctx.createBean(HttpClient, URI.create("http://127.0.0.1:" + server.localPort))

        when:
        def response = Mono.from(client.exchange("/")).toFuture()
        new PollingConditions(timeout: 5).eventually {
            assert holder(client).pendingChannels.size() == 1
        }
        Channel channel = holder(client).pendingChannels.first()
        assert !channel.isActive()
        client.close()

        then:
        channel.closeFuture().await(5, TimeUnit.SECONDS)
        failedByClose([response])

        cleanup:
        client.close()
        ctx.close()
        fillers.each { it.close() }
        server.close()
    }

    @Unroll
    def "the deadline of a cancelled request's connection does not fail a newer request (pool #poolVersion, locality #locality)"() {
        given:
        def upstream = new ClientUpstreamLifetimeSpec.SilentUpstream(false)
        def ctx = ApplicationContext.run([
                'micronaut.http.client.plaintext-mode' : 'H2C',
                'micronaut.http.client.read-timeout'   : '3s',
                'micronaut.http.client.request-timeout': '30s',
                'micronaut.http.client.pool.version'   : poolVersion,
                'micronaut.http.client.pool.connection-locality' : locality,
                'micronaut.netty.event-loops.default.num-threads': 1,
        ])
        def client = ctx.createBean(HttpClient, upstream.uri)
        def loop = ctx.getBean(EventLoopGroup).next()

        when: 'the first request is cancelled, but its connection stays open until its deadline'
        def first = loop.submit({ Mono.from(client.exchange("/")).subscribe() } as Callable).get()
        new PollingConditions(timeout: 5).eventually {
            assert upstream.accepted.size() == 1
        }
        Thread.sleep(1000)
        first.dispose()
        long start = System.nanoTime()
        def second = loop.submit({ Mono.from(client.exchange("/")).toFuture() } as Callable).get()
        second.get(20, TimeUnit.SECONDS)

        then: 'the second request only fails at the deadline of its own connection'
        def e = thrown(ExecutionException)
        e.cause.message.contains("Connection setup did not complete")
        TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start) >= 2900
        upstream.accepted.size() == 2

        cleanup:
        client.close()
        ctx.close()
        upstream.close()

        where:
        poolVersion | locality
        'V4_0'      | 'PREFERRED'
        'V4_9'      | 'PREFERRED'
        'V4_9'      | 'ENFORCED_ALWAYS'
    }

    @Unroll
    def "an h2c server that does not answer the upgrade fails the request at the setup deadline, without another connection (pool #poolVersion)"() {
        given:
        def upstream = new ClientUpstreamLifetimeSpec.SilentUpstream(false)
        def ctx = ApplicationContext.run([
                'micronaut.http.client.plaintext-mode': 'H2C',
                'micronaut.http.client.read-timeout'  : '1s',
                'micronaut.http.client.request-timeout': '30s',
                'micronaut.http.client.pool.version'  : poolVersion,
        ])
        def client = ctx.createBean(HttpClient, upstream.uri)

        when:
        Mono.from(client.exchange("/")).toFuture().get(20, TimeUnit.SECONDS)

        then:
        def e = thrown(ExecutionException)
        e.cause.message.contains("Connection setup did not complete within 1000ms")

        when:
        Thread.sleep(500)

        then:
        upstream.accepted.size() == 1
        upstream.accepted.get(0).closeFuture().await(5, TimeUnit.SECONDS)
        pendingConnections(pool(client)) == 0

        cleanup:
        client.close()
        ctx.close()
        upstream.close()

        where:
        poolVersion << ['V4_0', 'V4_9']
    }

    private static void failedByClose(List<CompletableFuture<?>> responses) {
        new PollingConditions(timeout: 15).eventually {
            assert responses.count { !it.isDone() } == 0
        }
        assert responses.every { it.isCompletedExceptionally() }
        def messages = responses.collect {
            try {
                it.get()
                return null
            } catch (ExecutionException e) {
                return e.cause.message
            }
        }
        assert messages.every { it.contains("The HTTP client is closed") }
    }

    private static ConnectionManager.PoolHolder holder(HttpClient client) {
        def field = ConnectionManager.getDeclaredField('pools')
        field.accessible = true
        Map<?, ConnectionManager.PoolHolder> pools = field.get(client.connectionManager)
        return pools.values().first()
    }

    private static Pool pool(HttpClient client) {
        return holder(client).pool
    }

    private static int pendingConnections(Pool pool) {
        return pool instanceof Pool49 ? pool.globalStats.get().pendingConnectionCount : pool.pendingConnectionCount.get()
    }

    private static int queued(HttpClient client) {
        def pool = pool(client)
        if (pool instanceof Pool40) {
            return pool.pendingRequests.size()
        }
        return pool.globalPendingRequests.size() + pool.localPools.sum { local ->
            // the local queues are only safe to use on their event loop
            local.loop.submit({ local.localPendingRequests.size() } as Callable).get(10, TimeUnit.SECONDS)
        }
    }

    /**
     * Blocks the event loop between the end of the TCP connect and the registration of the
     * connection with the pool.
     */
    @Singleton
    @Requires(property = 'spec.name', value = 'ConnectionSetupGapsSpec')
    static class BlockingCustomizer implements BeanCreatedEventListener<NettyClientCustomizer.Registry>, NettyClientCustomizer {
        final CountDownLatch connected = new CountDownLatch(1)
        final CountDownLatch closed = new CountDownLatch(1)
        final AtomicInteger connections = new AtomicInteger()

        @Override
        NettyClientCustomizer.Registry onCreated(BeanCreatedEvent<NettyClientCustomizer.Registry> event) {
            event.bean.register(this)
            return event.bean
        }

        @Override
        NettyClientCustomizer specializeForChannel(Channel channel, NettyClientCustomizer.ChannelRole role) {
            if (role == NettyClientCustomizer.ChannelRole.CONNECTION) {
                connections.incrementAndGet()
                connected.countDown()
                closed.await(10, TimeUnit.SECONDS)
            }
            return this
        }
    }
}
