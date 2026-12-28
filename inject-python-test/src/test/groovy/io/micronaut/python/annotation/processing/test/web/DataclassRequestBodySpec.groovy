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
package io.micronaut.python.annotation.processing.test.web

import io.micronaut.context.python.PooledValueCoercible
import io.micronaut.context.python.PythonCoercion
import io.micronaut.context.python.PythonInvocation
import io.micronaut.context.python.PythonPool
import io.micronaut.context.python.ValueCoercible
import io.micronaut.http.HttpRequest
import io.micronaut.http.client.HttpClient
import io.micronaut.python.annotation.processing.test.AbstractPythonTypeElementSpec
import io.micronaut.runtime.server.EmbeddedServer
import org.graalvm.polyglot.Context
import org.graalvm.polyglot.Value
import spock.util.concurrent.PollingConditions

import java.util.concurrent.CompletionStage
import java.util.concurrent.TimeUnit

/**
 * A {@code @Serdeable @dataclass} request body is a dataclass instance in the route and in the
 * services the route passes it to: {@code dataclasses.is_dataclass} and {@code asdict} work on it
 * and a missing optional field is {@code None}.
 */
class DataclassRequestBodySpec extends AbstractPythonTypeElementSpec {

    void "test a dataclass request body is a dataclass instance in the route and in a service"() {
        given:
        def context = buildContext('''
import dataclasses
import enum
from dataclasses import dataclass, field
from typing import Annotated

from jakarta.inject import Singleton
from micronaut.http.annotation import Body, Controller, Post
from micronaut.serde.annotation import Serdeable


class ReadingStatus(enum.Enum):
    WANT_TO_READ = "WANT_TO_READ"
    READING = "READING"


@Serdeable
@dataclass
class BookRequest:
    name: str
    count: int
    note: str | None = None
    status: ReadingStatus = ReadingStatus.WANT_TO_READ
    tags: list[str] = field(default_factory=list)


def describe(where: str, body) -> str:
    data = dataclasses.asdict(body)
    return "|".join([
        where,
        type(body).__name__,
        str(dataclasses.is_dataclass(body)),
        str(isinstance(body, BookRequest)),
        type(body.note).__name__,
        str(body.note is None),
        str(data["note"] is None),
        data["name"],
        str(data["count"]),
        data["status"].name,
        ",".join(data["tags"]),
        str(dataclasses.replace(body, count=9).count),
    ])


@Singleton
class BookService:
    def describe(self, body: BookRequest) -> str:
        return describe("service", body)


@Controller("/dataclass-body")
class BookController:
    def __init__(self, service: BookService):
        self.service = service

    @Post("/route")
    def route(self, body: Annotated[BookRequest, Body]) -> str:
        return describe("route", body)

    @Post("/service")
    def service_call(self, body: Annotated[BookRequest, Body]) -> str:
        return self.service.describe(body)
''', true)

        def embeddedServer = context.getBean(EmbeddedServer)
        embeddedServer.start()
        def client = context.createBean(HttpClient, embeddedServer.URL).toBlocking()

        expect:
        client.retrieve(HttpRequest.POST("/dataclass-body/route", '{"name":"x","count":1,"tags":["a","b"]}')) ==
            "route|BookRequest|True|True|NoneType|True|True|x|1|WANT_TO_READ|a,b|9"
        client.retrieve(HttpRequest.POST("/dataclass-body/service", '{"name":"y","count":2}')) ==
            "service|BookRequest|True|True|NoneType|True|True|y|2|WANT_TO_READ||9"

        cleanup:
        embeddedServer?.stop()
        context?.close()
    }

