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
package io.micronaut.python.annotation.processing.test

import io.micronaut.core.reflect.InstantiationUtils
import io.micronaut.json.JsonMapper

/**
 * A Python class whose attributes all have defaults gets a Java no-arg constructor that applies them.
 */
class DataclassDefaultsSpec extends AbstractPythonTypeElementSpec {

    void "test an introspected dataclass with only defaulted fields has a no-arg constructor"() {
        given:
        def pythonCode = '''
from dataclasses import dataclass, field
from micronaut.core.annotation import Introspected

@Introspected
@dataclass
class Customer:
    firstName: str = "unknown"
    lastName: str | None = None

@Introspected
@dataclass
class Data:
    customers: dict[str, Customer] = field(default_factory=dict)
    count: int = 5
    label: str = "root"
    enabled: bool = True
'''

        when:
        def context = buildContext(pythonCode)
        def dataClass = context.classLoader.loadClass("python.Data")
        def introspection = getBeanIntrospection(context, "python.Data")

        then: "the generated class has a public no-arg constructor"
        dataClass.getConstructor() != null

        when: "the class is instantiated without arguments from Java"
        def data = InstantiationUtils.instantiate(dataClass)

        then: "the Python defaults are visible from Java"
        data.count == 5
        data.label == "root"
        data.enabled
        data.customers != null
        data.customers.isEmpty()

        when: "the introspection instantiates it with no arguments"
        def introspected = introspection.instantiate()

        then:
        introspected.count == 5
        introspected.label == "root"
        introspected.customers.isEmpty()
        introspection.getRequiredProperty("count", int).get(introspected) == 5

        when: "the object is handed back to Python"
        data.count = 7
        def value = data.asPolyglotValue()

        then: "the Python object carries the defaults and the Java change"
        value.getMember("count").asInt() == 7
        value.getMember("label").asString() == "root"
        value.getMember("customers").hasHashEntries()

        when: "a dataclass whose defaults are all literals is instantiated the same way"
        def customer = InstantiationUtils.instantiate(context.classLoader.loadClass("python.Customer"))

        then:
        customer.firstName == "unknown"
        customer.lastName == null

        cleanup:
        context?.close()
    }

    void "test a plain dataclass with only defaulted fields has a no-arg constructor"() {
        given:
        def pythonCode = '''
from dataclasses import dataclass, field

@dataclass
class Data:
    customers: dict[str, str] = field(default_factory=dict)
    count: int = 5
'''

        when:
        def context = buildContext(pythonCode)
        def dataClass = context.classLoader.loadClass("python.Data")
        def data = InstantiationUtils.instantiate(dataClass)

        then: "the Python defaults apply"
        data.getCount() == 5
        data.getCustomers().isEmpty()
        data.asPolyglotValue().getMember("count").asInt() == 5

        when: "the all-arguments constructor is still available"
        def explicit = dataClass.getConstructor(Map, int).newInstance([a: "b"], 9)

        then:
        explicit.getCount() == 9
        explicit.getCustomers() == [a: "b"]

        cleanup:
        context?.close()
    }

    void "test a dataclass with a required field is introspected through its constructor"() {
        given:
        def pythonCode = '''
from dataclasses import dataclass
from micronaut.core.annotation import Introspected

@Introspected
@dataclass
class Person:
    name: str
    age: int = 25
'''

        when:
        def context = buildContext(pythonCode)
        def personClass = context.classLoader.loadClass("python.Person")

        then: "the introspection constructs the class through its arguments; the public no-arg constructor of the generated class only serves frameworks that populate its fields reflectively (JPA)"
        def introspection = getBeanIntrospection(context, "python.Person")
        introspection.constructorArguments*.name == ["name", "age"]
        introspection.instantiate("John", 30).age == 30
        personClass.constructors.find { it.parameterCount == 0 } != null

        cleanup:
        context?.close()
    }

    void "test an introspected class with class-level defaults applies them in the no-arg constructor"() {
        given:
        def pythonCode = '''
from micronaut.core.annotation import Introspected

@Introspected
class Settings:
    customers: dict[str, str] = {}
    count: int = 5
    label: str = "root"
'''

        when:
        def context = buildContext(pythonCode)
        def settingsClass = context.classLoader.loadClass("python.Settings")
        def settings = InstantiationUtils.instantiate(settingsClass)

        then: "the Python defaults are applied"
        settings.count == 5
        settings.label == "root"
        settings.customers != null

        when: "the Java object is handed to Python"
        settings.count = 6
        def value = settings.asPolyglotValue()

        then:
        value.getMember("count").asInt() == 6
        value.getMember("label").asString() == "root"

        when:
        def introspected = getBeanIntrospection(context, "python.Settings").instantiate()

        then:
        introspected.count == 5

        cleanup:
        context?.close()
    }

