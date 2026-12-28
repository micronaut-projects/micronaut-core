package io.micronaut.http.client.netty

import io.micronaut.http.client.DefaultHttpClientConfiguration
import io.micronaut.http.client.HttpClientConfiguration
import io.micronaut.http.client.exceptions.HttpClientException
import io.netty.channel.DefaultEventLoop
import io.netty.channel.DefaultEventLoopGroup
import io.netty.channel.EventLoop
import io.netty.channel.EventLoopGroup
import spock.lang.Specification
import spock.lang.Timeout
import spock.util.concurrent.PollingConditions

import java.util.concurrent.Callable
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CountDownLatch
import java.util.concurrent.ExecutionException
import java.util.concurrent.Executor
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import java.util.function.Supplier

/**
 * A shut down {@link Pool49} fails the requests that wait for a connection, and those that reach
 * it later, and opens no connection for them.
 */
@Timeout(60)
class Pool49ShutdownSpec extends Specification {

    private static final Supplier<Throwable> ERROR = { new IllegalStateException('closed') }

    def group = new DefaultEventLoopGroup(1)
    EventLoop loop = group.next()

    List<DefaultHttpClient> clients = []

    def cleanup() {
        clients.each { it.close() }
        group.shutdownGracefully(0, 0, TimeUnit.SECONDS)
    }

    def 'a request dispatched after shutdown fails'() {
        given: 'a request that may only wait on its own loop, where the pool drained the queue already'
        def pool = pool(config(1), true)
        pool.shutdown(ERROR)

        when:
        def request = pool.createPendingRequest(null)
        CompletableFuture<?> acquired = request.flow().toCompletableFuture()
        request.dispatch()

        then:
        failedWithError(acquired)
    }

    def 'shutdown opens no connection'() {
        given:
        def pool = pool(config(1), false)
        pool.shutdown(ERROR)

        expect:
        !onLoop { pool.openConnectionStep1() }
    }

    def 'a request queued globally while the pool shuts down fails'() {
        given: 'the pool shuts down while the request checks the connection limit'
        AtomicReference<Runnable> duringLimitCheck = new AtomicReference<>()
        def config = new HttpClientConfiguration.ConnectionPoolConfiguration() {
            @Override
            int getMaxPendingConnections() {
                duringLimitCheck.getAndSet(null)?.run()
                return 0
            }
        }
        def pool = pool(config, false)
        duringLimitCheck.set { pool.shutdown(ERROR) }

        when:
        def request = pool.createPendingRequest(null)
        CompletableFuture<?> acquired = request.flow().toCompletableFuture()
        onLoop { request.dispatch() }

        then:
        duringLimitCheck.get() == null
        failedWithError(acquired)
        pool.globalPendingRequests.isEmpty()
    }

    def 'a request is queued globally although one loop of the group has terminated'() {
        given:
        def twoLoops = new DefaultEventLoopGroup(2)
        def loops = twoLoops.toList()
        def limited = config(0)
        def pool = pool(limited, false, twoLoops)
        pool.pickPreferredPoolOverride = { pools -> pools.find { it.loop == loops[1] } }
        loops[0].shutdownGracefully(0, 0, TimeUnit.SECONDS).sync()

        when: 'the pool notifies all loops'
        def request = pool.createPendingRequest(null)
        CompletableFuture<?> acquired = request.flow().toCompletableFuture()
        loops[1].submit({ request.dispatch() } as Runnable).get(10, TimeUnit.SECONDS)

        then:
        noExceptionThrown()
        pool.globalPendingRequests.size() == 1
        !acquired.isDone()

        cleanup:
        twoLoops.shutdownGracefully(0, 0, TimeUnit.SECONDS)
    }

    def 'shutdown fails the local requests of a terminated event loop'() {
        given: 'a request that waits in the local queue of a loop that then terminates'
        def pool = pool(config(0), true)
        def request = pool.createPendingRequest(null)
        CompletableFuture<?> acquired = request.flow().toCompletableFuture()
        onLoop { request.dispatch() }
        assert onLoop { pool.localPools[0].localPendingRequests.size() } == 1
        group.shutdownGracefully(0, 0, TimeUnit.SECONDS)
        assert group.awaitTermination(10, TimeUnit.SECONDS)

        when:
        pool.shutdown(ERROR)

        then:
        failedWithError(acquired)
    }

    def 'a request that waits on a terminated event loop can be cancelled'() {
        given:
        def pool = pool(config(0), true)
        def request = pool.createPendingRequest(null)
        onLoop { request.dispatch() }
        group.shutdownGracefully(0, 0, TimeUnit.SECONDS)
        assert group.awaitTermination(10, TimeUnit.SECONDS)

        when:
        request.flow().cancel()

        then:
        noExceptionThrown()
        request.get()
        new PollingConditions(timeout: 5).eventually {
            assert pool.localPools[0].localPendingRequests.isEmpty()
        }
    }

