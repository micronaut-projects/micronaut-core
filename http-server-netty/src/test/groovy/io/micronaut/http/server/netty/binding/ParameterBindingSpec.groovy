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
package io.micronaut.http.server.netty.binding

import com.fasterxml.jackson.annotation.JsonProperty
import io.micronaut.context.annotation.Requires
import io.micronaut.core.annotation.Introspected
import io.micronaut.core.convert.format.Format
import io.micronaut.http.*
import io.micronaut.http.annotation.PathVariable
import io.micronaut.http.annotation.Controller
import io.micronaut.http.annotation.Get
import io.micronaut.http.annotation.Post
import io.micronaut.http.annotation.QueryValue
import io.micronaut.http.annotation.RequestBean
import io.micronaut.http.client.exceptions.HttpClientResponseException
import io.micronaut.http.server.netty.AbstractMicronautSpec
import reactor.core.publisher.Flux
import spock.lang.Unroll

import jakarta.annotation.Nullable

/**
 * Created by graemerocher on 25/08/2017.
 */
class ParameterBindingSpec extends AbstractMicronautSpec {

    @Unroll
    void "test bind HTTP parameters for URI #httpMethod #uri"() {
        given:
        HttpRequest req = httpMethod == HttpMethod.GET ? HttpRequest.GET(uri) : HttpRequest.POST(uri, '{}')
        Flux exchange = Flux.from(httpClient.exchange(req, String))
        HttpResponse response = exchange.onErrorResume(t -> {
            if (t instanceof HttpClientResponseException) {
                return Flux.just(((HttpClientResponseException) t).response)
            }
            throw t
        }).blockFirst()
        HttpStatus status = response.status
        String body = response.body()

        expect:
        body == result
        status == httpStatus

        where:
        httpMethod      | uri                                             | result                      | httpStatus
        HttpMethod.GET  | '/parameter/path/20/foo/10'                     | "Parameter Values: 20 10"   | HttpStatus.OK
        HttpMethod.GET  | '/parameter/path/20/bar/10'                     | "Parameter Values: 20 10"   | HttpStatus.OK
        HttpMethod.GET  | '/parameter/path/20/bar'                        | "Parameter Values: 20 "     | HttpStatus.OK
        HttpMethod.GET  | '/parameter/named?maximum=20'                   | "Parameter Value: 20"       | HttpStatus.OK
        HttpMethod.POST | '/parameter/save-again?max=30'                  | "Parameter Value: 30"       | HttpStatus.OK
        HttpMethod.GET  | '/parameter/path/20'                            | "Parameter Value: 20"       | HttpStatus.OK
        HttpMethod.GET  | '/parameter/overlap/30'                         | "Parameter Value: 30"       | HttpStatus.OK
        HttpMethod.GET  | '/parameter/overlap/30?max=50'                  | "Parameter Value: 30"       | HttpStatus.OK
        HttpMethod.GET  | '/parameter/map?values.max=20&values.offset=30' | "Parameter Value: 20 30"    | HttpStatus.OK
        HttpMethod.GET  | '/parameter/optional?max=20'                    | "Parameter Value: 20"       | HttpStatus.OK

        HttpMethod.GET  | '/parameter/set?values=10,20'                   | "Parameter Value: [10, 20]" | HttpStatus.OK
        HttpMethod.GET  | '/parameter/list?values=10,20'                  | "Parameter Value: [10, 20]" | HttpStatus.OK
        HttpMethod.GET  | '/parameter/list?values=10&values=20'           | "Parameter Value: [10, 20]" | HttpStatus.OK
        HttpMethod.GET  | '/parameter/string-list?values='                | "Parameter Value: ['']"     | HttpStatus.OK
        HttpMethod.GET  | '/parameter/string-list?values=,'               | "Parameter Value: ['', '']" | HttpStatus.OK
        HttpMethod.GET  | '/parameter/set?values=10&values=20'            | "Parameter Value: [10, 20]" | HttpStatus.OK
        HttpMethod.GET  | '/parameter/optional-list?values=10&values=20'  | "Parameter Value: [10, 20]" | HttpStatus.OK
        HttpMethod.GET  | '/parameter/optional-date?date=1941-01-05'      | "Parameter Value: 1941"     | HttpStatus.OK
        HttpMethod.GET  | '/parameter?max=20'                             | "Parameter Value: 20"       | HttpStatus.OK
        HttpMethod.GET  | '/parameter/simple?max=20'                      | "Parameter Value: 20"       | HttpStatus.OK

        HttpMethod.GET  | '/parameter/optional'                           | "Parameter Value: 10"       | HttpStatus.OK
        HttpMethod.GET  | '/parameter/all'                                | "Parameter Value: 10"       | HttpStatus.OK
        HttpMethod.GET  | '/parameter/all?max=20'                         | "Parameter Value: 20"       | HttpStatus.OK

        HttpMethod.GET  | '/parameter/exploded?title=The%20Stand&age=20'  | "Parameter Value: The Stand 20" | HttpStatus.OK
        HttpMethod.GET  | '/parameter/exploded-nullable'                  | "null"                      | HttpStatus.OK
        HttpMethod.GET  | '/parameter/exploded-nullable?lat=1.5&lon=2.5'  | "1.5 2.5"                   | HttpStatus.OK
        HttpMethod.GET  | '/parameter/exploded-query-nullable'            | "null"                      | HttpStatus.OK
        HttpMethod.GET  | '/parameter/exploded-query-nullable?lat=1.5&lon=2.5' | "1.5 2.5"              | HttpStatus.OK
        HttpMethod.GET  | '/parameter/exploded-path-nullable'             | "null"                      | HttpStatus.OK
        HttpMethod.GET  | '/parameter/exploded-path-nullable?lat=1.5&lon=2.5' | "1.5 2.5"               | HttpStatus.OK
        HttpMethod.GET  | '/parameter/exploded-optional'                  | "absent"                    | HttpStatus.OK
        HttpMethod.GET  | '/parameter/exploded-optional?lat=1.5&lon=2.5'  | "1.5 2.5"                   | HttpStatus.OK
        HttpMethod.GET  | '/parameter/exploded-format-nullable'           | "null"                      | HttpStatus.OK
        HttpMethod.GET  | '/parameter/exploded-format-nullable?type=CARD' | "Filter(id=null, type=CARD)" | HttpStatus.OK
        HttpMethod.GET  | '/parameter/exploded-default'                   | "0.0 0.0"                   | HttpStatus.OK
        HttpMethod.GET  | '/parameter/exploded-segment/here'              | "0.0 0.0"                   | HttpStatus.OK
        HttpMethod.GET  | '/parameter/exploded-map-nullable'              | "[:]"                       | HttpStatus.OK
        HttpMethod.GET  | '/parameter/exploded-list-nullable'             | "[]"                        | HttpStatus.OK
        HttpMethod.GET  | '/parameter/exploded-required'                  | "0.0 0.0"                   | HttpStatus.OK
        HttpMethod.GET  | '/parameter/queryName/Fr%20ed'                  | "Parameter Value: Fr ed"    | HttpStatus.OK
        HttpMethod.POST | '/parameter/query?name=Fr%20ed'                 | "Parameter Value: Fr ed"    | HttpStatus.OK
        HttpMethod.GET  | '/parameter/arrayStyle?param[]=a&param[]=b&param[]=c' | "Parameter Value: [a, b, c]"    | HttpStatus.OK

        HttpMethod.GET  | '/parameter/query-object?age=30&title=JavaBook&author=JavaAuthor' | "Parameter Value: 30 JavaBook" | HttpStatus.OK
        HttpMethod.GET  | '/parameter/query-object?age=30'                | "Parameter Value: 30 null"  | HttpStatus.OK
        HttpMethod.GET  | '/parameter/query-object-nullable'              | "null"                      | HttpStatus.OK
        HttpMethod.GET  | '/parameter/query-bean-nullable'                | "null"                      | HttpStatus.OK
        HttpMethod.GET  | '/parameter/query-bean-nullable?type=CARD'      | "Filter(id=null, type=CARD)" | HttpStatus.OK
        HttpMethod.GET  | '/parameter/query-record?page=1&size=123' | "Parameter Value: 1 123" | HttpStatus.OK
    }

