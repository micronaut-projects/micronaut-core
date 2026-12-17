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
package io.micronaut.context.python.netty;

import io.micronaut.context.python.PythonEventLoop;
import io.micronaut.http.netty.channel.ChannelPipelineCustomizer;
import io.micronaut.http.server.netty.NettyServerCustomizer;
import io.netty.buffer.ByteBuf;
import io.netty.buffer.CompositeByteBuf;
import io.netty.buffer.Unpooled;
import io.netty.channel.ChannelHandlerContext;
import io.netty.channel.ChannelInboundHandlerAdapter;
import io.netty.channel.DefaultEventLoop;
import io.netty.channel.embedded.EmbeddedChannel;
import io.netty.handler.timeout.IdleStateEvent;
import io.netty.handler.timeout.IdleStateHandler;
import io.netty.resolver.AddressResolverGroup;
import org.graalvm.polyglot.Context;
import org.graalvm.polyglot.Value;
import org.junit.jupiter.api.Test;

import java.net.InetSocketAddress;
import java.net.UnixDomainSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

import static io.micronaut.context.python.PythonContextRuntime.PYTHON;
import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

final class NettyPythonEventLoopProviderTest {

    @Test
    void exposesBoundNettyEventLoopForCurrentThread() {
        DefaultEventLoop eventLoop = new DefaultEventLoop();
        try {
            NettyPythonEventLoopProvider provider = new NettyPythonEventLoopProvider();
            assertFalse(provider.current().isPresent());

            NettyPythonEventLoopProvider.bind(eventLoop, () -> {
                Optional<PythonEventLoop> current = provider.current();
                assertTrue(current.isPresent());
                assertFalse(current.get().inEventLoop());
            });

            assertFalse(provider.current().isPresent());
        } finally {
            eventLoop.shutdownGracefully().syncUninterruptibly();
        }
    }

    @Test
    void schedulesCallbacksOnNettyEventLoop() throws Exception {
        DefaultEventLoop eventLoop = new DefaultEventLoop();
        try {
            CountDownLatch latch = new CountDownLatch(1);
            NettyPythonEventLoop pythonEventLoop = new NettyPythonEventLoop(eventLoop);

            java.util.concurrent.ScheduledFuture<?> ignored = pythonEventLoop.schedule(latch::countDown, 1, TimeUnit.MILLISECONDS);

            assertTrue(latch.await(1, TimeUnit.SECONDS));
        } finally {
            eventLoop.shutdownGracefully().syncUninterruptibly();
        }
    }

    @Test
    void cancelsScheduledCallbacksOnNettyEventLoop() throws Exception {
        DefaultEventLoop eventLoop = new DefaultEventLoop();
        try {
            AtomicBoolean invoked = new AtomicBoolean();
            NettyPythonEventLoop pythonEventLoop = new NettyPythonEventLoop(eventLoop);

            ScheduledFuture<?> future = pythonEventLoop.schedule(() -> invoked.set(true), 50, TimeUnit.MILLISECONDS);
            assertTrue(future.cancel(false));

            Thread.sleep(100);
            assertFalse(invoked.get());
        } finally {
            eventLoop.shutdownGracefully().syncUninterruptibly();
        }
    }

    @Test
    void cachesResolverGroupPerEventLoop() {
        DefaultEventLoop eventLoop = new DefaultEventLoop();
        try {
            NettyPythonEventLoopSupport support = new NettyPythonEventLoopSupport();

            AddressResolverGroup<InetSocketAddress> first = support.resolver(eventLoop);
            AddressResolverGroup<InetSocketAddress> second = support.resolver(eventLoop);

            assertSame(first, second);
            support.closeAll().toCompletableFuture().join();
        } finally {
            eventLoop.shutdownGracefully().syncUninterruptibly();
        }
    }

    @Test
    void reusePortRequiresNativeEventLoopSupport() {
        DefaultEventLoop eventLoop = new DefaultEventLoop();
        try {
            NettyPythonEventLoopSupport support = new NettyPythonEventLoopSupport();

            assertNull(support.reusePortOption(eventLoop));
        } finally {
            eventLoop.shutdownGracefully().syncUninterruptibly();
        }
    }

