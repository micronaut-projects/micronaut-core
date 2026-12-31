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

import io.micronaut.context.python.PythonContextRuntime
import io.micronaut.http.annotation.Post
import io.micronaut.http.client.HttpClient
import io.micronaut.inject.ast.ClassElement
import io.micronaut.inject.ast.ElementQuery
import io.micronaut.inject.qualifiers.Qualifiers
import io.micronaut.python.annotation.processing.test.constants.CustomSerde
import io.micronaut.python.annotation.processing.test.constants.CustomSerializer
import io.micronaut.python.compiler.PyronautCompiler
import io.micronaut.runtime.server.EmbeddedServer
import jakarta.inject.Named

/**
 * Decorator members can reference Java class constants, Python module or class constants and classes.
 */
class AnnotationConstantMemberSpec extends AbstractPythonTypeElementSpec {

    void "test a Java class constant as a qualifier member"() {
        given:
        def context = buildContext('''
from typing import Annotated

from jakarta.inject import Named, Singleton
from io.micronaut.python.annotation.processing.test.constants import MapperNames

@Singleton
@Named(MapperNames.PROPERTIES)
class PropertiesMapper:
    def name(self) -> str:
        return "properties"

@Singleton
@Named("json")
class JsonMapper:
    def name(self) -> str:
        return "json"

@Singleton
class MapperService:
    def __init__(self, mapper: Annotated[PropertiesMapper, Named(MapperNames.PROPERTIES)]):
        self.mapper = mapper

    def mapper_name(self) -> str:
        return self.mapper.name()
''')

        expect:
        getBeanDefinition(context, "python.PropertiesMapper").getAnnotationMetadata().stringValue(Named).get() == "properties"
        getBean(context, "python.PropertiesMapper", Qualifiers.byName("properties")).asPolyglotValue().invokeMember("name").asString() == "properties"
        getBean(context, "python.MapperService").asPolyglotValue().invokeMember("mapper_name").asString() == "properties"

        cleanup:
        context?.close()
    }

    void "test module and class constants as route members"() {
        given:
        def context = buildContext('''
from micronaut.http.annotation import Controller, Get, Post

BOOKS_PATH = "/books"
LIST_PATH = "/list"

@Controller(BOOKS_PATH)
class BookController:
    SAVE_PATH = "/save"

    @Get(LIST_PATH)
    def list(self) -> str:
        return "list"

    @Post(SAVE_PATH)
    def save(self) -> str:
        return "saved"
''', true)
        def embeddedServer = context.getBean(EmbeddedServer)
        embeddedServer.start()
        def client = context.createBean(HttpClient, embeddedServer.URL).toBlocking()

        expect:
        client.retrieve("/books/list") == "list"
        client.retrieve(io.micronaut.http.HttpRequest.POST("/books/save", "")) == "saved"

        cleanup:
        client.close()
        context?.close()
    }

    void "test a Java class constant as a route member and an int member"() {
        given:
        def context = buildContext('''
from micronaut.http.annotation import Controller, Get
from micronaut.core.annotation import Order
from io.micronaut.python.annotation.processing.test.constants import MapperNames

@Controller("/mappers")
@Order(MapperNames.MAX_RETRIES)
class MapperController:

    @Get(MapperNames.PROPERTIES)
    def properties(self) -> str:
        return "properties"
''', true)
        def embeddedServer = context.getBean(EmbeddedServer)
        embeddedServer.start()
        def client = context.createBean(HttpClient, embeddedServer.URL).toBlocking()

        expect:
        client.retrieve("/mappers/properties") == "properties"
        getBeanDefinition(context, "python.MapperController").intValue(io.micronaut.core.annotation.Order).getAsInt() == 3

        cleanup:
        client.close()
        context?.close()
    }

