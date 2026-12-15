package io.micronaut.http.netty.websocket

import io.micronaut.core.bind.BoundExecutable
import io.micronaut.core.convert.ConversionService
import io.micronaut.core.execution.DelayedExecutionFlow
import io.micronaut.core.execution.ExecutionFlow
import io.micronaut.core.type.Argument
import io.micronaut.http.HttpRequest
import io.micronaut.http.MediaType
import io.micronaut.http.bind.RequestBinderRegistry
import io.micronaut.http.body.MessageBodyHandlerRegistry
import io.micronaut.http.codec.MediaTypeCodecRegistry
import io.micronaut.inject.ExecutableMethod
import io.micronaut.inject.MethodExecutionHandle
import io.micronaut.websocket.CloseReason
import io.micronaut.websocket.context.WebSocketBean
import io.netty.buffer.ByteBuf
import io.netty.channel.ChannelHandlerContext
import io.netty.channel.EventLoop
import io.netty.util.concurrent.AbstractEventExecutor
import io.netty.util.concurrent.Future
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.ConcurrentLinkedQueue
import spock.util.concurrent.PollingConditions
import io.netty.channel.ChannelOutboundHandlerAdapter
import io.netty.channel.ChannelPromise
import io.netty.channel.embedded.EmbeddedChannel
import io.netty.handler.codec.http.websocketx.CloseWebSocketFrame
import io.netty.handler.codec.http.websocketx.TextWebSocketFrame
import io.netty.handler.codec.http.websocketx.WebSocketVersion
import io.netty.util.ReferenceCountUtil
import spock.lang.Specification
import io.netty.buffer.UnpooledByteBufAllocator
import io.netty.buffer.UnpooledHeapByteBuf
import java.util.concurrent.atomic.AtomicReference
import java.util.function.BiConsumer

import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

class WebSocketCloseOnceSpec extends Specification {
    List<Class<?>> written = new CopyOnWriteArrayList<>()
    List<ChannelPromise> promises = new CopyOnWriteArrayList<>()
    EmbeddedChannel channel = new EmbeddedChannel(recorder())
    NettyWebSocketSession session = new NettyWebSocketSession('test', channel, HttpRequest.GET('/'), null, null, '13', false)

    private ChannelOutboundHandlerAdapter recorder() {
        new ChannelOutboundHandlerAdapter() {
            @Override
            void write(ChannelHandlerContext ctx, Object message, ChannelPromise promise) {
                written.add(message.class)
                ReferenceCountUtil.release(message)
                promises.add(promise)
            }
        }
    }

    void cleanup() {
        promises.each { it.trySuccess() }
        channel.runPendingTasks()
        channel.finishAndReleaseAll()
    }

    void 'payload release is idempotent and does not hold the completion monitor'() {
        given:
        def completion = new AtomicReference<BiConsumer>()
        def locked = []
        def bytes = new UnpooledHeapByteBuf(UnpooledByteBufAllocator.DEFAULT, 1, 1) {
            @Override
            boolean release() {
                locked.add(completion.get() != null && Thread.holdsLock(completion.get()))
                super.release()
            }
        }
        bytes.writeByte(1)
        def handler = handler(true, false)
        handler.messageFlow = Stub(ExecutionFlow) {
            onComplete(_) >> { BiConsumer callback ->
                completion.set(callback)
                throw new IllegalStateException('completion registration failed')
            }
        }
        channel.pipeline().addLast(handler)

        when:
        channel.writeInbound(new TextWebSocketFrame(bytes))
        ((Runnable) completion.get()).run()
        channel.runPendingTasks()

        then:
        bytes.refCnt() == 0
        locked == [false, false]
    }

    void 'session can close after its handler is removed'() {
        given:
        def handler = handler(false, false)
        channel.pipeline().addLast(handler)

        when:
        channel.pipeline().remove(handler)
        session.close(CloseReason.GOING_AWAY)

        then:
        written == [CloseWebSocketFrame]

        when:
        promises.each { it.trySuccess() }
        channel.runPendingTasks()

        then:
        !channel.open
    }

