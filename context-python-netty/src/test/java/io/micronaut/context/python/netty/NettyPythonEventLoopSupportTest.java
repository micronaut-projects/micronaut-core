package io.micronaut.context.python.netty;

import io.micronaut.http.netty.channel.NettyChannelType;
import io.netty.channel.EventLoop;
import io.netty.channel.IoHandlerFactory;
import io.netty.channel.MultiThreadIoEventLoopGroup;
import io.netty.channel.epoll.Epoll;
import io.netty.channel.epoll.EpollIoHandler;
import io.netty.channel.kqueue.KQueue;
import io.netty.channel.kqueue.KQueueIoHandler;
import io.netty.channel.nio.NioIoHandler;
import io.netty.channel.embedded.EmbeddedChannel;
import io.netty.channel.ChannelException;
import io.netty.handler.ssl.SslContext;
import io.netty.handler.ssl.SslHandler;
import io.netty.handler.ssl.util.SelfSignedCertificate;
import org.junit.jupiter.api.DynamicTest;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestFactory;

import java.lang.reflect.InvocationTargetException;
import java.net.SocketException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.Map;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Channel classes must follow the transport of the event loop: the Python event loop must run on whatever transport the Netty event loop uses: NIO everywhere,
 * kqueue on macOS, epoll (and io_uring) on Linux. Netty 4.2 event loops are all
 * {@code SingleThreadIoEventLoop}s, so the transport has to be asked for, not read off the class name.
 */
final class NettyPythonEventLoopSupportTest {

    record TransportCase(NettyPythonEventLoopSupport.Transport transport, IoHandlerFactory ioHandlerFactory) {
    }

    static List<TransportCase> availableTransports() {
        List<TransportCase> cases = new ArrayList<>();
        cases.add(new TransportCase(NettyPythonEventLoopSupport.Transport.NIO, NioIoHandler.newFactory()));
        if (KQueue.isAvailable()) {
            cases.add(new TransportCase(NettyPythonEventLoopSupport.Transport.KQUEUE, KQueueIoHandler.newFactory()));
        }
        if (Epoll.isAvailable()) {
            cases.add(new TransportCase(NettyPythonEventLoopSupport.Transport.EPOLL, EpollIoHandler.newFactory()));
        }
        return cases;
    }

    @TestFactory
    List<DynamicTest> channelClassesFollowTheEventLoopTransport() {
        List<DynamicTest> tests = new ArrayList<>();
        for (TransportCase transportCase : availableTransports()) {
            tests.add(DynamicTest.dynamicTest(transportCase.transport().name(), () -> {
                try (MultiThreadIoEventLoopGroup group = new MultiThreadIoEventLoopGroup(1, transportCase.ioHandlerFactory())) {
                    EventLoop eventLoop = group.next();
                    NettyPythonEventLoopSupport support = new NettyPythonEventLoopSupport();
                    assertEquals(transportCase.transport(), support.transport(eventLoop));
                    String expectedPrefix = switch (transportCase.transport()) {
                        case NIO -> "io.netty.channel.socket.nio.Nio";
                        case EPOLL -> "io.netty.channel.epoll.Epoll";
                        case KQUEUE -> "io.netty.channel.kqueue.KQueue";
                        case IO_URING -> "io.netty.channel.uring.IoUring";
                    };
                    for (NettyChannelType type : NettyChannelType.values()) {
                        String channelClass = support.channelClass(eventLoop, type).getName();
                        assertTrue(channelClass.startsWith(expectedPrefix), type + " -> " + channelClass);
                        // the class must register with this loop, which is what the old class-name check got wrong
                        assertTrue(eventLoop.register(support.newChannel(eventLoop, type)).syncUninterruptibly().isSuccess(), channelClass);
                    }
                    assertEquals(transportCase.transport().isNative(), support.reusePortOption(eventLoop) != null);
                }
            }));
        }
        return tests;
    }

    @Test
    void tlsTimeoutsFollowAsyncioDefaultsAndNeverRoundToZero() {
        assertEquals(60_000, NettyPythonEventLoopSupport.timeoutMillis(null, NettyPythonEventLoopSupport.DEFAULT_SSL_HANDSHAKE_TIMEOUT));
        assertEquals(30_000, NettyPythonEventLoopSupport.timeoutMillis(null, NettyPythonEventLoopSupport.DEFAULT_SSL_SHUTDOWN_TIMEOUT));
        assertEquals(1, NettyPythonEventLoopSupport.timeoutMillis(0.0001, 60.0), "a sub-millisecond timeout must not become Netty's no-timeout zero");
        assertEquals(1500, NettyPythonEventLoopSupport.timeoutMillis(1.5, 60.0));
    }

    @Test
    void anSslHandlerGetsAsyncioTimeoutsWhenNoneAreGiven() throws Exception {
        NettyPythonEventLoopSupport support = new NettyPythonEventLoopSupport();
        NettyPythonEventLoopSupport.TlsOptions options = support.tlsOptions(Boolean.TRUE, false, "localhost", 443, null, null);
        EmbeddedChannel channel = new EmbeddedChannel();
        try {
            SslHandler handler = support.sslHandler(channel, options);
            assertEquals(60_000, handler.getHandshakeTimeoutMillis());
            assertEquals(30_000, handler.getCloseNotifyFlushTimeoutMillis());
            assertEquals(30_000, handler.getCloseNotifyReadTimeoutMillis());
            SslHandler explicit = support.sslHandler(channel, support.tlsOptions(Boolean.TRUE, false, "localhost", 443, 0.0002, 2.5));
            assertEquals(1, explicit.getHandshakeTimeoutMillis());
            assertEquals(2500, explicit.getCloseNotifyFlushTimeoutMillis());
        } finally {
            channel.finishAndReleaseAll();
        }
    }