    void "test a class-valued member references a Python or Java class"() {
        given:
        def context = buildContext('''
from dataclasses import dataclass
from typing import Annotated

from micronaut.core.annotation import Introspected
from io.micronaut.python.annotation.processing.test.constants import CustomSerde, CustomSerializer, MapperNames

class ReversePointSerde:
    def serialize(self, value: str) -> str:
        return value[::-1]

@Introspected
@dataclass
class Point:
    x: int
    y: int

@Introspected
@dataclass
class Place:
    point: Annotated[
        Point,
        CustomSerde.Serializable(using=ReversePointSerde),
        CustomSerde.Deserializable(using=ReversePointSerde),
    ]
    other: Annotated[Point, CustomSerializer(using=MapperNames, name="other")]
    custom: Annotated[Point, CustomSerializer(using=ReversePointSerde)]
    plain: Point
''')
        def introspection = getBeanIntrospection(context, "python.Place")

        expect: "nested annotations with a class-valued member on an attribute"
        introspection.getRequiredProperty("point", Object).getAnnotation(CustomSerde.Serializable).annotationClassValue("using").get().name == "python.ReversePointSerde"
        introspection.getRequiredProperty("point", Object).getAnnotation(CustomSerde.Deserializable).annotationClassValue("using").get().name == "python.ReversePointSerde"
        introspection.getConstructorArguments()[0].getAnnotationMetadata().getAnnotation(CustomSerde.Serializable).annotationClassValue("using").get().name == "python.ReversePointSerde"

        and: "a Java class and a Python class as the value of a class member"
        introspection.getRequiredProperty("other", Object).getAnnotation(CustomSerializer).annotationClassValue("using").get().name == "io.micronaut.python.annotation.processing.test.constants.MapperNames"
        introspection.getRequiredProperty("other", Object).stringValue(CustomSerializer, "name").get() == "other"
        introspection.getRequiredProperty("custom", Object).getAnnotation(CustomSerializer).annotationClassValue("using").get().name == "python.ReversePointSerde"
        !introspection.getRequiredProperty("plain", Object).hasAnnotation(CustomSerializer)
        !introspection.getRequiredProperty("plain", Object).hasAnnotation(CustomSerde.Serializable)

        cleanup:
        context?.close()
    }

    void "test a class attribute of a Python class from another compilation is left to the runtime"() {
        when: "the generated class of the other compilation declares no field for the attribute"
        def routes = buildClassElement('''
from micronaut.http.annotation import Controller, Post
from io.micronaut.python.annotation.processing.test.constants import GeneratedPaths

@Controller("/generated")
class GeneratedController:

    @Post(GeneratedPaths.SAVE_PATH)
    def save(self) -> str:
        return "saved"
''', "GeneratedController") { ClassElement element ->
            element.getEnclosedElements(ElementQuery.ALL_METHODS.named("save")).collect { it.stringValue(Post).orElse(null) }
        }

        then: "compilation succeeds; the value is resolved when the Python module loads"
        routes.size() == 1

        when: "a decorator default and a ** expansion name an unresolvable member"
        buildContext('''
from jakarta.inject import Named, Singleton
from io.micronaut.python.annotation.processing.test.constants import MapperNames

@Singleton
@Named(**{"value": MapperNames.MISSING})
class PropertiesMapper:
    pass
''')

        then:
        def e = thrown(RuntimeException)
        e.message.contains("MapperNames.MISSING")
        e.message.contains("[value]")
        e.message.contains("Named")
    }

    void "test an unresolvable constant member reports the member"() {
        when:
        buildContext('''
from jakarta.inject import Named, Singleton
from io.micronaut.python.annotation.processing.test.constants import MapperNames

@Singleton
@Named(MapperNames.MISSING)
class PropertiesMapper:
    pass
''')

        then:
        def e = thrown(RuntimeException)
        e.message.contains("MapperNames.MISSING")
        e.message.contains("value")
        e.message.contains("Named")
    }

    void "test a computed annotation argument is reported rather than silently emitted"() {
        when: "an argument that has to be evaluated to have a value"
        buildContext('''
from jakarta.inject import Named, Singleton

PREFIX = "mapper"


@Singleton
@Named(str(PREFIX))
class PropertiesMapper:
    pass
''')

        then: "the expression, the member and the annotation are all named"
        def e = thrown(RuntimeException)
        e.message.contains("str(PREFIX)")
        e.message.contains("[value]")
        e.message.contains("Named")
        e.message.contains("not a compile-time constant")
    }

    void "test a module-level call of a Python callable with computed arguments is left to the runtime"() {
        given: "settings read from the environment at import time, positionally, by keyword and with an annotated target"
        def context = buildContext('''
import os
from datetime import timedelta
from pathlib import Path

from jakarta.inject import Singleton

STATE = Path(os.environ.get("MICRONAUT_PYTHON_TEST_UNSET_STATE", "/tmp/state"))
TIMEOUT = timedelta(seconds=int(os.environ.get("MICRONAUT_PYTHON_TEST_UNSET_TIMEOUT", "5")))
CACHE: Path = Path(os.environ.get("MICRONAUT_PYTHON_TEST_UNSET_CACHE", "/tmp/cache"))


@Singleton
class StateStore:
    def state(self) -> str:
        return (STATE / "store").as_posix()

    def timeout(self) -> int:
        return int(TIMEOUT.total_seconds())

    def cache(self) -> str:
        return CACHE.as_posix()
''')
        def store = getBean(context, "python.StateStore").asPolyglotValue()

        expect: "compilation succeeds and the module evaluates the calls when it loads"
        store.invokeMember("state").asString() == "/tmp/state/store"
        store.invokeMember("timeout").asInt() == 5
        store.invokeMember("cache").asString() == "/tmp/cache"

        cleanup:
        context?.close()
    }

