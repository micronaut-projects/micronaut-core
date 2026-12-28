package io.micronaut.http.client.config

import io.micronaut.context.ApplicationContext
import io.micronaut.http.HttpVersion
import io.micronaut.http.client.DefaultHttpClientConfiguration
import io.micronaut.http.client.HttpClientConfiguration
import io.micronaut.http.client.HttpVersionSelection
import io.micronaut.inject.qualifiers.Qualifiers
import spock.lang.Issue
import spock.lang.Specification

import java.time.Duration

class DefaultHttpClientConfigurationSpec extends Specification {

    void "redirect allows filtered headers"() {
        given:
        ApplicationContext ctx = ApplicationContext.run()
        HttpClientConfiguration config = ctx.getBean(HttpClientConfiguration)

        expect:
        (["Host", "Connection"] as Set<String>) == config.redirectAlwaysFilteredHeaders

        cleanup:
        ctx.close()
    }

    void "redirect additional non preserve body filtered headers"() {
        given:
        ApplicationContext ctx = ApplicationContext.run()
        HttpClientConfiguration config = ctx.getBean(HttpClientConfiguration)

        expect:
        (["Content-Length", "Content-Type", "Transfer-Encoding"] as Set<String>) == config.redirectAdditionalNonPreserveBodyFilteredHeaders

        cleanup:
        ctx.close()
    }

    void "redirect cross origin filtered headers"() {
        given:
        ApplicationContext ctx = ApplicationContext.run()
        HttpClientConfiguration config = ctx.getBean(HttpClientConfiguration)

        expect:
        (["Authorization", "Proxy-Authorization", "Cookie"] as Set<String>) == config.redirectCrossOriginFilteredHeaders

        cleanup:
        ctx.close()
    }

    void "test config for #key"() {
        given:
        def ctx = ApplicationContext.run(
                ("micronaut.http.client.$key".toString()): value
        )
        HttpClientConfiguration config = ctx.getBean(HttpClientConfiguration)

        expect:
        config[property] == expected

        cleanup:
        ctx.close()

        where:
        key                         | property                 | value   | expected
        'read-timeout'              | 'readTimeout'            | '15s'   | Optional.of(Duration.ofSeconds(15))
        'proxy-type'                | 'proxyType'              | 'http'  | Proxy.Type.HTTP
        'read-idle-timeout'         | 'readIdleTimeout'        | '-1s'   | Optional.of(Duration.ofSeconds(-1))
        'read-idle-timeout'         | 'readIdleTimeout'        | '1s'    | Optional.of(Duration.ofSeconds(1))
        'read-idle-timeout'         | 'readIdleTimeout'        | '-1'    | Optional.empty()
        'connect-ttl'               | 'connectTtl'             | '1s'    | Optional.of(Duration.ofSeconds(1))
        'exception-on-error-status' | 'exceptionOnErrorStatus' | 'false' | false
        'shutdown-quiet-period'     | 'shutdownQuietPeriod'    | '1ms'   | Optional.of(Duration.ofMillis(1))
        'shutdown-quiet-period'     | 'shutdownQuietPeriod'    | '2s'    | Optional.of(Duration.ofSeconds(2))
        'shutdown-timeout'          | 'shutdownTimeout'        | '100ms' | Optional.of(Duration.ofMillis(100))
        'shutdown-timeout'          | 'shutdownTimeout'        | '15s'   | Optional.of(Duration.ofSeconds(15))
        'follow-redirects'          | 'followRedirects'        | 'false' | false
        'max-redirects'             | 'maxRedirects'           | '7'     | 7
        'max-header-size'           | 'maxHeaderSize'          | '16384' | 16384
        'max-initial-line-length'   | 'maxInitialLineLength'   | '8192'  | 8192
        'max-chunk-size'            | 'maxChunkSize'           | '16384' | 16384
    }

    void "test pool config"() {
        given:
        def ctx = ApplicationContext.run(
                'micronaut.http.client.pool.enabled': false
        )
        HttpClientConfiguration config = ctx.getBean(HttpClientConfiguration)

        expect:
        !config.connectionPoolConfiguration.enabled

        cleanup:
        ctx.close()
    }

    void "test WebSocket compression config"() {
        given:
        def ctx = ApplicationContext.run(
                'micronaut.http.client.ws.compression.enabled': false
        )
        HttpClientConfiguration config = ctx.getBean(HttpClientConfiguration)
        HttpClientConfiguration.WebSocketCompressionConfiguration compressionConfig = config.getWebSocketCompressionConfiguration()

        expect:
        !config.webSocketCompressionConfiguration.enabled

        cleanup:
        ctx.close()
    }

    void "test overriding logger for the client"() {
        given:
        def ctx = ApplicationContext.run(
                'micronaut.http.client.loggerName': 'myclient.custom.logger'
        )
        HttpClientConfiguration config = ctx.getBean(HttpClientConfiguration)

        expect:
        config.loggerName == Optional.of('myclient.custom.logger')

        cleanup:
        ctx.close()
    }