    @Test
    void shutdownWaitsForOperationsInFlightAndForTheirLateChannels() throws Exception {
        NettyPythonEventLoopSupport support = new NettyPythonEventLoopSupport();
        // a connect or bind has begun; its channel does not exist yet
        Runnable operationDone = support.beginOperation();
        CompletableFuture<Void> shutdown = support.closeAll().toCompletableFuture();
        assertFalse(shutdown.isDone(), "shutdown completed while an operation was in flight");

        // the operation's channel appears after shutdown began: closed at once, and awaited
        EmbeddedChannel late = new EmbeddedChannel();
        support.track(late);
        late.runPendingTasks();
        assertFalse(late.isOpen(), "a channel tracked after shutdown stayed open");
        assertFalse(shutdown.isDone(), "shutdown completed before the operation finished");
        operationDone.run();
        shutdown.get(5, TimeUnit.SECONDS);

        assertThrows(IllegalStateException.class, support::beginOperation, "an operation began after shutdown");
        try (MultiThreadIoEventLoopGroup group = new MultiThreadIoEventLoopGroup(1, NioIoHandler.newFactory())) {
            EventLoop lateLoop = group.next();
            assertThrows(IllegalStateException.class, () -> support.resolver(lateLoop), "a resolver was created after shutdown");
        }
    }

    @Test
    void tlsContextsAreBuiltOncePerOptionsAndAgainWhenAFileChanges() throws Exception {
        SelfSignedCertificate certificate = new SelfSignedCertificate("localhost");
        try {
            NettyPythonEventLoopSupport support = new NettyPythonEventLoopSupport();
            Map<String, Object> server = Map.of(
                "certfile", certificate.certificate().getAbsolutePath(),
                "keyfile", certificate.privateKey().getAbsolutePath()
            );
            SslContext first = support.tlsOptions(server, true, null, 0, null, null).sslContext();
            assertSame(first, support.tlsOptions(new HashMap<>(server), true, null, 0, null, null).sslContext());
            // the same files for a client are another context
            assertNotSame(first, support.tlsOptions(server, false, "localhost", 443, null, null).sslContext());
            assertSame(support.tlsOptions(Boolean.TRUE, false, "localhost", 443, null, null).sslContext(),
                support.tlsOptions(Boolean.TRUE, false, "example.com", 443, null, null).sslContext());

            // a replaced certificate is picked up
            Path certfile = certificate.certificate().toPath();
            Files.setLastModifiedTime(certfile, FileTime.fromMillis(Files.getLastModifiedTime(certfile).toMillis() + 10_000));
            SslContext rebuilt = support.tlsOptions(server, true, null, 0, null, null).sslContext();
            assertNotSame(first, rebuilt);
            assertSame(rebuilt, support.tlsOptions(server, true, null, 0, null, null).sslContext());

            // shutdown forgets the key material
            support.closeAll().toCompletableFuture().get(5, TimeUnit.SECONDS);
            assertNotSame(rebuilt, support.tlsOptions(server, true, null, 0, null, null).sslContext());
        } finally {
            certificate.delete();
        }
    }

    @Test
    void unknownTlsOptionsAreRejected() {
        NettyPythonEventLoopSupport support = new NettyPythonEventLoopSupport();
        IllegalArgumentException failure = assertThrows(IllegalArgumentException.class,
            () -> support.tlsOptions(Map.of("ca_file", "/tmp/ca.pem", "check_hostname", false), false, "localhost", 443, null, null));
        assertEquals("Unsupported ssl option(s) [ca_file, check_hostname]; the supported options are "
            + "[cafile, certfile, ciphers, client_auth, key_password, keyfile, protocols, trust_all]", failure.getMessage());
    }

    @Test
    void tlsClientsVerifyTheHostName() throws Exception {
        SelfSignedCertificate certificate = new SelfSignedCertificate("localhost");
        EmbeddedChannel channel = new EmbeddedChannel();
        try {
            NettyPythonEventLoopSupport support = new NettyPythonEventLoopSupport();
            String cafile = certificate.certificate().getAbsolutePath();
            assertEquals("HTTPS", endpointIdentification(support, channel, Boolean.TRUE));
            assertEquals("HTTPS", endpointIdentification(support, channel, Map.of("cafile", cafile)));
            assertEquals("HTTPS", endpointIdentification(support, channel, Map.of()));
        } finally {
            channel.finishAndReleaseAll();
            certificate.delete();
        }
    }

    private static String endpointIdentification(NettyPythonEventLoopSupport support, EmbeddedChannel channel, Object ssl) throws Exception {
        NettyPythonEventLoopSupport.TlsOptions options = support.tlsOptions(ssl, false, "localhost", 443, null, null);
        return support.sslHandler(channel, options).engine().getSSLParameters().getEndpointIdentificationAlgorithm();
    }

    @Test
    void aSocketThatCannotBeOpenedIsAnIoFailure() {
        SocketException socketFailure = new SocketException("Protocol family unavailable");
        // what Netty's channel constructors throw: the I/O failure, which Python raises as an OSError
        SocketException thrown = assertThrows(SocketException.class, () -> {
            throw NettyPythonEventLoopSupport.constructorFailure(new InvocationTargetException(new ChannelException("Failed to open a socket.", socketFailure)));
        });
        assertSame(socketFailure, thrown);
        IllegalStateException state = new IllegalStateException("x");
        assertSame(state, NettyPythonEventLoopSupport.constructorFailure(new InvocationTargetException(state)));
        Exception checked = new Exception("checked");
        assertSame(checked, NettyPythonEventLoopSupport.constructorFailure(new InvocationTargetException(checked)).getCause());
    }

}