    void "test a decorator from a Python library with a computed argument is left to the runtime"() {
        given:
        def context = buildContext('''
import os
from functools import lru_cache

from jakarta.inject import Singleton


@Singleton
class Squares:
    @lru_cache(maxsize=int(os.environ.get("MICRONAUT_PYTHON_TEST_UNSET_SIZE", "8")))
    def square(self, value: int) -> int:
        return value * value
''')

        expect:
        getBean(context, "python.Squares").asPolyglotValue().invokeMember("square", 3).asInt() == 9

        cleanup:
        context?.close()
    }

    void "test a computed argument of a Java annotation bound to a name is still reported"() {
        when:
        buildContext('''
import os
from jakarta.inject import Named, Singleton

ALIAS = Named(os.environ.get("MICRONAUT_PYTHON_TEST_UNSET_NAME", "mapper"))


@Singleton
class PropertiesMapper:
    pass
''')

        then: "the error says what to write instead"
        def e = thrown(RuntimeException)
        e.message.contains("os.environ.get(")
        e.message.contains("Named")
        e.message.contains("not a compile-time constant")
        e.message.contains("bound to a literal")
    }

    void "test an annotation imported through a facade module and bound to a name is still reported"() {
        when:
        buildContext('''
from typing import Annotated
from facadetest import inject

ALIAS = inject.Named("mapper")


@inject.Singleton
class PropertiesMapper:
    def __init__(self, value: Annotated[str, ALIAS]):
        self.value = value
''')

        then:
        def e = thrown(RuntimeException)
        e.message.contains("ALIAS")
        e.message.contains("Write the annotation inline")
    }

    void "test a qualified call whose last name is also a decorator of the module is left to the runtime"() {
        given: "a decorator named Path, and pathlib.Path called with a computed argument"
        def context = buildContext('''
import os
import pathlib

from jakarta.inject import Singleton
from micronaut.core.bind.annotation import Bindable


@Bindable
def Path(value: str = ""):
    def decorator(target):
        return target
    return decorator


STATE = pathlib.Path(os.environ.get("MICRONAUT_PYTHON_TEST_UNSET_STATE", "/tmp/state"))


@Singleton
class StateStore:
    def state(self) -> str:
        return STATE.as_posix()
''')

        expect:
        getBean(context, "python.StateStore").asPolyglotValue().invokeMember("state").asString() == "/tmp/state"

        cleanup:
        context?.close()
    }

    void "test a qualified call whose last name is a decorator imported from another Python file is left to the runtime"() {
        given: "Path decorators in other files, and pathlib.Path called with a computed argument once pathlib is rebound"
        def tempDir = File.createTempDir("python-qualified-call", "")
        def annotationsDir = new File(tempDir, "annotations")
        def beansDir = new File(tempDir, "beans")
        annotationsDir.mkdirs()
        beansDir.mkdirs()
        new File(annotationsDir, "defaults.py").text = '''\
from micronaut.core.bind.annotation import Bindable


@Bindable
def Path(value: str = ""):
    def decorator(target):
        return target
    return decorator
'''
        new File(annotationsDir, "paths.py").text = '''\
def micronaut_annotation(name, repeated=None, annotationTypeTarget=False):
    def decorator(func):
        return func
    return decorator


@micronaut_annotation("paths.Path")
def Path(value: str = ""):
    def decorator(target):
        return target
    return decorator
'''
        // a module of the application bound to pathlib, then rebound to the standard library's pathlib
        new File(beansDir, "state.py").text = '''\
import os
import annotations.paths as pathlib
import pathlib

from jakarta.inject import Singleton
from annotations.defaults import Path

STATE = pathlib.Path(os.environ.get("MICRONAUT_PYTHON_TEST_UNSET_STATE", "/tmp/state"))


@Singleton
class StateStore:
    def state(self) -> str:
        return STATE.as_posix()
'''

        when:
        PythonContextRuntime.resetContext()
        def classLoader = PyronautCompiler.builder()
            .pythonSrc(tempDir.absolutePath)
            .build()
            .buildClassLoader()

        then: "compilation succeeds"
        classLoader != null

        cleanup:
        tempDir?.deleteDir()
        PythonContextRuntime.resetContext()
    }

