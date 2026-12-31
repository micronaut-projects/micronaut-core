/*
 * Copyright 2017-2026 original authors
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 * https://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
package io.micronaut.context.python;

import io.micronaut.context.ApplicationContext;
import io.micronaut.context.python.netty.NettyPythonEventLoop;
import io.micronaut.context.python.netty.NettyPythonEventLoopProvider;
import io.micronaut.core.propagation.PropagatedContext;
import io.micronaut.core.propagation.PropagatedContextElement;
import io.netty.bootstrap.Bootstrap;
import io.netty.bootstrap.ServerBootstrap;
import io.netty.buffer.Unpooled;
import io.netty.channel.Channel;
import io.netty.channel.ChannelFutureListener;
import io.netty.channel.ChannelInitializer;
import io.netty.channel.DefaultEventLoop;
import io.netty.channel.EventLoop;
import io.netty.channel.MultiThreadIoEventLoopGroup;
import io.netty.channel.embedded.EmbeddedChannel;
import io.netty.channel.nio.NioIoHandler;
import io.netty.channel.socket.SocketChannel;
import io.netty.channel.socket.nio.NioServerSocketChannel;
import io.netty.channel.socket.nio.NioSocketChannel;
import io.netty.handler.ssl.util.SelfSignedCertificate;
import org.graalvm.polyglot.Context;
import org.graalvm.polyglot.PolyglotException;
import org.graalvm.polyglot.Value;
import org.junit.jupiter.api.Test;

import java.lang.ref.WeakReference;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

import static io.micronaut.context.python.PythonContextRuntime.PYTHON;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assumptions.assumeTrue;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

final class NettyPythonAsyncioRuntimeTest {

    @Test
    void terminatingANettyLoopFreesItsAdmissionSlotForItsReplacement() throws Exception {
        DefaultEventLoop first = new DefaultEventLoop();
        DefaultEventLoop replacement = new DefaultEventLoop();
        NettyPythonEventLoopProvider provider = new NettyPythonEventLoopProvider();
        PythonAsyncioRuntime.setEventLoopProviders(List.of(provider));
        PythonAsyncioRuntime.setMaxEventLoops(1);
        try {
            PythonEventLoop admitted = provider.call(first, PythonAsyncioRuntime::currentEventLoopForContext);
            assertSame(first, ((NettyPythonEventLoop) admitted).eventLoop());
            assertNull(provider.call(replacement, PythonAsyncioRuntime::currentEventLoopForContext), "the only slot is in use");

            // termination listeners run in the order they were added: this one runs after the runtime's
            CountDownLatch terminated = new CountDownLatch(1);
            first.terminationFuture().addListener(future -> terminated.countDown());
            first.shutdownGracefully(0, 0, TimeUnit.SECONDS);
            assertTrue(terminated.await(10, TimeUnit.SECONDS));

            PythonEventLoop replacing = provider.call(replacement, PythonAsyncioRuntime::currentEventLoopForContext);
            assertNotNull(replacing, "the terminated loop still holds its slot");
            assertSame(replacement, ((NettyPythonEventLoop) replacing).eventLoop());
        } finally {
            PythonAsyncioRuntime.setMaxEventLoops(0);
            PythonAsyncioRuntime.setEventLoopProviders(List.of());
            first.shutdownGracefully(0, 0, TimeUnit.SECONDS);
            replacement.shutdownGracefully(0, 0, TimeUnit.SECONDS).await(10, TimeUnit.SECONDS);
        }
    }

    @Test
    void theContextOfATerminatedNettyLoopIsClosedAndReplacementsDoNotAccumulateContexts() throws Exception {
        List<Context> retired = new ArrayList<>();
        DefaultEventLoop current = new DefaultEventLoop();
        try (ApplicationContext applicationContext = ApplicationContext.run(Map.of(
            "micronaut.python.pool.enabled", true,
            "micronaut.python.pool.size", 1,
            "micronaut.python.pool.max-event-loop-contexts", 1
        ))) {
            PythonPool pool = applicationContext.getBean(PythonPool.class);
            NettyPythonEventLoopProvider provider = applicationContext.getBean(NettyPythonEventLoopProvider.class);
            for (int replacement = 0; replacement < 3; replacement++) {
                DefaultEventLoop loop = current;
                // allocated the way a request does: on the loop thread, through the pool
                Context allocated = loop.submit(() -> provider.call(loop, () -> pool.withContext(context -> {
                    assertEquals(2, context.eval(PYTHON, "1 + 1").asInt());
                    return context;
                }))).get(30, TimeUnit.SECONDS);
                Map<PythonEventLoop, Context> contexts = pool.eventLoopContextsSnapshot();
                assertEquals(List.of(allocated), List.copyOf(contexts.values()), "only the context of the running loop remains");
                retired.forEach(NettyPythonAsyncioRuntimeTest::assertClosed);

                // termination listeners run in the order they were added: this one runs after the pool's
                CountDownLatch terminated = new CountDownLatch(1);
                loop.terminationFuture().addListener(future -> terminated.countDown());
                loop.shutdownGracefully(0, 0, TimeUnit.SECONDS);
                assertTrue(terminated.await(10, TimeUnit.SECONDS));
                assertTrue(pool.eventLoopContextsSnapshot().isEmpty(), "the terminated loop keeps its context in the pool");
                assertClosed(allocated);
                retired.add(allocated);
                current = new DefaultEventLoop();
            }
        } finally {
            // terminating after the pool closed: the listener has nothing left to do
            current.shutdownGracefully(0, 0, TimeUnit.SECONDS).await(10, TimeUnit.SECONDS);
        }
    }

    @Test
    void aDetachedTerminationListenerIsNotRetainedByTheLoop() throws Exception {
        DefaultEventLoop loop = new DefaultEventLoop();
        AtomicBoolean ran = new AtomicBoolean();
        try {
            WeakReference<Runnable> listener = detachedTerminationListener(new NettyPythonEventLoop(loop), ran);
            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(30);
            while (listener.get() != null && System.nanoTime() < deadline) {
                System.gc();
                Thread.sleep(50);
            }
            assertNull(listener.get(), "the running loop retains a detached termination listener");
        } finally {
            loop.shutdownGracefully(0, 0, TimeUnit.SECONDS).await(10, TimeUnit.SECONDS);
        }
        assertFalse(ran.get(), "a detached termination listener ran");
    }

    private static WeakReference<Runnable> detachedTerminationListener(NettyPythonEventLoop loop, AtomicBoolean ran) {
        Runnable listener = () -> ran.set(true);
        loop.onTermination(listener).run();
        return new WeakReference<>(listener);
    }

    @Test
    void aFirstPooledCallOnAnEmbeddedChannelLoopGetsAContext() throws Exception {
        EmbeddedChannel channel = new EmbeddedChannel();
        try (ApplicationContext applicationContext = ApplicationContext.run(Map.of(
            "micronaut.python.pool.enabled", true,
            "micronaut.python.pool.size", 1
        ))) {
            PythonPool pool = applicationContext.getBean(PythonPool.class);
            NettyPythonEventLoopProvider provider = applicationContext.getBean(NettyPythonEventLoopProvider.class);
            // an EmbeddedEventLoop cannot report its termination: the context stays until the pool closes
            int result = provider.call(channel.eventLoop(), () -> pool.withContext(context -> context.eval(PYTHON, "1 + 1").asInt()));
            assertEquals(2, result);
            assertEquals(1, pool.eventLoopContextsSnapshot().size());
        } finally {
            channel.finishAndReleaseAll();
        }
    }

    /**
     * A context closed with cancellation refuses evaluation: closed, or cancelled while it closed.
     */
    private static void assertClosed(Context context) {
        try {
            context.eval(PYTHON, "1");
        } catch (IllegalStateException e) {
            return;
        } catch (PolyglotException e) {
            assertTrue(e.isCancelled(), "unexpected failure of a closed context: " + e);
            return;
        }
        throw new AssertionError("the context of a terminated loop is still open");
    }

    @Test
    void nettyBackedRuntimeRunsSleepAndCallbacksOnEventLoop() throws Exception {
        DefaultEventLoop eventLoop = new DefaultEventLoop();
        Context context = Context.newBuilder(PYTHON).allowAllAccess(true).build();
        PythonAsyncioRuntime.setEventLoopProviders(List.of(new NettyPythonEventLoopProvider()));
        try {
            NettyPythonEventLoopProvider.bind(eventLoop, () -> {
            Value coroutine = context.eval(PYTHON, """
                import asyncio
                import java
                Thread = java.type("java.lang.Thread")
                async def run():
                    loop = asyncio.get_running_loop()
                    future = loop.create_future()
                    before = Thread.currentThread().getName()
                    loop.call_soon(future.set_result, Thread.currentThread().getName())
                    callback_thread = await future
                    await asyncio.sleep(0.001)
                    after = Thread.currentThread().getName()
                    return before + "|" + callback_thread + "|" + after
                run()
                """);

            CompletionStage stage = PythonAsyncioRuntime.toCompletionStage(coroutine);

            String threadNames = stage.toCompletableFuture().get(5, TimeUnit.SECONDS).toString();
            int firstSeparator = threadNames.indexOf('|');
            int secondSeparator = threadNames.indexOf('|', firstSeparator + 1);
            String before = threadNames.substring(0, firstSeparator);
            String callback = threadNames.substring(firstSeparator + 1, secondSeparator);
            String after = threadNames.substring(secondSeparator + 1);
            assertEquals(before, callback);
            assertEquals(before, after);
            assertTrue(before.contains("defaultEventLoop"), before);
            return null;
            });
        } finally {
            PythonAsyncioRuntime.setEventLoopProviders(List.of());
            // the loop first: a callback still finishing on it (the one that completed the stage)
            // must not be cancelled by the close
            eventLoop.shutdownGracefully(0, 15, TimeUnit.SECONDS).syncUninterruptibly();
            context.close(true);
        }
    }

    @Test
    void nettyBackedRuntimeRunsCoroutineStepsInThePropagatedContextOfTheCaller() throws Exception {
        DefaultEventLoop eventLoop = new DefaultEventLoop();
        Context context = Context.newBuilder(PYTHON).allowAllAccess(true).build();
        PythonAsyncioRuntime.setEventLoopProviders(List.of(new NettyPythonEventLoopProvider()));
        try {
            Value coroutine = context.eval(PYTHON, """
                import asyncio
                async def run(reader):
                    before = reader.element()
                    loop = asyncio.get_running_loop()
                    future = loop.create_future()
                    loop.call_soon(future.set_result, None)
                    await future
                    after_callback = reader.element()
                    await asyncio.sleep(0.001)
                    after_sleep = reader.element()
                    return before + "|" + after_callback + "|" + after_sleep
                run
                """).execute(new ElementReader());

            CompletionStage stage = NettyPythonEventLoopProvider.bind(eventLoop, () -> {
                return PropagatedContext.getOrEmpty().plus(new TestElement("E1"))
                    .propagate(() -> PythonAsyncioRuntime.toCompletionStage(coroutine));
            });

            assertEquals("E1|E1|E1", stage.toCompletableFuture().get(5, TimeUnit.SECONDS));
        } finally {
            PythonAsyncioRuntime.setEventLoopProviders(List.of());
            eventLoop.shutdownGracefully(0, 15, TimeUnit.SECONDS).syncUninterruptibly();
            context.close(true);
        }
    }

    @Test
    void nettyBackedRuntimeKeepsTheContextOfATaskResumedByAnotherTask() throws Exception {
        DefaultEventLoop eventLoop = new DefaultEventLoop();
        Context context = Context.newBuilder(PYTHON).allowAllAccess(true).build();
        PythonAsyncioRuntime.setEventLoopProviders(List.of(new NettyPythonEventLoopProvider()));
        try {
            Value coroutines = context.eval(PYTHON, """
                import asyncio
                event = asyncio.Event()

                async def waiter(reader):
                    await event.wait()
                    return "B=" + reader.element()

                async def setter(reader):
                    event.set()
                    await asyncio.sleep(0)
                    return "A=" + reader.element()

                (waiter, setter)
                """);
            ElementReader reader = new ElementReader();

            // B waits for the event under "B"; A sets it under "A": the callback resuming B is scheduled
            // by A's step, and B must still run in its own context
            CompletionStage<?> waiter = startUnder(eventLoop, "B", coroutines.getArrayElement(0).execute(reader));
            CompletionStage<?> setter = startUnder(eventLoop, "A", coroutines.getArrayElement(1).execute(reader));

            assertEquals("A=A", setter.toCompletableFuture().get(5, TimeUnit.SECONDS));
            assertEquals("B=B", waiter.toCompletableFuture().get(5, TimeUnit.SECONDS));
        } finally {
            PythonAsyncioRuntime.setEventLoopProviders(List.of());
            eventLoop.shutdownGracefully(0, 15, TimeUnit.SECONDS).syncUninterruptibly();
            context.close(true);
        }
    }

    @Test
    void nettyBackedRuntimeKeepsTheContextOfACoroutineResumedByAnotherThread() throws Exception {
        DefaultEventLoop eventLoop = new DefaultEventLoop();
        Context context = Context.newBuilder(PYTHON).allowAllAccess(true).build();
        PythonAsyncioRuntime.setEventLoopProviders(List.of(new NettyPythonEventLoopProvider()));
        try {
            Value target = context.eval(PYTHON, """
                class Target:
                    pass
                Target()
                """);
            PythonCoercion.putMember(target, "reader", PythonCoercion.asyncMemberValue(target, new ElementReader()));
            Value coroutine = context.eval(PYTHON, """
                async def run(target):
                    before = target.reader.element()
                    delayed = await target.reader.delayed()
                    after = target.reader.element()
                    return before + "/" + delayed + "/" + after
                run
                """).execute(target);

            // the awaited stage completes on a thread of its own, which has no context
            CompletionStage<?> stage = startUnder(eventLoop, "E2", coroutine);

            assertEquals("E2/d/E2", stage.toCompletableFuture().get(5, TimeUnit.SECONDS));
        } finally {
            PythonAsyncioRuntime.setEventLoopProviders(List.of());
            eventLoop.shutdownGracefully(0, 15, TimeUnit.SECONDS).syncUninterruptibly();
            context.close(true);
        }
    }

    private static CompletionStage<?> startUnder(EventLoop eventLoop, String element, Value coroutine) {
        return NettyPythonEventLoopProvider.bind(eventLoop, () -> {
            return PropagatedContext.getOrEmpty().plus(new TestElement(element))
                .propagate(() -> PythonAsyncioRuntime.toCompletionStage(coroutine));
        });
    }

    @Test
    void nettyBackedRuntimeRunsCreateDatagramEndpoint() throws Exception {
        MultiThreadIoEventLoopGroup eventLoopGroup = new MultiThreadIoEventLoopGroup(1, NioIoHandler.newFactory());
        EventLoop eventLoop = eventLoopGroup.next();
        ExecutorService executorService = Executors.newSingleThreadExecutor();
        Context context = Context.newBuilder(PYTHON).allowAllAccess(true).build();
        PythonAsyncioRuntime.setEventLoopProviders(List.of(new NettyPythonEventLoopProvider()));
        PythonAsyncioRuntime.setExecutorService(executorService);
        try {
            NettyPythonEventLoopProvider.bind(eventLoop, () -> {
            Value coroutine = context.eval(PYTHON, """
                import asyncio
                class Server(asyncio.DatagramProtocol):
                    def connection_made(self, transport):
                        self.transport = transport
                    def datagram_received(self, data, addr):
                        self.transport.sendto(b"echo:" + data, addr)
                class Client(asyncio.DatagramProtocol):
                    def __init__(self, done):
                        self.done = done
                    def connection_made(self, transport):
                        transport.sendto(b"ok")
                    def datagram_received(self, data, addr):
                        self.done.set_result(data.decode())
                async def run():
                    loop = asyncio.get_running_loop()
                    server_transport, _ = await loop.create_datagram_endpoint(Server, local_addr=("127.0.0.1", 0))
                    assert server_transport.get_extra_info("micronaut.netty") is True
                    done = loop.create_future()
                    client_transport, _ = await loop.create_datagram_endpoint(lambda: Client(done), remote_addr=server_transport.get_extra_info("sockname"))
                    assert client_transport.get_extra_info("micronaut.netty") is True
                    try:
                        return await done
                    finally:
                        client_transport.close()
                        server_transport.close()
                run()
                """);

            CompletionStage stage = PythonAsyncioRuntime.toCompletionStage(coroutine);

            assertEquals("echo:ok", stage.toCompletableFuture().get(5, TimeUnit.SECONDS));
            return null;
            });
        } finally {
            PythonAsyncioRuntime.setExecutorService(null);
            PythonAsyncioRuntime.setEventLoopProviders(List.of());
            executorService.shutdownNow();
            // the loop first: a callback still finishing on it (the one that completed the stage)
            // must not be cancelled by the close
            eventLoopGroup.shutdownGracefully(0, 15, TimeUnit.SECONDS).syncUninterruptibly();
            context.close(true);
        }
    }

    @Test
    void nettyBackedRuntimeRunsCreateConnectionAndCreateServer() throws Exception {
        MultiThreadIoEventLoopGroup eventLoopGroup = new MultiThreadIoEventLoopGroup(1, NioIoHandler.newFactory());
        EventLoop eventLoop = eventLoopGroup.next();
        Context context = Context.newBuilder(PYTHON).allowAllAccess(true).build();
        PythonAsyncioRuntime.setEventLoopProviders(List.of(new NettyPythonEventLoopProvider()));
        try {
            NettyPythonEventLoopProvider.bind(eventLoop, () -> {
            Value coroutine = context.eval(PYTHON, """
                import asyncio
                class Echo(asyncio.Protocol):
                    def connection_made(self, transport):
                        assert transport.get_extra_info("micronaut.netty") is True
                        self.transport = transport
                    def data_received(self, data):
                        self.transport.write(b"echo:" + data)
                        self.transport.close()
                class Client(asyncio.Protocol):
                    def __init__(self, done):
                        self.done = done
                    def connection_made(self, transport):
                        assert transport.get_extra_info("micronaut.netty") is True
                        self.transport = transport
                        transport.write(b"ok")
                    def data_received(self, data):
                        self.done.set_result(data.decode())
                    def connection_lost(self, exc):
                        pass
                async def run():
                    loop = asyncio.get_running_loop()
                    server = await loop.create_server(Echo, "127.0.0.1", 0)
                    done = loop.create_future()
                    transport, _ = await loop.create_connection(lambda: Client(done), *server.sockets[0].getsockname())
                    try:
                        return await done
                    finally:
                        transport.close()
                        server.close()
                        await server.wait_closed()
                run()
                """);

            CompletionStage stage = PythonAsyncioRuntime.toCompletionStage(coroutine);

            assertEquals("echo:ok", stage.toCompletableFuture().get(5, TimeUnit.SECONDS));
            return null;
            });
        } finally {
            PythonAsyncioRuntime.setEventLoopProviders(List.of());
            // the loop first: a callback still finishing on it (the one that completed the stage)
            // must not be cancelled by the close
            eventLoopGroup.shutdownGracefully(0, 15, TimeUnit.SECONDS).syncUninterruptibly();
            context.close(true);
        }
    }

    @Test
    void nettyBackedRuntimeConnectsOverIpv6() throws Exception {
        assumeTrue(ipv6Loopback(), "IPv6 loopback is not available");
        MultiThreadIoEventLoopGroup eventLoopGroup = new MultiThreadIoEventLoopGroup(1, NioIoHandler.newFactory());
        EventLoop eventLoop = eventLoopGroup.next();
        Context context = Context.newBuilder(PYTHON).allowAllAccess(true).build();
        PythonAsyncioRuntime.setEventLoopProviders(List.of(new NettyPythonEventLoopProvider()));
        try {
            NettyPythonEventLoopProvider.bind(eventLoop, () -> {
            Value coroutine = context.eval(PYTHON, """
                import asyncio
                import socket
                class Echo(asyncio.Protocol):
                    def connection_made(self, transport):
                        self.transport = transport
                    def data_received(self, data):
                        self.transport.write(b"echo:" + data)
                        self.transport.close()
                class Client(asyncio.Protocol):
                    def __init__(self, done):
                        self.done = done
                    def connection_made(self, transport):
                        self.peer = transport.get_extra_info("peername")
                        transport.write(b"ok")
                    def data_received(self, data):
                        self.done.set_result(data.decode() + " via " + self.peer[0])
                    def connection_lost(self, exc):
                        pass
                async def run():
                    loop = asyncio.get_running_loop()
                    # family=AF_INET6 and an IPv6 literal used to fall off the Netty path onto polled sockets
                    server = await loop.create_server(Echo, "::1", 0, family=socket.AF_INET6)
                    host, port, *_ = server.sockets[0].getsockname()
                    done = loop.create_future()
                    transport, _ = await loop.create_connection(lambda: Client(done), host, port, family=socket.AF_INET6)
                    assert transport.get_extra_info("micronaut.netty") is True
                    try:
                        return await done
                    finally:
                        transport.close()
                        server.close()
                        await server.wait_closed()
                run()
                """);

            CompletionStage stage = PythonAsyncioRuntime.toCompletionStage(coroutine);

            String result = (String) stage.toCompletableFuture().get(5, TimeUnit.SECONDS);
            assertTrue(result.startsWith("echo:ok via "), result);
            assertTrue(result.contains(":"), "expected an IPv6 peer address: " + result);
            return null;
            });
        } finally {
            PythonAsyncioRuntime.setEventLoopProviders(List.of());
            // the loop first: a callback still finishing on it (the one that completed the stage)
            // must not be cancelled by the close
            eventLoopGroup.shutdownGracefully(0, 15, TimeUnit.SECONDS).syncUninterruptibly();
            context.close(true);
        }
    }

    @Test
    void nettyBackedRuntimeRunsDatagramsOverIpv6() throws Exception {
        assumeTrue(ipv6Loopback(), "IPv6 loopback is not available");
        MultiThreadIoEventLoopGroup eventLoopGroup = new MultiThreadIoEventLoopGroup(1, NioIoHandler.newFactory());
        EventLoop eventLoop = eventLoopGroup.next();
        ExecutorService executorService = Executors.newSingleThreadExecutor();
        Context context = Context.newBuilder(PYTHON).allowAllAccess(true).build();
        PythonAsyncioRuntime.setEventLoopProviders(List.of(new NettyPythonEventLoopProvider()));
        PythonAsyncioRuntime.setExecutorService(executorService);
        try {
            NettyPythonEventLoopProvider.bind(eventLoop, () -> {
            Value coroutine = context.eval(PYTHON, """
                import asyncio
                import socket
                class Server(asyncio.DatagramProtocol):
                    def connection_made(self, transport):
                        self.transport = transport
                    def datagram_received(self, data, addr):
                        self.transport.sendto(b"echo:" + data, addr)
                class Client(asyncio.DatagramProtocol):
                    def __init__(self, done, peer):
                        self.done = done
                        self.peer = peer
                    def connection_made(self, transport):
                        # asyncio's four-element IPv6 tuple (host, port, flowinfo, scope_id) is accepted
                        assert len(self.peer) == 4, self.peer
                        transport.sendto(b"ok", tuple(self.peer))
                    def datagram_received(self, data, addr):
                        self.done.set_result(data.decode())
                async def run():
                    loop = asyncio.get_running_loop()
                    server_transport, _ = await loop.create_datagram_endpoint(Server, local_addr=("::1", 0), family=socket.AF_INET6)
                    sockname = server_transport.get_extra_info("sockname")
                    host, port, *_ = sockname
                    done = loop.create_future()
                    client_transport, _ = await loop.create_datagram_endpoint(lambda: Client(done, sockname), remote_addr=(host, port), family=socket.AF_INET6)
                    try:
                        return await done
                    finally:
                        client_transport.close()
                        server_transport.close()
                run()
                """);

            CompletionStage stage = PythonAsyncioRuntime.toCompletionStage(coroutine);

            assertEquals("echo:ok", stage.toCompletableFuture().get(5, TimeUnit.SECONDS));
            return null;
            });
        } finally {
            PythonAsyncioRuntime.setExecutorService(null);
            PythonAsyncioRuntime.setEventLoopProviders(List.of());
            executorService.shutdownNow();
            // the loop first: a callback still finishing on it (the one that completed the stage)
            // must not be cancelled by the close
            eventLoopGroup.shutdownGracefully(0, 15, TimeUnit.SECONDS).syncUninterruptibly();
            context.close(true);
        }
    }

    @Test
    void pythonSocketsCannotBeAdoptedByTheNettyLoop() throws Exception {
        MultiThreadIoEventLoopGroup eventLoopGroup = new MultiThreadIoEventLoopGroup(1, NioIoHandler.newFactory());
        EventLoop eventLoop = eventLoopGroup.next();
        Context context = Context.newBuilder(PYTHON).allowAllAccess(true).build();
        PythonAsyncioRuntime.setEventLoopProviders(List.of(new NettyPythonEventLoopProvider()));
        try {
            NettyPythonEventLoopProvider.bind(eventLoop, () -> {
            Value coroutine = context.eval(PYTHON, """
                import asyncio
                import socket
                async def run():
                    loop = asyncio.get_running_loop()
                    with socket.socket() as sock:
                        try:
                            await loop.connect_accepted_socket(asyncio.Protocol, sock)
                        except NotImplementedError as exc:
                            return str(exc)
                run()
                """);

            CompletionStage stage = PythonAsyncioRuntime.toCompletionStage(coroutine);

            String message = (String) stage.toCompletableFuture().get(5, TimeUnit.SECONDS);
            assertTrue(message.contains("connect_accepted_socket with a Python socket"), message);
            return null;
            });
        } finally {
            PythonAsyncioRuntime.setEventLoopProviders(List.of());
            // the loop first: a callback still finishing on it (the one that completed the stage)
            // must not be cancelled by the close
            eventLoopGroup.shutdownGracefully(0, 15, TimeUnit.SECONDS).syncUninterruptibly();
            context.close(true);
        }
    }

    @Test
    void aChannelAcceptedOnAnotherEventLoopCannotBeAdopted() throws Exception {
        MultiThreadIoEventLoopGroup acceptingGroup = new MultiThreadIoEventLoopGroup(1, NioIoHandler.newFactory());
        MultiThreadIoEventLoopGroup otherGroup = new MultiThreadIoEventLoopGroup(1, NioIoHandler.newFactory());
        Context context = Context.newBuilder(PYTHON).allowAllAccess(true).build();
        CompletableFuture<Channel> acceptedChannel = new CompletableFuture<>();
        Channel[] channels = new Channel[2];
        PythonAsyncioRuntime.setEventLoopProviders(List.of(new NettyPythonEventLoopProvider()));
        try {
            channels[0] = new ServerBootstrap()
                .group(acceptingGroup.next())
                .channel(NioServerSocketChannel.class)
                .childHandler(new ChannelInitializer<SocketChannel>() {
                    @Override
                    protected void initChannel(SocketChannel channel) {
                        acceptedChannel.complete(channel);
                    }
                })
                .bind("127.0.0.1", 0)
                .syncUninterruptibly()
                .channel();
            channels[1] = new Bootstrap()
                .group(acceptingGroup.next())
                .channel(NioSocketChannel.class)
                .handler(new ChannelInitializer<SocketChannel>() {
                    @Override
                    protected void initChannel(SocketChannel channel) {
                        // no handlers: the channel only has to exist on the other event loop
                    }
                })
                .connect((InetSocketAddress) channels[0].localAddress())
                .syncUninterruptibly()
                .channel();
            Channel accepted = acceptedChannel.get(5, TimeUnit.SECONDS);
            // adopted from a loop that did not accept it: refused, not re-piped from the wrong loop
            String outcome = NettyPythonEventLoopProvider.bind(otherGroup.next(), () -> {
                Value coroutine = context.eval(PYTHON, """
                    import asyncio
                    class Proto(asyncio.Protocol):
                        pass
                    async def run(channel):
                        try:
                            await asyncio.get_running_loop().connect_accepted_socket(Proto, channel)
                            return "adopted"
                        except Exception as e:
                            return "refused" if "another event loop" in str(e) else repr(e)
                    run
                    """).execute(accepted);
                return (String) PythonAsyncioRuntime.toCompletionStage(coroutine).toCompletableFuture().get(5, TimeUnit.SECONDS);
            });
            assertEquals("refused", outcome);
            assertTrue(accepted.isOpen(), "the refused channel was closed by the wrong loop");
        } finally {
            PythonAsyncioRuntime.setEventLoopProviders(List.of());
            for (Channel channel : channels) {
                if (channel != null) {
                    channel.close();
                }
            }
            acceptingGroup.shutdownGracefully(0, 15, TimeUnit.SECONDS).syncUninterruptibly();
            otherGroup.shutdownGracefully(0, 15, TimeUnit.SECONDS).syncUninterruptibly();
            context.close(true);
        }
    }

    private static boolean ipv6Loopback() {
        try (java.net.ServerSocket probe = new java.net.ServerSocket()) {
            probe.bind(new InetSocketAddress(InetAddress.getByName("::1"), 0));
            return true;
        } catch (java.io.IOException e) {
            return false;
        }
    }

    @Test
    void rejectsPythonSslContextObjectsBeforeConnecting() throws Exception {
        MultiThreadIoEventLoopGroup eventLoopGroup = new MultiThreadIoEventLoopGroup(1, NioIoHandler.newFactory());
        EventLoop eventLoop = eventLoopGroup.next();
        Context context = Context.newBuilder(PYTHON).allowAllAccess(true).build();
        PythonAsyncioRuntime.setEventLoopProviders(List.of(new NettyPythonEventLoopProvider()));
        try {
            NettyPythonEventLoopProvider.bind(eventLoop, () -> {
            Value coroutine = context.eval(PYTHON, """
                import asyncio
                import ssl
                async def run():
                    await asyncio.open_connection("127.0.0.1", 1, ssl=ssl.create_default_context())
                run()
                """);

            CompletionStage stage = PythonAsyncioRuntime.toCompletionStage(coroutine);

            Exception exception = assertThrows(Exception.class, () -> stage.toCompletableFuture().get(5, TimeUnit.SECONDS));
            assertTrue(exception.getCause().getMessage().contains("Python ssl.SSLContext is not supported"));
            return null;
            });
        } finally {
            PythonAsyncioRuntime.setEventLoopProviders(List.of());
            // the loop first: a callback still finishing on it (the one that completed the stage)
            // must not be cancelled by the close
            eventLoopGroup.shutdownGracefully(0, 15, TimeUnit.SECONDS).syncUninterruptibly();
            context.close(true);
        }
    }

    @Test
    void gracefulShutdownClosesTrackedNettyServers() throws Exception {
        MultiThreadIoEventLoopGroup eventLoopGroup = new MultiThreadIoEventLoopGroup(1, NioIoHandler.newFactory());
        EventLoop eventLoop = eventLoopGroup.next();
        Context context = Context.newBuilder(PYTHON).allowAllAccess(true).build();
        NettyPythonEventLoopProvider provider = new NettyPythonEventLoopProvider();
        PythonAsyncioRuntime.setEventLoopProviders(List.of(provider));
        try {
            // bound through the provider: its shutdown closes the channels opened under it
            provider.call(eventLoop, () -> {
            Value coroutine = context.eval(PYTHON, """
                import asyncio
                class Hold(asyncio.Protocol):
                    pass
                async def run():
                    server = await asyncio.get_running_loop().create_server(Hold, "127.0.0.1", 0)
                    return server.sockets[0].getsockname()[1]
                run()
                """);

            int port = ((Number) PythonAsyncioRuntime.toCompletionStage(coroutine).toCompletableFuture().get(5, TimeUnit.SECONDS)).intValue();
            provider.shutdownGracefully().toCompletableFuture().get(5, TimeUnit.SECONDS);

            assertThrows(Exception.class, () -> {
                try (Socket socket = new Socket(InetAddress.getLoopbackAddress(), port)) {
                    socket.getOutputStream().write(1);
                }
            });
            return null;
            });
        } finally {
            PythonAsyncioRuntime.setEventLoopProviders(List.of());
            // the loop first: a callback still finishing on it (the one that completed the stage)
            // must not be cancelled by the close
            eventLoopGroup.shutdownGracefully(0, 15, TimeUnit.SECONDS).syncUninterruptibly();
            context.close(true);
        }
    }

    @Test
    void nettyBackedRuntimeRunsConnectAcceptedSocket() throws Exception {
        MultiThreadIoEventLoopGroup eventLoopGroup = new MultiThreadIoEventLoopGroup(1, NioIoHandler.newFactory());
        EventLoop eventLoop = eventLoopGroup.next();
        Context context = Context.newBuilder(PYTHON).allowAllAccess(true).build();
        CompletableFuture<Channel> acceptedChannel = new CompletableFuture<>();
        Channel[] serverChannel = new Channel[1];
        Channel[] clientChannel = new Channel[1];
        Channel[] accepted = new Channel[1];
        PythonAsyncioRuntime.setEventLoopProviders(List.of(new NettyPythonEventLoopProvider()));
        try {
            NettyPythonEventLoopProvider.bind(eventLoop, () -> {
            serverChannel[0] = new ServerBootstrap()
                .group(eventLoop)
                .channel(NioServerSocketChannel.class)
                .childHandler(new ChannelInitializer<SocketChannel>() {
                    @Override
                    protected void initChannel(SocketChannel channel) {
                        acceptedChannel.complete(channel);
                    }
                })
                .bind("127.0.0.1", 0)
                .syncUninterruptibly()
                .channel();
            clientChannel[0] = new Bootstrap()
                .group(eventLoop)
                .channel(NioSocketChannel.class)
                .handler(new ChannelInitializer<SocketChannel>() {
                    @Override
                    protected void initChannel(SocketChannel channel) {
                        // no handlers: the channel only has to exist on the other event loop
                    }
                })
                .connect((InetSocketAddress) serverChannel[0].localAddress())
                .syncUninterruptibly()
                .channel();
            accepted[0] = acceptedChannel.get(5, TimeUnit.SECONDS);
            CompletableFuture<Boolean> ready = new CompletableFuture<>();
            Channel client = clientChannel[0];
            Value coroutine = context.eval(PYTHON, """
                import asyncio
                class Accepted(asyncio.Protocol):
                    def __init__(self, done):
                        self.done = done
                    def connection_made(self, transport):
                        assert transport.get_extra_info("micronaut.netty") is True
                        self.transport = transport
                    def data_received(self, data):
                        self.done.set_result(data.decode())
                async def run(accepted, ready):
                    loop = asyncio.get_running_loop()
                    done = loop.create_future()
                    transport, _ = await loop.connect_accepted_socket(lambda: Accepted(done), accepted)
                    # the transport's handler would keep every read: adopting its channel again is refused
                    try:
                        await loop.connect_accepted_socket(lambda: Accepted(loop.create_future()), transport._java)
                        refused = "adopted twice"
                    except Exception as e:
                        refused = "refused" if "already served by an asyncio transport" in str(e) else repr(e)
                    if refused != "refused":
                        ready.complete(True)
                        transport.close()
                        return refused
                    ready.complete(True)
                    try:
                        return await done
                    finally:
                        transport.close()
                run
                """).execute(accepted[0], ready);

            CompletionStage stage = PythonAsyncioRuntime.toCompletionStage(coroutine);
            assertTrue(ready.get(5, TimeUnit.SECONDS));
            eventLoop.execute(() -> client.writeAndFlush(Unpooled.wrappedBuffer(new byte[] {'o', 'k'}))
                .addListener(ChannelFutureListener.FIRE_EXCEPTION_ON_FAILURE));

            assertEquals("ok", stage.toCompletableFuture().get(5, TimeUnit.SECONDS));
            return null;
            });
        } finally {
            PythonAsyncioRuntime.setEventLoopProviders(List.of());
            close(clientChannel[0]);
            close(accepted[0]);
            close(serverChannel[0]);
            // the loop first: a callback still finishing on it (the one that completed the stage)
            // must not be cancelled by the close
            eventLoopGroup.shutdownGracefully(0, 15, TimeUnit.SECONDS).syncUninterruptibly();
            context.close(true);
        }
    }

    @Test
    void nettyBackedRuntimeRunsStreamServerAndClient() throws Exception {
        MultiThreadIoEventLoopGroup eventLoopGroup = new MultiThreadIoEventLoopGroup(1, NioIoHandler.newFactory());
        EventLoop eventLoop = eventLoopGroup.next();
        ExecutorService executorService = Executors.newSingleThreadExecutor();
        Context context = Context.newBuilder(PYTHON).allowAllAccess(true).build();
        PythonAsyncioRuntime.setEventLoopProviders(List.of(new NettyPythonEventLoopProvider()));
        PythonAsyncioRuntime.setExecutorService(executorService);
        try {
            NettyPythonEventLoopProvider.bind(eventLoop, () -> {
            Value coroutine = context.eval(PYTHON, """
                import asyncio
                async def handle(reader, writer):
                    assert writer.transport.get_extra_info("micronaut.netty") is True
                    data = await reader.read(2)
                    writer.write(b"hi" + data)
                    await writer.drain()
                    writer.close()
                async def run():
                    server = await asyncio.start_server(handle, "127.0.0.1", 0)
                    reader, writer = await asyncio.open_connection(*server.sockets[0].getsockname())
                    assert writer.transport.get_extra_info("micronaut.netty") is True
                    try:
                        writer.write(b"ok")
                        await writer.drain()
                        return (await reader.read(4)).decode()
                    finally:
                        writer.close()
                        server.close()
                        await server.wait_closed()
                run()
                """);

            CompletionStage stage = PythonAsyncioRuntime.toCompletionStage(coroutine);

            assertEquals("hiok", stage.toCompletableFuture().get(5, TimeUnit.SECONDS));
            return null;
            });
        } finally {
            PythonAsyncioRuntime.setExecutorService(null);
            PythonAsyncioRuntime.setEventLoopProviders(List.of());
            executorService.shutdownNow();
            // the loop first: a callback still finishing on it (the one that completed the stage)
            // must not be cancelled by the close
            eventLoopGroup.shutdownGracefully(0, 15, TimeUnit.SECONDS).syncUninterruptibly();
            context.close(true);
        }
    }

    @Test
    void nettyBackedRuntimeRunsTlsStreamServerAndClient() throws Exception {
        MultiThreadIoEventLoopGroup eventLoopGroup = new MultiThreadIoEventLoopGroup(1, NioIoHandler.newFactory());
        EventLoop eventLoop = eventLoopGroup.next();
        ExecutorService executorService = Executors.newSingleThreadExecutor();
        Context context = Context.newBuilder(PYTHON).allowAllAccess(true).build();
        SelfSignedCertificate certificate = new SelfSignedCertificate("localhost");
        PythonAsyncioRuntime.setEventLoopProviders(List.of(new NettyPythonEventLoopProvider()));
        PythonAsyncioRuntime.setExecutorService(executorService);
        try {
            NettyPythonEventLoopProvider.bind(eventLoop, () -> {
            Value coroutine = context.eval(PYTHON, """
                import asyncio
                async def handle(reader, writer):
                    assert writer.transport.get_extra_info("micronaut.netty") is True
                    assert writer.transport.get_extra_info("ssl_object") is not None
                    assert writer.transport.can_write_eof() is False
                    data = await reader.read(2)
                    writer.write(b"tls:" + data)
                    await writer.drain()
                    writer.close()
                async def run(certfile, keyfile):
                    server_ssl = {"certfile": certfile, "keyfile": keyfile}
                    client_ssl = {"trust_all": True}
                    server = await asyncio.start_server(handle, "127.0.0.1", 0, ssl=server_ssl)
                    reader, writer = await asyncio.open_connection(*server.sockets[0].getsockname(), ssl=client_ssl, server_hostname="localhost")
                    assert writer.transport.get_extra_info("micronaut.netty") is True
                    assert writer.transport.get_extra_info("ssl_object") is not None
                    assert writer.transport.get_extra_info("cipher") is not None
                    assert writer.transport.can_write_eof() is False
                    try:
                        writer.write(b"ok")
                        await writer.drain()
                        return (await reader.read(6)).decode()
                    finally:
                        writer.close()
                        server.close()
                        await server.wait_closed()
                run
                """).execute(certificate.certificate().getAbsolutePath(), certificate.privateKey().getAbsolutePath());

            CompletionStage stage = PythonAsyncioRuntime.toCompletionStage(coroutine);

            assertEquals("tls:ok", stage.toCompletableFuture().get(5, TimeUnit.SECONDS));
            return null;
            });
        } finally {
            PythonAsyncioRuntime.setExecutorService(null);
            PythonAsyncioRuntime.setEventLoopProviders(List.of());
            executorService.shutdownNow();
            certificate.delete();
            // the loop first: a callback still finishing on it (the one that completed the stage)
            // must not be cancelled by the close
            eventLoopGroup.shutdownGracefully(0, 15, TimeUnit.SECONDS).syncUninterruptibly();
            context.close(true);
        }
    }

    @Test
    void tlsClientRejectsACertificateOfAnotherHost() throws Exception {
        MultiThreadIoEventLoopGroup eventLoopGroup = new MultiThreadIoEventLoopGroup(1, NioIoHandler.newFactory());
        EventLoop eventLoop = eventLoopGroup.next();
        ExecutorService executorService = Executors.newSingleThreadExecutor();
        Context context = Context.newBuilder(PYTHON).allowAllAccess(true).build();
        SelfSignedCertificate certificate = new SelfSignedCertificate("localhost");
        PythonAsyncioRuntime.setEventLoopProviders(List.of(new NettyPythonEventLoopProvider()));
        PythonAsyncioRuntime.setExecutorService(executorService);
        try {
            NettyPythonEventLoopProvider.bind(eventLoop, () -> {
                Value coroutine = context.eval(PYTHON, """
                    import asyncio
                    async def handle(reader, writer):
                        writer.write(b"ok")
                        await writer.drain()
                        writer.close()
                    async def connect(port, cafile, hostname):
                        try:
                            reader, writer = await asyncio.open_connection("127.0.0.1", port, ssl={"cafile": cafile}, server_hostname=hostname)
                        except OSError:
                            return "rejected"
                        try:
                            return (await reader.read(2)).decode()
                        finally:
                            writer.close()
                    async def run(certfile, keyfile):
                        server = await asyncio.start_server(handle, "127.0.0.1", 0, ssl={"certfile": certfile, "keyfile": keyfile})
                        port = server.sockets[0].getsockname()[1]
                        try:
                            # the certificate is trusted, but it names another host
                            other = await connect(port, certfile, "example.com")
                            same = await connect(port, certfile, "localhost")
                            return other + "|" + same
                        finally:
                            server.close()
                            await server.wait_closed()
                    run
                    """).execute(certificate.certificate().getAbsolutePath(), certificate.privateKey().getAbsolutePath());

                CompletionStage stage = PythonAsyncioRuntime.toCompletionStage(coroutine);

                assertEquals("rejected|ok", stage.toCompletableFuture().get(10, TimeUnit.SECONDS));
                return null;
            });
        } finally {
            PythonAsyncioRuntime.setExecutorService(null);
            PythonAsyncioRuntime.setEventLoopProviders(List.of());
            executorService.shutdownNow();
            certificate.delete();
            eventLoopGroup.shutdownGracefully(0, 15, TimeUnit.SECONDS).syncUninterruptibly();
            context.close(true);
        }
    }

    @Test
    void nettyBackedRuntimeRunsUnixServerAndClient() throws Exception {
        MultiThreadIoEventLoopGroup eventLoopGroup = new MultiThreadIoEventLoopGroup(1, NioIoHandler.newFactory());
        EventLoop eventLoop = eventLoopGroup.next();
        Context context = Context.newBuilder(PYTHON).allowAllAccess(true).build();
        Path socketPath = Files.createTempDirectory("mn-python-netty").resolve("asyncio.sock");
        Files.deleteIfExists(socketPath);
        PythonAsyncioRuntime.setEventLoopProviders(List.of(new NettyPythonEventLoopProvider()));
        try {
            NettyPythonEventLoopProvider.bind(eventLoop, () -> {
            Value coroutine = context.eval(PYTHON, """
                import asyncio
                class Echo(asyncio.Protocol):
                    def connection_made(self, transport):
                        assert transport.get_extra_info("micronaut.netty") is True
                        self.transport = transport
                    def data_received(self, data):
                        self.transport.write(b"uds:" + data)
                        self.transport.close()
                class Client(asyncio.Protocol):
                    def __init__(self, done):
                        self.done = done
                    def connection_made(self, transport):
                        assert transport.get_extra_info("micronaut.netty") is True
                        self.transport = transport
                        transport.write(b"ok")
                    def data_received(self, data):
                        self.done.set_result(data.decode())
                async def run(path):
                    loop = asyncio.get_running_loop()
                    server = await loop.create_unix_server(Echo, path)
                    done = loop.create_future()
                    transport, _ = await loop.create_unix_connection(lambda: Client(done), path)
                    try:
                        return await done
                    finally:
                        transport.close()
                        server.close()
                        await server.wait_closed()
                run
                """).execute(socketPath.toString());

            CompletionStage stage = PythonAsyncioRuntime.toCompletionStage(coroutine);

            assertEquals("uds:ok", stage.toCompletableFuture().get(5, TimeUnit.SECONDS));
            return null;
            });
        } finally {
            PythonAsyncioRuntime.setEventLoopProviders(List.of());
            // the loop first: a callback still finishing on it (the one that completed the stage)
            // must not be cancelled by the close
            eventLoopGroup.shutdownGracefully(0, 15, TimeUnit.SECONDS).syncUninterruptibly();
            context.close(true);
            Files.deleteIfExists(socketPath);
            Files.deleteIfExists(socketPath.getParent());
        }
    }

    private static void close(Channel channel) {
        if (channel != null && channel.isOpen()) {
            channel.close().addListener(ChannelFutureListener.FIRE_EXCEPTION_ON_FAILURE);
        }
    }

    /**
     * A propagated context element the coroutine steps read.
     *
     * @param name The element name
     */
    public record TestElement(String name) implements PropagatedContextElement {
    }

    /**
     * Reads the element of the propagated context of the calling thread.
     */
    public static final class ElementReader {

        public String element() {
            return PropagatedContext.getOrEmpty().find(TestElement.class).map(TestElement::name).orElse("none");
        }

        public CompletionStage<String> delayed() {
            return CompletableFuture.supplyAsync(() -> "d", CompletableFuture.delayedExecutor(20, TimeUnit.MILLISECONDS));
        }
    }
}