    void "test the attributes a Python method assigns on a dataclass argument reach the Java getters"() {
        given:
        def context = buildContext('''
import dataclasses
from dataclasses import dataclass, field

from jakarta.inject import Singleton
from micronaut.serde.annotation import Serdeable


@Serdeable
@dataclass
class Order:
    name: str
    count: int
    note: str | None = None
    tags: list[str] = field(default_factory=list)


@Singleton
class OrderService:
    def update(self, order: Order) -> str:
        before = f"{type(order).__name__}|{dataclasses.is_dataclass(order)}|{type(order.note).__name__}|{order.count}"
        order.count += 1
        order.note = None if order.note else "seen"
        order.tags.append("updated")
        return before
''')
        def orderClass = context.classLoader.loadClass("python.Order")
        def order = orderClass.constructors.find { it.parameterCount == 4 }.newInstance("x", 1, null, ["a"])
        def service = context.getBean(context.classLoader.loadClass("python.OrderService"))

        expect: "the method receives the dataclass and its changes are visible through the Java getters"
        service.update(order) == "Order|True|NoneType|1"
        order.count == 2
        order.note == "seen"
        order.tags == ["a", "updated"]

        and: "a second call sees the state the first one left, and an attribute set to None is null in Java"
        service.update(order) == "Order|True|str|2"
        order.count == 3
        order.note == null
        order.tags == ["a", "updated", "updated"]

        cleanup:
        context?.close()
    }

    private static final String ORDER = """
import asyncio
import dataclasses
from dataclasses import dataclass, field

from jakarta.inject import Singleton
from micronaut.context.python.scope import ContextPooled
from micronaut.serde.annotation import Serdeable


@Serdeable
@dataclass
class Order:
    name: str
    count: int
    note: str | None = None
    tags: list[str] = field(default_factory=list)


@Serdeable
@dataclass
class Fragile:
    name: str
    count: int = 0

    def __getattribute__(self, item):
        if item == "count" and object.__getattribute__(self, "__dict__").get("armed"):
            raise RuntimeError("count is unreadable")
        return object.__getattribute__(self, item)


@Serdeable
@dataclass(frozen=True)
class Receipt:
    name: str
    note: str | None = None


@Singleton
class OrderService:
    async def update_later(self, order: Order) -> str:
        await asyncio.sleep(0.01)
        order.count += 10
        order.note = "late"
        return "done"

    async def clear_note_later(self, order: Order) -> str:
        await asyncio.sleep(0)
        seen = order.note
        # bypasses the hand-over hook: only the write-back when the coroutine completes reaches the field
        object.__setattr__(order, 'note', None)
        return f"cleared {seen}"

    def pair(self, order: Order, fragile: Fragile) -> str:
        return "paired"

    def arm(self, fragile: Fragile, order: Order) -> str:
        # bypasses the hand-over hook: only the write-back after the failing one reaches the field
        object.__setattr__(order, 'count', order.count + 1)
        fragile.armed = True
        return "armed"

    def annotate(self, order: Order, note: str) -> str:
        order.note = note
        return note

    def same(self, first: Order, second: Order) -> str:
        first.count += 1
        return f"{first is second}|{second.count}"

    def through_attributes(self, order: Order) -> str:
        order.count = order.count + 1
        return f"{type(order) is Order}|{order.name}|{'__micronaut_value_coercible_host__' in vars(order)}"

    def accessors(self, order: Order) -> str:
        return f"{hasattr(order, 'getName')}|{hasattr(order, 'setCount')}|{hasattr(Order, 'getName')}"

    def echo(self, order: Order) -> Order:
        return order

    def touch(self, order) -> str:
        order.count = 5
        return str(type(order) is Order)

    def describe(self, receipt: Receipt) -> str:
        return f"{dataclasses.asdict(receipt)}|{type(receipt.note).__name__}"


@ContextPooled
class PooledOrderService:
    def update(self, order: Order) -> str:
        order.count += 1
        order.note = "pooled"
        return type(order).__name__

    async def update_later(self, order: Order) -> str:
        await asyncio.sleep(0.01)
        order.count += 100
        return "done"

    def touch(self, order) -> str:
        order.count = 7
        return str(type(order) is Order)

    def make(self, name: str) -> Order:
        return Order(name, 1)

    def accessors(self, order: Order) -> str:
        return f"{hasattr(order, 'getName')}|{hasattr(order, 'setCount')}"

    def describe(self, receipt: Receipt) -> str:
        return f"{dataclasses.asdict(receipt)}|{type(receipt.note).__name__}"
"""

