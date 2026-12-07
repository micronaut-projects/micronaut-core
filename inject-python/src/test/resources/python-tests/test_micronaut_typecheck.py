"""
Unit tests for micronaut_typecheck.py, run inside GraalPy by PythonSourceUnitTest.
"""
import ast
import unittest

from micronaut_processor import MicronautAstVisitor
from micronaut_typecheck import TypeChecker, TypeCheckScope, MODE_ERROR, MODE_OFF, MODE_WARN

NAMES = ["io.micronaut.context.python.annotation.TypeChecked", "pyronaut.build.TypeChecked"]


class Callback:
    def apply(self, item):
        return item


def units(source, mode, path="module.py"):
    checker = TypeChecker(mode, NAMES)
    visitor = MicronautAstVisitor(Callback(), "pkg", path, None, None, source_path=path, source_text=source, type_checker=checker)
    visitor.visit(ast.parse(source))
    return {unit.qualified_name: unit.severity for unit in checker.units()}


SOURCE = '''
from micronaut.context.python.annotation import TypeChecked
from pyronaut.build import TypeChecked as BuildTypeChecked


class Plain:
    def run(self) -> str:
        return "x"


@TypeChecked(False)
class Skipped:
    def run(self) -> str:
        return "x"

    @TypeChecked
    def still_checked(self) -> str:
        return "x"


@BuildTypeChecked
class Aliased:
    def __init__(self, value: str):
        self.value = value

    def run(self) -> str:
        return "x"

    @TypeChecked(False)
    def opted_out(self) -> str:
        return "x"


def helper() -> str:
    return "x"
'''


class ScopeResolutionTest(unittest.TestCase):
    def test_the_mode_is_the_default_and_the_nearest_switch_wins(self):
        severities = units(SOURCE, MODE_WARN)
        self.assertEqual(MODE_WARN, severities["Plain.run"])
        self.assertIsNone(severities["Skipped.run"])
        self.assertEqual(MODE_WARN, severities["Skipped.still_checked"])
        self.assertEqual(MODE_WARN, severities["Aliased.run"])
        self.assertEqual(MODE_WARN, severities["Aliased.__init__"])
        self.assertIsNone(severities["Aliased.opted_out"])
        self.assertEqual(MODE_WARN, severities["helper"])

    def test_opting_in_under_mode_off_checks_at_error_severity(self):
        severities = units(SOURCE, MODE_OFF)
        self.assertIsNone(severities["Plain.run"])
        self.assertIsNone(severities["Skipped.run"])
        self.assertEqual(MODE_ERROR, severities["Skipped.still_checked"])
        self.assertEqual(MODE_ERROR, severities["Aliased.run"])
        self.assertIsNone(severities["Aliased.opted_out"])
        self.assertIsNone(severities["helper"])

    def test_a_module_level_switch_applies_to_the_whole_module(self):
        source = '''
from micronaut.context.python.annotation import TypeChecked
from jakarta.inject import Singleton

TypeChecked(False)

@Singleton
class Service:
    def run(self) -> str:
        return "x"

    @TypeChecked
    def checked(self) -> str:
        return "x"
'''
        severities = units(source, MODE_ERROR)
        self.assertIsNone(severities["Service.run"])
        self.assertEqual(MODE_ERROR, severities["Service.checked"])

    def test_unknown_modes_are_rejected(self):
        with self.assertRaises(ValueError):
            TypeCheckScope("strict", NAMES)

    def test_string_and_boolean_switch_values(self):
        class Decorator:
            def __init__(self, value):
                self._value = value

            def annotationName(self):
                return NAMES[0]

            def members(self):
                return {} if self._value is None else {"value": self._value}

        scope = TypeCheckScope(MODE_WARN, NAMES)
        self.assertTrue(scope.switch([Decorator(None)]))
        self.assertTrue(scope.switch([Decorator(True)]))
        self.assertFalse(scope.switch([Decorator(False)]))
        self.assertFalse(scope.switch([Decorator("False")]))
        self.assertIsNone(scope.switch([]))


class SuggestionTest(unittest.TestCase):
    def test_suggestions_prefer_case_then_camel_case_then_close_spellings(self):
        from micronaut_typecheck import suggest, literal_kind, literal_fits
        members = ["value", "consumes", "produces", "uri", "uris"]
        self.assertEqual(["consumes"], suggest("Consumes", members))
        self.assertEqual(["consumes"], suggest("consume", members))
        # a short name allows one edit only, so "uris" is not offered for "url"
        self.assertEqual(["uri"], suggest("url", members))
        self.assertEqual(["produces"], suggest("producer", members))
        self.assertEqual([], suggest("something", members))
        self.assertEqual(["produceValue"], suggest("produce_value", ["produceValue", "other"]))
        self.assertEqual("bool", literal_kind(ast.parse("True").body[0].value))
        self.assertEqual("int", literal_kind(ast.parse("1").body[0].value))
        self.assertIsNone(literal_kind(ast.parse("NAME").body[0].value))

        class Member:
            def __init__(self, java_type, enum=False):
                self._type = java_type
                self._enum = enum

            def type(self):
                return self._type

            def enumType(self):
                return self._enum

        self.assertTrue(literal_fits("str", Member("java.lang.String")))
        self.assertFalse(literal_fits("int", Member("java.lang.String")))
        self.assertTrue(literal_fits("int", Member("double")))
        self.assertFalse(literal_fits("str", Member("boolean")))
        self.assertTrue(literal_fits("str", Member("io.micronaut.http.HttpMethod", enum=True)))
        self.assertTrue(literal_fits("int", Member("java.lang.Object")))


