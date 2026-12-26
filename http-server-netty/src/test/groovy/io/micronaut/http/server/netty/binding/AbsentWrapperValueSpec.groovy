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
package io.micronaut.http.server.netty.binding

import io.micronaut.context.annotation.Requires
import io.micronaut.core.annotation.AnnotationMetadata
import io.micronaut.core.annotation.Nullable
import io.micronaut.core.bind.ArgumentBinder
import io.micronaut.core.convert.ArgumentConversionContext
import io.micronaut.core.convert.ConversionContext
import io.micronaut.core.convert.DefaultMutableConversionService
import io.micronaut.core.convert.TypeConverter
import io.micronaut.core.type.Argument
import io.micronaut.http.HttpAttributes
import io.micronaut.http.HttpRequest
import io.micronaut.http.HttpStatus
import io.micronaut.http.MediaType
import io.micronaut.http.annotation.Body
import io.micronaut.http.annotation.Consumes
import io.micronaut.http.annotation.Controller
import io.micronaut.http.annotation.CookieValue
import io.micronaut.http.annotation.Get
import io.micronaut.http.annotation.Header
import io.micronaut.http.annotation.Part
import io.micronaut.http.annotation.Post
import io.micronaut.http.annotation.QueryValue
import io.micronaut.http.bind.binders.DefaultBodyAnnotationBinder
import io.micronaut.http.bind.binders.PathVariableAnnotationBinder
import io.micronaut.http.bind.binders.QueryValueArgumentBinder
import io.micronaut.http.client.exceptions.HttpClientResponseException
import io.micronaut.http.cookie.Cookie
import io.micronaut.http.form.FormData
import io.micronaut.http.server.netty.AbstractMicronautSpec
import io.micronaut.http.uri.UriMatchTemplate
import jakarta.inject.Singleton
import spock.lang.Unroll

import java.lang.reflect.InvocationHandler
import java.lang.reflect.Method
import java.lang.reflect.Modifier
import java.lang.reflect.Proxy
import java.util.function.Function

class AbsentWrapperValueSpec extends AbstractMicronautSpec {

    @Unroll
    void "an optional number is #expected for #uri with the headers #headers"() {
        expect:
        httpClient.toBlocking().retrieve(HttpRequest.GET("/absent-wrapper$uri").headers(headers)) == expected

        where:
        uri            | headers        | expected
        '/int?max=20'  | [:]            | 'OptionalInt[20]'
        '/int'         | [:]            | 'OptionalInt.empty'
        '/long?max=20' | [:]            | 'OptionalLong[20]'
        '/long'        | [:]            | 'OptionalLong.empty'
        '/header'      | ['X-Max': '3'] | 'OptionalInt[3]'
        '/header'      | [:]            | 'OptionalInt.empty'
        '/cookie'      | [:]            | 'OptionalInt.empty'
        '/unannotated' | [:]            | 'OptionalInt.empty'
        '/nullable'    | [:]            | 'null'
    }

    void "a value which is required is still an error when it is absent"() {
        when:
        httpClient.toBlocking().retrieve('/absent-wrapper/required')

        then:
        def e = thrown(HttpClientResponseException)
        e.status == HttpStatus.BAD_REQUEST
    }

    @Unroll
    void "a wrapper without a converter for the value is empty only if there is no #source"() {
        when: 'there is no value'
        def body = httpClient.toBlocking().retrieve(absent)

        then:
        body == 'Box[value=null]'

        when: 'there is one, which cannot be converted'
        httpClient.toBlocking().retrieve(present)

        then:
        def e = thrown(HttpClientResponseException)
        e.status == HttpStatus.BAD_REQUEST

        where:
        source             | absent                    | present
        'query value'      | query('/box')             | query('/box?max=20')
        'unnamed value'    | query('/box-unannotated') | query('/box-unannotated?max=20')
        'header'           | query('/box-header')      | query('/box-header').header('X-Max', '20')
        'cookie'           | query('/box-cookie')      | query('/box-cookie').cookie(Cookie.of('max', '20'))
        'text body'        | text('')                  | text('20')
        'JSON property'    | json([other: 1])          | json([max: 20])
        'form field'       | form([other: '1'])        | form([max: '20'])
        'part'             | part([other: '1'])        | part([max: '20'])
        'part of FormData' | formData([other: '1'])    | formData([max: '20'])
    }

    @Unroll
    void "a default which cannot be converted to a wrapper is an error for #uri"() {
        when:
        httpClient.toBlocking().retrieve(query(uri))

        then:
        def e = thrown(HttpClientResponseException)
        e.status == HttpStatus.BAD_REQUEST

        where:
        uri << ['/box-default', '/box-header-default']
    }

