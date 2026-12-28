package io.micronaut.http.client.netty

import io.micronaut.http.client.exceptions.HttpClientException
import io.netty.channel.EventLoop
import spock.lang.Specification
import spock.lang.Timeout

import java.util.concurrent.ExecutionException
import java.util.concurrent.TimeUnit

/**
 * A closed client opens no connection: neither for a new request, nor for one its pool reserved
 * before it shut down.
 */
@Timeout(60)
class ConnectionManagerShutdownSpec extends Specification {

    def 'connect fails once the client is closed'() {
        given:
        def server = new ServerSocket(0, 50, InetAddress.getByName("127.0.0.1"))
        def uri = URI.create("http://127.0.0.1:${server.localPort}")
        def client = DefaultHttpClient.builder().uri(uri).build()
        def manager = client.connectionManager()
        def key = new DefaultHttpClient.RequestKey(client, uri)
        client.close()

        when:
        manager.connect(key, null, null).toCompletableFuture().get(10, TimeUnit.SECONDS)

        then:
        def e = thrown(ExecutionException)
        e.cause instanceof HttpClientException
        manager.pools.isEmpty()

        cleanup:
        server.close()
    }

    def 'a pool that shut down opens no connection'() {
        given: 'the pool of a client, which then closes'
        def server = new ServerSocket(0, 50, InetAddress.getByName("127.0.0.1"))
        def uri = URI.create("http://127.0.0.1:${server.localPort}")
        def client = DefaultHttpClient.builder().uri(uri).build()
        def manager = client.connectionManager()
        manager.connect(new DefaultHttpClient.RequestKey(client, uri), null, null)
        def holder = manager.pools.values().first()
        EventLoop loop = manager.group.next()
        client.close()

        when:
        holder.openNewConnection(loop)

        then:
        thrown(HttpClientException)

        cleanup:
        server.close()
    }

    def 'a request that races shutdown does not leave a pool behind'() {
        given: 'a manager that shuts down while connect creates the pool, after its running check'
        def server = new ServerSocket(0, 50, InetAddress.getByName("127.0.0.1"))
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
        e.cause instanceof HttpClientException
        // the anonymous subclass cannot reach the private field through Groovy property access
        ConnectionManager.getDeclaredField('pools').with { accessible = true; it.get(manager) }.isEmpty()
        created.closed

        cleanup:
        client.close()
        server.close()
    }
}
