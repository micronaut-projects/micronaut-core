package io.micronaut.http.client.netty

import io.micronaut.context.ApplicationContext
import io.micronaut.context.annotation.Requires
import io.micronaut.context.exceptions.ConfigurationException
import io.micronaut.http.HttpHeaders
import io.micronaut.http.HttpRequest
import io.micronaut.http.HttpResponse
import io.micronaut.http.HttpVersion
import io.micronaut.http.annotation.Controller
import io.micronaut.http.annotation.Get
import io.micronaut.http.client.DefaultHttpClientConfiguration
import io.micronaut.http.client.HttpClient
import io.micronaut.http.client.HttpClientAddressPolicy
import io.micronaut.http.client.HttpClientConfiguration
import io.micronaut.http.client.HttpVersionSelection
import io.micronaut.http.client.LoadBalancer
import io.micronaut.http.client.annotation.Client
import io.micronaut.http.client.exceptions.HttpClientException
import io.micronaut.runtime.ApplicationConfiguration
import io.micronaut.runtime.server.EmbeddedServer
import io.micronaut.websocket.WebSocketClient
import io.micronaut.websocket.WebSocketSession
import io.micronaut.websocket.annotation.ClientWebSocket
import io.micronaut.websocket.annotation.OnMessage
import io.micronaut.websocket.annotation.OnOpen
import io.micronaut.websocket.annotation.ServerWebSocket
import io.micronaut.websocket.exceptions.WebSocketClientException
import io.netty.channel.nio.NioEventLoopGroup
import io.netty.handler.ssl.util.SelfSignedCertificate
import io.netty.resolver.AbstractAddressResolver
import io.netty.resolver.AddressResolver
import io.netty.resolver.AddressResolverGroup
import io.netty.util.concurrent.EventExecutor
import io.netty.util.concurrent.Promise
import jakarta.inject.Inject
import jakarta.inject.Named
import jakarta.inject.Singleton
import reactor.core.publisher.Mono
import spock.lang.Specification
import spock.util.concurrent.PollingConditions

import java.time.Duration
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.ExecutionException
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.stream.Stream

class DnsSpec extends Specification {
    def resolution() {
        given:
        def host = "cloudflare.com"
        def choices = Stream.of(InetAddress.getAllByName(host))
                .filter(a -> a instanceof Inet4Address)
                .toList()
        def group = new NioEventLoopGroup(1)
        def loop = group.next()
        def unresolved = InetSocketAddress.createUnresolved(host, 80)

        expect:"Test domain must have multiple records"
        choices.size() > 1

        ConnectionManager.getResolver(HttpClientConfiguration.DnsResolutionMode.NOOP)
                .getResolver(loop)
                .resolve(unresolved).get() == unresolved

        when:
        def defaultAddress = (InetSocketAddress) ConnectionManager.getResolver(HttpClientConfiguration.DnsResolutionMode.DEFAULT)
                .getResolver(loop)
                .resolve(unresolved).get()
        then:
        choices.contains(defaultAddress.address)


        when:
        def roundRobinResolver = ConnectionManager.getResolver(HttpClientConfiguration.DnsResolutionMode.ROUND_ROBIN)
                .getResolver(loop)
        def seen = new HashSet<InetAddress>()
        for (int i = 0; i < 20; i++) {
            def addr = (InetSocketAddress) roundRobinResolver.resolve(unresolved).get()
            if (addr.address instanceof Inet4Address) {
                seen.add(addr.address)
            }
        }
        then:
        choices.containsAll(seen)
        seen.size() > 1

        cleanup:
        group.shutdownGracefully()
    }

    def namedResolver() {
        given:
        def ctx = ApplicationContext.run([
                'spec.name': 'DnsSpec',
                'micronaut.http.client.address-resolver-group-name': 'test-resolver',
                'micronaut.server.port': -1
        ])
        def server = ctx.getBean(EmbeddedServer)
        server.start()
        def client = ctx.createBean(HttpClient, "http://example.com:" + server.port).toBlocking()

        expect:
        client.retrieve("/dns-spec/foo") == "foo"

        cleanup:
        client.close()
        server.close()
    }

