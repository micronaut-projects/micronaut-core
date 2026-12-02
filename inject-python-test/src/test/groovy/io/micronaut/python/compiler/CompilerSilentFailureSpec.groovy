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
package io.micronaut.python.compiler

import io.micronaut.context.ApplicationContext
import io.micronaut.http.HttpRequest
import io.micronaut.http.MediaType
import io.micronaut.http.client.HttpClient
import io.micronaut.runtime.server.EmbeddedServer
import io.micronaut.context.python.PythonContextRuntime
import io.micronaut.python.processing.PythonAnnotationProcessor
import io.micronaut.python.processing.staticcompile.StaticCompilationDecision
import io.micronaut.python.processing.staticcompile.StaticCompilationMode
import spock.lang.Specification
import spock.lang.Unroll

import java.lang.reflect.Modifier

/**
 * Failures of the Python compiler that used to be silent or opaque: a Python package coinciding
 * with an imported Java package, a Java import outside the Micronaut packages, and two
 * definitions of one generated Java class.
 */
class CompilerSilentFailureSpec extends Specification {

    File srcDir
    File targetDir

    def setup() {
        srcDir = File.createTempDir("python-silent-failure-src", "")
        targetDir = File.createTempDir("python-silent-failure-target", "")
        PythonContextRuntime.resetContext()
    }

    def cleanup() {
        PythonContextRuntime.resetContext()
        srcDir.deleteDir()
        targetDir.deleteDir()
    }

    def "a Python package coinciding with an imported Java package serves the Java members from its initializer"() {
        given: "a module in the package micronaut.context, which is also imported as a Java package with a sub-package"
        writeSource("micronaut/context/helper.py", '''
from jakarta.inject import Singleton
from micronaut.context import ApplicationContext
from micronaut.context.annotation import Executable


@Singleton
class Helper:
    def __init__(self, context: ApplicationContext):
        self.context = context

    @Executable
    def value(self) -> str:
        return "ok" if self.context is not None else "missing"

    @Executable
    def probes(self) -> str:
        import sys
        namespace = {}
        exec('from micronaut.context import *', namespace)
        import micronaut.context.ApplicationContext
        import micronaut.context as pkg
        # a Java member the initializer serves is bound on the package, so it resolves once; a class the
        # class path lacks keeps the identity of its facade, as the generated package bindings did
        import micronaut_java_imports
        micronaut_java_imports._micronaut_java_imports().members['micronaut.context']['Missing'] = ('missing.Type', 'class')
        missing = pkg.Missing
        return ';'.join([
            'star_java=' + str('ApplicationContext' in namespace and 'annotation' in namespace),
            'star_python=' + str('Helper' in namespace),
            'type_module_keeps_class=' + str(not isinstance(pkg.ApplicationContext, type(sys)) and getattr(pkg.ApplicationContext, 'class').getName() == 'io.micronaut.context.ApplicationContext'),
            'member_binds=' + str('ApplicationContext' in vars(pkg)),
            'missing_class_binds=' + str('Missing' in vars(pkg) and missing is pkg.Missing),
            'missing_class_facade=' + str(type(missing).__name__ == '_MicronautJavaType'),
        ])
''')

        when:
        compile()
        def members = packageMembers(vfsFile("micronaut/context"))
        def manifest = JavaImportsManifest.read(targetDir)

        then: "the application module is the package's only contribution; the Java members are recorded for the runtime, which the initializer falls back to (a module importing a Java type from its own package while it initializes is served that way too)"
        members.contains("from .helper import Helper")
        !members.contains("ApplicationContext")
        vfsFile("micronaut/context/__init__.py").text.contains("__micronaut_merge_members")
        vfsFile("micronaut/context/__init__.py").text.contains("__micronaut_java_package_attribute")
        vfsFile("micronaut/context/helper.py").exists()
        !vfsFile("micronaut/context/annotation").exists()
        manifest.packages["micronaut.context"] == "io.micronaut.context"
        manifest.packages["micronaut.context.annotation"] == "io.micronaut.context.annotation"
        manifest.member("micronaut.context", "ApplicationContext") == ["io.micronaut.context.ApplicationContext", "interface"]
        manifest.member("micronaut.context.annotation", "Executable") == ["io.micronaut.context.annotation.Executable", "annotation"]

        when: "the application starts"
        def classLoader = new URLClassLoader(targetDir.toURI().toURL())
        def context = ApplicationContext.builder().classLoader(classLoader).build().start()
        def helper = context.getBean(classLoader.loadClass("micronaut.context.Helper"))

        then:
        helper.value() == "ok"

        and: "a star import binds the Java members and sub-packages next to the Python members, importing a type's module keeps the type on the package, and a resolved member (a facade of an absent class included) is bound on the package"
        helper.probes() == "star_java=True;star_python=True;type_module_keeps_class=True;member_binds=True;missing_class_binds=True;missing_class_facade=True"

        cleanup:
        context?.close()
        classLoader?.close()
    }

