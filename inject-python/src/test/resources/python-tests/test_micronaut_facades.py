"""
Unit tests for micronaut_facades.py, run inside GraalPy by PythonSourceUnitTest.
"""
import ast
import unittest

from micronaut_facades import Facade, FacadeMember, FacadeImportRewriter, FacadeRegistry, import_of_type


def http_facade():
    members = {
        'Get': FacadeMember('Get', 'ANNOTATION', 'io.micronaut.http.annotation.Get', None),
        'HttpResponse': FacadeMember('HttpResponse', 'INTERFACE', 'io.micronaut.http.HttpResponse', None),
        'ok': FacadeMember('ok', 'STATIC_METHOD', 'io.micronaut.http.HttpResponse', 'ok'),
        'status': FacadeMember('status', 'STATIC_METHOD', 'io.micronaut.http.HttpResponse', 'status'),
        'CREATED': FacadeMember('CREATED', 'CONSTANT', 'io.micronaut.http.HttpStatus', 'CREATED'),
    }
    return Facade('pyronaut.http', True, None, members)


def partner_facade():
    # a second facade whose member is declared by another Java type of the same simple name, HttpResponse
    members = {
        'send': FacadeMember('send', 'STATIC_METHOD', 'com.partner.HttpResponse', 'send'),
    }
    return Facade('pyronaut.partner', True, None, members)


def rewrite(source):
    registry = FacadeRegistry(lambda name: None, ['pyronaut.http', 'pyronaut.partner'])
    registry._cache['pyronaut.http'] = http_facade()
    registry._cache['pyronaut.partner'] = partner_facade()
    rewriter = FacadeImportRewriter(registry)
    tree = rewriter.rewrite(ast.parse(source))
    return ast.unparse(tree), rewriter


