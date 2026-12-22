"""
Unit tests for micronaut_static.py, run inside GraalPy by PythonSourceUnitTest.
"""
import ast
import unittest

from micronaut_processor import MicronautAstVisitor
from micronaut_static import CompileScope, StaticPlanner, MODE_ALL, MODE_ANNOTATED, MODE_OFF
from micronaut_typecheck import TypeChecker

NAMES = ["io.micronaut.context.python.annotation.CompileStatic", "pyronaut.build.CompileStatic"]


class Callback:
    def apply(self, item):
        return item


class FakeAnnotation:
    """A Java annotation as the facts describe it, with no members."""

    def annotation(self):
        return True

    def validationConstraint(self):
        return False

    def interceptorBinding(self):
        return False


class FakeFacts:
    """
    The facts of a compilation without Java types: nothing is described but the annotation the
    processor adds to a dataclass, and a type fits itself.
    """

    def describe(self, name):
        return None

    def describeAnnotation(self, name):
        return FakeAnnotation() if name == "io.micronaut.core.annotation.Introspected" else None

    def isAssignable(self, source, target):
        supertypes = {
            "java.util.List": {"java.util.Collection", "java.lang.Iterable"},
            "java.util.Set": {"java.util.Collection", "java.lang.Iterable"},
            "java.util.Collection": {"java.lang.Iterable"},
            "java.lang.RuntimeException": {"java.lang.Exception", "java.lang.Throwable"},
            "java.lang.IllegalStateException": {"java.lang.RuntimeException", "java.lang.Exception", "java.lang.Throwable"},
            "java.lang.Exception": {"java.lang.Throwable"},
        }
        return source == target or target in supertypes.get(source, ())


def plan(source, mode, strict=False, path="module.py", facts=None):
    """The decisions by qualified name and the planner, for a source modelled without a Java context."""
    checker = TypeChecker("off", [])
    visitor = MicronautAstVisitor(Callback(), "pkg", path, None, None, source_path=path, source_text=source, type_checker=checker)
    visitor.visit(ast.parse(source))
    if facts is not None:
        from micronaut_typecheck import PythonClasses
        checker.facts = facts
        checker.python_classes = PythonClasses(checker)
    planner = StaticPlanner(mode, NAMES, strict)
    decisions = planner.plan(checker)
    return {decision.qualifiedName(): decision for decision in decisions}, planner


def _uncast(expression):
    """The expression under its casts."""
    while expression.getClass().getSimpleName() == "Cast":
        expression = expression.operand()
    return expression


def rules(decision):
    return [reason.rule() for reason in decision.reasons()]


CORPUS = '''
from abc import ABC, abstractmethod
from dataclasses import dataclass, field
from jakarta.inject import Singleton

ROLE = "user"
LIMIT = 20


@dataclass
class Form:
    name: str = ""
    count: int = 0
    tags: list[str] = field(default_factory=list)


@Singleton
class Finder:
    form: Form | None = None

    def named(self, flag: bool) -> str | None:
        return "x" if flag else None

    def pick(self, fallback: Form) -> Form:
        return self.form or fallback

    def role(self) -> str:
        return ROLE

    def limit(self, n: int) -> int:
        return n + LIMIT

    def form_of(self) -> Form:
        return Form(name="x")

    def form_count(self, form: Form) -> int:
        return Form(form.name, count=3).count

    def rename(self, form: Form, name: str) -> None:
        form.name = name

    def first_name(self, forms: list[Form]) -> str:
        return forms[0].name

    def unhinted(self, flag: bool):
        return "x" if flag else "y"

    def uses(self, flag: bool) -> str:
        return self.unhinted(flag)

    def maybe(self, flag: bool) -> str:
        if flag:
            token = "t"
            return token
        return "n"

    def merged(self, extra: dict[str, str]) -> dict[str, str]:
        return {"a": "b", **extra, "c": "d"}

    def view(self, name: str, count: int):
        return {"name": name, "count": count}

    def copied(self, values: list[str]) -> list[str]:
        return list(values)

    def counted(self, n: int) -> int | None:
        return n if n > 0 else None

    def listed(self) -> list:
        return self.mapped()

    def mapped(self) -> list[dict]:
        return [{"a": 1}]


class Mapper(ABC):
    @abstractmethod
    def to_thing(self, value: str) -> str:
        ...

    def described(self, value: str) -> str:
        """The docstring keeps the body a placeholder."""
        ...
'''


class CorpusFindingsTest(unittest.TestCase):
    """What running the compiler on real projects found: see the corpus closure plan."""

    def setUp(self):
        self.decisions, self.planner = plan(CORPUS, MODE_ALL, facts=FakeFacts())
        self.bodies = {body.methodName(): body for body in self.planner.bodies}

    def test_a_number_that_may_be_none_is_boxed(self):
        self.assertEqual("COMPILED", self.decisions["Finder.counted"].outcome().name(), rules(self.decisions["Finder.counted"]))
        self.assertEqual("java.lang.Integer", self.bodies["counted"].returnType())
        returned = list(self.bodies["counted"].body().statements())[0].value()
        self.assertEqual("Conditional", returned.getClass().getSimpleName())
        self.assertEqual("java.lang.Integer", returned.type())

    def test_a_union_with_none_returns_its_member(self):
        self.assertEqual("COMPILED", self.decisions["Finder.named"].outcome().name(), rules(self.decisions["Finder.named"]))
        self.assertEqual("java.lang.String", self.bodies["named"].returnType())

    def test_an_abstract_method_is_not_a_candidate(self):
        for name in ("to_thing", "described"):
            decision = self.decisions[f"Mapper.{name}"]
            self.assertEqual("NOT_CANDIDATE", decision.outcome().name(), name)
            self.assertEqual(["abstract-method"], rules(decision), name)

    def _compiled(self, name):
        decision = self.decisions[f"Finder.{name}"]
        self.assertEqual("COMPILED", decision.outcome().name(), [(r.rule(), r.message()) for r in decision.reasons()])
        return self.bodies[name]

    def _returned(self, name):
        return list(self._compiled(name).body().statements())[-1].value()

    def test_a_module_constant_is_inlined(self):
        returned = self._returned("role")
        self.assertEqual("Const", returned.getClass().getSimpleName())
        self.assertEqual("user", returned.value())
        returned = _uncast(self._returned("limit"))
        self.assertEqual("Binary", returned.getClass().getSimpleName())
        self.assertEqual(20, returned.right().value())

    def test_a_construction_by_keyword_fills_the_defaults(self):
        returned = self._returned("form_of")
        self.assertEqual("NewJava", returned.getClass().getSimpleName())
        self.assertEqual(["java.lang.String", "int", "java.util.List<java.lang.String>"], list(returned.parameterTypes()))
        arguments = list(returned.arguments())
        self.assertEqual("x", arguments[0].value())
        self.assertEqual(0, _uncast(arguments[1]).value())
        self.assertEqual("Helper", arguments[2].getClass().getSimpleName())
        self.assertEqual("list", arguments[2].name())
        construction = _uncast(self._returned("form_count")).receiver()
        self.assertEqual("NewJava", construction.getClass().getSimpleName())
        self.assertEqual(3, _uncast(list(construction.arguments())[1]).value())

    def test_an_attribute_of_an_object_of_the_compilation_is_assigned_through_its_setter(self):
        statement = list(self._compiled("rename").body().statements())[0]
        self.assertEqual("Eval", statement.getClass().getSimpleName())
        call = statement.expression()
        self.assertEqual("InvokeJava", call.getClass().getSimpleName())
        self.assertEqual("setName", call.name())
        self.assertEqual(["java.lang.String"], list(call.parameterTypes()))

    def test_an_attribute_of_an_element_of_the_compilation_is_read_through_its_accessor(self):
        returned = _uncast(self._returned("first_name"))
        self.assertEqual("InvokeJava", returned.getClass().getSimpleName())
        self.assertEqual("getName", returned.name())
        self.assertEqual("Cast", returned.receiver().getClass().getSimpleName())  # the element, cast from the Object the list holds

    def test_or_on_an_attribute_of_an_object_yields_the_fallback_when_none(self):
        returned = self._returned("pick")
        self.assertEqual("Conditional", returned.getClass().getSimpleName())
        self.assertEqual("Compare", returned.test().getClass().getSimpleName())

    def test_an_unhinted_return_compiles_as_object(self):
        self.assertEqual("java.lang.Object", self._compiled("unhinted").returnType())

    def test_a_collection_of_another_element_type_is_cast_through_the_raw_type(self):
        # listed() -> list returns mapped() -> list[dict]: the sibling's List<Map<Object,Object>> reaches the raw List through a cast
        self.assertEqual("COMPILED", self.decisions["Finder.listed"].outcome().name(), rules(self.decisions["Finder.listed"]))
        self.assertEqual("java.util.List<java.lang.Object>", self.bodies["listed"].returnType())
        returned = list(self.bodies["listed"].body().statements())[0].value()
        self.assertEqual("Cast", returned.getClass().getSimpleName())
        self.assertEqual("java.util.List<java.lang.Object>", returned.type())
        self.assertEqual("java.util.List<java.util.Map<java.lang.Object,java.lang.Object>>", returned.operand().type())

    def test_a_caller_of_an_unhinted_sibling_learns_the_type_its_body_returns(self):
        returned = self._returned("uses")
        self.assertEqual("Cast", returned.getClass().getSimpleName())
        self.assertEqual("java.lang.String", returned.type())
        self.assertEqual("java.lang.Object", returned.operand().type())

    def test_a_dict_unpacking_builds_the_map_in_order(self):
        returned = self._returned("merged")
        self.assertEqual("Helper", returned.getClass().getSimpleName())
        self.assertEqual("put", returned.name())
        self.assertEqual("putAll", list(returned.arguments())[0].name())
        self.assertEqual("map", list(list(returned.arguments())[0].arguments())[0].name())
        self.assertEqual("java.util.Map<java.lang.String,java.lang.String>", returned.type())

    def test_a_literal_of_mixed_values_holds_objects(self):
        body = self._compiled("view")
        self.assertEqual("java.lang.Object", body.returnType())
        returned = self._returned("view")
        self.assertEqual("java.util.Map<java.lang.String,java.lang.Object>", returned.type())

    def test_list_of_a_collection_copies_it(self):
        returned = self._returned("copied")
        self.assertEqual("Helper", returned.getClass().getSimpleName())
        self.assertEqual("copyOfList", returned.name())
        self.assertEqual("java.util.List<java.lang.String>", returned.type())

    def test_a_local_read_inside_its_branch_only_is_declared_there(self):
        body = self._compiled("maybe")
        statements = list(body.body().statements())
        self.assertEqual("If", statements[0].getClass().getSimpleName())
        self.assertEqual("Local", list(statements[0].then().statements())[0].getClass().getSimpleName())


MODULE = '''
from jakarta.inject import Singleton

RATE = 2


def twice_of(n: int) -> int:
    return n * RATE


def _private(n: int) -> int:
    return n + 1


def unhinted(n: int):
    return n + 1


def chained(n: int) -> int:
    return twice_of(_private(n))


def evens(values: list[int]) -> list[int]:
    return [v * 2 for v in values if v % 2 == 0]


def lengths(forms: list[str]) -> dict[str, int]:
    return {f: len(f) for f in forms}


def has_long(forms: list[str]) -> bool:
    return any(len(f) > 3 for f in forms)


def all_short(forms: list[str]) -> bool:
    return all(len(f) <= 3 for f in forms)


def inner_only(rows: list[str]) -> list[int]:
    return [len(row) for row in rows]


def nested(rows: list[str]) -> list[int]:
    return [total * 2 for total in [len(row) for row in rows]]


def broken(n: int) -> int:
    return recursive(n)


def recursive(n: int) -> int:
    return broken(n)


def guarded(values: list[int], n: int) -> int:
    while any(v > n for v in values):
        n += 1
    return n


def after_call(values: list[int]) -> int:
    return twice_of(1) + len([v for v in values])


@Singleton
class Service:
    def total(self, n: int) -> int:
        return twice_of(n) + Service.twice(n) + self.twice(n)

    @staticmethod
    def twice(n: int) -> int:
        return n * 2

    @classmethod
    def make(cls, n: int) -> int:
        return n
'''


class ModuleFunctionTest(unittest.TestCase):
    """Plain module-level functions and static methods compile into static methods of the generated classes."""

    def setUp(self):
        self.decisions, self.planner = plan(MODULE, MODE_ALL, facts=FakeFacts())
        self.bodies = {body.methodName(): body for body in self.planner.bodies}

    def _compiled(self, name):
        decision = self.decisions[name]
        self.assertEqual("COMPILED", decision.outcome().name(), [(r.rule(), r.message()) for r in decision.reasons()])
        return self.bodies[name.rsplit(".", 1)[-1]]

    def _returned(self, name):
        return list(self._compiled(name).body().statements())[-1].value()

    def test_a_plain_function_is_a_static_method_of_the_module_class(self):
        body = self._compiled("twice_of")
        self.assertTrue(body.staticMethod())
        self.assertTrue(body.moduleLevel())
        self.assertEqual("pkg.Module", body.className())
        self.assertEqual(["int"], list(body.parameterTypes()))
        # the module's script models its constant but generates no class: the compiled functions give it one
        self.assertEqual(["Module"], [script.javaSimpleName() for script in self.planner.scripts])

    def test_a_module_without_a_generated_class_gets_one_for_its_compiled_functions(self):
        decisions, planner = plan("def lone(n: int) -> int:\n    return n + 1\n", MODE_ALL, facts=FakeFacts(), path="lone.py")
        self.assertEqual("COMPILED", decisions["lone"].outcome().name(), rules(decisions["lone"]))
        self.assertEqual("pkg.Lone", planner.bodies[0].className())
        self.assertEqual(["Lone"], [script.javaSimpleName() for script in planner.scripts])
        self.assertEqual("pkg", planner.scripts[0].packageName())

    def test_a_call_of_a_module_function_is_a_static_java_call(self):
        returned = _uncast(self._returned("chained"))
        self.assertEqual("InvokeJava", returned.getClass().getSimpleName())
        self.assertIsNone(returned.receiver())
        self.assertEqual("pkg.Module", returned.owner())
        self.assertEqual("twice_of", returned.name())
        self.assertEqual("int", returned.type())
        inner = _uncast(list(returned.arguments())[0])
        self.assertEqual("_private", inner.name())
        self.assertEqual("java.lang.Object", self._compiled("unhinted").returnType())

    def test_a_cycle_of_module_function_calls_is_refused(self):
        outcomes = {name: self.decisions[name].outcome().name() for name in ("broken", "recursive")}
        self.assertIn("SKIPPED", outcomes.values())
        skipped = [self.decisions[name] for name in ("broken", "recursive") if self.decisions[name].outcome().name() == "SKIPPED"]
        self.assertEqual(["dynamic-call"], rules(skipped[0]))

    def test_static_methods_compile_and_are_called_statically(self):
        twice = self._compiled("Service.twice")
        self.assertTrue(twice.staticMethod())
        self.assertFalse(twice.moduleLevel())
        self.assertEqual("NOT_CANDIDATE", self.decisions["Service.make"].outcome().name())
        self.assertEqual(["static-method"], rules(self.decisions["Service.make"]))
        returned = _uncast(self._returned("Service.total"))
        calls = [_uncast(returned.left().left()), _uncast(returned.left().right()), _uncast(returned.right())]
        self.assertEqual(["twice_of", "twice", "twice"], [call.name() for call in calls])
        self.assertEqual(["pkg.Module", "pkg.Service", "pkg.Service"], [call.owner() for call in calls])
        self.assertTrue(all(call.receiver() is None for call in calls))

    def test_a_list_comprehension_is_a_loop_filling_a_local_declared_before(self):
        body = self._compiled("evens")
        statements = list(body.body().statements())
        self.assertEqual(["Local", "ForEach", "Return"], [statement.getClass().getSimpleName() for statement in statements[-3:]])
        self.assertEqual("java.util.List<long>", statements[-3].type())
        self.assertEqual("list", statements[-3].value().name())
        loop = statements[-2]
        self.assertEqual("v", loop.variable())
        branch = list(loop.body().statements())[0]
        self.assertEqual("If", branch.getClass().getSimpleName())
        append = list(branch.then().statements())[0].expression()
        self.assertEqual("append", append.name())
        self.assertEqual("LocalRef", _uncast(statements[-1].value()).getClass().getSimpleName())

    def test_each_statement_carries_the_python_line_it_is_lowered_from(self):
        # the generated Java maps its lines to them, so stack traces show the Python line
        line = MODULE.splitlines().index("    return [v * 2 for v in values if v % 2 == 0]") + 1
        body = self._compiled("evens").body()
        statements = list(body.statements())
        self.assertEqual(len(statements), len(list(body.lines())))
        # the loop the comprehension is hoisted into belongs to the statement it is part of
        self.assertEqual([line] * 3, list(body.lines())[-3:])
        self.assertEqual([line], list(statements[-2].body().lines()))
        twice_of = MODULE.splitlines().index("    return n * RATE") + 1
        self.assertEqual([twice_of], list(self._compiled("twice_of").body().lines()))

    def test_dict_comprehensions_and_any_and_all_lower_alike(self):
        statements = list(self._compiled("lengths").body().statements())
        self.assertEqual("java.util.Map<java.lang.String,long>", statements[-3].type())
        self.assertEqual("setItem", list(list(statements[-2].body().statements())[0].expression().arguments() and [list(statements[-2].body().statements())[0].expression()])[0].name())
        for name, initial in (("has_long", False), ("all_short", True)):
            statements = list(self._compiled(name).body().statements())
            self.assertEqual("boolean", statements[-3].type())
            self.assertEqual(initial, statements[-3].value().value())
            loop = statements[-2]
            self.assertTrue(loop.hasBreak())
        self._compiled("inner_only")
        statements = list(self._compiled("nested").body().statements())
        # the inner comprehension, the outer loop's iterable, is hoisted before the outer one
        self.assertEqual(["Local", "ForEach", "Local", "ForEach", "Return"], [statement.getClass().getSimpleName() for statement in statements[-5:]])

    def test_a_comprehension_in_a_repeated_or_reordered_position_is_refused(self):
        for name in ("guarded", "after_call"):
            self.assertEqual("SKIPPED", self.decisions[name].outcome().name(), name)
            self.assertEqual(["unsupported-expression"], rules(self.decisions[name]), name)