    def "a policy checks every answer and connects without another lookup"() {
        given:
        def server = ApplicationContext.run(EmbeddedServer, ['spec.name': 'DnsSpec', 'micronaut.server.port': -1])
        def ctx = server.applicationContext
        def resolver = ctx.getBean(TestResolverGroup)
        def config = new DefaultHttpClientConfiguration()
        config.dnsResolutionMode = HttpClientConfiguration.DnsResolutionMode.NOOP
        config.addressResolverGroupName = 'test-resolver'
        config.addressPolicy = { host, port, addresses ->
            if (host != 'example.com' || port != server.port || addresses != [InetAddress.ofLiteral('127.0.0.1')]) {
                throw new HttpClientException("Unexpected addresses")
            }
        } as HttpClientAddressPolicy
        def client = ctx.createBean(HttpClient, LoadBalancer.empty(), config)
        def url = "http://example.com:${server.port}/dns-spec/foo".toString()

        expect:
        client.toBlocking().retrieve(url) == "foo"
        resolver.lookups.get() == 1

        when:
        resolver.mixed = true
        def other = ctx.createBean(HttpClient, LoadBalancer.empty(), config)
        other.toBlocking().retrieve(url)

        then:
        thrown(HttpClientException)
        resolver.lookups.get() == 2

        cleanup:
        other?.close()
        client?.close()
        server.close()
    }

    def "the checked IP retains the hostname for TLS and the HTTP authority over #alpn"() {
        given:
        def certificate = new SelfSignedCertificate("example.com")
        def server = ApplicationContext.run(EmbeddedServer, [
                'spec.name': 'DnsSpec',
                'micronaut.server.http-version': '2.0',
                'micronaut.server.ssl.enabled': true,
                'micronaut.server.ssl.port': -1,
                'micronaut.server.ssl.key-store.key-path': certificate.privateKey().toURI().toString(),
                'micronaut.server.ssl.key-store.certificate-path': certificate.certificate().toURI().toString()
        ])
        def config = new DefaultHttpClientConfiguration()
        config.addressResolverGroupName = 'test-resolver'
        config.alpnModes = [alpn]
        config.sslConfiguration.trustStore.path = certificate.certificate().toURI().toString()
        List<String> checked = new CopyOnWriteArrayList<>()
        config.addressPolicy = { host, port, addresses ->
            checked << "$host:$port=$addresses".toString()
            if (addresses != [InetAddress.ofLiteral('127.0.0.1')]) {
                throw new HttpClientException("Unexpected addresses")
            }
        } as HttpClientAddressPolicy
        def client = server.applicationContext.createBean(HttpClient, LoadBalancer.empty(), config)

        expect:
        client.toBlocking().retrieve("https://example.com:${server.port}/dns-spec/authority".toString()) == "example.com:${server.port} $version"
        checked == ["example.com:${server.port}=${[InetAddress.ofLiteral('127.0.0.1')]}".toString()]

        cleanup:
        client?.close()
        server?.close()
        certificate.delete()

        where:
        alpn                               | version
        HttpVersionSelection.ALPN_HTTP_1   | HttpVersion.HTTP_1_1
        HttpVersionSelection.ALPN_HTTP_2   | HttpVersion.HTTP_2_0
    }

