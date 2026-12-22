"""
Unit tests for micronaut_processor.py, run inside GraalPy by PythonSourceUnitTest.
"""
import ast
import unittest

import java

import micronaut_processor as processor
from micronaut_processor import MicronautAstVisitor


class CollectingCallback:
    def __init__(self):
        self.items = []

    def apply(self, item):
        self.items.append(item)
        return item


def visit(source, package_name="pkg", file_name="module.py"):
    callback = CollectingCallback()
    visitor = MicronautAstVisitor(callback, package_name, file_name, None, None)
    visitor.visit(ast.parse(source))
    return visitor, callback.items


class KeywordAliasTest(unittest.TestCase):
    def test_trailing_underscore_shields_keywords_only(self):
        self.assertEqual("class", processor.normalize_python_keyword_alias("class_"))
        self.assertEqual("import", processor.normalize_python_keyword_alias("import_"))
        self.assertEqual("value_", processor.normalize_python_keyword_alias("value_"))
        self.assertEqual("plain", processor.normalize_python_keyword_alias("plain"))
        self.assertIsNone(processor.normalize_python_keyword_alias(None))


class DecoratorNameTest(unittest.TestCase):
    def decorator(self, source):
        return ast.parse(source).body[0].decorator_list[0]

    def test_simple_qualified_and_called_decorators(self):
        self.assertEqual("Singleton", processor.extract_decorator_name(self.decorator("@Singleton\ndef f(): pass")))
        self.assertEqual("mod.Decorator", processor.extract_decorator_name(self.decorator("@mod.Decorator\ndef f(): pass")))
        self.assertEqual("Get", processor.extract_decorator_name(self.decorator("@Get('/x')\ndef f(): pass")))
        self.assertIsNone(processor.extract_decorator_name(ast.Constant(1)))


class LiteralAttributeValueTest(unittest.TestCase):
    def value(self, source):
        return processor.literal_attribute_value(ast.parse(source).body[0].value)

    def test_literals_resolve_and_code_does_not_run(self):
        self.assertEqual(3, self.value("x = 3"))
        self.assertEqual("", self.value("x = ''"))
        self.assertEqual([1, "a"], self.value("x = [1, 'a']"))
        self.assertIsNone(self.value("x = compute()"))
        self.assertIsNone(self.value("x = __import__('os').getcwd()"))


class FunctionShapeTest(unittest.TestCase):
    def func(self, source):
        return ast.parse(source).body[0]

    def test_return_value_detection(self):
        self.assertTrue(processor.has_return_value(self.func("def f():\n    return 1")))
        self.assertFalse(processor.has_return_value(self.func("def f():\n    return")))
        self.assertFalse(processor.has_return_value(self.func("def f():\n    pass")))
        self.assertFalse(processor.has_return_value(self.func("def f():\n    def g():\n        return 1")))

    def test_yield_detection(self):
        self.assertTrue(processor.has_yield(self.func("async def f():\n    yield 1")))
        self.assertTrue(processor.has_yield(self.func("def f():\n    yield from g()")))
        self.assertTrue(processor.has_yield(self.func("async def f():\n    async with x:\n        for i in y:\n            yield i")))
        self.assertFalse(processor.has_yield(self.func("async def f():\n    return 1")))
        self.assertFalse(processor.has_yield(self.func("async def f():\n    def g():\n        yield 1")))
        self.assertFalse(processor.has_yield(self.func("async def f():\n    async def g():\n        yield 1\n    return g")))

    def test_abstract_and_placeholder_methods(self):
        self.assertTrue(processor.is_abstract_method(self.func("@abstractmethod\ndef f(self): pass")))
        self.assertTrue(processor.is_placeholder_method(self.func("def f(self):\n    ...")))
        self.assertFalse(processor.is_placeholder_method(self.func("def f(self):\n    return 1")))

    def test_argument_defaults_keep_literal_values(self):
        defaults = processor.extract_arg_defaults(self.func("def dec(prefix='x', count=1, flag=True, ref=Other, empty=''): pass"))
        self.assertEqual({"prefix": "x", "count": 1, "flag": True, "ref": "Other", "empty": ""}, defaults)

    def test_argument_defaults_convert_non_literal_expressions(self):
        visitor, _ = visit("""
from enum import Enum
class Colour(Enum):
    RED = "RED"
""")
        defaults = processor.extract_arg_defaults(
            self.func("def dec(enumValue=Colour.RED, names=['a', 'b'], ref=Colour): pass"),
            visitor,
        )
        # the Java side takes the constant name from the last segment, however the reference was resolved
        self.assertEqual("RED", defaults["enumValue"].split(".")[-1])
        self.assertEqual(["a", "b"], defaults["names"])
        self.assertEqual("pkg.Colour", defaults["ref"])

    def test_argument_defaults_drop_unconvertible_expressions(self):
        defaults = processor.extract_arg_defaults(
            self.func("def dec(total=1 + 2, names=['a', 1 + 2], text='Call(foo)', mapping={'k': 'v'}): pass")
        )
        # an expression the converter cannot read is no default at all, rather than an AST dump
        self.assertIsNone(defaults["total"])
        self.assertIsNone(defaults["names"])
        # a literal string that merely reads like an AST dump is an ordinary default
        self.assertEqual("Call(foo)", defaults["text"])
        self.assertEqual({"k": "v"}, defaults["mapping"])


