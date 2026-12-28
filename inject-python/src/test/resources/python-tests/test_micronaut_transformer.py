"""
Unit tests for micronaut_transformer.py, run inside GraalPy by PythonSourceUnitTest.
"""
import ast
import gc
import importlib
import os
import pickle
import re
import sys
import tempfile
import types
import unittest
import weakref
from unittest import mock

import java

from micronaut_transformer import MicronautTransformer, MicronautRuntimeTransformer, ast_equal, ensure_non_empty_bodies, unparse

# the module of the Micronaut runtime the names of pyronaut.build are bound to at run time
RUNTIME_MODULE = 'micronaut_pyronaut_build'

_ClassElement = java.type("io.micronaut.inject.ast.ClassElement")


def no_class_element(name):
    return None


def no_class_elements(package):
    return []


class FakeClassElement:
    def __init__(self, name):
        self.name = name

    def getName(self):
        return self.name

    def getSimpleName(self):
        return self.name.split('.')[-1]


def java_class_element(name):
    """
    A reflective ClassElement for the Java annotation types the tests import, as the compiler answers.
    """
    if name.startswith("micronaut."):
        name = "io." + name
    try:
        return _ClassElement.of(java.type(name))
    except Exception:
        return None


def compiled_python_class_element(name):
    """
    The class element of the generated bridge of a Python class compiled elsewhere: a Java type carrying
    the PythonClass annotation, which the compiler reads from the annotation metadata of the element.
    """
    metadata = java.type("io.micronaut.inject.annotation.MutableAnnotationMetadata")()
    metadata.addDeclaredAnnotation("io.micronaut.context.python.annotation.PythonClass", {})
    return _ClassElement.of(java.type(name), metadata, {})


def java_class_elements(package):
    """
    The annotation types of a package, as the compiler answers for a package import.
    """
    if package in ("micronaut.context.annotation", "io.micronaut.context.annotation"):
        return [java_class_element("io.micronaut.context.annotation.Executable")]
    return []


def runtime_source(source, package_name="", source_root=""):
    transformer = MicronautRuntimeTransformer(java_class_element, java_class_elements, None, package_name, source_root)
    return unparse(transformer.visit(ast.parse(source)))


class AstEqualTest(unittest.TestCase):
    def test_ignores_positions_but_not_structure(self):
        left = ast.parse("x = 1\n\ndef f(a):\n    return a\n")
        right = ast.parse("x = 1\ndef f(a):\n        return a")
        self.assertTrue(ast_equal(left, right))
        self.assertFalse(ast_equal(left, ast.parse("x = 2\ndef f(a):\n    return a")))
        self.assertFalse(ast_equal(left, ast.parse("x = 1\ndef f(a, b):\n    return a")))
        self.assertFalse(ast_equal(left, ast.parse("x = 1")))

    def test_agrees_with_dump_comparison(self):
        sources = [
            "import os\nclass A:\n    pass\n",
            "from a import b\n@b\nclass C:\n    x: int = 1\n",
            "def f():\n    return [1, 2, (3, 4)]\n",
        ]
        for source in sources:
            tree = ast.parse(source)
            other = ast.parse(source)
            self.assertEqual(
                ast.dump(tree, include_attributes=False) == ast.dump(other, include_attributes=False),
                ast_equal(tree, other),
            )
            other.body.append(ast.Pass())
            self.assertEqual(
                ast.dump(tree, include_attributes=False) == ast.dump(other, include_attributes=False),
                ast_equal(tree, other),
            )


class EnsureNonEmptyBodiesTest(unittest.TestCase):
    def test_emptied_blocks_receive_pass(self):
        tree = ast.parse("try:\n    x = 1\nexcept ImportError:\n    y = 2\nelse:\n    z = 3\n")
        tree.body[0].body.clear()
        tree.body[0].handlers[0].body.clear()
        ensure_non_empty_bodies(tree)
        self.assertEqual("try:\n    pass\nexcept ImportError:\n    pass\nelse:\n    z = 3", unparse(tree))
        compile(tree, "<test>", "exec")

    def test_emptied_final_body_receives_pass(self):
        tree = ast.parse("try:\n    x = 1\nfinally:\n    y = 2\n")
        tree.body[0].finalbody.clear()
        ensure_non_empty_bodies(tree)
        self.assertEqual("try:\n    x = 1\nfinally:\n    pass", unparse(tree))
        compile(tree, "<test>", "exec")

    def test_emptied_if_body_receives_pass(self):
        tree = ast.parse("if TYPE_CHECKING:\n    x = 1\nelse:\n    y = 2\n")
        tree.body[0].body.clear()
        ensure_non_empty_bodies(tree)
        self.assertEqual("if TYPE_CHECKING:\n    pass\nelse:\n    y = 2", unparse(tree))
        compile(tree, "<test>", "exec")

    def test_empty_module_and_populated_blocks_are_unchanged(self):
        source = "if True:\n    x = 1\n"
        tree = ast.parse(source)
        ensure_non_empty_bodies(tree)
        self.assertTrue(ast_equal(ast.parse(source), tree))
        empty = ast.parse("")
        ensure_non_empty_bodies(empty)
        self.assertEqual([], empty.body)

    def test_runtime_transformer_keeps_try_block_of_removed_build_call(self):
        source = "from pyronaut.build import Dependency\ntry:\n    Dependency('org:artifact:1.0')\nexcept Exception:\n    pass\n"
        # the call is guarded, and the try keeps a body where the call the analysis proves is dropped
        code = _generated_code(source)
        self.assertIn("_build_hold(Dependency)", str(code))
        self.assertIn("try:\n    pass\n", code.without_proven_calls)


class _GeneratedCode(str):
    """
    A module the runtime transformer generated, which runs as it is. A call it guards (a callee that may be a build
    call, a name or an attribute path such as pb.Dependency), ``if _pyronaut_build_build_hold(configure):`` then
    ``_pyronaut_build_build_take()('x')``, is a call it keeps: ``in`` and ``count`` find it as written,
    ``configure('x')``.

    Every call that may be a build call is guarded, those the analysis proves are build calls too (pyronaut.build is one
    object at run time, which a module may set a name of). What the analysis proves is read in
    ``without_proven_calls``: the module with the guarded statements of the calls it proves dropped, as the transformer
    erased them before (the tests of the analysis ask whether a call is proven as whether it is in that view).
    """
    _GUARDED_CALL = re.compile(r"if (\w+)_build_hold\(([\w.]+)\):\n(\s*)\1_build_take\(\)\(")

    def __new__(cls, code, without_proven_calls=None):
        generated = super().__new__(cls, code)
        generated.without_proven_calls = (generated if without_proven_calls is None
                                          else _GeneratedCode(without_proven_calls))
        return generated

    def _as_written(self) -> str:
        return self._GUARDED_CALL.sub(lambda match: match.group(3) + match.group(2) + "(", str(self))

    def __contains__(self, text) -> bool:
        return str.__contains__(self, text) or text in self._as_written()

    def count(self, text, *arguments) -> int:
        return self._as_written().count(text, *arguments)


class _RecordingRuntimeTransformer(MicronautRuntimeTransformer):
    """The runtime transformer, recording the statements its analysis proves are build calls."""

    def __init__(self, *arguments, **members):
        super().__init__(*arguments, **members)
        self.proven = []

    def _is_build_call(self, node):
        proven = super()._is_build_call(node)
        if proven:
            self.proven.append(node)
        return proven


class _DropProvenCalls(ast.NodeTransformer):
    """Drops the guards of the statements the analysis proves are build calls."""

    def __init__(self, proven):
        self.proven = {id(statement) for statement in proven}
        self.dropped = 0

    def visit_If(self, node):
        if len(node.body) == 1 and id(node.body[0]) in self.proven and not node.orelse:
            self.dropped += 1
            return None
        return self.generic_visit(node)


def _generated_code(source, compile_tree=True, proven_guarded=True):
    """
    The module the runtime transformer generates of ``source``, compiled, with the view of what it proves; with
    ``proven_guarded``, every call the analysis proves is checked to be guarded.
    """
    transformer = _RecordingRuntimeTransformer(no_class_element, no_class_elements)
    transformed = transformer.visit(ast.parse(source))
    ast.fix_missing_locations(transformed)
    code = unparse(transformed)
    # GraalPy refuses to compile a tree with a walrus in an annotation, which its source compiles
    compile(transformed if compile_tree else code, "<test>", "exec")
    # every call the analysis proves is guarded, as a call it cannot tell is
    dropping = _DropProvenCalls(transformer.proven)
    dropping.visit(transformed)
    assert not proven_guarded or dropping.dropped == len(transformer.proven), (dropping.dropped, len(transformer.proven), code)
    ensure_non_empty_bodies(transformed)
    return _GeneratedCode(code, unparse(transformed))