BINDINGS = '''
from jakarta.inject import Singleton
from micronaut.context.python.annotation import CompileStatic

RATE = 2
STABLE = 3
TWICE = 1
TWICE = 2
if True:
    BRANCHED = 1


def bump(rate: int) -> None:
    global RATE
    RATE = rate


def rated(n: int) -> int:
    return n * RATE


def stable(n: int) -> int:
    return n * STABLE


def twiced(n: int) -> int:
    return n * TWICE


def branched(n: int) -> int:
    return n * BRANCHED


def helper(n: int) -> int:
    return n + 1


def dup(n: int) -> int:
    return n + 1


def dup(n: int) -> int:
    return n + 2


def wrap(fn):
    return fn


@wrap
def wrapped(n: int) -> int:
    return n


@CompileStatic
def switched(n: int) -> int:
    return n


def later(n: int) -> int:
    return n


later = wrap(later)


def rebound_global(n: int) -> int:
    return n


def rebind() -> None:
    global rebound_global
    rebound_global = wrap(rebound_global)


def len(value: str) -> int:
    return 42


def summed(values: list[int]) -> int:
    return 7


def calls_dup(n: int) -> int:
    return dup(n)


def calls_wrapped(n: int) -> int:
    return wrapped(n)


def calls_switched(n: int) -> int:
    return switched(n)


def calls_later(n: int) -> int:
    return later(n)


def calls_rebound_global(n: int) -> int:
    return rebound_global(n)


def calls_len(value: str) -> int:
    return len(value)


def apply(helper: "Scaler", n: int) -> int:
    return helper(n)


def assigned_later(n: int) -> int:
    result = helper(n)
    helper = 5
    return result + helper


def via_summed(values: list[int]) -> int:
    return summed([v * 2 for v in values])


def subscripted(d: dict[str, int], k: str, values: list[int]) -> int:
    return d[k] + summed([v for v in values])


def leading(n: int, values: list[int]) -> int:
    return n + summed([v for v in values])


def asserted(values: list[int]) -> None:
    assert values, ",".join([str(v) for v in values])


class Scaler:
    def run(self, n: int) -> int:
        return self.scale(n)

    @staticmethod
    def scale(n: int) -> int:
        return n * 3


class Quad(Scaler):
    @staticmethod
    def scale(n: int) -> int:
        return n * 4


class Lone:
    def run(self, n: int) -> int:
        return self.scale(n)

    @staticmethod
    def scale(n: int) -> int:
        return n * 3
'''


class SwitchDescription:
    """What the planner asks of the description of the CompileStatic switch: an annotation of no executable kind."""

    def annotation(self):
        return True

    def interceptorBinding(self):
        return False

    def validationConstraint(self):
        return False

    def executable(self):
        return False

    def introduction(self):
        return False


class SwitchFacts(FakeFacts):
    """Facts describing the CompileStatic switch, which leaves a module-level function a static method."""

    def describeAnnotation(self, name):
        return SwitchDescription() if name in NAMES else None


class ModuleBindingTest(unittest.TestCase):
    """A module-level name is bound at compile time only when nothing can rebind it while the program runs."""

    @classmethod
    def setUpClass(cls):
        cls.decisions, cls.planner = plan(BINDINGS, MODE_ALL, facts=SwitchFacts())
        cls.bodies = {body.methodName(): body for body in cls.planner.bodies}

    def _decided(self, name):
        decision = self.decisions[name]
        return decision.outcome().name(), rules(decision), [reason.message() for reason in decision.reasons()]

    def _returned(self, name):
        outcome, found, messages = self._decided(name)
        self.assertEqual("COMPILED", outcome, (found, messages))
        return _uncast(list(self.bodies[name.rsplit(".", 1)[-1]].body().statements())[-1].value())

    def test_a_module_global_rebound_anywhere_is_not_inlined(self):
        for name, constant in (("rated", "RATE"), ("twiced", "TWICE")):
            outcome, found, messages = self._decided(name)
            self.assertEqual("SKIPPED", outcome, name)
            self.assertEqual(["unknown-type"], found, name)
            self.assertIn(f"the module global [{constant}] may be rebound", messages[0])
        self.assertEqual(("SKIPPED", ["unknown-type"]), self._decided("branched")[:2])  # assigned in a compound statement: no constant
        returned = self._returned("stable")
        self.assertEqual(3, _uncast(returned.right()).value())  # bound once and never declared global: inlined

    def test_a_module_function_that_may_be_rebound_is_not_called_statically(self):
        for name, callee, why in (("calls_dup", "dup", "may be rebound"), ("calls_later", "later", "may be rebound"),
                                  ("calls_rebound_global", "rebound_global", "may be rebound"), ("calls_wrapped", "wrapped", "has a decorator")):
            outcome, found, messages = self._decided(name)
            self.assertEqual("SKIPPED", outcome, name)
            self.assertEqual(["dynamic-call"], found, name)
            self.assertIn(f"the module-level function [{callee}] {why}", messages[0])
        # the CompileStatic switch does not wrap the function
        self.assertEqual("switched", self._returned("calls_switched").name())

    def test_a_function_defined_twice_is_not_compiled(self):
        outcome, found, messages = self._decided("dup")
        self.assertNotEqual("COMPILED", outcome)
        self.assertIn("unsupported-statement", found)

    def test_a_module_function_hides_the_builtin_of_its_name(self):
        returned = self._returned("calls_len")
        self.assertEqual("InvokeJava", returned.getClass().getSimpleName())
        self.assertEqual(("pkg.Module", "len"), (returned.owner(), returned.name()))

    def test_a_parameter_or_local_hides_the_module_function_of_its_name(self):
        for name in ("apply", "assigned_later"):
            outcome, found, messages = self._decided(name)
            # Python calls the parameter, or raises for the local read before it is assigned
            self.assertEqual(("SKIPPED", ["dynamic-call"], ["the call resolves to no Java method or constructor"]), (outcome, found, messages), name)

    def test_a_comprehension_argument_is_hoisted_once(self):
        kinds = [statement.getClass().getSimpleName() for statement in self.bodies["via_summed"].body().statements()]
        self.assertEqual(1, kinds.count("ForEach"), kinds)
        self.assertEqual(["Local", "ForEach", "Return"], kinds[-3:])

    def test_a_comprehension_after_an_evaluation_that_may_raise_is_refused(self):
        outcome, found, messages = self._decided("subscripted")
        self.assertEqual(("SKIPPED", ["unsupported-expression"]), (outcome, found))
        self.assertIn("a comprehension after an evaluation of the same statement", messages[0])
        self.assertEqual("COMPILED", self._decided("leading")[0], self._decided("leading"))  # after a name: nothing runs first

    def test_a_comprehension_in_an_assertion_message_is_refused(self):
        outcome, found, messages = self._decided("asserted")
        self.assertEqual(("SKIPPED", ["unsupported-expression"]), (outcome, found))
        self.assertIn("evaluated lazily or repeatedly", messages[0])

    def test_a_static_method_on_self_a_subclass_overrides_is_refused(self):
        outcome, found, messages = self._decided("Scaler.run")
        self.assertEqual(("SKIPPED", ["sibling-call"]), (outcome, found))
        self.assertIn("a subclass of the compilation may override it", messages[0])
        returned = self._returned("Lone.run")
        self.assertEqual(("pkg.Lone", "scale"), (returned.owner(), returned.name()))
        self.assertIsNone(returned.receiver())


class ImportedBindingTest(unittest.TestCase):
    """A constant imported from another module is inlined only when that module binds it once and for good."""

    def test_an_imported_constant_is_inlined_only_when_its_module_never_rebinds_it(self):
        import os
        import tempfile
        with tempfile.TemporaryDirectory() as source_root:
            os.makedirs(os.path.join(source_root, "pkg"))
            with open(os.path.join(source_root, "pkg", "consts.py"), "w") as handle:
                handle.write("LIMIT = 3\nRATE = 1\nRATE = 2\n")
            source = ("from .consts import LIMIT, RATE\n\n\n"
                      "def limited(n: int) -> int:\n    return n * LIMIT\n\n\n"
                      "def rated(n: int) -> int:\n    return n * RATE\n")
            path = os.path.join(source_root, "pkg", "module.py")
            checker = TypeChecker("off", [])
            visitor = MicronautAstVisitor(Callback(), "pkg", "module.py", None, source_root, source_path=path, source_text=source, type_checker=checker)
            visitor.visit(ast.parse(source))
            from micronaut_typecheck import PythonClasses
            checker.facts = FakeFacts()
            checker.python_classes = PythonClasses(checker)
            planner = StaticPlanner(MODE_ALL, NAMES)
            decisions = {decision.qualifiedName(): decision for decision in planner.plan(checker)}
        self.assertEqual("COMPILED", decisions["limited"].outcome().name(), rules(decisions["limited"]))
        self.assertEqual("SKIPPED", decisions["rated"].outcome().name())
        self.assertEqual(["unknown-type"], rules(decisions["rated"]))


class OuterReadTest(unittest.TestCase):
    """Whether a statement reads a local: a comprehension or lambda binding the name still evaluates its first iterable or its defaults outside."""

    def test_reads_outside_the_scope_of_a_comprehension_or_lambda(self):
        from micronaut_lowering import _reads
        for source, expected in (("x = [c for c in c]", True), ("x = [c for c in d]", False),
                                 ("x = [c for d in e for c in d]", False), ("x = [c for d in c for c in d]", True),
                                 ("f = lambda c=c: c", True), ("f = lambda c: c", False), ("f = lambda *, c=c: c", True)):
            self.assertEqual(expected, _reads("c", ast.parse(source).body), source)


SOURCE = '''
from micronaut.context.python.annotation import CompileStatic
from pyronaut.build import CompileStatic as BuildCompileStatic
from jakarta.inject import Singleton


@Singleton
class Plain:
    def __init__(self, rate: float):
        self.rate = rate

    def total(self, quantity: int, unit_price: float) -> float:
        return quantity * unit_price * self.rate

    @property
    def doubled(self) -> float:
        return self.rate * 2

    async def fetch(self, key: str) -> str:
        return key

    def items(self, count: int):
        for index in range(count):
            yield index

    def describe(self, *names: str, **options) -> str:
        return ",".join(names)

    def untyped(self, payload) -> str:
        return str(payload)

    def keyword_only(self, *, strict: bool) -> bool:
        return strict

    def unhinted_return(self, value: int):
        return value + 1

    def dynamic(self, values: list) -> int:
        with open("x") as handle:
            pass
        squares = [value * value for value in values]
        return len(squares)

    def new(self) -> str:
        return "new"

    def priced(self, default: int) -> int:
        return default


@Singleton
@CompileStatic(False)
class Legacy:
    def run(self, value: int) -> int:
        return value

    @CompileStatic
    def fast(self, value: int) -> int:
        return value

    @CompileStatic
    def slow(self, *values: int) -> int:
        return len(values)


@BuildCompileStatic
class Aliased:
    def run(self, value: int) -> int:
        return value

    def __init__(self, value: int):
        self.value = value

    def loop(self, values: list) -> int:
        total = 0
        for value in values:
            total += value
        else:
            total = -1
        return total


def helper(value: int) -> int:
    return value
'''


class ScopeTest(unittest.TestCase):
    def test_the_nearest_switch_wins_and_the_mode_is_the_default(self):
        decisions, _ = plan(SOURCE, MODE_ALL)
        self.assertEqual("CANDIDATE", decisions["Plain.total"].outcome().name())
        self.assertEqual("MODE", decisions["Plain.total"].scope().name())
        self.assertEqual("EXCLUDED", decisions["Legacy.run"].outcome().name())
        self.assertEqual("CLASS", decisions["Legacy.run"].scope().name())
        self.assertEqual("CANDIDATE", decisions["Legacy.fast"].outcome().name())
        self.assertEqual("FUNCTION", decisions["Legacy.fast"].scope().name())
        self.assertEqual("CANDIDATE", decisions["Aliased.run"].outcome().name())
        self.assertEqual("CLASS", decisions["Aliased.run"].scope().name())

    def test_mode_annotated_compiles_the_switched_scopes_only(self):
        decisions, _ = plan(SOURCE, MODE_ANNOTATED)
        self.assertEqual("EXCLUDED", decisions["Plain.total"].outcome().name())
        self.assertEqual("MODE", decisions["Plain.total"].scope().name())
        self.assertEqual("CANDIDATE", decisions["Legacy.fast"].outcome().name())
        self.assertEqual("CANDIDATE", decisions["Aliased.run"].outcome().name())

    def test_mode_off_still_honours_an_explicit_switch(self):
        decisions, _ = plan(SOURCE, MODE_OFF)
        self.assertEqual("EXCLUDED", decisions["Plain.total"].outcome().name())
        self.assertEqual("CANDIDATE", decisions["Legacy.fast"].outcome().name())

    def test_a_module_level_switch_applies_to_the_whole_module(self):
        source = '''
from micronaut.context.python.annotation import CompileStatic
from jakarta.inject import Singleton

CompileStatic(False)

@Singleton
class Service:
    def run(self, value: int) -> int:
        return value

    @CompileStatic
    def fast(self, value: int) -> int:
        return value
'''
        decisions, _ = plan(source, MODE_ALL)
        self.assertEqual("EXCLUDED", decisions["Service.run"].outcome().name())
        self.assertEqual("MODULE", decisions["Service.run"].scope().name())
        self.assertEqual("CANDIDATE", decisions["Service.fast"].outcome().name())

    def test_unknown_modes_are_rejected(self):
        with self.assertRaises(ValueError):
            CompileScope("fast", NAMES)

    def test_type_checking_and_static_compilation_share_one_scope_resolver(self):
        from micronaut_typecheck import ScopeResolver, TypeCheckScope, MODE_ERROR as CHECK_ERROR, MODE_OFF as CHECK_OFF, MODE_WARN as CHECK_WARN
        checked = ["io.micronaut.context.python.annotation.TypeChecked"]
        planner = StaticPlanner(MODE_ALL, NAMES)
        checker = TypeChecker(CHECK_WARN, checked)
        self.assertIs(ScopeResolver, type(planner.scope))
        self.assertIs(ScopeResolver, type(checker.scope))
        self.assertIs(ScopeResolver, type(CompileScope(MODE_OFF, NAMES)))
        self.assertIs(ScopeResolver, type(TypeCheckScope(CHECK_OFF, checked)))

        class Decorator:
            def __init__(self, name, value=None):
                self._name = name
                self._value = value

            def annotationName(self):
                return self._name

            def members(self):
                return {} if self._value is None else {"value": self._value}

        # the same declarations resolve through the same rules: the nearest switch wins
        def switched(names, value=None):
            return [Decorator(name, value) for name in names]

        for mode, expected in ((MODE_ALL, (True, "MODE")), (MODE_ANNOTATED, (False, "MODE")), (MODE_OFF, (False, "MODE"))):
            self.assertEqual(expected, CompileScope(mode, NAMES).resolve([], None, []))
        self.assertEqual((False, "MODULE"), CompileScope(MODE_ALL, NAMES).resolve(switched(NAMES[:1], "false"), None, []))
        self.assertEqual((True, "CLASS"), CompileScope(MODE_OFF, NAMES).resolve(switched(NAMES[:1], False), switched(NAMES[1:]), []))
        self.assertEqual((False, "FUNCTION"), CompileScope(MODE_OFF, NAMES).resolve([], switched(NAMES[:1]), switched(NAMES[:1], False)))
        for mode, expected in ((CHECK_OFF, (None, "MODE")), (CHECK_WARN, (CHECK_WARN, "MODE")), (CHECK_ERROR, (CHECK_ERROR, "MODE"))):
            self.assertEqual(expected, TypeCheckScope(mode, checked).resolve([], None, []))
        self.assertEqual((None, "MODULE"), TypeCheckScope(CHECK_WARN, checked).resolve(switched(checked, "False"), None, []))
        self.assertEqual((CHECK_ERROR, "CLASS"), TypeCheckScope(CHECK_OFF, checked).resolve(switched(checked, False), switched(checked), []))
        self.assertEqual((None, "FUNCTION"), TypeCheckScope(CHECK_OFF, checked).resolve([], switched(checked), switched(checked, 0)))
        # a switch of the other feature is no switch
        self.assertEqual((True, "MODE"), CompileScope(MODE_ALL, NAMES).resolve(switched(checked, False), None, []))


NESTED_CLASSES = '''
from micronaut.context.python.annotation import CompileStatic


@CompileStatic(False)
class Legacy:
    def run(self, value: int) -> int:
        return value

    class Inner:
        def m(self, value: int) -> int:
            return value

        @CompileStatic
        def fast(self, value: int) -> int:
            return value

        @CompileStatic
        class Switched:
            def deep(self, value: int) -> int:
                return value


@CompileStatic
class Opted:
    class Inner:
        def m(self, value: int) -> int:
            return value

        @CompileStatic(False)
        class Excluded:
            def deep(self, value: int) -> int:
                return value


class Plain:
    class Inner:
        def m(self, value: int) -> int:
            return value
'''


class NestedClassCompileScopeTest(unittest.TestCase):
    """A nested class takes the CompileStatic switch of the class around it, as it takes its TypeChecked switch."""

    def outcomes(self, mode):
        decisions, _ = plan(NESTED_CLASSES, mode)
        return {name.replace("$", "."): (decision.outcome().name(), decision.scope().name()) for name, decision in decisions.items()}

    def test_an_outer_switch_off_excludes_the_nested_classes_under_mode_all(self):
        outcomes = self.outcomes(MODE_ALL)
        self.assertEqual(("EXCLUDED", "CLASS"), outcomes["Legacy.run"])
        self.assertEqual(("EXCLUDED", "CLASS"), outcomes["Legacy.Inner.m"])
        self.assertEqual(("CANDIDATE", "FUNCTION"), outcomes["Legacy.Inner.fast"])
        self.assertEqual(("CANDIDATE", "MODE"), outcomes["Plain.Inner.m"])

    def test_an_outer_switch_on_compiles_the_nested_classes_under_modes_annotated_and_off(self):
        for mode in (MODE_ANNOTATED, MODE_OFF):
            outcomes = self.outcomes(mode)
            self.assertEqual(("CANDIDATE", "CLASS"), outcomes["Opted.Inner.m"], mode)
            self.assertEqual(("EXCLUDED", "MODE"), outcomes["Plain.Inner.m"], mode)

    def test_a_nested_class_switch_overrides_the_outer_one(self):
        for mode in (MODE_ALL, MODE_ANNOTATED, MODE_OFF):
            outcomes = self.outcomes(mode)
            self.assertEqual(("CANDIDATE", "CLASS"), outcomes["Legacy.Inner.Switched.deep"], mode)
            self.assertEqual(("EXCLUDED", "CLASS"), outcomes["Opted.Inner.Excluded.deep"], mode)

    def test_the_planner_and_the_checker_resolve_the_same_classes_alike(self):
        from micronaut_typecheck import MODE_WARN as CHECK_WARN
        checker = TypeChecker(CHECK_WARN, NAMES)  # the CompileStatic names, so both read the same switches
        visitor = MicronautAstVisitor(Callback(), "pkg", "module.py", None, None, source_path="module.py", source_text=NESTED_CLASSES, type_checker=checker)
        visitor.visit(ast.parse(NESTED_CLASSES))
        checked = {unit.qualified_name: unit.severity is not None for unit in checker.units() if unit.function_def is not None}
        compiled = {name: outcome == "CANDIDATE" for name, (outcome, _) in self.outcomes(MODE_ALL).items()}
        self.assertEqual(checked, compiled)