    def "a reused connection is not checked again, a new connection is"() {
        given:
        def server = ApplicationContext.run(EmbeddedServer, ['spec.name': 'DnsSpec', 'micronaut.server.port': -1])
        def resolver = server.applicationContext.getBean(TestResolverGroup)
        def checks = new AtomicInteger()
        def config = new DefaultHttpClientConfiguration()
        config.addressResolverGroupName = 'test-resolver'
        config.addressPolicy = { host, port, addresses -> checks.incrementAndGet() } as HttpClientAddressPolicy
        def client = server.applicationContext.createBean(HttpClient, LoadBalancer.empty(), config)
        def base = "http://example.com:${server.port}/dns-spec"

        when: 'two requests share one connection'
        client.toBlocking().retrieve("$base/foo".toString())
        client.toBlocking().retrieve("$base/foo".toString())

        then:
        checks.get() == 1
        resolver.lookups.get() == 1

        when: 'the server closes that connection, so the next request opens a new one'
        client.toBlocking().retrieve("$base/close".toString())
        new PollingConditions(timeout: 10).eventually {
            assert client.toBlocking().retrieve("$base/foo".toString()) == "foo"
            assert checks.get() == 2
        }

        then:
        resolver.lookups.get() == 2

        cleanup:
        client?.close()
        server.close()
    }

    def "a primary lookup waits for a busy worker"() {
        given:
        def server = ApplicationContext.run(EmbeddedServer, ['spec.name': 'DnsSpec', 'micronaut.server.port': -1])
        def ctx = server.applicationContext
        def resolver = ctx.getBean(TestResolverGroup)
        resolver.started = new CountDownLatch(8)
        resolver.release = new CountDownLatch(1)
        def config = new DefaultHttpClientConfiguration()
        config.addressResolverGroupName = 'test-resolver'
        config.addressPolicy = { host, port, addresses -> } as HttpClientAddressPolicy
        def client = ctx.createBean(HttpClient, LoadBalancer.empty(), config)
        def fetch = { int n ->
            Mono.from(client.retrieve(HttpRequest.GET("http://host${n}.example.com:${server.port}/dns-spec/foo".toString()), String)).toFuture()
        }

        when:
        def pending = (1..8).collect(fetch)

        then:
        resolver.started.await(10, TimeUnit.SECONDS)

        when:
        def waiting = fetch(9)

        then: "the ninth lookup reaches the executor while every worker is still busy"
        new PollingConditions(timeout: 10).eventually {
            assert client.connectionManager().lookupExecutor().queuedLookups() == 1
        }

        when:
        resolver.release.countDown()

        then:
        waiting.get(10, TimeUnit.SECONDS) == 'foo'
        pending.every { it.get(10, TimeUnit.SECONDS) == 'foo' }
        resolver.lookups.get() == 9

        cleanup:
        resolver.release.countDown()
        client?.close()
        server.close()
    }

    def "a proxy that the configuration picks for one connection is refused"() {
        given:
        def server = ApplicationContext.run(EmbeddedServer, ['spec.name': 'DnsSpec', 'micronaut.server.port': -1])
        def resolver = server.applicationContext.getBean(TestResolverGroup)
        def config = new DefaultHttpClientConfiguration() {
            @Override
            Proxy resolveProxy(boolean isSsl, String host, int port) {
                return new Proxy(Proxy.Type.HTTP, new InetSocketAddress(InetAddress.loopbackAddress, server.port))
            }
        }
        config.addressResolverGroupName = 'test-resolver'
        config.addressPolicy = { host, port, addresses -> } as HttpClientAddressPolicy
        def client = server.applicationContext.createBean(HttpClient, LoadBalancer.empty(), config)

        when:
        client.toBlocking().retrieve("http://example.com:${server.port}/dns-spec/foo".toString())

        then:
        def e = thrown(Exception)
        causes(e).any { it instanceof ConfigurationException && it.message.contains("proxy") }
        resolver.lookups.get() == 0

        cleanup:
        client?.close()
        server.close()
    }

    private static List<Throwable> causes(Throwable e) {
        def all = []
        for (Throwable t = e; t != null && !all.contains(t); t = t.cause) {
            all << t
        }
        return all
    }