class TypeAnnotationTest(unittest.TestCase):
    def test_simple_generic_forward_and_union_types(self):
        visitor, _ = visit("""
from typing import Optional
class Engine:
    pass
""")
        self.assertEqual("str", visitor._extract_type_name(ast.parse("str", mode="eval").body))
        self.assertEqual("pkg.Engine", visitor._extract_type_name(ast.parse("Engine", mode="eval").body))
        self.assertEqual("pkg.Engine", visitor._extract_type_name(ast.parse("'Engine'", mode="eval").body))
        self.assertEqual("list[pkg.Engine]", visitor._extract_type_name(ast.parse("list[Engine]", mode="eval").body))
        self.assertEqual("dict[str, int]", visitor._extract_type_name(ast.parse("dict[str, int]", mode="eval").body))
        self.assertEqual("str | int", visitor._extract_type_name(ast.parse("str | int | None", mode="eval").body))

    def test_parse_type_builds_structured_refs(self):
        visitor, _ = visit("class Engine:\n    pass\n")
        type_ref = visitor._parse_type(ast.parse("dict[str, list[Engine]]", mode="eval").body)
        self.assertEqual("dict", type_ref.name())
        self.assertEqual(2, len(type_ref.typeArguments()))
        self.assertEqual("str", type_ref.typeArguments()[0].name())
        self.assertEqual("list", type_ref.typeArguments()[1].name())
        self.assertEqual("pkg.Engine", type_ref.typeArguments()[1].typeArguments()[0].name())


class ClassParsingTest(unittest.TestCase):
    def test_dataclass_attributes_functions_and_decorators(self):
        visitor, items = visit("""
from dataclasses import dataclass
from jakarta.inject import Singleton

@dataclass
class Book:
    '''A book.'''
    title: str
    pages: int = 100

@Singleton
class Library:
    def add(self, book: Book) -> bool:
        return True
    async def fetch(self) -> Book:
        return None
""")
        classes = {item.name(): item for item in items if item.getClass().getSimpleName() == "ClassDef"}
        book = classes["Book"]
        self.assertEqual(["title", "pages"], [attribute.name() for attribute in book.attributes()])
        self.assertEqual("A book.", book.documentation())
        library = classes["Library"]
        self.assertEqual("jakarta.inject.Singleton", library.decorators()[0].annotationName())
        functions = {function.name(): function for function in library.functions()}
        self.assertEqual("pkg.Book", functions["add"].arguments().arguments()[0].typeAnnotation().name())
        self.assertEqual("bool", functions["add"].returnType().typeAnnotation().name())
        self.assertTrue(functions["fetch"].isAsync())
        self.assertFalse(functions["add"].isAsync())

    def test_placeholder_bodies_are_abstract_in_abstract_base_classes_only(self):
        visitor, items = visit("""
from abc import ABC, abstractmethod
from typing import Protocol

class Listener:
    def on_message(self, message: str) -> None:
        ...
    @abstractmethod
    def explicit(self) -> None:
        ...

class Operations(ABC):
    def run(self) -> None:
        ...
    def concrete(self) -> None:
        pass

class Contract(Protocol):
    def run(self) -> None:
        ...
""")
        classes = {item.name(): item for item in items if item.getClass().getSimpleName() == "ClassDef"}
        listener = {function.name(): function for function in classes["Listener"].functions()}
        self.assertFalse(listener["on_message"].isAbstract())
        self.assertTrue(listener["on_message"].hasPlaceholderBody())
        self.assertTrue(listener["explicit"].isAbstract())
        operations = {function.name(): function for function in classes["Operations"].functions()}
        self.assertTrue(operations["run"].isAbstract())
        self.assertFalse(operations["concrete"].isAbstract())
        self.assertFalse(operations["concrete"].hasPlaceholderBody())
        self.assertTrue(classes["Contract"].functions()[0].isAbstract())

    def test_docstrings_are_cleaned_like_inspect_getdoc(self):
        visitor, items = visit("""
class Llama:
    \"\"\"
    A llama.

    Llamas are domesticated.
        Indented line.
    \"\"\"

    name: str
    \"\"\"
        The name.
    \"\"\"

    def speak(self) -> str:
        \"\"\"
        Says hello.
        \"\"\"
        return "hello"
""")
        llama = [item for item in items if item.getClass().getSimpleName() == "ClassDef"][0]
        self.assertEqual("A llama.\n\nLlamas are domesticated.\n    Indented line.", llama.documentation())
        self.assertEqual("The name.", llama.attributes()[0].documentation())
        self.assertEqual("Says hello.", llama.functions()[0].documentation())

    def test_cleandoc_matches_inspect_cleandoc_for_whitespace_other_than_spaces(self):
        # Python 3.13 strips only spaces in inspect.cleandoc (as the compiler strips docstrings): a line of
        # a form feed or a no-break space, or a line indented by one, is content that keeps its margin
        import inspect
        docs = [
            "First.\n    \f\n    Body.\n",
            "First.\n    \xa0\n    Body.\n",
            "\f First.\n  Body.\n   \xa0Indented.\n",
            "First.\n\xa0   Body.\n    Second.\n",
            "\tFirst.\n\tBody.\n\t\tIndented.\n",
            "  \n\n  Only.\n  \n",
        ]
        for doc in docs:
            with self.subTest(doc=doc):
                self.assertEqual(inspect.cleandoc(doc), processor._cleandoc(doc))

    def test_python_defined_annotation_becomes_decorator_def(self):
        visitor, items = visit("""
def micronaut_annotation(name, repeated=None, annotationTypeTarget=False):
    def decorator(func):
        return func
    return decorator

@micronaut_annotation("pkg.Tagged")
def tagged(prefix="x", count=1):
    def decorator(target):
        return target
    return decorator

@tagged(prefix="pre", count=2)
class Service:
    pass
""")
        decorators = [item for item in items if item.getClass().getSimpleName() == "DecoratorDef"]
        self.assertEqual(1, len(decorators))
        self.assertEqual("pkg.Tagged", decorators[0].annotationName())
        self.assertEqual({"prefix": "x", "count": 1}, dict(decorators[0].members()))
        service = [item for item in items if item.getClass().getSimpleName() == "ClassDef" and item.name() == "Service"][0]
        applied = service.decorators()[0]
        self.assertEqual("pkg.Tagged", applied.annotationName())
        self.assertEqual("pre", applied.members()["prefix"])
        self.assertEqual(2, applied.members()["count"])