class ClassificationTest(unittest.TestCase):
    def test_functions_that_can_never_be_compiled_are_not_candidates(self):
        decisions, _ = plan(SOURCE, MODE_ALL)
        self.assertEqual("NOT_CANDIDATE", decisions["Plain.__init__"].outcome().name())
        self.assertEqual(["special-method"], rules(decisions["Plain.__init__"]))
        self.assertNotIn("Plain.doubled", decisions)  # a property is not a function of the model
        self.assertEqual(["async-function"], rules(decisions["Plain.fetch"]))
        self.assertEqual(["generator-function"], rules(decisions["Plain.items"]))
        # a plain module-level function is a candidate: a static method of the module's generated class
        self.assertEqual("CANDIDATE", decisions["helper"].outcome().name())

    def test_signatures_without_a_java_layout_are_skipped_with_every_reason(self):
        decisions, _ = plan(SOURCE, MODE_ALL)
        self.assertEqual("SKIPPED", decisions["Plain.describe"].outcome().name())
        self.assertEqual(["varargs-signature", "varargs-signature"], rules(decisions["Plain.describe"]))
        self.assertEqual(["unhinted-parameter"], rules(decisions["Plain.untyped"]))
        self.assertEqual(["varargs-signature"], rules(decisions["Plain.keyword_only"]))
        # an unhinted return is the Object the stub declares: no longer a reason
        self.assertNotIn("unhinted-return", rules(decisions["Plain.unhinted_return"]))
        self.assertEqual(["java-reserved-name"], rules(decisions["Plain.new"]))
        self.assertEqual(["java-reserved-name"], rules(decisions["Plain.priced"]))

    def test_unsupported_statements_and_expressions_are_each_a_reason(self):
        decisions, _ = plan(SOURCE, MODE_ALL)
        decision = decisions["Plain.dynamic"]
        self.assertEqual("SKIPPED", decision.outcome().name())
        self.assertEqual(["unsupported-statement"], rules(decision))
        messages = [reason.message() for reason in decision.reasons()]
        self.assertEqual("a with statement has no static lowering", messages[0])
        self.assertEqual(39, decision.reasons()[0].span().line())
        self.assertEqual(["unsupported-statement"], rules(decisions["Aliased.loop"]))
        self.assertEqual("the else clause of a loop has no static lowering", decisions["Aliased.loop"].reasons()[0].message())

    def test_ineligible_classes_rule_out_their_functions(self):
        source = '''
from enum import Enum
from typing import Protocol
from micronaut.context.python.scope import ContextPooled

class Colour(Enum):
    RED = 1

    def label(self) -> str:
        return "red"

class Greeter(Protocol):
    def greet(self, name: str) -> str: ...

@ContextPooled
class Pooled:
    def run(self, value: int) -> int:
        return value

class Slotted:
    __slots__ = ("value",)

    def run(self, value: int) -> int:
        return value

class Dynamic:
    def __getattr__(self, name):
        return name

    def run(self, value: int) -> int:
        return value
'''
        decisions, _ = plan(source, MODE_ALL)
        for name in ("Colour.label", "Greeter.greet", "Pooled.run", "Slotted.run", "Dynamic.run"):
            self.assertEqual("NOT_CANDIDATE", decisions[name].outcome().name(), name)
            self.assertEqual(["class-not-eligible"], rules(decisions[name]), name)

    def test_the_statement_count_is_recorded(self):
        decisions, _ = plan(SOURCE, MODE_ALL)
        self.assertEqual(1, decisions["Plain.total"].stats().statements())
        self.assertEqual(3, decisions["Plain.dynamic"].stats().statements())


class WarningTest(unittest.TestCase):
    def test_an_explicit_switch_that_cannot_be_honoured_is_a_warning(self):
        _, planner = plan(SOURCE, MODE_ANNOTATED)
        messages = [diagnostic.message() for diagnostic in planner.diagnostics]
        self.assertEqual(2, len(messages), messages)
        self.assertTrue(messages[0].startswith("[Legacy.slow] cannot be compiled statically: [varargs-signature] parameter [*values]"), messages[0])
        self.assertTrue(messages[1].startswith("[Aliased.loop] cannot be compiled statically: [unsupported-statement]"), messages[1])
        self.assertTrue(all(diagnostic.kind().name() == "WARNING" for diagnostic in planner.diagnostics))
        # the constructor of the switched class is not a candidate, which is not worth a warning

    def test_strict_planning_reports_errors_and_mode_all_stays_quiet_for_classes(self):
        _, planner = plan(SOURCE, MODE_ANNOTATED, strict=True)
        self.assertTrue(all(diagnostic.kind().name() == "ERROR" for diagnostic in planner.diagnostics))
        _, planner = plan(SOURCE, MODE_ALL)
        self.assertEqual(["[Legacy.slow] cannot be compiled statically: [varargs-signature] parameter [*values] collects the positional arguments"],
                         [diagnostic.message() for diagnostic in planner.diagnostics])

    def test_planning_again_reports_every_decision_and_warning_once(self):
        checker = TypeChecker("off", [])
        visitor = MicronautAstVisitor(Callback(), "pkg", "module.py", None, None, source_path="module.py", source_text=SOURCE, type_checker=checker)
        visitor.visit(ast.parse(SOURCE))
        planner = StaticPlanner(MODE_ANNOTATED, NAMES)
        first = [decision.qualifiedName() for decision in planner.plan(checker)]
        first_diagnostics = [diagnostic.message() for diagnostic in planner.diagnostics]
        # a second compilation element planned by the same planner
        second = [decision.qualifiedName() for decision in planner.plan(checker)]
        self.assertEqual(first, second)
        self.assertEqual(len(set(second)), len(second), second)
        self.assertEqual(first_diagnostics, [diagnostic.message() for diagnostic in planner.diagnostics])
        self.assertEqual(2, len(planner.diagnostics))

    def test_a_function_switch_on_a_property_accessor_is_not_a_candidate_and_is_reported(self):
        source = '''
from micronaut.context.python.annotation import CompileStatic
from jakarta.inject import Singleton


@Singleton
class Account:
    def __init__(self, balance: int):
        self._balance = balance

    @property
    @CompileStatic
    def balance(self) -> int:
        return self._balance

    @balance.setter
    @CompileStatic
    def balance(self, value: int) -> None:
        self._balance = value

    @balance.deleter
    @CompileStatic
    def balance(self) -> None:
        self._balance = 0

    @property
    def plain(self) -> int:
        return self._balance

    @property
    @CompileStatic(False)
    def legacy(self) -> int:
        return self._balance
'''
        for mode in (MODE_OFF, MODE_ANNOTATED, MODE_ALL):
            decisions, planner = plan(source, mode)
            for name in ("Account.balance", "Account.balance.setter", "Account.balance.deleter"):
                decision = decisions[name]
                self.assertEqual("NOT_CANDIDATE", decision.outcome().name(), name)
                self.assertEqual("FUNCTION", decision.scope().name(), name)
                self.assertEqual(["property-accessor"], rules(decision), name)
            # an accessor nothing switches on stays a property of the model, without a decision
            self.assertNotIn("Account.plain", decisions)
            self.assertNotIn("Account.legacy", decisions)
            messages = [diagnostic.message() for diagnostic in planner.diagnostics]
            self.assertEqual(["[Account.balance] cannot be compiled statically: [property-accessor] a property accessor is called through the Python object's attribute protocol",
                              "[Account.balance.setter] cannot be compiled statically: [property-accessor] a property accessor is called through the Python object's attribute protocol",
                              "[Account.balance.deleter] cannot be compiled statically: [property-accessor] a property accessor is called through the Python object's attribute protocol"],
                             messages, mode)
            self.assertTrue(all(diagnostic.kind().name() == "WARNING" for diagnostic in planner.diagnostics))
        _, planner = plan(source, MODE_ANNOTATED, strict=True)
        self.assertEqual(["ERROR", "ERROR", "ERROR"], [diagnostic.kind().name() for diagnostic in planner.diagnostics])

    def test_a_class_switch_on_a_class_that_can_never_be_compiled_is_flagged_once(self):
        source = '''
from enum import Enum
from micronaut.context.python.annotation import CompileStatic

@CompileStatic
class Colour(Enum):
    RED = 1

    def label(self) -> str:
        return "red"

    def code(self) -> int:
        return 1

@CompileStatic
class Slotted:
    __slots__ = ("value",)

    def run(self, value: int) -> int:
        return value

    def twice(self, value: int) -> int:
        return value * 2
'''
        _, planner = plan(source, MODE_ANNOTATED)
        messages = [diagnostic.message() for diagnostic in planner.diagnostics]
        self.assertEqual(["[Colour.label] cannot be compiled statically: [class-not-eligible] [Colour] is an enum",
                          "[Slotted.run] cannot be compiled statically: [class-not-eligible] [Slotted] declares __slots__"], messages)
        # planned again, the classes are flagged again, once each
        planner.plan(planner.checker)
        self.assertEqual(messages, [diagnostic.message() for diagnostic in planner.diagnostics])
        # mode all does not warn for a class-level switch
        _, planner = plan(source, MODE_ALL)
        self.assertEqual([], [diagnostic.message() for diagnostic in planner.diagnostics])


LOWERED = '''
from typing import Annotated, Optional, Protocol
from jakarta.inject import Inject, Singleton
from java.lang import Exception, RuntimeException
from micronaut.context.annotation import Executable


class Shelf(Protocol):
    def size(self) -> int:
        ...


class Cart:
    items: int = 0

    def __init__(self, items: int, owner: str):
        self.items = items
        self.owner = owner

    @staticmethod
    def tag(n: int) -> int:
        return n

    def total(self, n: int) -> int:
        return self.items * n

    def _hidden(self) -> int:
        return 1


@Singleton
class Pricing:
    count: int = 0

    def __init__(self, rate: float):
        self.rate = rate

    def carted(self, cart: Cart, n: int) -> int:
        return cart.total(n) + cart.items + cart._hidden()

    def built(self, n: int) -> str:
        return Cart(n, "x").owner

    def total(self, quantity: int, unit_price: float) -> float:
        subtotal = quantity * unit_price
        if subtotal > 100:
            subtotal = subtotal - 5
        return subtotal

    def label(self, count: int, name: str) -> str:
        return f"{count} x {name}: {count * 2}"

    def ratio(self, a: int, b: int) -> float:
        return a / b

    def parity(self, n: int) -> str:
        return "even" if n % 2 == 0 else "odd"

    def truncate(self, n: int) -> int:
        remainder = n % 3
        return n // 3 + remainder

    def branches(self, flag: bool, n: int) -> int:
        if flag:
            result = n
        else:
            result = -n
        return result

    def with_rate(self, amount: float) -> float:
        return amount * self.rate

    def loops(self, n: int) -> int:
        total = 0
        while n > 0:
            total += n
            n -= 1
        return total

    def sibling(self, n: int) -> int:
        return self.truncate(n)

    def filled(self, tag: str) -> int:
        xs: list[str] = []
        self.fill(xs, tag)
        return len(xs) + self.label_of((tag, tag))

    def fill(self, xs: list[str], tag: str) -> None:
        xs.append(tag)

    def filled_rounded(self, tag: str) -> int:
        xs: list[str] = []
        self.fill_rounded(xs, tag)
        return len(xs)

    def fill_rounded(self, xs: list[str], tag: str) -> None:
        xs.append(str(round(len(tag) / 2)))

    def ping(self, xs: list[str], n: int) -> int:
        xs.append("ping")
        return self.pong(xs, n - 1) if n > 0 else len(xs)

    def pong(self, xs: list[str], n: int) -> int:
        xs.append("pong")
        return self.ping(xs, n - 1) if n > 0 else len(xs)

    def label_of(self, pair: tuple[str, str]) -> int:
        return len(pair)

    def hidden_call(self, n: int) -> int:
        return self._secret(n) + self.defaulted()

    def _secret(self, n: int) -> int:
        return n

    def defaulted(self, n: int = 1) -> int:
        return n

    def builtin(self, name: str) -> int:
        return round(len(name) / 2)

    def power(self, base: int, exponent: int) -> int:
        return base ** exponent

    def retyped(self, n: int) -> str:
        value = n
        value = "x"
        return value

    def falls_through(self, flag: bool) -> int:
        if flag:
            return 1

    def maybe_unbound(self, flag: bool) -> int:
        if flag:
            result = 1
        return result

    def guarded(self, n: int) -> int:
        assert n > 0, "positive"
        return n

    @staticmethod
    def helper(n: int) -> int:
        return n

    @property
    def doubled(self) -> float:
        return self.rate * 2

    def via_property(self) -> float:
        return self.doubled + 1

    def doubled_or(self) -> float:
        return self.doubled or 1.0

    def maybe(self, n: int) -> Optional[int]:
        return n

    def switched(self, n: int) -> int:
        switch = n
        return switch

    def reserved_each(self, xs: list[int]) -> int:
        total = 0
        for new in xs:
            total += new
        return total

    def reserved_range(self, n: int) -> int:
        total = 0
        for int in range(n):
            total += int
        return total

    def reserved_items(self, prices: dict[str, int]) -> int:
        total = 0
        for name, new in prices.items():
            total += new
        return total

    def reserved_catch(self, n: int) -> int:
        try:
            return n
        except Exception as new:
            return 0

    def summed(self, n: int) -> int:
        total = 0
        for i in range(1, n + 1, 2):
            if i == 7:
                break
            if i == 3:
                continue
            total += i
        return total

    def countdown(self, n: int) -> str:
        parts = ""
        while n > 0:
            parts = parts + str(n)
            n = n - 1
        return parts

    def leaked(self, n: int) -> int:
        for i in range(n):
            last = i
        return last

    def guarded_by_java(self, n: int) -> int:
        try:
            return n
        finally:
            n = 0

    def raises_python(self, n: int) -> int:
        raise ValueError("no")

    def shadowed(self, n: int) -> int:
        try:
            return n
        except Exception as broad:
            return 1
        except RuntimeException as narrow:
            return 2

    def keyed(self, prices: dict[str, int]) -> int:
        total = 0
        for name in prices:
            total += 1
        return total

    def tried(self, n: int) -> int:
        try:
            result = n + 1
        finally:
            pass
        return result

    def relooped(self, n: int) -> int:
        for i in range(n):
            pass
        for i in range(n):
            pass
        i = 2
        return i

    def collected(self, names: list[str], limit: int) -> list[str]:
        picked: list[str] = []
        for name in names:
            if len(picked) >= limit:
                break
            if name in picked or not name.strip():
                continue
            picked.append(name.upper())
        return picked

    def indexed(self, values: list[int], index: int) -> int:
        first = values[0]
        return first + values[index] + len(values)

    def priced(self, prices: dict[str, float], name: str) -> float:
        if name in prices:
            return prices[name]
        return prices.get("default", 0.0)

    def parsed(self, text: str) -> int:
        parts = text.split(",")
        total = 0
        for part in parts:
            total += int(part)
        return max(total, 0)

    def mixed(self) -> list[int]:
        return [1, "x"]

    def maybe_missing(self, values: dict[str, int]) -> bool:
        return values.get("x") is None

    def appended(self, values: list[int]) -> bool:
        return values.append(1) is None

    def crossed(self, values: list[int]) -> bool:
        return 1.0 in values

    def charred(self, text: str) -> bool:
        return 1 in text

    def counted(self, counts: dict[str, int], values: list[str]) -> int:
        counts["added"] = len(values)
        return counts["added"]
    def lazy_message(self, n: int, d: int) -> int:
        assert n > 0, f"{10 // d}"
        return n

    def bumped(self) -> int:
        self.count += 1
        return self.count

    def rate_is_none(self) -> bool:
        return self.rate is None

    def n_is_none(self, n: int) -> bool:
        return n is None

    def mixed_local(self, flag: bool) -> str:
        value = 1.5
        if flag:
            value = 2
        return f"{value}"

    def hinted_float(self) -> float:
        value: float = 1
        return value

    def mixed_conditional(self, flag: bool) -> float:
        return 1 if flag else 2.5

    def float_power(self, a: float) -> float:
        return a ** 2

    def maybe_concat(self, s: str | None) -> str:
        return s + "x"

    def concat(self, s: str) -> str:
        return s + "x" + "y"

    def exact_compare(self, n: int, x: float) -> bool:
        return n > x

    def literal_compare(self, x: float) -> bool:
        return x > 100

    def tagged(self, cart: Cart, n: int) -> int:
        return cart.tag(n)

    def shelved(self, shelf: Shelf) -> int:
        return shelf.size()

    def shelf_made(self) -> int:
        return Shelf().size()

    def tagged_afresh(self, n: int) -> int:
        return Cart(n, "x").tag(n)

    def paged(self, pages: dict[str, int]) -> int:
        total = 0
        for title, count in pages.items():
            if len(title) > 0:
                total = total + count
        return total

    def mixed_max(self, n: int, x: float) -> float:
        return max(n, x)

    def float_max(self, x: float, y: float) -> float:
        return max(x, y) + min(x, y)

    def int_default(self, prices: dict[str, float]) -> float:
        return prices.get("x", 0)

    def several(self, n: int, x: float) -> int:
        power = n ** n
        scaled = x ** 2
        mixed = 1 if n else 2.5
        return power


pricing: Annotated[Pricing, Inject]


@Executable
def route(n: int) -> int:
    return pricing.truncate(n) + n


@Executable
def peek(cart: Cart) -> str:
    return cart.owner


def helper_only(n: int) -> int:
    return n
'''


RAISED = '''
from jakarta.inject import Singleton


class Rejected(Exception):
    """Raised for a negative count."""


class Coded(Exception):
    def __init__(self, code: int):
        super().__init__(f"code {code}")
        self.code = code


class Narrow(Rejected):
    pass


class Plain:
    pass


class Outer:
    class Nested(Exception):
        pass


@Singleton
class Gate:
    def raises_own(self, n: int) -> int:
        if n < 0:
            raise Rejected(f"negative {n}")
        return n

    def raises_coded(self, n: int) -> int:
        if n < 0:
            raise Coded(n)
        return n

    def raises_bare(self, n: int) -> int:
        if n < 0:
            raise Rejected()
        return n

    def raises_class(self, n: int) -> int:
        if n < 0:
            raise Rejected
        return n

    def raises_narrow(self, n: int) -> int:
        if n < 0:
            raise Narrow(f"narrow {n}")
        return n

    def numbered(self, n: int) -> int:
        raise Rejected(n, 2.5, True, None)

    def catches_own(self, n: int) -> int:
        try:
            return self.raises_own(n)
        except Rejected as rejected:
            return -1

    def catches_both(self, n: int) -> int:
        try:
            return self.raises_own(n)
        except Rejected:
            return -1
        except Coded:
            return -2

    def reraises(self, n: int) -> int:
        try:
            return self.raises_own(n)
        except Rejected as rejected:
            raise rejected

    def shadowed_by_base(self, n: int) -> int:
        try:
            return self.raises_own(n)
        except Rejected:
            return -1
        except Narrow:
            return -3

    def narrowed(self, n: int) -> int:
        try:
            return self.raises_own(n)
        except Narrow:
            return -3
        except Rejected:
            return -1

    def raises_plain(self, n: int) -> int:
        raise Plain()

    def spelled(self, n: int) -> str:
        try:
            return str(self.raises_own(n))
        except Rejected as rejected:
            return str(rejected)

    def keywords(self, n: int) -> int:
        raise Coded(code=n)

    def listed(self, n: int) -> int:
        raise Rejected([n])

    def chained(self, n: int) -> int:
        try:
            return self.raises_own(n)
        except Rejected:
            raise Coded(n)

    def finally_raising(self, n: int) -> int:
        try:
            return self.raises_own(n)
        finally:
            raise Rejected("finally")

    def reraised_inside(self, n: int) -> int:
        try:
            return self.raises_own(n)
        except Rejected as rejected:
            try:
                return self.raises_coded(n)
            except Coded:
                raise rejected

    def made(self, n: int) -> Rejected:
        return Rejected(f"made {n}")

    def raises_made(self, n: int) -> int:
        raise self.made(n)

    def raises_nested(self, n: int) -> int:
        raise Outer.Nested("nested")

    def catches_nested(self, n: int) -> int:
        try:
            return self.raises_own(n)
        except Outer.Nested:
            return -1
'''


