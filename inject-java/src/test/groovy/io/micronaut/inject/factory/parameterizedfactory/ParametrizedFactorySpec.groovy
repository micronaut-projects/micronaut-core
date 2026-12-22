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
package io.micronaut.inject.factory.parameterizedfactory

import io.micronaut.context.ApplicationContext
import io.micronaut.context.exceptions.BeanInstantiationException
import spock.lang.Specification

/**
 * @author Graeme Rocher
 * @since 1.0
 */
class ParametrizedFactorySpec extends Specification  {
    void "test parametrized factory definition"() {
        given:
        ApplicationContext context = ApplicationContext.run()

        C c = context.createBean(C, Collections.singletonMap("count", 10))

        expect:
        c != null
        c.count == 10
        c.b != null

        cleanup:
        context.close()
    }

    void "test parametrized factory definition missing parameter"() {
        given:
        ApplicationContext context = ApplicationContext.run()

        when:
        context.createBean(C)

        then:
        BeanInstantiationException e = thrown()
        e.message.contains('Missing bean argument [int count] for type: io.micronaut.inject.factory.parameterizedfactory.C. Required arguments: int count')

        cleanup:
        context.close()

    }

    void "test parametrized factory definition invalid parameter"() {
        given:
        ApplicationContext context = ApplicationContext.run()

        when:
        context.createBean(C, Collections.singletonMap("count", "test"))

        then:
        BeanInstantiationException e = thrown()
        e.message.contains('Invalid bean argument [int count]. Cannot convert object [test] to required type: int')

        cleanup:
        context.close()
    }

    def "verify that parametrized bean with nullable arguments can be initialized"() {
        given:
        ApplicationContext context = ApplicationContext.run()

        when:
        D parametrizedBean = context.createBean(D)

        then:
        parametrizedBean != null

        cleanup:
        context.close()
    }

    void "test createBean passes a matching #input.getClass().simpleName to #type.simpleName as it is"() {
        given:
        ApplicationContext context = ApplicationContext.run()

        when:
        def positional = context.createBean(type, [input] as Object[])
        def named = context.createBean(type, [value: input] as Map<String, Object>)

        then:
        positional.value().is(input)
        named.value().is(input)

        cleanup:
        context.close()

        where:
        type                                      | input
        CollectionParamBeans.SetParam             | new LinkedHashSet<>([20, 1])
        CollectionParamBeans.SequencedSetParam    | new LinkedHashSet<>([20, 1])
        CollectionParamBeans.SequencedSetParam    | new LinkedHashSet<>()
        CollectionParamBeans.SortedSetParam       | new TreeSet<>([20, 1])
        CollectionParamBeans.DequeParam           | new ArrayDeque<>([20, 1])
        CollectionParamBeans.ListParam            | new LinkedList<>([20, 1])
        CollectionParamBeans.NestedListParam      | [new LinkedHashSet<>([20, 1])]
        CollectionParamBeans.MapParam             | new HashMap<>([a: 1])
        CollectionParamBeans.SortedMapParam       | new TreeMap<>([a: 1])
        CollectionParamBeans.RawMapParam          | new HashMap<>([1: 1])
        CollectionParamBeans.ObjectMapParam       | new HashMap<>([a: 1])
        CollectionParamBeans.ObjectListParam      | [1, null, "a"]
        CollectionParamBeans.PropertiesParam      | new Properties().tap { put(1, 2) }
        CollectionParamBeans.IntKeyMapParam       | new CollectionParamBeans.IntKeyMap().tap { put(1, "a") }
        CollectionParamBeans.CustomIterableParam  | new CollectionParamBeans.CustomIterable<>([20, 1])
    }

    void "test createBean converts #input for #type.simpleName"() {
        given:
        ApplicationContext context = ApplicationContext.run()

        when:
        def positional = context.createBean(type, [input] as Object[])
        def named = context.createBean(type, [value: input] as Map<String, Object>)

        then:
        positional.value() == expected
        named.value() == expected

        cleanup:
        context.close()

        where:
        type                                      | input                                || expected
        CollectionParamBeans.SetParam             | new LinkedHashSet<>(["20", "1"])     || [20, 1] as Set
        CollectionParamBeans.SequencedSetParam    | new LinkedHashSet<>(["20", "1"])     || [20, 1] as LinkedHashSet
        CollectionParamBeans.ListParam            | ["20", "1"]                          || [20, 1]
        CollectionParamBeans.ListParam            | [20, "1"]                            || [20, 1]
        CollectionParamBeans.ListParam            | [20, null, 1]                        || [20, 1]
        CollectionParamBeans.NestedListParam      | [new LinkedHashSet<>(["20", "1"])]   || [[20, 1] as Set]
        CollectionParamBeans.MapParam             | [a: "1"]                             || [a: 1]
        CollectionParamBeans.MapParam             | [1: 1]                               || ["1": 1]
        CollectionParamBeans.ObjectMapParam       | [a: 1, b: null]                      || [a: 1]
        CollectionParamBeans.IterableParam        | new CollectionParamBeans.CustomIterable<>(["20", "1"]) || [20, 1]
    }

    void "test createBean rejects mismatching elements of a collection that cannot be converted"() {
        given:
        ApplicationContext context = ApplicationContext.run()
        def input = new TreeSet<>(["20", "1"])

        when:
        context.createBean(CollectionParamBeans.SortedSetParam, [input] as Object[])

        then:
        thrown(BeanInstantiationException)

        when:
        context.createBean(CollectionParamBeans.SortedSetParam, [value: input] as Map<String, Object>)

        then:
        thrown(BeanInstantiationException)

        cleanup:
        context.close()
    }
}