class RuntimeTransformerTest(unittest.TestCase):
    def test_source_without_java_constructs_is_unchanged(self):
        source = "class Plain:\n    def hello(self):\n        return 'hi'\n"
        pristine = ast.parse(source)
        transformed = MicronautRuntimeTransformer(no_class_element, no_class_elements).visit(ast.parse(source))
        self.assertTrue(ast_equal(pristine, transformed))

    def test_build_dependency_calls_are_removed(self):
        source = "from pyronaut.build import Dependency\nDependency('org:artifact:1.0')\nclass Plain:\n    pass\n"
        pristine = ast.parse(source)
        transformed = MicronautRuntimeTransformer(no_class_element, no_class_elements).visit(ast.parse(source))
        self.assertFalse(ast_equal(pristine, transformed))
        code = unparse(transformed)
        self.assertNotIn("Dependency('org:artifact:1.0')", code)
        self.assertNotIn("pyronaut.build", code)
        self.assertIn("class Plain", code)

    def _runtime_code(self, source, compile_tree=True):
        return _generated_code(source, compile_tree)

    def test_build_calls_under_an_alias_or_through_the_module_are_removed(self):
        code = self._runtime_code("from pyronaut.build import Dependency as Dep\nDep('org:artifact:1.0')\nx = 1\n")
        self.assertNotIn("Dep('org:artifact:1.0')", code.without_proven_calls)
        code = self._runtime_code("import pyronaut.build as pb\npb.MavenRepository('https://repo.example')\nx = 1\n")
        self.assertNotIn("https://repo.example", code.without_proven_calls)

    def test_a_build_name_imported_in_a_function_is_a_build_call_only_there(self):
        source = (
            "def setup():\n"
            "    from pyronaut.build import Dependency as configure\n"
            "    configure('org:artifact:1.0')\n"
            "def other(registry):\n"
            "    configure(registry)\n"
        )
        code = self._runtime_code(source)
        self.assertNotIn("configure('org:artifact:1.0')", code.without_proven_calls)
        self.assertIn("configure(registry)", code.without_proven_calls)

    def test_a_build_name_rebound_by_the_module_is_no_longer_a_build_call(self):
        source = (
            "from pyronaut.build import Dependency as configure\n"
            "configure('org:artifact:1.0')\n"
            "configure = print\n"
            "configure('assigned')\n"
            "from pyronaut.build import AppConfig\n"
            "def AppConfig(name):\n"
            "    return name\n"
            "AppConfig('defined')\n"
        )
        code = self._runtime_code(source)
        self.assertNotIn("org:artifact", code.without_proven_calls)
        self.assertIn("configure('assigned')", code.without_proven_calls)
        self.assertIn("AppConfig('defined')", code.without_proven_calls)

    def test_a_build_name_the_module_rebinds_before_a_function_runs_is_called_in_it(self):
        code = self._runtime_code(
            "from pyronaut.build import Dependency as configure\n"
            "calls = []\n"
            "def setup():\n"
            "    configure('ready')\n"
            "configure = calls.append\n"
            "setup()\n"
        )
        namespace = {}
        exec(compile(code, "<test>", "exec"), namespace)
        self.assertEqual(['ready'], namespace["calls"])

    def test_a_build_name_bound_anywhere_else_is_called_in_a_function(self):
        rebindings = {
            "an import": "from collections import deque as configure\n",
            "a definition": "def configure(name):\n    return name\n",
            "a class": "class configure:\n    pass\n",
            "a loop target": "for configure in []:\n    pass\n",
            "a walrus": "if (configure := print):\n    pass\n",
            "a walrus in a comprehension": "names = [(configure := name) for name in ['a']]\n",
            "a global in a function": "def rebind():\n    global configure\n    configure = print\n",
            "an except target": "try:\n    pass\nexcept Exception as configure:\n    pass\n",
            "a deletion": "del configure\n",
            "a switch import": "from pyronaut.build import CompileStatic as configure\n",
        }
        for kind, rebinding in rebindings.items():
            with self.subTest(kind):
                code = self._runtime_code(
                    "from pyronaut.build import Dependency as configure\n"
                    "def setup():\n"
                    "    configure('ready')\n"
                    + rebinding
                )
                self.assertIn("configure('ready')", code)
        # a function the call is in reads the enclosing function's name, which that function may rebind later
        code = self._runtime_code(
            "from pyronaut.build import Dependency as configure\n"
            "def outer(calls):\n"
            "    def setup():\n"
            "        configure('ready')\n"
            "    configure = calls.append\n"
            "    setup()\n"
            "def nested(calls):\n"
            "    configure = None\n"
            "    def setup():\n"
            "        configure('nested')\n"
            "    def rebind():\n"
            "        nonlocal configure\n"
            "        configure = calls.append\n"
            "    rebind()\n"
            "    setup()\n"
            "calls = []\n"
            "outer(calls)\n"
            "nested(calls)\n"
        )
        namespace = {}
        exec(compile(code, "<test>", "exec"), namespace)
        self.assertEqual(['ready', 'nested'], namespace["calls"])

    def test_a_build_name_the_module_never_rebinds_is_a_build_call_in_a_function(self):
        code = self._runtime_code(
            "from pyronaut.build import Dependency as configure\n"
            "import pyronaut.build\n"
            "import pyronaut.build as pb\n"
            "def setup():\n"
            "    configure('org:artifact:1.0')\n"
            "    pyronaut.build.Dependency('org:other:1.0')\n"
            "    pb.MavenRepository('https://repo.example')\n"
            "setup()\n"
        )
        self.assertNotIn("org:artifact", code.without_proven_calls)
        self.assertNotIn("org:other", code.without_proven_calls)
        self.assertNotIn("https://repo.example", code.without_proven_calls)
        self.assertIn("def setup():\n    pass", code.without_proven_calls)
        exec(compile(code, "<test>", "exec"), {})

    def test_a_function_reads_a_build_name_from_the_nearest_scope_binding_it(self):
        # outer's import binds the name inner reads, which the module's definition does not
        code = self._runtime_code(
            "events = []\n"
            "def configure(value):\n"
            "    return value\n"
            "def outer():\n"
            "    from pyronaut.build import Dependency as configure\n"
            "    def inner():\n"
            "        configure(events.append('evaluated'))\n"
            "    inner()\n"
            "    return inner\n"
            "outer()()\n"
        )
        self.assertNotIn("events.append", code.without_proven_calls)
        namespace = {}
        exec(compile(code, "<test>", "exec"), namespace)
        self.assertEqual([], namespace["events"])

    def test_an_annotation_without_a_value_does_not_rebind_a_build_name_for_a_function(self):
        code = self._runtime_code(
            "from pyronaut.build import Dependency\n"
            "events = []\n"
            "Dependency: object\n"
            "def setup():\n"
            "    Dependency(events.append('evaluated'))\n"
            "setup()\n"
        )
        namespace = {}
        exec(compile(code, "<test>", "exec"), namespace)
        self.assertEqual([], namespace["events"])
        # in a function the annotation makes the name the function's own, which nothing binds
        code = self._runtime_code(
            "from pyronaut.build import Dependency\n"
            "events = []\n"
            "def outer():\n"
            "    Dependency: object\n"
            "    def inner():\n"
            "        Dependency(events.append('evaluated'))\n"
            "    return inner\n"
        )
        namespace = {}
        exec(compile(code, "<test>", "exec"), namespace)
        with self.assertRaises(NameError):
            namespace["outer"]()()

    def test_a_wildcard_import_may_rebind_a_build_name(self):
        code = self._runtime_code(
            "from pyronaut.build import Dependency as setitem\n"
            "from operator import *\n"
            "def store(mapping):\n"
            "    setitem(mapping, 'key', 'value')\n"
            "mapping = {}\n"
            "store(mapping)\n"
            "setitem(mapping, 'direct', 1)\n"
        )
        namespace = {}
        exec(compile(code, "<test>", "exec"), namespace)
        self.assertEqual({'key': 'value', 'direct': 1}, namespace["mapping"])

    def test_an_unconditional_build_import_after_a_wildcard_import_binds_the_name_again(self):
        code = self._runtime_code(
            "from operator import *\n"
            "from pyronaut.build import Dependency as setitem\n"
            "events = []\n"
            "def setup():\n"
            "    setitem(events.append('evaluated'))\n"
            "setup()\n"
        )
        self.assertNotIn("events.append", code.without_proven_calls)
        namespace = {}
        exec(compile(code, "<test>", "exec"), namespace)
        self.assertEqual([], namespace["events"])
        # a conditional import may not run, and a function defined before the import may run before it
        for source in (
            "from operator import *\n"
            "if len(__name__) > 0:\n"
            "    from pyronaut.build import Dependency as setitem\n"
            "def store(mapping):\n"
            "    setitem(mapping, 'key', 'value')\n",
            "from operator import *\n"
            "def store(mapping):\n"
            "    setitem(mapping, 'key', 'value')\n"
            "from pyronaut.build import Dependency as setitem\n",
        ):
            with self.subTest(source):
                self.assertIn("setitem(mapping, 'key', 'value')", self._runtime_code(source))

    def test_a_global_declaration_alone_does_not_rebind_the_module_s_build_name(self):
        code = self._runtime_code(
            "from pyronaut.build import Dependency\n"
            "events = []\n"
            "def outer():\n"
            "    from pyronaut.build import Dependency\n"
            "    def inner():\n"
            "        global Dependency\n"
            "        Dependency(events.append('evaluated'))\n"
            "    return inner\n"
            "def reader():\n"
            "    global Dependency\n"
            "    return Dependency\n"
            "outer()()\n"
        )
        self.assertNotIn("events.append", code.without_proven_calls)
        namespace = {}
        exec(compile(code, "<test>", "exec"), namespace)
        self.assertEqual([], namespace["events"])
        # one that binds the name does
        code = self._runtime_code(
            "from pyronaut.build import Dependency\n"
            "events = []\n"
            "def setup():\n"
            "    Dependency('ready')\n"
            "def rebind():\n"
            "    global Dependency\n"
            "    Dependency = events.append\n"
            "rebind()\n"
            "setup()\n"
        )
        namespace = {}
        exec(compile(code, "<test>", "exec"), namespace)
        self.assertEqual(['ready'], namespace["events"])

    def test_what_a_definition_evaluates_in_the_enclosing_scope_may_rebind_a_build_name(self):
        code = self._runtime_code(
            "from operator import *\n"
            "from pyronaut.build import Dependency as configure\n"
            "events = []\n"
            "def setup():\n"
            "    configure('ready')\n"
            "def bind(x: (configure := events.append)):\n"
            "    pass\n"
            "setup()\n",
            compile_tree=False,
        )
        namespace = {}
        exec(compile(code, "<test>", "exec"), namespace)
        self.assertEqual(['ready'], namespace["events"])
        evaluated = {
            "a return annotation": "def bind() -> (configure := print):\n    pass\n",
            "a keyword-only annotation": "def bind(*, x: (configure := print)):\n    pass\n",
            "a variadic annotation": "def bind(*args: (configure := print)):\n    pass\n",
            "a default": "def bind(x=(configure := print)):\n    pass\n",
            "a lambda default": "bind = lambda x=(configure := print): x\n",
            "a decorator": "@(configure := (lambda target: target))\ndef bind():\n    pass\n",
            "a class base": "class Bound((configure := object)):\n    pass\n",
            "a class keyword": "class Bound(metaclass=(configure := type)):\n    pass\n",
            "a module annotation": "value: (configure := int) = 1\n",
            "a module annotation without a value": "value: (configure := int)\n",
            "a comprehension": "names = [(configure := name) for name in 'ab']\n",
            "a class body's global": "class Holder:\n    global configure\n    configure = print\n",
        }
        for kind, binding in evaluated.items():
            with self.subTest(kind):
                code = self._runtime_code(
                    "from pyronaut.build import Dependency as configure\n"
                    "def setup():\n"
                    "    configure('ready')\n"
                    + binding,
                    compile_tree=False,
                )
                self.assertIn("configure('ready')", code)

    def test_the_target_of_an_annotation_without_a_value_is_evaluated_in_a_function(self):
        code = self._runtime_code(
            "from pyronaut.build import Dependency as record\n"
            "events = []\n"
            "def setup():\n"
            "    record('ready')\n"
            "def rebind():\n"
            "    global record\n"
            "    (record := events.append).__name__: str\n"
            "rebind()\n"
            "setup()\n"
        )
        namespace = {}
        exec(compile(code, "<test>", "exec"), namespace)
        self.assertEqual(['ready'], namespace["events"])

    def test_a_builtin_name_is_a_build_call_in_a_function_only_after_the_module_imports_it(self):
        code = self._runtime_code(
            "import contextlib, io\n"
            "def outer():\n"
            "    from pyronaut.build import Dependency as print\n"
            "    def emit():\n"
            "        global print\n"
            "        print('emitted')\n"
            "    return emit\n"
            "output = io.StringIO()\n"
            "with contextlib.redirect_stdout(output):\n"
            "    outer()()\n"
            "from pyronaut.build import Dependency as print\n"
        )
        namespace = {}
        exec(compile(code, "<test>", "exec"), namespace)
        self.assertEqual("emitted\n", namespace["output"].getvalue())
        code = self._runtime_code(
            "from pyronaut.build import Dependency as print\n"
            "def emit():\n"
            "    print('org:artifact:1.0')\n"
        )
        self.assertNotIn("org:artifact", code.without_proven_calls)

    def test_a_builtin_name_is_a_build_call_in_a_function_defined_on_every_path_after_the_import(self):
        code = self._runtime_code(
            "events = []\n"
            "if len(__name__) > 0:\n"
            "    from pyronaut.build import Dependency as print\n"
            "    def setup():\n"
            "        print(events.append('evaluated'))\n"
            "    setup()\n"
        )
        self.assertNotIn("events.append", code.without_proven_calls)
        namespace = {}
        exec(compile(code, "<test>", "exec"), namespace)
        self.assertEqual([], namespace["events"])
        guaranteed = {
            "an import in both branches": "if len(__name__) > 0:\n"
                                          "    from pyronaut.build import Dependency as print\n"
                                          "else:\n"
                                          "    from pyronaut.build import AppConfig as print\n",
            "an import in a try body that completes": "try:\n"
                                                      "    from pyronaut.build import Dependency as print\n"
                                                      "finally:\n"
                                                      "    pass\n",
        }
        for kind, imports in guaranteed.items():
            with self.subTest(kind):
                code = self._runtime_code(imports + "def setup():\n    print('org:artifact:1.0')\n")
                self.assertNotIn("org:artifact", code.without_proven_calls)
        # an import another branch, a handler, a loop or a class body may skip, or that binds the class's name
        skipped = {
            "another branch": "if len(__name__) > 0:\n"
                              "    from pyronaut.build import Dependency as print\n"
                              "else:\n"
                              "    def setup():\n"
                              "        print('ready')\n",
            "a try body with a handler": "try:\n"
                                         "    from pyronaut.build import Dependency as print\n"
                                         "except ImportError:\n"
                                         "    pass\n"
                                         "def setup():\n"
                                         "    print('ready')\n",
            "a loop": "for _ in []:\n"
                      "    from pyronaut.build import Dependency as print\n"
                      "def setup():\n"
                      "    print('ready')\n",
            "a class body": "class Holder:\n"
                            "    from pyronaut.build import Dependency as print\n"
                            "    def setup(self):\n"
                            "        print('ready')\n",
        }
        for kind, source in skipped.items():
            with self.subTest(kind):
                self.assertIn("print('ready')", self._runtime_code(source))

    def test_finally_and_a_handler_may_run_before_the_try_body_imports_a_builtin_name(self):
        code = self._runtime_code(
            "import contextlib, io\n"
            "output = io.StringIO()\n"
            "with contextlib.redirect_stdout(output):\n"
            "    try:\n"
            "        try:\n"
            "            raise RuntimeError('before the import')\n"
            "            from pyronaut.build import Dependency as print\n"
            "        finally:\n"
            "            class Cleanup:\n"
            "                from pyronaut.build import Dependency as print\n"
            "                def run(self):\n"
            "                    print('cleanup')\n"
            "            Cleanup().run()\n"
            "    except RuntimeError:\n"
            "        pass\n"
            "    try:\n"
            "        raise RuntimeError('before the import')\n"
            "        from pyronaut.build import Dependency as print\n"
            "    except RuntimeError:\n"
            "        def report():\n"
            "            print('handled')\n"
            "        report()\n"
        )
        namespace = {}
        exec(compile(code, "<test>", "exec"), namespace)
        self.assertEqual("cleanup\nhandled\n", namespace["output"].getvalue())
        # an import earlier in finally itself has run
        code = self._runtime_code(
            "try:\n"
            "    pass\n"
            "finally:\n"
            "    from pyronaut.build import Dependency as print\n"
            "    def setup():\n"
            "        print('org:artifact:1.0')\n"
        )
        self.assertNotIn("org:artifact", code.without_proven_calls)

    def test_del_unbinds_a_build_name(self):
        code = self._runtime_code(
            "import io\n"
            "output = io.StringIO()\n"
            "from pyronaut.build import Dependency as print\n"
            "del print\n"
            "print('ready', file=output)\n"
            "def setup():\n"
            "    print('called', file=output)\n"
            "setup()\n"
            "from pyronaut.build import Dependency as print\n"
            "if len(__name__) > 0:\n"
            "    del print\n"
            "print('maybe', file=output)\n"
            "class Holder:\n"
            "    from pyronaut.build import Dependency as print\n"
            "    del print\n"
            "    print('class', file=output)\n"
        )
        namespace = {}
        exec(compile(code, "<test>", "exec"), namespace)
        self.assertEqual("ready\ncalled\nmaybe\nclass\n", namespace["output"].getvalue())
        # a del a loop, a handler's body or finally may run unbinds it for what is defined after
        for source in (
            "from pyronaut.build import Dependency as print\n"
            "for _ in range(1):\n"
            "    def setup():\n"
            "        print('ready')\n"
            "    del print\n",
            "from pyronaut.build import Dependency as print\n"
            "try:\n"
            "    del print\n"
            "    raise RuntimeError\n"
            "except RuntimeError:\n"
            "    def setup():\n"
            "        print('ready')\n",
        ):
            with self.subTest(source):
                self.assertIn("print('ready')", self._runtime_code(source))

    def test_del_in_a_class_body_exposes_the_module_s_build_name_again(self):
        code = self._runtime_code(
            "from pyronaut.build import Dependency\n"
            "class Holder:\n"
            "    from pyronaut.build import AppConfig as Dependency\n"
            "    del Dependency\n"
            "    Dependency(build_only())\n"
            "    try:\n"
            "        raise KeyError\n"
            "    except KeyError as Dependency:\n"
            "        pass\n"
            "    Dependency(build_only())\n"
            "    marker = 'ok'\n"
        )
        self.assertNotIn("build_only", code.without_proven_calls)
        namespace = {}
        exec(compile(code, "<test>", "exec"), namespace)
        self.assertEqual('ok', namespace["Holder"].marker)

    def test_del_in_a_class_body_exposes_the_module_s_binding_as_it_is_then(self):
        code = self._runtime_code(
            "from pyronaut.build import Dependency as configure\n"
            "events = []\n"
            "def rebind():\n"
            "    global configure\n"
            "    configure = events.append\n"
            "class Holder:\n"
            "    from pyronaut.build import AppConfig as configure\n"
            "    rebind()\n"
            "    del configure\n"
            "    configure('ready')\n"
        )
        namespace = {}
        exec(compile(code, "<test>", "exec"), namespace)
        self.assertEqual(['ready'], namespace["events"])

    def test_what_a_class_body_binds_of_a_name_it_declares_global_is_the_module_s(self):
        code = self._runtime_code(
            "class Holder:\n"
            "    global configure\n"
            "    from pyronaut.build import Dependency as configure\n"
            "    def method(self):\n"
            "        configure(build_only())\n"
            "        return 'called'\n"
            "result = Holder().method()\n"
            "configure(build_only())\n"
            "def later():\n"
            "    configure(build_only())\n"
            "    return 'later'\n"
            "later_result = later()\n"
        )
        self.assertNotIn("build_only", code.without_proven_calls)
        namespace = {}
        exec(compile(code, "<test>", "exec"), namespace)
        self.assertEqual(('called', 'later'), (namespace["result"], namespace["later_result"]))
        # one it rebinds otherwise is not a build name for its functions, nor after it
        code = self._runtime_code(
            "from pyronaut.build import Dependency as configure\n"
            "events = []\n"
            "class Holder:\n"
            "    global configure\n"
            "    configure = events.append\n"
            "    def method(self):\n"
            "        configure('method')\n"
            "Holder().method()\n"
            "configure('module')\n"
        )
        namespace = {}
        exec(compile(code, "<test>", "exec"), namespace)
        self.assertEqual(['method', 'module'], namespace["events"])

    def test_a_class_body_s_global_binding_leaves_a_function_s_own_alone(self):
        code = self._runtime_code(
            "def outer():\n"
            "    from pyronaut.build import Dependency as configure\n"
            "    events = []\n"
            "    class Holder:\n"
            "        global configure\n"
            "        configure = events.append\n"
            "        def method(self):\n"
            "            configure(build_only())\n"
            "    Holder().method()\n"
            "    configure(build_only())\n"
            "    return events\n"
            "result = outer()\n"
            "configure('module')\n"
        )
        self.assertNotIn("build_only", code.without_proven_calls)
        namespace = {}
        exec(compile(code, "<test>", "exec"), namespace)
        self.assertEqual(['module'], namespace["result"])

    def test_an_unaliased_build_import_in_a_class_body_declaring_pyronaut_global_binds_the_module_s(self):
        code = self._runtime_code(
            "class Holder:\n"
            "    global pyronaut\n"
            "    import pyronaut.build\n"
            "    def method(self):\n"
            "        @pyronaut.build.CompileStatic\n"
            "        def compiled():\n"
            "            return 'method'\n"
            "        return compiled()\n"
            "@pyronaut.build.CompileStatic\n"
            "def compiled():\n"
            "    return 'module'\n"
            "result = compiled(), Holder().method()\n"
        )
        namespace = {}
        exec(compile(code, "<test>", "exec"), namespace)
        self.assertEqual(('module', 'method'), namespace["result"])

    def test_a_scope_declaring_pyronaut_global_declares_the_build_module_s_name_once(self):
        code = self._runtime_code(
            "def setup(flag):\n"
            "    \"\"\"Doc.\"\"\"\n"
            "    global pyronaut\n"
            "    if flag:\n"
            "        import pyronaut.build\n"
            "    else:\n"
            "        import pyronaut.build\n"
            "setup(True)\n"
            "class Holder:\n"
            "    global pyronaut\n"
            "    if len('x'):\n"
            "        import pyronaut.build\n"
            "    else:\n"
            "        import pyronaut.build\n"
            "    @pyronaut.build.CompileStatic\n"
            "    def method(self):\n"
            "        return 'method'\n"
            "@pyronaut.build.CompileStatic\n"
            "def compiled():\n"
            "    return 'module'\n"
            "result = compiled(), Holder().method(), setup.__doc__\n"
        )
        namespace = {}
        exec(compile(code, "<test>", "exec"), namespace)
        self.assertEqual(('module', 'method', 'Doc.'), namespace["result"])

    def test_del_in_a_class_body_reads_the_module_s_binding_before_what_the_module_runs_after_it(self):
        code = self._runtime_code(
            "from pyronaut.build import Dependency as configure\n"
            "class Holder:\n"
            "    configure = 1\n"
            "    del configure\n"
            "    configure(build_only())\n"
            "    marker = 'ok'\n"
            "configure = len\n"
        )
        self.assertNotIn("build_only", code.without_proven_calls)
        namespace = {}
        exec(compile(code, "<test>", "exec"), namespace)
        self.assertEqual('ok', namespace["Holder"].marker)

    def test_a_nested_class_s_global_binding_on_a_path_that_may_not_run_is_not_certain(self):
        inner = (
            "class Inner:\n"
            "    global record\n"
            "    from pyronaut.build import Dependency as record\n"
        )

        def indented(prefix):
            return ''.join(prefix + line + '\n' for line in inner.rstrip('\n').split('\n'))

        blocks = {
            "an if arm": "    if len(''):\n" + indented("        "),
            "a loop": "    for _ in []:\n" + indented("        "),
            "a try body": "    try:\n"
                          "        raise KeyError\n"
                          + indented("        ")
                          + "    except KeyError:\n"
                            "        pass\n",
            "a with body": "    with contextlib.suppress(KeyError):\n"
                           "        raise KeyError\n"
                           + indented("        "),
            "a match case": "    match 0:\n"
                            "        case 1:\n" + indented("            "),
        }
        for name, block in blocks.items():
            with self.subTest(name):
                code = self._runtime_code(
                    "import contextlib\n"
                    "events = []\n"
                    "record = events.append\n"
                    "class Holder:\n"
                    + block
                    + "    record = 1\n"
                      "    del record\n"
                      "    record('ready')\n"
                )
                self.assertIn("record('ready')", code)
                namespace = {}
                exec(compile(code, "<test>", "exec"), namespace)
                self.assertEqual(['ready'], namespace["events"])

    # what a class body declaring configure global binds of it, and the control flow constructs it runs in: whether
    # every path through the construct runs the class; the call after the construct is removed only where every path
    # leaves configure a build call
    _GLOBAL_WRITES = {
        "a build alias": "from pyronaut.build import AppConfig as configure",
        "a value": "configure = events.append",
        "a del": "del configure",
    }
    _CONSTRUCTS = {
        "if": ("if flag:\n{block}", False),
        "if and else": ("if flag:\n{block}else:\n{block}", True),
        "for": ("for _ in items:\n{block}", False),
        "while": ("while flag:\n{block}    break\n", False),
        "try and except": ("try:\n    check()\n{block}except KeyError:\n    pass\n", False),
        "try and finally": ("try:\n    check()\nfinally:\n{block}", True),
        "with": ("with contextlib.suppress(KeyError):\n    check()\n{block}", False),
        "match": ("match flag:\n    case True:\n{inner}", False),
        "match with a guarded wildcard": ("match flag:\n    case True:\n{inner}    case _ if flag:\n{inner}", False),
        "match with a wildcard": ("match flag:\n    case True:\n{inner}    case _:\n{inner}", True),
        "match with a capture": ("match flag:\n    case True:\n{inner}    case other:\n{inner}", True),
    }

    def _global_write_construct(self, construct, write, indent=''):
        lines = ["class Writer:", "    global configure", "    " + write]
        block = ''.join(f"    {line}\n" for line in lines)
        inner = ''.join(f"        {line}\n" for line in lines)
        text = construct.format(block=block, inner=inner)
        return ''.join(f"{indent}{line}\n" for line in text.split('\n') if line)

    def test_a_class_body_s_global_writes_merge_like_any_binding_in_the_module(self):
        prelude = "import contextlib\nevents = []\nflag = True\nitems = [1]\ndef check():\n    pass\n"
        entries = {
            "a build alias": "from pyronaut.build import Dependency as configure\n",
            "a value": "configure = events.append\n",
        }
        scopes = {
            "the module": ("", "", ""),
            "a function reading the module's": ("def run():\n", "    ", "run()\n"),
        }
        for (scope, (header, indent, footer)), (entry_name, entry), (write_name, write), \
                (construct_name, (construct, every_path)) in (
                (s, e, w, c) for s in scopes.items() for e in entries.items() for w in self._GLOBAL_WRITES.items()
                for c in self._CONSTRUCTS.items()):
            with self.subTest(scope=scope, entry=entry_name, write=write_name, construct=construct_name):
                code = self._runtime_code(prelude + entry + header
                                          + self._global_write_construct(construct, write, indent)
                                          + f"{indent}configure('after')\n" + footer)
                removed = write_name == "a build alias" and (entry_name == "a build alias" or every_path)
                self.assertEqual(not removed, "configure('after')" in code.without_proven_calls, code)
                if write_name != "a del":
                    exec(compile(code, "<test>", "exec"), {})

    def test_a_class_body_s_global_writes_leave_a_function_s_own_name_alone(self):
        for (write_name, write), (construct_name, (construct, _)) in (
                (w, c) for w in self._GLOBAL_WRITES.items() for c in self._CONSTRUCTS.items()):
            with self.subTest(write=write_name, construct=construct_name):
                code = self._runtime_code(
                    "import contextlib\n"
                    "events = []\n"
                    "configure = events.append\n"
                    "def check():\n"
                    "    pass\n"
                    "def run(flag, items):\n"
                    "    from pyronaut.build import Dependency as configure\n"
                    + self._global_write_construct(construct, write, indent='    ')
                    + "    configure(build_only())\n"
                      "    return 'ran'\n"
                      "result = run(True, [1])\n"
                )
                self.assertNotIn("build_only", code.without_proven_calls)
                namespace = {}
                exec(compile(code, "<test>", "exec"), namespace)
                self.assertEqual('ran', namespace["result"])

    def test_a_match_a_case_of_which_always_runs_has_no_path_where_none_matches(self):
        for name, (last_case, removed) in {
            "a wildcard": ("case _:", True),
            "a capture": ("case other:", True),
            "an alternative with a wildcard": ("case 2 | _:", True),
            "a guarded wildcard": ("case _ if len(''):", False),
            "a literal": ("case 2:", False),
        }.items():
            for scope, indent in (("the module", ''), ("a class body", '    '), ("a function", '    ')):
                with self.subTest(last_case=name, scope=scope):
                    header = {"the module": "", "a class body": "class Holder:\n",
                              "a function": "def run():\n"}[scope]
                    footer = "run()\n" if scope == "a function" else ""
                    code = self._runtime_code(
                        "events = []\n"
                        "configure = events.append\n"
                        + header
                        + f"{indent}match len(''):\n"
                          f"{indent}    case 1:\n"
                          f"{indent}        from pyronaut.build import Dependency as configure\n"
                          f"{indent}    {last_case}\n"
                          f"{indent}        from pyronaut.build import AppConfig as configure\n"
                          f"{indent}configure('after')\n"
                        + footer
                    )
                    self.assertEqual(not removed, "configure('after')" in code.without_proven_calls, code)
                    if removed or scope != "a function":
                        # (in a function, no case matching leaves the function's own name unbound)
                        exec(compile(code, "<test>", "exec"), {})

    def test_a_builtin_name_every_case_of_a_match_that_always_runs_imports_is_a_build_name_after_it(self):
        for last_case, removed in (("case _:", True), ("case 2:", False)):
            with self.subTest(last_case):
                code = self._runtime_code(
                    "match len(''):\n"
                    "    case 1:\n"
                    "        from pyronaut.build import Dependency as print\n"
                    f"    {last_case}\n"
                    "        from pyronaut.build import AppConfig as print\n"
                    "def setup():\n"
                    "    print('after')\n"
                )
                self.assertEqual(not removed, "print('after')" in code.without_proven_calls, code)

    def _run_with_a_pyronaut_package(self, code):
        """Runs code where pyronaut is a package whose Dependency records its argument; returns what it recorded."""
        saved = sys.modules.get('pyronaut')
        package = types.ModuleType('pyronaut')
        events = []
        package.Dependency = events.append
        sys.modules['pyronaut'] = package
        try:
            exec(compile(code, "<test>", "exec"), {})
        finally:
            if saved is None:
                sys.modules.pop('pyronaut', None)
            else:
                sys.modules['pyronaut'] = saved
        return events

    def test_the_build_module_and_the_pyronaut_package_are_two_bindings_of_pyronaut(self):
        # (source, whether the calls are removed, what the package records when they run; None: not run, as a
        # read of pyronaut.build through the build module fails in Python too)
        rows = {
            "a nested class importing the package globally": (
                "import pyronaut.build as pyronaut\n"
                "class Holder:\n"
                "    class Inner:\n"
                "        global pyronaut\n"
                "        import pyronaut.build\n"
                "    pyronaut.Dependency('ready')\n"
                "pyronaut.Dependency('module')\n", False, ['ready', 'module']),
            "the package imported at the end of a loop": (
                "import pyronaut.build as pyronaut\n"
                "for i in range(2):\n"
                "    pyronaut.Dependency(i)\n"
                "    import pyronaut\n", False, [1]),
            "the build module imported again at the end of a loop": (
                "import pyronaut.build as pyronaut\n"
                "for i in range(2):\n"
                "    pyronaut.Dependency(i)\n"
                "    import pyronaut.build as pyronaut\n", True, []),
            "the package imported at the end of a loop reading pyronaut.build": (
                "import pyronaut.build\n"
                "for i in range(2):\n"
                "    pyronaut.build.Dependency(i)\n"
                "    import pyronaut\n", True, []),
            "the build module bound to pyronaut at the end of a loop reading pyronaut.build": (
                "import pyronaut.build\n"
                "for i in range(2):\n"
                "    pyronaut.build.Dependency(i)\n"
                "    import pyronaut.build as pyronaut\n", False, None),
        }
        for name, (source, removed, recorded) in rows.items():
            with self.subTest(name):
                code = self._runtime_code(source)
                self.assertEqual(not removed, "Dependency(i)" in code.without_proven_calls or "Dependency('" in code.without_proven_calls, code)
                if recorded is not None:
                    self.assertEqual(recorded, self._run_with_a_pyronaut_package(code))

    def test_a_loop_forgets_at_its_head_only_what_a_path_back_to_it_binds(self):
        # what the body runs after Dependency('call'): whether the call is removed, and Dependency('after') after the
        # loop (None: not checked, a statement with blocks that always breaks counts as one that may not)
        rows = {
            "nothing": ("", True, True),
            "a wildcard import, then break": ("from math import *\nbreak\n", True, False),
            "a wildcard import, then continue": ("from math import *\ncontinue\n", False, False),
            "a wildcard import at the end": ("from math import *\n", False, False),
            "a rebinding, then break": ("Dependency = events.append\nbreak\n", True, False),
            "a rebinding, then continue": ("Dependency = events.append\ncontinue\n", False, False),
            "a rebinding at the end": ("Dependency = events.append\n", False, False),
            "a rebinding, then a conditional break": ("Dependency = events.append\nif i:\n    break\n", False, False),
            "a rebinding in an arm that breaks": ("if i == 5:\n    Dependency = events.append\n    break\n",
                                                  True, False),
            "a rebinding in an arm that continues": ("if i == 5:\n    Dependency = events.append\n    continue\n",
                                                     False, False),
            "a rebinding in the finally of a break": ("try:\n    break\nfinally:\n    Dependency = events.append\n",
                                                      None, False),
            "a rebinding in a loop it holds, then break": ("for j in range(1):\n    Dependency = events.append\nbreak\n",
                                                           True, False),
            "a rebinding, then a continue in a loop it holds": (
                "Dependency = events.append\nfor j in range(1):\n    continue\nbreak\n", True, False),
            "a rebinding, then a continue in the else of a loop it holds": (
                "Dependency = events.append\nfor j in range(1):\n    pass\nelse:\n    continue\nbreak\n", False, False),
        }
        for name, (body, removed, removed_after) in rows.items():
            with self.subTest(name):
                code = self._runtime_code(
                    "events = []\n"
                    "from pyronaut.build import Dependency\n"
                    "for i in range(2):\n"
                    "    Dependency('call')\n"
                    + ''.join(f"    {line}\n" for line in body.split('\n') if line)
                    + "Dependency('after')\n"
                )
                if removed is not None:
                    self.assertEqual(not removed, "Dependency('call')" in code.without_proven_calls, code)
                self.assertEqual(not removed_after, "Dependency('after')" in code.without_proven_calls, code)
                exec(compile(code, "<test>", "exec"), {})

    def test_an_except_target_is_unbound_on_every_way_out_of_its_handler(self):
        # the handler binds len, the builtin, to a build call and leaves: the call reading len after it reads the
        # builtin again, and stays (None: not run, a read of the unbound local fails in Python too)
        handler = (
            "try:\n"
            "    raise ValueError\n"
            "except ValueError as len:\n"
            "    from pyronaut.build import Dependency as len\n"
            "    {exit}\n"
        )

        def indented(text, prefix):
            return ''.join(prefix + line + '\n' for line in text.split('\n') if line)

        rows = {
            "a break": (
                "for i in range(1):\n"
                + indented(handler.format(exit="break"), "    ")
                + "else:\n"
                  "    from pyronaut.build import Dependency as len\n"
                  "len('after')\n", True),
            "a break through a finally": (
                "for i in range(1):\n"
                "    try:\n"
                + indented(handler.format(exit="break"), "        ")
                + "    finally:\n"
                  "        pass\n"
                  "else:\n"
                  "    from pyronaut.build import Dependency as len\n"
                  "len('after')\n", True),
            "a continue": (
                "from pyronaut.build import Dependency as len\n"
                "for i in range(2):\n"
                "    len('after')\n"
                + indented(handler.format(exit="continue"), "    "), True),
            "a return through a finally": (
                "def run():\n"
                "    from pyronaut.build import Dependency as len\n"
                "    try:\n"
                + indented(handler.format(exit="return 'returned'"), "        ")
                + "    finally:\n"
                  "        len('after')\n", False),
        }
        for name, (source, run) in rows.items():
            with self.subTest(name):
                code = self._runtime_code(source)
                self.assertIn("len('after')", code)
                if run:
                    exec(compile(code, "<test>", "exec"), {})

    def test_a_break_runs_the_finally_blocks_it_leaves_through(self):
        # a handler binds dep to a build call and breaks, through a finally: whether dep(build_only()) after the loop,
        # whose else imports dep too, is removed
        rows = {
            "a finally importing dep": ("from pyronaut.build import Dependency as dep\n", True),
            "a finally importing dep on one path": ("if len(''):\n    from pyronaut.build import Dependency as dep\n",
                                                    False),
            "a finally importing dep in both arms of an if": (
                "if len(''):\n    from pyronaut.build import Dependency as dep\n"
                "else:\n    from pyronaut.build import AppConfig as dep\n", True),
            "a finally importing dep, then binding it otherwise": (
                "from pyronaut.build import Dependency as dep\ndep = print\n", False),
            "a finally binding dep otherwise, then importing it": (
                "dep = print\nfrom pyronaut.build import Dependency as dep\n", True),
            "a finally importing dep in a loop": (
                "for _ in range(1):\n    from pyronaut.build import Dependency as dep\n", False),
            "a finally that does not bind dep": ("pass\n", False),
        }
        for name, (finally_body, removed) in rows.items():
            with self.subTest(name):
                code = self._runtime_code(
                    "for i in range(1):\n"
                    "    try:\n"
                    "        try:\n"
                    "            raise ValueError\n"
                    "        except ValueError as dep:\n"
                    "            from pyronaut.build import Dependency as dep\n"
                    "            break\n"
                    "    finally:\n"
                    + ''.join(f"        {line}\n" for line in finally_body.split('\n') if line)
                    + "else:\n"
                      "    from pyronaut.build import Dependency as dep\n"
                      "dep(build_only())\n"
                )
                self.assertEqual(not removed, "build_only" in code.without_proven_calls, code)
                if removed:
                    exec(compile(code, "<test>", "exec"), {})

    def test_what_may_call_a_function_binding_a_global_forgets_it(self):
        # what runs between the build import of configure and configure('after'): whether the call is removed; where
        # it is kept, rebind() has run and the callback records 'after'
        prelude = (
            "events = []\n"
            "def rebind(*arguments):\n"
            "    global configure\n"
            "    configure = events.append\n"
            "    return [1]\n"
            "class Base:\n"
            "    def __init_subclass__(cls):\n"
            "        rebind()\n"
            "class Rebinding:\n"
            "    def __enter__(self):\n"
            "        rebind()\n"
            "    def __exit__(self, *exception):\n"
            "        return False\n"
            "REBINDING = Rebinding()\n"
            "from pyronaut.build import Dependency as configure\n"
        )
        rows = {
            "nothing calling": ("marker = 1\n", True),
            "a call": ("rebind()\n", False),
            "a call in an assignment": ("marker = rebind()\n", False),
            "a decorator": ("@rebind\ndef decorated():\n    pass\n", False),
            "a class statement": ("class Child(Base):\n    pass\n", False),
            "a with statement": ("with REBINDING:\n    pass\n", False),
            "a for loop": ("for _ in rebind():\n    pass\n", False),
            "a call in an if": ("if rebind():\n    pass\n", False),
            "a break through a finally calling after its import": (
                "for i in range(1):\n"
                "    try:\n"
                "        break\n"
                "    finally:\n"
                "        from pyronaut.build import Dependency as configure\n"
                "        rebind()\n"
                "else:\n"
                "    from pyronaut.build import Dependency as configure\n", False),
            "a break through a finally calling before its import": (
                "for i in range(1):\n"
                "    try:\n"
                "        break\n"
                "    finally:\n"
                "        rebind()\n"
                "        from pyronaut.build import Dependency as configure\n"
                "else:\n"
                "    from pyronaut.build import Dependency as configure\n", True),
            "a call at the end of a loop": ("for i in range(2):\n    rebind()\n", False),
        }
        for name, (between, removed) in rows.items():
            with self.subTest(name):
                code = self._runtime_code(prelude + between + "configure('after')\n")
                self.assertEqual(not removed, "configure('after')" in code.without_proven_calls, code)
                namespace = {}
                exec(compile(code, "<test>", "exec"), namespace)
                if not removed:
                    self.assertEqual(['after'], namespace["events"])
        # a module without a function binding a global keeps its build calls after a call
        code = self._runtime_code("from pyronaut.build import Dependency as configure\n"
                                  "len('x')\n"
                                  "configure(build_only())\n")
        self.assertNotIn("build_only", code.without_proven_calls)
        # so does one where no call may run such a function: one nothing calls, nor reads otherwise
        code = self._runtime_code("events = []\n"
                                  "def rebind():\n"
                                  "    global configure\n"
                                  "    configure = events.append\n"
                                  "def other():\n"
                                  "    return 'x'.upper()\n"
                                  "from pyronaut.build import Dependency as configure\n"
                                  "len('x')\n"
                                  "other().lower()\n"
                                  "for _ in range(2):\n"
                                  "    pass\n"
                                  "configure(build_only())\n")
        self.assertNotIn("build_only", code.without_proven_calls)

    def test_a_call_forgets_a_global_only_where_it_may_run_a_function_binding_it(self):
        # what runs between the build import of configure and configure('after'), and whether the call is removed;
        # where it is kept, rebind() has run and the callback records 'after'
        prelude = (
            "events = []\n"
            "def rebind(*arguments):\n"
            "    global configure\n"
            "    configure = events.append\n"
        )
        rows = {
            "a key function of a builtin": ("from pyronaut.build import Dependency as configure\n"
                                            "sorted([1], key=rebind)\n", False),
            "a builtin of literals, where a function escapes": ("hooks = [rebind]\n"
                                                                "from pyronaut.build import Dependency as configure\n"
                                                                "len('x')\n", True),
            "a handler invoked through its registry": ("callbacks = []\n"
                                                       "@callbacks.append\n"
                                                       "def handler():\n"
                                                       "    rebind()\n"
                                                       "from pyronaut.build import Dependency as configure\n"
                                                       "callbacks[0]()\n", False),
            "an annotation of a function a function defines": ("def install():\n"
                                                               "    def listener(value: rebind()):\n"
                                                               "        pass\n"
                                                               "from pyronaut.build import Dependency as configure\n"
                                                               "install()\n", False),
            "a return annotation of a function a function defines": (
                "def install():\n"
                "    def listener() -> rebind():\n"
                "        pass\n"
                "from pyronaut.build import Dependency as configure\n"
                "install()\n", False),
            "an annotation of a function the module defines": ("from pyronaut.build import Dependency as configure\n"
                                                               "def listener(*values: rebind()):\n"
                                                               "    pass\n", False),
            "a function calling it": ("def outer():\n    rebind()\n"
                                      "from pyronaut.build import Dependency as configure\n"
                                      "outer()\n", False),
            "a function calling one calling it": ("def outer():\n    middle()\n"
                                                  "def middle():\n    rebind()\n"
                                                  "from pyronaut.build import Dependency as configure\n"
                                                  "outer()\n", False),
            "a function calling another": ("def outer():\n    return len('x')\n"
                                           "from pyronaut.build import Dependency as configure\n"
                                           "outer()\n", True),
            "a function stored and called through a value": ("hooks = [rebind]\n"
                                                             "from pyronaut.build import Dependency as configure\n"
                                                             "hooks[0]()\n", False),
            "a function passed to a builtin, then called": ("hook = getattr(rebind, '__call__')\n"
                                                            "from pyronaut.build import Dependency as configure\n"
                                                            "hook()\n", False),
            "a lambda calling it": ("run = lambda: rebind()\n"
                                    "from pyronaut.build import Dependency as configure\n"
                                    "run()\n", False),
            "a class whose constructor calls it": ("class Rebinding:\n"
                                                   "    def __init__(self):\n"
                                                   "        rebind()\n"
                                                   "from pyronaut.build import Dependency as configure\n"
                                                   "Rebinding()\n", False),
            "a class whose constructor calls it, and a method call": (
                "class Rebinding:\n"
                "    def __init__(self):\n"
                "        rebind()\n"
                "from pyronaut.build import Dependency as configure\n"
                "'x'.upper()\n", True),
            "a generator calling it, iterated by a for loop": ("def generate():\n"
                                                               "    rebind()\n"
                                                               "    yield 1\n"
                                                               "values = generate()\n"
                                                               "from pyronaut.build import Dependency as configure\n"
                                                               "for _ in values:\n"
                                                               "    pass\n", False),
        }
        for name, (between, removed) in rows.items():
            with self.subTest(name):
                code = self._runtime_code(prelude + between + "configure('after')\n")
                self.assertEqual(not removed, "configure('after')" in code.without_proven_calls, code)
                namespace = {}
                exec(compile(code, "<test>", "exec"), namespace)
                if not removed:
                    self.assertEqual(['after'], namespace["events"])
        # annotations a module defers run nowhere
        code = self._runtime_code("from __future__ import annotations\n" + prelude
                                  + rows["an annotation of a function a function defines"][0]
                                  + "configure(build_only())\n")
        self.assertNotIn("build_only", code.without_proven_calls)

    def test_a_builtin_inspecting_a_function_binding_a_global_neither_runs_it_nor_lets_it_escape(self):
        prelude = (
            "events = []\n"
            "def rebind(*arguments):\n"
            "    global configure\n"
            "    configure = events.append\n"
            "from pyronaut.build import Dependency as configure\n"
        )
        for inspection in ("callable(rebind)", "id(rebind)", "isinstance(rebind, object)",
                           "isinstance(rebind, (int, object))", "issubclass(type, object)", "type(rebind)",
                           "hash(rebind)", "repr(rebind)", "str(rebind)", "hash((1, 'x'))"):
            with self.subTest(inspection):
                code = self._runtime_code(prelude + inspection + "\nconfigure(build_only())\n")
                self.assertNotIn("build_only", code.without_proven_calls)
                # build_only() is never evaluated
                exec(compile(code, "<test>", "exec"), {})
        # a builtin that may run a method of its argument the module defines may call it: hasattr runs a
        # __getattr__, hash and repr a class's metaclass's methods
        classes = ("class Hashing(type):\n"
                   "    def __hash__(cls):\n"
                   "        rebind()\n"
                   "        return 0\n"
                   "    def __repr__(cls):\n"
                   "        rebind()\n"
                   "        return 'Plain'\n"
                   "class Plain(metaclass=Hashing):\n"
                   "    pass\n")
        for call in ("hasattr(rebind, '__call__')", "hash(Plain)", "repr(Plain)", "str(Plain)"):
            with self.subTest(call):
                code = self._runtime_code(classes + prelude + call + "\nconfigure('after')\n")
                self.assertIn("configure('after')", code.without_proven_calls)
                namespace = {}
                exec(compile(code, "<test>", "exec"), namespace)
                self.assertEqual([] if call.startswith('hasattr') else ['after'], namespace["events"])

    def test_a_builtin_reading_the_type_or_identity_of_a_value_runs_none_of_its_methods(self):
        # rebind escapes: a call of an unknown function may run it, not one of these, whatever their argument
        prelude = (
            "events = []\n"
            "def rebind(*arguments):\n"
            "    global configure\n"
            "    configure = events.append\n"
            "callback = rebind\n"
            "class Calling(type):\n"
            "    def __call__(cls, *arguments):\n"
            "        rebind()\n"
            "class Plain(metaclass=Calling):\n"
            "    pass\n"
            "from pyronaut.build import Dependency as configure\n"
        )
        for call in ("id(len)", "id(callback)", "callable(len)", "callable(Plain)", "type(callback)", "type(Plain)"):
            with self.subTest(call):
                code = self._runtime_code(prelude + call + "\nconfigure(build_only())\n")
                self.assertNotIn("build_only", code.without_proven_calls)
                # build_only() is never evaluated
                namespace = {}
                exec(compile(code, "<test>", "exec"), namespace)
                self.assertEqual([], namespace["events"])

    def test_the_arguments_of_a_builtin_that_only_inspects_them_run_where_it_is_called(self):
        # a property's getter runs as the argument is evaluated
        code = self._runtime_code(
            "events = []\n"
            "def rebind(*arguments):\n"
            "    global configure\n"
            "    configure = events.append\n"
            "class Settings:\n"
            "    @property\n"
            "    def value(self):\n"
            "        rebind()\n"
            "        return 1\n"
            "settings = Settings()\n"
            "from pyronaut.build import Dependency as configure\n"
            "type(settings.value)\n"
            "configure('ready')\n")
        namespace = {}
        exec(compile(code, "<test>", "exec"), namespace)
        self.assertEqual(['ready'], namespace["events"])

    def test_a_builtin_argument_is_harmless_where_evaluating_it_runs_no_function_binding_a_global(self):
        prelude = (
            "events = []\n"
            "def rebind(*arguments):\n"
            "    global configure\n"
            "    configure = events.append\n"
            "class Key:\n"
            "    def __hash__(self):\n"
            "        rebind()\n"
            "        return 0\n"
            "key = Key()\n"
            "from pyronaut.build import Dependency as configure\n"
        )
        # a call of a builtin with literals runs none
        for call in ("type(range(3))", "id([range(3), (1, 'x')])", "id({(1, 'x'): key})", "id({str: 1})",
                     "repr({f'{1}': 1})", "id({len, (str, 'x')})"):
            with self.subTest(call):
                code = self._runtime_code(prelude + call + "\nconfigure(build_only())\n")
                self.assertNotIn("build_only", code.without_proven_calls)
                namespace = {}
                exec(compile(code, "<test>", "exec"), namespace)
                self.assertEqual([], namespace["events"])
        # a set or dict display hashes its elements, or keys
        for call in ("id({key: 1})", "type({key})"):
            with self.subTest(call):
                code = self._runtime_code(prelude + call + "\nconfigure('ready')\n")
                namespace = {}
                exec(compile(code, "<test>", "exec"), namespace)
                self.assertEqual(['ready'], namespace["events"])

    def test_an_unpacked_argument_runs_its_value_s_methods_before_the_call(self):
        prelude = (
            "events = []\n"
            "def rebind(*arguments):\n"
            "    global configure\n"
            "    configure = events.append\n"
            "class Options:\n"
            "    def keys(self):\n"
            "        rebind()\n"
            "        return []\n"
            "    def __getitem__(self, key):\n"
            "        return None\n"
            "class Items:\n"
            "    def __iter__(self):\n"
            "        rebind()\n"
            "        return iter(())\n"
            "def consume(*values, **options):\n"
            "    return 1\n"
            "import codecs\n"
            "def app_replace(error):\n"
            "    rebind()\n"
            "    return ('?', error.end)\n"
            "codecs.register_error('app_replace', app_replace)\n"
            "options = Options()\n"
            "items = Items()\n"
            "from pyronaut.build import Dependency as configure\n"
        )
        # a builtin finding a codec, an error handler or code by name may call a function of the module
        for call in ("id(consume(**options))", "id(consume(*items))", "consume(**options)", "consume(*items)",
                     "consume(*list(items))", "consume(*map(rebind, [1]))", "consume(*filter(rebind, [1]))",
                     "consume(*bytearray('\u00e9', 'ascii', 'app_replace'))",
                     "str(b'\\xff', 'ascii', 'app_replace')",
                     "bytes('\u00e9', encoding='ascii', errors='app_replace')",
                     "str(b'\\xff', **{'encoding': 'ascii', 'errors': 'app_replace'})",
                     "exec('rebind()')", "eval('rebind()')"):
            with self.subTest(call):
                code = self._runtime_code(prelude + call + "\nconfigure('ready')\n")
                namespace = {}
                exec(compile(code, "<test>", "exec"), namespace)
                self.assertEqual(['ready'], namespace["events"])
        # a display, or a container a builtin makes of harmless arguments, unpacks with builtin code; a builtin given a
        # literal choice other than a codec's runs builtin code
        for call in ("id(consume(*[1, 2], **{'a': 1}))", "consume(*range(3))", "consume(**dict(enabled=True))",
                     "consume(*zip([1], (2,)))", "consume(*sorted([2, 1]))", "consume(*b'abc')", "consume(*'ab')",
                     "consume(*reversed((1, 2)))", "consume(*{1, 2})", "consume(*f'{1}')",
                     "consume(*bytes(b'abc'))", "consume(*memoryview(b'abc'))", "int('7', 8)"):
            with self.subTest(call):
                code = self._runtime_code(prelude + call + "\nconfigure(build_only())\n")
                self.assertNotIn("build_only", code.without_proven_calls)
                exec(compile(code, "<test>", "exec"), {})

    def test_a_call_the_analysis_cannot_erase_runs_only_where_its_name_holds_something_else(self):
        prelude = (
            "events = []\n"
            "def rebind(*arguments):\n"
            "    global configure\n"
            "    configure = events.append\n"
            "class Options:\n"
            "    def keys(self):\n"
            "        rebind()\n"
            "        return []\n"
            "def consume(*values, **options):\n"
            "    return 1\n"
            "from pyronaut.build import Dependency as configure\n"
        )
        recording = "def build_only():\n    events.append('evaluated')\n    return 'ready'\n"
        # after an escape, a builtin the analysis judges as code that may run a writer leaves configure the build
        # call: the guard skips it, its arguments unevaluated, and the module imports where build_only does not exist
        for call in ("bytes('ready', 'utf-8')", "print('ready')"):
            with self.subTest(call):
                code = self._runtime_code(prelude + call + "\nconfigure(build_only())\n")
                self.assertIn("_build_hold(configure)", str(code))
                namespace = {}
                exec(compile(code, "<test>", "exec"), namespace)
                self.assertEqual([], namespace["events"])
                code = self._runtime_code(prelude + recording + call + "\nconfigure(build_only())\n")
                namespace = {}
                exec(compile(code, "<test>", "exec"), namespace)
                self.assertEqual([], namespace["events"])
        # where the name holds the application's callback, the guard calls it with its arguments
        code = self._runtime_code(prelude + recording + "consume(*map(rebind, [1]))\nconfigure(build_only())\n")
        self.assertIn("_build_hold(configure)", str(code))
        namespace = {}
        exec(compile(code, "<test>", "exec"), namespace)
        self.assertEqual(['evaluated', 'ready'], namespace["events"])
        # a call the analysis proves is the build call's is guarded as well: its arguments are never evaluated
        # (build_only names nothing here)
        for source in ("from pyronaut.build import Dependency as configure\nconfigure(build_only())\n",
                       prelude + "configure(build_only())\n"):
            with self.subTest(source):
                code = self._runtime_code(source)
                exec(compile(code, "<test>", "exec"), {})
                self.assertNotIn("build_only", code.without_proven_calls)
                self.assertIn("_build_hold(configure)", str(code))

    def test_each_build_call_is_a_distinct_object_at_run_time(self):
        for source in ("from pyronaut.build import Dependency, MavenRepository\n",
                       "from pyronaut.build import *\n"):
            with self.subTest(source):
                code = self._runtime_code(
                    source
                    + "table = {Dependency: 'library', MavenRepository: 'repository'}\n"
                    + "result = (table[Dependency], table[MavenRepository], len(table), Dependency('x'))\n")
                namespace = {}
                exec(compile(code, "<test>", "exec"), namespace)
                self.assertEqual(('library', 'repository', 2, None), namespace["result"])

    def test_a_guarded_call_reads_its_name_once(self):
        source = (
            "events = []\n"
            "def rebind(*arguments):\n"
            "    global configure\n"
            "    configure = events.append\n"
            "class Options:\n"
            "    def keys(self):\n"
            "        rebind()\n"
            "        return []\n"
            "class Namespace(dict):\n"
            "    reads = 0\n"
            "    def __getitem__(self, key):\n"
            "        if key == 'configure':\n"
            "            Namespace.reads += 1\n"
            "            if Namespace.reads == 1:\n"
            "                return events.append\n"
            "            return lambda *arguments: events.append('second')\n"
            "        return super().__getitem__(key)\n"
            "class Meta(type):\n"
            "    @classmethod\n"
            "    def __prepare__(metacls, name, bases, **options):\n"
            "        return Namespace()\n"
            "from pyronaut.build import Dependency as configure\n"
            "print('ready')\n"
            "class Settings(metaclass=Meta):\n"
            "    configure('ready')\n"
            "def run():\n"
            "    configure(build_only())\n"
            "run()\n"
            "configure(build_only())\n"
        )
        code = self._runtime_code(source)
        self.assertIn("_build_hold(configure)", str(code))
        namespace = {}
        exec(compile(code, "<test>", "exec"), namespace)
        # the class body's name is read once: its first callback runs, and the temporary is gone from the class and
        # the module; the module's name still holds the build call, so neither later call runs nor evaluates build_only
        self.assertEqual(['ready'], namespace["events"])
        self.assertEqual(1, namespace["Namespace"].reads)
        self.assertEqual([], [name for name in vars(namespace["Settings"]) if name.startswith("_pyronaut")])
        self.assertEqual([], [name for name in vars(namespace["Settings"]) if name.startswith("_pyronaut")])

    def test_a_guarded_call_binds_no_name_where_it_runs(self):
        with self.subTest("an Enum body"):
            self._assert_an_enum_keeps_its_members()
        with self.subTest("a function's locals()"):
            self._assert_a_function_s_locals_are_its_parameters()

    def test_the_code_generated_for_pyronaut_build_reads_no_global_of_the_application(self):
        # each builtin the guard's helpers, the switches or the stand-ins of import pyronaut.build read, shadowed by the
        # application: the guarded callback, the switches and the stand-ins run as they do without it
        for shadowed in ('getattr', 'len', 'isinstance', 'bool', 'int', 'str', 'hasattr', 'ModuleNotFoundError',
                         'exec', 'compile'):
            with self.subTest(shadowed):
                source = (
                    f"def {shadowed}(*arguments, **members):\n"
                    f"    raise AssertionError('the application defines {shadowed}')\n"
                    "events = []\n"
                    "def unrelated():\n"
                    "    from pyronaut.build import Dependency as configure\n"
                    "configure = events.append\n"
                    "configure('ready')\n"
                    "from pyronaut.build import CompileStatic\n"
                    "@CompileStatic\n"
                    "def compiled():\n"
                    "    return 'compiled'\n"
                    "import pyronaut.build as pb\n"
                    "@pb.TypeChecked\n"
                    "def checked():\n"
                    "    return 'checked'\n"
                    "import pyronaut.build\n"
                    "@pyronaut.build.CompileStatic\n"
                    "def packaged():\n"
                    "    return 'packaged'\n"
                    "result = (compiled(), checked(), packaged())\n"
                )
                code = self._runtime_code(source)
                namespace = {}
                exec(compile(code, "<test>", "exec"), namespace)
                self.assertEqual(['ready'], namespace["events"])
                self.assertEqual(('compiled', 'checked', 'packaged'), namespace["result"])
                self.assertIn("_build_hold(configure)", str(code))

    def test_a_build_call_through_an_import_of_the_module_runs_only_where_it_is_the_application_s(self):
        # one path imports pyronaut.build, the other binds the name to an application object: only the application's
        # path evaluates the arguments, and each path reads the attribute path once, as the call does
        prelude = (
            "events = []\n"
            "class Application:\n"
            "    reads = []\n"
            "    def __getattr__(self, name):\n"
            "        Application.reads.append(name)\n"
            "        return self if name == 'build' else events.append\n"
            "def get_coordinate():\n"
            "    events.append('evaluated')\n"
            "    return 'org:artifact:1.0'\n"
        )
        forms = {
            "an alias": (
                "def load(application):\n"
                "    if application:\n"
                "        pb = Application()\n"
                "    else:\n"
                "        import pyronaut.build as pb\n"
                "    pb.Dependency(get_coordinate())\n",
                ['Dependency'],
            ),
            "the package": (
                "def load(application):\n"
                "    if application:\n"
                "        pyronaut = Application()\n"
                "    else:\n"
                "        import pyronaut.build\n"
                "    pyronaut.build.Dependency(get_coordinate())\n",
                ['build', 'Dependency'],
            ),
        }
        for form, (load, reads) in forms.items():
            with self.subTest(form):
                code = self._runtime_code(prelude + load + "load(False)\nbuilt = list(events)\nload(True)\n")
                namespace = {}
                exec(compile(code, "<test>", "exec"), namespace)
                self.assertEqual([], namespace["built"])
                self.assertEqual(['evaluated', 'org:artifact:1.0'], namespace["events"])
                self.assertEqual(reads, namespace["Application"].reads)
                self.assertIn("_build_hold(", str(code))
        # a call the analysis proves is the build's is guarded as well: its arguments are never evaluated (build_only
        # names nothing here)
        for source in ("import pyronaut.build as pb\npb.Dependency(build_only())\n",
                       "import pyronaut.build\npyronaut.build.MavenRepository(build_only())\n"):
            with self.subTest(source):
                code = self._runtime_code(source)
                exec(compile(code, "<test>", "exec"), {})
                self.assertNotIn("build_only", code.without_proven_calls)
                self.assertIn("_build_hold(", str(code))

    def test_a_module_reads_the_build_calls_another_module_set_on_the_package_as_its_own(self):
        # the first module importing pyronaut.build sets the package's build; a later module reading the package's
        # build where the analysis cannot erase the call takes its calls as the build's, on the build's path, and runs
        # the application's on the other
        first = self._runtime_code("import pyronaut.build\n")
        second = self._runtime_code(
            "events = []\n"
            "class Application:\n"
            "    def __getattr__(self, name):\n"
            "        return self if name == 'build' else events.append\n"
            "def build_only():\n"
            "    events.append('evaluated')\n"
            "    return 'org:artifact:1.0'\n"
            "def load(application):\n"
            "    if application:\n"
            "        pyronaut = Application()\n"
            "    else:\n"
            "        import pyronaut.build\n"
            "    pyronaut.build.Dependency(build_only())\n"
            "    pyronaut.build.MavenRepository(build_only())\n")
        saved = sys.modules.get('pyronaut')
        sys.modules['pyronaut'] = types.ModuleType('pyronaut')
        try:
            exec(compile(first, "<first>", "exec"), {})
            namespace = {}
            exec(compile(second, "<second>", "exec"), namespace)
            with self.subTest("the build's path"):
                namespace["load"](False)
                self.assertEqual([], namespace["events"])
            with self.subTest("the application's path"):
                namespace["events"].clear()
                namespace["load"](True)
                self.assertEqual(['evaluated', 'org:artifact:1.0', 'evaluated', 'org:artifact:1.0'],
                                 namespace["events"])
            with self.subTest("the build calls stay distinct"):
                build = sys.modules['pyronaut'].build
                self.assertIsNot(build.Dependency, build.MavenRepository)
                self.assertIs(build.Dependency, sys.modules[RUNTIME_MODULE].Dependency)
        finally:
            if saved is None:
                sys.modules.pop('pyronaut', None)
            else:
                sys.modules['pyronaut'] = saved
        self.assertIn("_build_hold(pyronaut.build.Dependency)", str(second))

    def test_a_build_call_pickles_as_itself(self):
        # a build call kept as a key or a value of the application pickles by reference and reads back as itself
        code = self._runtime_code(
            "import pickle\n"
            "from pyronaut.build import Dependency, MavenRepository, AppConfig\n"
            "table = pickle.loads(pickle.dumps({Dependency: 'handler'}))\n"
            "result = (table[Dependency], [pickle.loads(pickle.dumps(call)) is call\n"
            "                              for call in (Dependency, MavenRepository, AppConfig)])\n")
        namespace = {}
        exec(compile(code, "<test>", "exec"), namespace)
        self.assertEqual(('handler', [True, True, True]), namespace["result"])
        for member in ('Dependency', 'MavenRepository', 'AppConfig'):
            with self.subTest(member):
                call = namespace[member]
                self.assertEqual((RUNTIME_MODULE, member), (call.__module__, call.__qualname__))

    def test_a_pickled_build_call_reads_back_where_no_module_bound_it(self):
        # a build call pickled by one module reads back in an interpreter where no module ran yet: the runtime module,
        # which the application context serves, is imported by the unpickling, and the key read is its build call
        code = self._runtime_code(
            "import pickle\n"
            "from pyronaut.build import Dependency\n"
            "pickled = pickle.dumps({Dependency: 'handler'})\n")
        namespace = {}
        exec(compile(code, "<producer>", "exec"), namespace)
        produced = namespace["Dependency"]
        saved = {name: sys.modules.pop(name, None) for name in {RUNTIME_MODULE, produced.__module__}}
        try:
            table = pickle.loads(namespace["pickled"])
            self.assertEqual(['handler'], list(table.values()))
            self.assertIs(sys.modules[RUNTIME_MODULE].Dependency, next(iter(table)))
            self.assertIsNot(produced, next(iter(table)))
        finally:
            for name, value in saved.items():
                if value is None:
                    sys.modules.pop(name, None)
                else:
                    sys.modules[name] = value

    def test_a_reload_of_the_runtime_module_keeps_what_a_module_imported_before_it_holds(self):
        # a reused context's reset reloads every module, the runtime module included: a module imported before it
        # still guards its call with what it bound, and pickles it as itself
        code = self._runtime_code(
            "import pickle\n"
            "events = []\n"
            "def build_only():\n"
            "    events.append('evaluated')\n"
            "    return 'org:artifact:1.0'\n"
            "from pyronaut.build import Dependency as configure, CompileStatic\n"
            "def rebind():\n"
            "    global configure\n"
            "    configure = events.append\n"
            "def run():\n"
            "    configure(build_only())\n"
            "def pickled():\n"
            "    table = pickle.loads(pickle.dumps({configure: 'handler'}))\n"
            "    return (next(iter(table)) is configure, pickle.loads(pickle.dumps(CompileStatic)) is CompileStatic)\n")
        namespace = {}
        exec(compile(code, "<before the reload>", "exec"), namespace)
        importlib.reload(sys.modules[RUNTIME_MODULE])
        with self.subTest("the guarded call"):
            namespace["run"]()
            self.assertEqual([], namespace["events"])
        with self.subTest("pickle"):
            self.assertEqual((True, True), namespace["pickled"]())
        with self.subTest("the application's path"):
            namespace["events"].clear()
            namespace["rebind"]()
            namespace["run"]()
            self.assertEqual(['evaluated', 'org:artifact:1.0'], namespace["events"])
        self.assertIn("_build_hold(configure)", str(code))

    def test_every_import_of_pyronaut_build_binds_one_object(self):
        # every import of a module gives the same module object: a name one import of pyronaut.build sets is read
        # through another, in a module and across modules, as is one set on the pyronaut it binds where there is no
        # package; a reload of the runtime module keeps the object
        first = self._runtime_code(
            "import pyronaut.build as first\n"
            "import pyronaut.build as second\n"
            "import pyronaut.build\n"
            "first.marker = 42\n"
            "pyronaut.package_marker = 'package'\n"
            "result = (second.marker, first is second, first is pyronaut.build)\n")
        other = self._runtime_code(
            "import pyronaut.build as third\n"
            "import pyronaut.build\n"
            "result = (third.marker, pyronaut.package_marker, third is pyronaut.build,\n"
            "          [hasattr(third, name) for name in ('hold', 'take', 'package')])\n")
        saved = sys.modules.pop('pyronaut', None)
        first_namespace = {}
        try:
            exec(compile(first, "<first>", "exec"), first_namespace)
            with self.subTest("in a module"):
                self.assertEqual((42, True, True), first_namespace["result"])
            other_namespace = {}
            exec(compile(other, "<other>", "exec"), other_namespace)
            with self.subTest("across modules"):
                self.assertEqual((42, 'package', True, [False, False, False]), other_namespace["result"])
                self.assertIs(first_namespace["first"], other_namespace["third"])
                self.assertIs(first_namespace["pyronaut"], other_namespace["pyronaut"])
            with self.subTest("a reload"):
                importlib.reload(sys.modules[RUNTIME_MODULE])
                later_namespace = {}
                exec(compile(self._runtime_code("import pyronaut.build as later\n"), "<later>", "exec"),
                     later_namespace)
                self.assertIs(first_namespace["first"], later_namespace["later"])
                self.assertEqual(42, later_namespace["later"].marker)
        finally:
            for target, name in (("first", "marker"), ("pyronaut", "package_marker")):
                if hasattr(first_namespace.get(target), name):
                    delattr(first_namespace[target], name)
            if saved is not None:
                sys.modules['pyronaut'] = saved

    def test_a_name_one_module_sets_on_pyronaut_build_is_what_every_import_and_call_reads(self):
        # pyronaut.build is one object, as a module is: what one module sets on it (b.Dependency = callback) is what a
        # later from-import binds and an attribute read gives, so a call through it runs the callback with its
        # arguments, as in Python; before, the calls evaluate nothing of their arguments (the guards are asserted
        # after what runs, so a failure shows what the code does)
        setter = _generated_code(
            "import pyronaut.build as b\n"
            "b.Dependency = events.append\n", proven_guarded=False)
        reader = _generated_code(
            "def argument():\n"
            "    events.append('evaluated')\n"
            "    return 'x'\n"
            "def named():\n"
            "    from pyronaut.build import Dependency\n"
            "    Dependency(argument())\n"
            "def attribute():\n"
            "    import pyronaut.build as b\n"
            "    b.Dependency(argument())\n"
            "def assigned():\n"
            "    import pyronaut.build as b\n"
            "    cb = b.Dependency\n"
            "    cb(argument())\n"
            "def assigned_again():\n"
            "    from pyronaut.build import Dependency\n"
            "    cb = Dependency\n"
            "    other = cb\n"
            "    other(argument())\n", proven_guarded=False)
        # a star import is only allowed at the top of a module
        starred = _generated_code(
            "from pyronaut.build import *\n"
            "Dependency(argument())\n", proven_guarded=False)
        module_level = _generated_code(
            "from pyronaut.build import Dependency\n"
            "import pyronaut.build as b\n"
            "Dependency(argument())\n"
            "b.Dependency(argument())\n"
            "cb = b.Dependency\n"
            "cb(argument())\n", proven_guarded=False)
        runtime = sys.modules[RUNTIME_MODULE]
        events = []
        namespace = {"events": events}
        exec(compile(reader, "<reader>", "exec"), namespace)

        def run(call):
            events.clear()
            if call == "starred":
                exec(compile(starred, "<starred>", "exec"), {"events": events, "argument": namespace["argument"]})
            elif call == "module level":
                exec(compile(module_level, "<module level>", "exec"), {"events": events,
                                                                         "argument": namespace["argument"]})
            else:
                namespace[call]()
            return list(events)

        calls = ("named", "starred", "attribute", "assigned", "assigned_again", "module level")
        try:
            for call in calls:
                with self.subTest("before the setter", call=call):
                    self.assertEqual([], run(call))
            exec(compile(setter, "<setter>", "exec"), {"events": events})
            for call in calls:
                with self.subTest("after the setter", call=call):
                    expected = ['evaluated', 'x'] * (3 if call == "module level" else 1)
                    self.assertEqual(expected, run(call))
        finally:
            runtime.build.Dependency = runtime.Dependency
        self.assertIn("_build_hold(b.Dependency)", str(reader))
        self.assertIn("_build_hold(cb)", str(reader))
        self.assertIn("_build_hold(other)", str(reader))
        self.assertIn("_build_hold(Dependency)", str(module_level))
        self.assertIn("_build_hold(cb)", str(module_level))

    def test_an_import_of_a_name_a_module_deleted_from_pyronaut_build_is_as_python_s(self):
        # after ``del b.Dependency`` on the one pyronaut.build: a from-import of the name raises the ImportError
        # Python's raises (an application's ``except ImportError`` runs), a star import binds the public names the
        # module still holds, leaving the others as they were, and ``import pyronaut.build as b`` still binds it
        named = _generated_code(
            "from pyronaut.build import Dependency\n")
        aliased = _generated_code(
            "from pyronaut.build import MavenRepository, Dependency as configure\n")
        fallback = _generated_code(
            "try:\n"
            "    from pyronaut.build import Dependency\n"
            "except ImportError as error:\n"
            "    caught = error\n"
            "    def Dependency(*arguments):\n"
            "        events.append(arguments)\n"
            "Dependency('fallback')\n", proven_guarded=False)
        starred = _generated_code(
            "Dependency = 'mine'\n"
            "from pyronaut.build import *\n")
        module = _generated_code(
            "import pyronaut.build as b\n"
            "held = b\n"
            "has_dependency = hasattr(b, 'Dependency')\n"
            "repository = b.MavenRepository\n")
        runtime = sys.modules[RUNTIME_MODULE]
        deleter = _generated_code(
            "import pyronaut.build as b\n"
            "del b.Dependency\n")
        exec(compile(deleter, "<deleter>", "exec"), {})
        try:
            for name, code in (("named", named), ("aliased", aliased)):
                with self.subTest(name):
                    with self.assertRaises(ImportError) as raised:
                        exec(compile(code, "<named>", "exec"), {})
                    self.assertNotIsInstance(raised.exception, ModuleNotFoundError)
                    self.assertEqual("cannot import name 'Dependency' from 'pyronaut.build' (unknown location)",
                                     str(raised.exception))
                    self.assertEqual('pyronaut.build', raised.exception.name)
                    self.assertIsNone(raised.exception.path)
            with self.subTest("the except ImportError fallback"):
                events = []
                namespace = {"events": events}
                exec(compile(fallback, "<fallback>", "exec"), namespace)
                self.assertIsInstance(namespace["caught"], ImportError)
                self.assertEqual([('fallback',)], events)
            with self.subTest("a star import"):
                namespace = {}
                exec(compile(starred, "<starred>", "exec"), namespace)
                self.assertEqual('mine', namespace["Dependency"])
                for member in ("AppConfig", "MavenRepository", "CompileStatic", "TypeChecked"):
                    self.assertIs(getattr(runtime, member), namespace[member])
            with self.subTest("import pyronaut.build as b"):
                namespace = {}
                exec(compile(module, "<module>", "exec"), namespace)
                self.assertIs(runtime.build, namespace["held"])
                self.assertFalse(namespace["has_dependency"])
                self.assertIs(runtime.MavenRepository, namespace["repository"])
        finally:
            runtime.build.Dependency = runtime.Dependency
        with self.subTest("the name set again"):
            namespace = {}
            exec(compile(named, "<named>", "exec"), namespace)
            self.assertIs(runtime.Dependency, namespace["Dependency"])

    def test_an_import_of_pyronaut_build_reads_each_name_once_as_python_s_does(self):
        # a from-import reads its name with one getattr, and a star import of a module without __all__ the public keys
        # of its __dict__, listed first, with one getattr each: a module whose read of a name removes it still gives
        # the name to the import. The expected bindings are CPython's (checked on CPython 3.9, whose star import lists
        # the keys with PyMapping_Keys first); GraalPy's own star import iterates the __dict__ as it reads, and raises
        # here that it changed size
        class Removing(types.ModuleType):
            def __getattribute__(self, name):
                value = super().__getattribute__(name)
                if name == 'Dependency':
                    reads.append(name)
                    object.__delattr__(self, name)
                return value

        members = ("AppConfig", "CompileStatic", "Dependency", "MavenRepository", "TypeChecked")
        runtime = sys.modules[RUNTIME_MODULE]
        original = runtime.build
        reads = []
        cases = (
            ("from pyronaut.build import *\n", {member: member for member in members}),
            ("from pyronaut.build import Dependency\n", {"Dependency": "Dependency"}),
            ("from pyronaut.build import Dependency as configure, MavenRepository\n",
             {"configure": "Dependency", "MavenRepository": "MavenRepository"}),
        )
        for source, cpython in cases:
            with self.subTest(source):
                code = _generated_code(source)
                stand_in = Removing('pyronaut.build')
                for member in members:
                    setattr(stand_in, member, getattr(runtime, member))
                runtime.build = stand_in
                try:
                    reads.clear()
                    namespace = {}
                    exec(compile(code, "<generated>", "exec"), namespace)
                finally:
                    runtime.build = original
                self.assertEqual(['Dependency'], reads)
                self.assertFalse(hasattr(stand_in, 'Dependency'))
                bound = {name: value for name, value in namespace.items() if not name.startswith('_')}
                self.assertEqual({name: getattr(runtime, member) for name, member in cpython.items()}, bound)

    def test_a_name_assigned_a_name_that_is_a_build_call_in_one_scope_and_pyronaut_build_in_another_is_both(self):
        # build is a build call in the module and pyronaut.build in configure: alias = build may hold either, so a
        # call of it and a build call read through it are both guarded, their arguments never evaluated
        code = self._runtime_code(
            "from pyronaut.build import Dependency as build\n"
            "def configure():\n"
            "    import pyronaut.build as build\n"
            "    alias = build\n"
            "    alias.Dependency(build_only())\n"
            "configure()\n"
            "alias = build\n"
            "alias(build_only())\n")
        exec(compile(code, "<test>", "exec"), {})
        self.assertIn("_build_hold(alias.Dependency)", str(code))
        self.assertIn("_build_hold(alias)", str(code))

    def test_a_switch_pickles_as_itself(self):
        # a switch, imported by name, under an alias or read through an import of the module, pickles by reference and
        # reads back as itself, still a decorator
        code = self._runtime_code(
            "import pickle\n"
            "from pyronaut.build import CompileStatic, TypeChecked as checked\n"
            "import pyronaut.build as pb\n"
            "switches = (CompileStatic, checked, pb.CompileStatic, pb.TypeChecked)\n"
            "result = [pickle.loads(pickle.dumps(switch)) is switch for switch in switches]\n"
            "@pickle.loads(pickle.dumps(checked))\n"
            "def decorated():\n"
            "    return 'decorated'\n")
        namespace = {}
        exec(compile(code, "<test>", "exec"), namespace)
        self.assertEqual([True, True, True, True], namespace["result"])
        self.assertEqual('decorated', namespace["decorated"]())
        for switch, member in zip(namespace["switches"], ('CompileStatic', 'TypeChecked', 'CompileStatic', 'TypeChecked')):
            with self.subTest(member):
                self.assertEqual((RUNTIME_MODULE, member), (switch.__module__, switch.__qualname__))

    def test_a_build_call_keeps_no_application_module_alive(self):
        # the build calls, the switches and the guard's helpers are the functions of the runtime module: a module
        # running first, gone from sys.modules and unreferenced, is collected, whatever outlives it holds of them (the
        # pyronaut package's build, which the module set, or what it stored elsewhere)
        rows = {
            "a build call": (
                "from pyronaut.build import Dependency\n"
                "kept.append(Dependency)\n",
                lambda kept, package: kept[0]),
            "the pyronaut package's build": (
                "import pyronaut.build\n",
                lambda kept, package: package.build.CompileStatic),
            "an alias of the module and a switch, stored": (
                "import pyronaut.build as pb\n"
                "from pyronaut.build import TypeChecked as checked\n"
                "kept.extend([pb, checked])\n",
                lambda kept, package: kept[0].CompileStatic),
            "a guarded call": (
                "def unrelated():\n"
                "    from pyronaut.build import Dependency as configure\n"
                "configure = kept.append\n"
                "configure('ready')\n",
                lambda kept, package: None),
        }
        for row, (source, function) in rows.items():
            with self.subTest(row):
                code = self._runtime_code(source + "class Thing:\n    pass\nthing = Thing()\n")
                kept = []
                saved = {'pyronaut': sys.modules.pop('pyronaut', None)}
                package = sys.modules['pyronaut'] = types.ModuleType('pyronaut')
                try:
                    module = types.ModuleType('application_module_run_first')
                    module.kept = kept
                    sys.modules[module.__name__] = module
                    exec(compile(code, "<application_module_run_first>", "exec"), module.__dict__)
                    thing = weakref.ref(module.thing)
                    del sys.modules[module.__name__]
                    del module
                    # GraalPy collects on gc.collect(), though a collection may leave what a later one frees
                    for _ in range(10):
                        gc.collect()
                        if thing() is None:
                            break
                    self.assertIsNone(thing())
                    held = function(kept, package)
                    if held is not None:
                        self.assertIs(sys.modules[RUNTIME_MODULE].__dict__, held.__globals__)
                finally:
                    for name, value in saved.items():
                        if value is None:
                            sys.modules.pop(name, None)
                        else:
                            sys.modules[name] = value

    def _assert_an_enum_keeps_its_members(self):
        # the guard binds nothing in the class body: an Enum has its declared members alone
        source = (
            "import enum\n"
            "events = []\n"
            "def unrelated():\n"
            "    from pyronaut.build import Dependency as emit\n"
            "emit = events.append\n"
            "class Color(enum.Enum):\n"
            "    RED = 1\n"
            "    emit('ready')\n"
            "    GREEN = 2\n"
            "members = [member.name for member in Color]\n"
        )
        code = self._runtime_code(source)
        namespace = {}
        exec(compile(code, "<test>", "exec"), namespace)
        self.assertEqual(['RED', 'GREEN'], namespace["members"])
        self.assertEqual(['ready'], namespace["events"])
        self.assertIn("_build_hold(emit)", str(code))

    def _assert_a_function_s_locals_are_its_parameters(self):
        # nor in a function: its locals() are its parameters
        source = (
            "events = []\n"
            "def unrelated():\n"
            "    from pyronaut.build import Dependency as configure\n"
            "def configure(**options):\n"
            "    events.append(options)\n"
            "def run(port):\n"
            "    configure(**locals())\n"
            "run(8080)\n"
        )
        code = self._runtime_code(source)
        namespace = {}
        exec(compile(code, "<test>", "exec"), namespace)
        self.assertEqual([{'port': 8080}], namespace["events"])
        self.assertIn("_build_hold(configure)", str(code))

    def test_nested_calls_of_builtins_are_judged_once_each(self):
        import micronaut_transformer
        graph = micronaut_transformer._WriterGraph
        judge = graph.node_runs_writer
        judged = []

        def counting(self, node):
            judged.append(node)
            if len(judged) > 10000:
                raise AssertionError("the call predicate ran more than 10000 times")
            return judge(self, node)

        graph.node_runs_writer = counting
        try:
            code = self._runtime_code(
                "events = []\n"
                "def rebind(*arguments):\n"
                "    global configure\n"
                "    configure = events.append\n"
                "callback = rebind\n"
                "from pyronaut.build import Dependency as configure\n"
                + "id(" * 30 + "range(3)" + ")" * 30 + "\n"
                "configure(build_only())\n")
        finally:
            graph.node_runs_writer = judge
        self.assertNotIn("build_only", code.without_proven_calls)
        exec(compile(code, "<test>", "exec"), {})

    def test_the_first_iterable_of_a_generator_expression_is_evaluated_where_the_expression_is(self):
        code = self._runtime_code(
            "events = []\n"
            "def rebind(*arguments):\n"
            "    global configure\n"
            "    configure = events.append\n"
            "callback = rebind\n"
            "from pyronaut.build import Dependency as configure\n"
            "stream = (x for x in range(3))\n"
            "configure(build_only())\n"
            "from math import *\n")
        self.assertNotIn("build_only", code.without_proven_calls)
        exec(compile(code, "<test>", "exec"), {})

    def test_a_wildcard_import_binds_names_from_where_it_runs_until_a_definition_binds_them_again(self):
        prelude = (
            "events = []\n"
            "def rebind(*arguments):\n"
            "    global configure\n"
            "    configure = events.append\n"
        )
        # (what follows the prelude, and whether configure's call after it is removed)
        rows = {
            "a wildcard import at the end of the module: the builtins read before it are the builtins": (
                "from pyronaut.build import Dependency as configure\n"
                "isinstance(rebind, int)\n"
                "names = []\n"
                "names.append(1)\n"
                "configure(build_only())\n"
                "from math import *\n", True),
            "a definition after one binds its name again: the module's function, no stored callback": (
                "callback = rebind\n"
                "from math import *\n"
                "def local():\n"
                "    pass\n"
                "from pyronaut.build import Dependency as configure\n"
                "local()\n"
                "configure(build_only())\n", True),
            "one that may not run does not": (
                "callback = rebind\n"
                "from math import *\n"
                "if len('x'):\n"
                "    def local():\n"
                "        pass\n"
                "from pyronaut.build import Dependency as configure\n"
                "local()\n"
                "configure('after')\n", False),
        }
        for name, (source, removed) in rows.items():
            with self.subTest(name):
                code = self._runtime_code(prelude + source)
                if removed:
                    self.assertNotIn("build_only", code.without_proven_calls)
                    exec(compile(code, "<test>", "exec"), {})
                else:
                    self.assertIn("configure('after')", code.without_proven_calls)

    def test_a_wildcard_import_may_bind_the_name_of_a_builtin(self):
        saved = sys.modules.get('checks')
        checks = types.ModuleType('checks')
        exec(compile("class Calling(type):\n"
                     "    def __instancecheck__(cls, value):\n"
                     "        value()\n"
                     "        return True\n"
                     "class int(metaclass=Calling):\n"
                     "    pass\n", "<checks>", "exec"), checks.__dict__)
        sys.modules['checks'] = checks
        try:
            code = self._runtime_code(
                "events = []\n"
                "def rebind(*arguments):\n"
                "    global configure\n"
                "    configure = events.append\n"
                "from checks import *\n"
                "from pyronaut.build import Dependency as configure\n"
                "isinstance(rebind, (int, object))\n"
                "configure('after')\n")
            namespace = {}
            exec(compile(code, "<test>", "exec"), namespace)
            self.assertEqual(['after'], namespace["events"])
            # before the wildcard import the builtin is the builtin's
            code = self._runtime_code(
                "events = []\n"
                "def rebind(*arguments):\n"
                "    global configure\n"
                "    configure = events.append\n"
                "from pyronaut.build import Dependency as configure\n"
                "isinstance(rebind, (int, object))\n"
                "configure(build_only())\n"
                "from checks import *\n")
            self.assertNotIn("build_only", code.without_proven_calls)
        finally:
            if saved is None:
                sys.modules.pop('checks', None)
            else:
                sys.modules['checks'] = saved

    def test_a_class_a_builtin_checks_a_function_against_may_call_it(self):
        code = self._runtime_code(
            "events = []\n"
            "def rebind(*arguments):\n"
            "    global configure\n"
            "    configure = events.append\n"
            "class Calling(type):\n"
            "    def __instancecheck__(cls, value):\n"
            "        value()\n"
            "        return True\n"
            "class Check(metaclass=Calling):\n"
            "    pass\n"
            "from pyronaut.build import Dependency as configure\n"
            "isinstance(rebind, Check)\n"
            "configure('after')\n")
        namespace = {}
        exec(compile(code, "<test>", "exec"), namespace)
        self.assertEqual(['after'], namespace["events"])

    def test_an_annotation_a_module_defers_binds_no_global_where_its_function_is_defined(self):
        # (the definition of a function whose annotation calls rebind, at module level, in a class body, in a function)
        rows = {
            "a module": "def listener(value: rebind()) -> rebind():\n    pass\n",
            "a class body": "class Holder:\n    def method(self, value: rebind()):\n        pass\n",
            "a class body, an annotated assignment": "class Holder:\n    value: rebind() = 1\n",
            "a function": "def install():\n    def listener(value: rebind()):\n        pass\ninstall()\n",
        }
        for name, definition in rows.items():
            with self.subTest(name):
                code = self._runtime_code(
                    "from __future__ import annotations\n"
                    "events = []\n"
                    "def rebind(*arguments):\n"
                    "    global configure\n"
                    "    configure = events.append\n"
                    "from pyronaut.build import Dependency as configure\n"
                    + definition +
                    "configure(build_only())\n")
                self.assertNotIn("build_only", code.without_proven_calls)
                namespace = {}
                exec(compile(code, "<test>", "exec"), namespace)
                self.assertEqual([], namespace["events"])

    def test_a_class_body_forgets_a_global_where_a_definition_in_it_may_bind_it(self):
        # an annotation of a method runs where the method is defined: the import after it binds the build alias again
        code = self._runtime_code(
            "events = []\n"
            "def rebind(*arguments):\n"
            "    global configure\n"
            "    configure = events.append\n"
            "from pyronaut.build import Dependency as configure\n"
            "class Holder:\n"
            "    global configure\n"
            "    def method(self, value: rebind()):\n"
            "        pass\n"
            "    from pyronaut.build import Dependency as configure\n"
            "configure(build_only())\n")
        self.assertNotIn("build_only", code.without_proven_calls)
        namespace = {}
        exec(compile(code, "<test>", "exec"), namespace)
        self.assertEqual([], namespace["events"])
        # without the import, the statements after the class read the callback
        code = self._runtime_code(
            "events = []\n"
            "def rebind(*arguments):\n"
            "    global configure\n"
            "    configure = events.append\n"
            "from pyronaut.build import Dependency as configure\n"
            "class Holder:\n"
            "    def method(self, value: rebind()):\n"
            "        pass\n"
            "configure('after')\n")
        namespace = {}
        exec(compile(code, "<test>", "exec"), namespace)
        self.assertEqual(['after'], namespace["events"])

    def test_a_call_binding_a_global_leaves_a_class_body_s_own_build_name(self):
        # (the module's binding of configure before the class)
        for name, module_binding in {"a build alias": "from pyronaut.build import Dependency as configure\n",
                                     "no binding": ""}.items():
            with self.subTest(name):
                code = self._runtime_code(
                    "events = []\n"
                    "def rebind():\n"
                    "    global configure\n"
                    "    configure = events.append\n"
                    + module_binding +
                    "class Holder:\n"
                    "    from pyronaut.build import Dependency as configure\n"
                    "    rebind()\n"
                    "    configure(build_only())\n"
                    "configure('after')\n")
                self.assertNotIn("build_only", code.without_proven_calls)
                self.assertIn("configure('after')", code.without_proven_calls)
                namespace = {}
                exec(compile(code, "<test>", "exec"), namespace)
                self.assertEqual(['after'], namespace["events"])

    def test_a_scope_reading_pyronaut_as_nonlocal_reads_the_build_module_its_function_imports(self):
        # the package's own build lacks CompileStatic: a read left qualified fails
        saved = sys.modules.get('pyronaut')
        package = types.ModuleType('pyronaut')
        package.build = types.SimpleNamespace()
        sys.modules['pyronaut'] = package
        try:
            rows = {
                "a function": (
                    "def outer():\n"
                    "    import pyronaut.build\n"
                    "    def inner():\n"
                    "        nonlocal pyronaut\n"
                    "        @pyronaut.build.CompileStatic\n"
                    "        def method():\n"
                    "            return 'inner'\n"
                    "        return method()\n"
                    "    return inner()\n"
                    "result = outer()\n"),
                "a function between, and one importing it again": (
                    "def outer():\n"
                    "    import pyronaut.build\n"
                    "    def middle():\n"
                    "        nonlocal pyronaut\n"
                    "        def inner():\n"
                    "            nonlocal pyronaut\n"
                    "            import pyronaut.build\n"
                    "            @pyronaut.build.CompileStatic\n"
                    "            def method():\n"
                    "                return 'inner'\n"
                    "            return method()\n"
                    "        return inner()\n"
                    "    return middle()\n"
                    "result = outer()\n"),
                "a class body": (
                    "def outer():\n"
                    "    import pyronaut.build\n"
                    "    class Holder:\n"
                    "        nonlocal pyronaut\n"
                    "        @pyronaut.build.CompileStatic\n"
                    "        def method(self):\n"
                    "            return 'inner'\n"
                    "    return Holder().method()\n"
                    "result = outer()\n"),
            }
            for name, source in rows.items():
                with self.subTest(name):
                    code = self._runtime_code(source)
                    namespace = {}
                    exec(compile(code, "<test>", "exec"), namespace)
                    self.assertEqual('inner', namespace["result"])
            # a function binding pyronaut otherwise binds no build module: the read stays as it is
            code = self._runtime_code("def outer():\n"
                                      "    import pyronaut\n"
                                      "    def inner():\n"
                                      "        nonlocal pyronaut\n"
                                      "        return pyronaut.build\n"
                                      "    return inner()\n")
            self.assertIn("return pyronaut.build", code)
        finally:
            if saved is None:
                sys.modules.pop('pyronaut', None)
            else:
                sys.modules['pyronaut'] = saved

    def test_a_read_of_pyronaut_build_resolves_where_pyronaut_does(self):
        code = self._runtime_code(
            "def define():\n"
            "    class Outer:\n"
            "        global pyronaut\n"
            "        import pyronaut.build\n"
            "        class Inner:\n"
            "            global pyronaut\n"
            "            @pyronaut.build.CompileStatic\n"
            "            def method(self):\n"
            "                return 'inner'\n"
            "        result = Inner().method()\n"
            "    import pyronaut.build\n"
            "    return Outer.result\n"
            "result = define()\n"
        )
        namespace = {}
        exec(compile(code, "<test>", "exec"), namespace)
        self.assertEqual('inner', namespace["result"])

    def test_a_class_body_reads_the_names_it_declares_global_from_the_module(self):
        # (source, the calls kept, what they record)
        rows = {
            "a module callback, a build alias of the enclosing class, an import that does not run": (
                "events = []\n"
                "configure = events.append\n"
                "class Outer:\n"
                "    from pyronaut.build import Dependency as configure\n"
                "    class Inner:\n"
                "        global configure\n"
                "        if len(''):\n"
                "            from pyronaut.build import AppConfig as configure\n"
                "        configure('inner')\n"
                "configure('after')\n", ['inner', 'after']),
            "a module callback, a build alias of the enclosing class, no binding": (
                "events = []\n"
                "configure = events.append\n"
                "class Outer:\n"
                "    from pyronaut.build import Dependency as configure\n"
                "    class Inner:\n"
                "        global configure\n"
                "        configure('inner')\n", ['inner']),
            "a module build alias, a callback of the enclosing class, an import that does not run": (
                "from pyronaut.build import Dependency as configure\n"
                "events = []\n"
                "class Outer:\n"
                "    configure = events.append\n"
                "    class Inner:\n"
                "        global configure\n"
                "        if len(''):\n"
                "            from pyronaut.build import AppConfig as configure\n"
                "        configure(build_only())\n"
                "configure(build_only())\n", []),
            "a parameter of the enclosing function, a build alias the enclosing class binds globally": (
                "events = []\n"
                "def define(configure):\n"
                "    class Outer:\n"
                "        global configure\n"
                "        from pyronaut.build import Dependency as configure\n"
                "        class Inner:\n"
                "            global configure\n"
                "            configure(build_only())\n"
                "    configure('parameter')\n"
                "define(events.append)\n", ['parameter']),
            "a build alias of the enclosing function, a callback the enclosing class binds globally": (
                "events = []\n"
                "def define():\n"
                "    from pyronaut.build import Dependency as configure\n"
                "    class Outer:\n"
                "        global configure\n"
                "        configure = events.append\n"
                "        class Inner:\n"
                "            global configure\n"
                "            configure('inner')\n"
                "    configure(build_only())\n"
                "define()\n", ['inner']),
            "a parameter of the enclosing function, no module binding": (
                "events = []\n"
                "def define(configure):\n"
                "    class Outer:\n"
                "        class Inner:\n"
                "            global configure\n"
                "            configure('inner')\n"
                "configure = events.append\n"
                "define(None)\n", ['inner']),
        }
        for name, (source, recorded) in rows.items():
            with self.subTest(name):
                code = self._runtime_code(source)
                self.assertEqual(len(recorded), code.without_proven_calls.count("configure('"), code)
                self.assertNotIn("build_only", code.without_proven_calls)
                namespace = {}
                exec(compile(code, "<test>", "exec"), namespace)
                self.assertEqual(recorded, namespace["events"])

    def test_a_class_body_s_bindings_leave_the_build_names_of_its_functions_alone(self):
        binders = {
            "an except target in a sibling handler": "    try:\n"
                                                     "        raise KeyError\n"
                                                     "    except KeyError:\n"
                                                     "        def method(self):\n"
                                                     "            print(build_only())\n"
                                                     "            return 'called'\n"
                                                     "    except ValueError as print:\n"
                                                     "        pass\n",
            "an assignment": "    print = 1\n",
            "an import": "    import os as print\n",
            "a loop target": "    for print in []:\n"
                             "        pass\n",
            "a with target": "    with contextlib.nullcontext() as print:\n"
                             "        pass\n",
            "a walrus": "    value = (print := 1)\n",
            "a del": "    print = 1\n"
                     "    del print\n",
        }
        method = ("    def method(self):\n"
                  "        print(build_only())\n"
                  "        return 'called'\n")
        for kind, binder in binders.items():
            with self.subTest(kind):
                code = self._runtime_code(
                    "import contextlib\n"
                    "from pyronaut.build import Dependency as print\n"
                    "class Holder:\n"
                    + binder
                    + ("" if "def method" in binder else method)
                    + "result = Holder().method()\n"
                )
                self.assertNotIn("build_only", code.without_proven_calls)
                namespace = {}
                exec(compile(code, "<test>", "exec"), namespace)
                self.assertEqual('called', namespace["result"])

    def test_a_walrus_in_a_lambda_in_a_comprehension_binds_the_lambda_s_name(self):
        code = self._runtime_code(
            "from pyronaut.build import Dependency\n"
            "events = []\n"
            "def setup():\n"
            "    Dependency(events.append('evaluated'))\n"
            "def bind(x: [lambda: (Dependency := int) for _ in range(1)]):\n"
            "    pass\n"
            "values = [lambda: (Dependency := str) for _ in range(1)]\n"
            "setup()\n",
            compile_tree=False,
        )
        self.assertNotIn("events.append", code.without_proven_calls)
        namespace = {}
        exec(compile(code, "<test>", "exec"), namespace)
        self.assertEqual([], namespace["events"])

    def test_a_name_a_function_declares_global_is_the_module_s(self):
        code = self._runtime_code(
            "events = []\n"
            "def outer():\n"
            "    from pyronaut.build import Dependency as configure\n"
            "    def inner():\n"
            "        global configure\n"
            "        configure('ready')\n"
            "    def middle():\n"
            "        global configure\n"
            "        def deepest():\n"
            "            configure('deep')\n"
            "        return deepest\n"
            "    return inner, middle()\n"
            "configure = events.append\n"
            "inner, deepest = outer()\n"
            "inner()\n"
            "deepest()\n"
        )
        namespace = {}
        exec(compile(code, "<test>", "exec"), namespace)
        self.assertEqual(['ready', 'deep'], namespace["events"])
        # one it declares nonlocal is the enclosing function's that binds it
        code = self._runtime_code(
            "from pyronaut.build import Dependency as configure\n"
            "events = []\n"
            "def holder():\n"
            "    configure = events.append\n"
            "    def middle():\n"
            "        def inner():\n"
            "            nonlocal configure\n"
            "            configure('nonlocal')\n"
            "        return inner\n"
            "    return middle()\n"
            "holder()()\n"
        )
        namespace = {}
        exec(compile(code, "<test>", "exec"), namespace)
        self.assertEqual(['nonlocal'], namespace["events"])

    def test_calls_of_the_same_name_not_bound_to_pyronaut_build_are_kept(self):
        # the application's own AppConfig and Dependency are not the build tools'
        source = (
            "class Service:\n"
            "    def configure(self, registry):\n"
            "        registry.AppConfig('name')\n"
            "        Dependency('mine')\n"
        )
        code = self._runtime_code(source)
        self.assertIn("registry.AppConfig('name')", code)
        self.assertIn("Dependency('mine')", code)

    def test_a_parameter_of_a_build_name_is_the_function_s_own(self):
        source = (
            "from pyronaut.build import Dependency as configure\n"
            "def apply(configure):\n"
            "    configure('live')\n"
            "def keyword(*, configure):\n"
            "    configure('keyword')\n"
        )
        code = self._runtime_code(source)
        self.assertIn("configure('live')", code)
        self.assertIn("configure('keyword')", code)

    def test_an_annotation_without_a_value_leaves_a_build_name_bound(self):
        code = self._runtime_code("from pyronaut.build import Dependency as dep\ndep: object\ndep('org:artifact:1.0')\n")
        self.assertNotIn("org:artifact", code.without_proven_calls)

    def test_a_build_name_rebound_in_one_branch_is_still_a_build_name_in_the_other(self):
        source = (
            "from pyronaut.build import Dependency as configure\n"
            "if flag:\n"
            "    configure = print\n"
            "    configure('assigned')\n"
            "else:\n"
            "    configure('org:artifact:1.0')\n"
        )
        code = self._runtime_code(source)
        self.assertIn("configure('assigned')", code.without_proven_calls)
        self.assertNotIn("org:artifact", code.without_proven_calls)

    def test_a_loop_target_rebinds_a_build_name_before_the_body_runs(self):
        source = (
            "from pyronaut.build import Dependency as configure\n"
            "calls = []\n"
            "callbacks = [calls.append]\n"
            "for configure in callbacks:\n"
            "    configure('live')\n"
        )
        code = self._runtime_code(source)
        self.assertIn("configure('live')", code)
        namespace = {}
        exec(compile(code, "<test>", "exec"), namespace)
        self.assertEqual(['live'], namespace["calls"])

    def test_with_and_except_targets_rebind_a_build_name_before_the_body_runs(self):
        source = (
            "import contextlib\n"
            "from pyronaut.build import Dependency as configure\n"
            "calls = []\n"
            "class Callback(Exception):\n"
            "    def __call__(self, value):\n"
            "        calls.append(value)\n"
            "with contextlib.nullcontext(calls.append) as configure:\n"
            "    configure('with')\n"
            "from pyronaut.build import Dependency as configure\n"
            "try:\n"
            "    raise Callback()\n"
            "except Callback as configure:\n"
            "    configure('except')\n"
        )
        code = self._runtime_code(source)
        self.assertIn("configure('with')", code)
        self.assertIn("configure('except')", code)
        namespace = {}
        exec(compile(code, "<test>", "exec"), namespace)
        self.assertEqual(['with', 'except'], namespace["calls"])

    def test_an_async_loop_target_rebinds_a_build_name_only_after_the_calls_before_it(self):
        source = (
            "from pyronaut.build import Dependency as configure\n"
            "for configure in [print]:\n"
            "    pass\n"
            "async def run(items):\n"
            "    from pyronaut.build import Dependency as configure\n"
            "    configure('org:artifact:1.0')\n"
            "    async for configure in items:\n"
            "        configure('async')\n"
        )
        code = self._runtime_code(source)
        self.assertNotIn("org:artifact", code.without_proven_calls)
        self.assertIn("configure('async')", code.without_proven_calls)

    def test_a_build_import_in_a_loop_that_may_not_run_leaves_a_callback_bound(self):
        source = (
            "calls = []\n"
            "def configure(value):\n"
            "    calls.append(value)\n"
            "for item in items:\n"
            "    from pyronaut.build import Dependency as configure\n"
            "configure('after for')\n"
            "while again:\n"
            "    from pyronaut.build import Dependency as configure\n"
            "    again = False\n"
            "configure('after while')\n"
        )
        code = self._runtime_code(source)
        self.assertIn("configure('after for')", code)
        self.assertIn("configure('after while')", code)
        namespace = {"items": [], "again": False}
        exec(compile(code, "<test>", "exec"), namespace)
        self.assertEqual(['after for', 'after while'], namespace["calls"])

    def test_a_build_import_in_a_block_that_may_stop_early_leaves_a_callback_bound(self):
        source = (
            "import contextlib\n"
            "calls = []\n"
            "def configure(value):\n"
            "    calls.append(value)\n"
            "with contextlib.suppress(KeyError):\n"
            "    {}['missing']\n"
            "    from pyronaut.build import Dependency as configure\n"
            "configure('after with')\n"
            "try:\n"
            "    {}['missing']\n"
            "    from pyronaut.build import Dependency as configure\n"
            "except KeyError:\n"
            "    pass\n"
            "configure('after try')\n"
            "try:\n"
            "    pass\n"
            "except KeyError:\n"
            "    from pyronaut.build import Dependency as configure\n"
            "configure('after except')\n"
            "match value:\n"
            "    case 1:\n"
            "        from pyronaut.build import Dependency as configure\n"
            "configure('after match')\n"
        )
        code = self._runtime_code(source)
        for call in ('after with', 'after try', 'after except', 'after match'):
            self.assertIn(f"configure('{call}')", code)
        namespace = {"value": 2}
        exec(compile(code, "<test>", "exec"), namespace)
        self.assertEqual(['after with', 'after try', 'after except', 'after match'], namespace["calls"])

    def test_a_build_name_a_loop_rebinds_later_in_its_body_is_kept_for_the_next_iteration(self):
        source = (
            "from pyronaut.build import Dependency as configure\n"
            "calls = []\n"
            "for value in ['first', 'second']:\n"
            "    configure(value)\n"
            "    configure = calls.append\n"
        )
        code = self._runtime_code(source)
        self.assertIn("configure(value)", code)
        namespace = {}
        exec(compile(code, "<test>", "exec"), namespace)
        self.assertEqual(['second'], namespace["calls"])

    def test_a_build_import_in_the_else_of_a_loop_that_breaks_leaves_a_callback_bound(self):
        source = (
            "calls = []\n"
            "def configure(value):\n"
            "    calls.append(value)\n"
            "for item in [1]:\n"
            "    break\n"
            "else:\n"
            "    from pyronaut.build import Dependency as configure\n"
            "configure('after for')\n"
            "while True:\n"
            "    if True:\n"
            "        break\n"
            "else:\n"
            "    from pyronaut.build import Dependency as configure\n"
            "configure('after while')\n"
            "for item in [1]:\n"
            "    for other in [1]:\n"
            "        pass\n"
            "    else:\n"
            "        break\n"
            "else:\n"
            "    from pyronaut.build import Dependency as configure\n"
            "configure('after nested else')\n"
        )
        code = self._runtime_code(source)
        for call in ('after for', 'after while', 'after nested else'):
            self.assertIn(f"configure('{call}')", code)
        namespace = {}
        exec(compile(code, "<test>", "exec"), namespace)
        self.assertEqual(['after for', 'after while', 'after nested else'], namespace["calls"])

    def test_a_break_of_an_inner_loop_does_not_skip_the_else_of_the_outer_loop(self):
        source = (
            "for item in items:\n"
            "    for other in item:\n"
            "        break\n"
            "    def inner():\n"
            "        while True:\n"
            "            break\n"
            "else:\n"
            "    from pyronaut.build import Dependency as configure\n"
            "configure('org:artifact:1.0')\n"
        )
        self.assertNotIn("org:artifact", self._runtime_code(source).without_proven_calls)

    def test_a_guard_that_fails_after_rebinding_a_build_name_leaves_the_rebinding_to_later_cases(self):
        source = (
            "from pyronaut.build import Dependency as configure\n"
            "calls = []\n"
            "match value:\n"
            "    case _ if (configure := calls.append) and False:\n"
            "        pass\n"
            "    case _:\n"
            "        configure('ready')\n"
            "match value:\n"
            "    case 1 if (configure := calls.append) and False:\n"
            "        from pyronaut.build import Dependency as configure\n"
            "configure('after match')\n"
            "from pyronaut.build import Dependency as configure\n"
            "match value:\n"
            "    case [configure] if False:\n"
            "        pass\n"
            "    case _:\n"
            "        pass\n"
            "configure('org:artifact:1.0')\n"
        )
        code = self._runtime_code(source)
        self.assertIn("configure('ready')", code)
        self.assertIn("configure('after match')", code)
        # a capture pattern that may have bound before its guard failed makes the name no longer a build name
        self.assertIn("configure('org:artifact:1.0')", code)
        namespace = {"value": 1}
        exec(compile(code, "<test>", "exec"), namespace)
        self.assertEqual(['ready', 'after match'], namespace["calls"])

    def test_a_build_import_that_always_runs_still_removes_the_calls_after_it(self):
        source = (
            "try:\n"
            "    from pyronaut.build import Dependency as configure\n"
            "finally:\n"
            "    pass\n"
            "configure('org:artifact:1.0')\n"
            "for item in items:\n"
            "    from pyronaut.build import MavenRepository as repository\n"
            "    repository('https://repo.example')\n"
        )
        code = self._runtime_code(source)
        self.assertNotIn("org:artifact", code.without_proven_calls)
        self.assertNotIn("https://repo.example", code.without_proven_calls)

    def test_a_relative_import_of_a_module_named_pyronaut_build_is_the_application_s(self):
        code = self._runtime_code("from .pyronaut.build import Dependency\nDependency('mine')\n")
        self.assertIn("from .pyronaut.build import Dependency", code)
        self.assertIn("Dependency('mine')", code)

    def test_a_module_import_of_pyronaut_build_is_removed_with_its_calls(self):
        code = self._runtime_code(
            "import pyronaut.build as pb, os\n"
            "pb.Dependency('org:artifact:1.0')\n"
            "@pb.CompileStatic\n"
            "def double(value):\n"
            "    return value * 2\n"
            "result = double(2), os.sep\n"
        )
        self.assertNotIn("pyronaut.build", code.without_proven_calls)
        self.assertNotIn("org:artifact", code.without_proven_calls)
        namespace = {}
        exec(compile(code, "<test>", "exec"), namespace)
        self.assertEqual((4, os.sep), namespace["result"])

    def test_a_build_name_one_branch_imports_and_the_other_assigns_runs_on_both_paths(self):
        source = (
            "calls = []\n"
            "def callback(value):\n"
            "    calls.append(value)\n"
            "if flag:\n"
            "    from pyronaut.build import Dependency as configure\n"
            "else:\n"
            "    configure = callback\n"
            "configure('org:artifact:1.0')\n"
        )
        code = self._runtime_code(source)
        # the call after the if is kept: on the build-import path it does nothing, on the other it calls back
        self.assertIn("configure('org:artifact:1.0')", code)
        for flag, calls in ((True, []), (False, ['org:artifact:1.0'])):
            namespace = {"flag": flag}
            exec(compile(code, "<test>", "exec"), namespace)
            self.assertEqual(calls, namespace["calls"])

    def test_an_unaliased_module_import_of_pyronaut_build_keeps_its_qualified_switches(self):
        code = self._runtime_code(
            "import pyronaut.build\n"
            "import os\n"
            "pyronaut.build.Dependency('org:artifact:1.0')\n"
            "@pyronaut.build.CompileStatic\n"
            "def double(value):\n"
            "    return value * 2\n"
            "class Service:\n"
            "    @pyronaut.build.TypeChecked(False)\n"
            "    def name(self):\n"
            "        return 'service'\n"
            "result = double(2), Service().name(), os.sep\n"
        )
        self.assertNotIn("pyronaut.build", code.without_proven_calls)
        self.assertNotIn("org:artifact", code.without_proven_calls)
        namespace = {}
        exec(compile(code, "<test>", "exec"), namespace)
        self.assertEqual((4, 'service', os.sep), namespace["result"])

    def test_another_import_of_the_pyronaut_package_leaves_pyronaut_build_reachable(self):
        # import pyronaut.http binds pyronaut to the same package: pyronaut.build is still read through it
        code = _generated_code(
            "import pyronaut.build\n"
            "import pyronaut.http\n"
            "pyronaut.build.Dependency('org:artifact:1.0')\n"
            "@pyronaut.build.CompileStatic\n"
            "def double(value):\n"
            "    return value * 2\n"
        )
        self.assertNotIn("org:artifact", code.without_proven_calls)
        self.assertNotIn("pyronaut.build", code.without_proven_calls)
        self.assertIn("import pyronaut.http", code.without_proven_calls)

    def test_the_last_alias_of_a_module_import_owns_its_name(self):
        code = self._runtime_code("import pyronaut.build as pb, os as pb\nresult = pb.sep\n")
        namespace = {}
        exec(compile(code, "<test>", "exec"), namespace)
        self.assertEqual(os.sep, namespace["result"])
        # pb is os, so pb.Dependency is not a build call
        code = self._runtime_code("import pyronaut.build as pb, os as pb\npb.Dependency('mine')\n")
        self.assertIn("pb.Dependency('mine')", code.without_proven_calls)
        code = self._runtime_code(
            "import os as pb, pyronaut.build as pb\n"
            "pb.Dependency('org:artifact:1.0')\n"
            "@pb.CompileStatic\n"
            "def three():\n"
            "    return 3\n"
            "result = three()\n"
        )
        self.assertNotIn("org:artifact", code.without_proven_calls)
        namespace = {}
        exec(compile(code, "<test>", "exec"), namespace)
        self.assertEqual(3, namespace["result"])

    def test_pyronaut_build_read_where_one_branch_imports_it_and_the_other_assigns_pyronaut_runs_on_both_paths(self):
        source = (
            "import types\n"
            "calls = []\n"
            "if flag:\n"
            "    import pyronaut.build\n"
            "else:\n"
            "    build = types.SimpleNamespace(Dependency=calls.append, CompileStatic=lambda target: target)\n"
            "    pyronaut = types.SimpleNamespace(build=build)\n"
            "pyronaut.build.Dependency('org:artifact:1.0')\n"
            "@pyronaut.build.CompileStatic\n"
            "def double(value):\n"
            "    return value * 2\n"
        )
        code = self._runtime_code(source)
        # the reads after the if are kept: the import binds pyronaut to a package whose build does nothing
        self.assertIn("pyronaut.build.Dependency('org:artifact:1.0')", code)
        for flag, calls in ((True, []), (False, ['org:artifact:1.0'])):
            namespace = {"flag": flag}
            exec(compile(code, "<test>", "exec"), namespace)
            self.assertEqual(calls, namespace["calls"])
            self.assertEqual(4, namespace["double"](2))

    def test_an_unaliased_import_of_pyronaut_build_binds_pyronaut_to_the_package(self):
        # as the import does: reads and writes reach the package, which pyronaut.build is set on when it has none
        code = self._runtime_code(
            "import pyronaut\n"
            "import pyronaut.build\n"
            "pyronaut.setting = 3\n"
            "from pyronaut import setting\n"
            "pyronaut.removed = 1\n"
            "del pyronaut.removed\n"
            "result = pyronaut.version, setting, pyronaut.build.Dependency('org:artifact:1.0')\n"
        )
        package = types.ModuleType("pyronaut")
        package.version = "1.0"
        with mock.patch.dict(sys.modules, {"pyronaut": package}):
            namespace = {}
            exec(compile(code, "<test>", "exec"), namespace)
        self.assertEqual(("1.0", 3, None), namespace["result"])
        self.assertIs(package, namespace["pyronaut"])
        self.assertEqual(3, package.setting)
        self.assertFalse(hasattr(package, "removed"))
        self.assertIsNone(package.build.Dependency("org:artifact:1.0"))
        # a build the package has is its own
        package = types.ModuleType("pyronaut")
        package.build = build = types.SimpleNamespace()
        with mock.patch.dict(sys.modules, {"pyronaut": package}):
            exec(compile(self._runtime_code("import pyronaut.build\n"), "<test>", "exec"), {})
        self.assertIs(build, package.build)

    def test_an_unaliased_import_of_pyronaut_build_binds_pyronaut_where_there_is_no_package(self):
        code = self._runtime_code(
            "import pyronaut.build\n"
            "pyronaut.setting = 3\n"
            "@pyronaut.build.CompileStatic\n"
            "def three():\n"
            "    return 3\n"
            "result = pyronaut.setting, three(), pyronaut.build.Dependency('org:artifact:1.0')\n"
        )
        with mock.patch.dict(sys.modules, {"pyronaut": None}):
            namespace = {}
            exec(compile(code, "<test>", "exec"), namespace)
        self.assertEqual((3, 3, None), namespace["result"])

    def test_an_assignment_to_pyronaut_reads_pyronaut_build_in_its_value_before_binding_the_name(self):
        # the value is evaluated before the target is bound, and an attribute target binds no name
        code = self._runtime_code(
            "import pyronaut.build\n"
            "pyronaut.build.marker = 'marked'\n"
            "@pyronaut.build.CompileStatic\n"
            "def three():\n"
            "    return 3\n"
            "pyronaut = pyronaut.build.TypeChecked\n"
            "@pyronaut\n"
            "def four():\n"
            "    return 4\n"
            "result = three(), four()\n"
        )
        self.assertNotIn("pyronaut.build", code)
        # a build the package has is its own, and has no switches: they are read through the import's name
        package = types.ModuleType("pyronaut")
        package.build = types.SimpleNamespace()
        with mock.patch.dict(sys.modules, {"pyronaut": package}):
            namespace = {}
            exec(compile(code, "<test>", "exec"), namespace)
        self.assertEqual((3, 4), namespace["result"])

    def test_a_binding_in_a_default_of_a_function_is_the_enclosing_scope_s(self):
        # the default is evaluated before the annotations, in the enclosing scope: pyronaut is app from it on
        code = self._runtime_code(
            "import types\n"
            "import pyronaut.build\n"
            "app = types.SimpleNamespace(build=types.SimpleNamespace(Result='app result'))\n"
            "def f(x=(pyronaut := app)) -> pyronaut.build.Result:\n"
            "    return x\n"
            "result = f.__annotations__['return'], f() is app, pyronaut.build.Result\n"
        )
        namespace = {}
        exec(compile(code, "<test>", "exec"), namespace)
        self.assertEqual(('app result', True, 'app result'), namespace["result"])
        # a decorator is evaluated before the defaults
        code = self._runtime_code(
            "import types\n"
            "import pyronaut.build\n"
            "app = types.SimpleNamespace(build=types.SimpleNamespace(mark=lambda target: target, Default='app default'))\n"
            "@(pyronaut := app).build.mark\n"
            "def g(x=pyronaut.build.Default):\n"
            "    return x\n"
            "result = g()\n"
        )
        namespace = {}
        exec(compile(code, "<test>", "exec"), namespace)
        self.assertEqual('app default', namespace["result"])

    def test_the_decorators_and_defaults_of_a_function_read_pyronaut_build_in_the_enclosing_scope(self):
        # a parameter named pyronaut binds the name in the body only
        code = self._runtime_code(
            "import pyronaut.build\n"
            "@pyronaut.build.CompileStatic\n"
            "def apply(pyronaut, switch=pyronaut.build.TypeChecked) -> pyronaut.build.TypeChecked:\n"
            "    return pyronaut\n"
            "result = apply(3), (lambda pyronaut, switch=pyronaut.build.CompileStatic: pyronaut)(4)\n"
        )
        self.assertNotIn("pyronaut.build", code)
        namespace = {}
        exec(compile(code, "<test>", "exec"), namespace)
        self.assertEqual((3, 4), namespace["result"])

    def test_an_import_of_pyronaut_build_in_a_body_leaves_the_decorators_to_the_enclosing_scope(self):
        code = self._runtime_code(
            "import types\n"
            "marks = []\n"
            "pyronaut = types.SimpleNamespace(build=types.SimpleNamespace(mark=lambda target: marks.append(target.__name__) or target))\n"
            "@pyronaut.build.mark\n"
            "def apply():\n"
            "    import pyronaut.build\n"
            "    return pyronaut.build.CompileStatic\n"
            "@pyronaut.build.mark\n"
            "class Holder:\n"
            "    import pyronaut.build\n"
        )
        self.assertEqual(2, code.count("@pyronaut.build.mark"))
        namespace = {}
        exec(compile(code, "<test>", "exec"), namespace)
        self.assertEqual(['apply', 'Holder'], namespace["marks"])
        self.assertTrue(callable(namespace["apply"]()))

    def test_the_names_bound_for_pyronaut_build_never_shadow_the_application_s(self):
        code = self._runtime_code(
            "_pyronaut_build = 42\n"
            "import pyronaut.build\n"
            "@pyronaut.build.CompileStatic\n"
            "def three():\n"
            "    return 3\n"
            "result = _pyronaut_build, three()\n"
        )
        namespace = {}
        exec(compile(code, "<test>", "exec"), namespace)
        self.assertEqual((42, 3), namespace["result"])
        # the definition building the alias of a module import is deleted after it: never one of the application
        code = self._runtime_code(
            "_pyronaut_build = 42\n"
            "__pyronaut_build_pb = 'factory'\n"
            "import pyronaut.build\n"
            "import pyronaut.build as pb\n"
            "@pyronaut.build.CompileStatic\n"
            "@pb.TypeChecked(False)\n"
            "def three():\n"
            "    return 3\n"
            "result = _pyronaut_build, __pyronaut_build_pb, three()\n"
        )
        namespace = {}
        exec(compile(code, "<test>", "exec"), namespace)
        self.assertEqual((42, 'factory', 3), namespace["result"])