    def "a round-robin client applies the policy"() {
        given:
        def server = ApplicationContext.run(EmbeddedServer, ['spec.name': 'DnsSpec', 'micronaut.server.port': -1])
        List<String> checked = new CopyOnWriteArrayList<>()
        def config = new DefaultHttpClientConfiguration()
        config.dnsResolutionMode = HttpClientConfiguration.DnsResolutionMode.ROUND_ROBIN
        config.addressPolicy = { host, port, addresses -> checked << "$host=$addresses".toString() } as HttpClientAddressPolicy
        def client = server.applicationContext.createBean(HttpClient, LoadBalancer.empty(), config)

        expect:
        client.toBlocking().retrieve("http://127.0.0.1:${server.port}/dns-spec/foo".toString()) == "foo"
        checked == ["127.0.0.1=${[InetAddress.ofLiteral('127.0.0.1')]}".toString()]

        cleanup:
        client?.close()
        server.close()
    }

    def "a WebSocket connection is checked"() {
        given:
        def server = ApplicationContext.run(EmbeddedServer, ['spec.name': 'DnsSpec', 'micronaut.server.port': -1])
        List<String> checked = new CopyOnWriteArrayList<>()
        def config = new DefaultHttpClientConfiguration()
        config.addressResolverGroupName = 'test-resolver'
        config.addressPolicy = { host, port, addresses ->
            checked << host
            throw new HttpClientException("refused")
        } as HttpClientAddressPolicy
        def client = (WebSocketClient) server.applicationContext.createBean(HttpClient, LoadBalancer.empty(), config)

        when:
        Mono.from(client.connect(PolicyWebSocket, HttpRequest.GET("ws://example.com:${server.port}/dns-spec/ws".toString())))
            .toFuture().get(10, TimeUnit.SECONDS)

        then:
        def e = thrown(ExecutionException)
        e.cause instanceof WebSocketClientException
        checked == ['example.com']

        cleanup:
        client?.close()
        server.close()
    }

    def "a restarted client checks new connections on new workers"() {
        given:
        def server = ApplicationContext.run(EmbeddedServer, ['spec.name': 'DnsSpec', 'micronaut.server.port': -1])
        def resolver = server.applicationContext.getBean(TestResolverGroup)
        def config = new DefaultHttpClientConfiguration()
        config.addressResolverGroupName = 'test-resolver'
        config.addressPolicy = { host, port, addresses -> } as HttpClientAddressPolicy
        def client = server.applicationContext.createBean(HttpClient, LoadBalancer.empty(), config)
        def url = "http://example.com:${server.port}/dns-spec/foo".toString()
        client.toBlocking().retrieve(url)
        def first = client.connectionManager().lookupExecutor()

        when:
        client.stop()
        client.start()

        then:
        first.isShutdown()
        !client.connectionManager().lookupExecutor().isShutdown()
        client.toBlocking().retrieve(url) == "foo"
        resolver.lookups.get() == 2

        cleanup:
        client?.close()
        server.close()
    }

    def "an injected client with a configuration of its own is restricted"() {
        given:
        def server = ApplicationContext.run(EmbeddedServer, ['spec.name': 'DnsSpec', 'micronaut.server.port': -1])
        def holder = server.applicationContext.getBean(ExternalClientHolder)

        when:
        holder.httpClient.toBlocking().retrieve("http://127.0.0.1:${server.port}/dns-spec/foo".toString())

        then:
        thrown(HttpClientException)
        server.applicationContext.getBean(MyCtrl).fooCalls.get() == 0

        cleanup:
        server.close()
    }

