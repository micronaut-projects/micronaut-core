/*
 * Copyright 2017-2025 original authors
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

import io.micronaut.aop.Interceptor
import io.micronaut.context.ApplicationContext
import io.micronaut.context.RuntimeBeanDefinition
import io.micronaut.context.annotation.Value
import io.micronaut.context.python.PythonInvocation
import io.micronaut.core.annotation.Blocking
import io.micronaut.inject.writer.BeanDefinitionWriter
import io.micronaut.python.aop.PublishedAppender
import io.micronaut.python.aop.RetriesWithFirstVarargReplacedInterceptor
import io.micronaut.python.aop.TestAround
import io.micronaut.python.annotation.processing.test.aop.DefaultMethodChildContract
import reactor.core.publisher.Mono
import spock.lang.Specification

import java.time.Duration
import java.util.concurrent.TimeUnit

/**
 * Tests for Python AOP Around advice.
 *
 * @author Micronaut
 * @since 4.8.0
 */
class AroundAdviceSpec extends AbstractPythonTypeElementSpec {

    void "test around advice with the decorator defined in Python and invoked from another type"() {
        given:
        def pythonCode = '''
from micronaut.aop import InterceptorBean, MethodInvocationContext, Around
from micronaut.context.annotation import Executable
from jakarta.inject import Singleton
import java

@Around
def NotNull(func):
    return func

MethodInterceptor = java.type("io.micronaut.aop.MethodInterceptor")

@InterceptorBean(NotNull)
class TestAroundInterceptor(MethodInterceptor):
    def intercept(self, context : MethodInvocationContext):
        for param in context.getParameters().values():
            if (param.getValue() is None):
                raise Exception(f"Null parameter [{param.getName()}] is not allowed")
        return context.proceed()


@Singleton
class Test:
    @NotNull
    def doWork(self, taskName : str):
        print(f"Doing job: {taskName}")

@Singleton
class TestCaller:
    def __init__(self, test : Test):
        self.test = test

    @Executable
    def doTest(self, taskName : str):
        self.test.doWork(taskName)

'''
        when:
        def context = buildContext(pythonCode)
        def testBean = getBean(context, "python.TestCaller")
        testBean.doTest(null)

        then:
        def e = thrown(RuntimeException)
        e.message == 'Exception: Null parameter [taskName] is not allowed'
    }

    void "test around advice will decorator defined in Python"() {
        given:
        def pythonCode = '''
from micronaut.aop import InterceptorBean, MethodInvocationContext, Around
from micronaut.context.annotation import Executable
from jakarta.inject import Singleton
import java

@Around
def NotNull(func):
    return func

MethodInterceptor = java.type("io.micronaut.aop.MethodInterceptor")

@InterceptorBean(NotNull)
class TestAroundInterceptor(MethodInterceptor):
    def intercept(self, context : MethodInvocationContext):
        for param in context.getParameters().values():
            if (param.getValue() is None):
                raise Exception(f"Null parameter [{param.getName()}] is not allowed")
        return context.proceed() + " processed"


@Singleton
class Test:
    @NotNull
    @Executable
    def doWork(self, taskName : str) -> str:
        print(f"Doing job: {taskName}")
        return taskName

'''
        def context = buildContext(pythonCode)
        def testBean = getBean(context, "python.Test")

        when:
        testBean.doWork(null)

        then:
        def e = thrown(RuntimeException)
        e.message == 'Exception: Null parameter [taskName] is not allowed'

        when:
        def result = testBean.doWork("Hello world")

        then:
        result == "Hello world processed"
    }

    void "test @TestAround on Python method modifies arguments"() {
        given:
        def pythonCode = '''
from micronaut.python.aop import TestAround
from micronaut.aop import InterceptorBean, MethodInvocationContext
import java

MethodInterceptor = java.type("io.micronaut.aop.MethodInterceptor")

@InterceptorBean(TestAround)
class TestAroundInterceptor(MethodInterceptor):
    def intercept(self, context : MethodInvocationContext):
        print("Hello World")
        # Modify string arguments to "intercepted"
        # Double numeric arguments
        for param_name, param_value in context.getParameters().items():
            if isinstance(param_value.getValue(), str):
                param_value.setValue("intercepted")
            elif isinstance(param_value.getValue(), (int, float)):
                param_value.setValue(param_value.getValue() * 2)
        return context.proceed()

@TestAround
class TestClass:
    def test_method(self, name: str, value: int) -> str:
        return f"Name: {name}, Value: {value}"

    def test_string_only(self, text: str) -> str:
        return f"Text: {text}"

    def test_number_only(self, num: int) -> int:
        return num * 10

    def test_no_args(self) -> str:
        return "no args"
'''

        when:
        def context = buildContext(pythonCode)
        def testBean = getBean(context, "python.TestClass")

        then:
        // Test method with both string and numeric arguments
        testBean.test_method("original", 5) == "Name: intercepted, Value: 10"

        // Test method with string only
        testBean.test_string_only("hello") == "Text: intercepted"

        // Test method with number only
        testBean.test_number_only(3) == 60  // 6 * 10

        // Test method with no args
        testBean.test_no_args() == "no args"

        cleanup:
        context?.close()
    }

    void "test @TestAround interceptor is properly registered"() {
        given:
        def pythonCode = '''
from micronaut.python.aop import TestAround
from micronaut.aop import InterceptorBean, MethodInvocationContext
import java

MethodInterceptor = java.type("io.micronaut.aop.MethodInterceptor")

@InterceptorBean(TestAround)
class TestAroundInterceptor(MethodInterceptor):
    def intercept(self, context : MethodInvocationContext):
        return f"intercepted: {context.proceed()}"

@TestAround
class TestClass:
    def greet(self, name: str) -> str:
        return f"Hello, {name}!"
'''

        when:
        def context = buildContext(pythonCode)

        then:
        // Verify the bean is created and intercepted
        def testBean = getBean(context, "python.TestClass")
        testBean.greet("World") == "intercepted: Hello, World!"

        cleanup:
        context?.close()
    }

