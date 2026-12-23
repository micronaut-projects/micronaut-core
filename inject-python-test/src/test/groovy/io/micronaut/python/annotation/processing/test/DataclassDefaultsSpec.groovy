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

        when: "the all-arguments constructor is still available, a defaulted int taken as an Integer"
        def explicit = dataClass.getConstructor(Map, Integer).newInstance([a: "b"], 9)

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

    void "test a dataclass constructed with null defaulted arguments gets the defaults of its __init__ and requires the others"() {
        given:
        def pythonCode = '''
import dataclasses
import enum
from dataclasses import dataclass, field
from micronaut.core.annotation import Introspected


class ReadingStatus(enum.Enum):
    WANT_TO_READ = "WANT_TO_READ"
    READING = "READING"


@Introspected
@dataclass
class Book:
    name: str
    count: int
    note: str | None
    status: ReadingStatus = ReadingStatus.WANT_TO_READ
    label: str = "default-label"
    tags: list[str] = field(default_factory=list)
    initialized: bool | None = None

    def __post_init__(self):
        self.initialized = True

    def describe(self) -> str:
        return f"{self.name}:{self.status.name}:{self.label}:{list(self.tags)}:{self.initialized}:{dataclasses.is_dataclass(self)}"
'''

        when:
        def context = buildContext(pythonCode)
        def bookClass = context.classLoader.loadClass("python.Book")
        def introspection = getBeanIntrospection(context, "python.Book")
        def book = introspection.instantiate("x", 1, null, null, null, null, null)

        then: "the defaults of the dataclass apply, whatever their kind, and __post_init__ runs"
        book.status.name() == "WANT_TO_READ"
        book.label == "default-label"
        book.tags == []
        book.initialized
        book.describe() == "x:WANT_TO_READ:default-label:[]:True:True"

        when: "a defaulted argument before one that has a value is null"
        def explicit = bookClass.constructors.find { it.parameterCount == 7 }
            .newInstance("y", 2, "n", null, "mine", null, null)

        then: "it gets its default too, rather than None"
        explicit.status.name() == "WANT_TO_READ"
        explicit.label == "mine"
        explicit.describe() == "y:WANT_TO_READ:mine:[]:True:True"

        and: "a deserializer has to supply the arguments without a default that cannot be None"
        def required = introspection.constructorArguments.collectEntries {
            [it.name, it.annotationMetadata.booleanValue("io.micronaut.serde.config.annotation.SerdeConfig", "required").orElse(false)]
        }
        required == [name: true, count: true, note: false, status: false, label: false, tags: false, initialized: false]

        cleanup:
        context?.close()
    }

    void "test a null argument for a nullable field with a default that is not None gets the default"() {
        given:
        def pythonCode = '''
import enum
from dataclasses import dataclass
from micronaut.core.annotation import Introspected


class Status(enum.Enum):
    A = "A"
    B = "B"


@Introspected
@dataclass
class Task:
    status: Status | None = Status.A
'''

        when: "a deserializer passes null, whether the document omits the property or sets it to null"
        def context = buildContext(pythonCode)
        def task = getBeanIntrospection(context, "python.Task").instantiate([null] as Object[])

        then: "the introspection cannot tell the two apart, so the default of the class applies, as for a Kotlin default"
        task.status.name() == "A"

        cleanup:
        context?.close()
    }

    void "test a parameter typed Optional or Union with None is not required"() {
        given:
        def pythonCode = '''
import typing
from dataclasses import dataclass
from typing import Optional, Union
from micronaut.core.annotation import Introspected


@Introspected
@dataclass
class Contact:
    name: str
    optional: Optional[str]
    union: Union[str, None]
    qualified: typing.Optional[str]
    qualified_union: typing.Union[None, str]
    pipe: str | None


@Introspected
class Plain:
    def __init__(self, name: str, note: Optional[str], other: Union[str, None]):
        self.name = name
        self.note = note
        self.other = other
'''

        when:
        def context = buildContext(pythonCode)
        def required = { String className ->
            getBeanIntrospection(context, className).constructorArguments.collectEntries {
                [it.name, it.annotationMetadata.booleanValue("io.micronaut.serde.config.annotation.SerdeConfig", "required").orElse(false)]
            }
        }

        then:
        required("python.Contact") == [name: true, optional: false, union: false, qualified: false, qualified_union: false, pipe: false]
        required("python.Plain") == [name: true, note: false, other: false]

        and: "Optional[str] is a java.util.Optional, which a deserializer leaves empty, and Union[str, None] is str | None"
        getBeanIntrospection(context, "python.Contact").constructorArguments*.type*.name ==
            ["java.lang.String", "java.util.Optional", "java.lang.String", "java.util.Optional", "java.lang.String", "java.lang.String"]

        when: "the nullable arguments are null"
        def contact = getBeanIntrospection(context, "python.Contact").instantiate("x", Optional.empty(), null, Optional.empty(), null, null)
        def plain = getBeanIntrospection(context, "python.Plain").instantiate("y", Optional.empty(), null)

        then:
        contact.asPolyglotValue().getMember("union").isNull()
        contact.asPolyglotValue().getMember("qualified_union").isNull()
        contact.asPolyglotValue().getMember("pipe").isNull()
        plain.asPolyglotValue().getMember("other").isNull()

        cleanup:
        context?.close()
    }

    void "test a dataclass field(...) without a default is required and an init=False field is not a constructor argument"() {
        given:
        def pythonCode = '''
import dataclasses as dc
import enum
from dataclasses import dataclass, field
from dataclasses import field as dc_field
from micronaut.core.annotation import Introspected


class Status(enum.Enum):
    A = "A"
    B = "B"


@Introspected
@dataclass
class Item:
    code: int = field(metadata={"doc": "the code"})
    alias_code: int = dc_field(metadata={"doc": "imported under an alias"})
    module_code: int = dc.field(metadata={"doc": "through a module alias"})
    status: Status = Status.A
    size: str = field(default="m", metadata={"doc": "the size"})
    tags: list[str] = field(default_factory=list, metadata={"doc": "the tags"})
    summary: str = field(init=False, default="")

    def __post_init__(self):
        self.summary = f"{self.code}:{self.status.name}:{self.size}:{list(self.tags)}"
'''

        when:
        def context = buildContext(pythonCode)
        def introspection = getBeanIntrospection(context, "python.Item")
        def required = introspection.constructorArguments.collectEntries {
            [it.name, it.annotationMetadata.booleanValue("io.micronaut.serde.config.annotation.SerdeConfig", "required").orElse(false)]
        }

        then: "a field(...) is defaulted only with default= or default_factory=, whatever name imports it, and an init=False field is left out of the constructor"
        required == [code: true, alias_code: true, module_code: true, status: false, size: false, tags: false]

        when:
        def item = introspection.instantiate(7, 8, 9, null, null, null)

        then: "the defaults apply and __post_init__ sets the init=False field"
        item.status.name() == "A"
        item.size == "m"
        item.tags == []
        item.summary == "7:A:m:[]"

        cleanup:
        context?.close()
    }

    void "test an omitted primitive with a default factory gets the default and an explicit zero stays zero"() {
        given:
        def pythonCode = '''
from dataclasses import dataclass, field
from micronaut.core.annotation import Introspected
from micronaut.serde.annotation import Serdeable


@Serdeable
@dataclass
class Counter:
    name: str
    count: int = field(default_factory=lambda: 7)
    size: int = 5


@Serdeable
@dataclass
class Sized:
    name: str
    size: int = 5
    enabled: bool = True
'''

        when:
        def context = buildContext(pythonCode, true)
        def mapper = context.getBean(JsonMapper)
        def counterClass = context.classLoader.loadClass("python.Counter")
        def sizedClass = context.classLoader.loadClass("python.Sized")
        def omitted = mapper.readValue('{"name":"a"}', counterClass)
        def zero = mapper.readValue('{"name":"b","count":0,"size":0}', counterClass)

        then: "a defaulted int is an Integer argument, so an omitted count reaches Python as no argument"
        omitted.count == 7
        omitted.size == 5
        zero.count == 0
        zero.size == 0
        counterClass.constructors.find { it.parameterCount == 3 }.parameterTypes as List == [String, Integer, Integer]

        when: "a class constructed from its fields gets its literal defaults for null arguments"
        def sizedIntrospection = getBeanIntrospection(context, "python.Sized")
        def sized = sizedIntrospection.instantiate("c", null, null)
        def sizedZero = mapper.readValue('{"name":"d","size":0,"enabled":false}', sizedClass)
        def sizedOmitted = mapper.readValue('{"name":"e"}', sizedClass)

        then:
        sized.size == 5
        sized.enabled
        sizedZero.size == 0
        !sizedZero.enabled
        sizedOmitted.size == 5
        sizedOmitted.enabled

        cleanup:
        context?.close()
    }

    void "test __post_init__ runs when every default is a literal"() {
        given:
        def pythonCode = '''
from dataclasses import dataclass
from micronaut.serde.annotation import Serdeable


@Serdeable
@dataclass
class Product:
    name: str
    count: int = 1

    def __post_init__(self):
        self.name = self.name.upper()
'''

        when:
        def context = buildContext(pythonCode, true)
        def mapper = context.getBean(JsonMapper)
        def productClass = context.classLoader.loadClass("python.Product")
        def omitted = mapper.readValue('{"name":"pen"}', productClass)
        def given = mapper.readValue('{"name":"ink","count":0}', productClass)

        then: "the dataclass is created through __init__, which applies the default and runs __post_init__"
        omitted.name == "PEN"
        omitted.count == 1
        given.name == "INK"
        given.count == 0
        given.asPolyglotValue().getMember("name").asString() == "INK"

        cleanup:
        context?.close()
    }

    void "test an init=False field is not read from a document"() {
        given:
        def pythonCode = '''
from dataclasses import dataclass, field
from micronaut.serde.annotation import Serdeable


@Serdeable
@dataclass
class Order:
    product: str
    quantity: int = 1
    summary: str = field(init=False, default="")
    label: str = field(init=False)
    """Set by __post_init__: field(init=False) without a default, documented."""

    def __post_init__(self):
        self.summary = f"{self.quantity} x {self.product}"
        self.label = self.product.upper()
'''

        when:
        def context = buildContext(pythonCode, true)
        def mapper = context.getBean(JsonMapper)
        def orderClass = context.classLoader.loadClass("python.Order")
        def order = mapper.readValue('{"product":"pen","quantity":2,"summary":"forged","label":"forged"}', orderClass)

        then: "the document cannot set it: __post_init__ does"
        order.summary == "2 x pen"
        order.asPolyglotValue().getMember("summary").asString() == "2 x pen"

        and: "nor an init=False field without a default, documented"
        order.label == "PEN"
        getBeanIntrospection(context, "python.Order").getRequiredProperty("label", String)
            .booleanValue("io.micronaut.serde.config.annotation.SerdeConfig", "readOnly").orElse(false)

        and: "Micronaut Serde reads the introspected property as read-only, Jackson the generated setter"
        getBeanIntrospection(context, "python.Order").getRequiredProperty("summary", String)
            .booleanValue("io.micronaut.serde.config.annotation.SerdeConfig", "readOnly").orElse(false)
        !getBeanIntrospection(context, "python.Order").getRequiredProperty("product", String)
            .booleanValue("io.micronaut.serde.config.annotation.SerdeConfig", "readOnly").orElse(false)
        orderClass.getMethod("setSummary", String).getAnnotation(com.fasterxml.jackson.annotation.JsonProperty).access() ==
            com.fasterxml.jackson.annotation.JsonProperty.Access.READ_ONLY

        and: "it is still written to a document"
        mapper.writeValueAsString(order).contains('"summary":"2 x pen"')

        when: "Java code sets it, as Python code may"
        order.summary = "changed"

        then:
        order.summary == "changed"

        cleanup:
        context?.close()
    }

    void "test a renamed init=False field is not read from a document"() {
        given:
        def pythonCode = '''
from dataclasses import dataclass, field
from typing import Annotated
from com.fasterxml.jackson.annotation import JsonProperty
from micronaut.core.annotation import AllowsReflection
from micronaut.serde.annotation import Serdeable


@AllowsReflection
@Serdeable
@dataclass
class Order:
    product: str
    quantity: int = 1
    summary: Annotated[str, JsonProperty("order_summary")] = field(init=False, default="")
    note: Annotated[str, JsonProperty(value="order_note", access=JsonProperty.Access.READ_WRITE)] = field(init=False, default="")

    def __post_init__(self):
        self.summary = f"{self.quantity} x {self.product}"


@Serdeable
@dataclass
class Draft:
    product: str
    summary: Annotated[str, JsonProperty("draft_summary")] = field(init=False, default="")

    def __post_init__(self):
        self.summary = f"draft of {self.product}"
'''

        when:
        def context = buildContext(pythonCode, true)
        def mapper = context.getBean(JsonMapper)
        def orderClass = context.classLoader.loadClass("python.Order")
        def draftClass = context.classLoader.loadClass("python.Draft")
        def order = mapper.readValue('{"product":"pen","quantity":2,"order_summary":"forged","summary":"forged","order_note":"fragile"}', orderClass)
        def draft = mapper.readValue('{"product":"ink","draft_summary":"forged","summary":"forged"}', draftClass)
        def orderSetter = orderClass.getMethod("setSummary", String).getAnnotation(com.fasterxml.jackson.annotation.JsonProperty)
        def draftSetter = draftClass.getMethod("setSummary", String).getAnnotation(com.fasterxml.jackson.annotation.JsonProperty)

        then: "the renamed property is read-only under its JSON name: __post_init__ sets it"
        order.summary == "2 x pen"
        order.asPolyglotValue().getMember("summary").asString() == "2 x pen"
        orderSetter.value() == "order_summary"
        orderSetter.access() == com.fasterxml.jackson.annotation.JsonProperty.Access.READ_ONLY
        getBeanIntrospection(context, "python.Order").getRequiredProperty("summary", String)
            .stringValue("com.fasterxml.jackson.annotation.JsonProperty").get() == "order_summary"
        getBeanIntrospection(context, "python.Order").getRequiredProperty("summary", String)
            .booleanValue("io.micronaut.serde.config.annotation.SerdeConfig", "readOnly").orElse(false)
        mapper.writeValueAsString(order).contains('"order_summary":"2 x pen"')

        and: "an access the field declares is kept"
        order.note == "fragile"
        !getBeanIntrospection(context, "python.Order").getRequiredProperty("note", String)
            .booleanValue("io.micronaut.serde.config.annotation.SerdeConfig", "readOnly").orElse(false)

        and: "without reflection data Jackson sees the field name, read-only too; Micronaut Serde the JSON name"
        draft.summary == "draft of ink"
        draftSetter.value() == ""
        draftSetter.access() == com.fasterxml.jackson.annotation.JsonProperty.Access.READ_ONLY
        getBeanIntrospection(context, "python.Draft").getRequiredProperty("summary", String)
            .stringValue("com.fasterxml.jackson.annotation.JsonProperty").get() == "draft_summary"
        getBeanIntrospection(context, "python.Draft").getRequiredProperty("summary", String)
            .booleanValue("io.micronaut.serde.config.annotation.SerdeConfig", "readOnly").orElse(false)

        cleanup:
        context?.close()
    }

    void "test an init=False field of a dataclass with a handwritten __init__ is not read from a document"() {
        given:
        def pythonCode = '''
from dataclasses import dataclass, field
from micronaut.serde.annotation import Serdeable


@Serdeable
@dataclass
class Order:
    product: str
    summary: str = field(init=False, default="")

    def __init__(self, product: str):
        self.product = product
        self.summary = f"order of {product}"
'''

        when:
        def context = buildContext(pythonCode, true)
        def mapper = context.getBean(JsonMapper)
        def orderClass = context.classLoader.loadClass("python.Order")
        def order = mapper.readValue('{"product":"pen","summary":"forged"}', orderClass)

        then: "the handwritten __init__ sets it, not the document"
        order.summary == "order of pen"
        order.asPolyglotValue().getMember("summary").asString() == "order of pen"
        getBeanIntrospection(context, "python.Order").getRequiredProperty("summary", String)
            .booleanValue("io.micronaut.serde.config.annotation.SerdeConfig", "readOnly").orElse(false)
        orderClass.getMethod("setSummary", String).getAnnotation(com.fasterxml.jackson.annotation.JsonProperty).access() ==
            com.fasterxml.jackson.annotation.JsonProperty.Access.READ_ONLY

        and: "it is still written to a document"
        mapper.writeValueAsString(order).contains('"summary":"order of pen"')

        cleanup:
        context?.close()
    }

    void "test an inherited init=False field is writable only when the constructor of the subclass takes it"() {
        given:
        def pythonCode = '''
from dataclasses import dataclass, field
from micronaut.serde.annotation import Serdeable


@Serdeable
@dataclass
class Order:
    product: str
    summary: str = field(init=False, default="")

    def __init__(self, product: str, summary: str = ""):
        self.product = product
        self.summary = summary or f"order of {product}"


@Serdeable
class ComputedOrder(Order):
    def __init__(self, product: str):
        super().__init__(product)
        self.summary = f"computed order of {product}"


@Serdeable
class LabelledOrder(Order):
    def __init__(self, product: str, summary: str = ""):
        super().__init__(product)
        if summary:
            self.summary = summary
'''

        when:
        def context = buildContext(pythonCode, true)
        def mapper = context.getBean(JsonMapper)
        def order = mapper.readValue('{"product":"pen","summary":"given"}', context.classLoader.loadClass("python.Order"))
        def computed = mapper.readValue('{"product":"ink","summary":"forged"}', context.classLoader.loadClass("python.ComputedOrder"))
        def labelled = mapper.readValue('{"product":"nib","summary":"given"}', context.classLoader.loadClass("python.LabelledOrder"))

        then: "the __init__ of the base takes summary: it is read from a document"
        order.summary == "given"
        !getBeanIntrospection(context, "python.Order").getRequiredProperty("summary", String)
            .booleanValue("io.micronaut.serde.config.annotation.SerdeConfig", "readOnly").orElse(false)

        and: "the __init__ of the subclass computes it: the document does not set it"
        computed.summary == "computed order of ink"
        computed.asPolyglotValue().getMember("summary").asString() == "computed order of ink"
        getBeanIntrospection(context, "python.ComputedOrder").getRequiredProperty("summary", String)
            .booleanValue("io.micronaut.serde.config.annotation.SerdeConfig", "readOnly").orElse(false)
        mapper.writeValueAsString(computed).contains('"summary":"computed order of ink"')

        and: "a subclass whose __init__ takes summary again reads it from a document"
        labelled.summary == "given"
        !getBeanIntrospection(context, "python.LabelledOrder").getRequiredProperty("summary", String)
            .booleanValue("io.micronaut.serde.config.annotation.SerdeConfig", "readOnly").orElse(false)

        cleanup:
        context?.close()
    }

    void "test a dataclass subclass declaring a base field again as init=False leaves it out of its __init__"() {
        given:
        def pythonCode = '''
from dataclasses import dataclass, field
from micronaut.serde.annotation import Serdeable


@Serdeable
@dataclass
class Order:
    product: str
    summary: str = ""
    quantity: int = 1


@Serdeable
@dataclass
class ComputedOrder(Order):
    summary: str = field(init=False, default="computed")


@Serdeable
@dataclass
class NotedOrder(ComputedOrder):
    note: str = ""
'''

        when:
        def context = buildContext(pythonCode, true)
        def mapper = context.getBean(JsonMapper)
        def order = mapper.readValue('{"product":"pen","summary":"given","quantity":2}', context.classLoader.loadClass("python.Order"))
        def computed = mapper.readValue('{"product":"ink","summary":"forged","quantity":3}', context.classLoader.loadClass("python.ComputedOrder"))
        def noted = mapper.readValue('{"product":"nib","summary":"forged","quantity":4,"note":"fragile"}', context.classLoader.loadClass("python.NotedOrder"))

        then: "the base takes summary: it is read from a document"
        order.summary == "given"
        order.quantity == 2
        !getBeanIntrospection(context, "python.Order").getRequiredProperty("summary", String)
            .booleanValue("io.micronaut.serde.config.annotation.SerdeConfig", "readOnly").orElse(false)

        and: "the declaration of the subclass replaces that of the base: summary keeps the default of the subclass"
        computed.summary == "computed"
        computed.asPolyglotValue().getMember("summary").asString() == "computed"
        computed.quantity == 3
        getBeanIntrospection(context, "python.ComputedOrder").getRequiredProperty("summary", String)
            .booleanValue("io.micronaut.serde.config.annotation.SerdeConfig", "readOnly").orElse(false)
        getBeanIntrospection(context, "python.ComputedOrder").constructorArguments*.name == ["product", "quantity"]
        mapper.writeValueAsString(computed).contains('"summary":"computed"')

        and: "a dataclass deriving from the subclass leaves it out too, its fields after the inherited ones"
        noted.summary == "computed"
        noted.quantity == 4
        noted.note == "fragile"
        getBeanIntrospection(context, "python.NotedOrder").constructorArguments*.name == ["product", "quantity", "note"]

        when: "the constructor is called positionally, as Python orders the arguments"
        def positional = getBeanIntrospection(context, "python.ComputedOrder").instantiate("cap", 5)

        then:
        positional.product == "cap"
        positional.quantity == 5
        positional.summary == "computed"

        cleanup:
        context?.close()
    }

    void "test a dataclass subclass making an init=False base field an __init__ argument again keeps its declared position"() {
        given:
        def pythonCode = '''
from dataclasses import dataclass, field
from micronaut.serde.annotation import Serdeable


@Serdeable
@dataclass
class Pair:
    first: str = field(init=False, default="unset")
    second: str = ""


@Serdeable
@dataclass
class OpenPair(Pair):
    first: str = ""
'''

        when:
        def context = buildContext(pythonCode, true)
        def mapper = context.getBean(JsonMapper)
        def introspection = getBeanIntrospection(context, "python.OpenPair")

        then: "Python keeps the position of the first declaration of first: OpenPair(first, second)"
        introspection.constructorArguments*.name == ["first", "second"]
        getBeanIntrospection(context, "python.Pair").constructorArguments*.name == ["second"]

        when: "the constructor is called positionally, as Python orders the arguments"
        def positional = introspection.instantiate("a", "b")

        then: "the two strings are not swapped"
        positional.first == "a"
        positional.second == "b"
        positional.asPolyglotValue().getMember("first").asString() == "a"
        positional.asPolyglotValue().getMember("second").asString() == "b"

        when: "a document sets first: the read-only setter of the base does not apply to the subclass"
        def read = mapper.readValue('{"second":"y","first":"x"}', context.classLoader.loadClass("python.OpenPair"))

        then:
        read.first == "x"
        read.second == "y"
        read.asPolyglotValue().getMember("first").asString() == "x"
        read.asPolyglotValue().getMember("second").asString() == "y"

        cleanup:
        context?.close()
    }

    void "test an init=False default factory of a second dataclass base is run by Python"() {
        given:
        def pythonCode = '''
from dataclasses import dataclass, field
from micronaut.context.python.annotation import CompileStatic
from micronaut.core.annotation import Introspected


@Introspected
@dataclass
class Named:
    name: str


@dataclass
class Tagged:
    tags: list[str] = field(init=False, default_factory=list)


@Introspected
@dataclass
class Item(Named, Tagged):
    # the methods read the object Python created: static compilation does not model an attribute of a second base
    @CompileStatic(False)
    def add(self, tag: str) -> None:
        self.tags.append(tag)

    @CompileStatic(False)
    def tag_count(self) -> int:
        return len(self.tags)
'''

        when:
        def context = buildContext(pythonCode)
        def introspection = getBeanIntrospection(context, "python.Item")
        def first = introspection.instantiate("a")
        def second = introspection.instantiate("b")

        then: "__init__ runs the default factory that Tagged, the second base, declares"
        introspection.constructorArguments*.name == ["name"]
        first.name == "a"
        second.name == "b"
        first.asPolyglotValue().getMember("tags").getArraySize() == 0
        second.asPolyglotValue().getMember("tags").getArraySize() == 0

        when:
        first.add("x")

        then: "each item has its own list"
        first.tag_count() == 1
        second.tag_count() == 0
        second.asPolyglotValue().getMember("tags").getArraySize() == 0

        cleanup:
        context?.close()
    }

    void "test a base dataclass declaring only an init=False field keeps its position for a subclass"() {
        given:
        def pythonCode = '''
from dataclasses import dataclass, field
from micronaut.core.annotation import Introspected


@dataclass
class Reserved:
    first: str = field(init=False)


@Introspected
@dataclass
class Filled(Reserved):
    second: str
    first: str
'''

        when:
        def context = buildContext(pythonCode)
        def introspection = getBeanIntrospection(context, "python.Filled")

        then: "Python generates Filled(first, second): first keeps the position Reserved declared it at"
        introspection.constructorArguments*.name == ["first", "second"]

        when:
        def filled = introspection.instantiate("a", "b")

        then:
        filled.first == "a"
        filled.second == "b"
        filled.asPolyglotValue().getMember("first").asString() == "a"
        filled.asPolyglotValue().getMember("second").asString() == "b"

        cleanup:
        context?.close()
    }

    void "test a dataclass diamond takes the field each base inherits, not only the fields it declares"() {
        given:
        def pythonCode = '''
from dataclasses import dataclass, field
from micronaut.core.annotation import Introspected


@dataclass
class Root:
    value: str = "root"


@dataclass
class Left(Root):
    pass


@dataclass
class Right(Root):
    value: str = field(init=False, default="right")


@Introspected
@dataclass
class Both(Left, Right):
    pass
'''

        when:
        def context = buildContext(pythonCode)
        def introspection = getBeanIntrospection(context, "python.Both")

        then: "Left, merged after Right, contributes the value field it inherits from Root: Both(value='root')"
        introspection.constructorArguments*.name == ["value"]

        when:
        def both = introspection.instantiate("given")

        then:
        both.value == "given"
        both.asPolyglotValue().getMember("value").asString() == "given"

        cleanup:
        context?.close()
    }

    void "test a dataclass subclass of a dataclass with a handwritten __init__ takes the fields of the base"() {
        given:
        def pythonCode = '''
from dataclasses import dataclass
from micronaut.core.annotation import Introspected


@dataclass
class Normalised:
    name: str

    def __init__(self, raw: str):
        self.name = raw.upper()


@Introspected
@dataclass
class Counted(Normalised):
    count: int
'''

        when:
        def context = buildContext(pythonCode)
        def introspection = getBeanIntrospection(context, "python.Counted")

        then: "the generated __init__ of Counted takes the fields, not the arguments of the handwritten __init__"
        introspection.constructorArguments*.name == ["name", "count"]

        when:
        def counted = introspection.instantiate("n", 2)

        then: "the generated __init__ assigns the field: the handwritten __init__ of the base does not run"
        counted.name == "n"
        counted.count == 2
        counted.asPolyglotValue().getMember("name").asString() == "n"

        cleanup:
        context?.close()
    }

    void "test a dataclass subclass redeclaring every base field init=False generates an __init__ without arguments"() {
        given:
        def pythonCode = '''
from dataclasses import dataclass, field
from micronaut.core.annotation import Introspected


@dataclass
class Labelled:
    name: str


@Introspected
@dataclass
class Fixed(Labelled):
    name: str = field(init=False, default="fixed")
'''

        when:
        def context = buildContext(pythonCode)
        def introspection = getBeanIntrospection(context, "python.Fixed")

        then: "Python generates Fixed(): the (name) __init__ of Labelled is not inherited"
        introspection.constructorArguments.length == 0

        when:
        def fixed = introspection.instantiate()

        then:
        fixed.name == "fixed"
        fixed.asPolyglotValue().getMember("name").asString() == "fixed"

        cleanup:
        context?.close()
    }

    void "test an attribute a handwritten __init__ of a dataclass base assigns is not an argument of a dataclass subclass"() {
        given:
        def pythonCode = '''
from dataclasses import dataclass
from typing import Annotated
from micronaut.context.annotation import Parameter
from micronaut.core.annotation import Introspected


@dataclass
class Aliased:
    name: str = "n"

    def __init__(self, raw: Annotated[str, Parameter]):
        self.alias = raw
        self.name = raw


@Introspected
@dataclass
class Counted(Aliased):
    count: int = 0
'''

        when:
        def context = buildContext(pythonCode)
        def introspection = getBeanIntrospection(context, "python.Counted")

        then: "alias is not a dataclass field: Python generates Counted(name, count)"
        introspection.constructorArguments*.name == ["name", "count"]

        when:
        def counted = introspection.instantiate("x", 1)

        then:
        counted.name == "x"
        counted.count == 1
        !counted.asPolyglotValue().hasMember("alias")

        cleanup:
        context?.close()
    }

    void "test a dataclass declared init=False inherits the __init__ of its base"() {
        given:
        def pythonCode = '''
from dataclasses import dataclass, field
from micronaut.core.annotation import Introspected


@dataclass
class Labelled:
    name: str


@Introspected
@dataclass(init=False)
class Fixed(Labelled):
    name: str = field(init=False, default="fixed")
'''

        when:
        def context = buildContext(pythonCode)
        def introspection = getBeanIntrospection(context, "python.Fixed")

        then: "@dataclass(init=False) generates no __init__: Fixed takes the (name) of Labelled.__init__"
        introspection.constructorArguments*.name == ["name"]

        when:
        def fixed = introspection.instantiate("given")

        then:
        fixed.name == "given"
        fixed.asPolyglotValue().getMember("name").asString() == "given"

        cleanup:
        context?.close()
    }

    void "test a dataclass redeclaring every inherited field init=False under a base that needs arguments is created through its own __init__"() {
        given:
        def pythonCode = '''
from dataclasses import dataclass, field
from micronaut.core.annotation import Introspected


@dataclass
class Base:
    name: str


@dataclass
class Middle(Base):
    count: int = 1


@Introspected
@dataclass
class Hooked(Middle):
    name: str = field(init=False)
    count: int = field(init=False)

    def __post_init__(self):
        self.name = "hook"
        self.count = 7
'''

        when:
        def context = buildContext(pythonCode)
        def introspection = getBeanIntrospection(context, "python.Hooked")

        then: "Python generates Hooked() although Middle(name, count) requires name"
        introspection.constructorArguments.length == 0

        when:
        def hooked = introspection.instantiate()

        then: "__post_init__ sets both fields"
        hooked.name == "hook"
        hooked.count == 7
        hooked.asPolyglotValue().getMember("name").asString() == "hook"
        hooked.asPolyglotValue().getMember("count").asInt() == 7

        cleanup:
        context?.close()
    }

    void "test a field excluded from __init__ is initialized by Python"() {
        given:
        def pythonCode = '''
from dataclasses import dataclass, field
from micronaut.core.annotation import Introspected


@Introspected
@dataclass
class Tagged:
    name: str
    tags: list[str] = field(init=False, default_factory=list)

    def add(self, tag: str) -> None:
        self.tags.append(tag)

    def tag_count(self) -> int:
        return len(self.tags)
'''

        when:
        def context = buildContext(pythonCode)
        def introspection = getBeanIntrospection(context, "python.Tagged")
        def first = introspection.instantiate("a")
        def second = introspection.instantiate("b")

        then: "__init__ runs the default factory of the init=False field"
        first.tags == []
        second.tags == []

        when:
        first.add("x")

        then: "each instance has its own list"
        first.tag_count() == 1
        second.tag_count() == 0

        cleanup:
        context?.close()
    }

    void "test an omitted Optional with a declared default gets the default"() {
        given:
        def pythonCode = '''
from dataclasses import dataclass
from typing import Optional
from micronaut.serde.annotation import Serdeable


@Serdeable
@dataclass
class Note:
    title: str
    text: Optional[str] = "none given"
'''

        when:
        def context = buildContext(pythonCode, true)
        def mapper = context.getBean(JsonMapper)
        def noteClass = context.classLoader.loadClass("python.Note")
        def introspection = getBeanIntrospection(context, "python.Note")
        def omitted = mapper.readValue('{"title":"a"}', noteClass)
        def given = mapper.readValue('{"title":"b","text":"mine"}', noteClass)
        def empty = introspection.instantiate("c", Optional.empty())

        then: "an empty Optional is no value, so the default of the class applies"
        omitted.text == Optional.of("none given")
        empty.text == Optional.of("none given")
        given.text == Optional.of("mine")

        cleanup:
        context?.close()
    }

    void "test a keyword-only dataclass with a required field after a defaulted one is constructed by name"() {
        given:
        def pythonCode = '''
import enum
from dataclasses import dataclass, KW_ONLY
from micronaut.core.annotation import Introspected


class Status(enum.Enum):
    A = "A"
    B = "B"


@Introspected
@dataclass(kw_only=True)
class Order:
    status: Status = Status.A
    number: int


@Introspected
@dataclass
class Shipment:
    status: Status = Status.A
    _: KW_ONLY
    number: int
    label: str = "none"
'''

        when:
        def context = buildContext(pythonCode)
        def statusB = context.classLoader.loadClass("python.Status").getField("B").get(null)
        def order = getBeanIntrospection(context, "python.Order").instantiate(null, 5)
        def shipment = getBeanIntrospection(context, "python.Shipment").instantiate(null, 6, null)
        def explicit = getBeanIntrospection(context, "python.Shipment").instantiate(statusB, 7, "mine")

        then:
        order.status.name() == "A"
        order.number == 5
        shipment.status.name() == "A"
        shipment.number == 6
        shipment.label == "none"
        explicit.status.name() == "B"
        explicit.number == 7
        explicit.label == "mine"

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