    @Test
    void serverCustomizerBindsEventLoopAroundMicronautInboundHandlerOfAnHttp3Stream() {
        NettyPythonEventLoopProvider provider = new NettyPythonEventLoopProvider();
        AtomicBoolean sawBoundEventLoop = new AtomicBoolean();
        EmbeddedChannel channel = new EmbeddedChannel();
        channel.pipeline().addLast(ChannelPipelineCustomizer.HANDLER_MICRONAUT_INBOUND, new ChannelInboundHandlerAdapter() {
            @Override
            public void channelRead(ChannelHandlerContext ctx, Object msg) {
                sawBoundEventLoop.set(boundTo(provider, ctx));
            }
        });

        NettyServerCustomizer customizer = NettyPythonEventLoopServerCustomizer.binderCustomizer(provider)
            .specializeForChannel(channel, NettyServerCustomizer.ChannelRole.REQUEST_STREAM);
        customizer.onStreamPipelineBuilt();

        assertNotNull(channel.pipeline().get(NettyPythonEventLoopServerCustomizer.HANDLER_NAME));

        channel.writeInbound("request");

        assertTrue(sawBoundEventLoop.get());
        assertFalse(provider.current().isPresent());
        channel.finishAndReleaseAll();
    }

    /**
     * HTTP/2 over ALPN dispatches requests from the handler named {@code HANDLER_HTTP2_CONNECTION},
     * h2c from handlers the upgrade or prior-knowledge path adds without a stable name; neither
     * pipeline has a Micronaut inbound handler and neither calls {@code onStreamPipelineBuilt}.
     */
    @Test
    void serverCustomizerBindsEventLoopAroundEveryHandlerOfAnHttp2Connection() {
        for (String handlerName : new String[] {ChannelPipelineCustomizer.HANDLER_HTTP2_CONNECTION, null}) {
            NettyPythonEventLoopProvider provider = new NettyPythonEventLoopProvider();
            AtomicBoolean sawBoundEventLoop = new AtomicBoolean();
            EmbeddedChannel channel = new EmbeddedChannel();
            NettyServerCustomizer customizer = NettyPythonEventLoopServerCustomizer.binderCustomizer(provider)
                .specializeForChannel(channel, NettyServerCustomizer.ChannelRole.CONNECTION);
            ChannelInboundHandlerAdapter http2Handler = new ChannelInboundHandlerAdapter() {
                @Override
                public void channelRead(ChannelHandlerContext ctx, Object msg) {
                    sawBoundEventLoop.set(boundTo(provider, ctx));
                }
            };
            if (handlerName == null) {
                channel.pipeline().addLast(http2Handler);
            } else {
                channel.pipeline().addLast(handlerName, http2Handler);
            }
            customizer.onInitialPipelineBuilt();
            // the HTTP/1 fallback of h2c calls both: the handler is added once
            customizer.onStreamPipelineBuilt();

            assertSame(channel.pipeline().first(), channel.pipeline().get(NettyPythonEventLoopServerCustomizer.HANDLER_NAME), String.valueOf(handlerName));
            assertEquals(1, channel.pipeline().names().stream().filter(NettyPythonEventLoopServerCustomizer.HANDLER_NAME::equals).count());

            channel.writeInbound("request");

            assertTrue(sawBoundEventLoop.get(), String.valueOf(handlerName));
            assertFalse(provider.current().isPresent());
            channel.finishAndReleaseAll();
        }
    }

    @Test
    void serverCustomizerBindsEventLoopAroundEveryInboundEvent() {
        NettyPythonEventLoopProvider provider = new NettyPythonEventLoopProvider();
        Map<String, Boolean> bound = new ConcurrentHashMap<>();
        EmbeddedChannel channel = new EmbeddedChannel();
        channel.pipeline().addLast(new ChannelInboundHandlerAdapter() {
            @Override
            public void channelReadComplete(ChannelHandlerContext ctx) {
                bound.put("channelReadComplete", boundTo(provider, ctx));
            }

            @Override
            public void userEventTriggered(ChannelHandlerContext ctx, Object evt) {
                bound.put("userEventTriggered", boundTo(provider, ctx));
            }

            @Override
            public void channelWritabilityChanged(ChannelHandlerContext ctx) {
                bound.put("channelWritabilityChanged", boundTo(provider, ctx));
            }

            @Override
            public void exceptionCaught(ChannelHandlerContext ctx, Throwable cause) {
                bound.put("exceptionCaught", boundTo(provider, ctx));
            }

            @Override
            public void channelInactive(ChannelHandlerContext ctx) {
                bound.put("channelInactive", boundTo(provider, ctx));
            }
        });
        NettyPythonEventLoopServerCustomizer.binderCustomizer(provider)
            .specializeForChannel(channel, NettyServerCustomizer.ChannelRole.CONNECTION)
            .onInitialPipelineBuilt();

        channel.pipeline().fireChannelReadComplete();
        channel.pipeline().fireUserEventTriggered("idle");
        channel.pipeline().fireChannelWritabilityChanged();
        channel.pipeline().fireExceptionCaught(new IllegalStateException("test"));
        channel.close();
        channel.runPendingTasks();

        assertEquals(Map.of(
            "channelReadComplete", true,
            "userEventTriggered", true,
            "channelWritabilityChanged", true,
            "exceptionCaught", true,
            "channelInactive", true
        ), bound);
        assertFalse(provider.current().isPresent());
        channel.finishAndReleaseAll();
    }