    def "a module directly inside an imported Java package path is compiled and its package serves the Java members"() {
        given: "a module in the package jakarta.inject, which is imported for its annotations"
        writeSource("jakarta/inject/registry.py", '''
from jakarta.inject import Singleton
from micronaut.context.annotation import Executable


@Singleton
class Registry:
    @Executable
    def value(self) -> str:
        return "registered"
''')

        when:
        compile()
        def members = packageMembers(vfsFile("jakarta/inject"))

        then:
        !members.contains("Singleton")
        members.contains("from .registry import Registry")
        vfsFile("jakarta/inject/__init__.py").text.contains("__micronaut_merge_members")
        JavaImportsManifest.read(targetDir).member("jakarta.inject", "Singleton") == ["jakarta.inject.Singleton", "annotation"]

        when:
        def classLoader = new URLClassLoader(targetDir.toURI().toURL())
        def context = ApplicationContext.builder().classLoader(classLoader).build().start()
        def registry = context.getBean(classLoader.loadClass("jakarta.inject.Registry"))

        then:
        registry.value() == "registered"

        cleanup:
        context?.close()
        classLoader?.close()
    }

    def "a module named like a Java type imported from its package is reported"() {
        given:
        writeSource("jakarta/inject/Singleton.py", '''
from jakarta.inject import Singleton


@Singleton
class Registry:
    pass
''')

        when:
        compile()

        then:
        def e = thrown(RuntimeException)
        e.message.contains("Python source [jakarta/inject/Singleton.py] is named like the Java type [jakarta.inject.Singleton] imported from its package")
    }

    def "importing a Java class outside the Micronaut packages compiles the module and its bean"() {
        given:
        writeSource("app/logging_service.py", '''
from jakarta.inject import Singleton
from micronaut.context.annotation import Executable
from org.slf4j import LoggerFactory

LOG = LoggerFactory.getLogger("app.logging_service")


@Singleton
class LoggingService:
    @Executable
    def value(self) -> str:
        LOG.info("value requested")
        return "logged"
''')

        when:
        compile()

        then:
        new File(targetDir, "app/LoggingService.class").exists()
        JavaImportsManifest.read(targetDir).member("org.slf4j", "LoggerFactory") == ["org.slf4j.LoggerFactory", "class"]
        !vfsFile("org").exists()

        when:
        def classLoader = new URLClassLoader(targetDir.toURI().toURL())
        def context = ApplicationContext.builder().classLoader(classLoader).build().start()
        def service = context.getBean(classLoader.loadClass("app.LoggingService"))

        then:
        service.value() == "logged"

        cleanup:
        context?.close()
        classLoader?.close()
    }

    def "two top-level classes of one name in one package are a compile error instead of overwriting each other"() {
        given:
        writeSource("app/first.py", '''
from jakarta.inject import Singleton


@Singleton
class Service:
    def value(self) -> str:
        return "first"
''')
        writeSource("app/second.py", '''
from jakarta.inject import Singleton


@Singleton
class Service:
    def value(self) -> str:
        return "second"
''')

        when:
        compile()

        then:
        def e = thrown(RuntimeException)
        e.message.contains("Duplicate Python type [app.Service]")
        e.message.contains("first.py")
        e.message.contains("second.py")
    }

    def "a module of decorated functions named like a class of another module is a compile error"() {
        given:
        writeSource("app/service.py", '''
from micronaut.context.annotation import Executable


@Executable
def run() -> str:
    return "run"
''')
        writeSource("app/models.py", '''
class Service:
    pass
''')

        when:
        compile()

        then:
        def e = thrown(RuntimeException)
        e.message.contains("Duplicate Python type [app.Service]")
    }

    def "module-level assignments named like a class of another module do not conflict"() {
        given:
        writeSource("app/service.py", '''
NAME = "service"
''')
        writeSource("app/models.py", '''
from jakarta.inject import Singleton


@Singleton
class Service:
    def value(self) -> str:
        return "service"
''')

        when:
        compile()

        then:
        new File(targetDir, "app/Service.class").exists()
    }