class FacadeScopeTest(unittest.TestCase):

    def test_parameters_shadow_star_imported_members(self):
        code, _ = rewrite(
            "from pyronaut.http import *\n"
            "class C:\n"
            "    def check(self, status: int, ok: bool):\n"
            "        return status if ok else 0\n")
        self.assertIn("return status if ok else 0", code)

    def test_members_outside_the_shadowing_scope_are_rewritten(self):
        code, _ = rewrite(
            "from pyronaut.http import *\n"
            "def check(ok: bool):\n"
            "    return ok\n"
            "def respond():\n"
            "    return ok('x')\n")
        self.assertIn("return ok\n", code)
        self.assertIn("return HttpResponse.ok('x')", code)

    def test_locals_lambdas_and_comprehensions_shadow(self):
        code, _ = rewrite(
            "from pyronaut.http import *\n"
            "def f():\n"
            "    status = 1\n"
            "    g = lambda ok: ok\n"
            "    values = [CREATED for CREATED in range(3)]\n"
            "    return status, g, values, CREATED\n")
        self.assertIn("status = 1", code)
        self.assertIn("lambda ok: ok", code)
        self.assertIn("[CREATED for CREATED in range(3)]", code)
        self.assertIn("return (status, g, values, HttpStatus.CREATED)", code)

    def test_comprehension_assignment_expressions_bind_in_the_enclosing_scope(self):
        result = run(
            "from pyronaut.http import ok\n"
            "def f():\n"
            "    [ok := str for _ in [1]]\n"
            "    return ok(1)\n"
            "g = lambda: (ok := str) and ok(2)\n"
            "before = [ok('x') for _ in [1]]\n"
            "[ok := str for _ in [1]]\n"
            "result = (f(), g(), before, ok(3))\n")
        self.assertEqual(('1', '2', [('ok', 'x')], '3'), result)

    def test_the_first_comprehension_iterable_is_evaluated_in_the_enclosing_scope(self):
        result = run(
            "from pyronaut.http import ok\n"
            "class C:\n"
            "    ok = [1, 2]\n"
            "    values = [x for x in ok]\n"
            "def f():\n"
            "    return [ok for ok in [ok]]\n"
            "result = (C.values, f())\n")
        self.assertEqual(([1, 2], [_HttpResponse.ok]), result)

    def test_class_body_bindings_do_not_reach_methods(self):
        code, _ = rewrite(
            "from pyronaut.http import *\n"
            "class C:\n"
            "    ok = True\n"
            "    flag = ok\n"
            "    def m(self):\n"
            "        return ok('x')\n")
        self.assertIn("flag = ok\n", code)
        self.assertIn("return HttpResponse.ok('x')", code)

    def test_a_module_binding_shadows_a_star_imported_member(self):
        code, rewriter = rewrite(
            "from pyronaut.http import *\n"
            "def status(code):\n"
            "    return code\n"
            "x = status(1)\n")
        self.assertIn("x = status(1)", code)
        self.assertIn("HttpResponse", code)

    def test_a_parameter_shadows_a_facade_module_binding(self):
        code, _ = rewrite(
            "from pyronaut import http\n"
            "@http.Get('/')\n"
            "def f(http):\n"
            "    return http.ok\n")
        self.assertIn("@Get('/')", code)
        self.assertIn("return http.ok", code)

    def test_decorators_defaults_and_annotations_use_the_enclosing_scope(self):
        code, _ = rewrite(
            "from pyronaut.http import *\n"
            "def f(status=CREATED, ok: HttpResponse = None):\n"
            "    return ok\n")
        self.assertIn("status=HttpStatus.CREATED", code)
        self.assertIn("ok: HttpResponse=None", code)
        self.assertTrue(code.endswith("return ok"), code)

    def test_nested_type_import_preserves_intermediate_enclosing_types(self):
        imp = import_of_type('com.example.Outer$Mid$Inner', 'Inner')
        self.assertEqual("from com.example.Outer.Mid import Inner", ast.unparse(imp))

    def test_pep695_type_params_are_rewritten(self):
        code, _ = rewrite(
            "from pyronaut import http\n"
            "def f[T: http.HttpResponse](x: T) -> T:\n"
            "    return x\n"
            "class C[U: http.HttpResponse]:\n"
            "    pass\n")
        self.assertIn("def f[T: HttpResponse](x: T) -> T:", code)
        self.assertIn("class C[U: HttpResponse]:", code)

    def test_type_params_shadow_facade_members(self):
        code, _ = rewrite(
            "from pyronaut.http import ok\n"
            "def f[ok, T: ok](x: ok, y=ok) -> ok:\n"
            "    return ok\n"
            "class C[ok, U: ok](Base[ok]):\n"
            "    value: ok\n"
            "    def m(self) -> ok:\n"
            "        return ok\n"
            "def g():\n"
            "    return ok('x')\n")
        self.assertIn("def f[ok, T: ok](x: ok, y=HttpResponse.ok) -> ok:", code)
        self.assertIn("class C[ok, U: ok](Base[ok]):", code)
        self.assertIn("value: ok\n", code)
        self.assertIn("def m(self) -> ok:", code)
        self.assertNotIn("return HttpResponse.ok\n", code)
        self.assertIn("return HttpResponse.ok('x')", code)

    def test_generic_method_signature_sees_the_class_body(self):
        # PEP 695: the type parameter scope of a method sees the names of the class it is defined in
        code, _ = rewrite(
            "from pyronaut.http import ok\n"
            "class C:\n"
            "    ok = int\n"
            "    def f[T: ok](self, x: ok) -> ok:\n"
            "        return ok('x')\n"
            "    class D[U: ok](ok):\n"
            "        pass\n")
        self.assertIn("def f[T: ok](self, x: ok) -> ok:", code)
        self.assertIn("class D[U: ok](ok):", code)
        self.assertIn("return HttpResponse.ok('x')", code)

    def test_class_bases_before_a_class_binding_use_the_facade(self):
        # bases are evaluated when the nested class is defined, before the class body binds ok
        result = run(
            "from pyronaut.http import ok\n"
            "class C:\n"
            "    class D[T](list[ok]):\n"
            "        pass\n"
            "    class E(list[ok]):\n"
            "        pass\n"
            "    def f(self, x=ok('d')):\n"
            "        return x\n"
            "    @ok\n"
            "    def g(self):\n"
            "        pass\n"
            "    value = ok('v')\n"
            "    ok = int\n"
            "result = (C.D.__orig_bases__[0].__args__[0], C.E.__orig_bases__[0].__args__[0], C.f.__defaults__[0],\n"
            "          C.g[0], C.value)\n")
        self.assertEqual((_HttpResponse.ok, _HttpResponse.ok, ('ok', 'd'), 'ok', ('ok', 'v')), result)

    def test_a_class_name_not_bound_yet_skips_enclosing_functions(self):
        # a name the class body binds later is looked up in the module, not in the enclosing function
        result = run(
            "from pyronaut.http import ok\n"
            "def f():\n"
            "    ok = 'local'\n"
            "    class C:\n"
            "        x = ok\n"
            "        class D[T](list[ok]):\n"
            "            pass\n"
            "        ok = 2\n"
            "    return C.x, C.D.__orig_bases__[0].__args__[0]\n"
            "result = f()\n")
        self.assertEqual((_HttpResponse.ok, _HttpResponse.ok), result)

    def test_class_bases_after_a_class_binding_use_the_class_binding(self):
        code, _ = rewrite(
            "from pyronaut.http import ok\n"
            "class C:\n"
            "    ok = int\n"
            "    class D[T](list[ok]):\n"
            "        pass\n"
            "    class E(list[ok]):\n"
            "        pass\n")
        self.assertIn("class D[T](list[ok]):", code)
        self.assertIn("class E(list[ok]):", code)

    def test_a_conditional_class_binding_leaves_the_name_unchanged(self):
        code, _ = rewrite(
            "from pyronaut.http import ok\n"
            "class C:\n"
            "    if flag:\n"
            "        ok = int\n"
            "    class D(list[ok]):\n"
            "        pass\n")
        self.assertIn("class D(list[ok]):", code)

    def test_lazy_type_parameter_bounds_see_a_later_class_binding(self):
        # type parameter bounds and type alias values are evaluated on access, against the finished class body
        code, _ = rewrite(
            "from pyronaut.http import ok\n"
            "class C:\n"
            "    def f[T: ok](self):\n"
            "        pass\n"
            "    type Alias = ok\n"
            "    value: ok\n"
            "    def g(self, x: ok) -> ok:\n"
            "        pass\n"
            "    ok = int\n")
        self.assertIn("def f[T: ok](self):", code)
        self.assertIn("type Alias = ok", code)
        # annotations are evaluated as the definition runs before Python 3.14 and on access since: left as written
        self.assertIn("value: ok\n", code)
        self.assertIn("def g(self, x: ok) -> ok:", code)

    def test_generic_method_body_does_not_see_the_class_body(self):
        result = run(
            "from pyronaut.http import ok\n"
            "class C:\n"
            "    ok = int\n"
            "    def f[T](self):\n"
            "        return ok('x')\n"
            "result = C().f()\n")
        self.assertEqual(('ok', 'x'), result)

    def test_a_global_declaration_bypasses_enclosing_type_parameters(self):
        result = run(
            "from pyronaut.http import ok\n"
            "def outer[ok]():\n"
            "    def inner():\n"
            "        global ok\n"
            "        return ok('x')\n"
            "    return inner()\n"
            "result = outer()\n")
        self.assertEqual(('ok', 'x'), result)

    def test_a_global_reassigned_through_a_global_declaration_is_not_the_facade(self):
        code, _ = rewrite(
            "from pyronaut.http import ok\n"
            "def outer():\n"
            "    ok = 1\n"
            "    def inner():\n"
            "        global ok\n"
            "        ok = str\n"
            "        return ok(123)\n"
            "    return inner()\n"
            "result = outer()\n")
        self.assertNotIn("return HttpResponse.ok", code)
        self.assertEqual('123', run(
            "from pyronaut.http import ok\n"
            "def outer():\n"
            "    ok = 1\n"
            "    def inner():\n"
            "        global ok\n"
            "        ok = str\n"
            "        return ok(123)\n"
            "    return inner()\n"
            "result = outer()\n"))

    def test_a_global_declaration_bypasses_enclosing_functions(self):
        result = run(
            "from pyronaut.http import ok\n"
            "def outer():\n"
            "    ok = 1\n"
            "    def middle():\n"
            "        global ok\n"
            "        def inner():\n"
            "            return ok('x')\n"
            "        return inner()\n"
            "    class C:\n"
            "        global ok\n"
            "        value = ok('y')\n"
            "    return middle(), C.value\n"
            "result = outer()\n")
        self.assertEqual((('ok', 'x'), ('ok', 'y')), result)

    def test_a_global_declaration_in_a_class_body_does_not_reach_its_methods(self):
        result = run(
            "from pyronaut.http import ok\n"
            "def outer():\n"
            "    ok = 'local'\n"
            "    class C:\n"
            "        global ok\n"
            "        def m(self):\n"
            "            return ok\n"
            "    return C().m()\n"
            "result = outer()\n")
        self.assertEqual('local', result)

    def test_a_nonlocal_declaration_keeps_the_enclosing_binding(self):
        result = run(
            "from pyronaut.http import ok\n"
            "def outer():\n"
            "    ok = 'local'\n"
            "    def inner():\n"
            "        nonlocal ok\n"
            "        return ok\n"
            "    return inner()\n"
            "result = outer()\n")
        self.assertEqual('local', result)


