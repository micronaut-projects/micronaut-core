package io.micronaut.http.server.netty.binding

import io.micronaut.context.annotation.Requires
import io.micronaut.core.annotation.Introspected
import io.micronaut.core.convert.format.Format
import io.micronaut.http.HttpRequest
import io.micronaut.http.HttpResponse
import io.micronaut.http.HttpStatus
import io.micronaut.http.MediaType
import io.micronaut.http.annotation.Controller
import io.micronaut.http.annotation.Get
import io.micronaut.http.annotation.QueryValue
import io.micronaut.http.client.exceptions.HttpClientResponseException
import io.micronaut.http.server.netty.AbstractMicronautSpec
import spock.lang.Issue

import java.time.LocalDate

@Issue("https://github.com/micronaut-projects/micronaut-core/issues/3954")
class OptionalParameterBindingSpec extends AbstractMicronautSpec {

    void "test absent, empty and valid optional values are bound for #uri"() {
        when:
        HttpResponse<String> response = httpClient.toBlocking().exchange(HttpRequest.GET(uri), String)

        then:
        response.status() == HttpStatus.OK
        response.body() == result

        where:
        uri                                     | result
        '/optional/date'                        | 'none'
        '/optional/date?date='                  | 'none'
        '/optional/date?date=05-01-1941'        | '1941-01-05'
        '/optional/int'                         | 'none'
        '/optional/int?max='                    | 'none'
        '/optional/int?max=20'                  | '20'
        '/optional/list?values=1&values=2'      | '[1, 2]'
        '/optional/list?values=1,2'             | '[1, 2]'
        '/optional/default'                     | '5'
        '/optional/default?max=6'               | '6'
        '/optional/renamed?max-size=20'         | '20'
        '/optional/hyphenated?max-size=20'      | '20'
        '/optional/primitive?max=20'            | '20'
        '/optional/char?initial=a'              | 'a'
        '/optional/char?initial='               | 'none'
        '/optional/bean?name=a'                 | 'a none'
        '/optional/bean?name=a&age='            | 'a none'
        '/optional/bean?name=a&age=3'           | 'a 3'
        '/optional/bean?name=a&born=05-01-1941' | 'a none 1941-01-05'
    }

    void "test malformed optional value is a bad request for #uri"() {
        when:
        httpClient.toBlocking().exchange(HttpRequest.GET(uri), String)

        then:
        HttpClientResponseException e = thrown()
        e.status == HttpStatus.BAD_REQUEST
        e.response.getBody(String).get().contains("Failed to convert argument [$argument]")

        where:
        uri                                     | argument
        '/optional/date?date=1941-01-05'        | 'date'
        '/optional/int?max=abc'                 | 'max'
        '/optional/list?values=1&values=abc'    | 'values'
        '/optional/default?max=abc'             | 'max'
        '/optional/primitive?max=abc'           | 'max'
        '/optional/char?initial=ab'             | 'initial'
        '/optional/chars?values=a&values=bc'    | 'values'
        '/optional/int?max=%20'                 | 'max'
        '/optional/bean?name=a&age=abc'         | 'bean'
        '/optional/bean?name=a&initial=ab'      | 'bean'
        '/optional/bean?name=a&born=1941-01-05' | 'bean'
        '/optional/renamed?max-size=abc'        | 'maxSize'
        '/optional/hyphenated?max-size=abc'     | 'maxSize'
    }

    @Requires(property = 'spec.name', value = 'OptionalParameterBindingSpec')
    @Controller(value = '/optional', produces = MediaType.TEXT_PLAIN)
    static class OptionalController {

        @Get('/date')
        String date(@QueryValue @Format('dd-MM-yyyy') Optional<LocalDate> date) {
            date.map(Object::toString).orElse('none')
        }

        @Get('/int')
        String integer(@QueryValue Optional<Integer> max) {
            max.map(Object::toString).orElse('none')
        }

        @Get('/list')
        String list(@QueryValue Optional<List<Integer>> values) {
            values.map(Object::toString).orElse('none')
        }

        @Get('/default')
        String defaultValue(@QueryValue(defaultValue = '5') Optional<Integer> max) {
            max.map(Object::toString).orElse('none')
        }

        @Get('/primitive')
        String primitive(@QueryValue OptionalInt max) {
            max.present ? max.asInt.toString() : 'none'
        }

        @Get('/char')
        String character(@QueryValue Optional<Character> initial) {
            initial.map(Object::toString).orElse('none')
        }

        @Get('/chars')
        String characters(@QueryValue Optional<List<Character>> values) {
            values.map(Object::toString).orElse('none')
        }

        @Get('/bean')
        String bean(@QueryValue OptionalBean bean) {
            "$bean.name ${bean.age.map(Object::toString).orElse('none')}${bean.born.map { " $it" }.orElse('')}"
        }

        @Get('/renamed')
        String renamed(@QueryValue('max-size') Optional<Integer> maxSize) {
            maxSize.map(Object::toString).orElse('none')
        }

        @Get('/hyphenated')
        String hyphenated(@QueryValue Optional<Integer> maxSize) {
            maxSize.map(Object::toString).orElse('none')
        }
    }

    @Introspected
    static class OptionalBean {
        final String name
        final Optional<Integer> age
        final Optional<LocalDate> born
        final Optional<Character> initial

        OptionalBean(String name, Optional<Integer> age, Optional<Character> initial, @Format('dd-MM-yyyy') Optional<LocalDate> born) {
            this.name = name
            this.age = age ?: Optional.empty()
            this.initial = initial ?: Optional.empty()
            this.born = born ?: Optional.empty()
        }
    }
}
