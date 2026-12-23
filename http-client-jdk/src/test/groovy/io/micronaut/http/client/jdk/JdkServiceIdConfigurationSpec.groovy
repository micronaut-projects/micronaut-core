package io.micronaut.http.client.jdk

import io.micronaut.context.ApplicationContext
import io.micronaut.context.annotation.Requires
import io.micronaut.http.annotation.Controller
import io.micronaut.http.annotation.Get
import io.micronaut.http.client.DefaultHttpClientConfiguration
import io.micronaut.http.client.HttpClient
import io.micronaut.http.client.HttpClientConfiguration
import io.micronaut.http.client.HttpClientRegistry
import io.micronaut.http.client.HttpVersionSelection
import io.micronaut.http.client.annotation.Client
import io.micronaut.http.client.exceptions.HttpClientException
import io.micronaut.runtime.server.EmbeddedServer
import jakarta.inject.Inject
import jakarta.inject.Named
import jakarta.inject.Singleton
import spock.lang.AutoCleanup
import spock.lang.Shared
import spock.lang.Specification

import java.time.Duration

class JdkServiceIdConfigurationSpec extends Specification {

    @Shared
    @AutoCleanup
    EmbeddedServer server = ApplicationContext.run(EmbeddedServer, [
            'spec.name'                         : 'JdkServiceIdConfigurationSpec.server',
            'micronaut.server.ssl.enabled'      : true,
            'micronaut.server.ssl.build-self-signed': true,
            'micronaut.server.ssl.port'         : -1,
    ])

    void "the ssl configuration of service #service applies to the client id #clientId"() {
        given:
        ApplicationContext ctx = ApplicationContext.run([
                ('micronaut.http.services.' + service + '.url')                                : server.URI.toString(),
                ('micronaut.http.services.' + service + '.ssl.insecure-trust-all-certificates'): true,
        ])

        expect:
        client(ctx, clientId).toBlocking().retrieve('/service-id-configuration') == 'ok'

        cleanup:
        ctx.close()

        where:
        service   | clientId
        'foo-bar' | 'foo-bar'
        'foo-bar' | 'fooBar'
        'foo-bar' | 'foo_bar'
        'fooBar'  | 'fooBar'
        'fooBar'  | 'foo-bar'
        'default' | 'default'
        'default' | 'Default'
    }

    void "the global ssl configuration does not replace the one of service #service for the client id #clientId"() {
        given:
        ApplicationContext ctx = ApplicationContext.run([
                'micronaut.http.client.ssl.insecure-trust-all-certificates': true,
                ('micronaut.http.services.' + service + '.url')            : server.URI.toString(),
                ('micronaut.http.services.' + service + '.ssl.enabled')    : true,
        ])

        when:
        client(ctx, clientId).toBlocking().retrieve('/service-id-configuration')

        then:
        thrown(HttpClientException)

        cleanup:
        ctx.close()

        where:
        service   | clientId
        'foo-bar' | 'foo-bar'
        'foo-bar' | 'fooBar'
        'foo-bar' | 'foo_bar'
        'default' | 'default'
        'default' | 'Default'
    }

    void "an injected client with a camel case id uses the configuration of the service"() {
        given:
        ApplicationContext ctx = ApplicationContext.run([
                'spec.name'                                                          : 'JdkServiceIdConfigurationSpec.injected',
                'micronaut.http.services.foo-bar.url'                                : server.URI.toString(),
                'micronaut.http.services.foo-bar.ssl.insecure-trust-all-certificates': true,
        ])

        expect:
        ctx.getBean(InjectedClient).client.toBlocking().retrieve('/service-id-configuration') == 'ok'

        cleanup:
        ctx.close()
    }

    void "a configuration bean with the exact name of the client id wins over the converted service id"() {
        given:
        ApplicationContext ctx = ApplicationContext.run([
                'spec.name'                                 : 'JdkServiceIdConfigurationSpec.named',
                'micronaut.http.services.foo-bar.url'         : server.URI.toString(),
                'micronaut.http.services.foo-bar.read-timeout': '7s',
        ])

        expect:
        client(ctx, 'fooBar').configuration.readTimeout.get() == Duration.ofSeconds(3)
        client(ctx, 'foo-bar').configuration.readTimeout.get() == Duration.ofSeconds(7)

        cleanup:
        ctx.close()
    }

    void "a service whose id differs only in the hyphen does not provide the configuration of the client id #clientId"() {
        given:
        ApplicationContext ctx = ApplicationContext.run([
                'micronaut.http.services.foobar.url'          : 'http://localhost:1',
                'micronaut.http.services.foobar.read-timeout' : '5s',
                'micronaut.http.services.foo-bar.url'         : 'http://localhost:2',
                'micronaut.http.services.foo-bar.read-timeout': '7s',
        ])

        expect:
        client(ctx, clientId).configuration.readTimeout.get() == Duration.ofSeconds(readTimeout)

        cleanup:
        ctx.close()

        where:
        clientId  | readTimeout
        'fooBar'  | 7
        'foo_bar' | 7
        'foo-bar' | 7
        'foobar'  | 5
    }

    void "a client id does not get the configuration of a similar service if its own service has none"() {
        given:
        ApplicationContext ctx = ApplicationContext.run([
                'micronaut.http.client.read-timeout'         : '4s',
                'micronaut.http.services.foobar.url'         : 'http://localhost:1',
                'micronaut.http.services.foobar.read-timeout': '5s',
        ])

        expect:
        client(ctx, 'fooBar').configuration.readTimeout.get() == Duration.ofSeconds(4)

        cleanup:
        ctx.close()
    }

    void "an id without a service configuration uses the default configuration"() {
        given:
        ApplicationContext ctx = ApplicationContext.run(['micronaut.http.client.read-timeout': '4s'])

        expect:
        client(ctx, clientId).configuration.readTimeout.get() == Duration.ofSeconds(4)

        cleanup:
        ctx.close()

        where:
        clientId << ['http://localhost:1/fooBar', 'default', 'otherService']
    }

    private static HttpClient client(ApplicationContext ctx, String clientId) {
        return ctx.getBean(HttpClientRegistry).getClient(HttpVersionSelection.forLegacyVersion(io.micronaut.http.HttpVersion.HTTP_1_1), clientId, null)
    }

    @Singleton
    @Requires(property = 'spec.name', value = 'JdkServiceIdConfigurationSpec.injected')
    static class InjectedClient {
        @Inject
        @Client('fooBar')
        HttpClient client
    }

    @Singleton
    @Named('fooBar')
    @Requires(property = 'spec.name', value = 'JdkServiceIdConfigurationSpec.named')
    static class NamedConfiguration extends HttpClientConfiguration {
        NamedConfiguration() {
            readTimeout = Duration.ofSeconds(3)
        }

        @Override
        HttpClientConfiguration.ConnectionPoolConfiguration getConnectionPoolConfiguration() {
            return new DefaultHttpClientConfiguration.DefaultConnectionPoolConfiguration()
        }
    }

    @Controller('/service-id-configuration')
    @Requires(property = 'spec.name', value = 'JdkServiceIdConfigurationSpec.server')
    static class TestController {
        @Get
        String get() {
            return 'ok'
        }
    }
}