class ExceptionClassTest(unittest.TestCase):
    """A raise of an exception class of the compilation creates the Python exception through its class, as the generated Java class throws it."""

    @classmethod
    def setUpClass(cls):
        cls.decisions, cls.planner = plan(RAISED, MODE_ALL, facts=FakeFacts())
        cls.bodies = {body.methodName(): body for body in cls.planner.bodies}

    def _thrown(self, name):
        return list(list(self.bodies[name].body().statements())[0].then().statements())[0]

    def test_raising_the_class_throws_the_generated_exception(self):
        for name in ("raises_own", "raises_coded", "raises_bare", "raises_class", "raises_narrow", "numbered"):
            self.assertEqual("COMPILED", self.decisions[f"Gate.{name}"].outcome().name(), f"{name}: {rules(self.decisions[f'Gate.{name}'])}")
        thrown = self._thrown("raises_own")
        self.assertEqual("Throw", thrown.getClass().getSimpleName())
        construction = thrown.exception()
        # the Python class called with the arguments, wrapped in the generated class as the runtime wraps it
        self.assertEqual("NewPythonException", construction.getClass().getSimpleName())
        self.assertEqual("pkg.Rejected", construction.type())
        self.assertEqual(1, len(construction.arguments()))
        coded = self._thrown("raises_coded").exception()
        self.assertEqual(("NewPythonException", "pkg.Coded", 1), (coded.getClass().getSimpleName(), coded.type(), len(coded.arguments())))
        self.assertEqual(0, len(self._thrown("raises_bare").exception().arguments()))
        self.assertEqual(0, len(self._thrown("raises_class").exception().arguments()))  # raise Rejected calls the class
        self.assertEqual("pkg.Narrow", self._thrown("raises_narrow").exception().type())
        numbered = list(self.bodies["numbered"].body().statements())[0].exception()
        self.assertEqual(4, len(numbered.arguments()))  # an int, a float, a bool and None reach Python as themselves
        # the Python class creates the exception as a generated constructor creates its Python object
        self.assertEqual((1, 0), (self.bodies["raises_own"].stats().javaCalls(), self.bodies["raises_own"].stats().bridgeCalls()))
        # a class without __init__ (nor a base with one) creates it lazily, the Java exception carrying the arguments
        self.assertTrue(construction.lazy())
        self.assertTrue(self._thrown("raises_narrow").exception().lazy())
        self.assertTrue(numbered.lazy())
        self.assertFalse(coded.lazy())  # Coded.__init__ decides what its Python exception holds

    def test_catching_the_class_catches_the_generated_exception(self):
        for name in ("catches_own", "catches_both", "reraises", "narrowed"):
            self.assertEqual("COMPILED", self.decisions[f"Gate.{name}"].outcome().name(), f"{name}: {rules(self.decisions[f'Gate.{name}'])}")
        attempt = list(self.bodies["catches_own"].body().statements())[0]
        self.assertEqual("Try", attempt.getClass().getSimpleName())
        handler = list(attempt.catches())[0]
        self.assertEqual("pkg.Rejected", handler.type())
        self.assertEqual("rejected", handler.variable())
        both = [handler.type() for handler in list(self.bodies["catches_both"].body().statements())[0].catches()]
        self.assertEqual(["pkg.Rejected", "pkg.Coded"], both)
        narrowed = [handler.type() for handler in list(self.bodies["narrowed"].body().statements())[0].catches()]
        self.assertEqual(["pkg.Narrow", "pkg.Rejected"], narrowed)
        rethrown = list(list(list(self.bodies["reraises"].body().statements())[0].catches())[0].body().statements())[0]
        self.assertEqual("Throw", rethrown.getClass().getSimpleName())
        self.assertEqual(("LocalRef", "pkg.Rejected"), (rethrown.exception().getClass().getSimpleName(), rethrown.exception().type()))

    def test_a_body_calling_no_java_code_raises_the_python_exception_to_python_callers(self):
        self.assertEqual("TRANSLATED", self.bodies["raises_own"].exceptions().name())
        self.assertEqual("TRANSLATED", self.bodies["catches_own"].exceptions().name())

    def test_a_clause_a_python_base_already_catches_is_refused_as_java_would(self):
        # the Java exception types of a clause are unknown without Java facts: the parity spec covers the mixed order
        decision = self.decisions["Gate.shadowed_by_base"]
        self.assertEqual("SKIPPED", decision.outcome().name())
        self.assertEqual("unsupported-statement", decision.reasons()[0].rule(), rules(decision))
        self.assertIn("already catches it", decision.reasons()[0].message())

    def test_what_python_does_otherwise_is_refused(self):
        expectations = {
            "raises_plain": "is not an exception class",
            "spelled": "holds the exception of a Python exception class an except clause caught",
            "keywords": "with keyword arguments has no static lowering",
            "listed": "with a [java.util.List] has no static lowering",
            "chained": "inside an except or finally block has no static lowering: Python chains the exception being handled as its context",
            "finally_raising": "inside an except or finally block",
            "reraised_inside": "raising [rejected] again outside the except clause that caught it",
            "made": "is a Python exception class; a value of it has no Java layout",
            "raises_made": "that the raise statement does not construct, nor an except clause around it catch",
            "raises_nested": "is a nested class: the runtime does not wrap a Python exception of it in its generated class",
            "catches_nested": "is a nested class",
        }
        for name, message in expectations.items():
            decision = self.decisions[f"Gate.{name}"]
            self.assertEqual("SKIPPED", decision.outcome().name(), name)
            self.assertEqual("python-exception", decision.reasons()[0].rule(), f"{name}: {rules(decision)}")
            self.assertIn(message, decision.reasons()[0].message(), name)


LAZY = '''
from jakarta.inject import Singleton


def registered(cls):
    return cls


class Plain(Exception):
    """Created lazily."""
    code = 3

    def describe(self) -> str:
        return "plain"


class Valued(ValueError):
    pass


class Mixin:
    def hint(self) -> str:
        return "mixin"


class Mixed(Plain, Mixin):
    pass


class Initialized(Exception):
    def __init__(self, message: str):
        super().__init__(message)


class Inherits(Initialized):
    pass


class Spelled(Exception):
    def __str__(self):
        return "spelled"


class Represented(Exception):
    def __repr__(self):
        return "represented"


class Created(Exception):
    def __new__(cls, *args):
        return super().__new__(cls, *args)


class Finalized(Exception):
    def __del__(self):
        pass


class Argued(Exception):
    args = ("fixed",)


class Reassigned(Exception):
    def reset(self) -> None:
        self.args = ()


@registered
class Decorated(Exception):
    pass


class Keyed(KeyError):
    pass


class Spelled2(Spelled):
    pass


class Patched(Exception):
    pass


Patched.__str__ = lambda self: "patched"


class Set(Exception):
    pass


setattr(Set, "args", ())


class Aliased(Exception):
    pass


Other = Aliased
Other.__init__ = lambda self, *arguments: None


@Singleton
class Gate:
    def plain(self, n: int) -> int:
        raise Plain(n)

    def valued(self, n: int) -> int:
        raise Valued("bad", n)

    def mixed(self, n: int) -> int:
        raise Mixed()

    def initialized(self, n: int) -> int:
        raise Initialized("init")

    def inherits(self, n: int) -> int:
        raise Inherits("init")

    def spelled(self, n: int) -> int:
        raise Spelled("x")

    def represented(self, n: int) -> int:
        raise Represented("x")

    def created(self, n: int) -> int:
        raise Created("x")

    def finalized(self, n: int) -> int:
        raise Finalized("x")

    def argued(self, n: int) -> int:
        raise Argued("x")

    def reassigned(self, n: int) -> int:
        raise Reassigned("x")

    def decorated(self, n: int) -> int:
        raise Decorated("x")

    def keyed(self, n: int) -> int:
        raise Keyed("x")

    def spelled_base(self, n: int) -> int:
        raise Spelled2("x")

    def patched(self, n: int) -> int:
        raise Patched("x")

    def set(self, n: int) -> int:
        raise Set("x")

    def aliased(self, n: int) -> int:
        raise Aliased("x")
'''


PATCHING = '''
from jakarta.inject import Singleton


class Plain(Exception):
    pass


def respell(cls):
    cls.__str__ = lambda self: "respelled"


@Singleton
class Gate:
    def plain(self, n: int) -> int:
        raise Plain(n)
'''

COMPUTED = '''
from jakarta.inject import Singleton


class Plain(Exception):
    pass


def install(cls, name, value):
    setattr(cls, name, value)


@Singleton
class Gate:
    def plain(self, n: int) -> int:
        raise Plain(n)
'''


class LazyExceptionPatchingTest(unittest.TestCase):
    """A special method written on a class the compilation cannot name may be any exception class's: every raise is eager."""

    def test_a_special_method_written_on_an_unknown_class_keeps_every_raise_eager(self):
        for source in (PATCHING, COMPUTED):
            decisions, planner = plan(source, MODE_ALL, facts=FakeFacts())
            body = {body.methodName(): body for body in planner.bodies}["plain"]
            self.assertEqual("COMPILED", decisions["Gate.plain"].outcome().name(), rules(decisions["Gate.plain"]))
            self.assertFalse(list(body.body().statements())[0].exception().lazy())

    def _lazy(self, statements):
        source = "import builtins\nfrom jakarta.inject import Singleton\n\n\nclass Plain(Exception):\n    pass\n\n\n" + statements + '''


@Singleton
class Gate:
    def plain(self, n: int) -> int:
        raise Plain(n)
'''
        decisions, planner = plan(source, MODE_ALL, facts=FakeFacts())
        self.assertEqual("COMPILED", decisions["Gate.plain"].outcome().name(), rules(decisions["Gate.plain"]))
        body = {body.methodName(): body for body in planner.bodies}["plain"]
        return list(body.body().statements())[0].exception().lazy()

    def test_every_spelling_of_setattr_on_the_class_keeps_its_raise_eager(self):
        for statements in ('type.__setattr__(Plain, "__str__", lambda self: "patched")',
                           'object.__setattr__(Plain, "__init__", None)',
                           'builtins.setattr(Plain, "__str__", lambda self: "patched")',
                           'type.__delattr__(Plain, "__str__")',
                           'Plain.__setattr__(Plain, "__str__", None)',
                           # a setter not called where it is named may be called on any class
                           'patch = setattr\npatch(Plain, "__str__", lambda self: "patched")',
                           'install = type.__setattr__',
                           'from builtins import setattr as patch\npatch(Plain, "__str__", lambda self: "patched")',
                           'getattr(builtins, "setattr")(Plain, "__init__", None)',
                           # a cause the class defines is one the Java exception would not carry
                           'Plain.__cause__ = None',
                           # a base given after the definition may define __init__ or __str__
                           'Plain.__bases__ = (ValueError,)',
                           # a parameter spelled as a class of the compilation may be any class
                           'class cls:\n    pass\n\n\ndef patch(cls):\n    cls.__str__ = lambda self: "patched"',
                           # code run from a string
                           'exec("Plain.__str__ = lambda self: \\"patched\\"")'):
            self.assertFalse(self._lazy(statements), statements)
        # an object's own attribute protocol writes no class
        self.assertTrue(self._lazy("class Tracked:\n    def __setattr__(self, name, value):\n        super().__setattr__(name, value)\n"))


class LazyExceptionTest(unittest.TestCase):
    """A raise creates the Java exception alone when nothing of its class can tell the Python exception it is created from apart."""

    @classmethod
    def setUpClass(cls):
        cls.decisions, cls.planner = plan(LAZY, MODE_ALL, facts=FakeFacts())
        cls.bodies = {body.methodName(): body for body in cls.planner.bodies}

    def _construction(self, name):
        self.assertEqual("COMPILED", self.decisions[f"Gate.{name}"].outcome().name(), f"{name}: {rules(self.decisions[f'Gate.{name}'])}")
        construction = list(self.bodies[name].body().statements())[0].exception()
        self.assertEqual("NewPythonException", construction.getClass().getSimpleName())
        return construction

    def test_a_class_taking_its_arguments_as_base_exception_does_is_created_lazily(self):
        for name in ("plain", "valued", "mixed"):
            self.assertTrue(self._construction(name).lazy(), name)
        # the same Java and compilation calls as an eager raise: the planner's view of the body is unchanged
        self.assertEqual((1, 0), (self.bodies["plain"].stats().javaCalls(), self.bodies["plain"].stats().bridgeCalls()))

    def test_a_class_that_could_tell_the_difference_is_created_when_it_is_raised(self):
        for name in ("initialized", "inherits", "spelled", "represented", "created", "finalized", "argued", "reassigned",
                     "decorated", "keyed", "spelled_base", "patched", "set", "aliased"):
            self.assertFalse(self._construction(name).lazy(), name)


HIERARCHY = '''
from jakarta.inject import Singleton


class Base(Exception):
    pass


class Mixin:
    pass


class Other(Exception):
    pass


class Mixed(Other, Base):
    """A Python subclass of Base whose generated class extends the one of Other, not the one of Base."""


class Leading(Exception, Mixin):
    pass


class Invalid(ValueError):
    pass


class Missing(KeyError):
    """str() of a KeyError is the repr of its argument: the Python class decides, as it creates the exception."""


class Stop(KeyboardInterrupt):
    """A BaseException that is no Exception: its generated class is no Throwable."""


class Plain:
    pass


@Singleton
class Gate:
    def catches_base(self, n: int) -> int:
        try:
            return n
        except Base:
            return -1

    def raises_invalid(self, n: int) -> int:
        raise Invalid("x")

    def raises_missing(self, key: str) -> int:
        raise Missing(key)

    def catches_invalid(self, n: int) -> int:
        try:
            return self.raises_invalid(n)
        except Invalid:
            return -1

    def raises_stop(self, n: int) -> int:
        raise Stop()

    def raises_leading(self, n: int) -> int:
        raise Leading("x")
'''


class ExceptionHierarchyTest(unittest.TestCase):
    """The generated class of an exception class extends the first base that resolves, which compiled catches follow."""

    @classmethod
    def setUpClass(cls):
        cls.decisions, cls.planner = plan(HIERARCHY, MODE_ALL, facts=FakeFacts())

    def test_the_superclass_is_the_one_the_generated_class_extends(self):
        classes = self.planner.checker.python_classes
        mixed, leading, base, other = (classes.by_qualified[f"pkg.{name}"] for name in ("Mixed", "Leading", "Base", "Other"))
        self.assertIs(other, mixed.superclass())
        self.assertTrue(mixed.is_subclass_of(base))
        self.assertFalse(mixed.extends(base))
        self.assertTrue(mixed.extends_python_exception())
        self.assertIsNone(leading.superclass())  # Exception comes first: the generated class extends RuntimeException, Mixin is a Python base only
        self.assertTrue(leading.extends_python_exception())
        self.assertEqual("java.lang.RuntimeException", leading.throwable_base())
        self.assertFalse(classes.by_qualified["pkg.Plain"].is_throwable())
        # every builtin exception extending Exception is a RuntimeException in Java, not a BaseException that is none
        invalid, stop = classes.by_qualified["pkg.Invalid"], classes.by_qualified["pkg.Stop"]
        self.assertEqual("java.lang.RuntimeException", invalid.throwable_base())
        self.assertTrue(invalid.is_open())  # the members a ValueError adds are unknown to the checker
        self.assertFalse(stop.is_throwable())

    def test_a_clause_a_python_subclass_reaches_through_another_base_is_refused(self):
        decision = self.decisions["Gate.catches_base"]
        self.assertEqual("SKIPPED", decision.outcome().name())
        self.assertEqual(["python-exception"], rules(decision))
        self.assertIn("would not catch [Mixed] in Java", decision.reasons()[0].message())

    def test_classes_extending_any_builtin_exception_are_raised_and_caught(self):
        for name in ("raises_invalid", "raises_missing", "catches_invalid", "raises_leading"):
            self.assertEqual("COMPILED", self.decisions[f"Gate.{name}"].outcome().name(), f"{name}: {rules(self.decisions[f'Gate.{name}'])}")
        decision = self.decisions["Gate.raises_stop"]
        self.assertEqual(("SKIPPED", ["python-exception"]), (decision.outcome().name(), rules(decision)))
        self.assertIn("[Stop] is not an exception class", decision.reasons()[0].message())


HINTED = '''
import inflect
from dataclasses import dataclass
from jakarta.inject import Singleton


@dataclass(frozen=True)
class Point:
    x: int = 0


class Shape:
    @property
    def area(self):
        return 1


class Base:
    def run(self) -> int:
        return self.scale(2)

    @staticmethod
    def scale(n: int) -> int:
        return n


class Sub(Base):
    @staticmethod
    def scale(n: int) -> int:
        return n * 2


class Rejected(Exception):
    pass


class Narrow(Rejected):
    pass


@Singleton
class Gate:
    def plural(self, sku: str) -> str:
        return inflect.engine().plural(sku)

    def area(self, shape: Shape) -> int:
        return shape.area

    def moved(self, point: Point) -> None:
        point.x = 1

    def branchy(self, flag: bool) -> int:
        if flag:
            value = 1
        return value

    def keyed(self, n: int) -> int:
        return self._helper(n=n)

    def grown(self, xs: list[int]) -> int:
        for x in xs:
            xs.append(x)
        return 0

    def flagged(self, names: dict[int, str]) -> str:
        return names[True]

    def _helper(self, n: int) -> int:
        return n

    def ordered(self, n: int) -> int:
        try:
            return n
        except Rejected:
            return -1
        except Narrow:
            return -2
'''


class HintTest(unittest.TestCase):
    """The hint the report prints for a reason the planner gives: the one for the situation the message names."""

    @classmethod
    def setUpClass(cls):
        cls.decisions, _ = plan(HINTED, MODE_ALL, facts=FakeFacts())

    def test_each_reason_gets_the_hint_of_its_situation(self):
        import java
        hints = java.type("io.micronaut.python.processing.staticcompile.StaticCompilationHints")
        expectations = {
            "Gate.plural": ("unknown-type", "[inflect] is a Python module outside the compilation", "Call a Java library instead"),
            "Gate.area": ("unknown-type", "has no return hint", "Hint the return of the property."),
            "Gate.moved": ("unsupported-statement", "frozen dataclass", "Create a new object instead"),
            "Gate.branchy": ("unsupported-statement", "assigned on some paths only", "Assign the local before the branch"),
            "Gate.keyed": ("sibling-call", "with keyword arguments", "Pass the arguments positionally"),
            "Gate.ordered": ("unsupported-statement", "already catches it", "Put the clause for the subclass before"),
            "Base.run": ("sibling-call", "a subclass of the compilation may override it", "Call the static method on its class"),
            "Gate.grown": ("unsupported-statement", "ConcurrentModificationException", "Iterate over a copy"),
            "Gate.flagged": ("unsupported-expression", "Python compares numbers across their types", "Give the keys or elements one type of number"),
        }
        for name, (rule, message, hint) in expectations.items():
            decision = self.decisions[name]
            reason = decision.reasons()[0]
            self.assertEqual(rule, reason.rule(), f"{name}: {[(r.rule(), r.message()) for r in decision.reasons()]}")
            self.assertIn(message, reason.message(), name)
            given = hints.hint(reason)
            self.assertIn(hint, given, name)
            self.assertNotEqual(hints.hint(rule, ""), given, f"{name} gets the general hint of [{rule}]")