    void 'a stalled close frame forces termination with handler #withHandler'() {
        given:
        channel.freezeTime()
        def handler = withHandler ? this.handler() : null
        if (handler != null) {
            channel.pipeline().addLast(handler)
        }

        when:
        session.close()
        channel.advanceTimeBy(2, TimeUnit.SECONDS)
        channel.runScheduledPendingTasks()
        channel.runPendingTasks()

        then:
        written == [CloseWebSocketFrame]
        !channel.open
        handler == null || handler.closes.get() == 1

        where:
        withHandler << [false, true]
    }

    void 'concurrent closes write one frame and invoke OnClose once'() {
        given:
        def handler = handler()
        channel.pipeline().addLast(handler)
        def executor = Executors.newFixedThreadPool(2)
        CountDownLatch go = new CountDownLatch(1)

        when:
        def closes = (0..<2).collect {
            executor.submit({
                assert go.await(5, TimeUnit.SECONDS)
                session.close(CloseReason.GOING_AWAY)
            } as Runnable)
        }
        go.countDown()
        closes.each { it.get(5, TimeUnit.SECONDS) }
        promises.each { it.trySuccess() }
        channel.runPendingTasks()

        then:
        written == [CloseWebSocketFrame]
        handler.closes.get() == 1
        !session.open

        cleanup:
        go.countDown()
        executor.shutdownNow()
    }

    void 'completion and failure cleanup release only the owned payload reference'() {
        given:
        def handler = handler(true)
        handler.failAfterMessage = true
        channel.pipeline().addLast(handler)
        TextWebSocketFrame frame = new TextWebSocketFrame('payload')
        // An independent owner must survive both cleanup paths, even with a positive refCnt.
        frame.retain()

        when:
        channel.writeInbound(frame)
        channel.runPendingTasks()

        then:
        frame.refCnt() == 1
        handler.messages.get() == 1

        cleanup:
        frame.release()
    }

    void 'a frame waits for a delayed handler started after a synchronous completion failure'() {
        given:
        def handler = handler(true, true, session, true)
        handler.failMessage = 1
        def delayed = DelayedExecutionFlow.create()
        handler.flows[2] = delayed
        channel.pipeline().addLast(handler)

        when: 'the first completion fails synchronously and @OnError keeps the session open'
        // one read: the queued completion of the first message runs after the other frames
        channel.writeInbound(new TextWebSocketFrame('first'), new TextWebSocketFrame('second'), new TextWebSocketFrame('third'))
        channel.runPendingTasks()

        then: 'the third frame waits for the delayed second handler'
        session.open
        handler.messages.get() == 2

        when:
        delayed.complete(null)
        channel.runPendingTasks()

        then:
        handler.messages.get() == 3
    }

    void 'a completion rejected by a live event loop runs once the loop has room'() {
        given:
        def handler = handler(true)
        handler.flows[1] = DelayedExecutionFlow.create()
        def executor = new RejectingExecutor(channel.eventLoop())
        channel.pipeline().addLast(executor, handler)
        def first = new TextWebSocketFrame('first')
        def second = new TextWebSocketFrame('second')
        first.retain()
        second.retain()

        when: 'the second frame is held while the first message is handled'
        channel.writeInbound(first, second)

        then:
        handler.messages.get() == 1

        when: 'the completion and its first resubmission are rejected'
        executor.rejections.set(2)
        def worker = Thread.start { ((DelayedExecutionFlow) handler.flows[1]).complete(null) }
        worker.join(5000)

        then:
        new PollingConditions(timeout: 5).eventually {
            executor.drain()
            channel.runPendingTasks()
            assert handler.messages.get() == 2
        }
        executor.rejections.get() == 0
        channel.open
        first.refCnt() == 1
        second.refCnt() == 1

        cleanup:
        first.release()
        second.release()
    }

    /**
     * Delegates to the channel's event loop, but rejects the given number of tasks, as a full
     * task queue of a live loop does. The tasks submitted from other threads are queued and run
     * on the test thread by {@link #drain()}: the embedded loop is not thread safe.
     */
    static class RejectingExecutor extends AbstractEventExecutor {
        final EventLoop delegate
        // the embedded loop runs on the test thread, but says every thread is its own
        final Thread loopThread = Thread.currentThread()
        final AtomicInteger rejections = new AtomicInteger()
        final Queue<Runnable> submitted = new ConcurrentLinkedQueue<>()

