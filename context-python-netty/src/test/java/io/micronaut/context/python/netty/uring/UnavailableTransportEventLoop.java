package io.micronaut.context.python.netty.uring;

import io.netty.channel.DefaultEventLoop;

/**
 * An event loop the Python networking support takes for an io_uring loop, as it recognises loops
 * that are not {@code IoEventLoop}s by the package of their class, without the io_uring transport
 * on the class path: the channel factories of the bootstraps throw, and Netty fails the operation
 * with a channel that was never registered.
 */
public final class UnavailableTransportEventLoop extends DefaultEventLoop {
}