ADVISED = '''
from jakarta.inject import Singleton


def micronaut_annotation(name, repeated=None, annotationTypeTarget=False):
    def decorator(func):
        return func
    return decorator


@micronaut_annotation("pkg.Logged")
def Logged():
    def decorator(target):
        return target
    return decorator


@Singleton
class Audit:
    @Logged
    def label(self, n: int) -> str:
        return str(n)

    def plain(self, n: int) -> int:
        return n
'''


class AroundBinding:
    """What the planner asks of the description of an around binding."""

    def annotation(self):
        return True

    def interceptorBinding(self):
        return True

    def validationConstraint(self):
        return False

    def executable(self):
        return True

    def introduction(self):
        return False


class AdvisedFacts(FakeFacts):
    """Facts describing the decorator Logged as an around binding."""

    def describeAnnotation(self, name):
        return AroundBinding() if name.rsplit(".", 1)[-1] == "Logged" else None


MIXED = '''
from jakarta.inject import Singleton
import java

Describable = java.type("io.micronaut.python.annotation.processing.test.defaults.Describable")


class Base(Describable):
    def name(self) -> str:
        return "base"


@Singleton
class Sub(Base, Describable):
    def name(self) -> str:
        return "sub"


@Singleton
class Consumer:
    def __init__(self, target: Sub):
        self.target = target

    def describe_target(self) -> str:
        return self.target.describe()

    def name_target(self) -> str:
        return self.target.name()
'''


class MixedBasesTest(unittest.TestCase):
    def test_a_java_base_among_the_bases_of_a_receiver(self):
        decisions, planner = plan(MIXED, MODE_ALL, facts=FakeFacts())
        bodies = {body.methodName(): body for body in planner.bodies}
        self.assertEqual("COMPILED", decisions["Consumer.name_target"].outcome().name(), [(r.rule(), r.message()) for r in decisions["Consumer.name_target"].reasons()])
        call = _uncast(list(bodies["name_target"].body().statements())[0].value())
        self.assertEqual("InvokeJava", call.getClass().getSimpleName())
        # a default method of the Java interface is not modelled: the call is refused, not crashed on
        self.assertEqual("SKIPPED", decisions["Consumer.describe_target"].outcome().name())
        self.assertEqual(["unknown-type"], rules(decisions["Consumer.describe_target"]))


class AdviceTest(unittest.TestCase):
    def test_an_advised_method_is_compiled_with_its_chain(self):
        decisions, planner = plan(ADVISED, MODE_ALL, facts=AdvisedFacts())
        self.assertEqual("COMPILED", decisions["Audit.label"].outcome().name(), [(r.rule(), r.message()) for r in decisions["Audit.label"].reasons()])
        bodies = {body.methodName(): body for body in planner.bodies}
        self.assertTrue(bodies["label"].advised())
        self.assertFalse(bodies["plain"].advised())



class Description:
    """The description of an annotation, with the flags the planner reads."""

    def __init__(self, scope=False, executable=False, interceptor=False, constraint=False):
        self._scope, self._executable, self._interceptor, self._constraint = scope, executable, interceptor, constraint

    def annotation(self):
        return True

    def interceptorBinding(self):
        return self._interceptor

    def validationConstraint(self):
        return self._constraint

    def executable(self):
        return self._executable

    def introduction(self):
        return False

    def scope(self):
        return self._scope


class ScriptFacts(FakeFacts):
    """Facts describing the annotations of a module of routes as Micronaut declares them."""

    DESCRIPTIONS = {
        "Singleton": Description(scope=True, executable=True),
        "ContextPooled": Description(scope=True, executable=True),
        "Controller": Description(executable=True),
        "Requires": Description(),
        "Get": Description(executable=True),
        "NotBlank": Description(constraint=True),
        "Logged": Description(executable=True, interceptor=True),
    }

    def describeAnnotation(self, name):
        return self.DESCRIPTIONS.get(name.rsplit(".", 1)[-1])


SCRIPTED = '''
from typing import Annotated
from jakarta.inject import Inject, Singleton
from jakarta.validation.constraints import NotBlank
from micronaut.context.annotation import Requires
from micronaut.context.python.scope import ContextPooled
from micronaut.http.annotation import Controller, Get


def micronaut_annotation(name, repeated=None, annotationTypeTarget=False):
    def decorator(func):
        return func
    return decorator


@micronaut_annotation("pkg.Logged")
def Logged():
    def decorator(target):
        return target
    return decorator


{module}


class Cart:
    def __init__(self, owner: str):
        self.owner = owner


@Get("/peek")
def peek(cart: Cart) -> str:
    return cart.owner


current: Annotated[Cart, Inject]


def current_owner() -> str:
    return current.owner


@Get("/plain/{{n}}")
def plain(n: int) -> int:
    return n + 1


@Get("/checked/{{name}}")
def checked(name: Annotated[str, NotBlank]) -> str:
    return name


@Get("/logged/{{n}}")
@Logged
def logged(n: int) -> int:
    return n
'''


class ScriptTest(unittest.TestCase):
    def test_a_module_level_annotation_that_declares_no_scope_keeps_the_module_pooled(self):
        # PythonScriptElement pools every bean module that declares no scope: @Controller or @Requires do not
        for module in ("", 'Controller("/c")', 'Requires(property="x")', 'Controller("/c")\nContextPooled()'):
            decisions, _ = plan(SCRIPTED.format(module=module), MODE_ALL, facts=ScriptFacts())
            self.assertEqual("SKIPPED", decisions["peek"].outcome().name(), module)
            self.assertEqual(["pooled-module"], rules(decisions["peek"]), module)
            self.assertEqual("COMPILED", decisions["plain"].outcome().name(), module)

    def test_a_module_declaring_a_scope_reaches_python_objects(self):
        decisions, _ = plan(SCRIPTED.format(module='Controller("/c")\nSingleton()'), MODE_ALL, facts=ScriptFacts())
        self.assertEqual("COMPILED", decisions["peek"].outcome().name(), [(r.rule(), r.message()) for r in decisions["peek"].reasons()])

    def test_a_plain_function_of_a_scoped_module_reads_no_injected_bean(self):
        # a plain function is a static method of the generated class; the injected field is the bean's
        decisions, _ = plan(SCRIPTED.format(module='Controller("/c")\nSingleton()'), MODE_ALL, facts=ScriptFacts())
        decision = decisions["current_owner"]
        self.assertEqual("SKIPPED", decision.outcome().name())
        self.assertEqual(["unknown-type"], rules(decision))
        self.assertIn("the injected [current] is held by the module's bean", decision.reasons()[0].message())
        # a pooled module gives the reason of the pool
        decisions, _ = plan(SCRIPTED.format(module=""), MODE_ALL, facts=ScriptFacts())
        self.assertEqual(["pooled-module"], rules(decisions["current_owner"]))

    def test_an_advised_module_function_is_not_compiled(self):
        # the generated class of a module runs no compiled advice: validation and around bindings would be bypassed
        for module in ("", 'Controller("/c")\nSingleton()'):
            decisions, _ = plan(SCRIPTED.format(module=module), MODE_ALL, facts=ScriptFacts())
            for name, advice in (("checked", "NotBlank"), ("logged", "Logged")):
                self.assertEqual("NOT_CANDIDATE", decisions[name].outcome().name(), name)
                self.assertEqual(["intercepted-method"], rules(decisions[name]), name)
                self.assertIn(f"[{advice}]", decisions[name].reasons()[0].message())

    def test_a_module_level_around_binding_advises_every_function(self):
        decisions, _ = plan(SCRIPTED.format(module='Logged()'), MODE_ALL, facts=ScriptFacts())
        self.assertEqual("NOT_CANDIDATE", decisions["plain"].outcome().name())
        self.assertEqual(["intercepted-method"], rules(decisions["plain"]))

class LoweringTest(unittest.TestCase):
    def setUp(self):
        self.decisions, self.planner = plan(LOWERED, MODE_ALL, facts=FakeFacts())
        self.bodies = {body.methodName(): body for body in self.planner.bodies}

    def test_bodies_over_builtin_values_are_compiled(self):
        for name in ("total", "label", "ratio", "parity", "truncate", "branches", "with_rate"):
            self.assertEqual("COMPILED", self.decisions[f"Pricing.{name}"].outcome().name(), name)
            self.assertIn(name, self.bodies)
        total = self.bodies["total"]
        self.assertEqual(["quantity", "unit_price"], list(total.parameterNames()))
        self.assertEqual(["int", "double"], list(total.parameterTypes()))
        self.assertEqual("double", total.returnType())
        statements = list(total.body().statements())
        self.assertEqual(3, len(statements))
        local = statements[0]
        self.assertEqual("subtotal", local.name())
        self.assertEqual("double", local.type())
        product = local.value()
        self.assertEqual("*", product.op())
        self.assertEqual("double", product.type())
        # the int parameter is used as a long and widened to a double for the product
        self.assertEqual("long", product.left().operand().type())
        self.assertEqual("int", product.left().operand().parameterType())
        self.assertEqual(3, total.stats().statements())

    def test_integer_arithmetic_and_strings_lower_to_helpers(self):
        truncate = self.bodies["truncate"]
        self.assertEqual("int", truncate.returnType())
        statements = list(truncate.body().statements())
        self.assertEqual("%", statements[0].value().op())
        self.assertEqual("long", statements[0].value().type())
        returned = statements[1].value()
        self.assertEqual("int", returned.type())  # narrowed exactly to the declared int
        self.assertEqual("+", returned.operand().op())
        self.assertEqual("//", returned.operand().left().op())
        label = self.bodies["label"]
        parts = list(list(label.body().statements())[0].value().parts())
        self.assertEqual(5, len(parts))
        self.assertEqual("long", parts[0].type())
        self.assertEqual("java.lang.String", parts[1].type())
        self.assertEqual("*", parts[4].op())
        self.assertEqual("double", list(self.bodies["ratio"].body().statements())[0].value().type())
        parity = list(self.bodies["parity"].body().statements())[0].value()
        self.assertEqual("==", parity.test().op())
        self.assertEqual("java.lang.String", parity.type())

    def test_locals_assigned_in_branches_are_declared_once_at_the_top(self):
        statements = list(self.bodies["branches"].body().statements())
        self.assertEqual("result", statements[0].name())
        self.assertEqual("long", statements[0].type())
        branch = statements[1]
        self.assertEqual("result", list(branch.then().statements())[0].name())
        self.assertEqual("-", list(branch.orElse().statements())[0].value().op())

    def test_a_protocol_is_called_through_its_interface_and_never_constructed(self):
        shelved = _uncast(list(self.bodies["shelved"].body().statements())[0].value())
        self.assertEqual("InvokeJava", shelved.getClass().getSimpleName())
        self.assertTrue(shelved.owner().endswith("Shelf"), shelved.owner())
        self.assertEqual("SKIPPED", self.decisions["Pricing.shelf_made"].outcome().name())
        self.assertEqual(["unsupported-expression"], rules(self.decisions["Pricing.shelf_made"]))

    def test_a_static_method_is_called_on_a_plain_receiver_only(self):
        tagged = _uncast(list(self.bodies["tagged"].body().statements())[0].value())
        self.assertEqual("InvokeJava", tagged.getClass().getSimpleName())
        self.assertIsNone(tagged.receiver())
        # Python constructs the Cart before calling the static method; a static Java call would not
        self.assertEqual("SKIPPED", self.decisions["Pricing.tagged_afresh"].outcome().name())
        self.assertEqual(["unsupported-expression"], rules(self.decisions["Pricing.tagged_afresh"]))

    def test_dict_entries_unpack_into_the_loop_variables(self):
        paged = self.bodies["paged"]
        loop = list(paged.body().statements())[2]  # after the copy of the parameter and total = 0
        self.assertEqual("ForEach", loop.getClass().getSimpleName())
        self.assertEqual("java.util.Map.Entry", loop.type())
        self.assertEqual("entrySet", loop.iterable().name())
        bindings = list(loop.body().statements())[:2]
        self.assertEqual(["title", "count"], [binding.name() for binding in bindings])
        self.assertEqual(["java.lang.String", "long"], [binding.type() for binding in bindings])
        self.assertEqual(["getKey", "getValue"], [_uncast(binding.value()).name() for binding in bindings])
        self.assertEqual("COMPILED", self.decisions["Pricing.paged"].outcome().name())

    def test_module_functions_compile_into_the_script_class(self):
        route = self.decisions["route"]
        self.assertEqual("COMPILED", route.outcome().name(), [(r.rule(), r.message()) for r in route.reasons()])
        body = self.bodies["route"]
        self.assertTrue(body.className().endswith("Module"), body.className())  # the generated class of module.py
        call = _uncast(_uncast(list(body.body().statements())[0].value()).left())
        self.assertEqual("truncate", call.name())
        self.assertEqual("ModuleAttribute", call.receiver().getClass().getSimpleName())
        self.assertEqual("pricing", call.receiver().name())
        self.assertEqual(call.receiver().owner(), body.className())
        # a module without a module-level annotation is served by a context pool: a Python read is out of reach
        self.assertEqual("SKIPPED", self.decisions["peek"].outcome().name())
        self.assertEqual(["pooled-module"], rules(self.decisions["peek"]))
        # a plain function of the module: a static method of the script class
        self.assertEqual("COMPILED", self.decisions["helper_only"].outcome().name(), rules(self.decisions["helper_only"]))
        self.assertTrue(self.bodies["helper_only"].staticMethod())

    def test_objects_of_the_compilation_are_reached_through_their_generated_classes(self):
        for name in ("carted", "built"):
            self.assertEqual("COMPILED", self.decisions[f"Pricing.{name}"].outcome().name(), f"{name}: {[(r.rule(), r.message()) for r in self.decisions[f'Pricing.{name}'].reasons()]}")
        carted = _uncast(list(self.bodies["carted"].body().statements())[0].value())
        total = _uncast(carted.left().left())
        self.assertEqual("InvokeJava", total.getClass().getSimpleName())
        self.assertEqual("pkg.Cart", total.owner())
        self.assertEqual("total", total.name())
        self.assertEqual(["int"], list(total.parameterTypes()))
        items = _uncast(carted.left().right())
        self.assertEqual("getItems", items.name())  # a hinted class attribute: the accessor of the generated class
        hidden = _uncast(carted.right())
        self.assertEqual("InvokePython", hidden.getClass().getSimpleName())  # not bridged: through the Python object
        self.assertEqual(2, self.bodies["carted"].stats().javaCalls())
        self.assertEqual(1, self.bodies["carted"].stats().bridgeCalls())
        built = _uncast(list(self.bodies["built"].body().statements())[0].value())
        self.assertEqual("PythonMember", built.getClass().getSimpleName())  # an instance attribute: no accessor
        self.assertEqual("NewJava", built.receiver().getClass().getSimpleName())
        self.assertEqual(["int", "java.lang.String"], list(built.receiver().parameterTypes()))

    def test_a_literal_of_mixed_elements_holds_objects(self):
        # [1, "x"] hinted list[int]: the literal holds Objects, cast through the raw type; Python checks the hint no more
        self.assertEqual("COMPILED", self.decisions["Pricing.mixed"].outcome().name(), rules(self.decisions["Pricing.mixed"]))
        returned = list(self.bodies["mixed"].body().statements())[0].value()
        self.assertEqual("Cast", returned.getClass().getSimpleName())
        self.assertEqual("java.util.List<java.lang.Object>", returned.operand().type())

    def test_sibling_calls_dispatch_to_the_stub_or_the_python_object(self):
        for name in ("sibling", "hidden_call", "via_property"):
            self.assertEqual("COMPILED", self.decisions[f"Pricing.{name}"].outcome().name(), f"{name}: {[(r.rule(), r.message()) for r in self.decisions[f'Pricing.{name}'].reasons()]}")
        sibling = _uncast(list(self.bodies["sibling"].body().statements())[0].value())
        self.assertEqual("truncate", sibling.name())
        self.assertEqual("java", sibling.dispatch())
        self.assertEqual(["int"], list(sibling.parameterTypes()))
        self.assertEqual(1, self.bodies["sibling"].stats().javaCalls())
        hidden = _uncast(list(self.bodies["hidden_call"].body().statements())[0].value())
        self.assertEqual("python", _uncast(hidden.left()).dispatch())  # not bridged: the stub has no Java method for it
        self.assertEqual("java", _uncast(hidden.right()).dispatch())  # the default the call relies on is filled in
        self.assertEqual(1, _uncast(list(_uncast(hidden.right()).arguments())[0]).value())
        self.assertEqual(1, self.bodies["hidden_call"].stats().bridgeCalls())
        # fill appends to the caller's list, which the stub's Java method would copy: fill is compiled
        # (decided before the planner reaches it), so its shared entry is called, which makes no copy
        self.assertEqual("COMPILED", self.decisions["Pricing.filled"].outcome().name(), rules(self.decisions["Pricing.filled"]))
        self.assertEqual("COMPILED", self.decisions["Pricing.fill"].outcome().name(), rules(self.decisions["Pricing.fill"]))
        statements = list(self.bodies["filled"].body().statements())
        fill = _uncast(statements[1].expression())
        self.assertEqual(("fill", "shared"), (fill.name(), fill.dispatch()))
        self.assertEqual(["java.util.List<java.lang.String>", "java.lang.String"], list(fill.parameterTypes()))
        label_of = _uncast(_uncast(statements[2].value()).right())
        self.assertEqual(("label_of", "java"), (label_of.name(), label_of.dispatch()))  # a tuple is not updated in place
        self.assertEqual((2, 0), (self.bodies["filled"].stats().javaCalls(), self.bodies["filled"].stats().bridgeCalls()))
        # a callee that is not compiled is called through the Python object, which hands it the caller's list
        self.assertEqual("SKIPPED", self.decisions["Pricing.fill_rounded"].outcome().name())
        fill_rounded = _uncast(list(self.bodies["filled_rounded"].body().statements())[1].expression())
        self.assertEqual(("fill_rounded", "python"), (fill_rounded.name(), fill_rounded.dispatch()))
        # each decided once: pong when ping's lowering asks for it, which calls ping back while ping's
        # decision is under way, so through the Python object; ping calls pong's shared entry
        names = [decision.qualifiedName() for decision in self.planner.decisions]
        self.assertEqual((1, 1), (names.count("Pricing.ping"), names.count("Pricing.pong")))
        self.assertLess(names.index("Pricing.pong"), names.index("Pricing.ping"))
        ping = _uncast(_uncast(list(self.bodies["ping"].body().statements())[-1].value()).then())
        pong = _uncast(_uncast(list(self.bodies["pong"].body().statements())[-1].value()).then())
        self.assertEqual([("pong", "shared"), ("ping", "python")], [(ping.name(), ping.dispatch()), (pong.name(), pong.dispatch())])
        via_property = _uncast(list(self.bodies["via_property"].body().statements())[0].value())
        self.assertEqual("doubled", via_property.left().property())
        self.assertEqual("double", via_property.left().type())
        self.assertTrue(via_property.left().accessor())  # read through the Python object, never a Java field

    def test_self_properties_are_read_through_the_stub(self):
        with_rate = self.bodies["with_rate"]
        product = list(with_rate.body().statements())[0].value()
        self.assertEqual("rate", product.right().property())
        self.assertEqual("double", product.right().type())
        self.assertFalse(product.right().accessor())
        self.assertEqual(1, with_rate.stats().bridgeCalls())

    def test_constructs_without_a_lowering_are_skipped_with_their_reason(self):
        expectations = {
            "builtin": "python-builtin-not-lowered",
            "power": "unbounded-integer-op",
            "retyped": "unknown-type",
            "falls_through": "unknown-type",
            "maybe_unbound": "unsupported-statement",
            "maybe": "unsupported-expression",
            "switched": "java-reserved-name",
            "reserved_each": "java-reserved-name",
            "reserved_range": "java-reserved-name",
            "reserved_items": "java-reserved-name",
            "reserved_catch": "java-reserved-name",
            "leaked": "unsupported-statement",
            "raises_python": "python-exception",
            "shadowed": "python-exception",  # without Java facts the exception types are unknown; with them the order is refused
            "tried": "unsupported-statement",
            "maybe_missing": "python-builtin-not-lowered",
            "crossed": "unsupported-expression",
            "charred": "unsupported-expression",
            "mixed_local": "unknown-type",
            "hinted_float": "unknown-type",
            "mixed_conditional": "unsupported-expression",
            "float_power": "unsupported-expression",
            "maybe_concat": "unknown-type",
            "mixed_max": "unsupported-expression",
            "int_default": "unsupported-expression",
            "doubled_or": "unsupported-expression",
        }
        for name, rule in expectations.items():
            decision = self.decisions[f"Pricing.{name}"]
            self.assertEqual("SKIPPED", decision.outcome().name(), name)
            self.assertEqual(rule, decision.reasons()[0].rule(), f"{name}: {[(r.rule(), r.message()) for r in decision.reasons()]}")
            self.assertIsNotNone(decision.reasons()[0].span(), name)
        # the conditional would test and then yield the @property: its getter would run twice
        self.assertIn("getter twice", self.decisions["Pricing.doubled_or"].reasons()[0].message())
        self.assertEqual("local [value] is a [long] and then a [java.lang.String]", self.decisions["Pricing.retyped"].reasons()[0].message())
        self.assertEqual("the function does not return a value on every path", self.decisions["Pricing.falls_through"].reasons()[0].message())
        # a loop variable is a Java local too
        self.assertEqual("local [new] cannot be declared in Java", self.decisions["Pricing.reserved_each"].reasons()[0].message())
        self.assertEqual("local [int] cannot be declared in Java", self.decisions["Pricing.reserved_range"].reasons()[0].message())
        self.assertEqual("local [new] cannot be declared in Java", self.decisions["Pricing.reserved_items"].reasons()[0].message())
        # and so is the variable of an except clause
        self.assertEqual("local [new] cannot be declared in Java", self.decisions["Pricing.reserved_catch"].reasons()[0].message())

    def test_every_refused_statement_is_a_reason(self):
        # the lowering goes on after a refused statement; a read of a local whose assignment was
        # refused is not a reason of its own
        decision = self.decisions["Pricing.several"]
        self.assertEqual("SKIPPED", decision.outcome().name())
        self.assertEqual(["unbounded-integer-op", "unsupported-expression", "unsupported-expression"], rules(decision),
                         [(r.rule(), r.message()) for r in decision.reasons()])
        start = decision.span().line()  # the three statements below the def
        self.assertEqual([start + 1, start + 2, start + 3], [reason.span().line() for reason in decision.reasons()])
        self.assertNotIn("several", self.bodies)

    def test_static_methods_compile_into_their_static_bridge(self):
        decision = self.decisions["Pricing.helper"]
        self.assertEqual("COMPILED", decision.outcome().name(), rules(decision))
        self.assertTrue(self.bodies["helper"].staticMethod())
        self.assertFalse(self.bodies["helper"].moduleLevel())

    def test_loops_lower_with_flags_for_break_and_continue(self):
        summed = self.bodies["summed"]
        self.assertEqual("COMPILED", self.decisions["Pricing.summed"].outcome().name())
        self.assertEqual("COMPILED", self.decisions["Pricing.relooped"].outcome().name())
        self.assertEqual("local [result] is assigned in the try block and read after it", self.decisions["Pricing.tried"].reasons()[0].message())
        statements = list(summed.body().statements())
        loop = statements[1]
        self.assertEqual("i", loop.variable())
        self.assertTrue(loop.hasBreak())
        self.assertTrue(loop.hasContinue())
        self.assertEqual(1, loop.start().value())
        self.assertEqual(2, loop.step().value())
        countdown = self.bodies["countdown"]
        statements = list(countdown.body().statements())
        self.assertEqual("n_", statements[0].name())  # the reassigned parameter lives in a local of its own
        loop = statements[2]
        self.assertEqual(">", loop.test().op())
        self.assertEqual("n_", loop.test().left().name())
        self.assertFalse(loop.hasBreak())
        self.assertEqual("COMPILED", self.decisions["Pricing.loops"].outcome().name())
        self.assertEqual("COMPILED", self.decisions["Pricing.guarded_by_java"].outcome().name())
        tried = list(self.bodies["guarded_by_java"].body().statements())[1]  # after the shadow of n
        self.assertIsNotNone(tried.finallyBody())

    def test_collections_and_strings_lower_to_helpers(self):
        for name in ("collected", "indexed", "priced", "parsed"):
            self.assertEqual("COMPILED", self.decisions[f"Pricing.{name}"].outcome().name(), f"{name}: {[(r.rule(), r.message()) for r in self.decisions[f'Pricing.{name}'].reasons()]}")
        collected = self.bodies["collected"]
        self.assertEqual("java.util.List<java.lang.String>", collected.returnType())
        statements = list(collected.body().statements())
        self.assertEqual("names_", statements[0].name())  # the list parameter is worked on as a copy
        self.assertEqual("copy", statements[0].value().name())
        self.assertEqual("picked", statements[1].name())
        self.assertEqual("list", statements[1].value().name())
        indexed = list(self.bodies["indexed"].body().statements())  # [0] is the copy of the list parameter
        self.assertEqual("long", indexed[1].type())
        self.assertEqual("at", indexed[1].value().operand().name())
        priced = list(self.bodies["priced"].body().statements())  # [0] is the copy of the dict parameter
        self.assertEqual("contains", priced[1].test().name())
        self.assertEqual("item", list(priced[1].then().statements())[0].value().operand().name())
        parsed = list(self.bodies["parsed"].body().statements())
        self.assertEqual("java.util.List<java.lang.String>", parsed[0].value().type())
        self.assertEqual("max", parsed[-1].value().operand().name())
        self.assertEqual("InvokeJava", parsed[-1].value().operand().getClass().getSimpleName())  # Math.max of longs
        # floats keep the earlier argument unless a later one is strictly greater (smaller), as Python does with NaN and -0.0
        float_max = list(self.bodies["float_max"].body().statements())[0].value()
        self.assertEqual(["Helper", "max"], [float_max.left().getClass().getSimpleName(), float_max.left().name()])
        self.assertEqual(["Helper", "min"], [float_max.right().getClass().getSimpleName(), float_max.right().name()])
        counted = list(self.bodies["counted"].body().statements())  # [0] and [1] copy the parameters
        self.assertEqual("setItem", counted[2].expression().name())
        appended = list(self.bodies["appended"].body().statements())[1].value()  # after the copy of the parameter
        self.assertEqual("is None", appended.op())
        self.assertEqual("append", appended.left().name())
        self.assertEqual("none", appended.left().type())

    def test_assertions_raise_through_the_helper(self):
        guarded = self.bodies["guarded"]
        statements = list(guarded.body().statements())
        self.assertEqual("If", statements[0].getClass().getSimpleName())
        self.assertEqual("not", statements[0].test().op())
        self.assertEqual(">", statements[0].test().operand().op())
        failure = list(statements[0].then().statements())[0].expression()
        self.assertEqual("assertion", failure.name())
        self.assertEqual(False, list(failure.arguments())[0].value())

    def test_the_assertion_message_is_evaluated_only_when_the_assertion_fails(self):
        statements = list(self.bodies["lazy_message"].body().statements())
        self.assertEqual("If", statements[0].getClass().getSimpleName())
        self.assertIsNone(statements[0].orElse())
        message = list(list(statements[0].then().statements())[0].expression().arguments())[1]
        self.assertEqual("StrJoin", message.getClass().getSimpleName())
        formatted = list(message.parts())[0]  # the f-string, spelled by str()
        self.assertEqual("//", list(formatted.parts())[0].op())

    def test_an_int_attribute_is_updated_in_place(self):
        statements = list(self.bodies["bumped"].body().statements())
        self.assertEqual("PutSelf", statements[0].getClass().getSimpleName())
        self.assertEqual("int", statements[0].type())
        self.assertEqual("+", statements[0].value().operand().op())

    def test_a_none_test_keeps_the_value_it_tests(self):
        returned = list(self.bodies["rate_is_none"].body().statements())[0].value()
        self.assertEqual("Compare", returned.getClass().getSimpleName())
        self.assertEqual("is None", returned.op())
        self.assertEqual("java.lang.Double", returned.left().type())
        self.assertEqual("SelfProperty", returned.left().operand().getClass().getSimpleName())
        # a parameter of a number is never None, and reading it twice is reading it once
        returned = list(self.bodies["n_is_none"].body().statements())[0].value()
        self.assertEqual("Const", returned.getClass().getSimpleName())
        self.assertEqual(False, returned.value())

    def test_a_str_that_may_be_null_is_concatenated_through_the_helper(self):
        returned = list(self.bodies["concat"].body().statements())[0].value()
        self.assertEqual("Binary", returned.getClass().getSimpleName())
        self.assertEqual("concat", returned.op())
        self.assertEqual("Helper", returned.left().getClass().getSimpleName())
        self.assertEqual("concat", returned.left().name())
        self.assertEqual("Param", list(returned.left().arguments())[0].getClass().getSimpleName())
        self.assertIn("may be None", self.decisions["Pricing.maybe_concat"].reasons()[0].message())

    def test_an_int_and_a_float_compare_exactly(self):
        returned = list(self.bodies["exact_compare"].body().statements())[0].value()
        self.assertEqual(">", returned.op())
        self.assertEqual("compare", returned.left().name())
        self.assertEqual(0.0, returned.right().value())
        # a literal a double holds exactly compares as a double
        returned = list(self.bodies["literal_compare"].body().statements())[0].value()
        self.assertEqual(">", returned.op())
        self.assertEqual("Cast", returned.right().getClass().getSimpleName())