    // you can't populate post request data from query parameters without explicit @QueryValue
    void "test post request without explicit QueryValue"() {
        given:
        HttpRequest req = HttpRequest.POST('/parameter/save?max=30', '{}')
        Flux exchange = Flux.from(httpClient.exchange(req, String))
        HttpResponse response = exchange.onErrorResume(t -> {
            if (t instanceof HttpClientResponseException) {
                return Flux.just(((HttpClientResponseException) t).response)
            }
            throw t
        }).blockFirst()

        expect:
        response.status() == HttpStatus.BAD_REQUEST
        response.body().contains("Required argument [Integer max] not specified")
    }

    void "test list to single error"() {
        given:
        HttpRequest req = HttpRequest.GET('/parameter/exploded?title=The%20Stand&age=20&age=30')
        Flux exchange = Flux.from(httpClient.exchange(req, String))
        HttpResponse response = exchange.onErrorResume(t -> {
            if (t instanceof HttpClientResponseException) {
                return Flux.just(((HttpClientResponseException) t).response)
            }
            throw t
        }).blockFirst()

        expect:
        response.status() == HttpStatus.BAD_REQUEST
    }

    void "test conversion error for simple binding"() {
        given:
        HttpRequest req = HttpRequest.GET('/parameter/simple?max=a')
        Flux exchange = Flux.from(httpClient.exchange(req, String))
        HttpResponse response = exchange.onErrorResume(t -> {
            if (t instanceof HttpClientResponseException) {
                return Flux.just(((HttpClientResponseException) t).response)
            }
            throw t
        }).blockFirst()

        expect:
        response.status() == HttpStatus.BAD_REQUEST
        response.body().contains("Failed to convert argument [max] for value [a]")
    }