    void "an introspected wrapper is bound from the property which has the name of the parameter"() {
        expect:
        httpClient.toBlocking().retrieve(query('/box-same-name?value=20')) == 'IntrospectedBox[value=20, unit=null]'
        httpClient.toBlocking().retrieve(query('/box-same-name?value=20&unit=m')) == 'IntrospectedBox[value=20, unit=m]'
        httpClient.toBlocking().retrieve(query('/box-same-name')) == 'IntrospectedBox[value=null, unit=null]'
    }

    @Unroll
    void "an exploded wrapper is bound from its own properties by #uri"() {
        expect:
        httpClient.toBlocking().retrieve(query(uri)) == expected

        where:
        uri                      | expected
        '/box-exploded?value=20' | 'Box[value=20]'
        '/box-exploded'          | 'Box[value=null]'
    }

    @Unroll
    void "an introspected wrapper is #expected for #uri"() {
        when:
        def result
        try {
            result = httpClient.toBlocking().retrieve(query(uri))
        } catch (HttpClientResponseException e) {
            result = e.status.name()
        }

        then:
        result == expected

        where:
        uri                          | expected
        '/box-introspected'          | 'IntrospectedBox[value=null, unit=null]'
        '/box-introspected?value=20' | 'IntrospectedBox[value=20, unit=null]'
        '/box-introspected?max=20'   | 'BAD_REQUEST'
        '/box-introspected?value=-1' | 'BAD_REQUEST'
        '/box-introspected?value=a'  | 'BAD_REQUEST'
    }

    @Unroll
    void "the default body binder has #errors errors for the body #body"() {
        given: 'a wrapper which nothing can be converted to'
        def context = ConversionContext.of(Argument.of(Box))
        def request = body == null ? HttpRequest.POST('/', null) : HttpRequest.POST('/', body)

        when:
        def result = new DefaultBodyAnnotationBinder<Box>(new DefaultMutableConversionService()).bindFullBody(context, request)

        then:
        result.value.empty
        result.conversionErrors.size() == errors

        where:
        body     | errors
        null     | 0
        [:]      | 1
        [max: 1] | 1
    }

    @Unroll
    void "a #type.simpleName which overrides the conversion converts the exploded values #values"() {
        given:
        def request = query('/any')
        values.each { name, value -> request.parameters.add(name, value) }
        def template = UriMatchTemplate.of('/absent-wrapper/any{?max*}')
        request.setAttribute(HttpAttributes.ROUTE_MATCH, template.match('/absent-wrapper/any').get())

        when:
        def result = binder.bind(ConversionContext.of(Argument.of(argumentType, 'max')), request)

        then:
        result.value.get() == expected

        where:
        [binder, target] << [
            [new CustomQueryBinder(), new CustomPathBinder()],
            [[Box, [max: '20'], new Box('custom [max:[20]]')],
             [Box, [:], new Box('custom [:]')],
             [String, [max: '20'], 'custom [max:[20]]'],
             [String, [:], 'custom [:]']]
        ].combinations()
        type = binder.getClass()
        argumentType = target[0]
        values = target[1]
        expected = target[2]
    }

    @Unroll
    void "#type.simpleName gives the exploded values #values to a converter from their own map type"() {
        given:
        def conversionService = new DefaultMutableConversionService()
        conversionService.addConverter(LinkedHashMap, Box, { LinkedHashMap map -> map.isEmpty() ? new Box('default') : new Box(map.toString()) } as Function)
        def binder = type.newInstance(conversionService)
        def request = query('/any')
        values.each { name, value -> request.parameters.add(name, value) }
        def template = UriMatchTemplate.of('/absent-wrapper/any{?max*}')
        request.setAttribute(HttpAttributes.ROUTE_MATCH, template.match('/absent-wrapper/any').get())

        when:
        def result = binder.bind(ConversionContext.of(Argument.of(Box, 'max')), request)

        then:
        result.value.get() == expected
        result.conversionErrors.isEmpty()

        where:
        [type, values, expected] << [
            [QueryValueArgumentBinder, PathVariableAnnotationBinder],
            [[[:], new Box('default')], [[max: '20'], new Box('[max:[20]]')]]
        ].combinations().collect { [it[0], *it[1]] }
    }