    def "module-private helper classes of one name in several modules of a package compile and run"() {
        given: "two modules each defining a plain Helper next to the service using it"
        writeSource("app/a.py", '''
from jakarta.inject import Singleton
from micronaut.context.annotation import Executable


class Helper:
    def name(self) -> str:
        return "a"


@Singleton
class ServiceA:
    @Executable
    def value(self) -> str:
        return Helper().name()
''')
        writeSource("app/b.py", '''
from dataclasses import dataclass
from jakarta.inject import Singleton
from micronaut.context.annotation import Executable


@dataclass
class Helper:
    suffix: str = "b"

    def name(self) -> str:
        return self.suffix


@Singleton
class ServiceB:
    @Executable
    def value(self) -> str:
        return Helper().name()
''')

        when:
        compile()
        def classLoader = new URLClassLoader(targetDir.toURI().toURL())
        def context = ApplicationContext.builder().classLoader(classLoader).build().start()

        then:
        context.getBean(classLoader.loadClass("app.ServiceA")).value() == "a"
        context.getBean(classLoader.loadClass("app.ServiceB")).value() == "b"

        cleanup:
        context?.close()
        classLoader?.close()
    }

    def "renaming, adding and removing a class in an incremental re-compile keeps the package loadable"() {
        given: "a package with a plain class and an unrelated sibling module whose bean reads the package members"
        def cacheDir = File.createTempDir("python-silent-failure-cache", "")
        writeSource("bookshelf/widget.py", '''
class Widget:
    pass
''')
        writeSource("bookshelf/other.py", '''
from jakarta.inject import Singleton
from micronaut.context.annotation import Executable


@Singleton
class Shelf:
    @Executable
    def members(self) -> str:
        import bookshelf
        return ','.join(name for name in ['Widget', 'Gadget', 'Sprocket'] if hasattr(bookshelf, name))
''')

        expect:
        compileIncrementally(cacheDir)
        shelfMembers() == "Widget"

        when: "the class is renamed"
        writeSource("bookshelf/widget.py", '''
class Gadget:
    pass
''')
        compileIncrementally(cacheDir)

        then:
        shelfMembers() == "Gadget"

        when: "a class is added"
        writeSource("bookshelf/widget.py", '''
class Gadget:
    pass


class Sprocket:
    pass
''')
        compileIncrementally(cacheDir)

        then:
        shelfMembers() == "Gadget,Sprocket"

        when: "a class is removed"
        writeSource("bookshelf/widget.py", '''
class Sprocket:
    pass
''')
        compileIncrementally(cacheDir)

        then:
        shelfMembers() == "Sprocket"

        cleanup:
        cacheDir?.deleteDir()
    }

    def "an annotated class of one name wins over a plain class of another module whatever the module order"() {
        given: "the plain class sorts after the bean"
        writeSource("app/${beanModule}.py", '''
from jakarta.inject import Singleton
from micronaut.context.annotation import Executable


@Singleton
class Service:
    @Executable
    def value(self) -> str:
        return "bean"
''')
        writeSource("app/${plainModule}.py", '''
class Service:
    def value(self) -> str:
        return "plain"
''')

        when:
        compile()
        def classLoader = new URLClassLoader(targetDir.toURI().toURL())
        def context = ApplicationContext.builder().classLoader(classLoader).build().start()

        then:
        context.getBean(classLoader.loadClass("app.Service")).value() == "bean"

        cleanup:
        context?.close()
        classLoader?.close()

        where:
        beanModule | plainModule
        "a"        | "b"
        "b"        | "a"
    }

    def "a class annotated with an application-defined decorator conflicts with another annotated class"() {
        given:
        writeSource("app/timed.py", '''
from micronaut.aop import Around


@Around
def Timed(func):
    return func
''')
        writeSource("app/first.py", '''
from .timed import Timed


@Timed
class Job:
    def run(self) -> str:
        return "first"
''')
        writeSource("app/second.py", '''
from jakarta.inject import Singleton


@Singleton
class Job:
    def run(self) -> str:
        return "second"
''')

        when:
        compile()

        then:
        def e = thrown(RuntimeException)
        e.message.contains("Duplicate Python type [app.Job]")
    }

    def "a class and a module of decorated functions of one name clash in the default package too"() {
        given:
        writeSource("service.py", '''
from micronaut.context.annotation import Executable


@Executable
def run() -> str:
    return "run"
''')
        writeSource("models.py", '''
from jakarta.inject import Singleton


@Singleton
class Service:
    pass
''')

        when:
        compile()

        then:
        def e = thrown(RuntimeException)
        e.message.contains("Duplicate Python type [python.Service]")
    }

