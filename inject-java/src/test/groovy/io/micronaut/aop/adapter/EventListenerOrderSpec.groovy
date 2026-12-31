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
package io.micronaut.aop.adapter

import io.micronaut.annotation.processing.test.AbstractTypeElementSpec
import io.micronaut.context.ApplicationContext
import io.micronaut.core.order.Ordered

class EventListenerOrderSpec extends AbstractTypeElementSpec {

    private static final String ORDERED_30 = '@Singleton class A implements Ordered { public int getOrder() { return 30; } @EventListener void on(Ev e) { Ev.LOG.add("30"); } }'
    private static final String ANNOTATED_20 = '@Singleton @Order(20) class B { @EventListener void on(Ev e) { Ev.LOG.add("20"); } }'
    private static final String ORDERED_10 = '@Singleton class C implements Ordered { public int getOrder() { return 10; } @EventListener void on(Ev e) { Ev.LOG.add("10"); } }'
    private static final String UNORDERED = '@Singleton class D { @EventListener void on(Ev e) { Ev.LOG.add("0"); } }'
    private static final String LISTENER_15 = '@Singleton @Order(15) class E implements ApplicationEventListener<Ev> { public void onApplicationEvent(Ev e) { Ev.LOG.add("15"); } }'
    private static final String LISTENER_25 = '@Singleton class F implements ApplicationEventListener<Ev>, Ordered { public int getOrder() { return 25; } public void onApplicationEvent(Ev e) { Ev.LOG.add("25"); } }'

    void "listeners run in the order of their beans"() {
        given:
        ApplicationContext context = contextWith(sources)

        expect:
        publish(context) == ['0', '10', '15', '20', '25', '30']

        cleanup:
        context.close()

        where:
        sources << [
            [ORDERED_30, ANNOTATED_20, ORDERED_10, UNORDERED, LISTENER_15, LISTENER_25],
            [LISTENER_25, LISTENER_15, UNORDERED, ORDERED_10, ANNOTATED_20, ORDERED_30],
            [ANNOTATED_20, ORDERED_30, LISTENER_25, ORDERED_10, LISTENER_15, UNORDERED]
        ]
    }

    void "an order on the listener method wins over that of the bean"() {
        given:
        ApplicationContext context = contextWith([
            ORDERED_10,
            '@Singleton class G implements Ordered { public int getOrder() { return 40; } @EventListener @Order(5) void on(Ev e) { Ev.LOG.add("5"); } }'
        ])

        expect:
        publish(context) == ['5', '10']

        cleanup:
        context.close()
    }

    void "the Ordered interface of the bean wins over its annotation"() {
        given:
        ApplicationContext context = contextWith([
            ORDERED_10,
            '@Singleton @Order(1) class G implements Ordered { public int getOrder() { return 40; } @EventListener void on(Ev e) { Ev.LOG.add("40"); } }'
        ])

        expect:
        publish(context) == ['10', '40']

        cleanup:
        context.close()
    }

    void "the inherited order of an advised bean is used"() {
        given:
        ApplicationContext context = contextWith([
            'abstract class Base implements HasOrder { private final int order; Base(int order) { this.order = order; } public int getOrder() { return order; } } interface HasOrder extends Ordered {}',
            '@Singleton class G extends Base { G(Settings s) { super(s.order); } @EventListener @io.micronaut.aop.simple.Mutating("name") void on(Ev e) { Ev.LOG.add("40"); } }',
            '@Singleton class Settings { final int order = 40; }',
            ORDERED_10
        ])

        expect:
        publish(context) == ['10', '40']

        cleanup:
        context.close()
    }

    void "a bean that replaces the listener bean gives the order"() {
        given:
        ApplicationContext context = contextWith([
            ORDERED_10,
            '@Singleton class G implements Ordered { public int getOrder() { return 5; } @EventListener void on(Ev e) { Ev.LOG.add("replaced"); } }',
            '@Singleton @Replaces(G.class) class H extends G { @Override public int getOrder() { return 40; } @Override @EventListener void on(Ev e) { Ev.LOG.add("40"); } }'
        ])

        expect: "the listeners declared by both classes run on the replacement, in its order"
        publish(context) == ['10', '40', '40']

        cleanup:
        context.close()
    }

    void "only the listener of an ordered bean is ordered"() {
        given:
        ApplicationContext context = contextWith([ORDERED_10, UNORDERED])

        when:
        def listeners = context.getBeansOfType(io.micronaut.context.event.ApplicationEventListener).findAll { it.class.name.startsWith('test.') }

        then:
        listeners.findAll { it instanceof Ordered }*.order == [10]
        listeners.size() == 2
        context.getBeansOfType(Ordered).findAll { it.class.name.contains('$ApplicationEventListener$') }.empty

        cleanup:
        context.close()
    }

    private ApplicationContext contextWith(List<String> sources) {
        buildContext('''
package test;

import io.micronaut.context.annotation.Replaces;
import io.micronaut.context.event.ApplicationEventListener;
import io.micronaut.core.annotation.Order;
import io.micronaut.core.order.Ordered;
import io.micronaut.runtime.event.annotation.EventListener;
import jakarta.inject.Singleton;
import java.util.ArrayList;
import java.util.List;

class Ev {
    static final List<String> LOG = new ArrayList<>();
}
''' + sources.join('\n'))
    }

    private static List<String> publish(ApplicationContext context) {
        Class<?> eventType = context.classLoader.loadClass('test.Ev')
        def constructor = eventType.getDeclaredConstructor()
        constructor.accessible = true
        def log = eventType.getDeclaredField('LOG')
        log.accessible = true
        context.getEventPublisher(eventType).publishEvent(constructor.newInstance())
        return log.get(null) as List<String>
    }
}