    def 'a cancelled request is removed although the task queue of its event loop is full'() {
        given:
        def busyGroup = new BusyEventLoopGroup()
        def pool = pool(config(0), true, busyGroup)
        def busyLoop = busyGroup.next()
        def request = pool.createPendingRequest(null)
        busyLoop.submit({ request.dispatch() } as Runnable).get(10, TimeUnit.SECONDS)
        assert pool.localPools[0].localPendingRequests.size() == 1

        when:
        busyGroup.full = true
        request.flow().cancel()

        then:
        pool.localPools[0].localPendingRequests.size() == 1

        when:
        busyGroup.full = false

        then:
        new PollingConditions(timeout: 5).eventually {
            // the queue belongs to the loop
            assert busyLoop.submit({ pool.localPools[0].localPendingRequests.isEmpty() } as Callable).get(1, TimeUnit.SECONDS)
        }

        cleanup:
        busyGroup.shutdownGracefully(0, 0, TimeUnit.SECONDS)
    }

    def 'the notifications of an event loop arrive although its task queue was full'() {
        given: 'a request that waits for capacity in the local queue'
        def busyGroup = new BusyEventLoopGroup()
        def limit = new AtomicInteger(0)
        def config = new HttpClientConfiguration.ConnectionPoolConfiguration() {
            @Override
            int getMaxPendingConnections() {
                return limit.get()
            }
        }
        def pool = pool(config, true, busyGroup)
        def localPool = pool.localPools[0]
        def request = pool.createPendingRequest(null)
        CompletableFuture<?> acquired = request.flow().toCompletableFuture()
        busyGroup.next().submit({ request.dispatch() } as Runnable).get(10, TimeUnit.SECONDS)

        when:
        busyGroup.full = true
        limit.set(1)
        pool.openGlobalConnectionIfNecessary()
        localPool.notifyGlobalPendingRequestQueued()

        then:
        !acquired.isDone()
        localPool.dispatchPendingRequestsQueued.get()

        when: 'the request gets a connection attempt, which fails on this event loop'
        busyGroup.full = false
        acquired.get(10, TimeUnit.SECONDS)

        then:
        thrown(ExecutionException)
        new PollingConditions(timeout: 5).eventually {
            assert !localPool.dispatchPendingRequestsQueued.get()
        }

        cleanup:
        busyGroup.shutdownGracefully(0, 0, TimeUnit.SECONDS)
    }

    def 'capacity that frees up while a request is queued on its own loop is used'() {
        given: 'a limit that is only hit when the request checks it first'
        def checks = new AtomicInteger()
        def config = new HttpClientConfiguration.ConnectionPoolConfiguration() {
            @Override
            int getMaxPendingConnections() {
                return checks.getAndIncrement() == 0 ? 0 : 1
            }
        }
        def pool = pool(config, true)

        when:
        def request = pool.createPendingRequest(null)
        CompletableFuture<?> acquired = request.flow().toCompletableFuture()
        onLoop { request.dispatch() }
        acquired.get(10, TimeUnit.SECONDS)

        then: 'the pool tried to connect, which fails on this event loop'
        thrown(ExecutionException)
        checks.get() > 1
    }

    def 'capacity is offered to the next request if the first one belongs to a terminated loop'() {
        given: 'two requests in the global queue, and the loop of the first one terminates'
        def twoLoops = new DefaultEventLoopGroup(2)
        def loops = twoLoops.toList()
        def limit = new AtomicInteger(0)
        def config = new HttpClientConfiguration.ConnectionPoolConfiguration() {
            @Override
            int getMaxPendingConnections() {
                return limit.get()
            }
        }
        def pool = pool(config, false, twoLoops)
        List<CompletableFuture<?>> acquired = loops.collect { preferred ->
            pool.pickPreferredPoolOverride = { pools -> pools.find { it.loop == preferred } }
            def request = pool.createPendingRequest(null)
            def future = request.flow().toCompletableFuture()
            preferred.submit({ request.dispatch() } as Runnable).get(10, TimeUnit.SECONDS)
            return future
        }
        assert pool.globalPendingRequests.size() == 2
        loops[0].shutdownGracefully(0, 0, TimeUnit.SECONDS).sync()

        when:
        limit.set(1)
        pool.openGlobalConnectionIfNecessary()

        then:
        failedAsTerminated(acquired[0])

        when: 'the second request gets a connection attempt, which fails on this event loop'
        acquired[1].get(10, TimeUnit.SECONDS)

        then:
        thrown(ExecutionException)

        cleanup:
        twoLoops.shutdownGracefully(0, 0, TimeUnit.SECONDS)
    }