    void "test conversion error for object binding"() {
        given:
        HttpRequest req = HttpRequest.GET('/parameter/query-object?age=abc&title=JavaBook&author=JavaAuthor')
        Flux exchange = Flux.from(httpClient.exchange(req, String))
        HttpResponse response = exchange.onErrorResume(t -> {
            if (t instanceof HttpClientResponseException) {
                return Flux.just(((HttpClientResponseException) t).response)
            }
            throw t
        }).blockFirst()

        expect:
        response.status() == HttpStatus.BAD_REQUEST
        response.body().contains("Failed to convert argument [book] for value [Integer age]")
    }

    void "test simple binding without argument specified"() {
        given:
        HttpRequest req = HttpRequest.GET('/parameter/simple')
        Flux exchange = Flux.from(httpClient.exchange(req, String))
        HttpResponse response = exchange.onErrorResume(t -> {
            if (t instanceof HttpClientResponseException) {
                return Flux.just(((HttpClientResponseException) t).response)
            }
            throw t
        }).blockFirst()

        expect:
        response.status() == HttpStatus.BAD_REQUEST
        response.body().contains("Required QueryValue [max] not specified")
    }

    void "test object binding without argument specified"() {
        given:
        HttpRequest req = HttpRequest.GET('/parameter/query-object')
        Flux exchange = Flux.from(httpClient.exchange(req, String))
        HttpResponse response = exchange.onErrorResume(t -> {
            if (t instanceof HttpClientResponseException) {
                return Flux.just(((HttpClientResponseException) t).response)
            }
            throw t
        }).blockFirst()

        expect:
        response.status() == HttpStatus.BAD_REQUEST
        response.body().contains("Required QueryValue [book] not specified")
    }