    @Unroll
    void "#type.simpleName reports exploded values which no converter accepts, but not their absence: #values"() {
        given:
        def binder = type.newInstance(new DefaultMutableConversionService())
        def request = query('/any')
        values.each { name, value -> request.parameters.add(name, value) }
        def template = UriMatchTemplate.of('/absent-wrapper/any{?max*}')
        request.setAttribute(HttpAttributes.ROUTE_MATCH, template.match('/absent-wrapper/any').get())
        def context = ConversionContext.of(Argument.of(Box, 'max'))

        when:
        def result = binder.bind(context, request)

        then:
        result.value.empty
        result.conversionErrors.size() == errors
        context.size() == errors
        context.hasErrors() == (errors > 0)

        where:
        [type, values, errors] << [
            [QueryValueArgumentBinder, PathVariableAnnotationBinder],
            [[[:], 0], [[max: '20'], 1]]
        ].combinations().collect { [it[0], *it[1]] }
    }

    @Unroll
    void "a converter finds the annotations of a parent context with the exploded values #values"() {
        given:
        def annotations = applicationContext.getBeanDefinition(AbsentWrapperController).annotationMetadata
        def context = ConversionContext.of(Argument.of(Object, 'parent', annotations)).with(Argument.of(Box, 'max'))

        when:
        def seen = contextSeenByConverter(values, context)

        then:
        seen.synthesize(Controller).value() == '/absent-wrapper'
        seen.synthesizeAll().any { it instanceof Controller }
        seen.synthesizeDeclared().any { it instanceof Controller }

        where:
        values << [[:], [max: '20']]
    }

    void "the context of absent exploded values leaves everything to the original one"() {
        given:
        def argument = Argument.of(Box, 'max')
        def calls = [] as Set<String>
        def defaults = [
            (Argument)          : argument,
            (AnnotationMetadata): AnnotationMetadata.EMPTY_METADATA,
            (Optional)          : Optional.empty(),
            (Map)               : [:],
            (Iterator)          : Collections.emptyIterator(),
            (boolean)           : false
        ]
        def original = Proxy.newProxyInstance(getClass().classLoader, [ArgumentConversionContext] as Class[], { proxy, method, args ->
            calls << signature(method)
            defaults[method.returnType]
        } as InvocationHandler) as ArgumentConversionContext
        def seen = contextSeenByConverter([:], original)
        def arguments = [
            (Class)             : Controller,
            (String)            : 'name',
            (Argument)          : argument,
            (AnnotationMetadata): AnnotationMetadata.EMPTY_METADATA,
            (Exception)         : new Exception(),
            (Object)            : 'value'
        ]
        def methods = ArgumentConversionContext.methods.findAll {
            !Modifier.isStatic(it.modifiers) && it.declaringClass != Iterable
        }

        when:
        def notForwarded = methods.findAll { method ->
            calls.clear()
            method.invoke(seen, method.parameterTypes.collect { arguments[it] } as Object[])
            !calls.contains(signature(method))
        }

        then:
        !methods.empty
        notForwarded.empty
    }

    private static contextSeenByConverter(Map<String, String> values, ArgumentConversionContext<?> context) {
        def seen = null
        def conversionService = new DefaultMutableConversionService()
        conversionService.addConverter(Map, Box, { value, type, converterContext ->
            seen = converterContext
            Optional.empty()
        } as TypeConverter)
        def request = query('/any')
        values.each { name, value -> request.parameters.add(name, value) }
        request.setAttribute(HttpAttributes.ROUTE_MATCH, UriMatchTemplate.of('/absent-wrapper/any{?max*}').match('/absent-wrapper/any').get())
        new QueryValueArgumentBinder<Object>(conversionService).bind(context, request)
        assert seen != null
        return seen
    }

    private static String signature(Method method) {
        "$method.name${method.parameterTypes*.name}"
    }

    private static custom(Object value, ArgumentConversionContext<?> context) {
        def text = "custom $value".toString()
        def converted = Optional.of(context.argument.type == Box ? new Box(text) : text)
        return { converted } as ArgumentBinder.BindingResult
    }

    private static query(String uri) {
        HttpRequest.GET("/absent-wrapper$uri")
    }

    private static text(String body) {
        HttpRequest.POST('/absent-wrapper/box-text', body).contentType(MediaType.TEXT_PLAIN_TYPE)
    }

    private static json(Map<String, ?> body) {
        HttpRequest.POST('/absent-wrapper/box-json', body)
    }

    private static form(Map<String, ?> body) {
        HttpRequest.POST('/absent-wrapper/box-form', body).contentType(MediaType.APPLICATION_FORM_URLENCODED_TYPE)
    }

    private static part(Map<String, ?> body) {
        HttpRequest.POST('/absent-wrapper/box-part', body).contentType(MediaType.APPLICATION_FORM_URLENCODED_TYPE)
    }