    private static final String DRIVE_COROUTINE = """
def drive_coroutine(coroutine):
    try:
        while True:
            coroutine.send(None)
    except StopIteration as stop:
        return stop.value
"""

    private static Object newOrder(context, String name, int count) {
        def orderClass = context.classLoader.loadClass("python.Order")
        return orderClass.constructors.find { it.parameterCount == 4 }.newInstance(name, count, null, [])
    }

    void "test an async def method that assigns attributes after an await reaches the Java getters once its coroutine completes"() {
        given:
        def context = buildContext(ORDER)
        def order = newOrder(context, "x", 1)
        def service = context.getBean(context.classLoader.loadClass("python.OrderService"))

        when:
        CompletionStage<String> stage = service.update_later(order)

        then:
        stage.toCompletableFuture().get(10, TimeUnit.SECONDS) == "done"
        order.count == 11
        order.note == "late"

        cleanup:
        context?.close()
    }

    void "test a pooled method running in the context of a dataclass argument writes its attributes back"() {
        given: "a pool of one context, which creates the order and then runs the pooled bean"
        def context = buildContext(ORDER, false, ["micronaut.python.pool.size": 1])
        def service = context.getBean(context.classLoader.loadClass("python.PooledOrderService"))
        def order = service.make("x")
        Context home = ((ValueCoercible) order).asPolyglotValue().context

        expect:
        context.getBean(PythonPool).withContext { Context pooledContext -> pooledContext == home }
        service.update(order) == "Order"
        order.count == 2
        order.note == "pooled"

        when: "an async def of the pooled bean assigns an attribute after an await"
        CompletionStage<String> stage = service.update_later(order)

        then:
        stage.toCompletableFuture().get(10, TimeUnit.SECONDS) == "done"
        order.count == 102

        cleanup:
        context?.close()
    }

    void "test the same dataclass passed twice from another context is one object in the method"() {
        given:
        def context = buildContext(ORDER, false, ["micronaut.python.pool.size": 1])
        def pooled = context.getBean(context.classLoader.loadClass("python.PooledOrderService"))
        def service = context.getBean(context.classLoader.loadClass("python.OrderService"))
        def order = pooled.make("x")

        expect: "the order belongs to a pooled context, not to the context of the singleton"
        ((ValueCoercible) order).asPolyglotValue().context != ((ValueCoercible) service).asPolyglotValue().context

        and: "both arguments are the one copy, so an assignment through one is seen through the other"
        service.same(order, order) == "True|2"

        and: "the assignment on the copy reaches the wrapper, as on a copy handed over from a Java collection"
        order.count == 2

        cleanup:
        context?.close()
    }

    void "test a dataclass argument is handed over as the elements of a Java collection are, without JavaBean accessor aliases"() {
        given:
        def context = buildContext(ORDER, false, ["micronaut.python.pool.size": 1])
        def service = context.getBean(context.classLoader.loadClass("python.OrderService"))
        def pooled = context.getBean(context.classLoader.loadClass("python.PooledOrderService"))
        def order = newOrder(context, "x", 1)

        expect: "an attribute assigned on the object reaches the wrapper, and the object keeps its own attributes only"
        service.through_attributes(order) == "True|x|False"
        order.count == 2

        and: "a class whose objects are only ever passed as arguments gets no JavaBean accessor aliases"
        service.accessors(order) == "False|False|False"

        and: "the object passed back to Java is the wrapper it was handed over from"
        service.echo(order).is(order)

        and: "a pooled method of another context receives a copy whose assignments reach the wrapper"
        ((ValueCoercible) order).asPolyglotValue().context != context.getBean(PythonPool).withContext { Context pooledContext -> pooledContext }
        pooled.update(order) == "Order"
        order.count == 3
        order.note == "pooled"

        and: "the copy gets no JavaBean accessor aliases either"
        pooled.accessors(order) == "False|False"

        and: "the object is still the wrapper's own once passed back"
        service.echo(order).is(order)

        cleanup:
        context?.close()
    }

