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
import io.micronaut.http.MediaType
import io.micronaut.http.client.HttpClient
import io.micronaut.http.client.annotation.Client
import io.micronaut.test.extensions.junit5.annotation.MicronautTest
import jakarta.inject.Inject
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

@Property(name = "spec.name", value = "CustomMediaTypeTest")
@MicronautTest
class CustomMediaTypeTest {

    @Inject
    lateinit var bookClient: BookClient

    @Inject
    @field:Client("/")
    lateinit var client: HttpClient

    @Test
    fun theDeclarativeClientWritesAndReadsYaml() {
        val book = Book("The Stand", 1000)

        assertEquals(book, bookClient.save(book))
    }

    @Test
    fun theServerReadsAndWritesYaml() {
        val response = client.toBlocking().exchange(
            HttpRequest.POST("/books", "title: The Stand\npages: 1000\n")
                .contentType(MediaType.APPLICATION_YAML_TYPE)
                .accept(MediaType.APPLICATION_YAML_TYPE), String::class.java)

        assertEquals(MediaType.APPLICATION_YAML_TYPE, response.contentType.get())
        assertEquals("---\ntitle: \"The Stand\"\npages: 1000\n", response.body())
    }
}
