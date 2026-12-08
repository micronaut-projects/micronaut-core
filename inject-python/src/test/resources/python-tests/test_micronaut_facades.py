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


def rewrite(source):
    registry = FacadeRegistry(lambda name: None, ['pyronaut.http'])
    registry._cache['pyronaut.http'] = http_facade()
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


class _HttpResponse:
    @staticmethod
    def ok(value):
        return 'ok', value


def run(source):
    """Rewrites the source, then runs it with the facade's Java types stubbed; returns what it binds to result."""
    code, _ = rewrite(source)
    tree = ast.parse(code)
    tree.body = [statement for statement in tree.body
                 if not (isinstance(statement, ast.ImportFrom) and statement.module.startswith('micronaut.'))]
    namespace = {'HttpResponse': _HttpResponse}
    exec(compile(tree, '<rewritten>', 'exec'), namespace)
    return namespace['result']


if __name__ == '__main__':
    unittest.main()
