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
package io.micronaut.typescript.annotation.processing.test

import io.micronaut.context.ApplicationContext

import io.micronaut.http.HttpRequest
import io.micronaut.http.HttpStatus
import io.micronaut.http.client.BlockingHttpClient
import io.micronaut.http.client.HttpClient
import io.micronaut.http.client.exceptions.HttpClientResponseException
import io.micronaut.runtime.server.EmbeddedServer

import jakarta.validation.ConstraintViolationException

/**
 * Constraints written as decorators: on the properties of a data class, and on the parameters of a method.
 */
class ValidationSpec extends AbstractTypeScriptTypeElementSpec {

    private static final String SOURCE = '''\
import { Body, Controller, Get, Post, Produces, QueryValue } from "java:io.micronaut.http.annotation";
import { Serdeable } from "java:io.micronaut.serde.annotation";
import { Singleton } from "java:jakarta.inject";
import { Valid } from "java:jakarta.validation";
import { Min, NotBlank, Size } from "java:jakarta.validation.constraints";
import type { int } from "micronaut";

@Serdeable
export class NewBook {
    @Size({ max: 2 })
    tags: string[] = [];

    constructor(@NotBlank readonly title: string, @Min(1) readonly pages: int) {
    }
}

@Singleton
export class Shelf {
    label(@NotBlank name: string, @Min(1) copies: int): string {
        return `${copies} x ${name}`;
    }

    describe(@Valid book: NewBook): string {
        return `${book.title} (${book.pages})`;
    }
}

@Controller("/books")
export class BookController {
    @Post("/")
    save(@Valid @Body book: NewBook): NewBook {
        return book;
    }

    @Get("/search")
    @Produces("text/plain")
    search(@QueryValue @Size({ min: 3 }) q: string): string {
        return q.toUpperCase();
    }
}
'''

    void "the parameters of a method of a bean are validated"() {
        given:
        ApplicationContext context = buildContext(SOURCE, [:], true)
        CompiledIntrospections.register(context)
        def shelf = getBean(context, "app.Shelf")
        def book = context.classLoader.loadClass("app.NewBook")

        expect: "a call that keeps to the constraints reaches TypeScript"
        shelf.label("Dune", 2) == "2 x Dune"
        shelf.describe(book.newInstance("Dune", 412)) == "Dune (412)"

        when: "a parameter breaks its constraint"
        shelf.label(" ", 0)

        then: "the call is refused before any TypeScript runs"
        ConstraintViolationException parameters = thrown()
        parameters.constraintViolations*.propertyPath*.toString().sort() == ["label.copies", "label.name"]

        when: "the data that is handed over breaks the constraints of its class"
        shelf.describe(book.newInstance("", 0))

        then:
        ConstraintViolationException properties = thrown()
        properties.constraintViolations*.propertyPath*.toString().sort() == ["describe.book.pages", "describe.book.title"]

        cleanup:
        context?.close()
    }

    void "a controller refuses a body and a parameter that break their constraints"() {
        given:
        ApplicationContext context = buildContext(SOURCE, ["micronaut.server.port": -1, "micronaut.netty.event-loops.default.num-threads": 1], true)
        CompiledIntrospections.register(context)
        EmbeddedServer server = context.getBean(EmbeddedServer).start()
        BlockingHttpClient client = context.createBean(HttpClient, server.URL).toBlocking()
        Closure<HttpStatus> status = { HttpRequest request ->
            try {
                client.exchange(request, String)
                return HttpStatus.OK
            } catch (HttpClientResponseException e) {
                return e.status
            }
        }

        expect: "what keeps to the constraints is answered"
        client.retrieve(HttpRequest.POST("/books", [title: "Dune", pages: 412, tags: ["sf"]]), Map) == [tags: ["sf"], title: "Dune", pages: 412]
        client.retrieve("/books/search?q=dune") == "DUNE"

        and: "a body that breaks the constraints of its class is a bad request"
        status(HttpRequest.POST("/books", [title: "", pages: 412])) == HttpStatus.BAD_REQUEST
        status(HttpRequest.POST("/books", [title: "Dune", pages: 0])) == HttpStatus.BAD_REQUEST
        status(HttpRequest.POST("/books", [title: "Dune", pages: 412, tags: ["a", "b", "c"]])) == HttpStatus.BAD_REQUEST

        and: "so is a parameter that breaks its own"
        status(HttpRequest.GET("/books/search?q=du")) == HttpStatus.BAD_REQUEST

        cleanup:
        client?.close()
        context?.close()
    }
}
