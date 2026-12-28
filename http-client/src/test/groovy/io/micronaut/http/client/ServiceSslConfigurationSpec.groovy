/*
 * Copyright 2017-2026 original authors
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 * http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
package io.micronaut.http.client

import io.micronaut.context.ApplicationContext
import io.micronaut.context.annotation.Requires
import io.micronaut.context.event.BeanCreatedEvent
import io.micronaut.context.event.BeanCreatedEventListener
import io.micronaut.http.HttpRequest
import io.micronaut.http.HttpVersion
import io.micronaut.http.annotation.Controller
import io.micronaut.http.annotation.Get
import io.micronaut.http.client.netty.DefaultHttpClient
import io.micronaut.http.ssl.ClientSslConfiguration
import io.micronaut.http.ssl.PqcPolicy
import io.micronaut.http.ssl.SslConfiguration
import io.micronaut.inject.qualifiers.Qualifiers
import io.micronaut.runtime.server.EmbeddedServer
import io.netty.handler.ssl.util.SelfSignedCertificate
import jakarta.inject.Singleton
import spock.lang.Issue
import spock.lang.Specification

import java.nio.file.Files
import java.nio.file.Path
import java.security.KeyStore
import java.security.cert.Certificate
import javax.net.ssl.HostnameVerifier
import javax.net.ssl.SSLContext

@Issue("https://github.com/micronaut-projects/micronaut-core/issues/12757")
class ServiceSslConfigurationSpec extends Specification {

    void "a per-service ssl block is enabled by default but can still be disabled explicitly"() {
        given:
        ApplicationContext ctx = ApplicationContext.run([
                'micronaut.http.services.myservice.url'                                : 'https://example.com',
                'micronaut.http.services.myservice.ssl.insecure-trust-all-certificates': true,
                'micronaut.http.services.disabled.url'                                 : 'https://example.com',
                'micronaut.http.services.disabled.ssl.enabled'                         : false,
        ])

        expect: 'declaring a per-service ssl block enables SSL by default (otherwise HTTPS silently breaks)'
        ctx.getBean(ServiceHttpClientConfiguration, Qualifiers.byName('myservice')).sslConfiguration.enabled

        and: 'an explicit ssl.enabled=false still wins'
        !ctx.getBean(ServiceHttpClientConfiguration, Qualifiers.byName('disabled')).sslConfiguration.enabled

        cleanup:
        ctx.close()
    }

    void "a per-service ssl block inherits unset trust and key material from micronaut.http.client.ssl"() {
        given:
        ApplicationContext ctx = ApplicationContext.run([
                'micronaut.http.client.ssl.trust-store.path'                 : 'classpath:global-trust',
                'micronaut.http.client.ssl.trust-store.password'             : 'trust-pw',
                'micronaut.http.client.ssl.key-store.path'                   : 'classpath:global-key',
                'micronaut.http.client.ssl.key.alias'                        : 'global-alias',
                'micronaut.http.client.ssl.protocols'                        : ['TLSv1.3'],
                'micronaut.http.client.ssl.ciphers'                          : ['TLS_AES_128_GCM_SHA256'],
                'micronaut.http.services.inherit.url'                        : 'https://example.com',
                'micronaut.http.services.inherit.ssl.handshake-timeout'      : '5s',
                'micronaut.http.services.own.url'                            : 'https://example.com',
                'micronaut.http.services.own.ssl.trust-store.path'           : 'classpath:own-trust',
                'micronaut.http.services.own.ssl.key-store.path'             : 'classpath:own-key',
                'micronaut.http.services.own.ssl.protocols'                  : ['TLSv1.2'],
                'micronaut.http.services.trustall.url'                       : 'https://example.com',
                'micronaut.http.services.trustall.ssl.insecure-trust-all-certificates': true,
        ])

        when:
        SslConfiguration inherit = ctx.getBean(ServiceHttpClientConfiguration, Qualifiers.byName('inherit')).sslConfiguration
        SslConfiguration own = ctx.getBean(ServiceHttpClientConfiguration, Qualifiers.byName('own')).sslConfiguration
        SslConfiguration trustAll = ctx.getBean(ServiceHttpClientConfiguration, Qualifiers.byName('trustall')).sslConfiguration

        then: 'unset values come from the global client ssl configuration'
        inherit.handshakeTimeout.seconds == 5
        inherit.trustStore.path.get() == 'classpath:global-trust'
        inherit.trustStore.password.get() == 'trust-pw'
        inherit.keyStore.path.get() == 'classpath:global-key'
        inherit.key.alias.get() == 'global-alias'
        inherit.protocols.get() == ['TLSv1.3'] as String[]
        inherit.ciphers.get() == ['TLS_AES_128_GCM_SHA256'] as String[]

        and: 'values set on the service win'
        own.trustStore.path.get() == 'classpath:own-trust'
        !own.trustStore.password.isPresent()
        own.keyStore.path.get() == 'classpath:own-key'
        own.protocols.get() == ['TLSv1.2'] as String[]

        and: 'the global ciphers may not fit the protocols of the service'
        !own.ciphers.isPresent()

        and: 'an explicit per-service trust-all is not overridden by the global trust store'
        !trustAll.trustStore.path.isPresent()

        cleanup:
        ctx.close()
    }

    void "a service with an unrelated ssl property still verifies against the global client trust store"() {
        given:
        SelfSignedCertificate cert = new SelfSignedCertificate("localhost")
        Path keyStorePath = Files.createTempFile("service-ssl-key-store", ".p12")
        Path trustStorePath = Files.createTempFile("service-ssl-trust-store", ".jks")
        KeyStore ks = KeyStore.getInstance("PKCS12")
        ks.load(null, null)
        ks.setKeyEntry("key", cert.key(), "secret".toCharArray(), new Certificate[]{cert.cert()})
        Files.newOutputStream(keyStorePath).withCloseable { ks.store(it, "secret".toCharArray()) }
        KeyStore ts = KeyStore.getInstance("JKS")
        ts.load(null, null)
        ts.setCertificateEntry("cert", cert.cert())
        Files.newOutputStream(trustStorePath).withCloseable { ts.store(it, "secret".toCharArray()) }

        EmbeddedServer server = ApplicationContext.run(EmbeddedServer, [
                'spec.name'                          : 'ServiceSslConfigurationSpec',
                'micronaut.server.ssl.enabled'       : true,
                'micronaut.server.ssl.port'          : -1,
                'micronaut.server.ssl.key-store.path'    : 'file://' + keyStorePath,
                'micronaut.server.ssl.key-store.type'    : 'PKCS12',
                'micronaut.server.ssl.key-store.password': 'secret',
        ])
        ApplicationContext ctx = ApplicationContext.run([
                // the only CA that should be trusted for outgoing TLS
                'micronaut.http.client.ssl.trust-store.path'           : 'file://' + trustStorePath,
                'micronaut.http.client.ssl.trust-store.type'           : 'JKS',
                'micronaut.http.client.ssl.trust-store.password'       : 'secret',
                'micronaut.http.services.svc.url'                      : server.URI.toString(),
                // an unrelated per-service ssl property
                'micronaut.http.services.svc.ssl.handshake-timeout'    : '5s',
        ])
        def client = DefaultHttpClient.builder()
                .uri(server.URI)
                .configuration(ctx.getBean(HttpClientConfiguration, Qualifiers.byName("svc")))
                .build()

        expect: 'the global trust store is used (the JVM default trust store would reject this certificate)'
        client.toBlocking().retrieve(HttpRequest.GET("/service-ssl"), String) == "ok"

        cleanup:
        client?.close()
        ctx?.close()
        server?.close()
        cert?.delete()
        Files.deleteIfExists(keyStorePath)
        Files.deleteIfExists(trustStorePath)
    }

    void "partial per-service trust and key settings are merged field by field"() {
        given:
        ApplicationContext ctx = ApplicationContext.run([
                'micronaut.http.client.ssl.trust-store.path'                 : 'classpath:global-trust',
                'micronaut.http.client.ssl.trust-store.password'             : 'global-trust-pw',
                'micronaut.http.client.ssl.trust-store.type'                 : 'JKS',
                'micronaut.http.client.ssl.key-store.path'                   : 'classpath:global-key',
                'micronaut.http.client.ssl.key-store.password'               : 'global-key-pw',
                'micronaut.http.client.ssl.key.password'                     : 'global-keypw',
                'micronaut.http.client.ssl.insecure-trust-all-certificates'  : true,
                'micronaut.http.services.partial.url'                        : 'https://example.com',
                'micronaut.http.services.partial.ssl.trust-store.password'   : 'svc-trust-pw',
                'micronaut.http.services.partial.ssl.key.alias'              : 'svc-alias',
                'micronaut.http.services.ownpath.url'                        : 'https://example.com',
                'micronaut.http.services.ownpath.ssl.trust-store.path'       : 'classpath:own-trust',
                'micronaut.http.services.ownpath.ssl.key-store.path'         : 'classpath:own-key',
        ])

        when:
        def global = ctx.getBean(DefaultHttpClientConfiguration).sslConfiguration
        def partial = ctx.getBean(ServiceHttpClientConfiguration, Qualifiers.byName('partial')).sslConfiguration
        def ownPath = ctx.getBean(ServiceHttpClientConfiguration, Qualifiers.byName('ownpath')).sslConfiguration

        then: 'an inherited path keeps the fields the service set and fills the rest from the global configuration'
        partial.trustStore.path.get() == 'classpath:global-trust'
        partial.trustStore.password.get() == 'svc-trust-pw'
        partial.trustStore.type.get() == 'JKS'
        partial.keyStore.path.get() == 'classpath:global-key'
        partial.keyStore.password.get() == 'global-key-pw'
        partial.key.alias.get() == 'svc-alias'
        partial.key.password.get() == 'global-keypw'

        and: 'the global insecure-trust-all-certificates is not inherited'
        !partial.insecureTrustAllCertificates

        and: 'global sub-objects are not shared with the service'
        !partial.trustStore.is(global.trustStore)
        !partial.keyStore.is(global.keyStore)
        !partial.key.is(global.key)

        and: 'a service path takes no other trust or key store field from the global configuration'
        ownPath.trustStore.path.get() == 'classpath:own-trust'
        !ownPath.trustStore.password.isPresent()
        !ownPath.trustStore.type.isPresent()
        ownPath.keyStore.path.get() == 'classpath:own-key'
        !ownPath.keyStore.password.isPresent()
        !ownPath.key.password.isPresent()

        cleanup:
        ctx.close()
    }

    void "global certificate provider names do not override path-based per-service material"() {
        given:
        ApplicationContext ctx = ApplicationContext.run([
                'micronaut.http.client.ssl.key-name'                   : 'global-key-provider',
                'micronaut.http.client.ssl.trust-name'                 : 'global-trust-provider',
                'micronaut.http.services.owntrust.url'                 : 'https://example.com',
                'micronaut.http.services.owntrust.ssl.trust-store.path': 'classpath:own-trust',
                'micronaut.http.services.ownkey.url'                   : 'https://example.com',
                'micronaut.http.services.ownkey.ssl.key-store.path'    : 'classpath:own-key',
                'micronaut.http.services.ownkeyname.url'               : 'https://example.com',
                'micronaut.http.services.ownkeyname.ssl.key-name'      : 'own-key-provider',
                'micronaut.http.services.both.url'                     : 'https://example.com',
                'micronaut.http.services.both.ssl.key-store.path'      : 'classpath:own-key',
                'micronaut.http.services.both.ssl.key-name'            : 'own-key-provider',
                'micronaut.http.services.none.url'                     : 'https://example.com',
                'micronaut.http.services.none.ssl.handshake-timeout'   : '5s',
        ])

        when:
        def ownTrust = ctx.getBean(ServiceHttpClientConfiguration, Qualifiers.byName('owntrust')).sslConfiguration
        def ownKey = ctx.getBean(ServiceHttpClientConfiguration, Qualifiers.byName('ownkey')).sslConfiguration
        def ownKeyName = ctx.getBean(ServiceHttpClientConfiguration, Qualifiers.byName('ownkeyname')).sslConfiguration
        def none = ctx.getBean(ServiceHttpClientConfiguration, Qualifiers.byName('none')).sslConfiguration
        def both = ctx.getBean(ServiceHttpClientConfiguration, Qualifiers.byName('both')).sslConfiguration

        then: 'a global key-name is not mixed with a path-based service trust store'
        ownTrust.keyName == null
        ownTrust.trustName == null
        ownTrust.trustStore.path.get() == 'classpath:own-trust'

        and: 'a global trust-name is not mixed with a path-based service key store'
        ownKey.trustName == null
        ownKey.keyName == null
        ownKey.keyStore.path.get() == 'classpath:own-key'

        and: 'provider names are inherited when the service has no path-based material of its own'
        ownKeyName.keyName == 'own-key-provider'
        ownKeyName.trustName == 'global-trust-provider'
        none.keyName == 'global-key-provider'
        none.trustName == 'global-trust-provider'

        and: 'the service already uses a certificate provider'
        both.keyName == 'own-key-provider'
        both.trustName == 'global-trust-provider'

        cleanup:
        ctx.close()
    }

    void "a service with its own trust store connects next to a global key-name"() {
        given:
        SelfSignedCertificate cert = new SelfSignedCertificate("localhost")
        Path keyStorePath = Files.createTempFile("service-ssl-key-store", ".p12")
        Path trustStorePath = Files.createTempFile("service-ssl-trust-store", ".jks")
        KeyStore ks = KeyStore.getInstance("PKCS12")
        ks.load(null, null)
        ks.setKeyEntry("key", cert.key(), "secret".toCharArray(), new Certificate[]{cert.cert()})
        Files.newOutputStream(keyStorePath).withCloseable { ks.store(it, "secret".toCharArray()) }
        KeyStore ts = KeyStore.getInstance("JKS")
        ts.load(null, null)
        ts.setCertificateEntry("cert", cert.cert())
        Files.newOutputStream(trustStorePath).withCloseable { ts.store(it, "secret".toCharArray()) }

        EmbeddedServer server = ApplicationContext.run(EmbeddedServer, [
                'spec.name'                              : 'ServiceSslConfigurationSpec',
                'micronaut.server.ssl.enabled'           : true,
                'micronaut.server.ssl.port'              : -1,
                'micronaut.server.ssl.key-store.path'    : 'file://' + keyStorePath,
                'micronaut.server.ssl.key-store.type'    : 'PKCS12',
                'micronaut.server.ssl.key-store.password': 'secret',
        ])
        ApplicationContext ctx = ApplicationContext.run([
                'micronaut.certificate.file.client-cert.path'         : keyStorePath.toString(),
                'micronaut.certificate.file.client-cert.password'     : 'secret',
                'micronaut.http.client.ssl.key-name'                  : 'client-cert',
                'micronaut.http.client.ssl.key.password'              : 'secret',
                'micronaut.http.services.svc.url'                     : server.URI.toString(),
                'micronaut.http.services.svc.ssl.trust-store.path'    : 'file://' + trustStorePath,
                'micronaut.http.services.svc.ssl.trust-store.type'    : 'JKS',
                'micronaut.http.services.svc.ssl.trust-store.password': 'secret',
        ])
        HttpClient client = ctx.getBean(HttpClientRegistry).getClient(HttpVersionSelection.forLegacyVersion(HttpVersion.HTTP_1_1), 'svc', null)

        expect:
        client.toBlocking().retrieve(HttpRequest.GET("/service-ssl"), String) == "ok"

        cleanup:
        client?.close()
        ctx?.close()
        server?.close()
        cert?.delete()
        Files.deleteIfExists(keyStorePath)
        Files.deleteIfExists(trustStorePath)
    }

    void "a service with ssl.inherit=false takes nothing from micronaut.http.client.ssl"() {
        given:
        ApplicationContext ctx = ApplicationContext.run([
                'micronaut.http.client.ssl.trust-store.path': 'classpath:global-trust',
                'micronaut.http.client.ssl.key-store.path'  : 'classpath:global-key',
                'micronaut.http.client.ssl.protocols'       : ['TLSv1.3'],
                'micronaut.http.services.svc.url'           : 'https://example.com',
                'micronaut.http.services.svc.ssl.inherit'   : false,
        ])

        when:
        SslConfiguration ssl = ctx.getBean(ServiceHttpClientConfiguration, Qualifiers.byName('svc')).sslConfiguration

        then:
        ssl.enabled
        !ssl.trustStore.path.isPresent()
        !ssl.keyStore.path.isPresent()
        !ssl.protocols.isPresent()

        cleanup:
        ctx.close()
    }

    void "path-based stores are not mixed with the certificate provider of a service"() {
        given:
        ApplicationContext ctx = ApplicationContext.run([
                'micronaut.http.client.ssl.trust-store.path'     : 'classpath:global-trust',
                'micronaut.http.client.ssl.key-store.path'       : 'classpath:global-key',
                'micronaut.http.services.keyname.url'            : 'https://example.com',
                'micronaut.http.services.keyname.ssl.key-name'   : 'own-key-provider',
                'micronaut.http.services.trustname.url'          : 'https://example.com',
                'micronaut.http.services.trustname.ssl.trust-name': 'own-trust-provider',
        ])

        when:
        def keyName = ctx.getBean(ServiceHttpClientConfiguration, Qualifiers.byName('keyname')).sslConfiguration
        def trustName = ctx.getBean(ServiceHttpClientConfiguration, Qualifiers.byName('trustname')).sslConfiguration

        then:
        keyName.keyName == 'own-key-provider'
        !keyName.trustStore.path.isPresent()
        trustName.trustName == 'own-trust-provider'
        !trustName.keyStore.path.isPresent()

        cleanup:
        ctx.close()
    }

    void "a trust-name of the service takes precedence over its trust store path"() {
        given:
        ApplicationContext ctx = ApplicationContext.run([
                'micronaut.http.client.ssl.key-name'            : 'global-key-provider',
                'micronaut.http.services.svc.url'               : 'https://example.com',
                'micronaut.http.services.svc.ssl.trust-name'    : 'own-trust-provider',
                'micronaut.http.services.svc.ssl.trust-store.path': 'classpath:own-trust',
        ])

        when:
        SslConfiguration ssl = ctx.getBean(ServiceHttpClientConfiguration, Qualifiers.byName('svc')).sslConfiguration

        then:
        ssl.trustName == 'own-trust-provider'
        ssl.keyName == 'global-key-provider'

        cleanup:
        ctx.close()
    }

    void "inherited arrays are not shared with the default client"() {
        given:
        ApplicationContext ctx = ApplicationContext.run([
                'micronaut.http.client.ssl.protocols'             : ['TLSv1.3'],
                'micronaut.http.client.ssl.ciphers'               : ['TLS_AES_128_GCM_SHA256'],
                'micronaut.http.client.ssl.key-exchange-groups'   : ['x25519'],
                'micronaut.http.services.svc.url'                 : 'https://example.com',
                'micronaut.http.services.svc.ssl.handshake-timeout': '5s',
        ])

        when:
        def global = ctx.getBean(DefaultHttpClientConfiguration).sslConfiguration
        def ssl = ctx.getBean(ServiceHttpClientConfiguration, Qualifiers.byName('svc')).sslConfiguration

        then:
        [ssl.protocols, ssl.ciphers, ssl.keyExchangeGroups]*.get() == [global.protocols, global.ciphers, global.keyExchangeGroups]*.get()
        !ssl.protocols.get().is(global.protocols.get())
        !ssl.ciphers.get().is(global.ciphers.get())
        !ssl.keyExchangeGroups.get().is(global.keyExchangeGroups.get())

        cleanup:
        ctx.close()
    }

    void "programmatic settings of a service are kept"() {
        given:
        ApplicationContext ctx = ApplicationContext.run([
                'spec.name'                                       : specName,
                'micronaut.http.services.svc.url'                 : 'https://example.com',
                'micronaut.http.services.svc.ssl.handshake-timeout': '5s',
        ])

        when:
        def ssl = ctx.getBean(ServiceHttpClientConfiguration, Qualifiers.byName('svc')).sslConfiguration

        then:
        ssl.sslContext.is(ProgrammaticServiceSsl.SSL_CONTEXT)
        ssl.hostnameVerifier.is(ProgrammaticServiceSsl.VERIFIER)

        cleanup:
        ctx.close()

        where:
        specName << ['ServiceSslConfigurationSpec.programmatic.service', 'ServiceSslConfigurationSpec.programmatic.both']
    }

    void "handshake settings are only inherited together"() {
        given:
        ApplicationContext ctx = ApplicationContext.run([
                'micronaut.http.client.ssl.ciphers'               : ['TLS_AES_128_GCM_SHA256'],
                'micronaut.http.client.ssl.key-exchange-groups'   : ['X25519MLKEM768'],
                'micronaut.http.client.ssl.pqc-policy'            : 'strict',
                'micronaut.http.services.svc.url'                 : 'https://example.com',
                ('micronaut.http.services.svc.ssl.' + property)   : value,
        ])

        when:
        SslConfiguration ssl = ctx.getBean(ServiceHttpClientConfiguration, Qualifiers.byName('svc')).sslConfiguration

        then:
        ssl.pqcPolicy == (inherited ? PqcPolicy.STRICT : PqcPolicy.NONE)
        ssl.ciphers.isPresent() == (inherited || property == 'ciphers')
        ssl.keyExchangeGroups.isPresent() == (inherited || property == 'key-exchange-groups')

        cleanup:
        ctx.close()

        where:
        property              | value                         || inherited
        'handshake-timeout'   | '5s'                          || true
        'protocols'           | ['TLSv1.2']                   || false
        'ciphers'             | ['TLS_AES_256_GCM_SHA384']    || false
        'key-exchange-groups' | ['x25519']                    || false
        'pqc-policy'          | 'none'                        || false
    }

    void "programmatic settings of the default client are inherited"() {
        given:
        ApplicationContext ctx = ApplicationContext.run([
                'spec.name'                                            : 'ServiceSslConfigurationSpec.programmatic',
                'micronaut.http.services.inherit.url'                  : 'https://example.com',
                'micronaut.http.services.inherit.ssl.handshake-timeout': '5s',
                'micronaut.http.services.own.url'                      : 'https://example.com',
                'micronaut.http.services.own.ssl.trust-store.path'     : 'classpath:own-trust',
        ])

        when:
        def inherit = ctx.getBean(ServiceHttpClientConfiguration, Qualifiers.byName('inherit')).sslConfiguration
        def own = ctx.getBean(ServiceHttpClientConfiguration, Qualifiers.byName('own')).sslConfiguration

        then:
        inherit.sslContext.is(ProgrammaticSsl.SSL_CONTEXT)
        inherit.hostnameVerifier.is(ProgrammaticSsl.VERIFIER)

        and: 'a ready context would replace the trust store of the service'
        own.sslContext == null
        own.hostnameVerifier.is(ProgrammaticSsl.VERIFIER)

        cleanup:
        ctx.close()
    }

    @Singleton
    @Requires(property = 'spec.name', pattern = /ServiceSslConfigurationSpec\.programmatic(\.both)?/)
    static class ProgrammaticSsl implements BeanCreatedEventListener<ClientSslConfiguration> {
        static final SSLContext SSL_CONTEXT = SSLContext.getDefault()
        static final HostnameVerifier VERIFIER = (host, session) -> true

        @Override
        ClientSslConfiguration onCreated(BeanCreatedEvent<ClientSslConfiguration> event) {
            event.bean.sslContext = SSL_CONTEXT
            event.bean.hostnameVerifier = VERIFIER
            return event.bean
        }
    }

    @Singleton
    @Requires(property = 'spec.name', pattern = /ServiceSslConfigurationSpec\.programmatic\.(service|both)/)
    static class ProgrammaticServiceSsl implements BeanCreatedEventListener<ServiceHttpClientConfiguration.ServiceSslClientConfiguration> {
        static final SSLContext SSL_CONTEXT = SSLContext.getInstance("TLS")
        static final HostnameVerifier VERIFIER = (host, session) -> false

        @Override
        ServiceHttpClientConfiguration.ServiceSslClientConfiguration onCreated(BeanCreatedEvent<ServiceHttpClientConfiguration.ServiceSslClientConfiguration> event) {
            event.bean.sslContext = SSL_CONTEXT
            event.bean.hostnameVerifier = VERIFIER
            return event.bean
        }
    }

    @Requires(property = 'spec.name', value = 'ServiceSslConfigurationSpec')
    @Controller("/service-ssl")
    static class ServiceSslController {
        @Get
        String index() {
            "ok"
        }
    }
}