    void "test a class three levels down a chain of handwritten __init__ methods keeps the field its __init__ computes"() {
        given:
        def pythonCode = """
from dataclasses import dataclass, field
from micronaut.serde.annotation import Serdeable


@Serdeable
@dataclass
class Order:
    product: str
    summary: str = ${summaryField}

    def __init__(self, product: str, summary: str = ""):
        self.product = product
        self.summary = summary


@Serdeable
class ComputedOrder(Order):
    def __init__(self, product: str):
        super().__init__(product)
        self.summary = f"order of {product}"


@Serdeable
class LabelledOrder(ComputedOrder):
    def __init__(self, product: str, summary: str | None = None):
        super().__init__(product)
        if summary is not None:
            self.summary = summary
"""

        when:
        def context = buildContext(pythonCode, true)
        def mapper = context.getBean(JsonMapper)
        def labelledClass = context.classLoader.loadClass("python.LabelledOrder")
        def computed = mapper.readValue('{"product":"pen"}', labelledClass)
        def given = mapper.readValue('{"product":"pen","summary":"x"}', labelledClass)

        then: "the __init__ of LabelledOrder runs the __init__ of ComputedOrder, which computes summary"
        computed.summary == "order of pen"
        computed.asPolyglotValue().getMember("summary").asString() == "order of pen"

        and: "a summary in the document is passed to the __init__ of LabelledOrder"
        given.summary == "x"
        given.asPolyglotValue().getMember("summary").asString() == "x"

        cleanup:
        context?.close()

        where:
        summaryField << ['field(init=False, default="")', '""']
    }

    void "test an introspected class with a handwritten __init__ is constructed through it"() {
        given:
        def pythonCode = '''
from micronaut.serde.annotation import Serdeable


@Serdeable
class Greeting:
    name: str
    text: str

    def __init__(self, name: str, text: str | None = None):
        self.name = name
        self.text = text if text is not None else f"hello {name}"
'''

        when:
        def context = buildContext(pythonCode, true)
        def mapper = context.getBean(JsonMapper)
        def greetingClass = context.classLoader.loadClass("python.Greeting")
        def computed = mapper.readValue('{"name":"pen"}', greetingClass)
        def given = mapper.readValue('{"name":"pen","text":"hi"}', greetingClass)

        then: "__init__ computes the attribute the document omits"
        computed.text == "hello pen"
        computed.asPolyglotValue().getMember("text").asString() == "hello pen"

        and:
        given.text == "hi"
        given.asPolyglotValue().getMember("text").asString() == "hi"

        cleanup:
        context?.close()
    }

    void "test an explicit null for a parameter admitting None reaches a handwritten __init__ as None"() {
        given:
        def pythonCode = '''
from micronaut.serde.annotation import Serdeable


@Serdeable
class Greeting:
    name: str
    text: str | None
    tone: str

    def __init__(self, name: str, text: str | None = "default", tone: str = "plain"):
        self.name = name
        self.text = text
        self.tone = tone
'''

        when:
        def context = buildContext(pythonCode, true)
        def greetingClass = context.classLoader.loadClass("python.Greeting")
        def greeting = greetingClass.getConstructor(String, String, String).newInstance("pen", null, null)

        then: "the explicit null is passed as None and the omitted trailing argument takes its default"
        greeting.text == null
        greeting.asPolyglotValue().getMember("text").isNull()
        greeting.tone == "plain"
        greeting.asPolyglotValue().getMember("tone").asString() == "plain"

        when:
        def given = greetingClass.getConstructor(String, String, String).newInstance("pen", "hi", "loud")

        then:
        given.text == "hi"
        given.tone == "loud"

        cleanup:
        context?.close()
    }

    void "test a dataclass child of a class with a handwritten __init__ is constructed by the dataclass __init__"() {
        given:
        def pythonCode = '''
from dataclasses import dataclass, field
from micronaut.serde.annotation import Serdeable


@Serdeable
class Item:
    product: str
    initialized = []

    def __init__(self, product: str):
        self.product = product
        self.audit = "item __init__ ran"
        Item.initialized.append(product)


@Serdeable
@dataclass
class Line(Item):
    product: str
    quantity: int = 1
    tags: list[str] = field(default_factory=list)
    note: str | None = None
'''

        when:
        def context = buildContext(pythonCode, true)
        def mapper = context.getBean(JsonMapper)
        def lineClass = context.classLoader.loadClass("python.Line")
        def deserialized = mapper.readValue('{"product":"pen","quantity":2}', lineClass)
        def productOnly = mapper.readValue('{"product":"pen"}', lineClass)
        def otherProductOnly = mapper.readValue('{"product":"ink"}', lineClass)
        def constructed = lineClass.constructors.find { it.parameterCount == 4 }.newInstance("pen", 3, null, null)

        then: "the __init__ dataclass generates for Line runs, which does not call the __init__ of Item"
        [deserialized, productOnly, constructed].every { line ->
            def value = line.asPolyglotValue()
            value.getMetaObject().getMetaSimpleName() == "Line"
                && value.getMember("product").asString() == "pen"
                && !value.hasMember("audit")
        }

        and: "the __init__ of Item never ran"
        deserialized.asPolyglotValue().getMetaObject().getMember("initialized").getArraySize() == 0

        and:
        deserialized.quantity == 2
        deserialized.asPolyglotValue().getMember("quantity").asInt() == 2
        constructed.quantity == 3

        and: "the omitted trailing fields are left to the dataclass __init__, which applies the default factory and default"
        [productOnly, otherProductOnly, constructed].every { line ->
            def value = line.asPolyglotValue()
            line.tags == []
                && value.getMember("tags").getArraySize() == 0
                && line.note == null
                && value.getMember("note").isNull()
        }

        when: "the list the default factory created for one instance is changed"
        productOnly.asPolyglotValue().getMember("tags").invokeMember("append", "red")

        then: "each instance has its own list"
        productOnly.asPolyglotValue().getMember("tags").getArraySize() == 1
        otherProductOnly.asPolyglotValue().getMember("tags").getArraySize() == 0
        constructed.asPolyglotValue().getMember("tags").getArraySize() == 0

        cleanup:
        context?.close()
    }
}