class FacadeRebindingTest(unittest.TestCase):
    """A facade name rebound at run time is the facade until the rebinding runs, and the new value after it."""

    def test_a_global_reassignment_keeps_the_facade_until_it_runs(self):
        result = run(
            "from pyronaut.http import ok\n"
            "def rebind():\n"
            "    global ok\n"
            "    ok = str\n"
            "def respond():\n"
            "    return ok('y')\n"
            "before = ok('x')\n"
            "from_function = respond()\n"
            "rebind()\n"
            "result = (before, from_function, ok(123), respond.__globals__['ok'] is str)\n")
        self.assertEqual((('ok', 'x'), ('ok', 'y'), '123', True), result)

    def test_a_global_reassignment_never_run_keeps_the_facade(self):
        result = run(
            "from pyronaut.http import ok\n"
            "def rebind():\n"
            "    global ok\n"
            "    ok = str\n"
            "result = ok('x')\n")
        self.assertEqual(('ok', 'x'), result)

    def test_a_later_module_binding_keeps_the_facade_before_it(self):
        result = run(
            "from pyronaut.http import ok\n"
            "before = ok('x')\n"
            "ok = str\n"
            "result = (before, ok(1))\n")
        self.assertEqual((('ok', 'x'), '1'), result)

    def test_a_later_definition_after_a_star_import_keeps_the_facade_before_it(self):
        result = run(
            "from pyronaut.http import *\n"
            "before = status(1)\n"
            "def status(code):\n"
            "    return code\n"
            "result = (before, status(2), ok('x'))\n")
        self.assertEqual((('status', 1), 2, ('ok', 'x')), result)

    def test_a_kept_binding_comes_after_the_import_of_its_type(self):
        # the type the binding refers to is imported by the same statement, before or after the member's name
        for names in ("ok, HttpResponse", "HttpResponse, ok"):
            with self.subTest(names=names):
                result = run(
                    f"from pyronaut.http import {names}\n"
                    "before = ok('x')\n"
                    "ok = str\n"
                    "result = (before, ok(1), HttpResponse.ok('y'))\n")
                self.assertEqual((('ok', 'x'), '1', ('ok', 'y')), result)

    def test_a_kept_binding_refers_to_the_type_when_the_type_name_is_rebound(self):
        for names in ("ok, HttpResponse", "HttpResponse, ok"):
            with self.subTest(names=names):
                result = run(
                    f"from pyronaut.http import {names}\n"
                    "before = ok('x')\n"
                    "ok = str\n"
                    "HttpResponse = None\n"
                    "result = (before, ok(1), HttpResponse)\n")
                self.assertEqual((('ok', 'x'), '1', None), result)

    def test_a_kept_binding_avoids_the_names_a_pattern_captures(self):
        # the case captures None into HttpResponse before the import of ok: the binding of ok still calls Response.ok
        source = (
            "from pyronaut.http import HttpResponse as Response\n"
            "match None:\n"
            "    case HttpResponse:\n"
            "        captured = True\n"
            "from pyronaut.http import ok\n"
            "before = ok('x')\n"
            "ok = str\n"
            "result = (before, ok(1), Response.ok('y'), HttpResponse)\n")
        code, _ = rewrite(source)
        self.assertNotIn("ok = HttpResponse.ok", code)
        self.assertEqual((('ok', 'x'), '1', ('ok', 'y'), None), run(source))

    def test_a_generated_import_avoids_other_bound_names(self):
        # an except name, a star or mapping pattern capture and a type parameter bind the type's simple name
        # (the except name is unbound again after its handler)
        for binding in ("try:\n    raise ValueError\nexcept ValueError as HttpResponse:\n    pass\n",
                        "match [1]:\n    case [*HttpResponse]:\n        captured = True\n",
                        "match {}:\n    case {**HttpResponse}:\n        captured = True\n"):
            with self.subTest(binding=binding):
                result = run(
                    "from pyronaut.http import ok\n"
                    + binding +
                    "def f():\n"
                    "    return ok('x')\n"
                    "result = f()\n")
                self.assertEqual(('ok', 'x'), result)
        self.assertEqual(('ok', 'y'), run(
            "from pyronaut.http import ok\n"
            "def f[HttpResponse]():\n"
            "    return ok('y')\n"
            "result = f()\n"))

    def test_a_facade_module_reassigned_through_global_keeps_its_import(self):
        code, _ = rewrite(
            "from pyronaut import http\n"
            "def rebind():\n"
            "    global http\n"
            "    http = None\n"
            "result = http.ok('x')\n")
        self.assertIn("from pyronaut import http", code)
        self.assertIn("result = http.ok('x')", code)


