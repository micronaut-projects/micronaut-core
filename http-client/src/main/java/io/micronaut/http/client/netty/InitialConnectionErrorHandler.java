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
import io.netty.util.Attribute;
import io.netty.util.AttributeKey;
import io.netty.util.concurrent.ScheduledFuture;

import java.time.Duration;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

/**
 * Handler for connection failures that happen during the handshake phases of a connection.
 */
@Internal
@ChannelHandler.Sharable
abstract class InitialConnectionErrorHandler extends ChannelInboundHandlerAdapter {
    private static final AttributeKey<SetupState> STATE_KEY =
        AttributeKey.valueOf(InitialConnectionErrorHandler.class, "STATE_KEY");

    @Override
    public void exceptionCaught(ChannelHandlerContext ctx, Throwable cause) throws Exception {
        setFailureCause(ctx.channel(), cause);
        ctx.close();
    }

    private static SetupState state(Channel channel) {
        Attribute<SetupState> attribute = channel.attr(STATE_KEY);
        SetupState state = attribute.get();
        if (state == null) {
            state = new SetupState();
            SetupState existing = attribute.setIfAbsent(state);
            if (existing != null) {
                state = existing;
            }
        }
        return state;
    }

    /**
     * Record why the connection setup failed. Only the first cause is kept, later ones are usually
     * a consequence of the channel closing.
     *
     * @param channel The channel
     * @param cause   The cause
     */
    static void setFailureCause(Channel channel, Throwable cause) {
        state(channel).failure.compareAndSet(null, cause);
    }

    /**
     * @param channel The channel
     * @param cause   The failure to return if none was recorded
     * @return The failure recorded by {@link #setFailureCause}, or the given one
     */
    @Nullable
    static Throwable getFailureCause(Channel channel, @Nullable Throwable cause) {
        Throwable recorded = state(channel).failure.get();
        return recorded == null ? cause : recorded;
    }

    /**
     * Record when the connection attempt started.
     *
     * @param channel   The channel
     * @param startTime The {@link System#nanoTime()}
     */
    static void setStartTime(Channel channel, long startTime) {
        state(channel).startTime = startTime;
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
        return state(channel).ended.compareAndSet(false, true);
    }

    /**
     * Close the channel if this handler is still in its pipeline (i.e. the connection setup has
     * not finished) after the given timeout. Does nothing if a deadline is already scheduled.
     *
     * @param channel The channel
     * @param timeout The timeout, or {@code null} for no timeout
     */
    static void startSetupDeadline(Channel channel, @Nullable Duration timeout) {
        if (timeout == null || timeout.isNegative() || timeout.isZero()) {
            return;
        }
        SetupState state = state(channel);
        if (state.deadline != null) {
            return;
        }
        state.deadline = channel.eventLoop().schedule(() -> {
            setFailureCause(channel, new ConnectTimeoutException("Connection setup did not complete within " + timeout.toMillis() + "ms"));
            channel.close();
        }, timeout.toNanos(), TimeUnit.NANOSECONDS);
    }

    @Override
    public void handlerRemoved(ChannelHandlerContext ctx) throws Exception {
        super.handlerRemoved(ctx);
        Channel channel = ctx.channel();
        SetupState state = state(channel);
        // setup is done, or the channel is closed
        ScheduledFuture<?> deadline = state.deadline;
        if (deadline != null) {
            deadline.cancel(false);
        }
        // A closed channel removes all its handlers. This does not rely on channelInactive, because
        // other handlers may not forward that, e.g. the ProxyHandler while it connects.
        if (!channel.isOpen() && endSetup(channel)) {
            Long startTime = state.startTime;
            onNewConnectionFailure(channel.eventLoop(), startTime == null ? System.nanoTime() : startTime, getFailureCause(channel, null));
        }
    }

    protected abstract void onNewConnectionFailure(EventLoop eventLoop, long startTime, @Nullable Throwable cause) throws Exception;

    /**
     * The state of the setup of one connection, shared by all handlers of the channel. A connection
     * attempt may start and fail outside the event loop, so the fields are safe to use on any thread.
     */
    private static final class SetupState {
        final AtomicReference<@Nullable Throwable> failure = new AtomicReference<>();
        final AtomicBoolean ended = new AtomicBoolean();
        /**
         * The {@link System#nanoTime()} when the connection attempt started.
         */
        @Nullable
        volatile Long startTime;
        /**
         * Stays set when the setup is done, so that no other deadline is scheduled.
         */
        @Nullable
        volatile ScheduledFuture<?> deadline;
    }
}
