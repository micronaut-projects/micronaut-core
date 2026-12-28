/*
 * Copyright 2017-2026 original authors
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 * https://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
package io.micronaut.management.endpoint

import io.micronaut.aop.Around
import io.micronaut.aop.InterceptorBean
import io.micronaut.aop.MethodInterceptor
import io.micronaut.aop.MethodInvocationContext
import io.micronaut.context.ApplicationContext
import io.micronaut.context.annotation.Requires
import io.micronaut.http.HttpRequest
import io.micronaut.http.HttpStatus
import io.micronaut.http.client.HttpClient
import io.micronaut.http.client.exceptions.HttpClientResponseException
import io.micronaut.management.endpoint.annotation.Endpoint
import io.micronaut.management.endpoint.annotation.Read
import io.micronaut.runtime.server.EmbeddedServer
import jakarta.inject.Singleton
import spock.lang.AutoCleanup
import spock.lang.Shared
import spock.lang.Specification

import java.lang.annotation.Retention
import java.lang.annotation.RetentionPolicy

class InterceptedEndpointSensitivitySpec extends Specification {

    @Shared
    @AutoCleanup
    EmbeddedServer server = ApplicationContext.run(EmbeddedServer, ['spec.name': 'InterceptedEndpointSensitivitySpec'])

    @Shared
    @AutoCleanup
    HttpClient client = server.applicationContext.createBean(HttpClient, server.URL)

    void "a sensitive endpoint with around advice is rejected: #path"() {
        when:
        client.toBlocking().exchange(HttpRequest.GET(path), String)

        then:
        HttpClientResponseException e = thrown()
        e.status == HttpStatus.UNAUTHORIZED

        where:
        path << ['/advised-sensitive', '/targeted-sensitive', '/inherited-sensitive']
    }

    void "an endpoint with around advice that is not sensitive is served: #path"() {
        expect:
        client.toBlocking().retrieve(HttpRequest.GET(path)) == 'read'

        where:
        path << ['/advised-open', '/targeted-open']
    }

    @Endpoint(id = 'advised-sensitive', defaultSensitive = true)
    @Advised
    @Requires(property = 'spec.name', value = 'InterceptedEndpointSensitivitySpec')
    static class AdvisedSensitiveEndpoint {
        @Read
        String read() {
            'read'
        }
    }

    @Endpoint(id = 'advised-open', defaultSensitive = false)
    @Advised
    @Requires(property = 'spec.name', value = 'InterceptedEndpointSensitivitySpec')
    static class AdvisedOpenEndpoint {
        @Read
        String read() {
            'read'
        }
    }

    @Endpoint(id = 'targeted-sensitive', defaultSensitive = true)
    @Advised
    @Around(proxyTarget = true)
    @Requires(property = 'spec.name', value = 'InterceptedEndpointSensitivitySpec')
    static class TargetedSensitiveEndpoint {
        @Read
        String read() {
            'read'
        }
    }

    @Endpoint(id = 'targeted-open', defaultSensitive = false)
    @Advised
    @Around(proxyTarget = true)
    @Requires(property = 'spec.name', value = 'InterceptedEndpointSensitivitySpec')
    static class TargetedOpenEndpoint {
        @Read
        String read() {
            'read'
        }
    }

    static abstract class BaseEndpoint {
        @Read
        String read() {
            'read'
        }
    }

    @Endpoint(id = 'inherited-sensitive', defaultSensitive = true)
    @Advised
    @Requires(property = 'spec.name', value = 'InterceptedEndpointSensitivitySpec')
    static class InheritedSensitiveEndpoint extends BaseEndpoint {
    }

    @Around
    @Retention(RetentionPolicy.RUNTIME)
    static @interface Advised {
    }

    @Singleton
    @InterceptorBean(Advised)
    @Requires(property = 'spec.name', value = 'InterceptedEndpointSensitivitySpec')
    static class AdvisedInterceptor implements MethodInterceptor<Object, Object> {
        @Override
        Object intercept(MethodInvocationContext<Object, Object> context) {
            context.proceed()
        }
    }
}