class FacadeOwnerTest(unittest.TestCase):
    """A member refers to its type through a name bound where the reference stands."""

    def test_a_member_read_before_the_import_of_its_type(self):
        source = (
            "from pyronaut.http import ok\n"
            "result = ok('x')\n"
            "from pyronaut.http import HttpResponse\n")
        code, _ = rewrite(source)
        self.assertNotIn("result = HttpResponse.ok('x')", code)
        self.assertEqual(('ok', 'x'), run(source))
        # a direct read of the member, and a reference after the import, which uses the imported name
        source = (
            "from pyronaut.http import ok\n"
            "f = ok\n"
            "from pyronaut.http import HttpResponse\n"
            "result = (f('x'), ok('y'))\n")
        code, _ = rewrite(source)
        self.assertIn("result = (f('x'), HttpResponse.ok('y'))", code)
        self.assertEqual((('ok', 'x'), ('ok', 'y')), run(source))

    def test_a_type_read_through_a_facade_module_before_the_import_of_the_type(self):
        result = run(
            "from pyronaut import http\n"
            "T = http.HttpResponse\n"
            "from pyronaut.http import HttpResponse\n"
            "result = (T, http.ok('x'))\n")
        self.assertEqual((_HttpResponse, ('ok', 'x')), result)

    def test_the_name_of_the_type_bound_elsewhere_where_a_member_is_read(self):
        # a parameter, a class attribute, an import local to a function and a second facade import bind the name
        sources = (
            "from pyronaut.http import HttpResponse, ok\n"
            "def f(HttpResponse):\n"
            "    return ok('x')\n"
            "result = f(None)\n",
            "from pyronaut.http import HttpResponse, ok\n"
            "class C:\n"
            "    HttpResponse = None\n"
            "    value = ok('x')\n"
            "result = C.value\n",
            "from pyronaut.http import ok\n"
            "def f():\n"
            "    from pyronaut.http import HttpResponse\n"
            "result = ok('x')\n",
            "from pyronaut.http import HttpResponse as R, ok\n"
            "from pyronaut.http import Get as R\n"
            "result = ok('x')\n")
        for source in sources:
            with self.subTest(source=source):
                self.assertEqual(('ok', 'x'), run(source))

    def test_a_generated_import_avoids_the_names_a_facade_star_import_binds(self):
        # two Java types named HttpResponse: the star import binds the name to Micronaut's, so the type that
        # declares send is imported under another name
        for imports in ("from pyronaut.http import *\nfrom pyronaut.partner import send\n",
                        "from pyronaut.partner import send\nfrom pyronaut.http import *\n"):
            with self.subTest(imports=imports):
                source = (
                    imports +
                    "def respond():\n"
                    "    return send('x')\n"
                    "result = (respond(), send('y'), HttpResponse.ok('z'))\n")
                code, _ = rewrite(source)
                self.assertIn("from com.partner import HttpResponse as _facade_HttpResponse", code)
                self.assertEqual((('sent', 'x'), ('sent', 'y'), ('ok', 'z')), run(source))