    /**
     * The idle state handler fires its events from its own context when its timer runs: they start
     * there, past the binding at the head of the pipeline, and reach the idle handling of the
     * connection (a WebSocket's close on idle) from that handler on.
     */
    @Test
    void serverCustomizerBindsEventLoopAroundAnIdleEventOfTheIdleStateHandlersTimer() {
        NettyPythonEventLoopProvider provider = new NettyPythonEventLoopProvider();
        Map<String, Boolean> bound = new ConcurrentHashMap<>();
        EmbeddedChannel channel = new EmbeddedChannel();
        channel.pipeline().addLast(ChannelPipelineCustomizer.HANDLER_IDLE_STATE, new IdleStateHandler(0, 0, 100, TimeUnit.MILLISECONDS));
        channel.pipeline().addLast(new ChannelInboundHandlerAdapter() {
            @Override
            public void userEventTriggered(ChannelHandlerContext ctx, Object evt) {
                if (evt instanceof IdleStateEvent idle) {
                    bound.put(idle.state().name(), boundTo(provider, ctx));
                } else {
                    bound.put(String.valueOf(evt), boundTo(provider, ctx));
                }
            }
        });
        NettyPythonEventLoopServerCustomizer.binderCustomizer(provider)
            .specializeForChannel(channel, NettyServerCustomizer.ChannelRole.CONNECTION)
            .onInitialPipelineBuilt();

        channel.advanceTimeBy(200, TimeUnit.MILLISECONDS);
        channel.runScheduledPendingTasks();
        // an event from the head passes both bindings
        channel.pipeline().fireUserEventTriggered("other");

        assertEquals(Map.of("ALL_IDLE", true, "other", true), bound);
        assertFalse(provider.current().isPresent());
        channel.finishAndReleaseAll();
    }

    @Test
    void aConnectOnALoopThatHasShutDownFailsAndDoesNotHoldUpShutdown() throws Exception {
        DefaultEventLoop eventLoop = new DefaultEventLoop();
        eventLoop.shutdownGracefully(0, 0, TimeUnit.SECONDS).syncUninterruptibly();
        NettyPythonEventLoopSupport support = new NettyPythonEventLoopSupport();
        NettyPythonEventLoop loop = new NettyPythonEventLoop(eventLoop, support);

        CompletableFuture<Object[]> connect = loop.createConnection(null, "127.0.0.1", 1, null, -1, null, null, null, null).toCompletableFuture();

        ExecutionException failure = assertThrows(ExecutionException.class, () -> connect.get(5, TimeUnit.SECONDS));
        assertInstanceOf(RejectedExecutionException.class, failure.getCause());
        support.closeAll().toCompletableFuture().get(5, TimeUnit.SECONDS);
    }

    @Test
    void cachedLoopIdentityIsReusedAndEvictedOnTermination() throws Exception {
        NettyPythonEventLoopProvider provider = new NettyPythonEventLoopProvider();
        DefaultEventLoop eventLoop = new DefaultEventLoop();
        NettyPythonEventLoop first;
        NettyPythonEventLoop second;
        CountDownLatch evicted = new CountDownLatch(1);
        try {
            AtomicReference<NettyPythonEventLoop> ref = new AtomicReference<>();
            provider.run(eventLoop, () -> ref.set(provider.currentLoop()));
            first = ref.get();
            second = provider.call(eventLoop, provider::currentLoop);
            assertNotNull(first);
            assertSame(first, second);
            // Registered after loopFor's eviction listener so terminationFuture() runs eviction first
            eventLoop.terminationFuture().addListener(ignored -> evicted.countDown());

            AtomicReference<NettyPythonEventLoop> staticFirst = new AtomicReference<>();
            AtomicReference<NettyPythonEventLoop> staticSecond = new AtomicReference<>();
            NettyPythonEventLoopProvider.bind(eventLoop, () -> staticFirst.set(provider.currentLoop()));
            NettyPythonEventLoopProvider.bind(eventLoop, () -> staticSecond.set(provider.currentLoop()));
            assertSame(staticFirst.get(), staticSecond.get());
        } finally {
            eventLoop.shutdownGracefully(0, 0, TimeUnit.SECONDS).syncUninterruptibly();
        }
        assertTrue(evicted.await(5, TimeUnit.SECONDS));
        NettyPythonEventLoop afterTermination = provider.call(eventLoop, provider::currentLoop);
        assertNotSame(first, afterTermination);
    }

