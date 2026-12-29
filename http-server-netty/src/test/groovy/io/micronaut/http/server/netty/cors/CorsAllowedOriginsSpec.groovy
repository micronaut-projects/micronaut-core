package io.micronaut.http.server.netty.cors

import ch.qos.logback.classic.Level
import ch.qos.logback.classic.Logger
import ch.qos.logback.classic.spi.ILoggingEvent
import ch.qos.logback.core.read.ListAppender
import io.micronaut.context.ApplicationContext
import io.micronaut.context.annotation.Requires
import io.micronaut.context.event.BeanCreatedEvent
import io.micronaut.context.event.BeanCreatedEventListener
import io.micronaut.http.HttpRequest
import io.micronaut.http.HttpResponse
import io.micronaut.http.MutableHttpRequest
import io.micronaut.http.annotation.Controller
import io.micronaut.http.annotation.Get
import io.micronaut.http.client.HttpClient
import io.micronaut.http.client.exceptions.HttpClientResponseException
import io.micronaut.http.server.HttpServerConfiguration
import io.micronaut.http.server.cors.CorsFilter
import io.micronaut.http.server.cors.CorsOriginConfiguration
import io.micronaut.http.server.cors.CrossOrigin
import io.micronaut.runtime.server.EmbeddedServer
import jakarta.inject.Singleton
import org.slf4j.LoggerFactory
import spock.lang.Issue
import spock.lang.Specification

/**
 * CORS allows only the origins a configuration names, and any origin only if it says so.
 */
@Issue("https://github.com/micronaut-projects/micronaut-core/issues/6825")
class CorsAllowedOriginsSpec extends Specification {

    private static final String CORS = 'micronaut.server.cors.'
    private static final String APP = 'https://app.example.com'
    private static final String OTHER = 'https://other.example'

    private EmbeddedServer server
    private HttpClient client
    private ListAppender<ILoggingEvent> appender = new ListAppender<>()
    private Logger logger = (Logger) LoggerFactory.getLogger(CorsFilter)

    void setup() {
        appender.start()
        logger.addAppender(appender)
    }

    void cleanup() {
        logger.detachAppender(appender)
        client?.close()
        server?.close()
    }

    void "no origin is allowed when #description"() {
        given:
        start(config)

        when: 'the first request has no origin'
        client.toBlocking().exchange(HttpRequest.GET('/allowed-origins').header('Host', 'api.example.com'))

        then: 'a warning names the setting without an effect'
        warnings().size() == 1
        warnings()[0].contains(warning)

        expect:
        allowedOrigin(get(APP)) == null
        allowedOrigin(preflight(APP)) == null
        preflight(APP).code() != 200
        warnings().size() == 1

        where:
        description                       | config                                                || warning
        'there are no configurations'     | [:]                                                   || 'there are no micronaut.server.cors.configurations'
        'the configurations are misnamed' | [(CORS + 'configuration.web.allowed-origins'): APP]   || 'there are no micronaut.server.cors.configurations'
        'allowed-origins is misnamed'     | [(CORS + 'configurations.web.allowed-origin'): APP]   || "The CORS configuration 'web' allows no origin"
        'allowed-origins is missing'      | [(CORS + 'configurations.web.allowed-methods'): 'GET'] || "The CORS configuration 'web' allows no origin"
    }

    void "any origin is allowed when allowed-origins is #value"() {
        given:
        start([(CORS + 'configurations.all.allowed-origins'): value])

        expect:
        allowedOrigin(get(OTHER)) == OTHER
        allowedOrigin(preflight(OTHER)) == OTHER
        preflight(OTHER).code() == 200
        warnings().empty

        where:
        value << ['*', ['*']]
    }

    void "only the origins that match are allowed with #config"() {
        given:
        start(config)

        expect:
        allowedOrigin(get(APP)) == APP
        allowedOrigin(preflight(APP)) == APP
        allowedOrigin(get(OTHER)) == null
        allowedOrigin(preflight(OTHER)) == null
        warnings().empty

        where:
        config << [
                [(CORS + 'configurations.web.allowed-origins'): APP],
                [(CORS + 'configurations.web.allowed-origins-regex'): '^https://app\\.example\\.com$'],
        ]
    }

    void "a configuration without origins does not affect the others"() {
        given:
        start([(CORS + 'configurations.first.allowed-methods') : 'GET',
               (CORS + 'configurations.second.allowed-origins'): APP])

        expect:
        allowedOrigin(get(APP)) == APP
        allowedOrigin(get(OTHER)) == null
        warnings().size() == 1
        warnings()[0].contains("'first'")
    }

    void "a bean can add the first configuration"() {
        given:
        start(['register-cors': true])

        expect:
        allowedOrigin(get(APP)) == APP
        allowedOrigin(get(OTHER)) == null
        warnings().empty
    }

    void "a route annotated with @CrossOrigin allows any origin without a configuration"() {
        given:
        start([:])

        expect:
        allowedOrigin(get(OTHER, '/allowed-origins/annotated')) == OTHER
    }

    void "nothing is logged when CORS is disabled"() {
        given:
        start([(CORS + 'enabled'): false, (CORS + 'configurations.web.allowed-methods'): 'GET'])

        expect:
        allowedOrigin(get(APP)) == null
        warnings().empty
    }

    private void start(Map<String, Object> config) {
        server = ApplicationContext.run(EmbeddedServer, ['spec.name': 'CorsAllowedOriginsSpec', (CORS + 'enabled'): true] + config)
        client = server.applicationContext.createBean(HttpClient, server.URL)
    }

    private HttpResponse<?> get(String origin, String path = '/allowed-origins') {
        exchange(HttpRequest.GET(path), origin)
    }

    private HttpResponse<?> preflight(String origin) {
        exchange(HttpRequest.OPTIONS('/allowed-origins').header('Access-Control-Request-Method', 'GET'), origin)
    }

    private HttpResponse<?> exchange(MutableHttpRequest<?> request, String origin) {
        try {
            // a host that is not local, so that the drive-by localhost protection stays out of the way
            return client.toBlocking().exchange(request.header('Host', 'api.example.com').header('Origin', origin), String)
        } catch (HttpClientResponseException e) {
            return e.response
        }
    }

    private static String allowedOrigin(HttpResponse<?> response) {
        response.headers.get('Access-Control-Allow-Origin')
    }

    private List<String> warnings() {
        appender.list.findAll { it.level == Level.WARN }*.formattedMessage
    }

    @Requires(property = 'spec.name', value = 'CorsAllowedOriginsSpec')
    @Requires(property = 'register-cors')
    @Singleton
    static class CorsRegistrar implements BeanCreatedEventListener<HttpServerConfiguration.CorsConfiguration> {
        @Override
        HttpServerConfiguration.CorsConfiguration onCreated(BeanCreatedEvent<HttpServerConfiguration.CorsConfiguration> event) {
            def web = new CorsOriginConfiguration()
            web.allowedOrigins = [APP]
            event.bean.configurations.put('web', web)
            event.bean
        }
    }

    @Requires(property = 'spec.name', value = 'CorsAllowedOriginsSpec')
    @Controller('/allowed-origins')
    static class AllowedOriginsController {
        @Get
        String index() {
            'ok'
        }

        @CrossOrigin
        @Get('/annotated')
        String annotated() {
            'ok'
        }
    }
}