class DecoratorToFunctionTest(unittest.TestCase):
    def test_imported_java_annotation_call_maps_positional_value(self):
        visitor, _ = visit("from micronaut.http.annotation import Get\n")
        node = ast.parse("@Get('/hello', produces='text/plain')\ndef f(): pass").body[0].decorator_list[0]
        decorator = processor.decorator_to_function(visitor, node)
        self.assertEqual("io.micronaut.http.annotation.Get", decorator.annotationName())
        self.assertEqual("/hello", decorator.members()["value"])
        self.assertEqual("text/plain", decorator.members()["produces"])

    def test_unknown_bare_name_is_not_a_decorator(self):
        visitor, _ = visit("x = 1\n")
        node = ast.parse("@plain\ndef f(): pass").body[0].decorator_list[0]
        self.assertIsNone(processor.decorator_to_function(visitor, node))


class _Found:
    """The Optional the visitor context answers with."""

    def __init__(self, value):
        self.value = value

    def orElse(self, default):
        return default if self.value is None else self.value


class _ClassPath:
    """A visitor context knowing a fixed set of classes, recording the names it is asked for."""

    def __init__(self, classes):
        self.classes = classes
        self.asked = []

    def getClassElement(self, name):
        self.asked.append(name)
        return _Found(self.classes.get(name))

    def getClassElements(self, package, pattern):
        return [element for name, element in self.classes.items() if name.rsplit(".", 1)[0] == package]


def _java_class():
    return java.type("io.micronaut.inject.ast.ClassElement").of(java.type("io.micronaut.context.annotation.Executable"))


def _python_class():
    metadata = java.type("io.micronaut.inject.annotation.MutableAnnotationMetadata")()
    metadata.addDeclaredAnnotation("io.micronaut.context.python.annotation.PythonClass", {})
    return java.type("io.micronaut.inject.ast.ClassElement").of(java.type("io.micronaut.context.annotation.Executable"), metadata, {})


class CompiledPythonClassImportTest(unittest.TestCase):
    def resolve(self, classes, module_name, imported_name):
        class_path = _ClassPath(classes)
        visitor = MicronautAstVisitor(CollectingCallback(), "app", "module.py", class_path, None)
        return visitor._resolve_compiled_python_class(module_name, imported_name), class_path.asked

    def test_module_form_and_package_form_of_a_compiled_python_class(self):
        self.assertEqual(
            ("lib.greeting.Greeter", ["lib.greeting.Greeter"]),
            self.resolve({"lib.greeting.Greeter": _python_class()}, "lib.greeting", "Greeter"))
        self.assertEqual(
            ("lib.Greeter", ["lib.greeting.Greeter", "lib.Greeter"]),
            self.resolve({"lib.Greeter": _python_class()}, "lib.greeting", "Greeter"))

    def test_top_level_module_classes_live_in_the_python_package(self):
        resolved, _ = self.resolve({"python.GreetingService": _python_class()}, "greeting_service", "GreetingService")
        self.assertEqual("python.GreetingService", resolved)

    def test_a_java_class_under_the_imported_name_stops_the_search(self):
        # from java.util import ArrayList: a Java import, so the package form (java.ArrayList) is never tried,
        # even when a compiled Python class of that name exists
        resolved, asked = self.resolve(
            {"java.util.ArrayList": _java_class(), "java.ArrayList": _python_class()}, "java.util", "ArrayList")
        self.assertIsNone(resolved)
        self.assertEqual(["java.util.ArrayList"], asked)

    def test_nothing_on_the_class_path(self):
        resolved, asked = self.resolve({}, "lib.greeting", "Greeter")
        self.assertIsNone(resolved)
        self.assertEqual(["lib.greeting.Greeter", "lib.Greeter"], asked)


class EnumBaseBindingsTest(unittest.TestCase):
    SOURCE = (
        "import enum\n"
        "from enum import Enum, IntEnum\n"
        + "".join(f"name{index} = {index}\n" for index in range(50))
        + "class Plain:\n"
        "    class Inner(IntEnum):\n"
        "        A = 1\n"
        "class Status(Enum, metaclass=Meta):\n"
        "    OK = 1\n"
        "class Kind(enum.Enum, helper(name3)):\n"
        "    A = 1\n"
    )

    def test_a_class_records_only_the_bindings_of_the_names_its_bases_read(self):
        visitor, _ = visit(self.SOURCE)
        records = {node.name: bindings for node, bindings in visitor._enum_bindings_cache[1].values()}
        self.assertNotIn("Plain", records)
        self.assertEqual({"IntEnum": "enum.IntEnum"}, records["Inner"])
        self.assertEqual({"Enum": "enum.Enum"}, records["Status"])
        self.assertEqual({"enum": "enum", "name3": ""}, records["Kind"])

    def test_blocks_that_may_stop_anywhere_keep_every_binding_they_may_make(self):
        visitor, _ = visit(
            "from contextlib import suppress\n"
            "from enum import Enum as Base\n"
            "with suppress(ImportError):\n"
            "    from enum import StrEnum as Base\n"
            "class Suppressed(Base):\n"
            "    A = 'a'\n"
            "Other = int\n"
            "with suppress(ImportError):\n"
            "    from enum import StrEnum as Other\n"
            "class Unsuppressed(Other):\n"
            "    A = 'a'\n"
            "for index in range(2):\n"
            "    from enum import IntEnum as Looped\n"
            "    class InLoop(Looped):\n"
            "        A = 1\n"
            "class AfterLoop(Looped, index):\n"
            "    A = 1\n"
            "try:\n"
            "    from enum import StrEnum as Group\n"
            "except* ImportError:\n"
            "    from enum import Enum as Group\n"
            "except* OSError:\n"
            "    pass\n"
            "class Grouped(Group):\n"
            "    A = 'a'\n"
            "try:\n"
            "    from enum import StrEnum as Caught\n"
            "except ImportError as Caught:\n"
            "    pass\n"
            "class Deleted(Caught):\n"
            "    A = 'a'\n"
        )
        records = {node.name: bindings for node, bindings in visitor._enum_bindings_cache[1].values()}
        self.assertEqual({"Base": "enum.*"}, records["Suppressed"])
        self.assertEqual({"Other": ""}, records["Unsuppressed"])
        self.assertEqual({"Looped": "enum.IntEnum"}, records["InLoop"])
        self.assertEqual({"Looped": "enum.IntEnum", "index": ""}, records["AfterLoop"])
        self.assertEqual({"Group": "enum.*"}, records["Grouped"])
        # the handler deletes the name it binds: a path through it leaves Caught unbound
        self.assertEqual({"Caught": "enum.StrEnum"}, records["Deleted"])


