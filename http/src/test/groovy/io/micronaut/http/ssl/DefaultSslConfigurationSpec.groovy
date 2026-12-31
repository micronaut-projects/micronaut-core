/*
 * Copyright 2017-2019 original authors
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
package io.micronaut.http.ssl

import io.micronaut.context.ApplicationContext
import io.micronaut.context.env.PropertySource
import io.micronaut.runtime.context.scope.refresh.ConfigurationRefresher
import spock.lang.Specification

class DefaultSslConfigurationSpec extends Specification {

    void 'test default ssl configuration'() {
        given:
        ApplicationContext ctx = ApplicationContext.run(
            'micronaut.ssl.enabled':true,
            'micronaut.ssl.key.password':'blah',
            'micronaut.ssl.key-store.path':'blahpath',
            'micronaut.ssl.trust-store.path':'blahtrust',

        )

        SslConfiguration sslConfiguration = ctx.getBean(SslConfiguration)

        expect:
        sslConfiguration instanceof DefaultSslConfiguration
        sslConfiguration.isEnabled()
        sslConfiguration.getKey().getPassword().isPresent()
        sslConfiguration.getKey().getPassword().get() == 'blah'
        sslConfiguration.getKeyStore().getPath().get() == 'blahpath'
        sslConfiguration.getTrustStore().getPath().get() == 'blahtrust'

        cleanup:
        ctx.close()
    }

    void 'test default client ssl configuration'() {
        given:
        ApplicationContext ctx = ApplicationContext.run(
                'micronaut.ssl.enabled':true,
                'micronaut.ssl.key.password':'blah',
                'micronaut.ssl.key-store.path':'blahpath',
                'micronaut.ssl.trust-store.path':'blahtrust',
                'micronaut.http.client.ssl.trust-store.path':'clienttrust',

        )

        SslConfiguration sslConfiguration = ctx.getBean(SslConfiguration)
        ClientSslConfiguration clientSslConfiguration = ctx.getBean(ClientSslConfiguration)

        expect:
        sslConfiguration instanceof DefaultSslConfiguration
        sslConfiguration.isEnabled()
        sslConfiguration.getTrustStore().getPath().get() == 'blahtrust'
        clientSslConfiguration.isEnabled()
        clientSslConfiguration.getKey().getPassword().isPresent()
        clientSslConfiguration.getKey().getPassword().get() == 'blah'
        clientSslConfiguration.getKeyStore().getPath().get() == 'blahpath'
        clientSslConfiguration.getTrustStore().getPath().get() == 'clienttrust'

        cleanup:
        ctx.close()
    }

    void 'test default server ssl configuration'() {
        given:
        ApplicationContext ctx = ApplicationContext.run(
                'micronaut.ssl.enabled':true,
                'micronaut.ssl.key.password':'blah',
                'micronaut.ssl.key-store.path':'blahpath',
                'micronaut.ssl.trust-store.path':'blahtrust',
                'micronaut.server.ssl.trust-store.path':'servertrust',
                'micronaut.server.ssl.ciphers': 'foo'

        )

        SslConfiguration sslConfiguration = ctx.getBean(SslConfiguration)
        ServerSslConfiguration serverCOnfig = ctx.getBean(ServerSslConfiguration)

        expect:
        sslConfiguration instanceof DefaultSslConfiguration
        sslConfiguration.isEnabled()
        sslConfiguration.getTrustStore().getPath().get() == 'blahtrust'
        serverCOnfig.isEnabled()
        serverCOnfig.getCiphers().get() == ['foo'] as String[]
        serverCOnfig.getKey().getPassword().isPresent()
        serverCOnfig.getKey().getPassword().get() == 'blah'
        serverCOnfig.getKeyStore().getPath().get() == 'blahpath'
        serverCOnfig.getTrustStore().getPath().get() == 'servertrust'

        cleanup:
        ctx.close()
    }

    void 'a #type.simpleName store block without a path keeps the store of micronaut.ssl'(Class<? extends SslConfiguration> type, String prefix) {
        given:
        ApplicationContext ctx = ApplicationContext.run(
                'micronaut.ssl.key-store.path': 'defaultkey',
                'micronaut.ssl.key-store.password': 'defaultkeypw',
                'micronaut.ssl.key-store.type': 'JKS',
                'micronaut.ssl.trust-store.path': 'defaulttrust',
                'micronaut.ssl.trust-store.password': 'defaulttrustpw',
                'micronaut.ssl.trust-store.type': 'JKS',
                (prefix + '.key-store.password'): 'ownkeypw',
                (prefix + '.trust-store.type'): 'PKCS12',
        )

        when:
        SslConfiguration ssl = ctx.getBean(type)
        SslConfiguration defaults = ctx.getBean(DefaultSslConfiguration)

        then: 'the inherited path is kept, and the settings of the block win'
        ssl.keyStore.path.get() == 'defaultkey'
        ssl.keyStore.password.get() == 'ownkeypw'
        ssl.keyStore.type.get() == 'JKS'
        ssl.trustStore.path.get() == 'defaulttrust'
        ssl.trustStore.password.get() == 'defaulttrustpw'
        ssl.trustStore.type.get() == 'PKCS12'

        and: 'the shared defaults are not modified'
        defaults.keyStore.password.get() == 'defaultkeypw'
        defaults.trustStore.type.get() == 'JKS'

        when: 'the stores are changed in code'
        ssl.keyStore.path = 'ownkey'
        ssl.trustStore.path = 'owntrust'

        then: 'nothing is inherited any more, and the shared defaults are not modified'
        ssl.keyStore.path.get() == 'ownkey'
        ssl.keyStore.type.empty
        ssl.trustStore.path.get() == 'owntrust'
        ssl.trustStore.password.empty
        defaults.keyStore.path.get() == 'defaultkey'
        defaults.trustStore.path.get() == 'defaulttrust'

        cleanup:
        ctx.close()

        where:
        type                   | prefix
        ClientSslConfiguration | 'micronaut.http.client.ssl'
        ServerSslConfiguration | 'micronaut.server.ssl'
    }

    void 'a #type.simpleName store block with a path takes nothing from the store of micronaut.ssl'(Class<? extends SslConfiguration> type, String prefix) {
        given:
        ApplicationContext ctx = ApplicationContext.run(
                'micronaut.ssl.key-store.path': 'defaultkey',
                'micronaut.ssl.key-store.password': 'defaultkeypw',
                'micronaut.ssl.trust-store.path': 'defaulttrust',
                'micronaut.ssl.trust-store.password': 'defaulttrustpw',
                (prefix + '.key-store.key-path'): 'ownkey',
                (prefix + '.key-store.certificate-path'): 'owncert',
                (prefix + '.trust-store.path'): 'owntrust',
        )

        when:
        SslConfiguration ssl = ctx.getBean(type)

        then:
        ssl.keyStore.path.empty
        ssl.keyStore.keyPath == 'ownkey'
        ssl.keyStore.certificatePath == 'owncert'
        ssl.keyStore.password.empty
        ssl.trustStore.path.get() == 'owntrust'
        ssl.trustStore.password.empty

        cleanup:
        ctx.close()

        where:
        type                   | prefix
        ClientSslConfiguration | 'micronaut.http.client.ssl'
        ServerSslConfiguration | 'micronaut.server.ssl'
    }

    void 'a #type.simpleName store block without a path keeps the PEM files and providers of micronaut.ssl'(Class<? extends SslConfiguration> type, String prefix) {
        given:
        ApplicationContext ctx = ApplicationContext.run(
                'micronaut.ssl.key-store.key-path': 'defaultkey',
                'micronaut.ssl.key-store.certificate-path': 'defaultcert',
                'micronaut.ssl.key-store.provider': 'defaultprovider',
                'micronaut.ssl.trust-store.provider': 'defaultprovider',
                (prefix + '.key-store.password'): 'ownkeypw',
                (prefix + '.trust-store.password'): 'owntrustpw',
        )

        when:
        SslConfiguration ssl = ctx.getBean(type)

        then:
        ssl.keyStore.path.empty
        ssl.keyStore.keyPath == 'defaultkey'
        ssl.keyStore.certificatePath == 'defaultcert'
        ssl.keyStore.provider.get() == 'defaultprovider'
        ssl.keyStore.password.get() == 'ownkeypw'
        ssl.trustStore.path.empty
        ssl.trustStore.provider.get() == 'defaultprovider'
        ssl.trustStore.password.get() == 'owntrustpw'

        cleanup:
        ctx.close()

        where:
        type                   | prefix
        ClientSslConfiguration | 'micronaut.http.client.ssl'
        ServerSslConfiguration | 'micronaut.server.ssl'
    }

    void 'a #type.simpleName key store block with only #property does not take the rest from micronaut.ssl'(Class<? extends SslConfiguration> type, String prefix, String property) {
        given:
        ApplicationContext ctx = ApplicationContext.run(
                'micronaut.ssl.key-store.key-path': 'defaultkey',
                'micronaut.ssl.key-store.certificate-path': 'defaultcert',
                'micronaut.ssl.key-store.password': 'defaultkeypw',
                (prefix + '.key-store.' + property): 'own',
        )

        when:
        SslConfiguration ssl = ctx.getBean(type)

        then:
        ssl.keyStore.keyPath == (property == 'key-path' ? 'own' : null)
        ssl.keyStore.certificatePath == (property == 'certificate-path' ? 'own' : null)
        ssl.keyStore.password.empty

        cleanup:
        ctx.close()

        where:
        type                   | prefix                      | property
        ClientSslConfiguration | 'micronaut.http.client.ssl' | 'key-path'
        ClientSslConfiguration | 'micronaut.http.client.ssl' | 'certificate-path'
        ServerSslConfiguration | 'micronaut.server.ssl'      | 'key-path'
        ServerSslConfiguration | 'micronaut.server.ssl'      | 'certificate-path'
    }

    void 'a #type.simpleName created in code uses the stores it is given and leaves the bean alone'(Class<? extends SslConfiguration> type, String prefix) {
        given:
        ApplicationContext ctx = ApplicationContext.run(
                'micronaut.ssl.key-store.path': 'defaultkey',
                'micronaut.ssl.trust-store.path': 'defaulttrust',
                (prefix + '.key-store.password'): 'ownkeypw',
                (prefix + '.trust-store.password'): 'owntrustpw',
        )
        SslConfiguration bean = ctx.getBean(type)
        SslConfiguration created = type.getDeclaredConstructor().newInstance()

        when: 'populated stores are replaced by empty ones'
        created.setKeyStore(new SslConfiguration.KeyStoreConfiguration(path: 'key'))
        created.setTrustStore(new SslConfiguration.TrustStoreConfiguration(path: 'trust'))
        def keyStore = new SslConfiguration.KeyStoreConfiguration()
        def trustStore = new SslConfiguration.TrustStoreConfiguration()
        created.setKeyStore(keyStore)
        created.setTrustStore(trustStore)

        then:
        created.keyStore.is(keyStore)
        created.keyStore.path.empty
        created.trustStore.is(trustStore)
        created.trustStore.path.empty

        when:
        ctx.inject(created)

        then: 'the bean still inherits'
        bean.keyStore.path.get() == 'defaultkey'
        bean.trustStore.path.get() == 'defaulttrust'

        cleanup:
        ctx.close()

        where:
        type                   | prefix
        ClientSslConfiguration | 'micronaut.http.client.ssl'
        ServerSslConfiguration | 'micronaut.server.ssl'
    }

    void 'a #type.simpleName store block follows a refresh of its own settings and of micronaut.ssl, refreshAll #all'(Class<? extends SslConfiguration> type, String prefix, boolean all) {
        given:
        Map<String, Object> config = [
                'micronaut.ssl.key-store.path': 'oldkey',
                'micronaut.ssl.trust-store.path': 'oldtrust',
                (prefix + '.key-store.password'): 'oldpw',
                (prefix + '.trust-store.password'): 'oldpw',
        ]
        ApplicationContext ctx = ApplicationContext.run(PropertySource.of('test', config))
        ConfigurationRefresher refresher = ctx.getBean(ConfigurationRefresher)
        SslConfiguration ssl = ctx.getBean(type)

        when: 'only the inherited stores change'
        config.put('micronaut.ssl.key-store.path', 'newkey')
        config.put('micronaut.ssl.trust-store.path', 'newtrust')
        all ? refresher.refreshAll() : refresher.refresh()

        then:
        ctx.getBean(type).is(ssl)
        ssl.keyStore.path.get() == 'newkey'
        ssl.keyStore.password.get() == 'oldpw'
        ssl.trustStore.path.get() == 'newtrust'
        ssl.trustStore.password.get() == 'oldpw'

        when: 'only the settings of the block change'
        config.put(prefix + '.key-store.password', 'newpw')
        config.put(prefix + '.trust-store.password', 'newpw')
        all ? refresher.refreshAll() : refresher.refresh()

        then:
        ssl.keyStore.path.get() == 'newkey'
        ssl.keyStore.password.get() == 'newpw'
        ssl.trustStore.path.get() == 'newtrust'
        ssl.trustStore.password.get() == 'newpw'

        cleanup:
        ctx.close()

        where:
        type                   | prefix                      | all
        ClientSslConfiguration | 'micronaut.http.client.ssl' | false
        ClientSslConfiguration | 'micronaut.http.client.ssl' | true
        ServerSslConfiguration | 'micronaut.server.ssl'      | false
        ServerSslConfiguration | 'micronaut.server.ssl'      | true
    }
}