    void "test a wrapper generated without property names is still passed as the wrapper and its fields stay in sync"() {
        given: "a wrapper as the previous processor generated it: no micronautValueCoerciblePropertyNames"
        def context = buildContext(ORDER)
        def service = context.getBean(context.classLoader.loadClass("python.OrderService"))
        def wrapper = new PreviousProcessorWrapper(((ValueCoercible) newOrder(context, "x", 1)).asPolyglotValue())

        when: "the bridge passes it to the Python method"
        def result = PythonInvocation.invokePythonMethod(((ValueCoercible) service).asPolyglotValue(), "touch", [wrapper] as Object[])

        then: "the method received the wrapper, whose assignment updated the field"
        result.asString() == "False"
        wrapper.count == 5

        cleanup:
        context?.close()
    }

    void "test a pooled call in the context of a wrapper generated without property names passes the wrapper"() {
        given: "a pool of one context, which creates the order and then runs the pooled bean"
        def context = buildContext(ORDER, false, ["micronaut.python.pool.size": 1])
        def pooled = context.getBean(context.classLoader.loadClass("python.PooledOrderService"))
        def wrapper = new PreviousProcessorWrapper(((ValueCoercible) pooled.make("x")).asPolyglotValue())

        expect: "the pooled method runs in the context of the wrapper"
        context.getBean(PythonPool).withContext { Context pooledContext -> pooledContext == wrapper.asPolyglotValue().context }

        and: "it received the wrapper, whose assignment updated the field"
        pooled.touch(wrapper) == "False"
        wrapper.count == 7

        cleanup:
        context?.close()
    }

    void "test an async def that restores an attribute another call set while it was suspended writes it back"() {
        given: "an order whose note starts as None"
        def context = buildContext(ORDER)
        def order = newOrder(context, "x", 1)
        Value service = ((ValueCoercible) context.getBean(context.classLoader.loadClass("python.OrderService"))).asPolyglotValue()

        when: "an async def that clears the note is called, and another call sets the note before its coroutine runs"
        Value coroutine = PythonInvocation.invokePythonMethod(service, "clear_note_later", [order] as Object[])
        PythonInvocation.invokePythonMethod(service, "annotate", [order, "set"] as Object[])

        then: "the other call wrote its note back"
        order.note == "set"

        when: "the coroutine runs (stepped here, without an event loop), seeing the note the other call set and setting it back to None"
        service.context.getBindings("python").putMember("pending_clear", coroutine)
        service.context.eval("python", DRIVE_COROUTINE)
        String cleared = service.context.eval("python", "drive_coroutine(pending_clear)").asString()

        then: "the field follows the last assignment, not the value the async def saw when it was called"
        cleared == "cleared set"
        order.note == null

        cleanup:
        context?.close()
    }

    void "test closing an unstarted async def releases the write-back state of its arguments"() {
        given:
        def context = buildContext(ORDER)
        def order = newOrder(context, "x", 1)
        Value service = ((ValueCoercible) context.getBean(context.classLoader.loadClass("python.OrderService"))).asPolyglotValue()

        when: "an async def is called and its coroutine is closed before its first step"
        Value coroutine = PythonInvocation.invokePythonMethod(service, "clear_note_later", [order] as Object[])

        then:
        inFlight(order)

        when:
        coroutine.invokeMember("close")
        coroutine = null

        then: "nothing keeps the state of the abandoned call"
        new PollingConditions(timeout: 30, delay: 0.2).eventually {
            collectGarbage(service.context)
            assert !inFlight(order)
        }

        cleanup:
        context?.close()
    }

    void "test a call whose later argument cannot be read releases the arguments it already received"() {
        given: "a second argument whose count raises when it is read"
        def context = buildContext(ORDER)
        def order = newOrder(context, "x", 1)
        def fragile = newFragile(context)
        ((ValueCoercible) fragile).asPolyglotValue().putMember("armed", true)
        Value service = ((ValueCoercible) context.getBean(context.classLoader.loadClass("python.OrderService"))).asPolyglotValue()

        when:
        PythonInvocation.invokePythonMethod(service, "pair", [order, fragile] as Object[])

        then:
        thrown(RuntimeException)
        !inFlight(order)
        !inFlight(fragile)

        cleanup:
        context?.close()
    }