    void "test named binding without argument specified"() {
        given:
        HttpRequest req = HttpRequest.GET('/parameter/named')
        Flux exchange = Flux.from(httpClient.exchange(req, String))
        HttpResponse response = exchange.onErrorResume(t -> {
            if (t instanceof HttpClientResponseException) {
                return Flux.just(((HttpClientResponseException) t).response)
            }
            throw t
        }).blockFirst()

        expect:
        response.status() == HttpStatus.BAD_REQUEST
        response.body().contains("Required QueryValue [maximum] not specified")
    }

    @Requires(property = 'spec.name', value = 'ParameterBindingSpec')
    @Controller(value = "/parameter", produces = MediaType.TEXT_PLAIN)
    static class ParameterController {
        @Get
        String index(Integer max) {
            "Parameter Value: $max"
        }

        @Post("/save")
        String save(Integer max) {
            "Parameter Value: $max"
        }

        @Post("/save-again")
        String saveAgain(@QueryValue Integer max) {
            "Parameter Value: $max"
        }

        @Get('/overlap/{max}')
        String overlap(@QueryValue Integer max) {
            "Parameter Value: $max"
        }

        @Get("/simple")
        String simple(@QueryValue Integer max) {
            "Parameter Value: $max"
        }

        @Get('/path/{max}')
        String path(@QueryValue("max") Integer maximum) {
            "Parameter Value: $maximum"
        }

        @Get('/path/{id}/foo/{fooId}')
        String path2(@QueryValue("id") Long someId, Long fooId) {
            "Parameter Values: $someId $fooId"
        }

        @Get('/path/{id}/bar{/barId}')
        String optionalPath(@QueryValue("id") Long someId, @Nullable Long barId) {
            "Parameter Values: $someId ${barId ?: ''}"
        }

        @Get("/named")
        String named(@QueryValue('maximum') Integer max) {
            "Parameter Value: $max"
        }

        @Get("/optional")
        String optional(@QueryValue Optional<Integer> max) {
            "Parameter Value: ${max.orElse(10)}"
        }

        @Get("/all")
        String all(HttpParameters parameters) {
            "Parameter Value: ${parameters.get('max', Integer, 10)}"
        }

        @Get("/map")
        String map(Map<String, Integer> values) {
            "Parameter Value: ${values.max} ${values.offset}"
        }

        @Get("/list")
        String list(List<Integer> values) {
            assert values.every() { it instanceof Integer }
            "Parameter Value: ${values.inspect()}"
        }

        @Get("/string-list")
        String stringList(List<String> values) {
            assert values.every() { it instanceof String }
            "Parameter Value: ${values.inspect()}"
        }

        @Get("/set")
        String set(Set<Integer> values) {
            assert values.every() { it instanceof Integer }
            "Parameter Value: ${values.toList().sort().inspect()}"
        }

        @Get("/optional-list")
        String optionalList(Optional<List<Integer>> values) {
            if (values.isPresent()) {
                assert values.get().every() { it instanceof Integer }
                "Parameter Value: ${values.get()}"
            } else {
                "Parameter Value: none"
            }
        }

        @Get("/optional-date")
        String optionalDate(@Format("yyyy-MM-dd") Optional<Date> date) {
            if (date.isPresent()) {
                Calendar c = new GregorianCalendar()
                c.setTime(date.get())
                "Parameter Value: ${c.get(Calendar.YEAR)}"
            } else {
                "Parameter Value: empty"
            }
        }

        @Get('/query')
        String query(String name) {
            "Parameter Value: $name"
        }

        @Get("/exploded{?book*}")
        String exploded(Book book) {
            "Parameter Value: $book.title $book.age"
        }

        @Get("/exploded-nullable{?coordinates*}")
        String explodedNullable(@Nullable Coordinates coordinates) {
            String.valueOf(coordinates)
        }

        @Get("/exploded-query-nullable{?coordinates*}")
        String explodedQueryNullable(@QueryValue @Nullable Coordinates coordinates) {
            String.valueOf(coordinates)
        }