    void "test @TestAround with a constructor"() {
        given:
        def pythonCode = '''
from micronaut.python.aop import TestAround
from micronaut.aop import InterceptorBean, MethodInvocationContext
from jakarta.inject import Singleton

import java

MethodInterceptor = java.type("io.micronaut.aop.MethodInterceptor")

@Singleton
class FooBar:
    def hello(self):
        return "World"

@InterceptorBean(TestAround)
class TestAroundInterceptor(MethodInterceptor):
    def intercept(self, context : MethodInvocationContext):
        return f"intercepted: {context.proceed()}"

@TestAround
class TestClass:

    def __init__(self, fooBar: FooBar):
        self.fooBar = fooBar

    def greet(self, name: str) -> str:
        return f"Hello, {name}!"
'''

        when:
        def context = buildContext(pythonCode)

        then:
        // Verify the bean is created and intercepted
        def testBean = getBean(context, "python.TestClass")
        testBean.greet("World") == "intercepted: Hello, World!"
        def fooBar = PythonInvocation.getRawClassMember(testBean.$unbox(), "fooBar")
        fooBar != null
        fooBar.invokeMember("hello").asString() == "World"

        cleanup:
        context?.close()
    }

    void "test method level interceptor matching"() {
        given:
        def pythonCode = '''
from micronaut.aop import InterceptorBean, MethodInvocationContext, Around
from jakarta.inject import Singleton
import java

@Around
def First(func):
    return func

@Around
def Second(func):
    return func

MethodInterceptor = java.type("io.micronaut.aop.MethodInterceptor")

@InterceptorBean(First)
class FirstInterceptor(MethodInterceptor):
    invoked: bool = False

    def intercept(self, context : MethodInvocationContext):
        self.invoked = True
        return context.proceed()

@InterceptorBean(Second)
class SecondInterceptor(MethodInterceptor):
    invoked: bool = False

    def intercept(self, context : MethodInvocationContext):
        self.invoked = True
        return context.proceed()

@Singleton
class Test:
    @First
    def first(self) -> str:
        return "first"

    @Second
    def second(self) -> str:
        return "second"
'''

        when:
        def context = buildContext(pythonCode)
        def testBean = getBean(context, "python.Test")
        def firstInterceptor = getBean(context, "python.FirstInterceptor")
        def secondInterceptor = getBean(context, "python.SecondInterceptor")
        def result = testBean.first()

        then:
        result == "first"
        firstInterceptor.invoked
        !secondInterceptor.invoked

        when:
        result = testBean.second()

        then:
        result == "second"
        secondInterceptor.invoked

        cleanup:
        context?.close()
    }

    void "test constructor value metadata is retained for around advised beans"() {
        given:
        def pythonCode = '''
from typing import Annotated
from micronaut.aop import Around, InterceptorBean, MethodInvocationContext
from micronaut.context.annotation import Executable, Value
from jakarta.inject import Singleton
import java

MethodInterceptor = java.type("io.micronaut.aop.MethodInterceptor")

@Around
def Mutating(target):
    return target

@InterceptorBean(Mutating)
@Singleton
class MutatingInterceptor(MethodInterceptor):
    def intercept(self, context: MethodInvocationContext):
        for param in context.getParameters().values():
            if isinstance(param.getValue(), str):
                param.setValue("changed")
        return context.proceed()

@Mutating
@Singleton
class ClassLevelBean:
    def __init__(self, value: Annotated[str, Value("${foo.bar}")]):
        self.value = value

    @Executable
    def some_method(self, some_val: str) -> str:
        return self.value + " " + some_val

@Singleton
class MethodLevelBean:
    def __init__(self, value: Annotated[str, Value("${foo.bar}")]):
        self.value = value

    @Mutating
    @Executable
    def some_method(self, some_val: str) -> str:
        return self.value + " " + some_val
'''

        when:
        def context = buildContext(pythonCode, false, ["foo.bar": "test"])
        def classLevelDefinition = getBeanDefinition(context, "python.ClassLevelBean")
        def methodLevelDefinition = getBeanDefinition(context, "python.MethodLevelBean")
        def classLevelBean = getBean(context, "python.ClassLevelBean")
        def methodLevelBean = getBean(context, "python.MethodLevelBean")

        then:
        classLevelDefinition.constructor.arguments[0].annotationMetadata.stringValue(Value).get() == '${foo.bar}'
        methodLevelDefinition.constructor.arguments[0].annotationMetadata.stringValue(Value).get() == '${foo.bar}'
        classLevelBean.some_method("foo") == "test changed"
        methodLevelBean.some_method("foo") == "test changed"

        cleanup:
        context?.close()
    }

    void "test class level around advice applies to property setters"() {
        given:
        def pythonCode = '''
from micronaut.aop import Around, InterceptorBean, MethodInvocationContext
from jakarta.inject import Singleton
import java

MethodInterceptor = java.type("io.micronaut.aop.MethodInterceptor")

@Around
def Mutating(target):
    return target

@InterceptorBean(Mutating)
@Singleton
class MutatingInterceptor(MethodInterceptor):
    def intercept(self, context: MethodInvocationContext):
        for param in context.getParameters().values():
            if param.getName() == "name" and param.getValue() == "test":
                param.setValue("changed")
        return context.proceed()

@Mutating
@Singleton
class MyPropertyBean:
    name: str = None

    def test(self, name: str) -> None:
        pass
'''

        when:
        def context = buildContext(pythonCode)
        def bean = getBean(context, "python.MyPropertyBean")
        bean.name = "test"

        then:
        bean.name == "changed"

        cleanup:
        context?.close()
    }