        RejectingExecutor(EventLoop delegate) {
            this.delegate = delegate
        }

        @Override
        void execute(Runnable task) {
            if (rejections.getAndUpdate { it > 0 ? it - 1 : 0 } > 0) {
                throw new RejectedExecutionException('task queue full')
            }
            if (inEventLoop()) {
                delegate.execute(task)
            } else {
                submitted.add(task)
            }
        }

        void drain() {
            Runnable task
            while ((task = submitted.poll()) != null) {
                task.run()
            }
        }

        @Override
        boolean inEventLoop(Thread thread) { thread == loopThread }

        @Override
        boolean isShuttingDown() { false }

        @Override
        Future<?> shutdownGracefully(long quietPeriod, long timeout, TimeUnit unit) { terminationFuture() }

        @Override
        Future<?> terminationFuture() { delegate.terminationFuture() }

        @Override
        void shutdown() {}

        @Override
        boolean isShutdown() { false }

        @Override
        boolean isTerminated() { false }

        @Override
        boolean awaitTermination(long timeout, TimeUnit unit) { true }
    }

    private TestHandler handler(boolean withMessage = false, boolean withClose = true, NettyWebSocketSession target = session, boolean withError = false) {
        ExecutableMethod executable = Stub() {
            getArguments() >> ([Argument.of(ByteBuf)] as Argument[])
        }
        MethodExecutionHandle message = Stub() {
            intValue(_, _) >> OptionalInt.empty()
            getExecutableMethod() >> executable
        }
        MethodExecutionHandle close = Stub() {
            getExecutableMethod() >> Stub(ExecutableMethod) {
                getArguments() >> new Argument[0]
            }
        }
        WebSocketBean bean = Stub() {
            messageMethod() >> (withMessage ? Optional.of(message) : Optional.empty())
            closeMethod() >> (withClose ? Optional.of(close) : Optional.empty())
            openMethod() >> Optional.empty()
            errorMethod() >> (withError ? Optional.of(close) : Optional.empty())
        }
        ConversionService conversion = Stub() {
            convert(_, _, _) >> { value, sourceType, targetType -> Optional.of(value) }
        }
        new TestHandler(target, bean, close, Stub(RequestBinderRegistry), Stub(MediaTypeCodecRegistry), Stub(MessageBodyHandlerRegistry), conversion)
    }

    static class TestHandler extends AbstractNettyWebSocketHandler {
        final NettyWebSocketSession session
        final MethodExecutionHandle closeMethod
        final AtomicInteger closes = new AtomicInteger()
        final AtomicInteger messages = new AtomicInteger()
        boolean failAfterMessage
        int failMessage
        final Map<Integer, ExecutionFlow<?>> flows = [:]
        ExecutionFlow<?> messageFlow

        TestHandler(NettyWebSocketSession session, WebSocketBean bean, MethodExecutionHandle closeMethod,
                    RequestBinderRegistry binders, MediaTypeCodecRegistry codecs, MessageBodyHandlerRegistry bodies, ConversionService conversion) {
            super(binders, codecs, bodies, bean, HttpRequest.GET('/'), [:], WebSocketVersion.V13, '', null, conversion)
            this.session = session
            this.closeMethod = closeMethod
        }

        @Override
        Argument<?> getBodyArgument() { Argument.of(ByteBuf) }

        @Override
        Argument<?> getPongArgument() { Argument.OBJECT_ARGUMENT }

        @Override
        protected NettyWebSocketSession createWebSocketSession(ChannelHandlerContext ctx) { session }

        @Override
        protected ExecutionFlow<?> invokeExecutable(BoundExecutable bound, MethodExecutionHandle method) {
            if (method.is(closeMethod)) {
                closes.incrementAndGet()
            } else {
                int index = messages.incrementAndGet()
                if (flows.containsKey(index)) {
                    return flows[index]
                }
                if (messageFlow != null) {
                    return messageFlow
                }
            }
            ExecutionFlow.empty()
        }

        @Override
        protected void messageHandled(ChannelHandlerContext ctx, Object message) {
            if (failAfterMessage || messages.get() == failMessage) {
                throw new IllegalStateException('completion failed')
            }
        }
    }
}