class DelegationTest(unittest.TestCase):
    def test_compiled_functions_delegate_to_the_bound_java_object(self):
        from micronaut_static import apply_delegation
        tree = ast.parse('''
class Calc:
    """The calculator."""

    def label(self, count: int, name: str = "x") -> str:
        """Labels."""
        return f"{count} x {name}"

    def other(self) -> int:
        return 1

    class Inner:
        def run(self, n: int) -> int:
            return n
''')
        targets = ["Calc#label#owner=app.Calc#kinds=int,str#retry#python-exceptions", "Calc$Inner#run#owner=app.Calc$Inner#kinds=long#once",
                   "Missing#nothing#owner=app.Missing#kinds=#retry", "Calc#other#owner=app.Calc"]
        self.assertEqual(2, apply_delegation(tree, targets))
        self.assertEqual(0, apply_delegation(tree, targets))  # already rewritten
        source = ast.unparse(tree)
        self.assertIn("__mn_java = __class__.__micronaut_compiled__", source)
        self.assertIn("__mn_java = __mn_java.call(self, 'app.Calc', 'label', (count, name), ('int', 'str'), True)", source)
        self.assertIn("return __mn_java[0]", source)
        self.assertIn("__mn_java = __mn_java.call(self, 'app.Calc$Inner', 'run', (n,), ('long',), False)", source)
        self.assertNotIn("__dict__", source)
        # the Java exception of a compiled body reaches the Python caller as the Python exception it carries,
        # when the target says so (#python-exceptions: the body calls no Java code outside the compilation)
        self.assertEqual(1, source.count("except BaseException as __mn_java_e:"))
        self.assertIn("__mn_java_p = _mn_python_exception(__mn_java_e)", source)
        self.assertNotRegex(source, r"raise .* from ")  # the Python exception keeps its own cause and context
        self.assertIn("def _mn_python_exception(error):", source)
        self.assertEqual(["_mn_python_class", "_mn_python_exception"], [tree.body[3].name, tree.body[4].name])  # the helpers precede the class
        calc = next(node for node in tree.body if isinstance(node, ast.ClassDef))
        self.assertIsInstance(calc.body[0], ast.Expr)  # the class docstring stays first
        self.assertEqual("__micronaut_compiled__", calc.body[1].targets[0].id)
        self.assertEqual(1, sum(1 for statement in calc.body if isinstance(statement, ast.Assign)))
        label = calc.body[2]
        self.assertIsInstance(label.body[0], ast.Expr)  # the docstring stays first
        self.assertIsInstance(label.body[1], ast.Assign)
        self.assertIsInstance(label.body[2], ast.If)
        self.assertIsInstance(label.body[2].body[0], ast.Assign)  # the Python exception, None until a Java one carries it
        self.assertIsInstance(label.body[2].body[1], ast.Try)  # the call of the registry, translating its exception
        self.assertEqual(label.lineno, label.body[1].lineno)
        other = calc.body[3]
        self.assertIsInstance(other.body[0], ast.Return)  # a target without its kinds is not delegated
        inner = next(node for node in calc.body if isinstance(node, ast.ClassDef)).body[1]
        self.assertIsInstance(inner.body[1].body[0], ast.Assign)  # untranslated: the call of the registry as it is
        self.assertIsInstance(inner.body[1].body[1], ast.If)
        compile(tree, "delegated.py", "exec")

    def test_static_methods_and_module_functions_delegate_to_the_generated_class(self):
        from micronaut_static import apply_delegation
        tree = ast.parse('''
"""The module."""
from __future__ import annotations


def helper(n: int) -> list[int]:
    return [n]


def counted(n: int) -> int:
    return n


class Calc:
    @staticmethod
    def twice(n: int) -> int:
        return n * 2

    def other(self) -> int:
        return 1
''')
        targets = ["#helper#static=pkg.Module#kinds=long#retry#list", "Calc#twice#static=pkg.Calc#kinds=long#retry",
                   "#counted#static=pkg.Module#kinds=long#once"]
        self.assertEqual(3, apply_delegation(tree, targets))
        self.assertEqual(0, apply_delegation(tree, targets))  # already rewritten
        source = ast.unparse(tree)
        self.assertIn("def _mn_static_class(name):", source)
        self.assertIn("def _mn_static_call(name, method, arguments, kinds, retry=True, translated=False):", source)
        self.assertIn("__mn_java = _mn_static_call('pkg.Module', 'helper', (n,), ('long',))", source)
        self.assertIn("return list(__mn_java[0])", source)
        self.assertIn("__mn_java = _mn_static_call('pkg.Calc', 'twice', (n,), ('long',))", source)
        self.assertIn("return __mn_java[0]", source)
        self.assertIsInstance(tree.body[0], ast.Expr)  # the docstring stays first
        self.assertIsInstance(tree.body[1], ast.ImportFrom)  # then the __future__ import
        self.assertIsInstance(tree.body[2], ast.Assign)  # then the lookup's cache
        self.assertIsInstance(tree.body[3], ast.FunctionDef)
        self.assertEqual("_mn_static_class", tree.body[3].name)
        self.assertEqual("_mn_static_call", tree.body[4].name)
        # a static body that cannot be run again in Python runs once, its failures raised as Python's
        self.assertIn("__mn_java = _mn_static_call('pkg.Module', 'counted', (n,), ('long',), False, False)", source)
        compile(tree, "delegated.py", "exec")

    def test_a_static_delegation_runs_the_python_body_when_the_generated_class_is_missing(self):
        import sys
        import types
        from micronaut_static import apply_delegation
        tree = ast.parse("def helper(n: int) -> list[int]:\n    return [n + 1]\n")
        self.assertEqual(1, apply_delegation(tree, ["#helper#static=pkg.Missing#kinds=long#retry#list"]))
        namespace = {}
        exec(compile(tree, "fallback.py", "exec"), namespace)
        # the class is not on the class path: the lookup fails once, is cached, and the original body runs
        self.assertEqual([4], namespace["helper"](3))
        self.assertEqual({"pkg.Missing": None}, namespace["_mn_static_classes"])
        self.assertEqual([5], namespace["helper"](4))

        class Generated:
            @staticmethod
            def helper(n):
                if n < 0:
                    raise ValueError("the Java body failed")
                return (n * 100,)

        # the runtime's check of the arguments: an int of a long's range
        runtime = types.ModuleType("micronaut_runtime")
        runtime._micronaut_fits = lambda value, kind: kind == "long" and type(value) is int and -2 ** 63 <= value < 2 ** 63
        previous = sys.modules.get("micronaut_runtime")
        sys.modules["micronaut_runtime"] = runtime
        try:
            # once found, the static Java method runs, its collection converted for the Python caller
            namespace["_mn_static_classes"]["pkg.Missing"] = Generated
            self.assertEqual([300], namespace["helper"](3))
            # an argument the Java parameter does not hold as it is, or a failure of the Java body: the Python body runs
            self.assertEqual([2 ** 64 + 1], namespace["helper"](2 ** 64))
            self.assertEqual([True + 1], namespace["helper"](True))
            self.assertEqual([0], namespace["helper"](-1))
        finally:
            if previous is None:
                del sys.modules["micronaut_runtime"]
            else:
                sys.modules["micronaut_runtime"] = previous

    def test_a_plain_class_of_the_compilation_is_checked_by_the_class_the_hint_names(self):
        from micronaut_static import apply_delegation
        tree = ast.parse('''
class User:
    pass


class Greeter:
    def greet(self, user: "User", label: str) -> str:
        return label
''')
        self.assertEqual(1, apply_delegation(tree, ["Greeter#greet#owner=pkg.Greeter#kinds=python:User,str#retry"]))
        source = ast.unparse(tree)
        self.assertIn("(_mn_python_class('User', 'User'), 'str')", source)
        namespace = {}
        exec(compile(tree, "plain.py", "exec"), namespace)
        # the class itself, by the name the hint gives it in the module; another class of that name is not it
        self.assertEqual(("python", namespace["User"]), namespace["_mn_python_class"]("User", "User"))
        self.assertIsNone(namespace["_mn_python_class"]("User", "Other"))
        self.assertIsNone(namespace["_mn_python_class"]("Missing.User", "User"))

    def test_a_static_body_with_side_effects_runs_once_and_raises_its_failure(self):
        import sys
        import types
        from micronaut_static import apply_delegation
        tree = ast.parse("def counted(n: int) -> int:\n    return n + 1\n")
        self.assertEqual(1, apply_delegation(tree, ["#counted#static=pkg.Counted#kinds=long#once"]))
        namespace = {}
        exec(compile(tree, "once.py", "exec"), namespace)
        calls = []

        class Generated:
            @staticmethod
            def counted(n):
                calls.append(n)
                if n < 0:
                    raise ValueError("the Java body failed")
                return n * 100

        runtime = types.ModuleType("micronaut_runtime")
        runtime._micronaut_fits = lambda value, kind: kind == "long" and type(value) is int and -2 ** 63 <= value < 2 ** 63
        previous = sys.modules.get("micronaut_runtime")
        sys.modules["micronaut_runtime"] = runtime
        try:
            namespace["_mn_static_classes"]["pkg.Counted"] = Generated
            self.assertEqual(300, namespace["counted"](3))
            # the failure reaches the caller, raised outside the handler: no context of its own, and the Python body does not run
            with self.assertRaises(ValueError) as raised:
                namespace["counted"](-1)
            self.assertIsNone(raised.exception.__context__)
            self.assertEqual([3, -1], calls)
            # an argument the Java parameter does not take still runs the Python body
            self.assertEqual(2 ** 64 + 1, namespace["counted"](2 ** 64))
        finally:
            if previous is None:
                del sys.modules["micronaut_runtime"]
            else:
                sys.modules["micronaut_runtime"] = previous

    def test_the_python_exception_of_a_java_body_keeps_its_cause_and_context(self):
        from micronaut_static import apply_delegation
        # a body with side effects is not run again in Python: its failure reaches the caller
        tree = ast.parse("class Calc:\n    def helper(self, n: int) -> int:\n        return n\n")
        apply_delegation(tree, ["Calc#helper#owner=pkg.Calc#kinds=long#once#python-exceptions"])
        namespace = {}
        exec(compile(tree, "raised.py", "exec"), namespace)

        class Carrier(Exception):
            """A Java exception carrying the Python exception it was created from."""

            def __init__(self, carried):
                super().__init__()
                self.carried = carried

            def asPolyglotValue(self):
                return self.carried

        cause = KeyError("cause")

        class Registry:
            """Every object is bound; its Java body fails with the Java exception of a Python one."""

            def call(self, instance, owner, method, arguments, kinds, retry):
                carried = ValueError(f"boom {arguments[0]}")
                if arguments[0] > 1:
                    carried.__cause__ = cause
                raise Carrier(carried)

        namespace["Calc"].__micronaut_compiled__ = Registry()
        calc = namespace["Calc"]()
        with self.assertRaises(ValueError) as raised:
            calc.helper(1)
        self.assertEqual("boom 1", str(raised.exception))
        self.assertIsNone(raised.exception.__context__)  # not the Java exception it crossed in
        self.assertFalse(raised.exception.__suppress_context__)
        with self.assertRaises(ValueError) as raised:
            calc.helper(2)
        self.assertIs(cause, raised.exception.__cause__)
        handled = IndexError("handled")
        try:
            try:
                raise handled
            except IndexError:
                calc.helper(1)
        except ValueError as error:
            self.assertIs(handled, error.__context__)  # raised while the caller handles another exception, as in Python

    def test_a_body_calling_java_code_raises_the_java_exception_as_it_is(self):
        from micronaut_static import apply_delegation
        # without #python-exceptions the body calls Java code outside the compilation: a Python exception
        # raised behind it crossed Java code, which a Python caller of the Python body sees as the Java class
        tree = ast.parse("class Calc:\n    def helper(self, n: int) -> int:\n        return n\n")
        apply_delegation(tree, ["Calc#helper#owner=pkg.Calc#kinds=long#once"])
        namespace = {}
        exec(compile(tree, "crossed.py", "exec"), namespace)

        class Carrier(Exception):
            """A Java exception carrying the Python exception it was created from."""

            def asPolyglotValue(self):
                return ValueError("carried")

        class Registry:
            def call(self, instance, owner, method, arguments, kinds, retry):
                raise Carrier()

        namespace["Calc"].__micronaut_compiled__ = Registry()
        with self.assertRaises(Carrier):
            namespace["Calc"]().helper(1)

    def test_the_temporary_of_the_rewrite_never_shadows_a_name_of_the_function(self):
        from micronaut_static import apply_delegation
        tree = ast.parse('''
class Calc:
    def echo(self, __mn_java: str) -> str:
        return __mn_java

    def marked(self) -> int:
        __mn_java = 1
        return __mn_java
''')
        targets = ["Calc#echo#owner=app.Calc#kinds=str#retry", "Calc#marked#owner=app.Calc#kinds=#retry"]
        self.assertEqual(2, apply_delegation(tree, targets))
        self.assertEqual(0, apply_delegation(tree, targets))
        source = ast.unparse(tree)
        self.assertIn("__mn_java_1 = __class__.__micronaut_compiled__", source)
        self.assertIn("__mn_java_1 = __mn_java_1.call(self, 'app.Calc', 'echo', (__mn_java,), ('str',), True)", source)
        self.assertIn("__mn_java_1 = __mn_java_1.call(self, 'app.Calc', 'marked', (), (), True)", source)
        compile(tree, "delegated.py", "exec")

    def test_each_rewritten_method_calls_the_body_of_the_class_it_is_defined_in(self):
        from micronaut_static import apply_delegation
        tree = ast.parse('''
class A:
    def m(self) -> str:
        return "python A"


class B(A):
    def m(self) -> str:
        return "python B"

    def n(self) -> str:
        return super().m()
''')
        apply_delegation(tree, ["A#m#owner=app.A#kinds=#retry", "B#m#owner=app.B#kinds=#retry"])
        calls = []

        class Registry:
            """Binds every object: the body of each class answers with its owner's name."""

            def call(self, instance, owner, method, arguments, kinds, retry):
                calls.append(owner)
                return (f"java {owner}",)

        namespace = {}
        exec(compile(tree, "delegated.py", "exec"), namespace)
        b = namespace["B"]()
        # nothing is bound: the Python bodies run
        self.assertEqual("python A", b.n())
        namespace["A"].__micronaut_compiled__ = Registry()
        namespace["B"].__micronaut_compiled__ = namespace["A"].__micronaut_compiled__
        self.assertEqual("java app.B", b.m())
        self.assertEqual("java app.A", b.n())  # super().m() runs A's body
        self.assertEqual(["app.B", "app.A"], calls)
        self.assertNotIn("__micronaut_compiled__", vars(b))

    def test_a_function_whose_parameters_the_java_body_does_not_take_positionally_is_not_rewritten(self):
        from micronaut_static import apply_delegation
        tree = ast.parse('''
class Calc:
    def keyword(self, *, n: int) -> int:
        return n
''')
        self.assertEqual(0, apply_delegation(tree, ["Calc#keyword#owner=app.Calc#kinds=int#retry"]))

    def test_a_collection_the_java_body_returns_reaches_a_python_caller_as_a_python_one(self):
        from micronaut_static import apply_delegation
        tree = ast.parse('''
class Calc:
    def names(self) -> list[str]:
        return ["python"]

    def prices(self) -> dict[str, int]:
        return {"python": 1}
''')
        self.assertEqual(2, apply_delegation(tree, ["Calc#names#owner=app.Calc#kinds=#once#list", "Calc#prices#owner=app.Calc#kinds=#once#dict"]))

        class JavaMap:
            """A Java map, read through its interop members."""

            def keySet(self):
                return ["java"]

            def get(self, key):
                return 2

        class Registry:
            """Binds every object: the Java bodies answer with Java collections."""

            def call(self, instance, owner, method, arguments, kinds, retry):
                return (("java",) if method == "names" else JavaMap(),)

        namespace = {}
        exec(compile(tree, "delegated.py", "exec"), namespace)
        calc = namespace["Calc"]()
        namespace["Calc"].__micronaut_compiled__ = Registry()
        self.assertEqual(["java"], calc.names())
        self.assertEqual({"java": 2}, calc.prices())
    def test_a_private_method_delegates_by_the_name_the_java_delegate_has(self):
        from micronaut_static import apply_delegation
        tree = ast.parse('''
class Calc:
    def __helper(self, n: int) -> int:
        return n
''')
        self.assertEqual(1, apply_delegation(tree, ["Calc#__helper#owner=app.Calc#kinds=long#once"]))
        source = ast.unparse(tree)
        # the registry looks the Java method up by its name: an attribute read would be mangled to
        # _Calc__helper inside the class body
        self.assertIn("__mn_java.call(self, 'app.Calc', '__helper', (n,), ('long',), False)", source)
        self.assertNotIn("__mn_java.__helper", source)