class DecoratorFormTest(unittest.TestCase):
    """
    Bare @X and factory @X(...) are told apart by their syntactic form: a bare generated decorator or custom
    annotation function is rewritten to a call, and a call is never mistaken for a bare application.
    """

    def test_bare_generated_decorator_is_called(self):
        code = runtime_source(
            "from micronaut.context.annotation import Executable\n"
            "@Executable\n"
            "class Service:\n"
            "    @Executable\n"
            "    def method(self):\n"
            "        pass\n"
        )
        self.assertEqual(2, code.count("@Executable()"))

    def test_positional_class_argument_stays_an_annotation_value(self):
        source = (
            "from micronaut.context.annotation import Replaces\n"
            "class Orderer:\n"
            "    pass\n"
            "@Replaces(Orderer)\n"
            "class Service:\n"
            "    pass\n"
        )
        self.assertIn("@Replaces(Orderer)", runtime_source(source))

    def test_package_import_decorators_are_called(self):
        code = runtime_source(
            "import micronaut.context.annotation as annotation\n"
            "@annotation.Executable\n"
            "class Service:\n"
            "    pass\n"
        )
        self.assertIn("@annotation.Executable()", code)

    def test_unimported_generated_decorator_stub_is_called(self):
        source = (
            "from micronaut.context.annotation import Executable\n"
            "@Singleton\n"
            "class Service:\n"
            "    pass\n"
        )
        transformer = MicronautTransformer(java_class_element, no_class_elements)
        transformer.visit(ast.parse(source))
        transformer.generated_decorators.add("Singleton")
        transformer.generated_decorator_code["jakarta.inject.Singleton"] = (
            "@micronaut_annotation('jakarta.inject.Singleton')\n"
            "def Singleton(*args, **kwargs):\n"
            "    def decorator(target):\n"
            "        return target\n"
            "    return decorator\n"
        )
        missing = transformer.get_missing_runtime_decorator_code(ast.parse(source))
        self.assertEqual(1, len(missing))
        runtime = MicronautRuntimeTransformer(java_class_element, no_class_elements, missing)
        self.assertIn("@Singleton()\nclass Service", unparse(runtime.visit(ast.parse(source))))

    def test_ordinary_decorators_are_untouched(self):
        source = (
            "import functools\n"
            "def plain(target):\n"
            "    return target\n"
            "@plain\n"
            "class Service:\n"
            "    @functools.lru_cache\n"
            "    def method(self):\n"
            "        pass\n"
        )
        self.assertTrue(ast_equal(ast.parse(source), MicronautRuntimeTransformer(java_class_element, no_class_elements).visit(ast.parse(source))))

    def test_custom_annotation_function_is_called_when_bare(self):
        code = runtime_source(
            "from micronaut.core.bind.annotation import Bindable\n"
            "@Bindable\n"
            "def Marker(value=''):\n"
            "    def decorator(target):\n"
            "        return target\n"
            "    return decorator\n"
            "@Marker\n"
            "class Bare:\n"
            "    pass\n"
            "@Marker('x')\n"
            "class Called:\n"
            "    pass\n"
        )
        self.assertIn("@Bindable()", code)
        self.assertIn("@Marker()\nclass Bare", code)
        self.assertIn("@Marker('x')\nclass Called", code)

    def test_direct_decorator_function_is_not_an_annotation_factory(self):
        source = (
            "from micronaut.aop import Around\n"
            "@Around\n"
            "def Timed(target):\n"
            "    return target\n"
            "@Timed\n"
            "class Service:\n"
            "    pass\n"
        )
        code = runtime_source(source)
        self.assertIn("@Around()", code)
        self.assertIn("@Timed\nclass Service", code)

    def test_wrapping_decorator_returning_a_nested_function_is_not_an_annotation_factory(self):
        # the most common Python decorator shape: it takes the target and returns a wrapper
        source = (
            "from micronaut.core.bind.annotation import Bindable\n"
            "@Bindable\n"
            "def Traced(func):\n"
            "    def wrapper(*args, **kwargs):\n"
            "        return 'traced:' + func(*args, **kwargs)\n"
            "    return wrapper\n"
            "class Service:\n"
            "    @Traced\n"
            "    def hello(self):\n"
            "        return 'ok'\n"
        )
        code = runtime_source(source)
        self.assertIn("@Bindable()", code)
        self.assertIn("    @Traced\n    def hello", code)

    def test_package_import_decorators_are_matched_by_their_qualifier(self):
        source = (
            "import micronaut.context.annotation as annotation\n"
            "def Executable(target):\n"
            "    return target\n"
            "@Executable\n"
            "class Local:\n"
            "    pass\n"
            "@annotation.Executable\n"
            "class Qualified:\n"
            "    pass\n"
            "@other.Executable\n"
            "class Other:\n"
            "    pass\n"
        )
        code = runtime_source(source)
        self.assertIn("@Executable\nclass Local", code)
        self.assertIn("@annotation.Executable()\nclass Qualified", code)
        self.assertIn("@other.Executable\nclass Other", code)

    def test_unaliased_package_import_decorators_are_matched_by_the_package_name(self):
        code = runtime_source(
            "import micronaut.context.annotation\n"
            "@micronaut.context.annotation.Executable\n"
            "class Service:\n"
            "    pass\n"
        )
        self.assertIn("@micronaut.context.annotation.Executable()", code)

    def test_imported_module_scan_is_not_cached_across_scans(self):
        with tempfile.TemporaryDirectory() as source_root:
            package = os.path.join(source_root, "filters")
            os.makedirs(package)
            annotations = os.path.join(package, "Annotations.py")
            factory = (
                "from micronaut.core.bind.annotation import Bindable\n"
                "@Bindable\n"
                "def Marker(value=''):\n"
                "    def decorator(target):\n"
                "        return target\n"
                "    return decorator\n"
            )
            plain = "def Marker(value=''):\n    return value\n"
            plain += "#" * (len(factory) - len(plain) - 1) + "\n"
            # a whole second: the file system may keep timestamps no finer than that
            written = 1_700_000_000 * 1_000_000_000
            with open(annotations, "w", encoding="utf-8") as module:
                module.write(plain)
            os.utime(annotations, ns=(written, written))
            source = (
                "from .Annotations import Marker\n"
                "@Marker\n"
                "class View:\n"
                "    pass\n"
            )
            self.assertIn("@Marker\nclass View", runtime_source(source, "filters", source_root))
            # the imported module changes to an annotation function of the same size and mtime (as an
            # incremental build within one compiler context may see it): a fresh scan reads it again
            with open(annotations, "w", encoding="utf-8") as module:
                module.write(factory)
            os.utime(annotations, ns=(written, written))
            self.assertEqual(len(plain), os.stat(annotations).st_size)
            self.assertIn("@Marker()\nclass View", runtime_source(source, "filters", source_root))

    def test_imported_custom_annotation_function_is_called_when_bare(self):
        with tempfile.TemporaryDirectory() as source_root:
            package = os.path.join(source_root, "filters")
            os.makedirs(package)
            with open(os.path.join(package, "AdultMales.py"), "w", encoding="utf-8") as module:
                module.write(
                    "from micronaut.core.bind.annotation import Bindable\n"
                    "@Bindable\n"
                    "def AdultMales():\n"
                    "    def decorator(target):\n"
                    "        return target\n"
                    "    return decorator\n"
                )
            with open(os.path.join(package, "Adults.py"), "w", encoding="utf-8") as module:
                module.write(
                    "from .AdultMales import AdultMales\n"
                    "@AdultMales\n"
                    "def Adults(gender=''):\n"
                    "    def decorator(target):\n"
                    "        return target\n"
                    "    return decorator\n"
                )
            source = (
                "from .AdultMales import AdultMales\n"
                "from filters.Adults import Adults as Grown\n"
                "@AdultMales\n"
                "@Grown\n"
                "class View:\n"
                "    pass\n"
            )
            code = runtime_source(source, "filters", source_root)
            self.assertIn("@AdultMales()", code)
            self.assertIn("@Grown()", code)
            # Outside the source root the imports cannot be resolved and the module is left alone
            self.assertTrue(ast_equal(ast.parse(source), MicronautRuntimeTransformer(java_class_element, no_class_elements).visit(ast.parse(source))))

    def test_shared_scan_cache_does_not_keep_answers_of_a_cut_short_import_cycle(self):
        import itertools
        with tempfile.TemporaryDirectory() as source_root:
            package = os.path.join(source_root, "cycle")
            os.makedirs(package)
            sources = {
                # a re-exports auth from b, b imports a back, c applies auth imported from a
                "a": "from .b import auth\n",
                "b": (
                    "from micronaut.core.bind.annotation import Bindable\n"
                    "from .a import auth as again\n"
                    "@Bindable\n"
                    "def auth():\n"
                    "    def decorator(target):\n"
                    "        return target\n"
                    "    return decorator\n"
                ),
                "c": (
                    "from .a import auth\n"
                    "@auth\n"
                    "class View:\n"
                    "    pass\n"
                ),
            }
            for name, text in sources.items():
                with open(os.path.join(package, name + ".py"), "w", encoding="utf-8") as module:
                    module.write(text)
            for order in itertools.permutations(sources):
                with self.subTest(order=order):
                    # one compilation: the modules share the scan caches, in any transform order
                    caches = {}
                    for name in order:
                        transformer = MicronautTransformer(java_class_element, java_class_elements, True, "cycle", source_root, caches=caches)
                        code = unparse(transformer.visit(ast.parse(sources[name])))
                        if name == "c":
                            self.assertIn("@auth()\nclass View", code)
                    self.assertFalse(caches["loading"])

    def test_generated_decorator_is_a_factory(self):
        transformer = MicronautTransformer(java_class_element, no_class_elements)
        transformer.visit(ast.parse("from micronaut.context.annotation import Executable, Replaces\n"))
        namespace = {}
        generated = transformer.get_generated_decorator_code()
        exec(generated["io.micronaut.context.annotation.Executable"], namespace)
        exec(generated["io.micronaut.context.annotation.Replaces"], namespace)

        class Target:
            pass

        class Value:
            pass

        executable = namespace["Executable"]
        replaces = namespace["Replaces"]
        self.assertIs(Target, executable()(Target))
        self.assertIs(Target, executable(processOnStartup=True)(Target))
        # a class is the value of a Class-typed value member
        self.assertIs(Target, replaces(Value)(Target))
        self.assertIs(Target, replaces(value=Value)(Target))

    def test_generated_decorator_reports_a_bare_application_it_could_not_see(self):
        # Bean = Singleton in another module, getattr(...): the factory receives the target itself
        transformer = MicronautTransformer(java_class_element, no_class_elements)
        transformer.visit(ast.parse("from micronaut.context.annotation import Executable\n"))
        namespace = {}
        exec(transformer.get_generated_decorator_code()["io.micronaut.context.annotation.Executable"], namespace)
        executable = namespace["Executable"]

        class Target:
            pass

        def method(self):
            pass

        with self.assertRaisesRegex(TypeError, "applied bare"):
            executable(Target)
        with self.assertRaisesRegex(TypeError, "applied bare"):
            executable(method)
        # the inner decorator of another generated factory is a nested annotation value, not a target
        self.assertIs(Target, executable(executable())(Target))

    def test_alias_of_a_generated_decorator_is_called_when_bare(self):
        code = runtime_source(
            "from micronaut.context.annotation import Executable\n"
            "Run = Executable\n"
            "class Service:\n"
            "    @Run\n"
            "    def method(self):\n"
            "        pass\n"
        )
        self.assertIn("@Run()", code)

    def test_custom_annotation_with_a_required_member_stays_an_annotation_function(self):
        source = (
            "from micronaut.core.bind.annotation import Bindable\n"
            "@Bindable\n"
            "def Tagged(value: str):\n"
            "    def decorator(target):\n"
            "        return target\n"
            "    return decorator\n"
            "@Tagged('x')\n"
            "def Composite():\n"
            "    def decorator(target):\n"
            "        return target\n"
            "    return decorator\n"
            "@Composite\n"
            "class Bean:\n"
            "    pass\n"
        )
        code = runtime_source(source)
        self.assertIn("@Tagged('x')\ndef Composite", code)
        self.assertIn("@Composite()\nclass Bean", code)

    def test_wrapping_decorator_with_only_varargs_is_applied_bare(self):
        source = (
            "from micronaut.core.bind.annotation import Bindable\n"
            "@Bindable\n"
            "def Star(*args):\n"
            "    def wrapper(*a, **k):\n"
            "        return args[0](*a, **k)\n"
            "    return wrapper\n"
            "class Service:\n"
            "    @Star\n"
            "    def method(self):\n"
            "        pass\n"
        )
        self.assertIn("    @Star\n    def method", runtime_source(source))

    def test_a_local_decorator_shadows_a_star_imported_annotation(self):
        source = (
            "from micronaut.context.annotation import *\n"
            "def Executable(target):\n"
            "    return target\n"
            "@Executable\n"
            "class Local:\n"
            "    pass\n"
        )
        self.assertIn("@Executable\nclass Local", runtime_source(source))

    def test_an_attribute_decorator_is_not_matched_on_its_attribute_name_alone(self):
        source = (
            "from micronaut.context.annotation import Executable\n"
            "@other.Executable\n"
            "class Service:\n"
            "    pass\n"
        )
        self.assertIn("@other.Executable\nclass Service", runtime_source(source))