        @Get("/exploded-path-nullable{?coordinates*}")
        String explodedPathNullable(@PathVariable @Nullable Coordinates coordinates) {
            String.valueOf(coordinates)
        }

        @Get("/exploded-optional{?coordinates*}")
        String explodedOptional(Optional<Coordinates> coordinates) {
            coordinates.map(String::valueOf).orElse("absent")
        }

        @Get("/exploded-format-nullable{?filter*}")
        String explodedFormatNullable(@QueryValue @Format("multi") @Nullable Filter filter) {
            String.valueOf(filter)
        }

        @Get("/exploded-default{?coordinates*}")
        String explodedDefault(@QueryValue(defaultValue = "lat,1.5") @Nullable Coordinates coordinates) {
            String.valueOf(coordinates)
        }

        // The query string says nothing about a variable of the path
        @Get("/exploded-segment{/coordinates*}")
        String explodedSegment(@RequestBean SegmentBean bean) {
            String.valueOf(bean.coordinates)
        }

        @Get("/exploded-map-nullable{?values*}")
        String explodedMapNullable(@QueryValue @Nullable Map<String, String> values) {
            values.inspect()
        }

        @Get("/exploded-list-nullable{?values*}")
        String explodedListNullable(@QueryValue @Nullable List<String> values) {
            values.inspect()
        }

        @Get("/exploded-required{?coordinates*}")
        String explodedRequired(Coordinates coordinates) {
            String.valueOf(coordinates)
        }

        @Get('/queryName/{name}')
        String queryName(String name) {
            "Parameter Value: $name"
        }

        @Post('/query')
        String queryPost(@QueryValue String name) {
            "Parameter Value: $name"
        }

        @Get('/arrayStyle{?param[]*}')
        String arrayStyle(@QueryValue("param[]") List<String> params) {
            "Parameter Value: $params"
        }

        @Get('/query-object')
        String queryObject(@QueryValue Book book) {
            "Parameter Value: $book.age $book.title"
        }

        @Get("/query-object-nullable")
        String queryObjectNull(@QueryValue @Nullable Book book) {
            return book == null ? "null" : "not-null"
        }

        @Get("/query-bean-nullable")
        String queryBeanNullable(@QueryValue @Nullable Filter filter) {
            return String.valueOf(filter)
        }

        @Get('/query-record')
        String queryRecord(@QueryValue PaginationRequest paginationRequest) {
            "Parameter Value: $paginationRequest.page $paginationRequest.size"
        }


        @Introspected
        static class Filter {

            @Nullable
            private Long id
            @Nullable
            private String type

            @Nullable
            Long getId() {
                return id
            }

            void setId(@Nullable Long id) {
                this.id = id
            }

            @Nullable
            String getType() {
                return type
            }

            void setType(@Nullable String type) {
                this.type = type
            }

            @Override
            String toString() {
                return "Filter(id=" + id + ", type=" + type + ")"
            }
        }

        @Introspected
        static class SegmentBean {

            @PathVariable
            @Nullable
            final Coordinates coordinates

            SegmentBean(@PathVariable @Nullable Coordinates coordinates) {
                this.coordinates = coordinates
            }
        }

        @Introspected
        static class Coordinates {

            final double lat
            final double lon

            Coordinates(@JsonProperty("lat") double lat, @JsonProperty("lon") double lon) {
                this.lat = lat
                this.lon = lon
            }

            @Override
            String toString() {
                return "$lat $lon"
            }
        }

        @Introspected
        static class Book {

            private String title
            private String author
            private int age

            Book(@JsonProperty("title") String title,
                 @JsonProperty("age") Integer age,
                 @JsonProperty("author") @Nullable String author) {
                this.age = age
                this.title = title
                this.author = author
            }

            String getTitle() {
                return title
            }

            int getAge() {
                return age
            }
        }

    }
}