    @Test
    void addressHelpersConvertIpv4UnixAndNullCleanly() {
        assertNull(NettyPythonAddresses.toPythonAddress((java.net.SocketAddress) null));
        assertArrayEquals(
            new Object[] {"127.0.0.1", 8080},
            NettyPythonAddresses.toPythonAddress(InetSocketAddress.createUnresolved("127.0.0.1", 8080))
        );
        assertEquals(
            "/tmp/pyronaut.sock",
            NettyPythonAddresses.toPythonAddress(UnixDomainSocketAddress.of("/tmp/pyronaut.sock"))
        );
    }

    @Test
    void toPythonBytesAndWritelinesCoalesceBuffersCleanly() {
        try (Context context = Context.newBuilder(PYTHON).allowAllAccess(true).build()) {
            Value bytesType = context.eval(PYTHON, "bytes");
            ByteBuf single = Unpooled.wrappedBuffer("hello".getBytes(StandardCharsets.UTF_8));
            assertEquals("hello", NettyPythonHandlers.toPythonBytes(bytesType, single).invokeMember("decode", "utf-8").asString());
            single.release();

            CompositeByteBuf composite = Unpooled.compositeBuffer();
            composite.addComponents(
                true,
                Unpooled.wrappedBuffer("hel".getBytes(StandardCharsets.UTF_8)),
                Unpooled.wrappedBuffer("lo".getBytes(StandardCharsets.UTF_8))
            );
            assertTrue(composite.nioBufferCount() > 1);
            assertEquals("hello", NettyPythonHandlers.toPythonBytes(bytesType, composite).invokeMember("decode", "utf-8").asString());
            composite.release();

            EmbeddedChannel channel = new EmbeddedChannel();
            DefaultEventLoop eventLoop = new DefaultEventLoop();
            try {
                NettyPythonEventLoop loop = new NettyPythonEventLoop(eventLoop, new NettyPythonEventLoopSupport());
                NettyPythonEventLoop.NettySocketTransport transport = loop.newSocketTransport(channel, context.eval(PYTHON, "object()"));
                Value chunks = context.eval(PYTHON, "[b'first-', b'', b'second']");
                transport.writelines(chunks);
                channel.runPendingTasks();

                assertEquals(1, channel.outboundMessages().size(), "Multiple non-empty chunks should coalesce into a single write");
                ByteBuf outbound = channel.readOutbound();
                assertNotNull(outbound);
                assertEquals("first-second", outbound.toString(StandardCharsets.UTF_8));
                outbound.release();
            } finally {
                channel.finishAndReleaseAll();
                eventLoop.shutdownGracefully(0, 0, TimeUnit.SECONDS).syncUninterruptibly();
            }
        }
    }

    @Test
    void writelinesWritesBoundedBatchesInOrder() {
        // a Netty buffer holds at most Integer.MAX_VALUE bytes: past the limit writelines starts a new buffer
        try (Context context = Context.newBuilder(PYTHON).allowAllAccess(true).build()) {
            EmbeddedChannel channel = new EmbeddedChannel();
            DefaultEventLoop eventLoop = new DefaultEventLoop();
            try {
                NettyPythonEventLoop loop = new NettyPythonEventLoop(eventLoop, new NettyPythonEventLoopSupport());
                NettyPythonEventLoop.NettySocketTransport transport = loop.newSocketTransport(channel, context.eval(PYTHON, "object()"));
                Value chunks = context.eval(PYTHON, "[b'abcde', b'fghij', b'', b'klm', b'nopqrstuvwxyz', b'1', b'2']");
                transport.writelines(chunks, 10);
                channel.runPendingTasks();

                // exactly the limit fits one buffer; a chunk over the limit goes alone
                assertEquals(List.of("abcdefghij", "klm", "nopqrstuvwxyz", "12"), drainOutbound(channel));

                transport.writelines(context.eval(PYTHON, "[b'abc', b'def']"));
                channel.runPendingTasks();
                assertEquals(List.of("abcdef"), drainOutbound(channel), "writes under the limit still coalesce");
            } finally {
                channel.finishAndReleaseAll();
                eventLoop.shutdownGracefully(0, 0, TimeUnit.SECONDS).syncUninterruptibly();
            }
        }
    }

    private static List<String> drainOutbound(EmbeddedChannel channel) {
        List<String> written = new ArrayList<>();
        ByteBuf outbound;
        while ((outbound = channel.readOutbound()) != null) {
            written.add(outbound.toString(StandardCharsets.UTF_8));
            outbound.release();
        }
        return written;
    }

    private static boolean boundTo(NettyPythonEventLoopProvider provider, ChannelHandlerContext ctx) {
        Optional<PythonEventLoop> current = provider.current();
        return current.isPresent() && current.get() instanceof NettyPythonEventLoop nettyLoop && nettyLoop.eventLoop() == ctx.channel().eventLoop();
    }
}