class TransformerTest(unittest.TestCase):
    def test_module_docstring_detection(self):
        transformer = MicronautTransformer(no_class_element, no_class_elements)
        self.assertTrue(transformer._is_module_docstring(ast.parse("'''docs'''").body[0]))
        self.assertFalse(transformer._is_module_docstring(ast.parse("x = 'docs'").body[0]))
        self.assertFalse(transformer._is_module_docstring(ast.parse("42").body[0]))

    def test_keyword_segments_round_trip_between_python_and_java_names(self):
        transformer = MicronautTransformer(no_class_element, no_class_elements)
        self.assertEqual("io.micronaut.async.support", transformer._to_java_import_module("io.micronaut.async_.support"))
        self.assertEqual("io.micronaut.async_.support", transformer._to_python_import_module("io.micronaut.async.support"))
        self.assertEqual("jakarta.inject", transformer._to_java_import_module("jakarta.inject"))

    def test_unresolvable_io_imports_are_reported(self):
        source = (
            "from io.swagger.v3.oas.annotations import Operation\n"
            "from io.nosuch.annotations import *\n"
            "import io.nosuch.other as other\n"
            "import io.nosuch.alias\n"
            "from io import StringIO\n"
            "import io\n"
        )
        transformer = MicronautTransformer(no_class_element, no_class_elements)
        transformer.visit(ast.parse(source))
        errors = transformer.validation_errors
        self.assertEqual(4, len(errors), errors)
        self.assertIn("Cannot resolve Java import [io.swagger.v3.oas.annotations.Operation]", errors[0].message())
        self.assertEqual((1, 1), (errors[0].span().line(), errors[0].span().column()))
        self.assertEqual("unresolved-import", errors[0].rule())
        self.assertIn("Cannot resolve Java package [io.nosuch.annotations]", errors[1].message())
        self.assertEqual(2, errors[1].span().line())
        self.assertIn("Cannot resolve Java package [io.nosuch.other]", errors[2].message())
        self.assertIn("Cannot resolve Java package [io.nosuch.alias]", errors[3].message())
        self.assertEqual(4, errors[3].span().line())

    def test_relative_import_of_an_application_io_package_is_not_a_java_import(self):
        source = "from .io.util import helper\nfrom ..io import util\nfrom . import io\n"
        transformer = MicronautTransformer(no_class_element, no_class_elements)
        transformed = transformer.visit(ast.parse(source))
        self.assertEqual([], transformer.validation_errors)
        self.assertTrue(ast_equal(ast.parse(source), transformed))

    def test_java_io_package_import_without_alias_is_reported(self):
        transformer = MicronautTransformer(no_class_element, lambda package: [FakeClassElement(package + ".Hidden")])
        with mock.patch.object(MicronautTransformer, "_is_annotation_class", return_value=False):
            transformer.visit(ast.parse("import io.swagger.v3.oas.annotations\nimport io.swagger.v3.oas.annotations as oas\n"))
        errors = transformer.validation_errors
        self.assertEqual(1, len(errors), errors)
        self.assertIn(
            "Java package import [import io.swagger.v3.oas.annotations] requires an alias such as "
            "[import io.swagger.v3.oas.annotations as annotations]",
            errors[0].message(),
        )

    def test_io_annotation_clashing_with_a_generated_decorator_is_reported_with_an_alias_hint(self):
        # the annotation function scanner hands the resolved element to the compiler, so a real annotation
        # type stands in for the swagger annotation, which is not on the class path of these tests
        header = java_class_element("io.micronaut.context.annotation.Primary")
        transformer = MicronautTransformer(lambda name: header, no_class_elements)
        # as left behind by ``from micronaut.http.annotation import *``
        transformer.generated_decorators.add("Header")
        with mock.patch.object(MicronautTransformer, "_is_annotation_class", return_value=True):
            transformer.visit(ast.parse("from io.swagger.v3.oas.annotations.headers import Header\n"))
        errors = transformer.validation_errors
        self.assertEqual(1, len(errors), errors)
        self.assertIn("Java import [io.swagger.v3.oas.annotations.headers.Header] clashes with the decorator [Header]", errors[0].message())
        self.assertIn("[from io.swagger.v3.oas.annotations.headers import Header as SwaggerHeader]", errors[0].message())


