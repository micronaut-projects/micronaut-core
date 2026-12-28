package io.micronaut.http.server.netty.binding

import io.micronaut.context.annotation.Requires
import io.micronaut.core.convert.ConversionContext
import io.micronaut.core.convert.TypeConverter
import io.micronaut.http.HttpRequest
import io.micronaut.http.MediaType
import io.micronaut.http.annotation.Controller
import io.micronaut.http.annotation.Get
import io.micronaut.http.annotation.QueryValue
import io.micronaut.http.server.netty.AbstractMicronautSpec
import jakarta.inject.Singleton

class OptionalConverterBindingSpec extends AbstractMicronautSpec {

    void "test a registered converter to Optional decides the value for #uri"() {
        expect:
        httpClient.toBlocking().retrieve(HttpRequest.GET(uri), String) == result

        where:
        uri                              | result
        '/optional-converter?max=20'     | '21'
        '/optional-converter?max=nobody' | 'none'
        '/optional-converter'            | 'none'
    }

    @Requires(property = 'spec.name', value = 'OptionalConverterBindingSpec')
    @Controller(value = '/optional-converter', produces = MediaType.TEXT_PLAIN)
    static class OptionalConverterController {

        @Get
        String index(@QueryValue Optional<Integer> max) {
            max.map(Object::toString).orElse('none')
        }
    }

    @Requires(property = 'spec.name', value = 'OptionalConverterBindingSpec')
    @Singleton
    static class NextNumberConverter implements TypeConverter<String, Optional> {

        @Override
        Optional<Optional> convert(String object, Class<Optional> targetType, ConversionContext context) {
            Optional.of(object.integer ? Optional.of(object.toInteger() + 1) : Optional.empty())
        }
    }
}