class FacadeClassSuiteOrderTest(unittest.TestCase):
    """The statements of a nested suite of a class body run in order: a binding stops the rewrite of later reads."""

    def test_a_binding_earlier_in_an_if_suite(self):
        code, _ = rewrite(
            "from pyronaut.http import ok\n"
            "class C:\n"
            "    if True:\n"
            "        ok = str\n"
            "        result = ok(123)\n")
        self.assertNotIn("HttpResponse.ok(123)", code)
        self.assertEqual('123', run(
            "from pyronaut.http import ok\n"
            "class C:\n"
            "    if True:\n"
            "        ok = str\n"
            "        result = ok(123)\n"
            "result = C.result\n"))

    def test_an_else_suite_does_not_see_the_if_suite(self):
        result = run(
            "from pyronaut.http import ok\n"
            "flag = False\n"
            "class C:\n"
            "    if flag:\n"
            "        ok = str\n"
            "    else:\n"
            "        value = ok('x')\n"
            "result = C.value\n")
        self.assertEqual(('ok', 'x'), result)

    def test_a_conditional_binding_not_taken_falls_back_to_the_facade(self):
        result = run(
            "from pyronaut.http import ok\n"
            "class C:\n"
            "    if False:\n"
            "        ok = int\n"
            "    value = ok('x')\n"
            "result = C.value\n")
        self.assertEqual(('ok', 'x'), result)

    def test_loops_see_the_bindings_of_earlier_iterations(self):
        result = run(
            "from pyronaut.http import ok\n"
            "class C:\n"
            "    values = []\n"
            "    for i in range(2):\n"
            "        values.append(ok(i))\n"
            "        ok = str\n"
            "    del ok\n"
            "    n = 0\n"
            "    while n < 2:\n"
            "        values.append(ok(n))\n"
            "        ok = str\n"
            "        values.append(ok(n))\n"
            "        n += 1\n"
            "result = C.values\n")
        self.assertEqual([('ok', 0), '1', ('ok', 0), '0', '1', '1'], result)

    def test_try_with_and_match_suites(self):
        result = run(
            "import contextlib\n"
            "from pyronaut.http import ok\n"
            "class C:\n"
            "    try:\n"
            "        ok = str\n"
            "        in_try = ok(1)\n"
            "        raise ValueError\n"
            "    except ValueError:\n"
            "        in_handler = ok(2)\n"
            "    finally:\n"
            "        in_finally = ok(3)\n"
            "    del ok\n"
            "    with contextlib.nullcontext():\n"
            "        ok = str\n"
            "        in_with = ok(4)\n"
            "    del ok\n"
            "    match 1:\n"
            "        case 1:\n"
            "            ok = str\n"
            "            in_match = ok(5)\n"
            "    del ok\n"
            "    after = ok('x')\n"
            "result = (C.in_try, C.in_handler, C.in_finally, C.in_with, C.in_match, C.after)\n")
        self.assertEqual(('1', '2', '3', '4', '5', ('ok', 'x')), result)

    def test_a_failed_case_guard_binding_carries_into_later_cases(self):
        source = (
            "from pyronaut.http import ok\n"
            "class C:\n"
            "    match 1:\n"
            "        case _ if (ok := str) and False:\n"
            "            pass\n"
            "        case _:\n"
            "            value = ok(123)\n"
            "    after = ok(4)\n"
            "result = (C.value, C.after)\n")
        code, _ = rewrite(source)
        self.assertNotIn("HttpResponse.ok(123)", code)
        self.assertEqual(('123', '4'), run(source))

    def test_a_guard_assignment_expression_binds_for_its_later_operands(self):
        # the guard binds ok to str before it calls ok, so the first case runs
        source = (
            "from pyronaut.http import ok\n"
            "class C:\n"
            "    match 1:\n"
            "        case _ if (ok := str) and ok(123) == '123':\n"
            "            value = 'first'\n"
            "        case ok:\n"
            "            value = 'second'\n"
            "result = C.value\n")
        code, _ = rewrite(source)
        self.assertNotIn("HttpResponse.ok(123)", code)
        self.assertEqual('first', run(source))

    def test_an_assignment_expression_binds_for_the_operands_evaluated_after_it(self):
        result = run(
            "from pyronaut.http import ok\n"
            "class C:\n"
            "    joined = (ok := str)(1) + ok(2)\n"
            "    del ok\n"
            "    mapping = {1: (ok := str), ok(2): 3}\n"
            "    del ok\n"
            "    keys = {}\n"
            "    keys[ok(3)] = (ok := str)\n"
            "    del ok\n"
            "    after = ok('x')\n"
            "result = (C.joined, C.mapping, list(C.keys), C.after, ok('y'))\n")
        self.assertEqual(('12', {1: str, '2': 3}, ['3'], ('ok', 'x'), ('ok', 'y')), result)

    def test_a_failed_handler_type_binding_carries_into_later_handlers(self):
        result = run(
            "from pyronaut.http import ok\n"
            "class C:\n"
            "    try:\n"
            "        raise KeyError\n"
            "    except (ok := str, ValueError)[1]:\n"
            "        pass\n"
            "    except KeyError:\n"
            "        value = ok(123)\n"
            "result = C.value\n")
        self.assertEqual('123', result)

    def test_a_deletion_earlier_in_a_suite_restores_the_facade(self):
        code, _ = rewrite(
            "from pyronaut.http import ok\n"
            "class C:\n"
            "    ok = str\n"
            "    if True:\n"
            "        del ok\n"
            "        value = ok('x')\n")
        self.assertIn("value = HttpResponse.ok('x')", code)