    def "a module with a route and a class named like the module is generated as the Java class <Name>Module"() {
        given: "bookshelf/widget.py and its class Widget would both map to bookshelf.Widget"
        writeSource("bookshelf/widget.py", WIDGET_ROUTES)

        when:
        compile()
        def classLoader = new URLClassLoader(targetDir.toURI().toURL())
        def context = ApplicationContext.builder()
            .classLoader(classLoader)
            .properties("micronaut.server.port": -1)
            .build()
            .start()
        def server = context.getBean(EmbeddedServer).start()
        def client = context.createBean(HttpClient, server.URL)

        then: "the class keeps its name and the module's Java class carries the routes"
        new File(targetDir, "bookshelf/Widget.class").isFile()
        new File(targetDir, "bookshelf/WidgetModule.class").isFile()
        classLoader.loadClass("bookshelf.WidgetModule").getMethod("show", int) != null

        and: "the routes run and the Serdeable dataclass is written and read as JSON"
        client.toBlocking().retrieve("/widgets/3").contains('"name":"w3"')
        client.toBlocking().retrieve(HttpRequest.POST("/widgets", '{"name":"posted"}')
            .contentType(MediaType.APPLICATION_JSON_TYPE), String).contains("posted")

        cleanup:
        client?.close()
        context?.close()
        classLoader?.close()
    }

    def "an executable module function and a plain class named like the module are both generated"() {
        given:
        writeSource("app/service.py", '''
from micronaut.context.annotation import Executable


class Service:
    def name(self) -> str:
        return "service"


@Executable
def run() -> str:
    return "run:" + Service().name()
''')

        when:
        compile()
        def classLoader = new URLClassLoader(targetDir.toURI().toURL())
        def context = ApplicationContext.builder().classLoader(classLoader).build().start()

        then:
        new File(targetDir, "app/Service.class").isFile()
        context.getBeanDefinition(classLoader.loadClass("app.ServiceModule")).executableMethods*.methodName == ["run"]
        context.getBean(classLoader.loadClass("app.ServiceModule")).run() == "run:service"

        cleanup:
        context?.close()
        classLoader?.close()
    }

    def "a module whose <Name>Module class name is also taken by one of its classes is a compile error"() {
        given:
        writeSource("bookshelf/widget.py", '''
from micronaut.http.annotation import Get


class Widget:
    pass


class WidgetModule:
    pass


@Get("/widgets/{id}")
def show(id: int) -> str:
    return str(id)
''')

        when:
        compile()

        then:
        def e = thrown(RuntimeException)
        e.message.contains("widget.py] defines the classes [Widget] and [WidgetModule]")
        e.message.contains("is generated as the Java class [bookshelf.WidgetModule]")
        e.message.contains("rename one of the classes or the module")
    }

    def "a module of plain helper functions may define a class named like the module"() {
        given:
        writeSource("bookshelf/widget.py", '''
from dataclasses import dataclass
from jakarta.inject import Singleton
from micronaut.context.annotation import Executable
from micronaut.core.annotation import Introspected


@Introspected
@dataclass
class Widget:
    name: str


def make(id: int) -> Widget:
    return Widget(name=f"w{id}")


@Singleton
class WidgetService:
    @Executable
    def name(self, id: int) -> str:
        return make(id).name
''')

        when:
        compile()
        def classLoader = new URLClassLoader(targetDir.toURI().toURL())
        def context = ApplicationContext.builder().classLoader(classLoader).build().start()

        then:
        context.getBean(classLoader.loadClass("bookshelf.WidgetService")).name(1) == "w1"
        classLoader.loadClass("bookshelf.Widget") != null

        cleanup:
        context?.close()
        classLoader?.close()
    }

    def "an incremental re-compile keeps the <Name>Module class of a module defining a class named like it"() {
        given:
        def cacheDir = File.createTempDir("python-silent-failure-cache", "")
        writeSource("bookshelf/widget.py", WIDGET_ROUTES)
        writeSource("bookshelf/other_routes.py", OTHER_ROUTES)

        when: "the sources are compiled, then compiled again unchanged, then after an edit of the other module and of the widget module"
        compileIncrementally(cacheDir)
        def initial = new File(targetDir, "bookshelf/WidgetModule.class").isFile()
        compileIncrementally(cacheDir)
        def unchanged = new File(targetDir, "bookshelf/WidgetModule.class").isFile()
        writeSource("bookshelf/other_routes.py", OTHER_ROUTES.replace('"other"', '"other edited"'))
        compileIncrementally(cacheDir)
        def otherEdited = new File(targetDir, "bookshelf/WidgetModule.class").isFile()
            && new File(targetDir, "bookshelf/OtherRoutes.class").isFile()
        writeSource("bookshelf/widget.py", WIDGET_ROUTES.replace('f"w{id}"', 'f"edited{id}"'))
        compileIncrementally(cacheDir)
        def classLoader = new URLClassLoader(targetDir.toURI().toURL())
        def context = ApplicationContext.builder()
            .classLoader(classLoader)
            .properties("micronaut.server.port": -1)
            .build()
            .start()
        def server = context.getBean(EmbeddedServer).start()
        def client = context.createBean(HttpClient, server.URL)

        then:
        initial
        unchanged
        otherEdited
        new File(targetDir, "bookshelf/WidgetModule.class").isFile()
        new File(targetDir, "bookshelf/Widget.class").isFile()
        client.toBlocking().retrieve("/widgets/4").contains('"name":"edited4"')
        client.toBlocking().retrieve("/other") == "other edited"

        cleanup:
        client?.close()
        context?.close()
        classLoader?.close()
        cacheDir?.deleteDir()
    }