class RuntimeImportRewriteTest(unittest.TestCase):
    def rewrite(self, source):
        return unparse(MicronautRuntimeTransformer(no_class_element, no_class_elements).visit(ast.parse(source)))

    def test_io_from_imports_are_rewritten_to_generated_packages(self):
        code = self.rewrite(
            "from io.micronaut.context.annotation import Executable\n"
            "from io.swagger.v3.oas.annotations import Operation as Op\n"
            "from io.swagger.v3.oas.annotations.media import *\n"
            "from io.kubernetes.client.openapi.models import V1Pod\n"
            "from io.micronaut.async_.support import Helper\n"
        )
        self.assertIn("from micronaut.context.annotation import Executable", code)
        self.assertIn("from swagger.v3.oas.annotations import Operation as Op", code)
        self.assertIn("from swagger.v3.oas.annotations.media import *", code)
        self.assertIn("from kubernetes.client.openapi.models import V1Pod", code)
        self.assertIn("from micronaut.async_.support import Helper", code)
        self.assertNotIn("from io.", code)

    def test_io_module_imports_are_rewritten_to_generated_packages(self):
        code = self.rewrite(
            "import io.swagger.v3.oas.annotations as oas, io.micronaut.http.annotation as http\n"
        )
        self.assertIn("import swagger.v3.oas.annotations as oas, micronaut.http.annotation as http", code)

    def test_python_io_module_imports_are_untouched(self):
        source = "import io\nfrom io import StringIO\nimport io as pyio\nfrom .io.util import helper\nfrom ..io import util\n"
        self.assertTrue(ast_equal(ast.parse(source), MicronautRuntimeTransformer(no_class_element, no_class_elements).visit(ast.parse(source))))