    private static formData(Map<String, ?> body) {
        HttpRequest.POST('/absent-wrapper/box-form-data', body).contentType(MediaType.APPLICATION_FORM_URLENCODED_TYPE)
    }

    static class CustomQueryBinder extends QueryValueArgumentBinder<Object> {

        CustomQueryBinder() {
            super(new DefaultMutableConversionService())
        }

        @Override
        protected ArgumentBinder.BindingResult<Object> doConvert(Object value, ArgumentConversionContext<Object> context) {
            custom(value, context)
        }
    }

    static class CustomPathBinder extends PathVariableAnnotationBinder<Object> {

        CustomPathBinder() {
            super(new DefaultMutableConversionService())
        }

        @Override
        protected ArgumentBinder.BindingResult<Object> doConvert(Object value, ArgumentConversionContext<Object> context) {
            custom(value, context)
        }
    }

    @Singleton
    @Requires(property = 'spec.name', value = 'AbsentWrapperValueSpec')
    static class EmptyBoxConverter implements TypeConverter<Optional, Box> {

        @Override
        Optional<Box> convert(Optional object, Class<Box> targetType, ConversionContext context) {
            object.present ? Optional.empty() : Optional.of(new Box(null))
        }
    }

    @Singleton
    @Requires(property = 'spec.name', value = 'AbsentWrapperValueSpec')
    static class EmptyIntrospectedBoxConverter implements TypeConverter<Optional, IntrospectedBox> {

        @Override
        Optional<IntrospectedBox> convert(Optional object, Class<IntrospectedBox> targetType, ConversionContext context) {
            object.present ? Optional.empty() : Optional.of(new IntrospectedBox(null, null))
        }
    }

    @Requires(property = 'spec.name', value = 'AbsentWrapperValueSpec')
    @Controller('/absent-wrapper')
    static class AbsentWrapperController {

        @Get('/int')
        String ofInt(@QueryValue OptionalInt max) {
            max.toString()
        }

        @Get('/long')
        String ofLong(@QueryValue OptionalLong max) {
            max.toString()
        }

        @Get('/header')
        String header(@Header('X-Max') OptionalInt max) {
            max.toString()
        }

        @Get('/cookie')
        String cookie(@CookieValue('max') OptionalInt max) {
            max.toString()
        }

        @Get('/unannotated')
        String unannotated(OptionalInt max) {
            max.toString()
        }

        @Get('/nullable')
        String nullable(@Nullable @QueryValue OptionalInt max) {
            String.valueOf((Object) max)
        }

        @Get('/box')
        String box(@QueryValue Box<Integer> max) {
            max.toString()
        }

        @Get('/box-exploded{?max*}')
        String boxExploded(@QueryValue Box<Integer> max) {
            max.toString()
        }

        @Get('/box-unannotated')
        String boxUnannotated(Box<Integer> max) {
            max.toString()
        }

        @Get('/box-introspected')
        String boxIntrospected(@QueryValue IntrospectedBox max) {
            max.toString()
        }

        @Get('/box-same-name')
        String boxSameName(@QueryValue IntrospectedBox value) {
            value.toString()
        }

        @Get('/box-default')
        String boxDefault(@QueryValue(defaultValue = '20') Box<Integer> max) {
            max.toString()
        }

        @Get('/box-header-default')
        String boxHeaderDefault(@Header(name = 'X-Max', defaultValue = '20') Box<Integer> max) {
            max.toString()
        }

        @Get('/box-header')
        String boxHeader(@Header('X-Max') Box<Integer> max) {
            max.toString()
        }

        @Get('/box-cookie')
        String boxCookie(@CookieValue('max') Box<Integer> max) {
            max.toString()
        }

        @Post('/box-text')
        @Consumes(MediaType.TEXT_PLAIN)
        String boxText(@Body Box<Integer> max) {
            max.toString()
        }

        @Post('/box-json')
        String boxJson(@Body('max') Box<Integer> max) {
            max.toString()
        }

        @Post('/box-form')
        @Consumes(MediaType.APPLICATION_FORM_URLENCODED)
        String boxForm(@Body('max') Box<Integer> max) {
            max.toString()
        }

        @Post('/box-part')
        @Consumes(MediaType.APPLICATION_FORM_URLENCODED)
        String boxPart(@Part('max') Box<Integer> max) {
            max.toString()
        }

        @Post('/box-form-data')
        @Consumes(MediaType.APPLICATION_FORM_URLENCODED)
        String boxFormData(FormData form, @Part('max') Box<Integer> max) {
            max.toString()
        }

        @Get('/required')
        String required(@QueryValue Integer max) {
            max.toString()
        }
    }
}