    @Unroll
    def "incremental compilation names the module #expected like the processor when #description"() {
        given:
        writeSource("bookshelf/widget.py", source)

        when:
        compile()
        def types = IncrementalCompilation.pythonTypes(source, "bookshelf/widget.py")

        then: "the processor generates the module as #expected"
        new File(targetDir, "bookshelf/${expected}.class").isFile()
        expected == "WidgetModule" || !new File(targetDir, "bookshelf/WidgetModule.class").exists()

        and: "the incremental scan records the same Java class for the module"
        types.contains("bookshelf.${expected}".toString())
        expected == "WidgetModule" || !types.contains("bookshelf.WidgetModule")

        where:
        description                                          | source                    | expected
        "the module defines a top-level class Widget"        | WIDGET_ROUTES             | "WidgetModule"
        "a docstring contains a class Widget line"           | WIDGET_IN_DOCSTRING       | "Widget"
        "a string assigned in the module spans a class line" | WIDGET_IN_STRING          | "Widget"
        "class Widget is guarded by if TYPE_CHECKING"        | WIDGET_UNDER_TYPE_CHECKING | "Widget"
        "class Widget is the fallback of a try import"       | WIDGET_UNDER_TRY          | "Widget"
    }

    def "an incremental re-compile keeps the module class of a module whose docstring contains a class line"() {
        given: "widget_module.py is generated as WidgetModule, the name widget.py would take if its docstring class were real"
        def cacheDir = File.createTempDir("python-silent-failure-cache", "")
        writeSource("bookshelf/widget.py", WIDGET_IN_DOCSTRING)
        writeSource("bookshelf/widget_module.py", '''
from micronaut.http.annotation import Get


@Get(value="/widget-module", produces="text/plain")
def module_route() -> str:
    return "module"
''')

        when: "the sources are compiled, then compiled again after an edit of widget.py"
        compileIncrementally(cacheDir)
        writeSource("bookshelf/widget.py", WIDGET_IN_DOCSTRING.replace('f"w{id}"', 'f"edited{id}"'))
        compileIncrementally(cacheDir)
        def classLoader = new URLClassLoader(targetDir.toURI().toURL())
        def context = ApplicationContext.builder()
            .classLoader(classLoader)
            .properties("micronaut.server.port": -1)
            .build()
            .start()
        def server = context.getBean(EmbeddedServer).start()
        def client = context.createBean(HttpClient, server.URL)

        then: "the edit of widget.py neither drops the class of widget_module.py nor renames widget.py"
        new File(targetDir, "bookshelf/Widget.class").isFile()
        new File(targetDir, "bookshelf/WidgetModule.class").isFile()
        client.toBlocking().retrieve("/widgets/4") == "edited4"
        client.toBlocking().retrieve("/widget-module") == "module"

        cleanup:
        client?.close()
        context?.close()
        classLoader?.close()
        cacheDir?.deleteDir()
    }