    def "an allowed WebSocket connection is checked and exchanges messages"() {
        given:
        def server = ApplicationContext.run(EmbeddedServer, ['spec.name': 'DnsSpec', 'micronaut.server.port': -1])
        List<String> checked = new CopyOnWriteArrayList<>()
        def config = new DefaultHttpClientConfiguration()
        config.addressResolverGroupName = 'test-resolver'
        config.addressPolicy = { host, port, addresses -> checked << "$host=$addresses".toString() } as HttpClientAddressPolicy
        def client = (WebSocketClient) server.applicationContext.createBean(HttpClient, LoadBalancer.empty(), config)

        when:
        EchoClient endpoint = Mono.from(client.connect(EchoClient, HttpRequest.GET("ws://example.com:${server.port}/dns-spec/echo".toString())))
            .block(Duration.ofSeconds(10))
        endpoint.session.sendSync("hello")

        then:
        new PollingConditions(timeout: 10).eventually {
            assert endpoint.messages.poll() == "hello"
        }
        checked == ["example.com=${[InetAddress.ofLiteral('127.0.0.1')]}".toString()]

        cleanup:
        endpoint?.close()
        client?.close()
        server.close()
    }

    def "the public preset refuses the loopback host #host"() {
        given:
        def server = ApplicationContext.run(EmbeddedServer, ['spec.name': 'DnsSpec', 'micronaut.server.port': -1])
        List<List<InetAddress>> checked = new CopyOnWriteArrayList<>()
        def config = new DefaultHttpClientConfiguration()
        config.addressPolicy = { h, port, addresses ->
            checked << addresses
            HttpClientAddressPolicy.publicAddresses().validate(h, port, addresses)
        } as HttpClientAddressPolicy
        def client = server.applicationContext.createBean(HttpClient, LoadBalancer.empty(), config)

        when:
        client.toBlocking().retrieve("http://$host:${server.port}/dns-spec/foo".toString())

        then:
        def e = thrown(HttpClientException)
        e.message.endsWith("The HTTP client address policy rejected the destination $host:${server.port}")
        checked.size() == 1
        checked[0].every { it.loopbackAddress }
        server.applicationContext.getBean(MyCtrl).fooCalls.get() == 0

        cleanup:
        client?.close()
        server.close()

        where:
        host << ['localhost', '[::1]', '[0:0:0:0:0:0:0:1]', '2130706433', '127.1', '[::ffff:127.0.0.1]']
    }

    def "a refreshed client keeps checking new connections"() {
        given:
        def server = ApplicationContext.run(EmbeddedServer, ['spec.name': 'DnsSpec', 'micronaut.server.port': -1])
        def resolver = server.applicationContext.getBean(TestResolverGroup)
        def config = new DefaultHttpClientConfiguration()
        config.addressResolverGroupName = 'test-resolver'
        config.addressPolicy = { host, port, addresses ->
            if (addresses.size() != 1) {
                throw new HttpClientException("Unexpected addresses")
            }
        } as HttpClientAddressPolicy
        def client = server.applicationContext.createBean(HttpClient, LoadBalancer.empty(), config)
        def fetch = { String host -> client.toBlocking().retrieve("http://${host}:${server.port}/dns-spec/foo".toString()) }
        fetch('host1.example.com')

        when:
        client.connectionManager().refresh()

        then:
        !client.connectionManager().lookupExecutor().isShutdown()
        fetch('host2.example.com') == 'foo'
        resolver.lookups.get() == 2

        when:
        resolver.mixed = true
        fetch('host3.example.com')

        then:
        thrown(HttpClientException)

        cleanup:
        client?.close()
        server.close()
    }

    def "a copied connection manager runs its lookups on its own workers"() {
        given:
        def server = ApplicationContext.run(EmbeddedServer, ['spec.name': 'DnsSpec', 'micronaut.server.port': -1])
        def config = new DefaultHttpClientConfiguration()
        config.addressResolverGroupName = 'test-resolver'
        config.connectTimeout = Duration.ofSeconds(7)
        config.addressPolicy = { host, port, addresses -> } as HttpClientAddressPolicy
        def client = server.applicationContext.createBean(HttpClient, LoadBalancer.empty(), config)
        def original = client.connectionManager()
        def copy = new ConnectionManager(original)
        copy.start()
        def key = new DefaultHttpClient.RequestKey(client, URI.create("http://example.com:${server.port}"))

        when: 'the original stops, its workers with it'
        original.shutdown()
        copy.connect(key, null, null).toCompletableFuture().get(10, TimeUnit.SECONDS)

        then:
        noExceptionThrown()
        original.lookupExecutor().isShutdown()
        !copy.lookupExecutor().isShutdown()
        // the copy keeps how long its lookups may wait for a worker
        ConnectionManager.getDeclaredField("resolverGroup").with { accessible = true; it.get(copy) }.maxQueueWait() == Duration.ofSeconds(7)

        cleanup:
        copy?.shutdown()
        client?.close()
        server.close()
    }

