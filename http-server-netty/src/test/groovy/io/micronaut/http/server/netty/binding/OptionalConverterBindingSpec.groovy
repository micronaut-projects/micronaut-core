package io.micronaut.http.server.netty.binding

import io.micronaut.context.annotation.Requires
import io.micronaut.core.convert.ConversionContext
import io.micronaut.core.convert.ConversionService
import io.micronaut.core.convert.TypeConverter
import io.micronaut.core.type.Argument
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
        '/optional-converter?max=0'      | 'none'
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

        private final ConversionService conversionService = ConversionService.SHARED

        @Override
        Optional<Optional> convert(String object, Class<Optional> targetType, ConversionContext context) {
            if (!object.integer) {
                return Optional.of(Optional.empty())
            }
            // delegates the conversion of the number, and has no value for zero
            Integer number = conversionService.convertRequired(object, context.with(Argument.of(Integer)))
            Optional.of(number == 0 ? Optional.empty() : Optional.of(number + 1))
        }
    }
}