    void "test overridden around-advised method inherits base method metadata"() {
        given:
        def pythonCode = '''
from typing import Annotated
from micronaut.aop import Around, InterceptorBean, MethodInvocationContext
from micronaut.context.annotation import Executable, Value
from micronaut.core.annotation import Blocking
from jakarta.inject import Singleton
import java

@Around
def Mutating(cls):
    return cls

MethodInterceptor = java.type("io.micronaut.aop.MethodInterceptor")

@InterceptorBean(Mutating)
@Singleton
class MutatingInterceptor(MethodInterceptor):
    def intercept(self, context: MethodInvocationContext):
        return context.proceed()

class MyInterface:
    @Blocking
    @Executable
    def some_method(self) -> str:
        pass

@Mutating
@Singleton
class MyBean(MyInterface):
    def __init__(self, value: Annotated[str, Value("${foo.bar}")]):
        self.value = value

    def some_method(self) -> str:
        return self.value
'''

        when:
        def context = buildContext(pythonCode, false, ["foo.bar": "test"])
        def definition = getBeanDefinition(context, "python.MyBean")
        def executableMethod = definition.executableMethods.find { it.methodName == "some_method" }
        def requiredMethod = definition.getRequiredMethod("some_method")
        def bean = getBean(context, "python.MyBean")

        then:
        definition != null
        !definition.isAbstract()
        definition.injectedFields.size() == 0
        executableMethod != null
        executableMethod.hasAnnotation(Blocking)
        !executableMethod.hasDeclaredAnnotation(Blocking)
        requiredMethod.hasAnnotation(Blocking)
        bean.some_method() == "test"

        cleanup:
        context?.close()
    }

    void "test abstract aop annotated base types are not bean definitions"() {
        given:
        def pythonCode = '''
from abc import ABC, abstractmethod
from micronaut.aop import Around, InterceptorBean, MethodInvocationContext
from jakarta.inject import Singleton
import java

@Around
def SomeAnnot(target):
    return target

MethodInterceptor = java.type("io.micronaut.aop.MethodInterceptor")

@InterceptorBean(SomeAnnot)
@Singleton
class SomeInterceptor(MethodInterceptor):
    def intercept(self, context: MethodInvocationContext):
        return context.proceed()

class ContractService(ABC):
    @SomeAnnot
    @abstractmethod
    def interface_service_method(self) -> str:
        pass

class BaseService(ABC):
    @SomeAnnot
    def base_service_method(self) -> str:
        return "base"

@SomeAnnot
class BaseAnnotatedService(ABC):
    @abstractmethod
    def missing(self) -> str:
        pass

@Singleton
class Service(BaseService, ContractService):
    @SomeAnnot
    def service_method(self) -> str:
        return "service"

    def interface_service_method(self) -> str:
        return "interface"
'''

        when:
        def context = buildContext(pythonCode)
        def service = getBean(context, "python.Service")

        then:
        service.service_method() == "service"

        when:
        context.classLoader.loadClass('python.$ContractService' + BeanDefinitionWriter.CLASS_SUFFIX)

        then:
        thrown(ClassNotFoundException)

        when:
        context.classLoader.loadClass('python.$BaseService' + BeanDefinitionWriter.CLASS_SUFFIX)

        then:
        thrown(ClassNotFoundException)

        when:
        context.classLoader.loadClass('python.$BaseService' + BeanDefinitionWriter.CLASS_SUFFIX + BeanDefinitionWriter.PROXY_SUFFIX)

        then:
        thrown(ClassNotFoundException)

        when:
        context.classLoader.loadClass('python.$BaseAnnotatedService' + BeanDefinitionWriter.CLASS_SUFFIX)

        then:
        thrown(ClassNotFoundException)

        cleanup:
        context?.close()
    }

    void "test concrete aop bean is resolvable by abstract base type"() {
        given:
        def pythonCode = '''
from abc import ABC, abstractmethod
from micronaut.aop import Around, InterceptorBean, MethodInvocationContext
from jakarta.inject import Singleton
import java

@Around
def SomeAnnot(target):
    return target

MethodInterceptor = java.type("io.micronaut.aop.MethodInterceptor")

@InterceptorBean(SomeAnnot)
@Singleton
class SomeInterceptor(MethodInterceptor):
    def intercept(self, context: MethodInvocationContext):
        return context.proceed()

class ContractService(ABC):
    @SomeAnnot
    @abstractmethod
    def interface_service_method(self) -> str:
        pass

class BaseService(ABC):
    @SomeAnnot
    def base_service_method(self) -> str:
        return "base"

@Singleton
class Service(BaseService, ContractService):
    def interface_service_method(self) -> str:
        return "interface"
'''

        when:
        def context = buildContext(pythonCode)
        def contractType = context.classLoader.loadClass("python.ContractService")
        def service = getBean(context, "python.Service")

        then:
        context.getBean(contractType).is(service)

        cleanup:
        context?.close()
    }

    void "test stereotype method level interceptor matching"() {
        given:
        def pythonCode = '''
from micronaut.aop import InterceptorBean, MethodInvocationContext, Around
from jakarta.inject import Singleton
import java

@Around
def First(func):
    return func

@First
def FirstAlias(func):
    return func

MethodInterceptor = java.type("io.micronaut.aop.MethodInterceptor")

@InterceptorBean(First)
class FirstInterceptor(MethodInterceptor):
    invoked: bool = False

    def intercept(self, context : MethodInvocationContext):
        self.invoked = True
        return context.proceed()

@Singleton
class Test:
    @FirstAlias
    def run(self) -> str:
        return "done"
'''

        when:
        def context = buildContext(pythonCode)
        def testBean = getBean(context, "python.Test")
        def interceptor = getBean(context, "python.FirstInterceptor")

        then:
        testBean.run() == "done"
        interceptor.invoked

        cleanup:
        context?.close()
    }