    def 'a connection established after shutdown fails the local request it would serve'() {
        given: 'a request that waits in the local queue'
        def limit = new AtomicInteger(0)
        def config = new HttpClientConfiguration.ConnectionPoolConfiguration() {
            @Override
            int getMaxPendingConnections() {
                return limit.get()
            }
        }
        def pool = pool(config, true)
        def request = pool.createPendingRequest(null)
        CompletableFuture<?> acquired = request.flow().toCompletableFuture()
        onLoop { request.dispatch() }

        and: 'a connection that is opening for it'
        onLoop {
            limit.set(1)
            assert pool.openConnectionStep1()
            pool.localPools[0].openConnectionStep2()
        }

        when: 'the connection is established on the loop after shutdown, before the loop drains its queue'
        def blocker = new CountDownLatch(1)
        loop.execute { blocker.await() }
        def established = loop.submit({
            pool.createHttp1PoolEntry(loop, null).onConnectionEstablished()
        } as Runnable)
        pool.shutdown(ERROR)
        blocker.countDown()
        established.get(10, TimeUnit.SECONDS)

        then:
        failedWithError(acquired)
    }

    def 'a global request taken for a connection on a terminated loop fails'() {
        given: 'a request in the global queue, and an event loop that then terminates'
        def limit = new AtomicInteger(0)
        def config = new HttpClientConfiguration.ConnectionPoolConfiguration() {
            @Override
            int getMaxPendingConnections() {
                return limit.get()
            }
        }
        def pool = pool(config, false)
        def request = pool.createPendingRequest(null)
        CompletableFuture<?> acquired = request.flow().toCompletableFuture()
        onLoop { request.dispatch() }
        assert pool.globalPendingRequests.size() == 1
        group.shutdownGracefully(0, 0, TimeUnit.SECONDS)
        assert group.awaitTermination(10, TimeUnit.SECONDS)

        when: 'capacity frees up, so the pool takes the request to open a connection for it'
        limit.set(1)
        pool.openGlobalConnectionIfNecessary()

        then: 'the request fails instead of getting lost, and the reservation is undone'
        failedAsTerminated(acquired)
        pool.globalPendingRequests.isEmpty()
        pool.globalStats.get().pendingConnectionCount == 0
    }

    def 'a request dispatched to a terminated loop fails'() {
        given:
        def pool = pool(config(1), true)
        group.shutdownGracefully(0, 0, TimeUnit.SECONDS)
        assert group.awaitTermination(10, TimeUnit.SECONDS)

        when:
        def request = pool.createPendingRequest(null)
        CompletableFuture<?> acquired = request.flow().toCompletableFuture()
        request.dispatch()

        then:
        failedAsTerminated(acquired)
    }

    private static boolean failedAsTerminated(CompletableFuture<?> future) {
        try {
            future.get(10, TimeUnit.SECONDS)
            return false
        } catch (ExecutionException e) {
            return e.cause instanceof HttpClientException
        }
    }

    private Pool49 pool(HttpClientConfiguration.ConnectionPoolConfiguration config, boolean local, EventLoopGroup group = this.group) {
        if (local) {
            config.connectionLocality = HttpClientConfiguration.ConnectionPoolConfiguration.ConnectionLocality.ENFORCED_ALWAYS
        }
        def configuration = new DefaultHttpClientConfiguration() {
            @Override
            HttpClientConfiguration.ConnectionPoolConfiguration getConnectionPoolConfiguration() {
                return config
            }
        }
        def uri = URI.create('http://127.0.0.1:1')
        def client = DefaultHttpClient.builder().uri(uri).configuration(configuration).build()
        clients.add(client)
        // a real listener, which opens no connection here: the tests open none, or only reserve one
        def pool = (Pool49) client.connectionManager().createPool(new DefaultHttpClient.RequestKey(client, uri), group).pool
        pool.pickPreferredPoolOverride = { pools -> local ? pools[0] : null }
        return pool
    }

    private static HttpClientConfiguration.ConnectionPoolConfiguration config(int maxPendingConnections) {
        def config = new HttpClientConfiguration.ConnectionPoolConfiguration()
        config.maxPendingConnections = maxPendingConnections
        return config
    }

    private static boolean failedWithError(CompletableFuture<?> future) {
        try {
            future.get(10, TimeUnit.SECONDS)
            return false
        } catch (ExecutionException e) {
            return e.cause instanceof IllegalStateException && e.cause.message == 'closed'
        }
    }

    private <T> T onLoop(Closure<T> task) {
        return loop.submit(task as Callable<T>).get(10, TimeUnit.SECONDS)
    }

    /**
     * One event loop that rejects tasks while {@link #full} is set, like one with a full task queue.
     */
    private static class BusyEventLoopGroup extends DefaultEventLoopGroup {
        volatile boolean full

        BusyEventLoopGroup() {
            super(1)
        }

        @Override
        protected EventLoop newChild(Executor executor, Object... args) {
            return new BusyEventLoop(this, executor)
        }
    }

    private static class BusyEventLoop extends DefaultEventLoop {
        private final BusyEventLoopGroup busyGroup

        BusyEventLoop(BusyEventLoopGroup group, Executor executor) {
            super(group, executor)
            this.busyGroup = group
        }

        @Override
        void execute(Runnable task) {
            if (busyGroup.full) {
                throw new RejectedExecutionException('full')
            }
            super.execute(task)
        }
    }
}
