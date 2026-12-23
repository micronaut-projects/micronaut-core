package io.micronaut.http.client.jdk

import io.micronaut.context.ApplicationContext
import io.micronaut.context.annotation.Requires
import io.micronaut.http.HttpRequest
import io.micronaut.http.annotation.Controller
import io.micronaut.http.annotation.Get
import io.micronaut.http.client.HttpClient
import io.micronaut.http.ssl.SslConfigurationException
import io.micronaut.runtime.server.EmbeddedServer
import org.bouncycastle.asn1.x500.X500Name
import org.bouncycastle.cert.jcajce.JcaX509CertificateConverter
import org.bouncycastle.cert.jcajce.JcaX509v3CertificateBuilder
import org.bouncycastle.operator.jcajce.JcaContentSignerBuilder
import spock.lang.AutoCleanup
import spock.lang.Shared
import spock.lang.Specification
import spock.lang.TempDir

import javax.crypto.spec.SecretKeySpec
import java.nio.file.Files
import java.nio.file.Path
import java.security.KeyPair
import java.security.KeyPairGenerator
import java.security.KeyStore
import java.security.cert.X509Certificate
import java.time.Duration
import java.time.Instant

class SslKeyAliasSpec extends Specification {

    private static final String PASSWORD = 'secret'

    @Shared
    @TempDir
    Path dir

    @Shared
    @AutoCleanup
    EmbeddedServer server

    void setupSpec() {
        KeyStore keys = KeyStore.getInstance('PKCS12')
        keys.load(null, null)
        KeyStore trusted = KeyStore.getInstance('PKCS12')
        trusted.load(null, null)
        for (String name : ['tenant-a', 'tenant-b']) {
            KeyPairGenerator generator = KeyPairGenerator.getInstance('RSA')
            generator.initialize(2048)
            KeyPair keyPair = generator.generateKeyPair()
            X509Certificate certificate = certificate(name, keyPair)
            keys.setKeyEntry(name, keyPair.private, PASSWORD.toCharArray(), certificate)
            trusted.setCertificateEntry(name, certificate)
        }
        keys.setCertificateEntry('no-key', trusted.getCertificate('tenant-a'))
        keys.setEntry('secret-key', new KeyStore.SecretKeyEntry(new SecretKeySpec(new byte[16], 'AES')), new KeyStore.PasswordProtection(PASSWORD.toCharArray()))
        store(keys, 'keys.p12')
        store(trusted, 'trusted.p12')

        server = ApplicationContext.run(EmbeddedServer, [
                'spec.name'                                : 'SslKeyAliasSpec',
                'micronaut.server.ssl.enabled'             : true,
                'micronaut.server.ssl.port'                : -1,
                'micronaut.server.ssl.build-self-signed'   : true,
                'micronaut.server.ssl.client-authentication': 'need',
                'micronaut.server.ssl.trust-store.path'    : "file:$dir/trusted.p12".toString(),
                'micronaut.server.ssl.trust-store.password': PASSWORD,
                'micronaut.server.ssl.trust-store.type'    : 'PKCS12',
        ])
    }

    void "the client authenticates with the key of the configured alias #alias"() {
        given:
        def ctx = clientContext(alias)
        def client = ctx.createBean(HttpClient, server.URL)

        expect:
        client.toBlocking().retrieve('/client-name') == "CN=$alias"

        cleanup:
        client?.close()
        ctx.close()

        where:
        alias << ['tenant-a', 'tenant-b']
    }

    void "without an alias, any key of the key store is used"() {
        given:
        def ctx = clientContext(null)
        def client = ctx.createBean(HttpClient, server.URL)

        expect:
        client.toBlocking().retrieve('/client-name') in ['CN=tenant-a', 'CN=tenant-b']

        cleanup:
        client?.close()
        ctx.close()
    }

    void "the alias #alias without a private key is refused"() {
        given:
        def ctx = clientContext(alias)

        when:
        ctx.createBean(HttpClient, server.URL)

        then:
        def e = thrown(Exception)
        def causes = []
        for (Throwable t = e; t != null; t = t.cause) {
            causes.add(t)
        }
        causes.any { it instanceof SslConfigurationException && it.message.contains(message) }

        cleanup:
        ctx.close()

        where:
        alias        | message
        'tenant-c'   | 'Alias tenant-c not found in key store'
        'no-key'     | 'There is no private key associated with the alias no-key'
        'secret-key' | 'There is no private key associated with the alias secret-key'
    }

    private ApplicationContext clientContext(String alias) {
        Map<String, Object> properties = [
                'micronaut.http.client.ssl.insecure-trust-all-certificates': true,
                'micronaut.http.client.ssl.key-store.path'                 : "file:$dir/keys.p12".toString(),
                'micronaut.http.client.ssl.key-store.password'             : PASSWORD,
                'micronaut.http.client.ssl.key-store.type'                 : 'PKCS12',
        ]
        if (alias != null) {
            properties['micronaut.http.client.ssl.key.alias'] = alias
        }
        ApplicationContext.run(properties)
    }

    private void store(KeyStore keyStore, String fileName) {
        Files.newOutputStream(dir.resolve(fileName)).withCloseable { keyStore.store(it, PASSWORD.toCharArray()) }
    }

    private static X509Certificate certificate(String name, KeyPair keyPair) {
        def subject = new X500Name("CN=$name")
        def builder = new JcaX509v3CertificateBuilder(
                subject,
                BigInteger.valueOf(System.nanoTime()),
                Date.from(Instant.now() - Duration.ofDays(1)),
                Date.from(Instant.now() + Duration.ofDays(1)),
                subject,
                keyPair.public
        )
        new JcaX509CertificateConverter().getCertificate(builder.build(new JcaContentSignerBuilder('SHA256withRSA').build(keyPair.private)))
    }

    @Requires(property = 'spec.name', value = 'SslKeyAliasSpec')
    @Controller('/')
    static class ClientNameController {
        @Get('/client-name')
        String clientName(HttpRequest<?> request) {
            ((X509Certificate) request.certificate.orElseThrow()).subjectX500Principal.name
        }
    }
}