class ScopeRelativeImportTest(unittest.TestCase):
    def test_a_nested_function_sees_a_relative_import_of_the_functions_around_it_resolved(self):
        module = ast.parse(
            "def outer():\n"
            "    from .routes import Get\n"
            "    def inner():\n"
            "        from ..shared import Post\n"
            "        def innermost():\n"
            "            return Get, Post\n"
            "        return innermost\n"
            "    return inner\n"
        )
        outer = module.body[0]
        inner = outer.body[1]
        innermost = inner.body[1]

        def relative(level, module_name, imported_name):
            return f"{'app.web' if level == 1 else 'app'}.{module_name}.{imported_name}"

        outer_scope = processor._function_scope(outer, processor._module_scope(module, resolve=relative))
        inner_scope = processor._function_scope(inner, outer_scope)
        innermost_scope = processor._function_scope(innermost, inner_scope)
        self.assertEqual("app.web.routes.Get", inner_scope["Get"])
        self.assertEqual("app.web.routes.Get", innermost_scope["Get"])
        self.assertEqual("app.shared.Post", innermost_scope["Post"])

    def test_without_a_resolver_a_relative_import_is_not_known(self):
        module = ast.parse(
            "def outer():\n"
            "    from .routes import Get\n"
            "    def inner():\n"
            "        return Get\n"
            "    return inner\n"
        )
        outer = module.body[0]
        inner_scope = processor._function_scope(outer.body[1], processor._function_scope(outer, processor._module_scope(module)))
        self.assertIsNone(inner_scope["Get"])