class UnresolvedJavaImportTest(unittest.TestCase):
    """An import from a Java package that names no class on the classpath is a compile error."""

    @staticmethod
    def _errors(source, class_elements=no_class_elements, python_source_dirs=None, class_element=no_class_element):
        transformer = MicronautTransformer(class_element, class_elements, python_source_dirs=python_source_dirs)
        transformer.visit(ast.parse(source))
        return transformer.validation_errors

    def test_standard_library_and_unknown_python_packages_are_not_java_imports(self):
        self.assertEqual([], self._errors("from typing import Annotated\nfrom dataclasses import dataclass\n"))
        self.assertEqual([], self._errors("from pydantic import BaseModel\n"))
        self.assertEqual([], self._errors("from .models import Pet\n"))

    def test_missing_name_in_a_reserved_java_namespace_is_an_error(self):
        errors = self._errors("from micronaut.absent.ua import UserAgentProvider\n")
        self.assertEqual(1, len(errors))
        self.assertIn("UserAgentProvider", errors[0].message())
        self.assertIn("micronaut.absent.ua", errors[0].message())
        self.assertIn("io.micronaut.absent.ua.UserAgentProvider", errors[0].message())
        self.assertEqual(1, errors[0].span().line())
        self.assertEqual(1, len(self._errors("from io.lettuce.core.codec import RedisCodec\n")))
        self.assertEqual(1, len(self._errors("from jakarta.absent import Missing\n")))
        # GraalPy's java import hook finds a spec for any java.* name: still not a Python module
        self.assertEqual(1, len(self._errors("from java.util import NoSuchThing\n")))
        self.assertEqual(1, len(self._errors("from java.absent import NoSuchThing\n")))
        self.assertEqual(1, len(self._errors("from javax.absent import NoSuchThing\n")))

    def test_missing_name_in_a_classpath_package_is_an_error(self):
        def acme_package(package):
            return [object()] if package == "com.acme" else []

        self.assertEqual(1, len(self._errors("from com.acme import Missing\n", acme_package)))
        self.assertEqual([], self._errors("from com.other import Missing\n", acme_package))

    def test_packages_and_java_type_modules_imported_as_names_are_not_errors(self):
        def inject_package(package):
            return [object()] if package == "jakarta.inject" else []

        def qualifier_type(name):
            # a real element: the import resolution asks the Java side whether the type is a Python class
            return java_class_element("io.micronaut.context.annotation.Executable") if name == "jakarta.inject.Qualifier" else None

        self.assertEqual([], self._errors("from jakarta import inject\n", inject_package))
        self.assertEqual([], self._errors("from jakarta.inject.Qualifier import Qualifier\n", class_element=qualifier_type))

    def test_star_import_binds_compiled_python_classes_through_their_bridge(self):
        # the generated bridge of a Python class compiled elsewhere is bound like any other class of the
        # package: a star-imported Python class is not resolved on the processor side, its bridge is
        def acme_package(package):
            if package != "com.acme":
                return []
            return [
                compiled_python_class_element("io.micronaut.python.processing.fixtures.CompiledPet"),
                java_class_element("io.micronaut.context.ApplicationContext"),
                java_class_element("io.micronaut.context.annotation.Executable"),
            ]

        transformer = MicronautTransformer(no_class_element, acme_package)
        module = transformer.visit(ast.parse("from com.acme import *\n"))
        self.assertEqual([], transformer.validation_errors)
        # the bindings take the place of the import, as they do for an explicit import
        self.assertEqual([
            "CompiledPet = java.type('io.micronaut.python.processing.fixtures.CompiledPet')",
            "ApplicationContext = java.type('io.micronaut.context.ApplicationContext')",
        ], [unparse(statement) for statement in module.body if isinstance(statement, ast.Assign) and "java.type(" in unparse(statement)])
        self.assertEqual(["CompiledPet", "ApplicationContext"], transformer._star_imported_class_names("com.acme"))

    def test_project_python_modules_are_never_java_imports(self):
        import os
        import tempfile
        with tempfile.TemporaryDirectory() as source_dir:
            os.makedirs(os.path.join(source_dir, "micronaut", "docs"))
            with open(os.path.join(source_dir, "micronaut", "docs", "Product.py"), "w") as module:
                module.write("class Product:\n    pass\n")
            source = "from micronaut.docs.Product import Product\nfrom micronaut.docs import Product as Module\n"
            self.assertEqual([], self._errors(source, python_source_dirs=[source_dir]))
            self.assertEqual(2, len(self._errors(source)))


    def test_known_local_module_import_makes_no_java_lookups(self):
        lookups = []

        def recording_class_element(name):
            lookups.append(name)
            return None

        def recording_class_elements(package):
            lookups.append(package)
            return []

        with tempfile.TemporaryDirectory() as source_dir:
            with open(os.path.join(source_dir, "helpers.py"), "w") as module:
                module.write("value = 1\n")
            transformer = MicronautTransformer(recording_class_element, recording_class_elements, source_root=source_dir,
                                               python_source_dirs=[source_dir])
            transformer.visit(ast.parse("from helpers import value\n"))
            self.assertEqual([], transformer.validation_errors)
            self.assertEqual([], lookups)


