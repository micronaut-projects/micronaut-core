/*
 * Copyright 2017-2027 original authors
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
package io.micronaut.docs.server.mediatypes

import io.micronaut.context.annotation.Property
import io.micronaut.http.HttpRequest
import io.micronaut.http.HttpResponse
import io.micronaut.http.MediaType
import io.micronaut.http.client.HttpClient
import io.micronaut.http.client.annotation.Client
import io.micronaut.test.extensions.spock.annotation.MicronautTest
import jakarta.inject.Inject
import spock.lang.Specification

@Property(name = "spec.name", value = "CustomMediaTypeSpec")
@MicronautTest
class CustomMediaTypeSpec extends Specification {

    @Inject
    BookClient bookClient

    @Inject
    @Client("/")
    HttpClient client

    void "the declarative client writes and reads YAML"() {
        given:
        Book book = new Book(title: "The Stand", pages: 1000)

        expect:
        bookClient.save(book) == book
    }

    void "the server reads and writes YAML"() {
        when:
        HttpResponse<String> response = client.toBlocking().exchange(
            HttpRequest.POST("/books", "title: The Stand\npages: 1000\n")
                .contentType(MediaType.APPLICATION_YAML_TYPE)
                .accept(MediaType.APPLICATION_YAML_TYPE), String)

        then:
        response.contentType.get() == MediaType.APPLICATION_YAML_TYPE
        response.body().readLines() as Set == ["---", 'title: "The Stand"', "pages: 1000"] as Set
    }
}
