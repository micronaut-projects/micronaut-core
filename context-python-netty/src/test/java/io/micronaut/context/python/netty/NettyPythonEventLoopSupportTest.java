package io.micronaut.context.python.netty;

import io.micronaut.http.netty.channel.NettyChannelType;
import io.netty.bootstrap.Bootstrap;
import io.netty.channel.ChannelFuture;
import io.netty.channel.ChannelInboundHandlerAdapter;
import io.netty.channel.EventLoop;
import io.netty.channel.IoHandlerFactory;
import io.netty.channel.MultiThreadIoEventLoopGroup;
import io.netty.channel.epoll.Epoll;
import io.netty.channel.epoll.EpollIoHandler;
import io.netty.channel.kqueue.KQueue;
import io.netty.channel.kqueue.KQueueIoHandler;
import io.netty.channel.nio.NioIoHandler;
import io.netty.channel.socket.nio.NioSocketChannel;
import io.netty.channel.embedded.EmbeddedChannel;
import io.netty.channel.ChannelException;
import io.netty.handler.ssl.SslContext;
import io.netty.handler.ssl.SslHandler;
import io.netty.handler.ssl.util.SelfSignedCertificate;
import org.junit.jupiter.api.DynamicTest;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestFactory;

import java.lang.reflect.InvocationTargetException;
import java.nio.charset.StandardCharsets;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.SocketException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.attribute.BasicFileAttributes;
import java.nio.file.attribute.FileTime;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.Map;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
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
    void aPemFileReplacedWithTheSameModificationTimeIsPickedUp() throws Exception {
        SelfSignedCertificate first = new SelfSignedCertificate("localhost");
        SelfSignedCertificate second = new SelfSignedCertificate("localhost");
        Path directory = Files.createTempDirectory("tls-rotation");
        try {
            Path certfile = directory.resolve("cert.pem");
            Path keyfile = directory.resolve("key.pem");
            FileTime time = FileTime.fromMillis(1_700_000_000_000L);
            install(first, certfile, keyfile, time);
            NettyPythonEventLoopSupport support = new NettyPythonEventLoopSupport();
            Map<String, Object> server = Map.of("certfile", certfile.toString(), "keyfile", keyfile.toString());
            SslContext built = support.tlsOptions(server, true, null, 0, null, null).sslContext();

            // an atomic replacement that keeps the modification time, as a deployment tool copying the files may
            install(second, certfile, keyfile, time);

            assertNotSame(built, support.tlsOptions(server, true, null, 0, null, null).sslContext());
        } finally {
            first.delete();
            second.delete();
            deleteRecursively(directory);
        }
    }

    @Test
    void aFileWithoutAFileKeyReplacedWithTheSameSizeAndTimeIsToldApart() throws Exception {
        Path directory = Files.createTempDirectory("tls-no-file-key");
        try {
            Path file = directory.resolve("cert.pem");
            FileTime time = FileTime.fromMillis(1_700_000_000_000L);
            Files.writeString(file, "first");
            Files.setLastModifiedTime(file, time);
            NettyPythonEventLoopSupport.FileStamp before = NettyPythonEventLoopSupport.fileStamp(file, withoutFileKey(file));
            assertEquals(before, NettyPythonEventLoopSupport.fileStamp(file, withoutFileKey(file)));

            // replaced in place, as on Windows, with contents of the same size and the same time
            Files.writeString(file, "other");
            Files.setLastModifiedTime(file, time);
            BasicFileAttributes after = withoutFileKey(file);
            assertEquals(time, after.lastModifiedTime());
            assertEquals(5, after.size());
            assertNotEquals(before, NettyPythonEventLoopSupport.fileStamp(file, after));
        } finally {
            deleteRecursively(directory);
        }
    }

    /** The attributes of a file as a file system without file keys (Windows) reports them. */
    private static BasicFileAttributes withoutFileKey(Path file) throws Exception {
        BasicFileAttributes attributes = Files.readAttributes(file, BasicFileAttributes.class);
        return new BasicFileAttributes() {
            @Override
            public FileTime lastModifiedTime() {
                return attributes.lastModifiedTime();
            }

            @Override
            public FileTime lastAccessTime() {
                return attributes.lastAccessTime();
            }

            @Override
            public FileTime creationTime() {
                return attributes.creationTime();
            }

            @Override
            public boolean isRegularFile() {
                return attributes.isRegularFile();
            }

            @Override
            public boolean isDirectory() {
                return attributes.isDirectory();
            }

            @Override
            public boolean isSymbolicLink() {
                return attributes.isSymbolicLink();
            }

            @Override
            public boolean isOther() {
                return attributes.isOther();
            }

            @Override
            public long size() {
                return attributes.size();
            }

            @Override
            public Object fileKey() {
                return null;
            }
        };
    }

    @Test
    void tlsContextsOfRotatedPathsAreNotAllKept() throws Exception {
        SelfSignedCertificate certificate = new SelfSignedCertificate("localhost");
        Path directory = Files.createTempDirectory("tls-versions");
        try {
            NettyPythonEventLoopSupport support = new NettyPythonEventLoopSupport();
            int versions = NettyPythonEventLoopSupport.MAX_CACHED_SSL_CONTEXTS + 8;
            for (int version = 0; version < versions; version++) {
                // a client that rotates through versioned certificate paths
                Path certfile = directory.resolve("cert-" + version + ".pem");
                Path keyfile = directory.resolve("key-" + version + ".pem");
                install(certificate, certfile, keyfile, FileTime.fromMillis(System.currentTimeMillis()));
                support.tlsOptions(Map.of("certfile", certfile.toString(), "keyfile", keyfile.toString()), false, "localhost", 443, null, null);
            }
            assertEquals(NettyPythonEventLoopSupport.MAX_CACHED_SSL_CONTEXTS, support.cachedSslContexts());
        } finally {
            certificate.delete();
            deleteRecursively(directory);
        }
    }

    @Test
    void aTlsContextBuiltAfterShutdownIsNotKept() throws Exception {
        SelfSignedCertificate certificate = new SelfSignedCertificate("localhost");
        try {
            NettyPythonEventLoopSupport support = new NettyPythonEventLoopSupport();
            support.closeAll().toCompletableFuture().get(5, TimeUnit.SECONDS);

            // a connect or bind admitted before the shutdown that builds its context after the caches were cleared
            Map<String, Object> server = Map.of(
                "certfile", certificate.certificate().getAbsolutePath(),
                "keyfile", certificate.privateKey().getAbsolutePath()
            );
            SslContext built = support.tlsOptions(server, true, null, 0, null, null).sslContext();
            SslContext defaultClient = support.tlsOptions(Boolean.TRUE, false, "localhost", 443, null, null).sslContext();

            assertEquals(0, support.cachedSslContexts());
            assertNotSame(built, support.tlsOptions(server, true, null, 0, null, null).sslContext());
            assertNotSame(defaultClient, support.tlsOptions(Boolean.TRUE, false, "localhost", 443, null, null).sslContext());
        } finally {
            certificate.delete();
        }
    }

    private static void install(SelfSignedCertificate certificate, Path certfile, Path keyfile, FileTime time) throws Exception {
        for (Path[] copy : new Path[][] {{certificate.certificate().toPath(), certfile}, {certificate.privateKey().toPath(), keyfile}}) {
            Path staged = copy[1].resolveSibling(copy[1].getFileName() + ".new");
            Files.copy(copy[0], staged, StandardCopyOption.REPLACE_EXISTING);
            Files.setLastModifiedTime(staged, time);
            Files.move(staged, copy[1], StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
        }
    }

    private static void deleteRecursively(Path directory) throws Exception {
        try (var files = Files.list(directory)) {
            for (Path file : files.toList()) {
                Files.deleteIfExists(file);
            }
        }
        Files.deleteIfExists(directory);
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

    /**
     * Netty verifies the host name of a client by default, unless a JVM-wide property turns that
     * off; it reads the property once, so this runs in a JVM of its own where it is off, and only the
     * configuration of the support makes the clients verify the host name.
     */
    @Test
    void tlsClientsVerifyTheHostNameWhenNettysDefaultIsOff() throws Exception {
        Path outputFile = Files.createTempFile("endpoint-identification", ".log");
        Process process = new ProcessBuilder(
            Path.of(System.getProperty("java.home"), "bin", "java").toString(),
            "-cp", System.getProperty("java.class.path"),
            "-Dio.netty.handler.ssl.defaultEndpointVerificationAlgorithm=NONE",
            NettyPythonEndpointIdentificationMain.class.getName()
        ).redirectErrorStream(true).redirectOutput(outputFile.toFile()).start();
        try {
            // the output goes to a file: reading the pipe would wait for a stalled child to close it
            boolean exited = process.waitFor(2, TimeUnit.MINUTES);
            String output = Files.readString(outputFile, StandardCharsets.UTF_8);
            assertTrue(exited, "the child JVM did not exit: " + output);
            assertEquals(0, process.exitValue(), output);
            // the plain builder shows the default is off in that JVM
            assertTrue(output.contains("netty-default=null verified=HTTPS,HTTPS,HTTPS"), output);
        } finally {
            process.destroyForcibly();
            Files.deleteIfExists(outputFile);
        }
    }

    private static String endpointIdentification(NettyPythonEventLoopSupport support, EmbeddedChannel channel, Object ssl) throws Exception {
        NettyPythonEventLoopSupport.TlsOptions options = support.tlsOptions(ssl, false, "localhost", 443, null, null);
        return support.sslHandler(channel, options).engine().getSSLParameters().getEndpointIdentificationAlgorithm();
    }

    @Test
    void aSocketThatCannotBeOpenedFailsTheConnectWithTheIoFailure() throws Exception {
        MultiThreadIoEventLoopGroup group = new MultiThreadIoEventLoopGroup(1, NioIoHandler.newFactory());
        try {
            // the bootstraps create their channels as newChannel does: Netty's reflective factory would
            // wrap the I/O failure in two more exceptions, and Python would not see an OSError
            ChannelFuture connect = new Bootstrap()
                .group(group)
                .channelFactory(() -> NettyPythonEventLoopSupport.newChannel(UnopenableChannel.class, NettyChannelType.CLIENT_SOCKET))
                .handler(new ChannelInboundHandlerAdapter())
                .connect(new InetSocketAddress(InetAddress.getLoopbackAddress(), 1));
            assertTrue(connect.await(5, TimeUnit.SECONDS));
            assertInstanceOf(SocketException.class, connect.cause());
            assertEquals("Protocol family unavailable", connect.cause().getMessage());
        } finally {
            group.shutdownGracefully(0, 0, TimeUnit.SECONDS).syncUninterruptibly();
        }
    }

    /**
     * A channel whose socket cannot be opened, failing as Netty's channels do.
     */
    public static final class UnopenableChannel extends NioSocketChannel {
        public UnopenableChannel() {
            super(unopenable());
        }

        private static java.nio.channels.SocketChannel unopenable() {
            throw new ChannelException("Failed to open a socket.", new SocketException("Protocol family unavailable"));
        }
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