    @Unroll
    def "incremental compilation records the WidgetModule class only when the processor generates it: #description"() {
        given:
        def source = """
from dataclasses import dataclass


@dataclass
class Widget:
    name: str
${extra}"""
        writeSource("bookshelf/widget.py", source)

        when:
        compile()
        def types = IncrementalCompilation.pythonTypes(source, "bookshelf/widget.py")
        def generated = new File(targetDir, "bookshelf/WidgetModule.class").isFile()

        then: "the processor generates the module class as expected"
        generated == expected

        and: "the incremental scan records WidgetModule exactly when the processor generates it"
        types.contains("bookshelf.WidgetModule") == generated
        types.contains("bookshelf.Widget")

        where:
        description                                   | extra                                                                                                   | expected
        "the module defines only the class"           | ""                                                                                                      | false
        "an undecorated helper function"              | "\n\ndef make() -> Widget:\n    return Widget(name='w')\n"                                              | false
        "a private module-level name"                 | "\n_cache = {}\n"                                                                                       | false
        "a name bound under if"                       | "\nif True:\n    LIMIT = 10\n"                                                                          | false
        "a name bound in a loop of a helper function" | "\n\ndef make() -> Widget:\n    for i in range(1):\n        name = str(i)\n    return Widget(name='w')\n" | false
        "a multi-line call in a helper function"      | "\n\ndef make() -> Widget:\n    return Widget(\n        name='w',\n    )\n"                            | false
        "a method assigning a local"                  | "\n\nclass Gadget:\n    def make(self) -> Widget:\n        name = 'w'\n        return Widget(name=name)\n" | false
        "an untyped public module-level name"         | "\nLIMIT = 10\n"                                                                                        | false
        "an annotated module-level name"              | "\nLIMIT: int = 10\n"                                                                                   | true
        "a local of a helper function"                | "\n\ndef make() -> Widget:\n    name = 'w'\n    return Widget(name=name)\n"                             | false
        "an annotated local of a helper function"     | "\n\ndef make() -> Widget:\n    name: str = 'w'\n    return Widget(name=name)\n"                        | true
        "an annotated local in an inline body"        | "\n\ndef make(): limit: int = 1\n"                                                                    | true
        "an untyped local in an inline body"          | "\n\ndef make(): limit = 1\n"                                                                         | false
        "an annotated attribute in an inline class"   | "\n\nclass Gadget: limit: int = 1\n"                                                                  | false
        "a route"                                     | "\nfrom micronaut.http.annotation import Get\n\n\n@Get(\n    '/widgets'\n)\ndef show() -> str:\n    return 'w'\n" | true
    }

    @Unroll
    def "an incremental re-compile of a module defining only a class named like it keeps a sibling widget_module.py: #description"() {
        given: "widget.py has no module class, so WidgetModule is the class of widget_module.py alone"
        def cacheDir = File.createTempDir("python-silent-failure-cache", "")
        writeSource("bookshelf/widget.py", widget)
        writeSource("bookshelf/widget_module.py", '''
from micronaut.http.annotation import Get


@Get(value="/widget-module", produces="text/plain")
def module_route() -> str:
    return "module"
''')

        when: "the sources are compiled, then compiled again after the class in widget.py is edited"
        compileIncrementally(cacheDir)
        def initial = new File(targetDir, "bookshelf/WidgetModule.class").isFile()
        def widgetOutputs = recordedOutputs(cacheDir, "bookshelf/widget.py")
        def widgetModuleOutputs = recordedOutputs(cacheDir, "bookshelf/widget_module.py")
        writeSource("bookshelf/widget.py", widget.replace("name: str", "name: str\n    size: int = 0"))
        compileIncrementally(cacheDir)
        def editedWidgetOutputs = recordedOutputs(cacheDir, "bookshelf/widget.py")
        def editedWidgetModuleOutputs = recordedOutputs(cacheDir, "bookshelf/widget_module.py")
        def classLoader = new URLClassLoader(targetDir.toURI().toURL())
        def context = ApplicationContext.builder()
            .classLoader(classLoader)
            .properties("micronaut.server.port": -1)
            .build()
            .start()
        def server = context.getBean(EmbeddedServer).start()
        def client = context.createBean(HttpClient, server.URL)

        then: "the scan of widget.py predicts WidgetModule exactly as the case expects"
        IncrementalCompilation.pythonTypes(widget, "bookshelf/widget.py").contains("bookshelf.WidgetModule") == scanPredictsModule

        and: "the class file of WidgetModule is recorded as an output of widget_module.py, not of widget.py"
        initial
        widgetOutputs.any { it.startsWith("bookshelf/Widget.class") || it.startsWith("bookshelf/Widget\$") }
        !widgetOutputs.any { it.contains("WidgetModule") }
        widgetModuleOutputs.contains("bookshelf/WidgetModule.class")
        !editedWidgetOutputs.any { it.contains("WidgetModule") }
        editedWidgetModuleOutputs.contains("bookshelf/WidgetModule.class")

        and: "the class of widget_module.py and its route survive the edit of widget.py"
        new File(targetDir, "bookshelf/WidgetModule.class").isFile()
        client.toBlocking().retrieve("/widget-module") == "module"

        cleanup:
        client?.close()
        context?.close()
        classLoader?.close()
        cacheDir?.deleteDir()

        where:
        description                                          | widget                         | scanPredictsModule
        "the module defines only the class"                  | WIDGET_CLASS_ONLY              | false
        // the scan cannot tell that the processor ignores a decorator defined in the module itself
        "a helper with a decorator defined in the module"    | WIDGET_WITH_PASSTHROUGH_HELPER | true
    }