NESTED = '''
from micronaut.context.python.annotation import TypeChecked


@TypeChecked(False)
class Legacy:
    def run(self) -> str:
        return "x"

    class Inner:
        def m(self) -> str:
            return "x"

        @TypeChecked
        class Checked:
            def deep(self) -> str:
                return "x"


@TypeChecked
class Opted:
    class Inner:
        def m(self) -> str:
            return "x"
'''


class NestedClassScopeTest(unittest.TestCase):
    """A nested class takes the switch of the class around it, and is named after it."""

    def test_a_nested_class_inherits_the_switch_of_its_outer_class_under_mode_error(self):
        severities = units(NESTED, MODE_ERROR)
        self.assertIsNone(severities["Legacy.run"])
        self.assertIsNone(severities["Legacy.Inner.m"])
        self.assertEqual(MODE_ERROR, severities["Legacy.Inner.Checked.deep"])

    def test_a_nested_class_inherits_an_opt_in_under_mode_off(self):
        severities = units(NESTED, MODE_OFF)
        self.assertEqual(MODE_ERROR, severities["Opted.Inner.m"])
        self.assertIsNone(severities["Legacy.Inner.m"])


ACCESSORS = '''
class Account:
    @property
    def owner(self) -> str:
        return self._owner

    @owner.setter
    def owner(self, value: str):
        self._owner = value
'''


class FunctionNodeTest(unittest.TestCase):
    def test_a_name_defined_twice_maps_to_the_definition_on_the_recorded_line(self):
        from micronaut_typecheck import function_node
        tree = ast.parse(ACCESSORS)
        class_node = tree.body[0]

        class Span:
            def __init__(self, line):
                self._line = line

            def line(self):
                return self._line

        class Def:
            def __init__(self, line):
                self._span = Span(line)

            def span(self):
                return self._span

        getter, setter = class_node.body
        self.assertIs(getter, function_node(class_node, "owner", Def(getter.lineno)))
        self.assertIs(setter, function_node(class_node, "owner", Def(setter.lineno)))
        self.assertIs(getter, function_node(class_node, "owner"))


class JavaReceiverRulesRegressionTest(unittest.TestCase):
    def _run_module(self, source, path="app.py"):
        checker = TypeChecker(MODE_WARN, NAMES)
        visitor = MicronautAstVisitor(Callback(), "pkg", path, None, None, source_path=path, source_text=source, type_checker=checker)
        visitor.visit(ast.parse(source))
        return checker, checker.units()[0]

    def test_lambda_and_comprehension_shadow_locals_and_check_expressions(self):
        from micronaut_typecheck import JavaReceiverRules
        source = '''
def f(items: list[str], x: int) -> list:
    fn = lambda x: x.upper() if False else 1
    out = [x.lower() for x in items]
    after = x + 1
    return out
'''
        checker, unit = self._run_module(source)
        checker._java_alias_types = set()
        checker.facts = None
        from micronaut_typecheck import PythonClasses
        checker.python_classes = PythonClasses(checker)
        rules = JavaReceiverRules(checker, unit)
        rules.check()
        # x outside comprehension/lambda stayed an int: x + 1 -> int
        return_stmt = unit.node.body[-1]
        self.assertEqual("list", rules.node_types[id(return_stmt.value)].name)

    def test_try_except_variable_is_scoped_only_to_its_handler(self):
        from micronaut_typecheck import JavaReceiverRules, Typed, BUILTIN
        source = '''
def f():
    err = 1
    try:
        before = err + 1
    except Exception as err:
        pass
    after = err + 1
    return after
'''
        checker, unit = self._run_module(source)
        checker._java_alias_types = set()
        checker.facts = None
        from micronaut_typecheck import PythonClasses
        checker.python_classes = PythonClasses(checker)
        rules = JavaReceiverRules(checker, unit)
        rules.check()
        after_assign = unit.node.body[-2]
        self.assertEqual("int", rules.node_types[id(after_assign.value)].name)

    def test_augassign_visits_target_attribute_value(self):
        from micronaut_typecheck import JavaReceiverRules
        source = '''
def f(a):
    (1 + 2).count += 1
    (3 + 4)[0] += 1
'''
        checker, unit = self._run_module(source)
        checker._java_alias_types = set()
        checker.facts = None
        from micronaut_typecheck import PythonClasses
        checker.python_classes = PythonClasses(checker)
        rules = JavaReceiverRules(checker, unit)
        rules.check()
        attr_add = unit.node.body[0].target.value
        sub_add = unit.node.body[1].target.value
        self.assertEqual("int", rules.node_types[id(attr_add)].name)
        self.assertEqual("int", rules.node_types[id(sub_add)].name)

    def test_deeply_nested_loops_do_not_blow_up_exponentially(self):
        from micronaut_typecheck import JavaReceiverRules, PythonClasses
        indent = "    "
        lines = ["def f():", "    x = 0"]
        for d in range(25):
            lines.append(indent * (d + 1) + f"for i_{d} in range(2):")
        lines.append(indent * 26 + "x = 'changed'")
        lines.append(indent * 26 + "x = 1")
        source = "\n".join(lines) + "\n"
        checker, unit = self._run_module(source)
        checker._java_alias_types = set()
        checker.facts = None
        checker.python_classes = PythonClasses(checker)
        rules = JavaReceiverRules(checker, unit)
        rules.check()
        self.assertIn("x", rules.bindings.unknown_locals)



