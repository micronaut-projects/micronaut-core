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
package io.micronaut.context.router

import io.micronaut.context.ApplicationContext
import io.micronaut.http.HttpRequest
import io.micronaut.http.annotation.Controller
import io.micronaut.http.annotation.Get
import io.micronaut.web.router.Router
import io.micronaut.web.router.UriRouteMatch
import spock.lang.AutoCleanup
import spock.lang.Issue
import spock.lang.Shared
import spock.lang.Specification

/**
 * A route that declares only {@code uris} must not also be registered for the default URI.
 */
@Issue("https://github.com/micronaut-projects/micronaut-core/issues/8079")
class MultipleUrisRouteSpec extends Specification {

    @Shared
    @AutoCleanup
    ApplicationContext context = ApplicationContext.builder("test").build().start()

    @Shared
    Router router = context.getBean(Router)

    void "@Get(uris = ...) without uri is not registered for the controller root"() {
        expect:
        getUris("onlyUris") == ["/issue8079/uri1", "/issue8079/uri2"] as Set
    }

    void "the controller root routes to the plain @Get method"() {
        when:
        UriRouteMatch<Object, Object> match = router.findClosest(HttpRequest.GET("/issue8079"))

        then:
        noExceptionThrown()
        match != null
        match.invoke() == "root"
    }

    void "each of the uris routes to the multi-URI method"() {
        expect:
        router.findClosest(HttpRequest.GET("/issue8079" + uri)).invoke() == "uris"

        where:
        uri << ["/uri1", "/uri2"]
    }

    void "@Get(uri = ..., uris = ...) registers both the uri and the uris"() {
        expect:
        getUris("uriAndUris") == ["/issue8079/uri3", "/issue8079/uri4"] as Set
    }

    void "a plain @Get is registered for the default URI only"() {
        expect:
        getUris("root") == ["/issue8079"] as Set
    }

    private Set<String> getUris(String methodName) {
        router.uriRoutes().toList()
                .findAll { it.httpMethodName == "GET" && it.targetMethod.methodName == methodName }
                .collect { it.uriMatchTemplate.toString() } as Set
    }

    @Controller("/issue8079")
    static class MultipleUrisController {

        @Get
        String root() {
            "root"
        }

        @Get(uris = ["/uri1", "/uri2"])
        String onlyUris() {
            "uris"
        }

        @Get(uri = "/uri3", uris = ["/uri4"])
        String uriAndUris() {
            "both"
        }
    }
}