    void "test multiple around annotations on a single method"() {
        given:
        def pythonCode = '''
from micronaut.aop import InterceptorBean, MethodInvocationContext, Around
from jakarta.inject import Singleton
import java

@Around
def First(func):
    return func

@Around
def Second(func):
    return func

MethodInterceptor = java.type("io.micronaut.aop.MethodInterceptor")

@InterceptorBean(First)
class FirstInterceptor(MethodInterceptor):
    invoked: bool = False

    def intercept(self, context : MethodInvocationContext):
        self.invoked = True
        return context.proceed()

@InterceptorBean(Second)
class SecondInterceptor(MethodInterceptor):
    invoked: bool = False

    def intercept(self, context : MethodInvocationContext):
        self.invoked = True
        return context.proceed()

@Singleton
class Test:
    @First
    @Second
    def run(self) -> str:
        return "done"
'''

        when:
        def context = buildContext(pythonCode)
        def testBean = getBean(context, "python.Test")
        def firstInterceptor = getBean(context, "python.FirstInterceptor")
        def secondInterceptor = getBean(context, "python.SecondInterceptor")

        then:
        testBean.run() == "done"
        firstInterceptor.invoked
        secondInterceptor.invoked

        cleanup:
        context?.close()
    }

    void "test around advice on inherited default interface method"() {
        given:
        def pythonCode = '''
from io.micronaut.python.annotation.processing.test.aop import DefaultMethodChildContract
from micronaut.aop import Around, InterceptorBean, MethodInvocationContext
from jakarta.inject import Singleton
import java

@Around
def Mutating(target):
    return target

MethodInterceptor = java.type("io.micronaut.aop.MethodInterceptor")

@InterceptorBean(Mutating)
class TestAroundInterceptor(MethodInterceptor):
    def intercept(self, context : MethodInvocationContext):
        return f"intercepted: {context.proceed()}"

@Mutating
@Singleton
class DefaultMethodBean(DefaultMethodChildContract):
    def send(self, value: str, source=None) -> str:
        return f"{value}:{source}"
'''

        when:
        def context = buildContext(pythonCode)
        def bean = context.getBean(DefaultMethodChildContract)

        then:
        bean.send("value") == "intercepted: value:default"

        cleanup:
        context?.close()
    }

    void "test interceptor with multiple around bindings requires all method bindings"() {
        given:
        def pythonCode = '''
from micronaut.aop import InterceptorBean, MethodInvocationContext, Around
from jakarta.inject import Singleton
import java

@Around
def First(func):
    return func

@Around
def Second(func):
    return func

MethodInterceptor = java.type("io.micronaut.aop.MethodInterceptor")

@InterceptorBean([First, Second])
class BothInterceptor(MethodInterceptor):
    count: int = 0

    def intercept(self, context : MethodInvocationContext):
        self.count += 1
        return context.proceed()

@Singleton
class Test:
    @First
    def first(self) -> str:
        return "first"

    @Second
    def second(self) -> str:
        return "second"

    @First
    @Second
    def both(self) -> str:
        return "both"
'''

        when:
        def context = buildContext(pythonCode)
        def testBean = getBean(context, "python.Test")
        def interceptor = getBean(context, "python.BothInterceptor")
        def result = testBean.first()

        then:
        result == "first"
        interceptor.count == 0

        when:
        result = testBean.second()

        then:
        result == "second"
        interceptor.count == 0

        when:
        result = testBean.both()

        then:
        result == "both"
        interceptor.count == 1

        cleanup:
        context?.close()
    }

    void "test an advised Python method receives and returns the Python values of its caller"() {
        given:
        def pythonCode = '''
import dataclasses
from dataclasses import dataclass
from datetime import date
from decimal import Decimal

from jakarta.inject import Singleton
from micronaut.aop import InterceptorBean, MethodInvocationContext, Around
from micronaut.context.annotation import Executable
from micronaut.core.annotation import Introspected
import java

@Around
def Passing(func):
    return func

@Around
def Replacing(func):
    return func

MethodInterceptor = java.type("io.micronaut.aop.MethodInterceptor")
LocalDate = java.type("java.time.LocalDate")

@InterceptorBean(Passing)
class PassingInterceptor(MethodInterceptor):
    def intercept(self, context : MethodInvocationContext):
        return context.proceed()

@InterceptorBean(Replacing)
class ReplacingInterceptor(MethodInterceptor):
    def intercept(self, context : MethodInvocationContext):
        context.getParameters().get("when").setValue(LocalDate.of(2020, 1, 2))
        return context.proceed()

@Introspected
@dataclass
class Book:
    title: str

def describe(when):
    return f"{type(when).__name__}:{isinstance(when, date)}:{when.year}"

@Singleton
class Advised:
    @Passing
    @Executable
    def describeDate(self, when: date) -> str:
        return describe(when)

    @Replacing
    @Executable
    def replacedDate(self, when: date) -> str:
        return describe(when)

    @Passing
    @Executable
    def describeAmount(self, amount: Decimal) -> str:
        return f"{isinstance(amount, Decimal)}:{amount + Decimal(1)}"

    @Passing
    @Executable
    def describeBook(self, book: Book) -> str:
        return f"{isinstance(book, Book)}:{dataclasses.asdict(book)['title']}"

    @Passing
    @Executable
    def append(self, items: list[str]) -> None:
        items.append("x")

    @Passing
    @Executable
    def ordered(self) -> dict[str, int]:
        return {"b": 1, "a": 2, "c": 3}

    @Passing
    @Executable
    def nothing(self) -> str | None:
        return None

    @Passing
    @Executable
    def gather(self, *names: str) -> str:
        return "+".join(names)

@Singleton
class Caller:
    def __init__(self, advised: Advised):
        self.advised = advised

    @Executable
    def run(self) -> str:
        items = ["a"]
        self.advised.append(items)
        nothing = self.advised.nothing()
        return "|".join([
            self.advised.describeDate(date(2024, 5, 6)),
            self.advised.replacedDate(date(2024, 5, 6)),
            self.advised.describeAmount(Decimal("1.5")),
            self.advised.describeBook(Book("Dune")),
            ",".join(items),
            ",".join(self.advised.ordered().keys()),
            str(nothing is None),
            self.advised.gather("a", "b"),
        ])
'''
        def context = buildContext(pythonCode)
        def advised = getBean(context, "python.Advised")
        def caller = getBean(context, "python.Caller")

        expect: "a Python caller passes and receives Python values"
        caller.run() == "date:True:2024|date:True:2020|True:2.5|True:Dune|a,x|b,a,c|True|a+b"

        and: "a Java caller too"
        advised.describeDate(java.time.LocalDate.of(2024, 5, 6)) == "date:True:2024"
        advised.replacedDate(java.time.LocalDate.of(2024, 5, 6)) == "date:True:2020"
        advised.describeAmount(new BigDecimal("1.5")) == "True:2.5"
        advised.ordered().keySet() as List == ["b", "a", "c"]
        advised.nothing() == null

        cleanup:
        context?.close()
    }