class ExportListChangesTest(unittest.TestCase):
    def changed(self, source):
        return processor._all_changed_in_functions(ast.parse(source))

    def test_code_that_may_change_the_modules_list(self):
        for source in (
            "def f():\n    __all__.append('x')\n",
            "def f():\n    exports = __all__\n",
            "def f():\n    return Mutator() == __all__\n",
            "def f():\n    return v in __all__ in container\n",
            "def f():\n    return __all__ in container\n",
            "def f():\n    return list(__all__)\n",
            "def f():\n    return __all__ or []\n",
            "def f():\n    global __all__\n    __all__ = []\n    __all__.append('x')\n",
            "class C:\n    __all__.remove('Mark')\n    __all__ = []\n",
            "class C:\n    if flag:\n        __all__ = []\n    __all__.remove('Mark')\n",
            "class C:\n    mapping[__all__[0]] = 1\n    __all__.remove('Mark')\n    __all__ = []\n",
            "class C:\n    if flag:\n        __all__ = []\n        del __all__\n    else:\n        __all__ = []\n    __all__.clear()\n",
            "class C:\n    __all__ = []\n    del __all__\n    __all__.clear()\n",
            "class C:\n    __all__ = []\n    try:\n        pass\n    except ValueError as __all__:\n        pass\n    __all__.clear()\n",
            "def outer():\n    __all__ = []\n    class C:\n        __all__.append(1)\n        __all__ = 2\n",
            "f = lambda: __all__.append('x')\n",
        ):
            with self.subTest(source=source):
                self.assertTrue(self.changed(source))

    def test_code_that_only_reads_the_modules_list_or_changes_its_own(self):
        for source in (
            "__all__.append('x')\n",
            "def f():\n    return 'Mark' in __all__\n",
            "def f():\n    for name in __all__:\n        pass\n",
            "def f():\n    return __all__[0]\n",
            "def f():\n    if __all__:\n        return not __all__\n",
            "def f():\n    while __all__:\n        break\n    assert __all__\n    return 1 if __all__ else 2\n",
            "def f():\n    __all__ = []\n    __all__.append('x')\n",
            "def outer():\n    __all__ = []\n    def inner():\n        __all__.append(1)\n",
            "def outer():\n    def inner():\n        __all__ = []\n        __all__.append(1)\n",
            "class C:\n    __all__ = []\n    __all__.append('y')\n",
            "class C:\n    (__all__ := [])\n    __all__.append('x')\n",
            "class C:\n    try:\n        pass\n    except ValueError as __all__:\n        pass\n    finally:\n        __all__ = []\n    __all__.clear()\n",
            "class C:\n    if flag:\n        __all__ = []\n    else:\n        __all__ = ['a']\n    __all__.clear()\n",
            "class C:\n    a, (__all__, b) = 1, ([], 2)\n    __all__.remove('Mark')\n",
            "f = lambda __all__: __all__.append('x')\n",
            "f = lambda: ((__all__ := []), __all__.append('x'))\n",
            "names = [__all__.count(n) for __all__ in (['a'],) for n in __all__]\n",
        ):
            with self.subTest(source=source):
                self.assertFalse(self.changed(source))


    def test_a_global_a_function_only_reads_leaves_the_name_bound(self):
        self.assertFalse(processor._rebound_by_functions(ast.parse(
            "from .markers import Mark\n\ndef inspect():\n    global Mark\n    return Mark\n"), "Mark"))
        self.assertTrue(processor._rebound_by_functions(ast.parse(
            "from .markers import Mark\n\ndef setup():\n    global Mark\n    Mark = None\n"), "Mark"))
        # and so does the body of a class in a function, which runs when the function does
        self.assertTrue(processor._rebound_by_functions(ast.parse(
            "from .markers import Mark\n\ndef setup():\n    class Setup:\n        global Mark\n"
            "        Mark = None\n"), "Mark"))
        # while the module's own class body runs where the class is defined, and is read there
        tree = ast.parse("from .markers import Mark\n\nclass Setup:\n    global Mark\n    Mark = None\n")
        self.assertFalse(processor._rebound_by_functions(tree, "Mark"))
        self.assertTrue(processor._binds_global(tree.body[1], "Mark", lambda test: False, False))
        # the dropped parts of an annotated target come in the order Python evaluates them
        target = ast.parse("first()[second, (third, fourth)]: int").body[0].target
        self.assertEqual(["first", "second", "third", "fourth"],
                         [part.func.id if isinstance(part, ast.Call) else part.id
                          for part in processor._dropped_parts(target)])
        # a dictionary display gives its keys and values in order, and a ** entry unpacks its value
        parts = list(processor._dropped_values([ast.parse("{first: second, **third}", mode="eval").body]))
        self.assertEqual(["first", "second"], [part.id for part in parts[:2]])
        self.assertIsInstance(parts[2], ast.Starred)
        # a slice gives its bounds and step in order
        target = ast.parse("data[first:second:third]: int").body[0].target
        self.assertEqual(["data", "first", "second", "third"],
                         [part.id for part in processor._dropped_parts(target)])
        # a private name the class body or a method declares global is the class's
        private = ast.parse("class Setup:\n    global __Mark\n    __Mark = None\n")
        self.assertFalse(processor._binds_global(private.body[0], "__Mark", lambda test: False, False, "Setup"))
        self.assertTrue(processor._binds_global(private.body[0], "_Setup__Mark", lambda test: False, False, "Setup"))
        self.assertFalse(processor._rebound_by_functions(ast.parse(
            "__Mark = None\n\nclass Setup:\n    def setup(self):\n        global __Mark\n        __Mark = 1\n"),
            "__Mark"))
        self.assertEqual("__Mark", processor._mangled("__Mark", None))
        self.assertEqual("__init__", processor._mangled("__init__", "Setup"))
        self.assertEqual("_Setup__Mark", processor._mangled("__Mark", "__Setup"))
        # and so is one in a block of them
        self.assertFalse(processor._rebound_by_functions(ast.parse(
            "import os\nfrom .markers import Mark\n\nif os.environ.get('SETUP'):\n    class Setup:\n"
            "        global Mark\n        Mark = None\n"), "Mark"))
        # a function only type checkers read is never defined
        guarded = ast.parse("from typing import TYPE_CHECKING\nfrom .markers import Mark\nif TYPE_CHECKING:\n"
                            "    def setup():\n        global Mark\n        Mark = None\n")
        self.assertFalse(processor._rebound_by_functions(guarded, "Mark", processor._type_checking_guard(guarded)))
        # and a write of a function only type checkers read is never made
        local = ast.parse("from .markers import Mark\n\ndef setup():\n    from typing import TYPE_CHECKING\n"
                          "    global Mark\n    if TYPE_CHECKING:\n        Mark = None\n")
        self.assertFalse(processor._rebound_by_functions(local, "Mark", processor._type_checking_guard(local)))
        # nor where the module sets the flag of typing, or the import binds the name again
        for source in ("import typing\ntyping.TYPE_CHECKING = True\nfrom .markers import Mark\n\ndef setup():\n"
                       "    from typing import TYPE_CHECKING\n    global Mark\n    if TYPE_CHECKING:\n        Mark = None\n",
                       "from .markers import Mark\n\ndef setup():\n    from typing import TYPE_CHECKING as flag, Any as flag\n"
                       "    global Mark\n    if flag:\n        Mark = None\n",
                       "from .markers import Mark\n\ndef setup():\n    from typing import TYPE_CHECKING as flag\n"
                       "    def enable():\n        nonlocal flag\n        flag = True\n    enable()\n"
                       "    global Mark\n    if flag:\n        Mark = None\n",
                       "from .markers import Mark\n\ndef setup():\n    from typing import TYPE_CHECKING as flag\n"
                       "    class Enable:\n        nonlocal flag\n        flag = True\n"
                       "    global Mark\n    if flag:\n        Mark = None\n",
                       "from .markers import Mark\n\ndef setup():\n    from typing import TYPE_CHECKING as flag\n"
                       "    def enable():\n        nonlocal flag\n        def inner(arg: (flag := True)):\n            pass\n"
                       "    enable()\n    global Mark\n    if flag:\n        Mark = None\n",
                       "from .markers import Mark\n\ndef setup():\n    from typing import TYPE_CHECKING as flag\n"
                       "    def enable():\n        nonlocal flag\n        def inner() -> (flag := True):\n            pass\n"
                       "    enable()\n    global Mark\n    if flag:\n        Mark = None\n",
                       "from .markers import Mark\n\ndef setup():\n    from typing import TYPE_CHECKING as flag\n"
                       "    def inner(arg: (flag := True)):\n        pass\n"
                       "    global Mark\n    if flag:\n        Mark = None\n",
                       "from .markers import Mark\n\ndef setup():\n    from typing import TYPE_CHECKING as flag\n"
                       "    class Enable:\n        flag = False\n        def enable(self):\n            nonlocal flag\n"
                       "            flag = True\n    Enable().enable()\n"
                       "    global Mark\n    if flag:\n        Mark = None\n"):
            local = ast.parse(source)
            self.assertTrue(processor._rebound_by_functions(local, "Mark", processor._type_checking_guard(local)))
        # a nonlocal that only reads the flag changes nothing, in a function or a class body, nor a write in a def
        # that only type checkers read
        for source in ("import typing\nfrom .markers import Mark\n\ndef setup():\n"
                       "    from typing import TYPE_CHECKING as flag\n"
                       "    if typing.TYPE_CHECKING:\n        def enable():\n            nonlocal flag\n"
                       "            flag = True\n"
                       "    global Mark\n    if flag:\n        Mark = None\n",
                       "import typing\nfrom .markers import Mark\n\ndef setup():\n"
                       "    from typing import TYPE_CHECKING as flag\n"
                       "    def enable():\n        nonlocal flag\n        if typing.TYPE_CHECKING:\n"
                       "            def inner(arg: (flag := True)):\n                pass\n    enable()\n"
                       "    global Mark\n    if flag:\n        Mark = None\n",
                       "from .markers import Mark\n\ndef setup():\n    from typing import TYPE_CHECKING as flag\n"
                       "    class Enable:\n        nonlocal flag\n        enabled = flag\n"
                       "    global Mark\n    if flag:\n        Mark = None\n",
                       "from .markers import Mark\n\ndef setup():\n    from typing import TYPE_CHECKING as flag\n"
                       "    def enable():\n        nonlocal flag\n        return flag\n    enable()\n"
                       "    global Mark\n    if flag:\n        Mark = None\n"):
            local = ast.parse(source)
            self.assertFalse(processor._rebound_by_functions(local, "Mark", processor._type_checking_guard(local)))
        # a nonlocal of a nested function that has a flag of its own binds that one, and leaves the import a guard
        local = ast.parse("from .markers import Mark\n\ndef setup():\n    from typing import TYPE_CHECKING as flag\n"
                          "    def helper():\n        flag = False\n        def enable():\n            nonlocal flag\n"
                          "            flag = True\n        enable()\n    helper()\n"
                          "    global Mark\n    if flag:\n        Mark = None\n")
        self.assertFalse(processor._rebound_by_functions(local, "Mark", processor._type_checking_guard(local)))
        # unless the function binds the flag again
        local = ast.parse("from .markers import Mark\n\ndef setup():\n    from typing import TYPE_CHECKING\n"
                          "    TYPE_CHECKING = True\n    global Mark\n    if TYPE_CHECKING:\n        Mark = None\n")
        self.assertTrue(processor._rebound_by_functions(local, "Mark", processor._type_checking_guard(local)))
        guarded = ast.parse("from typing import TYPE_CHECKING\nfrom .markers import Mark\n\ndef setup():\n"
                            "    global Mark\n    if TYPE_CHECKING:\n        Mark = None\n")
        self.assertFalse(processor._rebound_by_functions(guarded, "Mark", processor._type_checking_guard(guarded)))
        # unless an annotation of a def of the module, run where it is defined, binds the flag
        rebound = ast.parse("from typing import TYPE_CHECKING\nfrom .markers import Mark\n\n"
                            "def f(x: (TYPE_CHECKING := True)):\n    pass\n\ndef setup():\n"
                            "    global Mark\n    if TYPE_CHECKING:\n        Mark = None\n")
        self.assertTrue(processor._rebound_by_functions(rebound, "Mark", processor._type_checking_guard(rebound)))
        # nor in an if on another alias of the flag that the module sets itself
        rebound = ast.parse("from typing import TYPE_CHECKING as gate, TYPE_CHECKING as check\n"
                            "from .markers import Mark\n\ngate = True\nif gate:\n"
                            "    def f(x: (check := True)):\n        pass\n\ndef setup():\n"
                            "    global Mark\n    if check:\n        Mark = None\n")
        self.assertTrue(processor._rebound_by_functions(rebound, "Mark", processor._type_checking_guard(rebound)))
        # where the def runs: not in an if only type checkers read
        guarded = ast.parse("from typing import TYPE_CHECKING\nfrom .markers import Mark\n\nif TYPE_CHECKING:\n"
                            "    def f(x: (TYPE_CHECKING := True)):\n        pass\n\ndef setup():\n"
                            "    global Mark\n    if TYPE_CHECKING:\n        Mark = None\n")
        self.assertFalse(processor._rebound_by_functions(guarded, "Mark", processor._type_checking_guard(guarded)))
        # while a def under an if on a function's own flag never runs, and its annotation sets nothing
        local = ast.parse("from .markers import Mark\n\ndef setup():\n    from typing import TYPE_CHECKING as flag\n"
                          "    if flag:\n        def inner(x: (flag := True)):\n            pass\n"
                          "    global Mark\n    if flag:\n        Mark = None\n")
        self.assertFalse(processor._rebound_by_functions(local, "Mark", processor._type_checking_guard(local)))
        # but an if in a class body that binds a flag of its own reads that one, and a method under it sets the
        # function's flag
        local = ast.parse("from .markers import Mark\n\ndef setup():\n    from typing import TYPE_CHECKING as flag\n"
                          "    class C:\n        flag = True\n        if flag:\n            def enable(self):\n"
                          "                nonlocal flag\n                flag = True\n"
                          "    global Mark\n    if flag:\n        Mark = None\n")
        self.assertTrue(processor._rebound_by_functions(local, "Mark", processor._type_checking_guard(local)))
        # a class in that class body reads the function's flag, not the class body's
        local = ast.parse("from .markers import Mark\n\ndef setup():\n    from typing import TYPE_CHECKING as flag\n"
                          "    class Outer:\n        flag = True\n        class Inner:\n            if flag:\n"
                          "                def enable(self):\n                    nonlocal flag\n"
                          "                    flag = True\n    global Mark\n    if flag:\n        Mark = None\n")
        self.assertFalse(processor._rebound_by_functions(local, "Mark", processor._type_checking_guard(local)))
        # and a class body that declares the flag global reads the module's
        local = ast.parse("from .markers import Mark\n\ndef setup():\n    from typing import TYPE_CHECKING as flag\n"
                          "    class C:\n        global flag\n        if flag:\n            def enable(self):\n"
                          "                nonlocal flag\n                flag = True\n"
                          "    global Mark\n    if flag:\n        Mark = None\n")
        self.assertTrue(processor._rebound_by_functions(local, "Mark", processor._type_checking_guard(local)))
        # nor does a function defined there that sets it through nonlocal
        local = ast.parse("from .markers import Mark\n\ndef setup():\n    from typing import TYPE_CHECKING as flag\n"
                          "    if flag:\n        def enable():\n            nonlocal flag\n            flag = True\n"
                          "    global Mark\n    if flag:\n        Mark = None\n")
        self.assertFalse(processor._rebound_by_functions(local, "Mark", processor._type_checking_guard(local)))
        # a local of an enclosing function is its own, and a match capture binds the global
        self.assertFalse(processor._rebound_by_functions(ast.parse(
            "from .markers import Mark\n\ndef outer():\n    Mark = None\n    def inner():\n        global Mark\n"
            "        return Mark\n"), "Mark"))
        self.assertTrue(processor._rebound_by_functions(ast.parse(
            "from .markers import Mark\n\ndef setup(value):\n    global Mark\n    match value:\n"
            "        case Mark:\n            pass\n"), "Mark"))

    def test_a_tuple_the_module_lists_is_known_whatever_its_functions_do_with_it(self):
        self.assertEqual({"Mark"}, processor._declared_all(ast.parse(
            "__all__ = ('Mark',)\n\ndef exports():\n    return __all__\n")))
        self.assertIs(processor._UNKNOWN_ALL, processor._declared_all(ast.parse(
            "__all__ = ['Mark']\n\ndef exports():\n    return __all__\n")))
        self.assertIs(processor._UNKNOWN_ALL, processor._declared_all(ast.parse(
            "__all__ = ('Mark',)\n\ndef rebind():\n    global __all__\n    __all__ = ()\n")))
        self.assertIs(processor._UNKNOWN_ALL, processor._declared_all(ast.parse(
            "__all__ = ('Mark',)\n[(__all__ := ['Mark']) for _ in (1,)]\n\ndef forget():\n    __all__.clear()\n")))
        self.assertIs(processor._UNKNOWN_ALL, processor._declared_all(ast.parse(
            "__all__ = ('Mark',)\n\ndef f(arg=[(__all__ := []) for _ in (1,)]):\n    pass\n")))
        self.assertEqual({"Mark"}, processor._declared_all(ast.parse(
            "__all__ = ('Mark',)\n\ndef f():\n    return [(__all__ := []) for _ in (1,)]\n")))
        self.assertIs(processor._UNKNOWN_ALL, processor._declared_all(ast.parse(
            "__all__ = ('Mark',)\n\ndef f(arg: (__all__ := ())) -> None:\n    pass\n")))
        self.assertEqual({"Mark"}, processor._declared_all(ast.parse(
            "from typing import TYPE_CHECKING\n__all__ = ('Mark',)\nif TYPE_CHECKING:\n"
            "    def f(arg=[(__all__ := ()) for _ in (1,)]):\n        pass\n")))
        self.assertEqual({"Mark"}, processor._declared_all(ast.parse(
            "from typing import TYPE_CHECKING\n__all__ = ('Mark',)\nif TYPE_CHECKING:\n    __all__ += ('TypeOnly',)\n")))
        self.assertIs(processor._UNKNOWN_ALL, processor._declared_all(ast.parse(
            "__all__ = ('Mark',)\nif flag:\n    __all__ += ('TypeOnly',)\n")))
        self.assertEqual({"Mark"}, processor._declared_all(ast.parse(
            "from typing import TYPE_CHECKING\n__all__ = ['Mark']\nif TYPE_CHECKING:\n"
            "    def rebind():\n        global __all__\n        __all__ = []\n"
            "    def forget():\n        __all__.clear()\n")))
        self.assertIs(processor._UNKNOWN_ALL, processor._declared_all(ast.parse(
            "__all__ = ['Mark']\nif flag:\n    def forget():\n        __all__.clear()\n")))
        self.assertEqual({"Mark"}, processor._declared_all(ast.parse(
            "from typing import TYPE_CHECKING\nif TYPE_CHECKING:\n    __all__ = ['Other']\nelse:\n    __all__ = ['Mark']\n")))
        self.assertEqual({"Mark"}, processor._declared_all(ast.parse(
            "from typing import TYPE_CHECKING\n__all__ = ['Mark']\n\n"
            "def forget():\n    if TYPE_CHECKING:\n        __all__.clear()\n")))
        self.assertEqual({"Mark"}, processor._declared_all(ast.parse(
            "import typing\n__all__ = ['Mark']\n\n"
            "def forget():\n    if typing.TYPE_CHECKING:\n        __all__.clear()\n")))
        self.assertIs(processor._UNKNOWN_ALL, processor._declared_all(ast.parse(
            "from typing import TYPE_CHECKING\n__all__ = ['Mark']\n\n"
            "def forget(TYPE_CHECKING=True):\n    if TYPE_CHECKING:\n        __all__.clear()\n")))
        self.assertIs(processor._UNKNOWN_ALL, processor._declared_all(ast.parse(
            "from typing import TYPE_CHECKING\n__all__ = ['Mark']\n"
            "TYPE_CHECKING = True\n\ndef forget():\n    if TYPE_CHECKING:\n        __all__.clear()\n")))
        self.assertIs(processor._UNKNOWN_ALL, processor._declared_all(ast.parse(
            "import typing\n__all__ = ['Mark']\ntyping.TYPE_CHECKING = True\n\n"
            "def forget():\n    if typing.TYPE_CHECKING:\n        __all__.clear()\n")))
        self.assertEqual({"Mark"}, processor._declared_all(ast.parse(
            "from typing import TYPE_CHECKING\n__all__ = ['Mark']\n\ndef forget():\n    if TYPE_CHECKING:\n"
            "        __all__.clear()\n\ndef other(TYPE_CHECKING):\n    return TYPE_CHECKING\n")))
        self.assertIs(processor._UNKNOWN_ALL, processor._declared_all(ast.parse(
            "from typing import TYPE_CHECKING\n__all__ = ['Mark']\n\ndef outer(TYPE_CHECKING):\n"
            "    def forget():\n        if TYPE_CHECKING:\n            __all__.clear()\n")))
        self.assertIs(processor._UNKNOWN_ALL, processor._declared_all(ast.parse(
            "from typing import TYPE_CHECKING\n__all__ = ['Mark']\n\ndef bind():\n    global TYPE_CHECKING\n"
            "    TYPE_CHECKING = True\n\ndef forget():\n    if TYPE_CHECKING:\n        __all__.clear()\n")))
        # a name imported before the flag is set keeps what it was, false
        self.assertEqual({"Mark"}, processor._declared_all(ast.parse(
            "import typing\nfrom typing import TYPE_CHECKING\ntyping.TYPE_CHECKING = True\nif TYPE_CHECKING:\n"
            "    __all__ = ['Other']\nelse:\n    __all__ = ['Mark']\n")))
        # but not one imported after it is set, nor where a function sets it
        self.assertIs(processor._UNKNOWN_ALL, processor._declared_all(ast.parse(
            "import typing\ntyping.TYPE_CHECKING = True\nfrom typing import TYPE_CHECKING\nif TYPE_CHECKING:\n"
            "    __all__ = ['Other']\nelse:\n    __all__ = ['Mark']\n")))
        self.assertIs(processor._UNKNOWN_ALL, processor._declared_all(ast.parse(
            "import typing\nfrom typing import TYPE_CHECKING\n\ndef enable():\n    typing.TYPE_CHECKING = True\n\n"
            "if TYPE_CHECKING:\n    __all__ = ['Other']\nelse:\n    __all__ = ['Mark']\n")))
        # an if on the attribute set runs, and what it binds is bound
        self.assertIs(processor._UNKNOWN_ALL, processor._declared_all(ast.parse(
            "import typing\nfrom typing import TYPE_CHECKING as CHECK\ntyping.TYPE_CHECKING = True\n"
            "if typing.TYPE_CHECKING:\n    CHECK = True\nif CHECK:\n    __all__ = ['Other']\nelse:\n    __all__ = ['Mark']\n")))
        # a star import of typing binds the names it exports, an alias of the flag among them
        self.assertIs(processor._UNKNOWN_ALL, processor._declared_all(ast.parse(
            "from typing import TYPE_CHECKING as List\nfrom typing import *\nif List:\n    __all__ = ['Other']\n"
            "else:\n    __all__ = ['Mark']\n")))
        self.assertEqual({"Mark"}, processor._declared_all(ast.parse(
            "from typing import TYPE_CHECKING as List\nfrom typing import *\nif TYPE_CHECKING:\n    __all__ = ['Other']\n"
            "else:\n    __all__ = ['Mark']\n")))
        # what a star import of typing_extensions binds depends on the application's version of it: no alias is known
        for alias in ("CHECK", "Doc"):
            self.assertIs(processor._UNKNOWN_ALL, processor._declared_all(ast.parse(
                f"from typing import TYPE_CHECKING as {alias}\nfrom typing_extensions import *\nif {alias}:\n"
                "    __all__ = ['Mark']\nelse:\n    __all__ = []\n")))
        # an alias typing does not export stays the flag
        self.assertEqual({"Mark"}, processor._declared_all(ast.parse(
            "from typing import TYPE_CHECKING as CHECK\nfrom typing import *\nif CHECK:\n    __all__ = ['Other']\n"
            "else:\n    __all__ = ['Mark']\n")))
        # a parameter of another name leaves a test of the module's flag a guard
        self.assertEqual({"Mark"}, processor._declared_all(ast.parse(
            "import typing\nfrom typing import TYPE_CHECKING as CHECK\n__all__ = ['Mark']\n\n"
            "def forget(CHECK):\n    if typing.TYPE_CHECKING:\n        __all__.clear()\n")))
        # with the flag set, neither branch is one only type checkers read, and the module binds it twice
        self.assertIs(processor._UNKNOWN_ALL, processor._declared_all(ast.parse(
            "import typing\ntyping.TYPE_CHECKING = True\nif typing.TYPE_CHECKING:\n    __all__ = ['Mark']\n"
            "else:\n    __all__ = ['Other']\n")))


if __name__ == "__main__":
    unittest.main()