    def "a function compiled statically in a module defining a class named like it goes to the Java class <Name>Module"() {
        given: "widget.py has no module class of its own until static compilation gives its plain function one"
        def cacheDir = File.createTempDir("python-silent-failure-cache", "")
        def decisions = []
        writeSource("bookshelf/widget.py", '''
class Widget:
    pass


def doubled(n: int) -> int:
    return n * 2
''')

        when:
        PyronautCompiler.builder()
            .pythonSrc(srcDir.absolutePath)
            .targetDir(targetDir)
            .staticCompilation(StaticCompilationMode.ALL)
            .staticCompilationDecisionCallback { decisions << it }
            .incremental(true)
            .incrementalCacheDirectory(cacheDir)
            .build()
            .compile()
        def classLoader = new URLClassLoader(targetDir.toURI().toURL())

        then: "the function is compiled into a static method of WidgetModule, and the class keeps its name"
        decisions.find { it.qualifiedName() == 'doubled' }.outcome() == StaticCompilationDecision.Outcome.COMPILED
        new File(targetDir, "bookshelf/Widget.class").isFile()
        def method = classLoader.loadClass("bookshelf.WidgetModule").getMethod("doubled", int)
        Modifier.isStatic(method.modifiers)
        method.invoke(null, 21) == 42

        and: "the class file of WidgetModule is recorded as an output of widget.py, although the scan does not predict it"
        !IncrementalCompilation.pythonTypes(new File(srcDir, "bookshelf/widget.py").text, "bookshelf/widget.py").contains("bookshelf.WidgetModule")
        recordedOutputs(cacheDir, "bookshelf/widget.py").contains("bookshelf/WidgetModule.class")

        cleanup:
        classLoader?.close()
        cacheDir?.deleteDir()
    }

    def "incremental compilation records the class of a module spelled in a compatibility form under its NFKC name"() {
        given: "widget.py defines the class Ｗidget, a fullwidth W, which Python reads as Widget"
        def cacheDir = File.createTempDir("python-silent-failure-cache", "")
        def source = '''
from dataclasses import dataclass


@dataclass
class \uFF37idget:
    name: str
'''
        writeSource("bookshelf/widget.py", source)

        when:
        compileIncrementally(cacheDir)
        def types = IncrementalCompilation.pythonTypes(source, "bookshelf/widget.py")
        def widgetOutputs = recordedOutputs(cacheDir, "bookshelf/widget.py")

        then: "the processor generates the class as Widget"
        new File(targetDir, "bookshelf/Widget.class").isFile()

        and: "the scan records the class under the name the processor gives it"
        types.contains("bookshelf.Widget")
        !types.contains("bookshelf.\uFF37idget")

        and: "the class file of Widget is an output of widget.py"
        widgetOutputs.contains("bookshelf/Widget.class")

        cleanup:
        cacheDir?.deleteDir()
    }

    def "incremental compilation names a module and its class with non-ASCII letters like the processor"() {
        given: "éclair.py defines the class Éclair and a route"
        def cacheDir = File.createTempDir("python-silent-failure-cache", "")
        def source = '''
from micronaut.http.annotation import Get


class Éclair:
    pass


@Get(value="/eclairs", produces="text/plain")
def show() -> str:
    return "eclair"
'''
        writeSource("bookshelf/éclair.py", source)

        when:
        compileIncrementally(cacheDir)
        def types = IncrementalCompilation.pythonTypes(source, "bookshelf/éclair.py")
        def outputs = recordedOutputs(cacheDir, "bookshelf/éclair.py")

        then: "the processor generates the module as ÉclairModule"
        new File(targetDir, "bookshelf/ÉclairModule.class").isFile()

        and: "the incremental scan records the class and the module under the same names"
        types.contains("bookshelf.Éclair")
        types.contains("bookshelf.ÉclairModule")

        and: "the class files are outputs of éclair.py, whose transformed source reports a percent-encoded path"
        outputs.contains("bookshelf/Éclair.class")
        outputs.contains("bookshelf/ÉclairModule.class")

        cleanup:
        cacheDir?.deleteDir()
    }

    /**
     * The outputs the incremental state records for a source, decoded from the state file.
     */
    private static Set<String> recordedOutputs(File cacheDir, String relativePath) {
        def properties = new Properties()
        File stateFile = null
        cacheDir.eachFileRecurse { if (it.name == "state.properties") { stateFile = it } }
        assert stateFile : "no incremental state in ${cacheDir}"
        stateFile.withInputStream { properties.load(it) }
        def decode = { String value -> new String(Base64.urlDecoder.decode(value), "UTF-8") }
        def prefix = properties.stringPropertyNames().find {
            it.startsWith("source.") && it.endsWith(".relative") && properties.getProperty(it) == relativePath
        }
        assert prefix : "no incremental state for ${relativePath}"
        def outputs = properties.getProperty(prefix.substring(0, prefix.length() - "relative".length()) + "outputs")
        outputs ? outputs.split(",").collect(decode) as Set<String> : [] as Set<String>
    }

