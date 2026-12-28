/*
 * Copyright 2017-2022 original authors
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
package io.micronaut.http.client.netty;

import io.micronaut.core.annotation.Internal;
import io.netty.channel.Channel;
import io.netty.channel.ChannelHandlerContext;
import io.netty.channel.ChannelInboundHandlerAdapter;
import io.netty.channel.ConnectTimeoutException;
import io.netty.channel.EventLoop;
import io.netty.util.concurrent.ScheduledFuture;
import org.jspecify.annotations.Nullable;

import java.time.Duration;
import java.util.Objects;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

/**
 * Handler for connection failures that happen during the handshake phases of a connection. There
 * is one instance for each connection attempt, which also holds the state of the setup. An attempt
 * may start and fail outside the event loop, before this handler is added to the channel.
 */
@Internal
abstract class InitialConnectionErrorHandler extends ChannelInboundHandlerAdapter {
    /**
     * The {@link System#nanoTime()} when the connection attempt started.
     */
    private final long startTime = System.nanoTime();
    private final AtomicReference<@Nullable Throwable> failure = new AtomicReference<>();
    private final AtomicBoolean ended = new AtomicBoolean();
    @Nullable
    private ChannelHandlerContext ctx;
    @Nullable
    private ScheduledFuture<?> deadline;

    @Override
    public void handlerAdded(ChannelHandlerContext ctx) throws Exception {
        this.ctx = ctx;
        super.handlerAdded(ctx);
    }

    @Override
    public void exceptionCaught(ChannelHandlerContext ctx, Throwable cause) throws Exception {
        setFailureCause(cause);
        ctx.close();
    }

    /**
     * Record why the connection setup failed. Only the first cause is kept, later ones are usually
     * a consequence of the channel closing.
     *
     * @param cause The cause
     */
    final void setFailureCause(Throwable cause) {
        failure.compareAndSet(null, cause);
    }

    /**
     * Report that the connection attempt failed, unless the setup has ended already. The pool
     * counts pending connections, so it must hear about each of them exactly once, even though
     * e.g. a failed connect also closes the channel.
     *
     * @param eventLoop The event loop of the connection
     * @param cause     The failure to report if none was recorded by {@link #setFailureCause}
     * @throws Exception If the pool fails to handle the failure
     */
    final void fail(EventLoop eventLoop, @Nullable Throwable cause) throws Exception {
        if (ended.compareAndSet(false, true)) {
            Throwable recorded = failure.get();
            onNewConnectionFailure(eventLoop, startTime, recorded == null ? cause : recorded);
        }
    }

    /**
     * End the setup because the connection is established, and remove this handler. Must be called
     * on the event loop, right before the connection is registered with the pool.
     *
     * @return {@code false} if the failure of this connection was reported already, so that it must
     * not be registered
     */
    final boolean complete() {
        if (!ended.compareAndSet(false, true)) {
            return false;
        }
        Objects.requireNonNull(ctx).pipeline().remove(this);
        return true;
    }

    /**
     * Close the channel if the setup has not ended after the given timeout. Does nothing if a
     * deadline is already scheduled, or if the setup has ended. Must be called on the event loop.
     *
     * @param channel The channel
     * @param timeout The timeout, or {@code null} for no timeout
     */
    final void startDeadline(Channel channel, @Nullable Duration timeout) {
        if (timeout == null || timeout.isNegative() || timeout.isZero() || deadline != null || ended.get()) {
            return;
        }
        deadline = channel.eventLoop().schedule(() -> {
            setFailureCause(new ConnectTimeoutException("Connection setup did not complete within " + timeout.toMillis() + "ms"));
            channel.close();
        }, timeout.toNanos(), TimeUnit.NANOSECONDS);
    }

    @Override
    public void handlerRemoved(ChannelHandlerContext ctx) throws Exception {
        super.handlerRemoved(ctx);
        // setup is done, or the channel is closed
        if (deadline != null) {
            deadline.cancel(false);
            deadline = null;
        }
        // A closed channel removes all its handlers. This does not rely on channelInactive, because
        // other handlers may not forward that, e.g. the ProxyHandler while it connects.
        if (!ctx.channel().isOpen()) {
            fail(ctx.channel().eventLoop(), null);
        }
    }

    protected abstract void onNewConnectionFailure(EventLoop eventLoop, long startTime, @Nullable Throwable cause) throws Exception;
}
