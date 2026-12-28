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
import org.jspecify.annotations.Nullable;
import io.netty.channel.Channel;
import io.netty.channel.ChannelHandler;
import io.netty.channel.ChannelHandlerContext;
import io.netty.channel.ChannelInboundHandlerAdapter;
import io.netty.channel.ConnectTimeoutException;
import io.netty.channel.EventLoop;
import io.netty.util.AttributeKey;
import io.netty.util.concurrent.ScheduledFuture;

import java.time.Duration;
import java.util.concurrent.TimeUnit;

/**
 * Handler for connection failures that happen during the handshake phases of a connection.
 */
@Internal
@ChannelHandler.Sharable
abstract class InitialConnectionErrorHandler extends ChannelInboundHandlerAdapter {
    private static final AttributeKey<Throwable> FAILURE_KEY =
        AttributeKey.valueOf(InitialConnectionErrorHandler.class, "FAILURE_KEY");
    private static final AttributeKey<ScheduledFuture<?>> SETUP_DEADLINE_KEY =
        AttributeKey.valueOf(InitialConnectionErrorHandler.class, "SETUP_DEADLINE_KEY");
    private static final AttributeKey<Boolean> SETUP_ENDED_KEY =
        AttributeKey.valueOf(InitialConnectionErrorHandler.class, "SETUP_ENDED_KEY");
    private static final AttributeKey<Long> START_TIME_KEY =
        AttributeKey.valueOf(InitialConnectionErrorHandler.class, "START_TIME_KEY");

    @Override
    public void exceptionCaught(ChannelHandlerContext ctx, Throwable cause) throws Exception {
        setFailureCause(ctx.channel(), cause);
        ctx.close();
    }

    /**
     * Record why the connection setup failed. Only the first cause is kept, later ones are usually
     * a consequence of the channel closing.
     *
     * @param channel The channel
     * @param cause   The cause
     */
    static void setFailureCause(Channel channel, Throwable cause) {
        channel.attr(FAILURE_KEY).compareAndSet(null, cause);
    }

    /**
     * @param channel The channel
     * @param cause   The failure to return if none was recorded
     * @return The failure recorded by {@link #setFailureCause}, or the given one
     */
    @Nullable
    static Throwable getFailureCause(Channel channel, @Nullable Throwable cause) {
        Throwable recorded = channel.attr(FAILURE_KEY).get();
        return recorded == null ? cause : recorded;
    }

    /**
     * Record when the connection attempt started.
     *
     * @param channel   The channel
     * @param startTime The {@link System#nanoTime()}
     */
    static void setStartTime(Channel channel, long startTime) {
        channel.attr(START_TIME_KEY).set(startTime);
    }

    /**
     * Mark the setup of the given connection as ended, either because the connection is
     * established, or because its failure is about to be reported to the pool. The pool counts
     * pending connections, so it must hear about each of them exactly once, even though e.g. a
     * failed connect also closes the channel.
     *
     * @param channel The channel
     * @return {@code true} if this is the first call for this channel, i.e. the caller should
     * notify the pool. {@code false} if the pool was notified already
     */
    static boolean endSetup(Channel channel) {
        return channel.attr(SETUP_ENDED_KEY).compareAndSet(null, Boolean.TRUE);
    }

    /**
     * Close the channel if this handler is still in its pipeline (i.e. the connection setup has
     * not finished) after the given timeout. Does nothing if a deadline is already scheduled.
     *
     * @param channel The channel
     * @param timeout The timeout, or {@code null} for no timeout
     */
    static void startSetupDeadline(Channel channel, @Nullable Duration timeout) {
        if (timeout == null || timeout.isNegative() || timeout.isZero() || channel.hasAttr(SETUP_DEADLINE_KEY)) {
            return;
        }
        channel.attr(SETUP_DEADLINE_KEY).set(channel.eventLoop().schedule(() -> {
            setFailureCause(channel, new ConnectTimeoutException("Connection setup did not complete within " + timeout.toMillis() + "ms"));
            channel.close();
        }, timeout.toNanos(), TimeUnit.NANOSECONDS));
    }

    @Override
    public void handlerRemoved(ChannelHandlerContext ctx) throws Exception {
        super.handlerRemoved(ctx);
        Channel channel = ctx.channel();
        // setup is done, or the channel is closed
        ScheduledFuture<?> deadline = channel.attr(SETUP_DEADLINE_KEY).getAndSet(null);
        if (deadline != null) {
            deadline.cancel(false);
        }
        // A closed channel removes all its handlers. This does not rely on channelInactive, because
        // other handlers may not forward that, e.g. the ProxyHandler while it connects.
        if (!channel.isOpen() && endSetup(channel)) {
            Long startTime = channel.attr(START_TIME_KEY).get();
            onNewConnectionFailure(channel.eventLoop(), startTime == null ? System.nanoTime() : startTime, getFailureCause(channel, null));
        }
    }

    protected abstract void onNewConnectionFailure(EventLoop eventLoop, long startTime, @Nullable Throwable cause) throws Exception;
}