    void "test setting a proxy selector" () {
        given: "a http client config and two addresses"
        def config = new DefaultHttpClientConfiguration()

        when: "I register proxy selector that use proxy for addressOne but not for addressTwo"
        config.setProxySelector(new ProxySelector() {

            @Override
            List<Proxy> select(URI uri) {
                uri.host == 'a' ? [ new Proxy(Proxy.Type.HTTP, new InetSocketAddress(8080)) ] : [ Proxy.NO_PROXY ]
            }

            @Override
            void connectFailed(URI uri, SocketAddress sa, IOException ioe) {
                // do nothing
            }
        })

        then: "proxy is used for first address but not for the second"
        def proxyOne = config.resolveProxy(false, "a", 80)

        proxyOne.type() == Proxy.Type.HTTP
        proxyOne.address().port == 8080

        config.resolveProxy(false, "b", 80) == Proxy.NO_PROXY
    }

    @Issue('https://github.com/micronaut-projects/micronaut-core/pull/10013')
    void "default connection pool idle timeout"() {
        given:
        def cfg = new DefaultHttpClientConfiguration()

        expect:
        cfg.connectionPoolIdleTimeout == Optional.of(Duration.ofSeconds(60))
    }

    void "service client configuration inherits pcap logging path pattern"() {
        given:
        def pcapLoggingPathPattern = '/tmp/{localAddress}-{remoteAddress}-{qualifier}-{random}-{timestamp}.pcap'
        def ctx = ApplicationContext.run(
                'micronaut.http.client.pcap-logging-path-pattern': pcapLoggingPathPattern,
                'micronaut.http.services.foo.url': 'http://localhost'
        )

        when:
        def config = ctx.getBean(HttpClientConfiguration, Qualifiers.byName('foo'))

        then:
        config.pcapLoggingPathPattern == pcapLoggingPathPattern

        cleanup:
        ctx.close()
    }

    void "copy constructor copies top-level HTTP client settings"() {
        given:
        def cfg = new TestHttpClientConfiguration()
        cfg.requestTimeout = Duration.ofSeconds(2)
        cfg.decompressionEnabled = false
        cfg.plaintextMode = HttpVersionSelection.PlaintextMode.H2C
        cfg.alpnModes = [HttpVersionSelection.ALPN_HTTP_1]
        cfg.allowBlockEventLoop = true
        cfg.dnsResolutionMode = HttpClientConfiguration.DnsResolutionMode.NOOP
        cfg.addressResolverGroupName = 'custom-resolver'
        cfg.pcapLoggingPathPattern = '/tmp/client.pcap'
        cfg.httpVersion = HttpVersion.HTTP_2_0

        when:
        def copy = new TestHttpClientConfiguration(cfg)

        then:
        copy.requestTimeout == Duration.ofSeconds(2)
        !copy.decompressionEnabled
        copy.plaintextMode == HttpVersionSelection.PlaintextMode.H2C
        copy.alpnModes == [HttpVersionSelection.ALPN_HTTP_1]
        !copy.alpnModes.is(cfg.alpnModes)
        copy.allowBlockEventLoop
        copy.dnsResolutionMode == HttpClientConfiguration.DnsResolutionMode.NOOP
        copy.addressResolverGroupName == 'custom-resolver'
        copy.pcapLoggingPathPattern == '/tmp/client.pcap'
        copy.httpVersion == HttpVersion.HTTP_2_0

        when:
        cfg.alpnModes << HttpVersionSelection.ALPN_HTTP_2

        then:
        copy.alpnModes == [HttpVersionSelection.ALPN_HTTP_1]
    }

    void "copy constructor keeps non-null defaults when the source has none"() {
        given: "a source whose fields are all null, as a mock or partially built config is"
        def source = Mock(HttpClientConfiguration)

        when:
        def copy = new TestHttpClientConfiguration(source)

        then: "the defaults survive rather than being overwritten with null"
        copy.plaintextMode == HttpVersionSelection.PlaintextMode.HTTP_1
        copy.alpnModes == [HttpVersionSelection.ALPN_HTTP_2, HttpVersionSelection.ALPN_HTTP_1]
        copy.dnsResolutionMode == HttpClientConfiguration.DEFAULT_DNS_RESOLUTION_MODE
    }

    static final class TestHttpClientConfiguration extends HttpClientConfiguration {
        private final ConnectionPoolConfiguration connectionPoolConfiguration = new ConnectionPoolConfiguration()

        TestHttpClientConfiguration() {
        }

        TestHttpClientConfiguration(HttpClientConfiguration copy) {
            super(copy)
        }

        @Override
        ConnectionPoolConfiguration getConnectionPoolConfiguration() {
            connectionPoolConfiguration
        }
    }
}