    private static final String WIDGET_CLASS_ONLY = '''
from dataclasses import dataclass


@dataclass
class Widget:
    name: str
'''

    // the processor takes make() as a script function only for the decorators it knows, not for one defined here
    private static final String WIDGET_WITH_PASSTHROUGH_HELPER = '''
from dataclasses import dataclass


def passthrough(function):
    return function


@dataclass
class Widget:
    name: str


@passthrough
def make() -> Widget:
    return Widget(name="w")
'''

    private static final String WIDGET_IN_DOCSTRING = '''"""
Widgets, which used to be declared as

class Widget:
    pass
"""
from micronaut.http.annotation import Get


@Get(value="/widgets/{id}", produces="text/plain")
def show(id: int) -> str:
    return f"w{id}"
'''

    private static final String WIDGET_IN_STRING = '''
from micronaut.http.annotation import Get

TEMPLATE = """
class Widget:
    pass
"""


@Get(value="/widgets/{id}", produces="text/plain")
def show(id: int) -> str:
    return f"w{id}"
'''

    private static final String WIDGET_UNDER_TYPE_CHECKING = '''
from typing import TYPE_CHECKING
from micronaut.http.annotation import Get

if TYPE_CHECKING:
    class Widget:
        pass


@Get(value="/widgets/{id}", produces="text/plain")
def show(id: int) -> str:
    return f"w{id}"
'''

    private static final String WIDGET_UNDER_TRY = '''
from micronaut.http.annotation import Get

try:
    from fancy_widgets import Widget
except ImportError:
    class Widget:
        pass


@Get(value="/widgets/{id}", produces="text/plain")
def show(id: int) -> str:
    return f"w{id}"
'''

    private static final String OTHER_ROUTES = '''
from micronaut.http.annotation import Get


@Get(value="/other", produces="text/plain")
def other() -> str:
    return "other"
'''

    private static final String WIDGET_ROUTES = '''
from dataclasses import dataclass
from typing import Annotated
from micronaut.serde.annotation import Serdeable
from micronaut.http.annotation import Body, Get, Post


@Serdeable
@dataclass
class Widget:
    name: str


@Get("/widgets/{id}")
def show(id: int) -> Widget:
    return Widget(name=f"w{id}")


@Post("/widgets")
def create(widget: Annotated[Widget, Body]) -> str:
    return widget.name
'''

    private void compileIncrementally(File cacheDir) {
        PyronautCompiler.builder()
            .pythonSrc(srcDir.absolutePath)
            .targetDir(targetDir)
            .incremental(true)
            .incrementalCacheDirectory(cacheDir)
            .build()
            .compile()
    }

    private void writeSource(String relativePath, String code) {
        def file = new File(srcDir, relativePath)
        file.parentFile.mkdirs()
        file.text = code
    }

    private void compile() {
        PyronautCompiler.builder()
            .pythonSrc(srcDir.absolutePath)
            .targetDir(targetDir)
            .build()
            .compile()
    }

    /**
     * Starts the compiled application in a fresh Python context and returns the members of the
     * bookshelf package the Shelf bean sees.
     */
    private String shelfMembers() {
        PythonContextRuntime.resetContext()
        try (def classLoader = new URLClassLoader(targetDir.toURI().toURL())) {
            // started inside the loader's scope, so a startup failure still closes the loader
            try (def context = ApplicationContext.builder().classLoader(classLoader).build().start()) {
                return context.getBean(classLoader.loadClass("bookshelf.Shelf")).members()
            }
        } finally {
            PythonContextRuntime.resetContext()
        }
    }

    private File vfsFile(String relativePath) {
        new File(targetDir, "META-INF/${PythonAnnotationProcessor.APPLICATION_SRC_PATH}${relativePath}")
    }

    /**
     * The members contributed to a package by the given number of compilations, written to members modules next
     * to the initializer that merges them.
     */
    private static String packageMembers(File packageDirectory, int contributions = 1) {
        def modules = packageDirectory.listFiles()
            .findAll { it.name.startsWith(PythonAnnotationProcessor.PACKAGE_MEMBERS_MODULE_PREFIX) }
            .sort { it.name }
        assert modules.size() == contributions : "${contributions} members module(s) expected in ${packageDirectory}: ${modules*.name}"
        modules*.text.join('\n')
    }
}