    void "test a call whose write-back fails for one argument writes back and releases the others"() {
        given:
        def context = buildContext(ORDER)
        def order = newOrder(context, "x", 1)
        def fragile = newFragile(context)
        Value service = ((ValueCoercible) context.getBean(context.classLoader.loadClass("python.OrderService"))).asPolyglotValue()

        when: "the method makes the count of its first argument unreadable"
        PythonInvocation.invokePythonMethod(service, "arm", [fragile, order] as Object[])

        then:
        thrown(RuntimeException)
        order.count == 2
        !inFlight(order)
        !inFlight(fragile)

        cleanup:
        context?.close()
    }

    private static Object newFragile(context) {
        return context.classLoader.loadClass("python.Fragile").constructors.find { it.parameterCount == 2 }.newInstance("f", 0)
    }

    private static void collectGarbage(Context context) {
        context.eval("python", "__import__('gc').collect()")
        System.gc()
    }

    private static boolean inFlight(Object wrapper) {
        def method = Class.forName("io.micronaut.context.python.PythonObjectArguments").getDeclaredMethod("isInFlight", Object)
        method.accessible = true
        return method.invoke(null, wrapper)
    }

    void "test a frozen dataclass reconstructed in another context has None for a null field"() {
        given:
        def context = buildContext(ORDER, false, ["micronaut.python.pool.size": 1])
        def receiptClass = context.classLoader.loadClass("python.Receipt")
        def receipt = receiptClass.constructors.find { it.parameterCount == 2 }.newInstance("r", null)
        def pooled = context.getBean(context.classLoader.loadClass("python.PooledOrderService"))
        Context home = ((ValueCoercible) receipt).asPolyglotValue().context

        when:
        String description = context.getBean(PythonPool).withContext { Context target ->
            assert target != home
            Value copy = ((PooledValueCoercible) receipt).asPolyglotValue(target)
            target.getBindings("python").putMember("receipt_copy", copy)
            target.eval("python", "f\"{__import__('dataclasses').asdict(receipt_copy)}|{type(receipt_copy.note).__name__}\"").asString()
        }

        then:
        description == "{'name': 'r', 'note': None}|NoneType"
        pooled.describe(receipt) == "{'name': 'r', 'note': None}|NoneType"

        cleanup:
        context?.close()
    }

    void "test putMembers writes a null into a String array of values as None"() {
        given:
        def context = buildContext(ORDER)
        Value target = ((ValueCoercible) newOrder(context, "x", 1)).asPolyglotValue()

        when: "the values are a String[] holding a null"
        PythonCoercion.putMembers(target, ["name", "note"] as String[], ["y", null] as String[])
        target.context.getBindings("python").putMember("put_target", target)

        then:
        target.getMember("name").asString() == "y"
        target.context.eval("python", "type(put_target.note).__name__").asString() == "NoneType"

        cleanup:
        context?.close()
    }

    /**
     * A wrapper compiled by the processor before {@code micronautValueCoerciblePropertyNames} existed:
     * it inherits the default and keeps its state in a field the assignment hook updates.
     */
    static class PreviousProcessorWrapper implements PooledValueCoercible, ValueCoercible.GeneratedPropertyMembers {
        private final Value pythonValue
        int count

        PreviousProcessorWrapper(Value pythonValue) {
            this.pythonValue = pythonValue
            this.count = pythonValue.getMember("count").asInt()
        }

        @Override
        Value asPolyglotValue() {
            return pythonValue
        }

        @Override
        Value asPolyglotValue(Context context) {
            return pythonValue
        }

        @Override
        String micronautValueCoercibleGetterPropertyName(String key) {
            return null
        }

        @Override
        String micronautValueCoercibleSetterPropertyName(String key) {
            return null
        }

        @Override
        boolean micronautValueCoerciblePutMember(String key, Value value) {
            if (key == "count") {
                count = value.asInt()
                return true
            }
            return false
        }
    }
}