    void "test an advised Python method receives bytes from Python and from Java"() {
        given:
        def pythonCode = '''
from jakarta.inject import Singleton
from micronaut.aop import InterceptorBean, MethodInvocationContext, Around
from micronaut.context.annotation import Executable
import java

@Around
def Sized(func):
    return func

MethodInterceptor = java.type("io.micronaut.aop.MethodInterceptor")

@InterceptorBean(Sized)
class SizedInterceptor(MethodInterceptor):
    def intercept(self, context : MethodInvocationContext):
        data = context.getParameterValues()[0]
        return context.proceed() * 1000 + len(data)

@Singleton
class Digest:
    @Sized
    @Executable
    def first(self, data: bytes) -> int:
        # a Java byte[] reaches Python as the Java array, whose bytes are signed
        return data[0] & 0xff

@Singleton
class Caller:
    def __init__(self, digest: Digest):
        self.digest = digest

    @Executable
    def run(self) -> int:
        return self.digest.first(b"\\xff\\x00")
'''
        def context = buildContext(pythonCode)
        def digest = getBean(context, "python.Digest")
        def caller = getBean(context, "python.Caller")

        expect:
        caller.run() == 255002
        digest.first([(byte) 0xff] as byte[]) == 255001

        cleanup:
        context?.close()
    }

    void "test an interceptor that changes a boxed argument or result in place is seen by the method and the caller"() {
        given:
        def pythonCode = '''
from jakarta.inject import Singleton
from micronaut.aop import InterceptorBean, MethodInvocationContext, Around
from micronaut.context.annotation import Executable
import java

@Around
def AddsArgument(func):
    return func

@Around
def SetsElement(func):
    return func

@Around
def AddsResult(func):
    return func

MethodInterceptor = java.type("io.micronaut.aop.MethodInterceptor")

@InterceptorBean(AddsArgument)
class AddsArgumentInterceptor(MethodInterceptor):
    def intercept(self, context : MethodInvocationContext):
        context.getParameterValues()[0].add("y")
        return context.proceed()

@InterceptorBean(SetsElement)
class SetsElementInterceptor(MethodInterceptor):
    def intercept(self, context : MethodInvocationContext):
        context.getParameterValues()[0][0] = "q"
        return context.proceed()

@InterceptorBean(AddsResult)
class AddsResultInterceptor(MethodInterceptor):
    def intercept(self, context : MethodInvocationContext):
        result = context.proceed()
        result.add("z")
        return result

@Singleton
class Advised:
    @AddsArgument
    @Executable
    def joined(self, items: list[str]) -> str:
        return ",".join(items)

    @SetsElement
    @Executable
    def gather(self, *names: str) -> str:
        return "+".join(names)

    @AddsResult
    @Executable
    def names(self) -> list[str]:
        return ["a"]

    @AddsResult
    @Executable
    def kept(self, items: list[str]) -> list[str]:
        return items

@Singleton
class Caller:
    def __init__(self, advised: Advised):
        self.advised = advised

    @Executable
    def run(self) -> str:
        items = ["a"]
        return "|".join([
            self.advised.joined(items),
            self.advised.gather("a", "b"),
            ",".join(self.advised.names()),
            ",".join(self.advised.kept(["a"])),
        ])
'''
        def context = buildContext(pythonCode)
        def advised = getBean(context, "python.Advised")
        def caller = getBean(context, "python.Caller")

        expect: "a Python caller sees what the interceptors changed"
        caller.run() == "a,y|q+b|a,z|a,z"

        and: "a Java caller too"
        advised.joined(["a"]) == "a,y"
        advised.names() == ["a", "z"]

        cleanup:
        context?.close()
    }

    void "test a Python caller of an advised method reads every element of an iterator or generator that boxing consumed"() {
        given:
        // the Java types: boxing copies a java.lang.Iterable<String> into a list, and leaves a java.util.Iterator lazy
        def pythonCode = '''
from java.lang import Iterable
from java.util import Iterator

from jakarta.inject import Singleton
from micronaut.aop import InterceptorBean, MethodInvocationContext, Around
from micronaut.context.annotation import Executable
import java

@Around
def Passing(func):
    return func

MethodInterceptor = java.type("io.micronaut.aop.MethodInterceptor")

@InterceptorBean(Passing)
class PassingInterceptor(MethodInterceptor):
    def intercept(self, context : MethodInvocationContext):
        return context.proceed()

ITEMS = ["e", "f"]
ROWS = ["g"]

@Singleton
class Advised:
    @Passing
    @Executable
    def names(self) -> Iterable[str]:
        return iter(("a", "b"))

    @Passing
    @Executable
    def generated(self) -> Iterable[str]:
        yield "c"
        yield "d"

    @Passing
    @Executable
    def listed(self) -> list[str]:
        return ITEMS

    @Passing
    @Executable
    def iterable(self) -> Iterable[str]:
        return ROWS

    @Passing
    @Executable
    def lazy(self) -> Iterator[str]:
        return iter(("h", "i"))

@Singleton
class Caller:
    def __init__(self, advised: Advised):
        self.advised = advised

    @Executable
    def run(self) -> str:
        names = self.advised.names()
        first = next(names)
        second = next(names)
        lazy = self.advised.lazy()
        return "|".join([
            first + "," + second,
            ",".join(self.advised.generated()),
            str(self.advised.listed() is ITEMS),
            str(self.advised.iterable() is ROWS),
            next(lazy) + "," + next(lazy),
        ])
'''
        def context = buildContext(pythonCode)
        def advised = getBean(context, "python.Advised")
        def caller = getBean(context, "python.Caller")

        expect: "the caller reads both items of the iterator and of the generator, and a list comes back as the same object"
        caller.run() == "a,b|c,d|True|True|h,i"

        and: "a Java caller receives the elements"
        advised.getClass().getMethod("names").returnType == Iterable
        advised.getClass().getMethod("lazy").returnType == Iterator
        advised.names() as List == ["a", "b"]
        advised.generated() as List == ["c", "d"]

        cleanup:
        context?.close()
    }

