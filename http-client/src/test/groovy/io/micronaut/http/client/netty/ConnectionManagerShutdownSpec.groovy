package io.micronaut.http.client.netty

import io.micronaut.http.client.DefaultHttpClientConfiguration
import io.micronaut.http.client.exceptions.UnprocessedRequestException
import io.netty.channel.ChannelOption
import io.netty.channel.EventLoop
import io.netty.resolver.AddressResolver
import io.netty.resolver.AddressResolverGroup
import io.netty.resolver.DefaultAddressResolverGroup
import io.netty.resolver.DefaultNameResolver
import io.netty.resolver.InetSocketAddressResolver
import io.netty.util.concurrent.EventExecutor
import spock.lang.Specification

import java.util.concurrent.ExecutionException
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/**
 * A closed client opens no connection: neither for a new request, nor for one its pool reserved
 * before it shut down.
 */
class ConnectionManagerShutdownSpec extends Specification {

    def 'connect fails once the client is closed'() {
        given:
        def server = new ServerSocket(0, 50, InetAddress.loopbackAddress)
        def uri = URI.create("http://127.0.0.1:${server.localPort}")
        def client = DefaultHttpClient.builder().uri(uri).build()
        def manager = client.connectionManager()
        def key = new DefaultHttpClient.RequestKey(client, uri)
        client.close()

        when:
        manager.connect(key, null, null).toCompletableFuture().get(10, TimeUnit.SECONDS)

        then:
        def e = thrown(ExecutionException)
        e.cause instanceof UnprocessedRequestException
        manager.pools.isEmpty()

        cleanup:
        server.close()
    }

    def 'a pool that shut down opens no connection'() {
        given: 'the pool of a client, which then closes'
        def server = new ServerSocket(0, 50, InetAddress.loopbackAddress)
        def uri = URI.create("http://127.0.0.1:${server.localPort}")
        def client = DefaultHttpClient.builder().uri(uri).build()
        def manager = client.connectionManager()
        manager.connect(new DefaultHttpClient.RequestKey(client, uri), null, null)
        def holder = manager.pools.values().first()
        EventLoop loop = manager.eventLoopGroup().next()
        client.close()

        when:
        holder.openNewConnection(loop)

        then:
        thrown(UnprocessedRequestException)

        cleanup:
        server.close()
    }

    def 'a request that races shutdown does not leave a pool behind'() {
        given: 'a manager that shuts down while connect creates the pool, after its running check'
        def server = new ServerSocket(0, 50, InetAddress.loopbackAddress)
        def uri = URI.create("http://127.0.0.1:${server.localPort}")
        def client = DefaultHttpClient.builder().uri(uri).build()
        def key = new DefaultHttpClient.RequestKey(client, uri)
        ConnectionManager.PoolHolder created = null
        def manager = new ConnectionManager(client.connectionManager()) {
            @Override
            ConnectionManager.PoolHolder createPool(NettyHttpClient.RequestKey requestKey, Iterable<? extends io.netty.util.concurrent.EventExecutor> group) {
                shutdown()
                created = super.createPool(requestKey, group)
                return created
            }
        }

        when:
        manager.connect(key, null, null).toCompletableFuture().get(10, TimeUnit.SECONDS)

        then:
        def e = thrown(ExecutionException)
        e.cause instanceof UnprocessedRequestException
        // the anonymous subclass cannot reach the private field through Groovy property access
        ConnectionManager.getDeclaredField('pools').with { accessible = true; it.get(manager) }.isEmpty()
        created.shutDown

        cleanup:
        client.close()
        server.close()
    }

    def 'an externally supplied address resolver group is not closed on shutdown'() {
        given:
        def closed = new AtomicBoolean(false)
        def externalResolver = new AddressResolverGroup<InetSocketAddress>() {
            @Override
            protected AddressResolver<InetSocketAddress> newResolver(EventExecutor executor) {
                return new InetSocketAddressResolver(executor, new DefaultNameResolver(executor))
            }

            @Override
            void close() {
                closed.set(true)
                super.close()
            }
        }
        def client = DefaultHttpClient.builder()
            .uri(URI.create("http://127.0.0.1:8080"))
            .resolverGroup(externalResolver)
            .build()

        when:
        client.close()

        then:
        !closed.get()

        cleanup:
        externalResolver.close()
    }

    def 'closing a client leaves the shared DEFAULT resolver group usable by other clients'() {
        given: 'two clients on the DEFAULT resolver group, a Netty singleton'
        def server = new ServerSocket(0, 50, InetAddress.loopbackAddress)
        def closing = DefaultHttpClient.builder().uri(URI.create("http://localhost:${server.localPort}")).build()
        def remaining = DefaultHttpClient.builder().uri(URI.create("http://localhost:${server.localPort}")).build()
        def manager = remaining.connectionManager()
        def executor = manager.eventLoopGroup().next()
        def resolver = manager.resolverGroup.getResolver(executor)

        expect:
        closing.connectionManager().resolverGroup.is(DefaultAddressResolverGroup.INSTANCE)
        manager.resolverGroup.is(DefaultAddressResolverGroup.INSTANCE)

        when: 'one of them closes'
        closing.close()
        def resolved = resolver.resolve(InetSocketAddress.createUnresolved('localhost', server.localPort))
            .get(10, TimeUnit.SECONDS)

        then: 'the resolver of the other is not closed, and it still resolves'
        manager.resolverGroup.getResolver(executor).is(resolver)
        !resolved.unresolved
        resolved.port == server.localPort

        cleanup:
        remaining.close()
        server.close()
    }

    def 'bootstrap enables TCP_NODELAY by default and allows channel options to override it'() {
        given:
        def defaultClient = DefaultHttpClient.builder()
            .uri(URI.create("http://127.0.0.1:8080"))
            .build()
        def customConfig = new DefaultHttpClientConfiguration()
        customConfig.setChannelOptions([tcpNodelay: false])
        def overriddenClient = DefaultHttpClient.builder()
            .uri(URI.create("http://127.0.0.1:8080"))
            .configuration(customConfig)
            .build()

        expect:
        defaultClient.connectionManager().bootstrap.config().options().get(ChannelOption.TCP_NODELAY) == Boolean.TRUE
        overriddenClient.connectionManager().bootstrap.config().options().get(ChannelOption.TCP_NODELAY) == Boolean.FALSE

        cleanup:
        defaultClient.close()
        overriddenClient.close()
    }
}