SIBLINGS = '''
from jakarta.inject import Singleton


@Singleton
class Base:
    def __secret(self, n: int) -> int:
        return n

    def helper(self, n: int) -> int:
        return n + 1

    def kept(self, n: int) -> int:
        return n

    def run(self, n: int) -> int:
        return self.__secret(n) + self.helper(n) + self.kept(n)

    def checked(self, n: int) -> bool:
        return self.helper(n) is None

    def counted(self) -> int:
        return self.__count

    def gathered(self) -> int:
        xs: list[str] = []
        self.gather(xs)
        self.keep(xs)
        return len(xs)

    def gather(self, xs: list[str]) -> None:
        xs.append("base")

    def keep(self, xs: list[str]) -> None:
        xs.append("kept")


class Inheriting(Base):
    def kept_here(self) -> int:
        xs: list[str] = []
        self.keep(xs)
        return len(xs)


class Overriding(Inheriting):
    def helper(self, n: int) -> int:
        return n * 2

    def gather(self, xs: list[str]) -> None:
        xs.append("overriding")
'''


class SiblingTest(unittest.TestCase):
    def setUp(self):
        self.decisions, self.planner = plan(SIBLINGS, MODE_ALL, facts=FakeFacts())
        self.bodies = {(body.className().split(".")[-1], body.methodName()): body for body in self.planner.bodies}
        decision = self.decisions["Base.run"]
        self.assertEqual("COMPILED", decision.outcome().name(), [(r.rule(), r.message()) for r in decision.reasons()])

    def test_a_private_method_is_invoked_by_its_mangled_name(self):
        run = self.bodies[("Base", "run")]
        total = _uncast(list(run.body().statements())[0].value())
        secret = _uncast(_uncast(total.left()).left())
        self.assertEqual("_Base__secret", secret.name())
        self.assertEqual("python", secret.dispatch())

    def test_only_a_subclass_that_overrides_a_method_sends_it_through_python(self):
        run = self.bodies[("Base", "run")]
        total = _uncast(list(run.body().statements())[0].value())
        self.assertEqual("python", _uncast(_uncast(total.left()).right()).dispatch())  # Overriding.helper, a grandchild's
        self.assertEqual("java", _uncast(total.right()).dispatch())  # inherited by every subclass, overridden by none

    def test_a_compiled_sibling_taking_a_list_is_called_virtually(self):
        # Python calls the override of the object's class: an overridden callee is called through the
        # Python object, one no subclass overrides through its shared entry
        statements = list(self.bodies[("Base", "gathered")].body().statements())
        gather, keep = _uncast(statements[1].expression()), _uncast(statements[2].expression())
        self.assertEqual([("gather", "python"), ("keep", "shared")], [(gather.name(), gather.dispatch()), (keep.name(), keep.dispatch())])
        # a method of a base has no shared entry in the subclass's stub
        keep = _uncast(list(self.bodies[("Inheriting", "kept_here")].body().statements())[1].expression())
        self.assertEqual(("keep", "python"), (keep.name(), keep.dispatch()))

    def test_a_none_test_of_a_sibling_result_and_a_mangled_attribute_are_refused(self):
        self.assertEqual(["unsupported-expression"], rules(self.decisions["Base.checked"]))
        self.assertEqual(["unsupported-expression"], rules(self.decisions["Base.counted"]))


CREATED = '''
from micronaut.core.annotation import Creator

class Created:
    @staticmethod
    @Creator
    def create(name: str) -> "Created":
        return Created()

class Plain:
    @staticmethod
    def make() -> "Plain":
        return Plain()
'''


class StaticCreatorTest(unittest.TestCase):
    """A class with a static @Creator gets a generated constructor shaped like the creator, so __init__ cannot be assumed."""

    @classmethod
    def setUpClass(cls):
        cls.decisions, _ = plan(CREATED, MODE_ALL, facts=FakeFacts())

    def test_constructing_a_class_with_a_static_creator_is_refused(self):
        decision = self.decisions["Created.create"]
        self.assertNotEqual("COMPILED", decision.outcome().name())
        messages = [reason.message() for reason in decision.reasons()]
        self.assertTrue(any("static creator [create]" in message for message in messages), messages)

    def test_constructing_a_class_without_a_creator_still_compiles(self):
        self.assertEqual("COMPILED", self.decisions["Plain.make"].outcome().name(), rules(self.decisions["Plain.make"]))


OVERRIDES = '''
from typing import TypeVar, Generic, List, Optional

T = TypeVar("T")

class Holder(Generic[T]):
    def value(self) -> T:
        raise NotImplementedError()

    def describe(self):
        return "holder"

    def label(self) -> str:
        return "holder"

    def ratio(self, scale: int) -> int:
        return scale

    def named(self, count: int) -> int:
        return count

    def listed(self, values: List[int]) -> int:
        return len(values)

    def maybe(self, count: int) -> int:
        return count

class IntHolder(Holder[int]):
    def value(self) -> int:
        return 42

    def describe(self) -> int:
        return 1

    def label(self) -> str:
        return "int holder"

    def ratio(self, scale: int, offset: int = 0) -> int:
        return scale + offset

    def named(self, total: int) -> int:
        return total + 1

    def listed(self, values: list[int]) -> int:
        return len(values) + 1

    def maybe(self, count: Optional[int]) -> int:
        return 0 if count is None else count
'''


class OverriddenMethodTest(unittest.TestCase):
    """A method the subclass overrides with a signature Java cannot repeat stays on the Python object."""

    @classmethod
    def setUpClass(cls):
        cls.decisions, _ = plan(OVERRIDES, MODE_ALL, facts=FakeFacts())

    def test_an_override_with_another_return_hint_keeps_the_base_method_dynamic(self):
        for name in ("Holder.value", "Holder.describe"):
            decision = self.decisions[name]
            self.assertEqual("NOT_CANDIDATE", decision.outcome().name(), name)
            self.assertIn("overridden-method", rules(decision), name)
            self.assertIn("[IntHolder] overrides the method", decision.reasons()[rules(decision).index("overridden-method")].message())

    def test_an_override_with_another_parameter_list_keeps_the_base_method_dynamic(self):
        self.assertIn("overridden-method", rules(self.decisions["Holder.ratio"]))

    def test_an_override_repeating_the_signature_leaves_the_base_method_compilable(self):
        self.assertEqual("COMPILED", self.decisions["Holder.label"].outcome().name())
        self.assertEqual("COMPILED", self.decisions["IntHolder.label"].outcome().name())

    def test_parameter_names_and_the_spelling_of_a_hint_are_no_part_of_the_signature(self):
        # a renamed parameter, or List[int] for list[int], declares the same Java method: an override
        for name in ("Holder.named", "Holder.listed"):
            self.assertNotIn("overridden-method", rules(self.decisions[name]), name)
            self.assertEqual("COMPILED", self.decisions[name].outcome().name(), (name, rules(self.decisions[name])))

    def test_an_override_taking_none_as_well_keeps_the_base_method_dynamic(self):
        self.assertIn("overridden-method", rules(self.decisions["Holder.maybe"]))

    def test_the_override_itself_is_judged_on_its_own_signature(self):
        self.assertNotIn("overridden-method", rules(self.decisions["IntHolder.describe"]))
        self.assertNotIn("overridden-method", rules(self.decisions["IntHolder.value"]))


SEMANTICS = '''
class Numbers:
    def truncated(self, value: float) -> int:
        return int(value)

    def widened(self, value: int) -> float:
        return float(value)

    def mixed(self) -> str:
        return str([1, 2.5])

    def pair(self) -> str:
        return str((1, 2))

    def frozen(self, values: list[int]) -> str:
        return str(tuple(values))
'''


class PythonSemanticsTest(unittest.TestCase):
    """Where a Java operation would answer something Python does not, the lowering calls a helper instead."""

    @classmethod
    def setUpClass(cls):
        cls.decisions, cls.planner = plan(SEMANTICS, MODE_ALL, facts=FakeFacts())
        cls.bodies = {body.methodName(): body for body in cls.planner.bodies}

    def _returned(self, name):
        self.assertEqual("COMPILED", self.decisions[f"Numbers.{name}"].outcome().name(), rules(self.decisions[f"Numbers.{name}"]))
        return _uncast(list(self.bodies[name].body().statements())[-1].value())  # the return, after any parameter copy

    def _helper(self, expression, name):
        """The helper call of the given name within the expression, through casts, receivers and arguments."""
        expression = _uncast(expression)
        if expression.getClass().getSimpleName() == "Helper" and expression.name() == name:
            return expression
        for accessor in ("receiver", "operand", "left", "right"):
            if hasattr(expression, accessor):
                nested = getattr(expression, accessor)()
                if nested is not None:
                    found = self._helper(nested, name)
                    if found is not None:
                        return found
        for accessor in ("arguments", "parts"):
            if hasattr(expression, accessor):
                for nested in getattr(expression, accessor)():
                    found = self._helper(nested, name)
                    if found is not None:
                        return found
        return None

    def test_int_of_a_float_raises_on_nan_and_infinity_through_the_helper(self):
        returned = self._returned("truncated")
        self.assertEqual("Helper", returned.getClass().getSimpleName(), returned)
        self.assertEqual("toInt", returned.name())
        self.assertEqual("double", list(returned.arguments())[0].type())

    def test_float_of_an_int_is_a_cast(self):
        returned = list(self.bodies["widened"].body().statements())[0].value()
        self.assertEqual("Cast", returned.getClass().getSimpleName(), returned)
        self.assertEqual("double", returned.type())

    def test_a_literal_mixing_ints_and_floats_keeps_each_element_boxed(self):
        literal = self._helper(self._returned("mixed"), "list")
        self.assertIsNotNone(literal, self._returned("mixed"))
        self.assertEqual("java.util.List<java.lang.Object>", literal.type())

    def test_a_tuple_literal_and_a_tuple_copy_build_tuples(self):
        self.assertIsNotNone(self._helper(self._returned("pair"), "tuple"), self._returned("pair"))
        self.assertIsNotNone(self._helper(self._returned("frozen"), "copyOfTuple"), self._returned("frozen"))


class FixedFacts(FakeFacts):
    """The facts of a compilation whose classes are introspected only when named so."""

    def __init__(self, introspected=()):
        self.introspected = set(introspected)

    def isIntrospected(self, name):
        return name in self.introspected


FIXED = '''
class Repo:
    def __init__(self, base: int):
        self.base = base

    def find(self, n: int) -> int:
        return n + self.base


class Service:
    def __init__(self, rate: float, name: str, repo: Repo, count: int, items: list[str]):
        """Every attribute is assigned here and only read afterwards."""
        self.rate = rate
        self.name = name
        self.repo = repo
        self.count = count
        self.items = items

    def total(self, n: int) -> float:
        return n * self.rate

    def label(self) -> str:
        return self.name + str(self.count)

    def found(self, n: int) -> int:
        return self.repo.find(n)

    def listed(self) -> int:
        return len(self.items)


class Counter:
    def __init__(self, start: int):
        self.start = start
        self.calls = 0

    def bump(self) -> None:
        self.calls += 1

    def read(self) -> int:
        return self.start


class Patched:
    def __init__(self, factor: float, limit: int):
        self.factor = factor
        self.limit = limit

    def total(self, n: int) -> float:
        return n * self.factor

    def capped(self, n: int) -> int:
        return min(n, self.limit)


def reset(patched: Patched) -> None:
    patched.factor = 2.0


class Named:
    def __init__(self, bound: int, size: int):
        self.bound = bound
        self.size = size

    def capped(self, n: int) -> int:
        return min(n, self.bound) + self.size


def tweak(named: Named) -> None:
    setattr(named, "bound", 3)


class Base:
    def __init__(self, rate: float):
        self.rate = rate

    def total(self, n: int) -> float:
        return n * self.rate


class Derived(Base):
    pass


class Guarded:
    def __init__(self, rate: float):
        self.rate = rate

    def __setattr__(self, name, value):
        object.__setattr__(self, name, value)

    def total(self, n: int) -> float:
        return n * self.rate


class Later:
    def __init__(self, rate: float):
        self.rate = rate

        def change():
            self.rate = 2.0
        self.change = change

    def total(self, n: int) -> float:
        return n * self.rate


class Updating:
    def __init__(self, rate: float):
        self.rate = rate

    def update(self, name: str, value: float) -> None:
        super().__setattr__(name, value)

    def total(self, n: int) -> float:
        return n * self.rate


class Declared:
    rate: float = 1.0

    def __init__(self, rate: float):
        self.rate = rate

    def total(self, n: int) -> float:
        return n * self.rate
'''