    void "test the interceptors of an advised generator see each element as it was yielded, its changes to the arguments, and their changes to the result"() {
        given:
        def pythonCode = '''
from java.lang import Iterable

from jakarta.inject import Singleton
from micronaut.aop import InterceptorBean, MethodInvocationContext, Around
from micronaut.context.annotation import Executable
import java

@Around
def RecordsRows(func):
    return func

@Around
def ReadsItems(func):
    return func

@Around
def AddsResult(func):
    return func

@Around
def ReplacesResult(func):
    return func

MethodInterceptor = java.type("io.micronaut.aop.MethodInterceptor")
ArrayList = java.type("java.util.ArrayList")

SEEN = []

@InterceptorBean(RecordsRows)
class RecordsRowsInterceptor(MethodInterceptor):
    def intercept(self, context : MethodInvocationContext):
        result = context.proceed()
        SEEN.append(str([[value for value in row] for row in result]))
        return result

@InterceptorBean(ReadsItems)
class ReadsItemsInterceptor(MethodInterceptor):
    def intercept(self, context : MethodInvocationContext):
        try:
            return context.proceed()
        finally:
            SEEN.append(",".join(context.getParameterValues()[0]))

@InterceptorBean(AddsResult)
class AddsResultInterceptor(MethodInterceptor):
    def intercept(self, context : MethodInvocationContext):
        result = context.proceed()
        result.add("z")
        return result

@InterceptorBean(ReplacesResult)
class ReplacesResultInterceptor(MethodInterceptor):
    def intercept(self, context : MethodInvocationContext):
        context.proceed()
        replaced = ArrayList()
        replaced.add("r")
        replaced.add("s")
        return replaced

@Singleton
class Advised:
    @RecordsRows
    @Executable
    def rows(self) -> Iterable[list[int]]:
        row = [1]
        yield row
        row[0] = 2
        yield row

    @Executable
    def plainRows(self) -> Iterable[list[int]]:
        row = [1]
        yield row
        row[0] = 2
        yield row

    @ReadsItems
    @Executable
    def appends(self, items: list[str]) -> Iterable[str]:
        items.append("x")
        yield "a"
        items.append("y")
        yield "b"

    @ReadsItems
    @Executable
    def appendsThenRaises(self, items: list[str]) -> Iterable[str]:
        items.append("x")
        yield "a"
        items.append("y")
        raise ValueError("raised after the append")

    @AddsResult
    @Executable
    def added(self) -> Iterable[str]:
        yield "c"

    @ReplacesResult
    @Executable
    def replaced(self) -> Iterable[str]:
        yield "c"

@Singleton
class Caller:
    def __init__(self, advised: Advised):
        self.advised = advised

    @Executable
    def run(self) -> str:
        del SEEN[:]
        rows = self.advised.rows()
        first = next(rows)
        second = next(rows)
        appended = ",".join(self.advised.appends(["w"]))
        try:
            self.advised.appendsThenRaises(["w"])
            raised = "no"
        except ValueError:
            raised = "raised"
        added = self.advised.added()
        replaced = self.advised.replaced()
        return "|".join([
            str(first is second) + "," + str(first) + "," + str(type(first).__name__),
            appended,
            raised,
            next(added) + "," + next(added),
            next(replaced) + "," + next(replaced),
            ";".join(SEEN),
        ])
'''
        def context = buildContext(pythonCode)
        def advised = getBean(context, "python.Advised")
        def caller = getBean(context, "python.Caller")

        expect: "the interceptors see each row as it was yielded and what the generator appended, however it finished, and the caller reads the same row object twice and an iterator over what the interceptors returned"
        caller.run() == "True,[2],list|a,b|raised|c,z|r,s|[[1], [2]];w,x,y;w,x,y"

        and: "a Java caller reads the rows the generator yielded, as it does without advice"
        def rows = { result -> (result as List).collect { (it as List).collect { it.toString() } }.toString() }
        rows(advised.plainRows()) == "[[2], [2]]"
        rows(advised.rows()) == "[[2], [2]]"

        cleanup:
        context?.close()
    }

    void "test the caller of an advised generator yielding iterators reads the elements boxing took from them"() {
        given:
        def pythonCode = '''
from java.lang import Iterable

from jakarta.inject import Singleton
from micronaut.aop import InterceptorBean, MethodInvocationContext, Around
from micronaut.context.annotation import Executable
import java

@Around
def Passing(func):
    return func

MethodInterceptor = java.type("io.micronaut.aop.MethodInterceptor")

@InterceptorBean(Passing)
class PassingInterceptor(MethodInterceptor):
    def intercept(self, context : MethodInvocationContext):
        return context.proceed()

@Singleton
class Advised:
    @Passing
    @Executable
    def rows(self) -> Iterable[Iterable[str]]:
        yield iter(["a"])
        yield (value for value in ["b", "c"])
        yield ["d"]

@Singleton
class Caller:
    def __init__(self, advised: Advised):
        self.advised = advised

    @Executable
    def run(self) -> str:
        return "|".join(",".join(row) for row in self.advised.rows())
'''
        def context = buildContext(pythonCode)
        def caller = getBean(context, "python.Caller")

        expect: "the Python caller reads each row's elements, though boxing consumed the iterators yielded"
        caller.run() == "a|b,c|d"

        cleanup:
        context?.close()
    }