    def "lookups whose requests gave up waiting for a worker are dropped"() {
        given:
        def server = ApplicationContext.run(EmbeddedServer, ['spec.name': 'DnsSpec', 'micronaut.server.port': -1])
        def resolver = server.applicationContext.getBean(TestResolverGroup)
        resolver.started = new CountDownLatch(8)
        resolver.release = new CountDownLatch(1)
        def config = new DefaultHttpClientConfiguration()
        config.addressResolverGroupName = 'test-resolver'
        config.connectionPoolConfiguration.acquireTimeout = Duration.ofMillis(200)
        config.addressPolicy = { host, port, addresses -> } as HttpClientAddressPolicy
        def client = server.applicationContext.createBean(HttpClient, LoadBalancer.empty(), config)
        def fetch = { int n ->
            Mono.from(client.retrieve(HttpRequest.GET("http://host${n}.example.com:${server.port}/dns-spec/foo".toString()), String)).toFuture()
        }
        (1..8).each(fetch)
        resolver.started.await(10, TimeUnit.SECONDS)
        def queued = (9..12).collect(fetch)

        when: 'the queued requests time out before a worker is free'
        queued.each {
            try {
                it.get(10, TimeUnit.SECONDS)
            } catch (ExecutionException ignored) {
            }
        }
        resolver.release.countDown()

        then: 'their lookups never run, and a new request finds a free worker'
        fetch(13).get(10, TimeUnit.SECONDS) == 'foo'
        client.connectionManager().lookupExecutor().queuedLookups() == 0
        resolver.lookups.get() == 9

        cleanup:
        resolver.release.countDown()
        client?.close()
        server.close()
    }

    def "closing the client fails a request whose lookup is still queued"() {
        given:
        def server = ApplicationContext.run(EmbeddedServer, ['spec.name': 'DnsSpec', 'micronaut.server.port': -1])
        def resolver = server.applicationContext.getBean(TestResolverGroup)
        resolver.started = new CountDownLatch(8)
        resolver.release = new CountDownLatch(1)
        def config = new DefaultHttpClientConfiguration()
        config.addressResolverGroupName = 'test-resolver'
        config.addressPolicy = { host, port, addresses -> } as HttpClientAddressPolicy
        def client = server.applicationContext.createBean(HttpClient, LoadBalancer.empty(), config)
        def fetch = { int n ->
            Mono.from(client.retrieve(HttpRequest.GET("http://host${n}.example.com:${server.port}/dns-spec/foo".toString()), String)).toFuture()
        }
        (1..8).each(fetch)
        resolver.started.await(10, TimeUnit.SECONDS)
        def queued = fetch(9)
        new PollingConditions(timeout: 10).eventually {
            assert client.connectionManager().lookupExecutor().queuedLookups() == 1
        }

        when:
        client.close()
        queued.get(10, TimeUnit.SECONDS)

        then:
        def e = thrown(ExecutionException)
        e.cause instanceof HttpClientException

        when: "the busy workers finish"
        resolver.release.countDown()
        Thread.sleep(500)

        then: "the queued lookup was dropped, not run late"
        resolver.lookups.get() == 8

        cleanup:
        resolver.release.countDown()
        client?.close()
        server.close()
    }

    @Named("external")
    @Singleton
    @Requires(property = "spec.name", value = "DnsSpec")
    static class ExternalHttpClientConfiguration extends HttpClientConfiguration {
        private final ConnectionPoolConfiguration pool = new ConnectionPoolConfiguration()