def _self_reads(body):
    """The reads of attributes of self in a compiled body, by attribute: whether each is fixed."""
    reads = {}
    children = ("body", "statements", "value", "left", "right", "operand", "receiver", "arguments", "test", "then", "orElse", "parts", "expression")

    def visit(node):
        if node is None or isinstance(node, (str, bool, int, float)):
            return
        if hasattr(node, "size") and hasattr(node, "iterator"):
            for element in node:
                visit(element)
            return
        if not hasattr(node, "getClass"):
            return
        if node.getClass().getSimpleName() == "SelfProperty":
            reads[node.property()] = node.fixed()
            return
        for accessor in children:
            if hasattr(node, accessor):
                visit(getattr(node, accessor)())

    visit(body.body())
    return reads


class FixedAttributeTest(unittest.TestCase):
    """Attributes fixed at construction: __init__ assigns them and nothing writes them later, so a stub reads them from Java fields."""

    @classmethod
    def setUpClass(cls):
        cls.decisions, cls.planner = plan(FIXED, MODE_ALL, facts=FixedFacts())
        cls.bodies = {(body.className().split(".")[-1], body.methodName()): body for body in cls.planner.bodies}

    def _body(self, owner, name):
        decision = self.decisions[f"{owner}.{name}"]
        self.assertEqual("COMPILED", decision.outcome().name(), [(r.rule(), r.message()) for r in decision.reasons()])
        return self.bodies[(owner, name)]

    def test_attributes_only_init_assigns_are_read_from_java_fields(self):
        self.assertEqual({"rate": True}, _self_reads(self._body("Service", "total")))
        self.assertEqual({"name": True, "count": True}, _self_reads(self._body("Service", "label")))
        self.assertEqual({"repo": True}, _self_reads(self._body("Service", "found")))  # a plain object of the compilation
        for name in ("total", "label", "found"):
            self.assertEqual(0, self._body("Service", name).stats().bridgeCalls(), name)

    def test_a_collection_is_read_through_the_python_object(self):
        # the boundary copies a Python list: a change in place would not reach a kept copy
        self.assertEqual({"items": False}, _self_reads(self._body("Service", "listed")))
        self.assertEqual(1, self._body("Service", "listed").stats().bridgeCalls())

    def test_a_class_writing_its_attributes_after_construction_keeps_them_in_python(self):
        # each write would report a change: the class keeps every attribute in Python
        self.assertEqual({"start": False}, _self_reads(self._body("Counter", "read")))
        self.assertEqual(1, self._body("Counter", "read").stats().bridgeCalls())

    def test_an_attribute_written_elsewhere_in_the_compilation_is_not_fixed(self):
        # by its name: an assignment on another object may assign the attribute of a class, which no change reports
        self.assertEqual({"factor": False}, _self_reads(self._body("Patched", "total")))
        self.assertEqual({"limit": True}, _self_reads(self._body("Patched", "capped")))

    def test_an_attribute_a_call_names_is_not_fixed(self):
        self.assertEqual({"bound": False, "size": True}, _self_reads(self._body("Named", "capped")))

    def test_a_class_with_a_subclass_a_setattr_a_closure_or_a_declaration_is_not_fixed(self):
        for owner in ("Base", "Guarded", "Later", "Declared", "Updating"):
            self.assertEqual({"rate": False}, _self_reads(self._body(owner, "total")), owner)

    def test_an_introspected_class_or_value_is_not_fixed(self):
        decisions, planner = plan(FIXED, MODE_ALL, facts=FixedFacts(introspected={"pkg.Service", "Service"}))
        bodies = {(body.className().split(".")[-1], body.methodName()): body for body in planner.bodies}
        self.assertEqual({"rate": False}, _self_reads(bodies[("Service", "total")]))
        decisions, planner = plan(FIXED, MODE_ALL, facts=FixedFacts(introspected={"pkg.Repo", "Repo"}))
        bodies = {(body.className().split(".")[-1], body.methodName()): body for body in planner.bodies}
        self.assertEqual({"repo": False}, _self_reads(bodies[("Service", "found")]))
        self.assertEqual({"rate": True}, _self_reads(bodies[("Service", "total")]))

    def test_without_introspection_facts_nothing_is_fixed(self):
        decisions, planner = plan(FIXED, MODE_ALL, facts=FakeFacts())
        bodies = {(body.className().split(".")[-1], body.methodName()): body for body in planner.bodies}
        self.assertEqual({"rate": False}, _self_reads(bodies[("Service", "total")]))

    def test_dict_access_anywhere_in_the_compilation_fixes_nothing(self):
        for escape in ("vars(service)", "service.__dict__", "object.__setattr__(service, attribute, 1)", "setattr(service, attribute, 1)",
                       "Service.__getattribute__ = None", "del Service.__setattr__", "setattr(Service, \"__delattr__\", None)", "Service.__bases__ = ()", "getattr(service, \"__dict__\")[attribute] = 1",
                       "object.__setattr__(service, attribute, \"new\")", "setattr(service, attribute, \"new\")",
                       "mock.patch.object(Service, attribute, \"new\")", "mock.patch(attribute, \"new\")", "__setattr__(service, attribute)"):
            source = FIXED + f"\n\ndef escape(service: Service, attribute: str) -> None:\n    {escape}\n"
            decisions, planner = plan(source, MODE_ALL, facts=FixedFacts())
            bodies = {(body.className().split(".")[-1], body.methodName()): body for body in planner.bodies}
            self.assertEqual({"rate": False}, _self_reads(bodies[("Service", "total")]), escape)

    def test_writes_bypassing_the_reported_setattr_in_the_compilation_unfix_the_attribute(self):
        # the three spellings no __setattr__ of the class sees: the planner keeps the attribute in Python
        for write in ("service.__dict__.update(rate=2.0)", "vars(service)[\"rate\"] = 2.0", "object.__setattr__(service, \"rate\", 2.0)"):
            source = FIXED + f"\n\ndef bypass(service: Service) -> None:\n    {write}\n"
            decisions, planner = plan(source, MODE_ALL, facts=FixedFacts())
            bodies = {(body.className().split(".")[-1], body.methodName()): body for body in planner.bodies}
            self.assertEqual({"rate": False}, _self_reads(bodies[("Service", "total")]), write)

    def test_a_patch_naming_the_attribute_unfixes_it(self):
        for patch in ('mock.patch.object(Service, "rate", 2.0)', 'mock.patch("pkg.Service.rate", 2.0)', 'monkeypatch.setattr(service, "rate", 2.0)', "mock.patch.multiple(service, rate=2.0)"):
            source = FIXED + f"\n\ndef patched(service, mock, monkeypatch) -> None:\n    {patch}\n"
            decisions, planner = plan(source, MODE_ALL, facts=FixedFacts())
            bodies = {(body.className().split(".")[-1], body.methodName()): body for body in planner.bodies}
            self.assertEqual({"rate": False}, _self_reads(bodies[("Service", "total")]), patch)
            self.assertEqual({"name": True, "count": True}, _self_reads(bodies[("Service", "label")]), patch)


OBJECTS = '''
from dataclasses import dataclass


class Plain:
    pass


class Sized:
    def __len__(self) -> int:
        return 0


class Falsy:
    def __bool__(self) -> bool:
        return False


class Derived(Falsy):
    pass


class Widened:
    pass


class Narrowed(Widened):
    __len__ = None


class Spelled:
    def __str__(self) -> str:
        return "spelled"


class Represented:
    def __repr__(self) -> str:
        return "represented"


class Inherited(Represented):
    pass


class Named:
    def __str__(self) -> str:
        return "named"


class Renamed(Named):
    def toString(self) -> str:
        return "renamed"


@dataclass
class Form:
    name: str = ""


class Checks:
    def plain(self, value: Plain) -> bool:
        return not value

    def sized(self, value: Sized) -> bool:
        return not value

    def falsy(self, value: Falsy) -> bool:
        return not value

    def derived(self, value: Derived) -> bool:
        return not value

    def widened(self, value: Widened) -> bool:
        return not value

    def spelled(self, value: Spelled) -> str:
        return str(value)

    def represented(self, value: Represented) -> str:
        return f"{value}"

    def inherited(self, value: Inherited) -> str:
        return str(value)

    def renamed(self, value: Named) -> str:
        return str(value)

    def form(self, value: Form) -> str:
        return f"{value}"

    def unspelled(self, value: Plain) -> str:
        return str(value)
'''


class ObjectsOfTheCompilationTest(unittest.TestCase):
    """Truthiness and str() of an object of a class of the compilation follow what Python resolves."""

    def setUp(self):
        self.decisions, _ = plan(OBJECTS, MODE_ALL, facts=FakeFacts())

    def _decided(self, name):
        decision = self.decisions[f"Checks.{name}"]
        return decision.outcome().name(), rules(decision)

    def test_an_object_without_bool_or_len_is_true_unless_none(self):
        self.assertEqual(("COMPILED", []), self._decided("plain"))

    def test_truthiness_from_bool_or_len_is_refused(self):
        # __len__ and __bool__ of the class, of a base, or of a subclass a value of the class may be
        for name in ("sized", "falsy", "derived", "widened"):
            self.assertEqual(("SKIPPED", ["truthiness-of-java-object"]), self._decided(name), name)

    def test_str_is_compiled_where_the_stub_bridges_to_string(self):
        for name in ("spelled", "represented", "inherited"):
            self.assertEqual(("COMPILED", []), self._decided(name), name)

    def test_str_of_a_class_without_a_source_str_is_refused(self):
        # a dataclass's __repr__ is generated, not in its source; a Python toString takes precedence in the stub
        for name in ("form", "unspelled", "renamed"):
            self.assertEqual(("SKIPPED", ["unsupported-expression"]), self._decided(name), name)



EVENT_LOOP = '''
from dataclasses import dataclass


@dataclass
class Pair:
    left: int
    right: int


class Rejected(Exception):
    pass


class Refused(Exception):
    def __str__(self) -> str:
        return "refused"


class Item:
    def __init__(self, n: int):
        self.n = n


class Point:
    def __init__(self, x: int, y: int):
        self.x = x
        self.y = y


class Origin:
    def __init__(self, x: int, y: int):
        self.x = x
        self.y = y


class Holder:
    def __init__(self, item: Item):
        self.item = item


class Leaf:
    def __init__(self, n: int, item: Item):
        self.n = n
        self.item = item

    def plain(self, a: int) -> int:
        return a + 1

    def fixed(self) -> int:
        return self.n

    def calls_plain(self, a: int) -> int:
        return self.plain(a) + self.fixed()

    def calls_private(self, a: int) -> int:
        return self._private(a)

    def _private(self, a: int) -> int:
        return a

    def raising(self, a: int) -> int:
        if a < 0:
            raise Refused("negative")
        return a

    def calls_raising(self, a: int) -> int:
        return self.raising(a)

    def raising_lazily(self, a: int) -> int:
        if a < 0:
            raise Rejected("negative")
        return a

    def catches_lazily(self, a: int) -> int:
        try:
            if a < 0:
                raise Rejected("negative")
            return a
        except Rejected:
            return 0

    def ping(self, a: int) -> int:
        if a <= 0:
            return 0
        return self.pong(a - 1)

    def pong(self, a: int) -> int:
        return self.ping(a)

    def builds(self, a: int) -> Item:
        return Item(a)

    def builds_point(self, a: int) -> Point:
        return Point(a, a)

    def builds_origin(self) -> Origin:
        return Origin(0, 0)

    def holds(self) -> Holder:
        return Holder(self.item)

    def reads_left(self, pair: Pair) -> int:
        return pair.left

    def reads_right(self, pair: Pair) -> int:
        return pair.right

    def reads_item(self) -> int:
        return self.item.n

    def counts_items(self, items: set[Item]) -> int:
        return len(items)

    def counts_names(self, names: set[str]) -> int:
        return len(names)

    def fill(self, xs: list[str]) -> None:
        xs.append("filled")

    def fills(self) -> int:
        xs: list[str] = []
        self.fill(xs)
        return len(xs)

    def renders(self) -> str:
        values = [self.item, "label"]
        return "value " + str(values[0])

    def renders_name(self, name: str) -> str:
        return "name " + str(name)


class Caller:
    def __init__(self, leaf: Leaf):
        self.leaf = leaf

    def through_leaf(self, a: int) -> int:
        return self.leaf.calls_plain(a)

    def through_private(self, a: int) -> int:
        return self.leaf.calls_private(a)


def twice(n: int) -> int:
    return n * 2


def twice_twice(n: int) -> int:
    return twice(twice(n))
'''


class EventLoopSafetyTest(unittest.TestCase):
    """Which compiled bodies never enter Python: the planner's Ir.PythonEntries, decided over the plan by EventLoopSafety."""

    def setUp(self):
        import java
        self.decisions, self.planner = plan(EVENT_LOOP, MODE_ALL, facts=FixedFacts(introspected=["pkg.Point", "pkg.Pair", "pkg.Holder"]))
        self.bodies = {(body.methodName() if body.moduleLevel() else body.className().rsplit(".", 1)[-1] + "." + body.methodName()): body
                       for body in self.planner.bodies}
        safety = java.type("io.micronaut.python.processing.staticcompile.EventLoopSafety")
        # the stub generator tells which generated constructors only assign Java fields: here Point's and Holder's
        self.safe = set(safety.safeBodies(list(self.planner.bodies), lambda member: member in ("pkg.Point#2", "pkg.Holder#1", "pkg.Pair.left")))

    def _safe(self, name):
        decision = self.decisions[name]
        self.assertEqual("COMPILED", decision.outcome().name(), rules(decision))
        return self.bodies[name].key() in self.safe

    def test_a_body_calling_java_and_compiled_safe_siblings_is_safe(self):
        self.assertTrue(self._safe("Leaf.plain"))
        # the first read of an attribute fixed at construction reaches the Python object once per object
        self.assertTrue(self._safe("Leaf.fixed"))
        self.assertTrue(self._safe("Leaf.calls_plain"))
        # through a compiled method of another object of the compilation
        self.assertTrue(self._safe("Caller.through_leaf"))

    def test_module_functions_calling_compiled_functions_are_safe(self):
        self.assertTrue(self._safe("twice"))
        self.assertTrue(self._safe("twice_twice"))

    def test_a_call_through_the_python_object_is_unsafe_and_so_are_its_callers(self):
        self.assertFalse(self._safe("Leaf.calls_private"))
        self.assertFalse(self._safe("Caller.through_private"))

    def test_a_raise_of_a_python_exception_class_is_unsafe_and_so_are_its_callers(self):
        self.assertFalse(self._safe("Leaf.raising"))
        self.assertFalse(self._safe("Leaf.calls_raising"))

    def test_rendering_an_object_value_is_unsafe(self):
        # an element of a mixed list is an Object, which may be a Python object of the compilation, whose
        # toString runs its __str__
        self.assertFalse(self._safe("Leaf.renders"))
        self.assertTrue(self._safe("Leaf.renders_name"))

    def test_a_call_of_the_shared_entry_of_a_compiled_sibling_is_a_java_call(self):
        # fill takes the caller's list: its compiled body is called through its shared entry, in Java
        call = _uncast(list(self.bodies["Leaf.fills"].body().statements())[1].expression())
        self.assertEqual(("fill", "shared"), (call.name(), call.dispatch()))
        self.assertEqual(["pkg.Leaf#fill"], list(self.bodies["Leaf.fills"].pythonEntries().callees()))
        self.assertTrue(self._safe("Leaf.fills"))

    def test_a_lazy_raise_creates_no_python_exception_and_is_safe(self):
        # Refused defines __str__: its raise creates the exception through its Python class. Rejected takes
        # its arguments as BaseException does: the raise creates the Java exception alone, and a clause
        # of the body catches it without its Python exception being created
        self.assertFalse(self._thrown_lazily("Leaf.raising"))
        self.assertTrue(self._thrown_lazily("Leaf.raising_lazily"))
        self.assertTrue(self._safe("Leaf.raising_lazily"))
        self.assertTrue(self._safe("Leaf.catches_lazily"))

    def _thrown_lazily(self, name):
        thrown = list(list(self.bodies[name].body().statements())[0].then().statements())[0].exception()
        self.assertEqual("NewPythonException", thrown.getClass().getSimpleName(), name)
        return thrown.lazy()

    def test_a_cycle_of_calls_is_unsafe(self):
        self.assertFalse(self._safe("Leaf.ping"))
        self.assertFalse(self._safe("Leaf.pong"))

    def test_constructing_a_python_class_or_reading_an_object_through_its_accessor_is_unsafe(self):
        self.assertFalse(self._safe("Leaf.builds"))
        self.assertFalse(self._safe("Leaf.reads_item"))

    def test_constructing_an_introspected_class_is_safe_where_its_constructor_only_assigns_java_fields(self):
        self.assertEqual(["pkg.Point#2"], list(self.bodies["Leaf.builds_point"].pythonEntries().constructions()))
        self.assertTrue(self._safe("Leaf.builds_point"))
        # Origin is no introspected class: its generated constructor creates the Python object
        self.assertFalse(self._safe("Leaf.builds_origin"))

    def test_handing_a_python_object_to_a_generated_constructor_is_the_planners_to_decide(self):
        # Holder's generated constructor only assigns the Item it is handed to a Java field: unlike a Java
        # constructor, it renders, compares and hashes nothing
        self.assertEqual(["pkg.Holder#1"], list(self.bodies["Leaf.holds"].pythonEntries().constructions()))
        self.assertIsNone(self.bodies["Leaf.holds"].pythonEntries().entry())
        self.assertTrue(self._safe("Leaf.holds"))

    def test_an_accessor_of_an_introspected_class_is_safe_where_it_only_touches_its_field(self):
        # the stub generator tells which accessors read their Java field: here left's, not right's (a
        # bean-style getter of the class would make it call Python)
        self.assertEqual(["pkg.Pair.left"], list(self.bodies["Leaf.reads_left"].pythonEntries().constructions()))
        self.assertTrue(self._safe("Leaf.reads_left"))
        self.assertFalse(self._safe("Leaf.reads_right"))

    def test_copying_a_set_of_python_objects_hashes_them(self):
        # the body works on a copy of a set parameter: a hashed collection of Python objects runs their __hash__
        self.assertFalse(self._safe("Leaf.counts_items"))
        self.assertTrue(self._safe("Leaf.counts_names"))

    def test_the_planner_records_what_enters_python(self):
        entries = self.bodies["Leaf.calls_private"].pythonEntries()
        self.assertEqual("calls [_private] through the Python object", entries.entry())
        self.assertEqual(["pkg.Leaf#plain", "pkg.Leaf#fixed"], list(self.bodies["Leaf.calls_plain"].pythonEntries().callees()))


if __name__ == "__main__":
    unittest.main()
