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

    def _rules(self, source):
        from micronaut_typecheck import JavaReceiverRules, PythonClasses
        checker, unit = self._run_module(source)
        checker._java_alias_types = set()
        checker.facts = None
        checker.python_classes = PythonClasses(checker)
        rules = JavaReceiverRules(checker, unit)
        rules.check()
        return rules, unit

    def _type_name(self, rules, node):
        typed = rules.node_types.get(id(node))
        return typed.name if typed is not None else None

    def test_lambda_and_comprehension_shadow_locals_and_check_expressions(self):
        source = '''
def f(items: list[str], x: int) -> list:
    fn = lambda x: x.upper() if False else 1
    out = [x.lower() for x in items]
    after = x + 1
    return out
'''
        rules, unit = self._rules(source)
        lambda_body = unit.node.body[0].value.body
        comprehension = unit.node.body[1].value
        after = unit.node.body[2].value
        # the lambda's own x is its parameter, unknown: not the int of the function
        self.assertIsNone(self._type_name(rules, lambda_body.body.func.value))
        # the comprehension's x is an element of items
        self.assertEqual("str", self._type_name(rules, comprehension.elt.func.value))
        # neither leaks: the function's x is still the int parameter
        self.assertEqual("int", self._type_name(rules, after.left))
        self.assertEqual("int", self._type_name(rules, after))
        self.assertEqual("list", self._type_name(rules, unit.node.body[-1].value))

    def test_every_generator_of_a_comprehension_binds_its_target_before_the_next(self):
        source = '''
def f(names: list[str], counts: list[int]) -> list:
    pairs = [x.upper() + y.lower() for x in names if x.isalpha() for y in names]
    shadowed = [x for x in names if x.isalpha() for x in counts if x > 0]
    return pairs
'''
        rules, unit = self._rules(source)
        pairs = unit.node.body[0].value
        # the second generator's target is bound to its element type, not left unknown
        self.assertEqual("str", self._type_name(rules, pairs.elt.right.func.value))
        self.assertEqual("str", self._type_name(rules, pairs.elt.left.func.value))
        shadowed = unit.node.body[1].value
        # the first filter sees the first generator's x, the element the second generator's
        self.assertEqual("str", self._type_name(rules, shadowed.generators[0].ifs[0].func.value))
        self.assertEqual("int", self._type_name(rules, shadowed.generators[1].ifs[0].left))
        self.assertEqual("int", self._type_name(rules, shadowed.elt))

    def test_a_lambda_leaves_a_capture_the_function_rebinds_unknown(self):
        source = '''
def f() -> int:
    stable = 1
    rebound = 1
    keep = lambda: stable + 1
    late = lambda: rebound + 1
    rebound = "changed"
    early = lambda: later + 1
    later = 2
    return 0
'''
        rules, unit = self._rules(source)
        keep, late, early = (unit.node.body[index].value.body for index in (2, 3, 5))
        self.assertEqual("int", self._type_name(rules, keep.left))
        # called after the rebinding, the lambda sees the str: neither type is known in it
        self.assertIsNone(self._type_name(rules, late.left))
        # bound only after the lambda is defined
        self.assertIsNone(self._type_name(rules, early.left))

    def test_every_binder_of_the_function_counts_as_a_binding_site_of_a_capture(self):
        source = '''
def f(subject: str, pairs: list[str]) -> int:
    global r
    stable = 1
    a = 1
    b = 1
    c = 1
    d = 1
    e = 1
    g = 1
    h = 1
    i = 1
    j = 1
    k = 1
    m = 1
    n = 1
    o = 1
    p = 1
    q = 1
    r = 1
    read = lambda: (stable, a, b, c, d, e, g, h, i, j, k, m, n, o, p, q, r)
    match subject:
        case {"key": 1, **a}:
            pass
        case [1, *b]:
            pass
        case str(c):
            pass
        case [1, 2] as d:
            pass
        case e:
            pass
    import g
    def h():
        pass
    class i:
        pass
    del j
    for k in pairs:
        pass
    with open("f") as m:
        pass
    try:
        pass
    except Exception as n:
        pass
    o += 1
    if (p := 2):
        pass
    def inner():
        nonlocal q
        q = "changed"
    return read()
'''
        # a valid function: the global declaration precedes every use of r
        compile(source, "<fixture>", "exec")
        rules, unit = self._rules(source)
        read = next(statement for statement in unit.node.body
                    if isinstance(statement, ast.Assign) and statement.targets[0].id == "read").value.body
        stable, *rebound = read.elts
        self.assertEqual("int", self._type_name(rules, stable))
        for name in rebound:
            # bound again by a pattern, an import, a def or class, a del, a loop, a with, an except, an augmented
            # assignment, an assignment expression, a nested scope's nonlocal or a global declaration
            self.assertIsNone(self._type_name(rules, name), name.id)

    def test_a_generator_expression_types_only_its_first_iterable_at_creation(self):
        source = '''
def f(names: list[str], counts: list[int]) -> None:
    items = names
    s = "text"
    eager = [y.upper() + s.lower() for _ in names if s for y in items]
    first = (y.upper() for y in items)
    lazy = (y.upper() + s.lower() for _ in names if s for y in items)
    items = counts
    s = 1
'''
        rules, unit = self._rules(source)
        eager, first, lazy = (unit.node.body[index].value for index in (2, 3, 4))
        # a list comprehension runs at once: the captures have the types they have now
        self.assertEqual("str", self._type_name(rules, eager.elt.left.func.value))
        self.assertEqual("str", self._type_name(rules, eager.elt.right.func.value))
        # the first iterable of a generator expression is evaluated when it is created
        self.assertEqual("str", self._type_name(rules, first.elt.func.value))
        # the later iterables, the filters and the element run on iteration, after items and s may be rebound
        self.assertIsNone(self._type_name(rules, lazy.generators[0].ifs[0]))
        self.assertIsNone(self._type_name(rules, lazy.generators[1].iter))
        self.assertIsNone(self._type_name(rules, lazy.elt.left.func.value))
        self.assertIsNone(self._type_name(rules, lazy.elt.right.func.value))

    def test_an_assignment_expression_binds_in_its_own_scope(self):
        source = '''
def f(names: list[str]) -> None:
    x = 1
    fn = lambda: ((x := "text"), x.upper())[1]
    after_lambda = x
    y = 1
    walked = [(y := name) for name in names]
    after_comprehension = y
    w = 1
    (w := "text")
    after_walrus = w
'''
        rules, unit = self._rules(source)
        body = unit.node.body
        # the walrus target of a lambda is the lambda's own name: not the int of the function
        self.assertIsNone(self._type_name(rules, body[1].value.body.value.elts[1].func.value))
        self.assertEqual("int", self._type_name(rules, body[2].value))
        # one in a comprehension binds the function's name, which may or may not have run
        self.assertIsNone(self._type_name(rules, body[5].value))
        # one in the function rebinds its name like an assignment
        self.assertIsNone(self._type_name(rules, body[8].value))

    def test_an_assignment_expression_in_a_comprehension_merges_with_the_type_before_it(self):
        source = '''
def f(names: list[str]) -> None:
    same = "text"
    kept = [(same := name) for name in names]
    after_same = same
    other = 1
    mixed = [(other := name) for name in names]
    after_other = other
    fresh = [(new := name) for name in names]
    after_fresh = new
    in_lambda = "text"
    held = [lambda: (in_lambda := 1) for name in names]
    after_lambda = in_lambda
'''
        rules, unit = self._rules(source)
        body = unit.node.body
        # however many times the comprehension runs, the name holds a str
        self.assertEqual("str", self._type_name(rules, body[2].value))
        # an int before, a str after any run: unknown
        self.assertIsNone(self._type_name(rules, body[5].value))
        # bound only by the comprehension: a str when bound at all
        self.assertEqual("str", self._type_name(rules, body[7].value))
        # the assignment expression of a lambda in a comprehension binds the lambda's name
        self.assertEqual("str", self._type_name(rules, body[10].value))

    def test_a_nonlocal_declaration_rebinds_the_nearest_enclosing_binding(self):
        source = '''
def f() -> int:
    param = 1
    local = 1
    through = 1
    declared = 1
    in_class = 1
    read = lambda: (param, local, through, declared, in_class)
    def by_param(param):
        def g():
            nonlocal param
            param = "changed"
    def by_local():
        local = 2
        def g():
            nonlocal local
            local = "changed"
    def passes_through():
        def g():
            nonlocal through
            through = "changed"
    def declares():
        nonlocal declared
        def g():
            nonlocal declared
            declared = "changed"
    def holds_class():
        class Holder:
            in_class = 3
            def method(self):
                nonlocal in_class
                in_class = "changed"
    return read()
'''
        compile(source, "<fixture>", "exec")
        rules, unit = self._rules(source)
        param, local, through, declared, in_class = unit.node.body[5].value.body.elts
        # the nonlocal of g names the x of the function between: f's own is not rebound
        self.assertEqual("int", self._type_name(rules, param))
        self.assertEqual("int", self._type_name(rules, local))
        # no function between binds the name: f's is rebound
        self.assertIsNone(self._type_name(rules, through))
        self.assertIsNone(self._type_name(rules, declared))
        # a class body is not an enclosing scope of its methods: the binding of Holder does not stop the nonlocal
        self.assertIsNone(self._type_name(rules, in_class))

    def _nested_functions(self, depth):
        lines = ["def f() -> int:", "    x = 1", "    read = lambda: x"]
        for level in range(depth):
            lines.append("    " * (level + 1) + f"def g{level}(p{level}):")
            lines.append("    " * (level + 2) + f"v{level} = p{level}")
        lines.append("    " * (depth + 1) + "pass")
        lines.append("    return read()")
        return "\n".join(lines) + "\n"

    def test_each_nested_function_is_analysed_once_for_its_nonlocal_declarations(self):
        import time
        import micronaut_typecheck
        original = micronaut_typecheck._escaping_nonlocals
        calls = []

        def counting(scope):
            calls.append(scope)
            return original(scope)

        micronaut_typecheck._escaping_nonlocals = counting
        try:
            source = self._nested_functions(8)
            compile(source, "<fixture>", "exec")
            rules, unit = self._rules(source)
            self.assertEqual("int", self._type_name(rules, unit.node.body[1].value.body))
            # once per nested function, not once per path through the nesting
            self.assertEqual(8, len(calls))
        finally:
            micronaut_typecheck._escaping_nonlocals = original
        started = time.monotonic()
        rules, unit = self._rules(self._nested_functions(25))
        self.assertEqual("int", self._type_name(rules, unit.node.body[1].value.body))
        self.assertLess(time.monotonic() - started, 30)

    def test_a_name_reassigned_with_other_type_arguments_has_unknown_ones_where_the_assignment_may_not_run(self):
        source = '''
def f(names: list[str], counts: list[int], more: list[str], cond: bool) -> None:
    same = names
    same = more
    for kept in same:
        pass
    replaced = names
    replaced = counts
    for replaced_element in replaced:
        pass
    walked = names
    made = [(walked := counts) for _ in []]
    for walked_element in walked:
        pass
    agreed = names
    made = [(agreed := more) for _ in []]
    for agreed_element in agreed:
        pass
    branched = names
    if cond:
        branched = counts
    for branched_element in branched:
        pass
    shorted = names
    cond and (shorted := counts)
    for shorted_element in shorted:
        pass
    looped = names
    for _ in names:
        for looped_element in looped:
            pass
        looped = counts
    tried = names
    try:
        tried = counts
    except ValueError:
        pass
    for tried_element in tried:
        pass
'''
        rules, unit = self._rules(source)
        body = unit.node.body
        # both a list[str]: the element type is kept
        self.assertEqual("str", self._element_name(rules, body[2]))
        # replaced in straight-line code: the new type, its type arguments included
        self.assertEqual("int", self._element_name(rules, body[5]))
        # a list[str] or a list[int] where the assignment may not run: a list of unknown elements
        self.assertIsNone(self._element_name(rules, body[8]))
        self.assertEqual("str", self._element_name(rules, body[11]))
        self.assertIsNone(self._element_name(rules, body[14]))
        self.assertIsNone(self._element_name(rules, body[17]))
        # a later iteration sees what the end of the previous one assigned
        self.assertIsNone(self._element_name(rules, body[19].body[0]))
        self.assertIsNone(self._element_name(rules, body[22]))

    def test_an_assignment_expression_a_comparison_chain_or_a_with_item_may_skip_merges(self):
        source = '''
def f(names: list[str], counts: list[int]) -> None:
    chained = names
    1 < 0 < len(chained := counts)
    for chained_element in chained:
        pass
    leading = names
    len(leading := counts) < 0 < len(names)
    for leading_element in leading:
        pass
    managed = names
    with suppress(ValueError), fail(), nullcontext(managed := counts):
        pass
    for managed_element in managed:
        pass
    entered = names
    with nullcontext(entered := counts), suppress(ValueError):
        pass
    for entered_element in entered:
        pass
    asserted = names
    assert names, (asserted := counts)
    for asserted_element in asserted:
        pass
'''
        rules, unit = self._rules(source)
        body = unit.node.body
        # a later comparison of a chain runs only when the ones before it hold
        self.assertIsNone(self._element_name(rules, body[2]))
        self.assertEqual("int", self._element_name(rules, body[5]))
        # an earlier context manager may suppress an exception a later item raises: the assignment may not have run
        self.assertIsNone(self._element_name(rules, body[8]))
        self.assertEqual("int", self._element_name(rules, body[11]))
        # the message of an assert runs only when the assertion fails
        self.assertIsNone(self._element_name(rules, body[14]))

    def _element_name(self, rules, loop):
        """The element type of the iterable of a for loop, as the checker typed it."""
        iterated = rules.node_types.get(id(loop.iter))
        if iterated is None or not iterated.args or iterated.args[0] is None:
            return None
        return iterated.args[0].name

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