        ExternalHttpClientConfiguration(ApplicationConfiguration configuration) {
            super(configuration)
            setAddressPolicy(HttpClientAddressPolicy.publicAddresses())
        }

        @Override
        ConnectionPoolConfiguration getConnectionPoolConfiguration() {
            return pool
        }
    }

    @Singleton
    @Requires(property = "spec.name", value = "DnsSpec")
    static class ExternalClientHolder {
        @Inject
        @Client(configuration = ExternalHttpClientConfiguration)
        HttpClient httpClient
    }

    @ClientWebSocket
    static abstract class PolicyWebSocket implements AutoCloseable {
        @OnMessage
        void onMessage(String message) {
        }
    }

    @Singleton
    @Requires(property = "spec.name", value = "DnsSpec")
    @Named("test-resolver")
    static class TestResolverGroup extends AddressResolverGroup<InetSocketAddress> {
        final AtomicInteger lookups = new AtomicInteger()
        volatile boolean mixed
        volatile CountDownLatch started = new CountDownLatch(0)
        volatile CountDownLatch release = new CountDownLatch(0)

        @Override
        protected AddressResolver<InetSocketAddress> newResolver(EventExecutor executor) throws Exception {
            return new AbstractAddressResolver<InetSocketAddress>(executor) {
                @Override
                protected boolean doIsResolved(InetSocketAddress address) {
                    return !address.isUnresolved()
                }

                @Override
                protected void doResolve(InetSocketAddress unresolvedAddress, Promise<InetSocketAddress> promise) throws Exception {
                    lookups.incrementAndGet()
                    if (unresolvedAddress.hostString == "example.com") {
                        promise.trySuccess(new InetSocketAddress("127.0.0.1", unresolvedAddress.port))
                    } else {
                        promise.tryFailure(new Exception("Unexpected address"))
                    }
                }

                @Override
                protected void doResolveAll(InetSocketAddress unresolvedAddress, Promise<List<InetSocketAddress>> promise) throws Exception {
                    lookups.incrementAndGet()
                    started.countDown()
                    release.await(15, TimeUnit.SECONDS)
                    if (unresolvedAddress.hostString == "example.com" || unresolvedAddress.hostString.endsWith(".example.com")) {
                        def answers = [new InetSocketAddress("127.0.0.1", unresolvedAddress.port)]
                        if (mixed) {
                            answers.add(new InetSocketAddress("127.0.0.2", unresolvedAddress.port))
                        }
                        promise.trySuccess(answers)
                    } else {
                        promise.tryFailure(new Exception("Unexpected address"))
                    }
                }
            }
        }
    }

    @Controller("/dns-spec")
    @Requires(property = "spec.name", value = "DnsSpec")
    static class MyCtrl {
        final AtomicInteger fooCalls = new AtomicInteger()

        @Get("/authority")
        String authority(HttpRequest<?> request) {
            "${request.headers.get("Host")} ${request.httpVersion}"
        }

        @Get("/foo")
        String foo() {
            fooCalls.incrementAndGet()
            return "foo"
        }

        @Get("/close")
        HttpResponse<String> close() {
            HttpResponse.ok("closing").header(HttpHeaders.CONNECTION, "close")
        }
    }

    @Requires(property = "spec.name", value = "DnsSpec")
    @ServerWebSocket("/dns-spec/echo")
    static class EchoServer {
        @OnMessage
        void onMessage(String message, WebSocketSession session) {
            session.sendSync(message)
        }
    }

    @ClientWebSocket
    static abstract class EchoClient implements AutoCloseable {
        final Queue<String> messages = new ConcurrentLinkedQueue<>()
        WebSocketSession session

        @OnOpen
        void onOpen(WebSocketSession session) {
            this.session = session
        }

        @OnMessage
        void onMessage(String message) {
            messages.add(message)
        }
    }
}
