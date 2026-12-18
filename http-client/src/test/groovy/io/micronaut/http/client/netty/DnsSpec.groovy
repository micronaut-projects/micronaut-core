package io.micronaut.http.client.netty

import io.micronaut.context.ApplicationContext
import io.micronaut.context.annotation.Requires
import io.micronaut.context.exceptions.ConfigurationException
import io.micronaut.http.HttpRequest
import io.micronaut.http.annotation.Controller
import io.micronaut.http.annotation.Get
import io.micronaut.http.client.DefaultHttpClientConfiguration
import io.micronaut.http.client.HttpClient
import io.micronaut.http.client.HttpClientAddressPolicy
import io.micronaut.http.client.HttpClientConfiguration
import io.micronaut.http.client.LoadBalancer
import io.micronaut.http.client.annotation.Client
import io.micronaut.http.client.exceptions.HttpClientException
import io.micronaut.runtime.ApplicationConfiguration
import io.micronaut.runtime.server.EmbeddedServer
import io.micronaut.websocket.WebSocketClient
import io.micronaut.websocket.annotation.ClientWebSocket
import io.micronaut.websocket.annotation.OnMessage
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

    def "the checked IP retains the hostname for TLS and the HTTP authority"() {
        given:
        def certificate = new SelfSignedCertificate("example.com")
        def server = ApplicationContext.run(EmbeddedServer, [
                'spec.name': 'DnsSpec',
                'micronaut.server.ssl.enabled': true,
                'micronaut.server.ssl.port': -1,
                'micronaut.server.ssl.key-store.key-path': certificate.privateKey().toURI().toString(),
                'micronaut.server.ssl.key-store.certificate-path': certificate.certificate().toURI().toString()
        ])
        def config = new DefaultHttpClientConfiguration()
        config.addressResolverGroupName = 'test-resolver'
        config.sslConfiguration.trustStore.path = certificate.certificate().toURI().toString()
        config.addressPolicy = { host, port, addresses ->
            if (addresses != [InetAddress.ofLiteral('127.0.0.1')]) {
                throw new HttpClientException("Unexpected addresses")
            }
        } as HttpClientAddressPolicy
        def client = server.applicationContext.createBean(HttpClient, LoadBalancer.empty(), config)

        expect:
        client.toBlocking().retrieve("https://example.com:${server.port}/dns-spec/host".toString()) == "example.com:${server.port}"

        cleanup:
        client?.close()
        server?.close()
        certificate.delete()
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
        def e = thrown(HttpClientException)
        e.message.contains("rejected the destination 127.0.0.1:${server.port}")

        cleanup:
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
        @Get("/host")
        String host(HttpRequest<?> request) {
            request.headers.get("Host")
        }

        @Get("/foo")
        String foo() {
            return "foo"
        }
    }
}