    void "test a nested Java annotation reached through its imported outer type and bound to a name is reported"() {
        when: "only CustomSerde is imported"
        buildContext('''
from typing import Annotated
from jakarta.inject import Singleton
from io.micronaut.python.annotation.processing.test.constants import CustomSerde


class ReversePointSerde:
    pass


ALIAS = CustomSerde.Serializable(using=ReversePointSerde)


@Singleton
class PropertiesMapper:
    def __init__(self, value: Annotated[str, ALIAS]):
        self.value = value
''')

        then:
        def e = thrown(RuntimeException)
        e.message.contains("ALIAS")
        e.message.contains("CustomSerde.Serializable(")
        e.message.contains("Write the annotation inline")
    }

    void "test an annotation function imported from another Python file and bound to a name is reported"() {
        given: "nested_ann declares the annotation defaults.Nested in another file"
        def tempDir = File.createTempDir("python-annotation-alias", "")
        def annotationsDir = new File(tempDir, "annotations")
        def beansDir = new File(tempDir, "beans")
        annotationsDir.mkdirs()
        beansDir.mkdirs()
        new File(annotationsDir, "defaults.py").text = '''\
def micronaut_annotation(name, repeated=None, annotationTypeTarget=False):
    def decorator(func):
        return func
    return decorator


@micronaut_annotation("defaults.Nested")
def nested_ann(name: str = "nested"):
    def decorator(target):
        return target
    return decorator
'''
        new File(beansDir, "mappers.py").text = '''\
from typing import Annotated
from jakarta.inject import Singleton
from annotations.defaults import nested_ann

ALIAS = nested_ann("mapper")


@Singleton
class PropertiesMapper:
    def __init__(self, value: Annotated[str, ALIAS]):
        self.value = value
'''

        when:
        PythonContextRuntime.resetContext()
        PyronautCompiler.builder()
            .pythonSrc(tempDir.absolutePath)
            .build()
            .buildClassLoader()

        then:
        def e = thrown(RuntimeException)
        e.message.contains("ALIAS")
        e.message.contains("nested_ann(\'mapper\')")
        e.message.contains("Write the annotation inline")

        cleanup:
        tempDir?.deleteDir()
        PythonContextRuntime.resetContext()
    }

    void "test an annotation function called through its imported Python module and bound to a name is reported: #moduleImport"() {
        given: "nested_ann called as defs.nested_ann, beside a pathlib.Path call with a computed argument"
        def tempDir = File.createTempDir("python-annotation-module-alias", "")
        def annotationsDir = new File(tempDir, "annotations")
        def beansDir = new File(tempDir, "beans")
        annotationsDir.mkdirs()
        beansDir.mkdirs()
        new File(annotationsDir, "defaults.py").text = '''\
def micronaut_annotation(name, repeated=None, annotationTypeTarget=False):
    def decorator(func):
        return func
    return decorator


@micronaut_annotation("defaults.Nested")
def nested_ann(name: str = "nested"):
    def decorator(target):
        return target
    return decorator
'''
        new File(beansDir, "mappers.py").text = '''\
import os
import pathlib
from typing import Annotated
from jakarta.inject import Singleton
from annotations.defaults import nested_ann
MODULE_IMPORT


def helper():
    # binds a local of helper, not the module's defs
    import pathlib as defs
    return defs


STATE = pathlib.Path(os.environ.get("MICRONAUT_PYTHON_TEST_UNSET_STATE", "/tmp/state"))
ALIAS = defs.nested_ann("mapper")


@Singleton
class PropertiesMapper:
    def __init__(self, value: Annotated[str, ALIAS]):
        self.value = value
'''.replace("MODULE_IMPORT", moduleImport)

        when:
        PythonContextRuntime.resetContext()
        PyronautCompiler.builder()
            .pythonSrc(tempDir.absolutePath)
            .build()
            .buildClassLoader()

        then: "the alias is reported, and the pathlib.Path call is left to the runtime"
        def e = thrown(RuntimeException)
        e.message.contains("ALIAS")
        e.message.contains("defs.nested_ann(\'mapper\')")
        e.message.contains("Write the annotation inline")
        !e.message.contains("compile-time constant")

        cleanup:
        tempDir?.deleteDir()
        PythonContextRuntime.resetContext()

        where:
        moduleImport << [
            "import annotations.defaults as defs",
            "from annotations import defaults as defs"
        ]
    }

    void "test an annotation bound to a name is reported rather than dropped"() {
        when: "an annotation factored out into a module-level name, which reads like de-duplication"
        buildContext('''
from typing import Annotated
from jakarta.inject import Named, Singleton

ALIAS = Named("mapper")


@Singleton
class PropertiesMapper:
    def __init__(self, value: Annotated[str, ALIAS]):
        self.value = value
''')

        then: "the name, what it is bound to, and the remedy"
        def e = thrown(RuntimeException)
        e.message.contains("ALIAS")
        e.message.contains("Named(\'mapper\')")
        e.message.contains("Write the annotation inline")
    }
}