class _HttpResponse:
    @staticmethod
    def ok(value):
        return 'ok', value

    @staticmethod
    def status(value):
        return 'status', value


class _HttpStatus:
    CREATED = 'created'


class _PartnerHttpResponse:
    @staticmethod
    def send(value):
        return 'sent', value


_JAVA_STUBS = {'HttpResponse': _HttpResponse, 'HttpStatus': _HttpStatus, 'Get': lambda *args: (lambda f: f),
               'com.partner.HttpResponse': _PartnerHttpResponse}


class _StubJavaImports(ast.NodeTransformer):
    """Replaces each import of a Java type with the binding of its stub, where the import stands."""

    def visit_ImportFrom(self, node: ast.ImportFrom):
        module = node.module or ''
        if not module.startswith(('micronaut.', 'com.partner')):
            return node
        return [ast.copy_location(ast.Assign(
            targets=[ast.Name(id=alias.asname or alias.name, ctx=ast.Store())],
            value=ast.Subscript(value=ast.Name(id='_java_stubs', ctx=ast.Load()),
                                slice=ast.Constant(alias.name if module.startswith('micronaut.') else f'{module}.{alias.name}'),
                                ctx=ast.Load())), node) for alias in node.names]


def run(source):
    """
    Rewrites the source, then runs it with each Java import replaced by its stub where it stands, in a namespace
    holding nothing else; returns what it binds to result.
    """
    code, _ = rewrite(source)
    tree = ast.fix_missing_locations(_StubJavaImports().visit(ast.parse(code)))
    namespace = {'_java_stubs': _JAVA_STUBS}
    exec(compile(tree, '<rewritten>', 'exec'), namespace)
    return namespace['result']


if __name__ == '__main__':
    unittest.main()