    void "test an advised Python method sees its arguments as the interceptors left them, and they see its changes"() {
        given:
        def pythonCode = '''
from collections.abc import Iterable
from datetime import date

from jakarta.inject import Singleton
from micronaut.aop import InterceptorBean, MethodInvocationContext, Around
from micronaut.context.annotation import Executable
import java

@Around
def Passing(func):
    return func

@Around
def AddsInner(func):
    return func

@Around
def ReplacesFirst(func):
    return func

@Around
def ReadsAfter(func):
    return func

MethodInterceptor = java.type("io.micronaut.aop.MethodInterceptor")
LocalDate = java.type("java.time.LocalDate")

@InterceptorBean(Passing)
class PassingInterceptor(MethodInterceptor):
    def intercept(self, context : MethodInvocationContext):
        return context.proceed()

@InterceptorBean(AddsInner)
class AddsInnerInterceptor(MethodInterceptor):
    def intercept(self, context : MethodInvocationContext):
        context.getParameterValues()[0][0].add("y")
        return context.proceed()

@InterceptorBean(ReplacesFirst)
class ReplacesFirstInterceptor(MethodInterceptor):
    def intercept(self, context : MethodInvocationContext):
        context.getParameterValues()[0][0] = LocalDate.of(2020, 1, 2)
        return context.proceed()

@InterceptorBean(ReadsAfter)
class ReadsAfterInterceptor(MethodInterceptor):
    def intercept(self, context : MethodInvocationContext):
        result = context.proceed()
        return result + "/" + ",".join(context.getParameterValues()[0])

@Singleton
class Advised:
    @Passing
    @Executable
    def joined(self, items: Iterable[str]) -> str:
        return ",".join(items)

    @Passing
    @Executable
    def joinedList(self, items: list[str]) -> str:
        return ",".join(items)

    @AddsInner
    @Executable
    def rows(self, rows: list[list[str]]) -> str:
        return ";".join(",".join(row) for row in rows)

    @ReplacesFirst
    @Executable
    def dates(self, *dates: date) -> str:
        return f"{dates[0].year}:{id(dates[1])}"

    @ReadsAfter
    @Executable
    def appends(self, items: list[str]) -> str:
        items.append("x")
        return "done"

@Singleton
class Caller:
    def __init__(self, advised: Advised):
        self.advised = advised

    @Executable
    def run(self) -> str:
        second = date(2024, 5, 7)
        items = ["a"]
        appended = self.advised.appends(items)
        return "|".join([
            self.advised.joined(name for name in ["a", "b"]),
            self.advised.joinedList(name for name in ["c", "d"]),
            self.advised.rows([["a"], ["b"]]),
            str(self.advised.dates(date(2024, 5, 6), second) == f"2020:{id(second)}"),
            appended,
            ",".join(items),
        ])
'''
        def context = buildContext(pythonCode)
        def advised = getBean(context, "python.Advised")
        def caller = getBean(context, "python.Caller")

        expect: "a generator is read once, a nested list changed in place reaches the method, an untouched vararg is the caller's own object, and an append by the method reaches the interceptor and the caller"
        caller.run() == "a,b|c,d|a,y;b|True|done/a,x|a,x"

        and: "a Java caller too"
        advised.rows([["a"], ["b"]]) == "a,y;b"

        cleanup:
        context?.close()
    }