class LocalModuleShadowsJavaAnnotationTest(unittest.TestCase):
    """
    A module of the project's sources that shares its name with a Java package is the module Python imports,
    so the compile-time and the runtime transformers both leave the import, and its decorator, as written.
    """

    SOURCE = (
        "from markers import Tag\n"
        "@Tag\n"
        "class Service:\n"
        "    pass\n"
    )

    @staticmethod
    def _java_tag(name):
        # a Java annotation markers.Tag on the compile classpath
        return java_class_element("io.micronaut.context.annotation.Executable") if name == "markers.Tag" else None

    def _runtime_code(self, python_source_dirs):
        transformer = MicronautRuntimeTransformer(self._java_tag, no_class_elements, None, python_source_dirs=python_source_dirs)
        return unparse(transformer.visit(ast.parse(self.SOURCE)))

    def test_runtime_transformer_keeps_a_local_decorator_that_takes_the_class(self):
        import sys
        with tempfile.TemporaryDirectory() as source_dir:
            with open(os.path.join(source_dir, "markers.py"), "w") as module:
                module.write("def Tag(target):\n    target.tagged = True\n    return target\n")
            compile_transformer = MicronautTransformer(self._java_tag, no_class_elements, python_source_dirs=[source_dir])
            compile_code = unparse(compile_transformer.visit(ast.parse(self.SOURCE)))
            runtime_code = self._runtime_code([source_dir])
            self.assertIn("from markers import Tag", compile_code)
            self.assertIn("from markers import Tag", runtime_code)
            self.assertIn("@Tag\nclass Service", runtime_code)
            # without the source roots the runtime pass took Tag for the Java annotation
            self.assertIn("@Tag()", self._runtime_code(None))
            sys.path.insert(0, source_dir)
            sys.modules.pop("markers", None)
            try:
                namespace = {}
                exec(compile(runtime_code, "service.py", "exec"), namespace)
                self.assertTrue(namespace["Service"].tagged)
            finally:
                sys.path.remove(source_dir)
                sys.modules.pop("markers", None)

    def test_a_bare_annotation_factory_of_another_source_root_is_called(self):
        # service.py in one source root imports a zero-argument annotation factory from markers.py in another:
        # the scan finds the factory there, so the bare @Tag becomes @Tag() instead of Tag(Service)
        import sys
        with tempfile.TemporaryDirectory() as service_root, tempfile.TemporaryDirectory() as markers_root:
            with open(os.path.join(service_root, "service.py"), "w") as module:
                module.write(self.SOURCE)
            with open(os.path.join(markers_root, "markers.py"), "w") as module:
                module.write(
                    "def micronaut_annotation(name):\n"
                    "    return lambda function: function\n"
                    "@micronaut_annotation('app.Tag')\n"
                    "def Tag():\n"
                    "    def decorator(target):\n"
                    "        target.tagged = True\n"
                    "        return target\n"
                    "    return decorator\n"
                )
            source_dirs = [service_root, markers_root]
            compile_transformer = MicronautTransformer(self._java_tag, no_class_elements, source_root=service_root,
                                                       python_source_dirs=source_dirs)
            compile_code = unparse(compile_transformer.visit(ast.parse(self.SOURCE)))
            self.assertEqual([], compile_transformer.validation_errors)
            self.assertEqual({"Tag": False}, compile_transformer.annotation_functions)
            self.assertIn("from markers import Tag", compile_code)
            runtime_transformer = MicronautRuntimeTransformer(
                self._java_tag, no_class_elements, None, source_root=service_root,
                annotation_functions=compile_transformer.annotation_functions, python_source_dirs=source_dirs
            )
            runtime_code = unparse(runtime_transformer.visit(ast.parse(self.SOURCE)))
            self.assertIn("from markers import Tag", runtime_code)
            self.assertIn("@Tag()\nclass Service", runtime_code)
            # the runtime pass scanning by itself finds the factory in the other root too
            self.assertIn("@Tag()\nclass Service", unparse(MicronautRuntimeTransformer(
                self._java_tag, no_class_elements, None, source_root=service_root, python_source_dirs=source_dirs
            ).visit(ast.parse(self.SOURCE))))
            sys.path.insert(0, markers_root)
            sys.modules.pop("markers", None)
            try:
                namespace = {}
                exec(compile(runtime_code, "service.py", "exec"), namespace)
                self.assertTrue(namespace["Service"].tagged)
            finally:
                sys.path.remove(markers_root)
                sys.modules.pop("markers", None)

    @staticmethod
    def _write(path, source):
        os.makedirs(os.path.dirname(path), exist_ok=True)
        with open(path, "w") as module:
            module.write(source)

    @staticmethod
    def _exec_with_path(code, roots, module_names):
        import importlib
        import sys
        for name in module_names:
            sys.modules.pop(name, None)
        sys.path[0:0] = roots
        importlib.invalidate_caches()
        try:
            namespace = {}
            exec(compile(code, "service.py", "exec"), namespace)
            return namespace
        finally:
            for root in roots:
                sys.path.remove(root)
            for name in module_names:
                sys.modules.pop(name, None)

    def test_a_regular_package_of_a_later_root_wins_over_a_namespace_portion_of_an_earlier_one(self):
        # pkg/markers.py of the first root sits in a namespace directory, the second root has the regular
        # package pkg with the package pkg.markers: Python imports the latter, whose Tag takes the class, so
        # the factory of the shadowed file must not turn @Tag into @Tag(), which would raise TypeError
        from micronaut_transformer import resolve_absolute_import
        source = (
            "from pkg.markers import Tag\n"
            "@Tag\n"
            "class Service:\n"
            "    pass\n"
        )
        with tempfile.TemporaryDirectory() as early_root, tempfile.TemporaryDirectory() as late_root:
            self._write(os.path.join(early_root, "pkg", "markers.py"),
                        "def micronaut_annotation(name):\n"
                        "    return lambda function: function\n"
                        "@micronaut_annotation('app.Tag')\n"
                        "def Tag():\n"
                        "    def decorator(target):\n"
                        "        target.shadowed = True\n"
                        "        return target\n"
                        "    return decorator\n")
            self._write(os.path.join(late_root, "pkg", "__init__.py"), "")
            selected = os.path.join(late_root, "pkg", "markers", "__init__.py")
            self._write(selected, "def Tag(target):\n    target.tagged = True\n    return target\n")
            source_dirs = [early_root, late_root]
            self.assertEqual((late_root, selected), resolve_absolute_import(tuple(source_dirs), "pkg.markers"))
            compile_transformer = MicronautTransformer(no_class_element, no_class_elements,
                                                       python_source_dirs=source_dirs)
            compile_code = unparse(compile_transformer.visit(ast.parse(source)))
            self.assertEqual([], compile_transformer.validation_errors)
            self.assertEqual({}, compile_transformer.annotation_functions)
            self.assertIn("from pkg.markers import Tag", compile_code)
            runtime_code = unparse(MicronautRuntimeTransformer(
                no_class_element, no_class_elements, None,
                annotation_functions=compile_transformer.annotation_functions, python_source_dirs=source_dirs
            ).visit(ast.parse(source)))
            self.assertIn("@Tag\nclass Service", runtime_code)
            self.assertIn("@Tag\nclass Service", unparse(MicronautRuntimeTransformer(
                no_class_element, no_class_elements, None, python_source_dirs=source_dirs
            ).visit(ast.parse(source))))
            namespace = self._exec_with_path(runtime_code, source_dirs, ["pkg", "pkg.markers"])
            self.assertTrue(namespace["Service"].tagged)
            self.assertFalse(hasattr(namespace["Service"], "shadowed"))

    def test_a_module_wins_over_a_namespace_directory_of_its_name(self):
        # markers.py beside a markers/ directory without __init__.py: Python imports markers.py, so the
        # Java annotation markers.Tag on the class path must not replace its decorator
        from micronaut_transformer import resolve_absolute_import
        with tempfile.TemporaryDirectory() as source_dir:
            module_file = os.path.join(source_dir, "markers.py")
            self._write(module_file, "def Tag(target):\n    target.tagged = True\n    return target\n")
            self._write(os.path.join(source_dir, "markers", "extra.py"), "VALUE = 1\n")
            self.assertEqual((source_dir, module_file), resolve_absolute_import((source_dir,), "markers"))
            compile_transformer = MicronautTransformer(self._java_tag, no_class_elements, python_source_dirs=[source_dir])
            compile_code = unparse(compile_transformer.visit(ast.parse(self.SOURCE)))
            self.assertEqual([], compile_transformer.validation_errors)
            self.assertIn("from markers import Tag", compile_code)
            runtime_code = self._runtime_code([source_dir])
            self.assertIn("from markers import Tag", runtime_code)
            self.assertIn("@Tag\nclass Service", runtime_code)
            namespace = self._exec_with_path(runtime_code, [source_dir], ["markers"])
            self.assertTrue(namespace["Service"].tagged)

    def test_a_namespace_directory_only_counts_without_a_package_or_module_in_any_root(self):
        from micronaut_transformer import resolve_absolute_import
        with tempfile.TemporaryDirectory() as early_root, tempfile.TemporaryDirectory() as late_root:
            # a namespace directory of the first root, a module of the second: the module
            self._write(os.path.join(early_root, "markers", "extra.py"), "VALUE = 1\n")
            late_module = os.path.join(late_root, "markers.py")
            self._write(late_module, "VALUE = 2\n")
            roots = (early_root, late_root)
            self.assertEqual((late_root, late_module), resolve_absolute_import(roots, "markers"))
            # a namespace package spanning both roots: its submodules are found in each portion
            late_sub = os.path.join(late_root, "ns", "sub.py")
            self._write(os.path.join(early_root, "ns", "other.py"), "VALUE = 1\n")
            self._write(late_sub, "VALUE = 2\n")
            self.assertEqual((late_root, late_sub), resolve_absolute_import(roots, "ns.sub"))
            self.assertIsNone(resolve_absolute_import(roots, "ns"))
            # a module has no submodules, whatever directory of its name a later root has
            self._write(os.path.join(early_root, "mod.py"), "VALUE = 1\n")
            self._write(os.path.join(late_root, "mod", "__init__.py"), "")
            self._write(os.path.join(late_root, "mod", "child.py"), "VALUE = 2\n")
            self.assertIsNone(resolve_absolute_import(roots, "mod.child"))


if __name__ == "__main__":
    unittest.main()
