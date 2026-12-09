package io.micronaut.context.python.netty;

import io.netty.buffer.Unpooled;
import io.netty.channel.Channel;
import io.netty.channel.ChannelDuplexHandler;
import io.netty.channel.ChannelHandlerContext;
import io.netty.channel.ChannelPromise;

import java.nio.charset.StandardCharsets;
import java.util.ArrayDeque;
import java.util.Queue;

/**
 * Holds the writes of a Python transport's channel at the head of its pipeline until released, so
 * a test can deliver inbound data while a {@code close()} still waits for its buffered data to be
 * sent, whatever the socket buffers would have taken.
 */
public final class HeldWrites extends ChannelDuplexHandler {
    private final Queue<Object[]> held = new ArrayDeque<>();
    private Channel channel;
    private boolean released;

    /**
     * Start holding the writes of a transport's channel.
     *
     * @param transport The Java transport of a Python transport ({@code transport._java})
     */
    public void hold(NettyPythonEventLoop.NettyTransport transport) {
        channel = transport.channel;
        run(() -> channel.pipeline().addFirst(this));
    }

    /**
     * Deliver data to the channel as if the peer had sent it.
     *
     * @param data The data
     */
    public void read(String data) {
        run(() -> channel.pipeline().fireChannelRead(Unpooled.copiedBuffer(data, StandardCharsets.UTF_8)));
    }

    /**
     * Send the held writes, in order, and stop holding.
     */
    public void release() {
        run(() -> {
            released = true;
            ChannelHandlerContext ctx = channel.pipeline().context(this);
            Object[] write;
            while ((write = held.poll()) != null) {
                ctx.write(write[0], (ChannelPromise) write[1]);
            }
            ctx.flush();
        });
    }

    private void run(Runnable action) {
        if (channel.eventLoop().inEventLoop()) {
            action.run();
        } else {
            channel.eventLoop().submit(action).syncUninterruptibly();
        }
    }

    @Override
    public void write(ChannelHandlerContext ctx, Object msg, ChannelPromise promise) {
        if (released) {
            ctx.write(msg, promise);
        } else {
            held.add(new Object[] {msg, promise});
        }
    }

    @Override
    public void flush(ChannelHandlerContext ctx) {
        if (released) {
            ctx.flush();
        }
    }
}