    void "test the interceptors see what an advised Python method did to its arguments however it finishes"() {
        given:
        def pythonCode = '''
from jakarta.inject import Singleton
from micronaut.aop import InterceptorBean, MethodInvocationContext, Around
from micronaut.context.annotation import Executable
import asyncio
import java

@Around
def Passing(func):
    return func

@Around
def KeepsRow(func):
    return func

@Around
def ReadsBuffer(func):
    return func

@Around
def CatchesAndReads(func):
    return func

@Around
def ReadsOnCompletion(func):
    return func

@Around
def SubscribesTwice(func):
    return func

@Around
def KeepsSecondRow(func):
    return func

MethodInterceptor = java.type("io.micronaut.aop.MethodInterceptor")
RetriesWithFirstVarargReplaced = java.type("io.micronaut.python.aop.RetriesWithFirstVarargReplaced")
Mono = java.type("reactor.core.publisher.Mono")
Duration = java.type("java.time.Duration")
PublishedAppender = java.type("io.micronaut.python.aop.PublishedAppender")

@InterceptorBean(Passing)
class PassingInterceptor(MethodInterceptor):
    def intercept(self, context : MethodInvocationContext):
        return context.proceed()

@InterceptorBean(KeepsRow)
class KeepsRowInterceptor(MethodInterceptor):
    def intercept(self, context : MethodInvocationContext):
        row = context.getParameterValues()[0][0]
        result = context.proceed()
        return result + "/" + ",".join(row)

@InterceptorBean(ReadsBuffer)
class ReadsBufferInterceptor(MethodInterceptor):
    def intercept(self, context : MethodInvocationContext):
        result = context.proceed()
        buffers = context.getParameterValues()[0]
        return result + "/" + str(buffers[0][0]) + "," + str(buffers[1][0])

@InterceptorBean(CatchesAndReads)
class CatchesAndReadsInterceptor(MethodInterceptor):
    def intercept(self, context : MethodInvocationContext):
        try:
            return context.proceed()
        except ValueError:
            return "caught/" + ",".join(context.getParameterValues()[0])

@InterceptorBean(ReadsOnCompletion)
class ReadsOnCompletionInterceptor(MethodInterceptor):
    def intercept(self, context : MethodInvocationContext):
        stage = context.proceed()
        return stage.thenApply(lambda result: result + "/" + ",".join(context.getParameterValues()[0]))

@InterceptorBean(KeepsSecondRow)
class KeepsSecondRowInterceptor(MethodInterceptor):
    def intercept(self, context : MethodInvocationContext):
        row = context.getParameterValues()[0][1]
        result = context.proceed()
        return result + "/" + ",".join(row)

@InterceptorBean(SubscribesTwice)
class SubscribesTwiceInterceptor(MethodInterceptor):
    def intercept(self, context : MethodInvocationContext):
        published = context.proceed()
        items = context.getParameterValues()[0]
        # bounded waits: a subscription that stalls fails here, not by hanging the spec
        first = getattr(Mono, "from")(published).map(lambda result: result + "/" + ",".join(items)).block(Duration.ofSeconds(10))
        items.add("i")
        second = getattr(Mono, "from")(published).block(Duration.ofSeconds(10))
        return Mono.just(first + "/" + second + "/" + ",".join(items))

@Singleton
class Advised:
    @Passing
    @Executable
    def size(self, value: object) -> int:
        return len(value)

    @Passing
    @Executable
    def echo(self, value: object) -> object:
        return value

    @KeepsRow
    @Executable
    def appendsToRow(self, rows: list[list[str]]) -> str:
        rows[0].append("x")
        return "done"

    @ReadsBuffer
    @Executable
    def fills(self, *buffers: bytearray) -> str:
        buffers[1][0] = 65
        return "done"

    @CatchesAndReads
    @Executable
    def appendsThenFails(self, items: list[str]) -> str:
        items.append("x")
        raise ValueError("failed after the append")

    @Passing
    @Executable
    def appendsThenRaises(self, items: list[str]) -> str:
        items.append("x")
        raise ValueError("raised after the append")

    @ReadsOnCompletion
    @Executable
    async def appendsLater(self, items: list[str]) -> str:
        await asyncio.sleep(0)
        items.append("x")
        return "done"

    @RetriesWithFirstVarargReplaced
    @Executable
    def fillsAndReads(self, *buffers: bytearray) -> str:
        buffers[1][0] = 65
        return bytes(buffers[0]).decode()

    @KeepsSecondRow
    @Executable
    def replacesFirstAppendsSecond(self, rows: list[list[str]]) -> str:
        rows[0] = []
        rows[1].append("x")
        return "done"

    @KeepsRow
    @Executable
    def appendsAndReverses(self, rows: list[list[str]]) -> str:
        rows[0].append("x")
        rows.reverse()
        return "done"

@Singleton
class AdvisedPublisher(PublishedAppender):
    @SubscribesTwice
    @Executable
    async def appendsPublished(self, items: list[str]) -> str:
        await asyncio.sleep(0)
        items.append("x")
        return "done"

@Singleton
class Caller:
    def __init__(self, advised: Advised):
        self.advised = advised

    @Executable
    def run(self) -> str:
        rows = [["a"], ["b"]]
        buffers = [bytearray(b"a"), bytearray(b"b")]
        failing = ["a"]
        raising = ["a"]
        try:
            self.advised.appendsThenRaises(raising)
            raised = "not raised"
        except ValueError as e:
            raised = str(e)
        return "|".join([
            self.advised.appendsToRow(rows),
            ";".join(",".join(row) for row in rows),
            self.advised.fills(*buffers),
            bytes(buffers[0]).decode() + bytes(buffers[1]).decode(),
            self.advised.appendsThenFails(failing),
            ",".join(failing),
            raised,
            ",".join(raising),
        ])

    @Executable
    async def runAsync(self) -> str:
        items = ["a"]
        result = await self.advised.appendsLater(items)
        return result + "|" + ",".join(items)

    @Executable
    def retriesAndReorders(self) -> str:
        rows = [["a"], ["b"]]
        row = ["a"]
        return "|".join([
            self.advised.fillsAndReads(bytearray(b"a"), bytearray(b"b")),
            self.advised.appendsAndReverses(rows),
            ";".join(",".join(row) for row in rows),
            self.advised.replacesFirstAppendsSecond([row, row]),
        ])
'''
        def context = buildContext(pythonCode)
        // a Java interceptor: it retries with proceed(this), which needs the instance in the chain
        context.registerBeanDefinition(
                RuntimeBeanDefinition.builder(new RetriesWithFirstVarargReplacedInterceptor())
                    .singleton(true)
                    .exposedTypes(Interceptor.class, RetriesWithFirstVarargReplacedInterceptor.class)
                    .build()
        )
        def advised = getBean(context, "python.Advised")
        def caller = getBean(context, "python.Caller")

        expect: "a row the interceptor kept, a buffer passed as a vararg and a list the method changed before it raised follow the method, and the exception reaches the caller"
        caller.run() == "done/a,x|a,x;b|done/97,65|aA|caught/a,x|a,x|raised after the append|a,x"

        and: "an interceptor reading the arguments when the operation of an async def completes sees what its body did"
        caller.runAsync().toCompletableFuture().get(10, TimeUnit.SECONDS) == "done/a,x|a,x"

        and: "a retry passes the vararg an interceptor replaced, not the caller's, after the method changed another; a row the interceptor kept follows it after the method reordered the rows, and the second copy of a row passed twice follows it after the method replaced the first"
        caller.retriesAndReorders() == "Z/Z|done/a,x|b;a,x|done/a,x"

        and: "the arguments of an async def returning a publisher follow its body once, before the result reaches a subscriber, and a later subscription keeps what the interceptor changed since"
        Mono.from(context.getBean(PublishedAppender).appendsPublished(["a"])).block(Duration.ofSeconds(10)) == "done/a,x/done/a,x,i"

        when: "a Java list reaches an Object parameter and the method only reads it"
        def names = new ArrayList<Object>(["a", "b"])

        then: "the caller's list keeps its elements"
        advised.size(names) == 2
        names == ["a", "b"]

        when: "a Java list holding itself is passed and returned"
        def cyclic = new ArrayList<Object>()
        cyclic.add("a")
        cyclic.add(cyclic)

        then:
        advised.size(cyclic) == 2
        advised.echo(cyclic).is(cyclic)
        cyclic.size() == 2

        cleanup:
        context?.close()
    }

}
