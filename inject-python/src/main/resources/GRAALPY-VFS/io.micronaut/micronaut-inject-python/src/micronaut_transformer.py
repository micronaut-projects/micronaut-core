import ast
import bisect
import builtins
import importlib.util
import keyword
import os
import re
import warnings
import java
from micronaut_facades import (SCOPE_NODES, FacadeRegistry, _bound_by, matches_every_subject,
                               runtime_facade_annotation_names, scope_bindings)

PYTHON_KEYWORD_METHOD_ALIASES = {
    f"{name}_": name
    for name in keyword.kwlist
}

META_ANNOTATIONS_TO_SKIP_IN_SOURCE = {
    # ConfigurationReader is compile-time metadata for the configuration binder.
    # Python keeps these aliases in Micronaut annotation metadata; copying the
    # meta-annotation onto the generated decorator source is unnecessary and can
    # make the stub diverge from the Java APT model.
    "io.micronaut.context.annotation.ConfigurationReader",
}

META_ANNOTATION_PACKAGES_TO_SKIP_IN_SOURCE = (
    "java.lang.",
    "java.lang.annotation.",
)

def normalize_python_keyword_alias(name: str) -> str:
    if name.endswith('_') and keyword.iskeyword(name[:-1]):
        return name[:-1]
    return name


def mark_generated(nodes) -> None:
    """
    Mark statements the transformer generated, and everything inside them, so the processor knows
    they have no position in the original source: their line numbers are those of the generated
    snippet they were parsed from.
    """
    for statement in nodes:
        for node in ast.walk(statement):
            node._mn_generated = True


def ensure_non_empty_bodies(tree: ast.AST) -> bool:
    """
    Insert ``pass`` into every block a transformer emptied, such as an ``if TYPE_CHECKING:`` whose
    only statement was an import that became a generated decorator, or the ``finally:`` of a ``try``
    (which must keep a handler or a final body), so the tree still unparses and compiles.
    Returns whether any statement was inserted.
    """
    modified = False
    for node in ast.walk(tree):
        if isinstance(node, ast.Module):
            continue
        body = getattr(node, 'body', None)
        if isinstance(body, list) and not body:
            node.body = [ast.copy_location(ast.Pass(), node)]
            modified = True
        if isinstance(node, (ast.Try, ast.TryStar)) and not node.handlers and not node.finalbody:
            node.finalbody = [ast.copy_location(ast.Pass(), node)]
            modified = True
    return modified


_MICRONAUT_ANNOTATION_CODE = '''
def micronaut_annotation(name, repeated=None, annotationTypeTarget=False):
    """
    Decorator to mark functions as Micronaut annotations.
    """
    def decorator(target):
        target.java_class_name = name
        try:
            target.java_class = getattr(__import__('java').type(name), 'class')
        except Exception:
            target.java_class = None
        return target
    return decorator
'''
_MICRONAUT_ANNOTATION_NODES = None


def _get_micronaut_annotation_nodes():
    global _MICRONAUT_ANNOTATION_NODES
    if _MICRONAUT_ANNOTATION_NODES is None:
        nodes = ast.parse(_MICRONAUT_ANNOTATION_CODE).body
        for index, generated_node in enumerate(nodes):
            generated_node._mn_snippet = (_MICRONAUT_ANNOTATION_CODE, index)
        mark_generated(nodes)
        _MICRONAUT_ANNOTATION_NODES = nodes
    return _MICRONAUT_ANNOTATION_NODES


def _java_type_assign_node(variable_name: str, class_name: str) -> ast.Assign:
    return ast.Assign(
        targets=[ast.Name(id=variable_name, ctx=ast.Store())],
        value=ast.Call(
            func=ast.Attribute(value=ast.Name(id='java', ctx=ast.Load()), attr='type', ctx=ast.Load()),
            args=[ast.Constant(value=class_name)],
            keywords=[],
        ),
    )

from ast import unparse

# ``io`` is Python's built-in module, so a Python import of ``io.<anything>`` can only ever name a Java
# package (io.micronaut, io.swagger, io.kubernetes, ...). The generated runtime packages therefore live
# without the ``io.`` prefix (``micronaut.context.annotation``, ``swagger.v3.oas.annotations``) and the
# runtime transformer rewrites such imports accordingly.
JAVA_IO_PACKAGE_PREFIX = 'io.'


def is_java_io_package(module_name: str | None) -> bool:
    return bool(module_name) and module_name.startswith(JAVA_IO_PACKAGE_PREFIX)


def strip_java_io_prefix(module_name: str) -> str:
    return module_name[len(JAVA_IO_PACKAGE_PREFIX):] if is_java_io_package(module_name) else module_name


def unresolved_java_io_import_error(name: str, kind: str = 'import') -> str:
    return (
        f"Cannot resolve Java {kind} [{name}]: io is Python's built-in module, so io.* imports always refer to "
        f"Java packages, but no such {'class or package' if kind == 'import' else 'package'} was found on the "
        "compile classpath. Add the dependency that provides it or fix the import."
    )

_AnnotationTypes = java.type("io.micronaut.python.processing.util.PythonAnnotationTypes")
_JavaTypes = java.type("io.micronaut.python.processing.util.PythonJavaTypes")
_Diagnostic = java.type("io.micronaut.python.processing.diagnostic.PythonDiagnostic")
_SourceSpan = java.type("io.micronaut.python.processing.model.SourceSpan")

# CPython reports the columns of AST nodes as UTF-8 byte offsets, GraalPy as character offsets; the
# probe finds out which, so the spans always count characters. It runs on first use, not at import:
# a module imported from its bytecode cache must not need the compiler.
_ast_columns_are_bytes = None


def ast_columns_are_bytes():
    global _ast_columns_are_bytes
    if _ast_columns_are_bytes is None:
        _ast_columns_are_bytes = ast.parse('"\u00e9"; x\n').body[1].col_offset == 6
    return _ast_columns_are_bytes


def decorator_name(decorator: ast.AST) -> str | None:
    """
    The name a decorator expression is applied under: ``X`` for ``@X``, ``@X(...)``, ``@m.X`` and ``@m.X(...)``.
    """
    if isinstance(decorator, ast.Call):
        decorator = decorator.func
    if isinstance(decorator, ast.Name):
        return decorator.id
    if isinstance(decorator, ast.Attribute):
        return decorator.attr
    return None


def dotted_name(expression: ast.AST) -> str | None:
    """
    The dotted name an expression spells, ``i`` for ``i`` and ``jakarta.inject`` for ``jakarta.inject``, or
    ``None`` when it is not a name.
    """
    if isinstance(expression, ast.Name):
        return expression.id
    if isinstance(expression, ast.Attribute):
        qualifier = dotted_name(expression.value)
        return None if qualifier is None else f'{qualifier}.{expression.attr}'
    return None


def returns_nested_function(function: ast.FunctionDef) -> bool:
    """
    Whether the function has the decorator factory shape: it returns a function defined in its body.
    """
    nested_function_names = {
        statement.name
        for statement in function.body
        if isinstance(statement, (ast.FunctionDef, ast.AsyncFunctionDef))
    }
    return any(
        isinstance(node, ast.Return)
        and isinstance(node.value, ast.Name)
        and node.value.id in nested_function_names
        for node in ast.walk(function)
    )


def takes_target_directly(function: ast.FunctionDef) -> bool:
    """
    Whether a bare application of the function passes it the decorated target: it has exactly one required
    positional parameter (``def Traced(func): ...``, or a member without a default, ``def Tagged(value)``), or
    only ``*args`` (``def Star(*args): ...``). Such a function is never rewritten to a call, whatever it
    returns: ``@Traced`` stays ``Traced(target)``.
    """
    arguments = function.args
    positional = list(arguments.posonlyargs) + list(arguments.args)
    if not positional:
        return arguments.vararg is not None
    return len(positional) - len(arguments.defaults) == 1


def project_source_roots(source_root: str, python_source_dirs) -> tuple:
    """
    The source roots an absolute import of a module may name: the Python source directories of the project, in
    their order, and the module's own source root when it is not one of them.
    """
    roots = []
    for root in [*(python_source_dirs or []), source_root]:
        root = str(root) if root else ''
        if root and root not in roots:
            roots.append(root)
    return tuple(roots)


def _find_module_in(locations, name: str) -> tuple | None:
    """
    The module or package ``name`` of the first of the locations, (source root, directory) pairs, that has
    one, as Python's path based finder looks for it: in one location a regular package (a directory with an
    ``__init__.py``) comes before a module ``name.py``, which comes before a directory without ``__init__.py``,
    and such a directory is a portion of a namespace package only when no location has a regular package or a
    module of the name. The result is (source root, source file, the locations of its submodules): no source
    root or file and all the portions for a namespace package, no locations for a module.
    """
    portions = []
    for root, directory in locations:
        path = os.path.join(directory, name)
        init_file = os.path.join(path, "__init__.py")
        if os.path.isfile(init_file):
            return root, init_file, ((root, path),)
        module_file = f"{path}.py"
        if os.path.isfile(module_file):
            return root, module_file, ()
        if os.path.isdir(path):
            portions.append((root, path))
    if portions:
        return None, None, tuple(portions)
    return None


def resolve_absolute_import(source_roots, module_name: str) -> tuple | None:
    """
    The source root and the source file of the module an absolute import names, when the source roots have it,
    found component by component as Python finds it: the top-level package or module in the source roots, then
    each next component in the locations of the package found before it (the directory of a regular package,
    the portions of a namespace package in all the roots). None for a namespace package, which has no file.
    """
    locations = tuple((root, root) for root in source_roots)
    found = None
    for part in module_name.split('.'):
        found = _find_module_in(locations, part)
        if found is None:
            return None
        locations = found[2]
    if found is None or found[1] is None:
        return None
    return found[0], found[1]


def is_local_python_file_module(resolved: tuple | None, module_name: str) -> bool:
    """
    Whether an absolute import, resolved by ``resolve_absolute_import``, names a plain module (a .py file, not
    a package's ``__init__.py``) of the project's sources outside the namespaces reserved for Java: the module
    Python imports at run time, so never a Java import, whatever classes the class path has. The resolver
    already prefers a module to a directory of its name without ``__init__.py``, as Python does.
    """
    if resolved is None or module_name.split('.')[0] in JAVA_IMPORT_NAMESPACES:
        return False
    return os.path.basename(resolved[1]) != "__init__.py"


def source_file_for_import(source_roots, source_root: str, package_name: str, level: int,
                           module_name: str | None) -> tuple | None:
    """
    The source root and the source file of the module an import statement names: a relative import names a
    module of the importing module's source root, an absolute import one of any of the source roots.
    """
    if level == 0:
        return resolve_absolute_import(source_roots, module_name) if module_name else None
    if not source_root:
        return None
    parts = package_name.split('.') if package_name else []
    module_parts = parts[:max(0, len(parts) - (level - 1))]
    if module_name:
        module_parts.extend(module_name.split('.'))
    module_path = os.path.join(source_root, *module_parts)
    for candidate in (os.path.join(module_path, "__init__.py"), f"{module_path}.py"):
        if os.path.isfile(candidate):
            return source_root, candidate
    return None


def package_name_of_source_file(source_root: str, source_file: str) -> str:
    relative = os.path.relpath(os.path.dirname(source_file), source_root)
    return '' if relative in ('', '.') else relative.replace(os.sep, '.')


class AnnotationFunctionScanner:
    """
    Finds the names a module binds to custom annotation functions: top-level functions of the decorator
    factory shape (``def Ann(...): def decorator(target): ...; return decorator``) that are decorated with
    ``micronaut_annotation``, with a Java annotation applicable to annotation types, or with another custom
    annotation function, as the processor recognises them. Each name maps to whether a bare application passes
    the function the decorated target (``takes_target_directly``): such a function, a wrapping decorator
    ``def Traced(func): ...`` or an annotation with a required member, is left bare, the others are rewritten
    to a call. Imported modules of the project's source roots are scanned in turn (a relative import names one
    of the importing module's root, an absolute import one of any root), so a bare ``@Ann`` can be told from a
    factory call ``@Ann(...)`` wherever ``Ann`` is used.

    The scan results of imported modules are shared by the modules of one compilation, not kept across
    compilations: a module's answer depends on the modules it imports and on the class path. An answer
    computed while a circular import was cut short at a module further up the stack depends on where the
    scan entered the cycle, so it is not cached.
    """

    def __init__(self, callback_get_class_element, package_name: str = '', source_root: str = '',
                 cache: dict | None = None, loading: dict | None = None,
                 import_files: dict | None = None, python_source_dirs=None):
        self.callback_get_class_element = callback_get_class_element
        self.package_name = package_name or ''
        self.source_root = source_root or ''
        self.python_source_dirs = python_source_dirs
        self.source_roots = project_source_roots(self.source_root, python_source_dirs)
        # name -> whether a bare application passes the target directly
        self.annotation_functions: dict = {}
        self.annotation_type_targets: set = set()
        self._cache: dict = {} if cache is None else cache
        # the source file of each module being scanned -> its depth in the stack of scans
        self._loading: dict = {} if loading is None else loading
        # the smallest depth of a module whose circular import this scan cut short, or None
        self.cut_short_at: int | None = None
        # (source roots, module) of an absolute import or (source root, package, level, module) of a relative
        # one -> the source root and file it names, or None: the file system is asked once per compilation,
        # not once per importing module
        self._import_files = {} if import_files is None else import_files

    def scan(self, module: ast.Module) -> dict:
        for statement in module.body:
            if isinstance(statement, ast.ImportFrom):
                self._scan_import(statement)
            elif isinstance(statement, ast.FunctionDef) and self.declares_annotation(statement):
                self.annotation_functions[statement.name] = takes_target_directly(statement)
        return self.annotation_functions

    def declares_annotation(self, function: ast.FunctionDef) -> bool:
        if not returns_nested_function(function):
            return False
        for decorator in function.decorator_list:
            name = decorator_name(decorator)
            if (name == 'micronaut_annotation'
                    or name in self.annotation_type_targets
                    or name in self.annotation_functions):
                return True
        return False

    def _scan_import(self, statement: ast.ImportFrom):
        if statement.level == 0 and not statement.module:
            return
        for alias in statement.names:
            if alias.name == '*':
                continue
            bound_name = alias.asname or alias.name
            if statement.level == 0:
                # an absolute import names the same module from every module of the compilation
                import_key = (self.source_roots, statement.module)
            else:
                import_key = (self.source_root, self.package_name, statement.level, statement.module)
            if import_key in self._import_files:
                resolved = self._import_files[import_key]
            else:
                resolved = source_file_for_import(self.source_roots, self.source_root, self.package_name,
                                                  statement.level, statement.module)
                self._import_files[import_key] = resolved
            # a plain module of a source root, outside the Java namespaces, is the module Python imports
            if statement.level == 0 and not is_local_python_file_module(resolved, statement.module):
                class_element = self.callback_get_class_element(f'{statement.module}.{alias.name}')
                if class_element is not None:
                    if (_AnnotationTypes.isAnnotationType(class_element)
                            and _AnnotationTypes.targetsAnnotationType(class_element)):
                        self.annotation_type_targets.add(bound_name)
                    continue
            if resolved is None:
                continue
            functions = self._module_annotation_functions(*resolved)
            if alias.name in functions:
                self.annotation_functions[bound_name] = functions[alias.name]

    def _module_annotation_functions(self, module_root: str, module_file: str) -> dict:
        key = os.path.abspath(module_file)
        cached = self._cache.get(key)
        if cached is not None:
            return cached
        loading_depth = self._loading.get(key)
        if loading_depth is not None:
            # a circular import: the module is being scanned higher up the stack, so the answers that
            # depend on it until that scan completes are incomplete
            self._cut_short(loading_depth)
            return {}
        depth = len(self._loading)
        self._loading[key] = depth
        scanner = None
        try:
            with open(module_file, 'r', encoding='utf-8') as source:
                module = ast.parse(source.read(), filename=module_file)
            scanner = AnnotationFunctionScanner(
                self.callback_get_class_element,
                package_name_of_source_file(module_root, module_file),
                module_root,
                self._cache,
                self._loading,
                self._import_files,
                self.python_source_dirs
            )
            names = scanner.scan(module)
        except (OSError, SyntaxError, ValueError):
            names = {}
        finally:
            del self._loading[key]
        cut_short_at = scanner.cut_short_at if scanner is not None else None
        if cut_short_at is not None and cut_short_at < depth:
            # the scan cut short a cycle through a module further up the stack: the answer depends on the
            # module the scan entered the cycle at, so it is neither cached nor complete for the caller
            self._cut_short(cut_short_at)
        else:
            self._cache[key] = names
        return names

    def _cut_short(self, depth: int) -> None:
        if self.cut_short_at is None or depth < self.cut_short_at:
            self.cut_short_at = depth

# A single leading underscore: a double-underscore name is mangled when it is referenced inside a class
# body, and the decorator is applied to classes defined inside a class or a method as well
JAVA_INTERFACE_DEFAULTS_DECORATOR = '_micronaut_java_interface_defaults'

# The runtime class of a Python type does not extend the Java interfaces it implements, so the default
# methods of those interfaces are added by the runtime (io.micronaut.context.python.PythonInterfaceDefaults)
JAVA_INTERFACE_DEFAULTS_DECORATOR_CODE = f'''
def {JAVA_INTERFACE_DEFAULTS_DECORATOR}(*interface_names):
    def decorator(cls):
        import java
        return java.type('io.micronaut.context.python.PythonInterfaceDefaults').install(cls, interface_names)
    return decorator
'''

# The top-level segments of import modules the compiler reserves for Java: an import from such a module that
# names no class on the compile classpath cannot be satisfied by any Python module at run time.
JAVA_IMPORT_NAMESPACES = frozenset({"micronaut", "io", "java", "javax", "jakarta"})

# ``pyronaut.build`` holds the names the pyronaut build tools read (Dependency, MavenRepository, ...), which the
# application never sees, and the compiler switches, which stay decorators: the processor resolves them by the
# name they are imported from, and at run time, where the module does not exist, they return what they decorate
# (the switches are source-only annotations). A single argument that is no switch value is the decorated target,
# which may be a descriptor (a property) rather than a callable.
PYRONAUT_BUILD_MODULE = 'pyronaut.build'
PYRONAUT_BUILD_SWITCHES = frozenset({"CompileStatic", "TypeChecked"})
# the calls the build tools read; the statements making them are removed, as their module is
PYRONAUT_BUILD_CALLS = frozenset({"Dependency", "MavenRepository", "AppConfig"})
# The code generated for pyronaut.build at run time reads no global of the application, which may define any name
# (getattr, len, isinstance, ...): what it needs of the builtins it reads from the builtins module, which an import
# statement in its own body binds (an import statement finds its module through the interpreter, never through a
# global), and the rest it is given, or binds, itself; the names it binds in the module start with the generated prefix.
# What the names of pyronaut.build are at run time: the functions of a module of the Micronaut runtime, which every
# application context can import (micronaut-context-python serves it, from its virtual file system or its classpath):
# the build calls, which do nothing (Dependency and MavenRepository stay distinct objects, as the keys of a dict), the
# switches, which return what they decorate, and the helpers of a guarded call. A module binds those it uses, at its
# top, to names of the generated prefix (_unused_prefix), {prefix}_build_{member}, with one import statement; a
# ``from pyronaut.build import Dependency as configure`` then binds configure to {prefix}_build_Dependency, and the
# stand-in of ``import pyronaut.build`` (``pb.Dependency``) holds them.
# Every module of the interpreter binds the same functions: a module reads a build call another module bound (the
# pyronaut package's build, which the first import of pyronaut.build sets, or a name it exports) as one of its own, a
# build call or a switch pickles by reference, as the runtime module's function, and reads back as itself in any
# application context, and their globals are the runtime module's, so whatever holds one (the pyronaut package's build,
# which outlives the module setting it) keeps no module of the application alive.
# A statement calling a name that may still hold a build call, which the analysis cannot erase, reads the name once and
# calls what it read only where that is none of them, ``if {prefix}_build_hold(configure):
# {prefix}_build_take()(build_only())``, so the arguments, which may name what exists only in the build, are never
# evaluated for nothing, and no name is bound in its scope (see the runtime module for hold and take).
PYRONAUT_BUILD_RUNTIME_MODULE = 'micronaut_pyronaut_build'
# the helpers of a guarded statement, which a module binds where it guards one
PYRONAUT_BUILD_GUARD_HELPERS = ('hold', 'take')
# the stand-ins of the module pyronaut.build and of the package pyronaut, which an import of pyronaut.build binds
PYRONAUT_BUILD_STAND_IN = 'build'
PYRONAUT_BUILD_PACKAGE_STAND_IN = 'package'
# the helpers of a from-import of pyronaut.build: load reads a name the import names from the stand-in, once, raising
# the ImportError a from-import raises where the stand-in holds none; exported reads what a star import binds, as
# Python's does: the names of __all__, or the public keys of the stand-in's __dict__, each read once with getattr
PYRONAUT_BUILD_IMPORT_HELPER = 'load'
PYRONAUT_BUILD_STAR_HELPER = 'exported'


def pyronaut_build_runtime_import(prefix: str, members) -> str:
    """
    The statement binding the members ``members`` of the runtime module of pyronaut.build, build calls, switches and
    the helpers of a guarded call, to names of the generated prefix (PYRONAUT_BUILD_RUNTIME_MODULE).
    """
    names = ', '.join(f'{member} as {pyronaut_build_sentinel(prefix, member)}' for member in sorted(members))
    return f'from {PYRONAUT_BUILD_RUNTIME_MODULE} import {names}\n'


# the name ``pyronaut.build`` is read through at run time after an unaliased ``import pyronaut.build``, which leaves
# ``pyronaut`` to the other imports binding it (``import pyronaut.http``); the names generated for pyronaut.build start
# with it, extended until no name of the module does (_unused_prefix), so none is one the application uses
PYRONAUT_BUILD_RUNTIME_NAME = '_pyronaut_build'
# ``import pyronaut.build as pb``: the alias is bound to the runtime module's stand-in of pyronaut.build, one object
# for the interpreter holding the switches and the build calls, so ``@pb.CompileStatic`` runs and a name one import of
# it sets is read through every other, as through a module
PYRONAUT_BUILD_MODULE_RUNTIME_CODE = '''
{alias} = {build}
'''
# ``import pyronaut.build``: besides the name the rewritten reads use, pyronaut is bound, as the import binds it, to the
# pyronaut package, so a read left as written still runs (one if arm imports pyronaut.build, the other assigns pyronaut)
# and a write reaches the package. As the import sets its submodule on the package, build is set to the stand-in of
# pyronaut.build where the package has none; with no package, pyronaut is the runtime module's stand-in of the package,
# one object for the interpreter as a package is, whose build is the stand-in of pyronaut.build.
PYRONAUT_BUILD_PACKAGE_RUNTIME_CODE = '''
def {name}():
    import builtins
    try:
        import pyronaut as package
    except builtins.ModuleNotFoundError as error:
        if error.name != 'pyronaut':
            raise
        package = {package}
    if not builtins.hasattr(package, 'build'):
        package.build = {build}
    return {build}, package
{alias}, pyronaut = {name}()
del {name}
'''


def pyronaut_build_module_runtime_code(alias: str | None, prefix: str = PYRONAUT_BUILD_RUNTIME_NAME) -> str:
    """
    The statements binding an alias of ``import pyronaut.build`` at run time, where the module does not exist: with no
    alias, the name ``prefix`` and ``pyronaut``. ``prefix`` starts no name of the module (_unused_prefix). The alias is
    the runtime module's stand-in of pyronaut.build (PYRONAUT_BUILD_RUNTIME_MODULE), whose build calls are what a
    guarded call through it (``pb.Dependency(...)``) tells apart by identity.
    """
    template = PYRONAUT_BUILD_PACKAGE_RUNTIME_CODE if alias is None else PYRONAUT_BUILD_MODULE_RUNTIME_CODE
    return template.format(
        # never the name of a member, {prefix}_build_{member}
        name=f'{prefix}_module_{alias or prefix}',
        alias=alias or prefix,
        build=pyronaut_build_sentinel(prefix, PYRONAUT_BUILD_STAND_IN),
        package=pyronaut_build_sentinel(prefix, PYRONAUT_BUILD_PACKAGE_STAND_IN),
    )


def pyronaut_build_sentinel(prefix: str, member: str) -> str:
    """The name a member of the runtime module of pyronaut.build is bound to (PYRONAUT_BUILD_RUNTIME_MODULE)."""
    return f'{prefix}_build_{member}'


def pyronaut_build_runtime_code(node: ast.ImportFrom, prefix: str) -> str:
    """
    The definitions binding the names a ``from pyronaut.build import ...`` binds at run time, in their order: each to
    the attribute of the stand-in of pyronaut.build (PYRONAUT_BUILD_RUNTIME_MODULE) it names, read as the import runs,
    as a from-import reads its module's: a module setting ``pb.Dependency`` before the import gives it what it set.
    A name the stand-in does not hold (a module deleted it) raises the ImportError the import raises; a star import
    binds a public name of pyronaut.build only where what it exports holds it, leaving the name as it was otherwise,
    from the one read of each name the star import makes (the runtime module's exported), held under a name of the
    generated prefix until the names are bound.
    """
    definitions = []
    for alias in node.names:
        if alias.name == '*':
            exported = pyronaut_build_sentinel(prefix, PYRONAUT_BUILD_STAR_HELPER)
            held = f'{exported}_names'
            definitions.append(f'{held} = {exported}()\n')
            for member in sorted(PYRONAUT_BUILD_SWITCHES | PYRONAUT_BUILD_CALLS):
                definitions.append(f'if {member!r} in {held}:\n    {member} = {held}[{member!r}]\n')
            definitions.append(f'del {held}\n')
        else:
            load = pyronaut_build_sentinel(prefix, PYRONAUT_BUILD_IMPORT_HELPER)
            definitions.append(f'{alias.asname or alias.name} = {load}({alias.name!r})\n')
    return ''.join(definitions)


def _may_reach_build_call(value, names: set, roots: set) -> bool:
    """
    Whether an expression may evaluate to a build call: a name that may hold one, or a build call read through a name
    an import of pyronaut.build binds (pb.Dependency, pyronaut.build.Dependency).
    """
    if isinstance(value, ast.Name):
        return value.id in names
    if isinstance(value, ast.Attribute) and value.attr in PYRONAUT_BUILD_CALLS:
        path = _dotted_name(value.value)
        return path is not None and path.split('.')[0] in roots
    return False


def _build_call_aliases(module: ast.Module, names: set, roots: set) -> tuple:
    """
    The names that may hold a build call, and those that may hold pyronaut.build, anywhere in the module, with the
    names a plain assignment binds to either: ``cb = pb.Dependency`` (or ``cb = Dependency``, ``other = cb``) makes cb
    a name that may hold a build call, ``m = pb`` a name through which one is read, to a fixed point. Only a name
    assigned with ``=`` follows: an attribute, a subscript, an unpacked target, a container or a function's return
    holding a build call does not.
    """
    names, roots = set(names), set(roots)
    assignments = [node for node in ast.walk(module) if isinstance(node, ast.Assign)]
    changed = bool(names or roots)
    while changed:
        changed = False
        for assignment in assignments:
            targets = [target.id for target in assignment.targets if isinstance(target, ast.Name)]
            # a name may hold a build call in one scope and pyronaut.build in another: what it is assigned to may be
            # either, each followed on its own
            bindings = []
            if _may_reach_build_call(assignment.value, names, roots):
                bindings.append(names)
            if isinstance(assignment.value, ast.Name) and assignment.value.id in roots:
                bindings.append(roots)
            for bound in bindings:
                for target in targets:
                    if target not in bound:
                        bound.add(target)
                        changed = True
    return names, roots


def _build_call_imports(module: ast.Module) -> tuple:
    """
    What the imports of pyronaut.build anywhere in the module bind: the names a ``from pyronaut.build import ...`` binds
    to a build call, the names an ``import pyronaut.build`` binds (its alias, or pyronaut), through which a build call
    is read as an attribute, the build calls they bind (every one, for an import of the module), and the other members
    of the runtime module they bind: the switches, and the stand-ins an import of the module binds.
    """
    names = set()
    roots = set()
    members = set()
    switches = set()
    for node in ast.walk(module):
        if isinstance(node, ast.ImportFrom) and node.module == PYRONAUT_BUILD_MODULE and node.level == 0:
            for alias in node.names:
                if alias.name == '*':
                    names |= PYRONAUT_BUILD_CALLS
                    members |= PYRONAUT_BUILD_CALLS
                    switches |= PYRONAUT_BUILD_SWITCHES
                elif alias.name in PYRONAUT_BUILD_CALLS:
                    names.add(alias.asname or alias.name)
                    members.add(alias.name)
                elif alias.name in PYRONAUT_BUILD_SWITCHES:
                    switches.add(alias.name)
                # the names are read from the stand-in of the module as the import runs
                if alias.name == '*':
                    switches |= {PYRONAUT_BUILD_STAND_IN, PYRONAUT_BUILD_STAR_HELPER}
                else:
                    switches.add(PYRONAUT_BUILD_IMPORT_HELPER)
        elif isinstance(node, ast.Import):
            for alias in node.names:
                if alias.name == PYRONAUT_BUILD_MODULE:
                    roots.add(alias.asname or alias.name.split('.')[0])
                    members |= PYRONAUT_BUILD_CALLS
                    switches |= PYRONAUT_BUILD_SWITCHES
                    switches.add(PYRONAUT_BUILD_STAND_IN)
                    if alias.asname is None:
                        switches.add(PYRONAUT_BUILD_PACKAGE_STAND_IN)
    names, roots = _build_call_aliases(module, names, roots)
    return names, roots, members, switches


def pyronaut_build_switches(node: ast.ImportFrom) -> list:
    """The compiler switches a ``from pyronaut.build import ...`` binds, as the aliases of the import."""
    if node.level != 0:
        return []
    return [alias for alias in node.names if alias.name in PYRONAUT_BUILD_SWITCHES]


def _unused_prefix(tree: ast.AST, prefix: str) -> str:
    """``prefix``, extended with underscores until no name the tree binds, reads or imports starts with it."""
    identifiers = set()
    for node in ast.walk(tree):
        for field, value in ast.iter_fields(node):
            if field in ('id', 'name', 'arg', 'asname', 'attr', 'rest', 'names'):
                values = value if isinstance(value, list) else [value]
                identifiers.update(part for item in values if isinstance(item, str) for part in item.split('.'))
    while any(identifier.startswith(prefix) for identifier in identifiers):
        prefix += '_'
    return prefix


# the fields of a definition evaluated in the enclosing scope, in the order Python evaluates them (the annotations of the
# parameters, in args, after the defaults)
_ENCLOSING_SCOPE_FIELDS = ('decorator_list', 'type_params', 'bases', 'keywords', 'args', 'returns')
_ARGUMENTS_EVALUATION_ORDER = ('defaults', 'kw_defaults', 'posonlyargs', 'args', 'vararg', 'kwonlyargs', 'kwarg')


def _parameter_names(arguments: ast.arguments) -> set:
    """The names the parameters of a function or lambda bind in its body."""
    names = {argument.arg for argument in arguments.posonlyargs + arguments.args + arguments.kwonlyargs}
    names.update(argument.arg for argument in (arguments.vararg, arguments.kwarg) if argument is not None)
    return names


def _stored_names(target) -> set:
    """The names an assignment target binds: not an attribute or a subscript stored to (pyronaut.build.marker = ...)."""
    return {n.id for n in ast.walk(target) if isinstance(n, ast.Name) and isinstance(n.ctx, ast.Store)}


_COMPREHENSION_NODES = (ast.ListComp, ast.SetComp, ast.DictComp, ast.GeneratorExp)
_BUILTIN_NAMES = frozenset(dir(builtins))


class _ScopeBindings:
    """
    What the statements of the module or of a function bind anywhere in it, for a function nested in it, whose body
    reads a name of the nearest scope binding it when it runs, after any of these bindings may have run.
    """
    __slots__ = ('bound', 'calls', 'modules', 'declared_global', 'declared_nonlocal', 'wildcards', 'build_imports',
                 'imports_build_package')

    def __init__(self, bound: set, calls: set, modules: set):
        # every name the scope binds, or makes its own: a build name bound in it stays one only where nothing else
        # in the scope binds it
        self.bound = bound
        # the names it binds other than to a build call of pyronaut.build, and other than to pyronaut.build itself
        self.calls = calls
        # the paths read as pyronaut.build (_track_build_module_import: a name bound to it, or pyronaut.build after an
        # unaliased import) it may bind to something else: the build module and the pyronaut package are two bindings
        self.modules = modules
        # a function's own global and nonlocal declarations: the names it reads from the module, or from a function
        # enclosing it, as do the functions nested in it
        self.declared_global: set = set()
        self.declared_nonlocal: set = set()
        # the module's: the positions of its statements holding a wildcard import of another module, which may bind
        # any name, and of its statements that import a build name, unconditionally, by (name, module) as rebinds reads
        self.wildcards: list = []
        self.build_imports: dict = {}
        # a function's: whether it holds an unaliased import pyronaut.build, which binds the name of the build module
        # the rewritten reads of pyronaut.build use (MicronautRuntimeTransformer.build_runtime_name) beside pyronaut
        self.imports_build_package = False

    def rebinds(self, name: str, module: bool) -> bool:
        """Whether the scope may bind a build call's name (``module``: the path pyronaut.build is read through) otherwise."""
        return name in (self.modules if module else self.calls)

    def wildcard_may_rebind(self, name: str, module: bool, position: int) -> bool:
        """
        Whether a wildcard import may have rebound a name a function defined in the module's statement at ``position``
        reads when it runs: unless the name is imported from pyronaut.build, unconditionally, before the function is
        defined and after every wildcard import.
        """
        if not self.wildcards:
            return False
        imported = [index for index in self.build_imports.get((name, module), ()) if index < position]
        return not imported or max(self.wildcards) > max(imported)


def _comprehension_walrus_targets(comprehension) -> set:
    """
    The names a walrus in a comprehension binds in the scope enclosing it, nested comprehensions included: not one in
    the body of a lambda in it, whose scope it is, though a lambda's defaults run in the comprehension.
    """
    names: set = set()
    pending = [comprehension]
    while pending:
        node = pending.pop()
        if isinstance(node, ast.NamedExpr) and isinstance(node.target, ast.Name):
            names.add(node.target.id)
        if isinstance(node, ast.Lambda):
            pending.extend(d for d in node.args.defaults + node.args.kw_defaults if d is not None)
            continue
        pending.extend(ast.iter_child_nodes(node))
    return names


def _module_paths(name: str) -> set:
    """The paths a name may read pyronaut.build through: the name, and pyronaut.build where it is pyronaut."""
    return {name, PYRONAUT_BUILD_MODULE} if name == PYRONAUT_BUILD_MODULE.split('.')[0] else {name}


def _scope_bindings(body: list, function_scope: bool, eager_annotations: bool = True) -> _ScopeBindings:
    """
    What one scope's statements bind: a walrus in a comprehension binds its name in the scope; the decorators, bases,
    keywords, defaults and, unless ``from __future__ import annotations`` defers them, the parameter and return
    annotations of a definition run in it, its body does not. An annotation without a value binds nothing; in a
    function it makes the name the function's own, and a function never evaluates the annotation of a local.
    """
    bound: set = set()
    calls: set = set()
    modules: set = set()
    pending = list(body)
    while pending:
        node = pending.pop()
        if isinstance(node, ast.ImportFrom) and node.module == PYRONAUT_BUILD_MODULE and node.level == 0:
            for alias in node.names:
                if alias.name == '*':
                    bound.update(PYRONAUT_BUILD_SWITCHES | PYRONAUT_BUILD_CALLS)
                    calls.update(PYRONAUT_BUILD_SWITCHES)
                    modules.update(PYRONAUT_BUILD_SWITCHES | PYRONAUT_BUILD_CALLS)
                else:
                    name = alias.asname or alias.name
                    bound.add(name)
                    modules.update(_module_paths(name))
                    if alias.name not in PYRONAUT_BUILD_CALLS:
                        calls.add(name)
            continue
        if isinstance(node, ast.ImportFrom) and any(alias.name == '*' for alias in node.names):
            # only the module may hold one: its scope records where (_module_scope_bindings)
            continue
        if isinstance(node, ast.Import):
            for alias in node.names:
                name = alias.asname or alias.name.split('.')[0]
                bound.add(name)
                calls.add(name)
                if alias.asname is not None and alias.name == PYRONAUT_BUILD_MODULE:
                    # binds the name to the build module: pyronaut.build read through it is not
                    modules.update(_module_paths(name) - {name})
                elif alias.asname is None and name == PYRONAUT_BUILD_MODULE.split('.')[0]:
                    # import pyronaut.build, or pyronaut.http, binds pyronaut to the package, through which
                    # pyronaut.build stays the build module, and which the build module bound to pyronaut is not
                    modules.add(name)
                else:
                    modules.update(_module_paths(name))
            continue
        if isinstance(node, ast.AnnAssign):
            if node.value is not None:
                pending.extend((node.target, node.value))
            elif not isinstance(node.target, ast.Name):
                # the target's own parts (an attribute's owner, a subscript's index) are evaluated, in a function too,
                # and not stored to
                pending.append(node.target)
            elif function_scope:
                bound.add(node.target.id)
            if eager_annotations and not function_scope:
                # the module and a class body evaluate the annotation
                pending.append(node.annotation)
            continue
        if isinstance(node, _COMPREHENSION_NODES):
            names = _comprehension_walrus_targets(node)
        else:
            names = set()
            _bound_by(node, names)
        bound.update(names)
        calls.update(names)
        modules.update(*(_module_paths(name) for name in names))
        if isinstance(node, _COMPREHENSION_NODES):
            continue
        if isinstance(node, (ast.FunctionDef, ast.AsyncFunctionDef, ast.ClassDef, ast.Lambda)):
            pending.extend(node.decorator_list if not isinstance(node, ast.Lambda) else [])
            if isinstance(node, ast.ClassDef):
                pending.extend(node.bases)
                pending.extend(class_keyword.value for class_keyword in node.keywords)
            else:
                pending.extend(d for d in node.args.defaults + node.args.kw_defaults if d is not None)
                if eager_annotations and not isinstance(node, ast.Lambda):
                    arguments = node.args
                    parameters = arguments.posonlyargs + arguments.args + arguments.kwonlyargs
                    parameters += [p for p in (arguments.vararg, arguments.kwarg) if p is not None]
                    pending.extend(p.annotation for p in parameters if p.annotation is not None)
                    if node.returns is not None:
                        pending.append(node.returns)
            continue
        pending.extend(ast.iter_child_nodes(node))
    return _ScopeBindings(bound, calls, modules)


def _defers_annotations(module: ast.Module) -> bool:
    """Whether ``from __future__ import annotations`` leaves the module's annotations unevaluated."""
    return any(isinstance(statement, ast.ImportFrom) and statement.module == '__future__'
               and any(alias.name == 'annotations' for alias in statement.names) for statement in module.body)


def _declared_writes(root, kind, eager_annotations: bool) -> _ScopeBindings:
    """
    What the functions and class bodies in ``root``, itself included, bind of the names they declare global (``kind``
    ast.Global) or nonlocal: a declaration alone binds nothing.
    """
    writes = _ScopeBindings(set(), set(), set())
    for node in ast.walk(root):
        if not isinstance(node, (ast.FunctionDef, ast.AsyncFunctionDef, ast.ClassDef)):
            continue
        declared = _declared_in_scope(node, kind)
        if not declared:
            continue
        written = _scope_bindings(node.body, not isinstance(node, ast.ClassDef), eager_annotations)
        writes.bound.update(declared & written.bound)
        writes.calls.update(declared & written.calls)
        writes.modules.update(module for module in written.modules if module.split('.')[0] in declared)
    return writes


def _class_global_writes(statements: list, eager_annotations: bool) -> _ScopeBindings:
    """
    What the class bodies in statements, outside the functions in them, bind of the names they declare global, by kind
    as _scope_bindings has it: they run with the statements, and bind the module's.
    """
    writes = _ScopeBindings(set(), set(), set())
    pending = list(statements)
    while pending:
        node = pending.pop()
        if isinstance(node, (ast.FunctionDef, ast.AsyncFunctionDef, ast.Lambda)):
            continue
        if isinstance(node, ast.ClassDef):
            declared = _declared_in_scope(node, ast.Global)
            if declared:
                written = _scope_bindings(node.body, False, eager_annotations)
                writes.bound.update(declared & written.bound)
                writes.calls.update(declared & written.calls)
                writes.modules.update(module for module in written.modules if module.split('.')[0] in declared)
        pending.extend(ast.iter_child_nodes(node))
    return writes


def _scope_nodes(statements: list):
    """The nodes of statements in their scope: not those in the bodies of the functions and classes in them."""
    pending = list(statements)
    while pending:
        node = pending.pop()
        yield node
        if not isinstance(node, SCOPE_NODES):
            pending.extend(ast.iter_child_nodes(node))


def _function_global_writes(module: ast.Module, eager_annotations: bool) -> _ScopeBindings:
    """
    What the functions in a module, and the class bodies in them, bind of the names they declare global: unlike the
    module's statements, and the class bodies they run, these may run at any call.
    """
    writes = _ScopeBindings(set(), set(), set())
    for node in ast.walk(module):
        if isinstance(node, (ast.FunctionDef, ast.AsyncFunctionDef)):
            written = _declared_writes(node, ast.Global, eager_annotations)
            writes.bound.update(written.bound)
            writes.calls.update(written.calls)
            writes.modules.update(written.modules)
    return writes


# the expressions that may run a function of the module: a call, an await, a comprehension (a generator it iterates)
_CALLING_NODES = (ast.Call, ast.Await, ast.YieldFrom) + _COMPREHENSION_NODES

# the methods only building a class's object, or a subclass, runs: a call of the class, a class statement deriving it
_CONSTRUCTION_METHODS = frozenset({'__init__', '__new__', '__init_subclass__'})

# the builtins whose result is a value of a builtin type: iterating it, or entering it, runs none of the module's code
_BUILTIN_VALUE_FUNCTIONS = frozenset({'range', 'open', 'list', 'tuple', 'dict', 'set', 'frozenset', 'str', 'bytes',
                                      'bytearray', 'sorted', 'memoryview'})

# the builtins that only read the type of their one argument, or its identity: they run no method of it, whatever it is
# (callable reads the type's __call__ slot, type(value) the type)
_IDENTITY_BUILTINS = frozenset({'id', 'callable', 'type'})

# the builtins that run a method of their arguments a function defined by def holds as a builtin one (its __hash__,
# __repr__, __str__), and never another: given only such functions and literals (a class's metaclass may define them)
_FUNCTION_INSPECTING_BUILTINS = frozenset({'hash', 'repr', 'str'})

# the builtins that check a value against a class: only against builtin types (a metaclass's __instancecheck__ may call
# the value), given a literal, a function of the module or a builtin
_CHECKING_BUILTINS = frozenset({'isinstance', 'issubclass'})

# the builtins whose result is a builtin container, iterated by builtin code only. What a call of one runs as it
# makes the container (iterating, comparing or hashing its arguments, calling a key) is the call's own judgement,
# _harmless; iterating the result afterwards calls nothing the module defines:
# - range, str, bytes, bytearray, memoryview: a sequence of ints or characters (a memoryview's buffer is a bytes or
#   bytearray value, or the call is not _harmless);
# - list, tuple, sorted: a list or tuple holding the elements already taken from the argument;
# - set, frozenset, dict: a hash table built when called; iterating yields its elements or keys, no hashing again;
# - reversed, enumerate, zip: an iterator over the argument, which iterates only where the argument is a builtin
#   container (a user iterable is no literal, so the call is not _harmless after an escape).
# map and filter call their function as they are iterated, and iter(callable, sentinel) calls it on each step: none of
# them is listed, so unpacking one keeps judging the call as code that may run a writer.
_CONTAINER_BUILTINS = frozenset({'range', 'list', 'tuple', 'set', 'frozenset', 'dict', 'str', 'bytes', 'bytearray',
                                 'memoryview', 'sorted', 'reversed', 'zip', 'enumerate'})

# the builtins that, given literals only, may still run a function of the module through a hook the interpreter looks
# up when called: a literal names code (exec, eval, __import__; compile decodes a bytes source through the codec its
# coding comment names), or the builtin calls a hook of the sys module the application may replace (print, input,
# help and the site's license, credits and copyright write to sys.stdout; breakpoint calls sys.breakpointhook; exit
# and quit close sys.stdin)
_HOOKED_BUILTINS = frozenset({'exec', 'eval', 'compile', '__import__', 'print', 'input', 'help', 'license', 'credits',
                              'copyright', 'breakpoint', 'exit', 'quit'})

# the builtins converting between str and bytes, by the position of their first argument naming a codec or an error
# handler (encoding, then errors). Codecs are special among builtins taking literals: their argument is a name, looked
# up in a registry the application extends, codecs.register a search function finding an encoding by name and
# codecs.register_error a handler, so a literal name may call either. Other builtins taking a literal choice of
# behaviour (int(x, base), format(x, spec), round(x, digits)) choose among builtin code only.
_CODEC_BUILTINS = {'str': 1, 'bytes': 1, 'bytearray': 1, 'open': 3}

# the names of the builtin types
_BUILTIN_TYPE_NAMES = frozenset(name for name in dir(builtins) if isinstance(getattr(builtins, name), type))

# the expressions whose value is of a builtin type
_BUILTIN_VALUE_NODES = (ast.Constant, ast.List, ast.Tuple, ast.Set, ast.Dict, ast.JoinedStr, ast.ListComp, ast.SetComp,
                        ast.DictComp)


def _run_nodes(nodes: list, eager_annotations: bool = True):
    """
    The nodes that run where nodes run: not the bodies of the functions and lambdas they define, which run when these
    are called, but their decorators, defaults and (``eager_annotations``: unless the module defers them) parameter
    and return annotations, and the body of a class they define; the annotation of an annotated assignment only where
    annotations are eager.
    """
    pending = list(nodes)
    while pending:
        node = pending.pop()
        yield node
        if isinstance(node, ast.AnnAssign) and not eager_annotations:
            pending.extend(part for part in (node.target, node.value) if part is not None)
            continue
        if isinstance(node, (ast.FunctionDef, ast.AsyncFunctionDef, ast.Lambda)):
            arguments = node.args
            pending.extend(default for default in arguments.defaults + arguments.kw_defaults if default is not None)
            if not isinstance(node, ast.Lambda):
                pending.extend(node.decorator_list)
                if eager_annotations:
                    parameters = arguments.posonlyargs + arguments.args + arguments.kwonlyargs + [
                        parameter for parameter in (arguments.vararg, arguments.kwarg) if parameter is not None]
                    pending.extend(parameter.annotation for parameter in parameters
                                   if parameter.annotation is not None)
                    if node.returns is not None:
                        pending.append(node.returns)
            continue
        pending.extend(ast.iter_child_nodes(node))


def _unconditional_bindings(statement) -> set:
    """The names a statement of the module binds to a definition or an import whenever it runs."""
    if isinstance(statement, (ast.FunctionDef, ast.AsyncFunctionDef, ast.ClassDef)):
        return {statement.name}
    if isinstance(statement, ast.Import):
        return {(alias.asname or alias.name).split('.')[0] for alias in statement.names}
    if isinstance(statement, ast.ImportFrom):
        return {alias.asname or alias.name for alias in statement.names if alias.name != '*'}
    return set()


def _wildcard_positions(module: ast.Module) -> tuple:
    """
    Where a wildcard import of a module other than pyronaut.build may bind names (any name, a builtin's included): the
    positions of the module's statements holding one, in order, and by name the positions of the statements binding
    it again unconditionally, by a definition or an import, from the statement after them on.
    """
    wildcards = []
    rebindings: dict = {}
    for index, statement in enumerate(module.body):
        if any(_is_wildcard_import(node) for node in _scope_nodes([statement])):
            wildcards.append(index)
        for name in _unconditional_bindings(statement):
            rebindings.setdefault(name, []).append(index)
    return wildcards, rebindings


def _code_contexts(module: ast.Module) -> dict:
    """
    The context each node of a module runs in, by id: (the index of the module's statement holding it, whether it runs
    in a function: in its body, a lambda's, or a generator expression's, which run later but for the iterable of its
    first for, evaluated where the expression is).
    """
    contexts = {}
    for index, statement in enumerate(module.body):
        pending = [(statement, False)]
        # the first iterables of the generator expressions, by id: the context of their expression
        immediate = {}
        while pending:
            node, in_function = pending.pop()
            in_function = immediate.pop(id(node), in_function)
            contexts[id(node)] = (index, in_function)
            if isinstance(node, ast.GeneratorExp):
                immediate[id(node.generators[0].iter)] = in_function
            deferring = isinstance(node, (ast.FunctionDef, ast.AsyncFunctionDef, ast.Lambda))
            for field, value in ast.iter_fields(node):
                runs_later = in_function or isinstance(node, ast.GeneratorExp) or (deferring and field == 'body')
                for child in value if isinstance(value, list) else [value]:
                    if isinstance(child, ast.AST):
                        pending.append((child, runs_later))
    return contexts


class _WriterGraph:
    """
    The functions and classes of a module that may bind a name they declare global when they run (W): those binding
    one, or a class body in them binding one, and those that may run another, to a fixed point. A function may run one
    it calls by name, a class may run its methods and those of its bases. What a function calls is what its body
    runs: the decorators, defaults and eager annotations of the functions it defines too. Where a member of W escapes
    (is read other than as the function a call applies, or a builtin only inspects: passed, stored, returned, a
    decorator or a base; a decorated one, which its decorators receive as a value; a lambda, a generator, a coroutine
    and a method other than a constructor's are values the code holding them runs), a call of an unknown function may
    run it: one of a parameter, of a name bound to a value, of an attribute, and one of a builtin unless every argument
    is a literal (a builtin calls the callables it is passed, and the methods of the values) or the builtin only
    inspects them; so may iterating a value, or entering it, that is not of a builtin type. Where none escapes, a
    builtin no name of the module shadows runs none. Where a wildcard import of another module may have run, a name it
    may have bound is no builtin, nor known to be the module's function or class, until a definition binds it again.
    """

    def __init__(self, module: ast.Module | None = None, eager_annotations: bool = True):
        self.writers: set = set()
        self.escapes = False
        # the names bound only to functions and classes of the module, undecorated: a call of one runs that
        self.known: set = set()
        self.known_classes: set = set()
        self.shadowed: set = set()
        self.known_functions: set = set()
        # where each node runs (_code_contexts), and where a wildcard import may bind names (_wildcard_positions)
        self.contexts: dict = {}
        self.wildcards: list = []
        self.rebindings: dict = {}
        # the nodes that run at all (_run_nodes of the module and of each function and lambda): not the annotations
        # a module defers
        self.running: set = set()
        # what the predicates found of a node, by kind and id (with the node, which keeps its id its own), for the
        # writers and escapes they read: cleared where these change
        self.memo: dict = {}
        self.eager_annotations = eager_annotations
        if module is None:
            return
        self.contexts = _code_contexts(module)
        self.wildcards, self.rebindings = _wildcard_positions(module)
        defined: dict = {}
        bound: set = set()
        decorated: set = set()
        applied: set = set()
        reads: list = []
        calls: list = []
        for node in ast.walk(module):
            if isinstance(node, (ast.FunctionDef, ast.AsyncFunctionDef, ast.ClassDef)):
                defined.setdefault(node.name, []).append(node)
                if node.decorator_list:
                    decorated.add(node.name)
            elif isinstance(node, ast.Call):
                applied.add(id(node.func))
                calls.append(node)
            elif isinstance(node, ast.Name):
                if isinstance(node.ctx, ast.Load):
                    reads.append(node)
                else:
                    bound.add(node.id)
            elif isinstance(node, ast.arg):
                bound.add(node.arg)
            elif isinstance(node, ast.alias):
                if node.name != '*':
                    bound.add((node.asname or node.name).split('.')[0])
            elif isinstance(node, ast.ExceptHandler):
                if node.name:
                    bound.add(node.name)
            elif isinstance(node, (ast.MatchAs, ast.MatchStar)):
                if node.name:
                    bound.add(node.name)
            elif isinstance(node, ast.MatchMapping):
                if node.rest:
                    bound.add(node.rest)
        self.shadowed = bound | set(defined)
        self.known = set(defined) - bound - decorated
        self.known_classes = {name for name in self.known
                              if all(isinstance(node, ast.ClassDef) for node in defined[name])}
        self.known_functions = {name for name in self.known
                                if all(isinstance(node, (ast.FunctionDef, ast.AsyncFunctionDef))
                                       for node in defined[name])}
        # a function a builtin only inspects, given nothing that may run the module's code, does not escape
        applied.update(id(argument) for call in calls if self._inspects(call) for argument in call.args)
        escaping_reads = {node.id for node in reads if id(node) not in applied}
        methods = {id(node) for definitions in defined.values() for definition in definitions
                   if isinstance(definition, ast.ClassDef) for node in _scope_nodes(definition.body)
                   if isinstance(node, (ast.FunctionDef, ast.AsyncFunctionDef))
                   and node.name not in _CONSTRUCTION_METHODS}
        units = []
        for node in ast.walk(module):
            if isinstance(node, (ast.FunctionDef, ast.AsyncFunctionDef)):
                declared = _declared_in_scope(node, ast.Global)
                writes = (bool(declared & _scope_bindings(node.body, True, eager_annotations).bound)
                          or bool(_class_global_writes(node.body, eager_annotations).bound))
                deferred = (isinstance(node, ast.AsyncFunctionDef) or id(node) in methods or bool(node.decorator_list)
                            or any(isinstance(inner, (ast.Yield, ast.YieldFrom)) for inner in _scope_nodes(node.body)))
                units.append((node, node.name, writes, deferred, list(_run_nodes(node.body, eager_annotations))))
            elif isinstance(node, ast.Lambda):
                units.append((node, None, False, True, list(_run_nodes([node.body], eager_annotations))))
            elif isinstance(node, ast.GeneratorExp):
                units.append((node, None, False, True, list(_run_nodes([node], eager_annotations))[1:]))
        self.running = {id(node) for node in _run_nodes(module.body, eager_annotations)} | {
            id(inner) for _, _, _, _, run in units for inner in run}
        classes = [node for node in ast.walk(module) if isinstance(node, ast.ClassDef)]
        members: set = set()
        changed = True
        while changed:
            changed = False
            self.writers = {name for node, name, *_ in units if name and id(node) in members} | {
                node.name for node in classes if id(node) in members}
            self.escapes = bool(self.writers & escaping_reads) or any(
                deferred for node, _, _, deferred, _ in units if id(node) in members) or any(
                node.decorator_list for node in classes if id(node) in members)
            self.memo = {}
            for node, _, writes, _, run in units:
                if id(node) not in members and (writes or any(self.node_runs_writer(inner) for inner in run)):
                    members.add(id(node))
                    changed = True
            for node in classes:
                if id(node) not in members and (
                        any(id(inner) in members for inner in _scope_nodes(node.body)
                            if isinstance(inner, (ast.FunctionDef, ast.AsyncFunctionDef)))
                        or any(self._runs_applied(base) for base in node.bases + [k.value for k in node.keywords])):
                    members.add(id(node))
                    changed = True

    def _wildcard_may_bind(self, name: ast.Name) -> bool:
        """
        Whether a wildcard import of another module may have bound a name where it is read: at the module's statement
        read, where the last one at it or before it binds it, unless a statement after that one, and before this one,
        binds it again; in a function, which runs after its definition, there too, or where one at the definition or
        after it does (a read nothing places runs anywhere).
        """
        if not self.wildcards:
            return False
        index, in_function = self.contexts.get(id(name), (0, True))
        if in_function and self.wildcards[-1] >= index:
            return True
        last = bisect.bisect_right(self.wildcards, index) - 1
        if last < 0:
            return False
        rebindings = self.rebindings.get(name.id, ())
        after = bisect.bisect_left(rebindings, self.wildcards[last])
        return not (after < len(rebindings) and rebindings[after] < index)

    def _memoized(self, kind: str, node, compute) -> bool:
        """What ``compute`` finds of a node, found once for the writers and escapes the graph holds."""
        entry = self.memo.get((kind, id(node)))
        if entry is not None and entry[0] is node:
            return entry[1]
        result = compute(node)
        self.memo[(kind, id(node))] = (node, result)
        return result

    def _hashable_literal(self, value) -> bool:
        """
        Whether hashing and comparing a value runs builtin code only: a constant, a string an f-string of literals
        makes, a builtin (a builtin type or function), a tuple of such.
        """
        if isinstance(value, ast.Tuple):
            return all(self._hashable_literal(element) for element in value.elts)
        if isinstance(value, ast.Name):
            return self._builtin(value)
        return isinstance(value, (ast.Constant, ast.JoinedStr)) and self._literal(value)

    def _literal(self, value) -> bool:
        """Whether an expression is a literal of a builtin type, of literals: no method of it runs the module's code."""
        if isinstance(value, ast.Constant):
            return True
        if isinstance(value, (ast.List, ast.Tuple)):
            return all(self._literal(element) for element in value.elts)
        if isinstance(value, ast.Set):
            # a set hashes its elements, and compares them
            return all(self._hashable_literal(element) for element in value.elts)
        if isinstance(value, ast.Dict):
            return all(key is not None and self._hashable_literal(key) for key in value.keys) and all(
                self._literal(element) for element in value.values)
        if isinstance(value, ast.JoinedStr):
            # (a constant of a builtin type formats with builtin code, by a format spec of literals)
            return all(isinstance(part, ast.Constant)
                       or (isinstance(part, ast.FormattedValue) and self._literal(part.value)
                           and (part.format_spec is None or self._literal(part.format_spec)))
                       for part in value.values)
        return False

    def _unpacks_harmlessly(self, call: ast.Call) -> bool:
        """
        Whether a call's unpacked arguments run no code of the module: *iterable iterates a value, **mapping calls the
        keys and __getitem__ of one; only a value of a builtin type (_unpacks_iterable), harmless itself, is iterated,
        and only a dict display or a dict(...) call is read as a mapping.
        """
        return all(self._unpacks_iterable(argument.value)
                   for argument in call.args if isinstance(argument, ast.Starred)) and all(
            (isinstance(keyword.value, ast.Dict) and self._harmless(keyword.value))
            or self._builtin_container_call(keyword.value, frozenset({'dict'}))
            for keyword in call.keywords if keyword.arg is None)

    def _unpacks_iterable(self, value) -> bool:
        """
        Whether iterating an unpacked value runs no code of the module, by what the value evaluates to: a constant or a
        string an f-string of literals makes, a harmless list, tuple, set or dict display, or a builtin's container
        (_builtin_container_call).
        """
        if isinstance(value, (ast.Constant, ast.JoinedStr)):
            return self._hashable_literal(value)
        if isinstance(value, (ast.List, ast.Tuple, ast.Set, ast.Dict)):
            return self._harmless(value)
        return self._builtin_container_call(value, _CONTAINER_BUILTINS)

    def _builtin_container_call(self, value, kinds: frozenset) -> bool:
        """
        Whether an expression is a call of a builtin of ``kinds`` (the unshadowed builtin where it is read), harmless
        itself (_harmless): its result is a builtin container, whose iteration or mapping runs builtin code only.
        """
        return (isinstance(value, ast.Call) and isinstance(value.func, ast.Name) and value.func.id in kinds
                and self._builtin(value.func) and self._harmless(value))

    def _builtin(self, name: ast.Name) -> bool:
        """Whether a name read is the builtin: no name of the module shadows it, no wildcard import may have."""
        return name.id in _BUILTIN_NAMES and name.id not in self.shadowed and not self._wildcard_may_bind(name)

    def _known(self, name: ast.Name, names: set | None = None) -> bool:
        """Whether a name read is bound only to the module's functions and classes (``names``: of a kind)."""
        return name.id in (self.known if names is None else names) and not self._wildcard_may_bind(name)

    def _runs_hook(self, call: ast.Call) -> bool:
        """
        Whether a call of a builtin may run a hook the interpreter finds when called, whatever its arguments: one of
        _HOOKED_BUILTINS, or a conversion of _CODEC_BUILTINS naming a codec or an error handler (an argument at or past
        the codec's position, an encoding or errors keyword, or arguments it cannot count: an unpacked one).
        """
        name = call.func.id
        if name in _HOOKED_BUILTINS:
            return True
        codec = _CODEC_BUILTINS.get(name)
        return codec is not None and (
            len(call.args) > codec or any(isinstance(argument, ast.Starred) for argument in call.args)
            or any(keyword.arg in (None, 'encoding', 'errors') for keyword in call.keywords))

    def _inspects(self, call: ast.Call) -> bool:
        """
        Whether a call is one of a builtin that only inspects its arguments: one reading the type or the identity of a
        value (_IDENTITY_BUILTINS), one running a method a function defined by def holds as a builtin one given such
        functions and literals (_FUNCTION_INSPECTING_BUILTINS), one checking a literal, a function of the module or a
        builtin against a builtin type, or a tuple of them (_CHECKING_BUILTINS).
        """
        function = call.func
        if not (isinstance(function, ast.Name) and not call.keywords and self._builtin(function)
                and not any(isinstance(argument, ast.Starred) for argument in call.args)):
            return False
        if function.id in _IDENTITY_BUILTINS:
            # (its argument is evaluated first)
            return len(call.args) == 1 and self._harmless(call.args[0])
        if function.id in _FUNCTION_INSPECTING_BUILTINS:
            return all(self._literal(argument)
                       or (isinstance(argument, ast.Name) and self._known(argument, self.known_functions))
                       for argument in call.args)
        if function.id in _CHECKING_BUILTINS:
            if len(call.args) != 2:
                return False
            checked = call.args[1].elts if isinstance(call.args[1], ast.Tuple) else [call.args[1]]
            return self._inspected_safely(call.args[0]) and all(
                isinstance(kind, ast.Name) and kind.id in _BUILTIN_TYPE_NAMES and self._builtin(kind)
                for kind in checked)
        return False

    def _harmless(self, value) -> bool:
        """
        Whether evaluating an expression may run no member of W: a literal, a name, a list or tuple display of such
        expressions, a set or dict display hashing only literals (_hashable_literal), a call the predicate finds runs
        none (node_runs_writer, which judges its unpacked arguments) of such expressions; anything else (an attribute
        read may run a property, a subscript, an operator or a comprehension a method) only where no member escapes.
        """
        return self._memoized('harmless', value, self._evaluates_harmlessly)

    def _evaluates_harmlessly(self, value) -> bool:
        if isinstance(value, (ast.Constant, ast.Name)):
            return True
        if isinstance(value, (ast.List, ast.Tuple)):
            return all(self._harmless(element) for element in value.elts)
        if isinstance(value, ast.Starred):
            # in a display: it iterates its value
            if self._unpacks_iterable(value.value):
                return True
        elif isinstance(value, ast.Set):
            if all(self._hashable_literal(element) for element in value.elts):
                return True
        elif isinstance(value, ast.Dict):
            if all(key is not None and self._hashable_literal(key) for key in value.keys):
                return all(self._harmless(element) for element in value.values)
        elif isinstance(value, ast.Call):
            if isinstance(value.func, ast.Name) and not self.node_runs_writer(value):
                return all(self._harmless(argument) for argument in value.args + [
                    keyword.value for keyword in value.keywords])
        return not self.escapes

    def _inspected_safely(self, argument) -> bool:
        """Whether a builtin checking an argument runs builtin code only: a literal, a function, a builtin."""
        return self._literal(argument) or (isinstance(argument, ast.Name) and (
            self._known(argument, self.known_functions) or self._builtin(argument)))

    def _runs_applied(self, function) -> bool:
        """Whether applying a value, calling it or deriving a class from it, may run a member of W."""
        if isinstance(function, ast.Name):
            if function.id in self.writers:
                return True
            if self._known(function) or self._builtin(function):
                return False
        return self.escapes

    def _of_known_type(self, value) -> bool:
        """Whether a value is of a builtin type, or of a class of the module outside W: its methods run no member."""
        if isinstance(value, _BUILTIN_VALUE_NODES):
            return True
        if isinstance(value, ast.Call) and isinstance(value.func, ast.Name):
            name = value.func
            return ((self._known(name, self.known_classes) and name.id not in self.writers)
                    or (self._builtin(name) and name.id in _BUILTIN_VALUE_FUNCTIONS))
        return False

    def protocol_runs_writer(self, value) -> bool:
        """Whether iterating a value, or entering and leaving it as a context manager, may run a member of W."""
        return self.escapes and not self._of_known_type(value)

    def node_runs_writer(self, node) -> bool:
        """
        Whether a node may run a member of W where it runs, its own parts aside: a call, an await, a comprehension's
        iterations, a definition's decorators, a class statement's bases and metaclass, a with or a for statement.
        """
        if not self.writers:
            return False
        return self._memoized('runs', node, self._runs_writer)

    def _runs_writer(self, node) -> bool:
        if isinstance(node, ast.Call):
            function = node.func
            if self.escapes and not self._unpacks_harmlessly(node):
                # its unpacked arguments may run one before it is called
                return True
            if isinstance(function, ast.Name) and self._builtin(function):
                # a builtin calls a callable it is passed, and the methods of a value of a type of the module; one
                # inspecting its arguments runs builtin code; one finding a hook by name may call it, literals or not
                if self._runs_hook(node):
                    return self.escapes
                return self.escapes and not self._inspects(node) and not all(
                    self._literal(argument) for argument in node.args + [keyword.value for keyword in node.keywords])
            return self._runs_applied(function)
        if isinstance(node, (ast.Await, ast.YieldFrom)):
            value = node.value
            if (isinstance(value, ast.Call) and isinstance(value.func, ast.Name) and self._known(value.func)
                    and value.func.id not in self.writers):
                return False
            return self.escapes
        if isinstance(node, _COMPREHENSION_NODES):
            return any(self.protocol_runs_writer(generator.iter) for generator in node.generators)
        if isinstance(node, (ast.FunctionDef, ast.AsyncFunctionDef, ast.ClassDef)):
            # a decorator called with arguments returns the function applied
            if any(self.escapes if isinstance(decorator, ast.Call) else self._runs_applied(decorator)
                   for decorator in node.decorator_list):
                return True
            return isinstance(node, ast.ClassDef) and any(
                self._runs_applied(base) for base in node.bases + [keyword.value for keyword in node.keywords])
        if isinstance(node, (ast.With, ast.AsyncWith)):
            return any(self.protocol_runs_writer(item.context_expr) for item in node.items)
        if isinstance(node, (ast.For, ast.AsyncFor)):
            return self.protocol_runs_writer(node.iter)
        return False

    def may_run_writer(self, nodes: list) -> bool:
        """Whether nodes may run a member of W where they run (_run_nodes)."""
        return bool(self.writers) and any(self.node_runs_writer(node)
                                          for node in _run_nodes(nodes, self.eager_annotations))


def _is_wildcard_import(node) -> bool:
    return (isinstance(node, ast.ImportFrom) and any(alias.name == '*' for alias in node.names)
            and not (node.module == PYRONAUT_BUILD_MODULE and node.level == 0))


def _build_import_names(statement) -> set:
    """What an import binds to pyronaut.build, as (name, module) pairs: a build call, or the module itself."""
    names = set()
    if isinstance(statement, ast.ImportFrom) and statement.module == PYRONAUT_BUILD_MODULE and statement.level == 0:
        for alias in statement.names:
            if alias.name == '*':
                names.update((member, False) for member in PYRONAUT_BUILD_CALLS)
            elif alias.name in PYRONAUT_BUILD_CALLS:
                names.add((alias.asname or alias.name, False))
    elif isinstance(statement, ast.Import):
        names.update((alias.asname or 'pyronaut', True) for alias in statement.names if alias.name == PYRONAUT_BUILD_MODULE)
    return names


def _deleted_names(nodes) -> set:
    """The names a ``del`` in the nodes unbinds in their scope: not in a scope nested in them."""
    names = set()
    pending = list(nodes)
    while pending:
        node = pending.pop()
        if isinstance(node, ast.Name) and isinstance(node.ctx, ast.Del):
            names.add(node.id)
        elif not isinstance(node, SCOPE_NODES):
            pending.extend(ast.iter_child_nodes(node))
    return names


def _without(guaranteed: frozenset, names: set) -> frozenset:
    """The (name, module) pairs of ``guaranteed`` but those of the names."""
    return frozenset(pair for pair in guaranteed if pair[0] not in names)


def _lambdas_in(node) -> list:
    """The lambdas an expression or a simple statement evaluates now: not those in the body of another."""
    found = []
    pending = [node]
    while pending:
        current = pending.pop()
        if isinstance(current, ast.Lambda):
            found.append(current)
            pending.extend(d for d in current.args.defaults + current.args.kw_defaults if d is not None)
        elif not isinstance(current, (ast.FunctionDef, ast.AsyncFunctionDef, ast.ClassDef)):
            pending.extend(ast.iter_child_nodes(current))
    return found


def _imports_run_before_definitions(module: ast.Module) -> dict:
    """
    For each function and lambda the module defines as it runs (in its blocks and class bodies, not in a function),
    by id: the (name, module) pairs of the pyronaut.build imports of the module that have run on every path to the
    definition, so before any call of it. An import in another branch, in a block an exception or a loop may skip, or
    in a class body, which binds the class's name, is not one.
    """
    found = {}

    def define(nodes, guaranteed):
        for node in nodes:
            for function in _lambdas_in(node):
                found[id(function)] = guaranteed

    def walk(statements, guaranteed: frozenset, module_scope: bool) -> frozenset:
        for statement in statements:
            if isinstance(statement, (ast.FunctionDef, ast.AsyncFunctionDef, ast.ClassDef)):
                define(statement.decorator_list, guaranteed)
                if isinstance(statement, ast.ClassDef):
                    define(statement.bases + [keyword.value for keyword in statement.keywords], guaranteed)
                    walk(statement.body, guaranteed, False)
                else:
                    define([d for d in statement.args.defaults + statement.args.kw_defaults if d is not None],
                           guaranteed)
                    found[id(statement)] = guaranteed
            elif isinstance(statement, (ast.Import, ast.ImportFrom)):
                if module_scope:
                    guaranteed = guaranteed | _build_import_names(statement)
            elif isinstance(statement, ast.Delete):
                define([statement], guaranteed)
                if module_scope:
                    guaranteed = _without(guaranteed, _deleted_names(statement.targets))
            elif isinstance(statement, ast.If):
                define([statement.test], guaranteed)
                guaranteed = (walk(statement.body, guaranteed, module_scope)
                              & walk(statement.orelse, guaranteed, module_scope))
            elif isinstance(statement, (ast.Try, ast.TryStar)):
                # a handler may run after the body stopped at any statement, and finally after the body, the else
                # block or a handler stopped at any of theirs: what is defined in them has only what ran before the
                # try, and what they import before it, but what a del before them may have unbound; the statements
                # after the try run once finally completes after the body and else, or a handler, did
                ends = [walk(statement.body + statement.orelse, guaranteed, module_scope)]
                # in a class body, a del and an except target unbind the class's name, not the module's
                unbound = _deleted_names if module_scope else (lambda nodes: set())
                raised = _without(guaranteed, unbound(statement.body))
                # except E as name unbinds the name when the handler completes
                caught = {handler.name for handler in statement.handlers if handler.name and module_scope}
                ends.extend(_without(walk(handler.body, _without(raised, caught), module_scope), caught)
                            for handler in statement.handlers)
                stopped = _without(guaranteed, unbound(statement.body + statement.orelse + statement.handlers) | caught)
                finally_imports = walk(statement.finalbody, stopped, module_scope)
                guaranteed = (_without(frozenset.intersection(*ends), unbound(statement.finalbody))
                              | finally_imports)
            elif isinstance(statement, ast.Match) and matches_every_subject(statement):
                # a case always runs: what every case imports is guaranteed after the match
                define([statement.subject] + [case.guard for case in statement.cases if case.guard is not None],
                       guaranteed)
                guaranteed = frozenset.intersection(*(walk(case.body, guaranteed, module_scope)
                                                      for case in statement.cases))
            elif isinstance(statement, (ast.For, ast.AsyncFor, ast.While, ast.With, ast.AsyncWith, ast.Match)):
                # a loop's blocks may not run, a context manager may suppress an exception that stops its body, and
                # no case may match: what they import is guaranteed only in them, and what a del in them, in an
                # iteration before, may unbind is not after them
                define([getattr(statement, field) for field in ('iter', 'test', 'subject') if hasattr(statement, field)]
                       + [item.context_expr for item in getattr(statement, 'items', [])], guaranteed)
                if module_scope:
                    guaranteed = _without(guaranteed, _deleted_names([statement]))
                for block in ([statement.body, getattr(statement, 'orelse', [])] if not isinstance(statement, ast.Match)
                              else [case.body for case in statement.cases]):
                    walk(block, guaranteed, module_scope)
            else:
                define([statement], guaranteed)
        return guaranteed

    walk(module.body, frozenset(), True)
    return found


def _module_scope_bindings(module: ast.Module) -> _ScopeBindings:
    """
    The module's _ScopeBindings: a function or class body anywhere in it that declares a name global and binds it
    rebinds the module's.
    """
    eager_annotations = not _defers_annotations(module)
    scope = _scope_bindings(module.body, function_scope=False, eager_annotations=eager_annotations)
    writes = _declared_writes(module, ast.Global, eager_annotations)
    scope.bound.update(writes.bound)
    scope.calls.update(writes.calls)
    scope.modules.update(writes.modules)
    for index, statement in enumerate(module.body):
        # a wildcard import may only be the module's, in any of its blocks
        if any(_is_wildcard_import(n) for n in ast.walk(statement)):
            scope.wildcards.append(index)
        if isinstance(statement, ast.ImportFrom) and statement.module == PYRONAUT_BUILD_MODULE and statement.level == 0:
            for alias in statement.names:
                members = PYRONAUT_BUILD_CALLS if alias.name == '*' else {alias.name} & PYRONAUT_BUILD_CALLS
                names = members if alias.name == '*' else {alias.asname or alias.name} if members else set()
                for name in names:
                    scope.build_imports.setdefault((name, False), []).append(index)
        elif isinstance(statement, ast.Import):
            for alias in statement.names:
                if alias.name == PYRONAUT_BUILD_MODULE:
                    scope.build_imports.setdefault((alias.asname or 'pyronaut', True), []).append(index)
    return scope


def _declared_in_scope(node, kinds) -> set:
    """The names a scope's own statements declare global or nonlocal, outside the scopes nested in it."""
    names: set = set()
    pending = list(ast.iter_child_nodes(node))
    while pending:
        child = pending.pop()
        if isinstance(child, kinds):
            names.update(child.names)
        elif not isinstance(child, (ast.FunctionDef, ast.AsyncFunctionDef, ast.ClassDef, ast.Lambda)
                                + _COMPREHENSION_NODES):
            pending.extend(ast.iter_child_nodes(child))
    return names


_BLOCK_NODES = (ast.stmt, ast.excepthandler, ast.match_case)


_LOOP_HEAD_EXITS = (ast.Break, ast.Return, ast.Raise)


def _reaching_loop_head(statements: list, reaches: bool = True) -> tuple:
    """
    The parts of a loop body (statements, an if's test) that run on a path that may reach the loop's head again,
    falling through the end of the body or a continue, given whether the path after the statements may (``reaches``);
    and whether the path from their start may. A break, a return or a raise does not; a statement with blocks other
    than an if, which an exception may leave at any statement of, runs on one in all its parts where the path after it
    does, or a continue in it.
    """
    parts = []
    for statement in reversed(statements):
        if isinstance(statement, ast.Continue):
            reaches = True
        elif isinstance(statement, _LOOP_HEAD_EXITS):
            reaches = False
        elif isinstance(statement, ast.If):
            body_parts, body_reaches = _reaching_loop_head(statement.body, reaches)
            else_parts, else_reaches = _reaching_loop_head(statement.orelse, reaches)
            parts += body_parts + else_parts
            reaches = body_reaches or else_reaches
            if reaches:
                parts.append(statement.test)
        elif not isinstance(statement, SCOPE_NODES) and any(isinstance(child, _BLOCK_NODES)
                                                             for child in ast.iter_child_nodes(statement)):
            if reaches or _jumps_out_of([statement], ast.Continue):
                parts.append(statement)
                reaches = True
        elif reaches:
            parts.append(statement)
    return parts, reaches


def _jumps_out_of(body: list, jump) -> bool:
    """
    Whether a block has a jump (a break or a continue) of the loop enclosing it: not one of a loop it holds, unless in
    that loop's else.
    """
    pending = list(body)
    while pending:
        node = pending.pop()
        if isinstance(node, jump):
            return True
        if isinstance(node, (ast.For, ast.AsyncFor, ast.While)):
            pending.extend(node.orelse)
        elif not isinstance(node, (ast.FunctionDef, ast.AsyncFunctionDef, ast.ClassDef)):
            # a jump is a statement, so only the blocks of a statement, a handler or a case may hold one
            pending.extend(child for child in ast.iter_child_nodes(node) if isinstance(child, _BLOCK_NODES))
    return False


def _dotted_name(node) -> str | None:
    if isinstance(node, ast.Name):
        return node.id
    if isinstance(node, ast.Attribute):
        owner = _dotted_name(node.value)
        return None if owner is None else owner + '.' + node.attr
    return None


class MicronautTransformer(ast.NodeTransformer):
    """
    AST transformer that converts Java imports into appropriate Python constructs.
    Annotations become decorators, regular Java types become java.type() references.
    """

    def __init__(self, callback_get_class_element, callback_get_class_elements, strip_java_interface_bases=False,
                 package_name='', source_root='', python_source_dirs=None, facades: FacadeRegistry | None = None, source_path=None, source_text=None, caches=None,
                 callback_is_dependency_python_module=None):
        """
        Initialize the transformer.

        Args:
            callback_get_class_element: Function to lookup a single ClassElement by name
            callback_get_class_elements: Function to lookup ClassElements by package
            strip_java_interface_bases: Whether to produce the runtime form of the module
            package_name: The package of the module being transformed, when it belongs to a source root
            source_root: The source root the module belongs to, when there is one
            python_source_dirs: The Python source directories of the project, whose modules are never Java imports
            facades: The curated modules (facades) the module may import, or None
            source_path: The path of the module, for the location of its diagnostics
            source_text: The text of the module, for the column conversion of its diagnostics
            callback_is_dependency_python_module: Whether a dependency provides the module's Python VFS source
        """
        self.callback_get_class_element = callback_get_class_element
        self.callback_get_class_elements = callback_get_class_elements
        # the lookups shared by the modules of one compilation: the annotation functions of the
        # modules they import, the files their imports name, the nested types of the annotations
        self._caches = caches if caches is not None else {}
        self.callback_is_dependency_python_module = callback_is_dependency_python_module
        self.strip_java_interface_bases = strip_java_interface_bases
        self.package_name = package_name or ''
        self.source_root = source_root or ''
        self.python_source_dirs = [str(source_dir) for source_dir in python_source_dirs if source_dir] if python_source_dirs else []
        # where an absolute import finds a module of the project, as the annotation function scan looks
        self.source_roots = project_source_roots(self.source_root, self.python_source_dirs)
        self.transformed_code = []
        self.imports_to_transform = []
        self.generated_decorators = set()
        # Names bound to custom annotation functions, and whether a bare application passes them the target:
        # like the generated decorators, a bare @Ann is @Ann() unless Ann takes the target directly
        self.annotation_functions: dict = {}
        self.generated_decorator_code = {}
        self.java_class_imports = {}
        self.java_interface_names = set()
        self.java_class_elements = {}
        self.java_keyword_method_aliases = {}
        # The problems found in the module, as located PythonDiagnostic values
        self.validation_errors = []
        self.source_path = source_path or "Unknown"
        self._source_lines = re.split(r"\r\n|\r|\n", source_text) if source_text is not None else None
        self._current_statement = None
        self.has_java_import = False
        self.exported_types = []
        self.all_class_names = []
        self.class_depth = 0
        self.function_depth = 0
        self.uses_builtin_exception = False
        self.uses_java_interface_defaults = False
        self.uses_java_base = False
        self.modified = False
        self.facades = facades
        # names bound to a facade at run time (``from pyronaut import http``) -> the facade
        self.facade_bindings: dict = {}
        # what the module binds to pyronaut.build: the names of its build calls, and the module itself
        self.build_call_names: set = set()
        self.build_modules: set = set()
        # the _ScopeBindings of the module and of each function enclosing the node visited, innermost last
        self.enclosing_scopes: list = []
        # the position in the module of each of its statements, and of the one visited
        self.module_positions: dict = {}
        self.module_position = 0
        # unless from __future__ import annotations defers them, a definition evaluates its annotations
        self.eager_annotations = True
        # the build imports run before the module defined the outermost function enclosing the node visited
        self.imports_before_definitions: dict = {}
        self.imports_before_definition = frozenset()
        # in a class body, the build names of the scope enclosing the class as the class statement ran, and whether
        # that scope is the module's
        self.class_enclosing = None
        # what the functions of the module, and the class bodies in them, bind of the names they declare global: a
        # call may run them at any time
        self.function_global_writes = _ScopeBindings(set(), set(), set())
        self.writer_graph = _WriterGraph()
        # the names a class body visited has bound to a build name by an import of its own, on every path: its
        # reads of them are its own, whatever binds the module's
        self.class_own_builds: set = set()
        # the class or function whose body is visited (None for the module's), and the names a generated statement
        # binds in a scope that the scope must declare global, by the id of its node
        self.scope_node = None
        self.scope_globals: dict = {}
        self.scope_nonlocals: dict = {}
        # the loops of the scope enclosing the node visited, innermost last: the states at their breaks, and what a
        # break in them runs on its way out, outermost first: ('finally', the _block_rebindings of a finally block and
        # its _certain_build_names) and ('unbind', the target of the except handler it leaves)
        self.loop_contexts: list = []

    def _span_of(self, node):
        """
        The location of a node in the source, or None for a node without a position. Lines are one-based;
        columns are one-based character offsets, the end column exclusive.
        """
        line = getattr(node, "lineno", None) if node is not None else None
        if line is None:
            return None
        end_line = getattr(node, "end_lineno", None) or line
        column = self._char_column(line, getattr(node, "col_offset", 0))
        end_offset = getattr(node, "end_col_offset", None)
        end_column = self._char_column(end_line, end_offset) if end_offset is not None else column + 1
        return _SourceSpan(self.source_path, line, column + 1, end_line, end_column + 1)

    def _char_column(self, line, column):
        if not column or not ast_columns_are_bytes() or self._source_lines is None or line < 1 or line > len(self._source_lines):
            return column or 0
        return len(self._source_lines[line - 1].encode("utf-8")[:column].decode("utf-8", "replace"))

    def _error(self, rule, message, node=None):
        """
        Record a problem of the module, located at the given node or at the statement being visited.
        """
        self.validation_errors.append(_Diagnostic.error(rule, message, self._span_of(node if node is not None else self._current_statement)))

    def _warning(self, rule, message, node=None):
        """
        Record a problem of the module that does not fail the compilation, located at the given node or at the
        statement being visited.
        """
        self.validation_errors.append(_Diagnostic.warning(rule, message, self._span_of(node if node is not None else self._current_statement)))

    def visit_ImportFrom(self, node: ast.ImportFrom):
        """
        Transform import statements like:
        from jakarta.inject import Singleton
        from jakarta.inject import singleton
        from io.micronaut.core.annotation import *
        """
        if not node.module:
            return node
        self._current_statement = node

        if node.module == PYRONAUT_BUILD_MODULE and node.level == 0:
            # the processor resolves the switches through the import; the build names are dropped
            self._track_build_import_from(node)
            switches = pyronaut_build_switches(node)
            return ast.copy_location(ast.ImportFrom(module=node.module, names=switches, level=0), node) if switches else None

        java_module = self._to_java_import_module(node.module)

        # The transformed source is only read by the compile-time processor, which resolves Java names,
        # so the module keeps its Java name here (``io.`` included); only the runtime transformer strips it.
        transformed_module = self._to_python_import_module(java_module)
        # A relative import (``from .io.util import helper``) names an application sub-package, never Java
        java_io_package = node.level == 0 and is_java_io_package(java_module)

        # Collect imports to transform - check if JavaVisitorContext.getClassElements returns annotations
        transformed_any = False
        imports_java_package = False
        # The bindings of the imported Java classes take the place of the import, so an import guarded by
        # ``try:`` / ``except ImportError:`` keeps its guard; the generated decorators are hoisted to the module
        bindings = []
        decorator_aliases = []
        for alias in node.names:
            if alias.name == '*':
                # Handle star imports - scan the entire package
                star_bindings = self._handle_star_import(java_module, transformed_module)
                if star_bindings:
                    transformed_any = True
                    bindings.extend(ast.copy_location(binding, node) for binding in star_bindings if isinstance(binding, ast.stmt))
                elif java_io_package and not self.callback_get_class_elements(java_module):
                    self._error('unresolved-import', unresolved_java_io_import_error(java_module, 'package'), node)
            else:
                # Handle specific imports
                binding = self._handle_specific_import(java_module, transformed_module, alias)
                if binding:
                    transformed_any = True
                    if isinstance(binding, ast.stmt):
                        bindings.append(ast.copy_location(binding, node))
                    else:
                        decorator_aliases.append(alias)
                elif java_io_package:
                    # ``from io.swagger.v3.oas import annotations as oas`` imports a Java package, not a class:
                    # the processor resolves ``oas.Operation`` through the import, which therefore stays.
                    if self._handle_package_import(f'{java_module}.{alias.name}'):
                        imports_java_package = True
                    elif not self._imports_compiled_python_class(java_module, alias.name):
                        self._error('unresolved-import', self._java_io_import_error(node.module, java_module, alias), node)
                elif node.level == 0:
                    self._check_unresolved_java_import(node.module, java_module, alias.name)

        if transformed_any and not imports_java_package:
            # The generated decorators and java.type() assignments replace the import. Inside a function, the import
            # of an annotation stays as well: the processor, which only reads this source, then sees which name the
            # function binds to the annotation and from which statement on
            if decorator_aliases and self.function_depth > 0:
                kept = ast.copy_location(ast.ImportFrom(module=node.module, names=decorator_aliases, level=node.level), node)
                return [kept] + bindings
            return bindings or None

        return [node] + bindings if bindings else node

    def visit(self, node):
        if isinstance(node, ast.Module):
            self.enclosing_scopes = [_module_scope_bindings(node)]
            self.eager_annotations = not _defers_annotations(node)
            self.imports_before_definitions = _imports_run_before_definitions(node)
            self.function_global_writes = _function_global_writes(node, self.eager_annotations)
            self.writer_graph = _WriterGraph(node, self.eager_annotations)
            self.module_positions = {id(statement): index for index, statement in enumerate(node.body)}
            self.module_position = 0
        else:
            position = self.module_positions.get(id(node))
            if position is not None:
                self.module_position = position
        if isinstance(node, (ast.FunctionDef, ast.AsyncFunctionDef, ast.ClassDef, ast.Lambda)):
            # the decorators, defaults and eager annotations of a function, the decorators, metaclass and bases'
            # __init_subclass__ of a class run where the definition is (what a class body runs is forgotten where it
            # runs in it): read before the body is visited, which rewrites its build imports
            if isinstance(node, ast.ClassDef):
                runs_writer = self.writer_graph.node_runs_writer(node)
            else:
                runs_writer = not isinstance(node, ast.Lambda) and self.writer_graph.may_run_writer([node])
            # generic_visit keeps the bindings of the body in it; the definition binds its name
            try:
                return super().visit(node)
            finally:
                if not isinstance(node, ast.Lambda):
                    if runs_writer:
                        self._forget_called_global_writes()
                    self._forget_build_names({node.name})
        if isinstance(node, ast.If):
            return self._visit_branches(node)
        if isinstance(node, ast.Break) and self.loop_contexts:
            # the statements after the loop run with what is bound here, as the handlers the break leaves unbind their
            # targets and the finally blocks it runs may bind, innermost first
            loop = self.loop_contexts[-1]
            state = self._build_state()
            for kind, exit_effect in reversed(loop['exits']):
                if kind == 'unbind':
                    self._unbind_build_names(exit_effect)
                else:
                    # a finally block forgets what it may rebind, and binds what it binds on every path through it
                    rebindings, (certain_calls, certain_modules) = exit_effect
                    self._forget_rebindings(rebindings)
                    self.build_call_names |= certain_calls
                    self.build_modules |= certain_modules
            loop['breaks'].append(self._build_state())
            self._set_build_state(state)
            return node
        if isinstance(node, ast.Delete):
            # del name unbinds it: a read after it is of the enclosing scope's, or a builtin
            visited = super().visit(node)
            self._unbind_build_names(_deleted_names(node.targets))
            return visited
        if isinstance(node, (ast.Assign, ast.AnnAssign, ast.AugAssign, ast.NamedExpr)):
            # the value is evaluated before the targets are bound: pyronaut = pyronaut.build.X reads the build
            targets = node.targets if isinstance(node, ast.Assign) else [node.target]
            visited = super().visit(node)
            if not (isinstance(node, ast.AnnAssign) and node.value is None):
                # an annotation alone (dep: object) binds nothing, nor does a target that is an attribute or a
                # subscript (pyronaut.build.marker = ...): only the names stored to
                self._forget_build_names(set().union(*(_stored_names(t) for t in targets)))
            return visited
        if isinstance(node, (ast.For, ast.AsyncFor, ast.While)):
            return self._visit_loop(node)
        if isinstance(node, (ast.With, ast.AsyncWith)):
            # each item's context manager is evaluated, then bound to its name, before the next item and the body
            entered = [self.writer_graph.protocol_runs_writer(item.context_expr) for item in node.items]
            for item, enters_writer in zip(node.items, entered):
                item.context_expr = self.visit(item.context_expr)
                # the context manager is entered
                if enters_writer:
                    self._forget_called_global_writes()
                if item.optional_vars is not None:
                    item.optional_vars = self.visit(item.optional_vars)
                    self._forget_build_names(_stored_names(item.optional_vars))
            entry = self._build_state()
            rebindings = self._block_rebindings(node.body)
            node.body = self._visit_statements(node.body)
            # the context manager may suppress an exception the body raises part of the way through it, and is exited
            self._leave_partial_block(entry, rebindings)
            if any(entered):
                self._forget_called_global_writes()
            return node
        if isinstance(node, (ast.Try, ast.TryStar)):
            return self._visit_try(node)
        if isinstance(node, ast.Match):
            return self._visit_match(node)
        if isinstance(node, ast.ExceptHandler) and node.name:
            # except E as name binds the name for the handler's body, and unbinds it however the body ends: a break
            # unbinds it on its way out of the loop too (a continue reaches the loop's head, where the target is
            # forgotten, as a raise or a return reaches a finally block)
            if node.type is not None:
                node.type = self.visit(node.type)
            self._forget_build_names({node.name})
            loop_exits = self.loop_contexts[-1]['exits'] if self.loop_contexts else None
            if loop_exits is not None:
                loop_exits.append(('unbind', {node.name}))
            try:
                node.body = self._visit_statements(node.body)
            finally:
                if loop_exits is not None:
                    loop_exits.pop()
            self._unbind_build_names({node.name})
            return node
        if isinstance(node, ast.ImportFrom) and (node.module != PYRONAUT_BUILD_MODULE or node.level != 0):
            # another import of the same name rebinds it (visit_Import tracks the names of an import alias by alias)
            self._forget_build_names({alias.asname or alias.name for alias in node.names})
            if any(alias.name == '*' for alias in node.names):
                visited = super().visit(node)
                statements = visited if isinstance(visited, list) else [] if visited is None else [visited]
                if any(isinstance(statement, ast.ImportFrom) and any(alias.name == '*' for alias in statement.names)
                       for statement in statements):
                    # a wildcard import left to run may bind any name
                    self.build_call_names.clear()
                    self.build_modules.clear()
                else:
                    # the bindings of the Java classes a wildcard import of a package replaces it with
                    self._forget_build_names(scope_bindings(statements))
                return visited
        if (isinstance(node, _CALLING_NODES) and id(node) in self.writer_graph.running
                and self.writer_graph.node_runs_writer(node)):
            # what it calls runs after its arguments are evaluated
            visited = super().visit(node)
            self._forget_called_global_writes()
            return visited
        return super().visit(node)

    def generic_visit(self, node):
        if not isinstance(node, (ast.FunctionDef, ast.AsyncFunctionDef, ast.ClassDef, ast.Lambda)):
            return super().generic_visit(node)
        # what a definition evaluates in the enclosing scope is visited first, in the order Python evaluates it
        # (decorators, bases and keywords, defaults, annotations), with the build names of that scope, and what it
        # binds there (a walrus in a default) stays bound after it; the body is visited last, in a scope of its own
        # where a parameter binds its name, and what the body binds stays in it
        fields = [field for field in _ENCLOSING_SCOPE_FIELDS if field in node._fields]
        fields += [field for field in node._fields if field not in _ENCLOSING_SCOPE_FIELDS and field != 'body']
        for field in fields:
            if field == 'args':
                for argument_field in _ARGUMENTS_EVALUATION_ORDER:
                    self._visit_field(node.args, argument_field)
            else:
                self._visit_field(node, field)
        enclosing = (set(self.build_call_names), set(self.build_modules))
        enclosing_class = self.class_enclosing
        enclosing_own = self.class_own_builds
        self.class_own_builds = set()
        if isinstance(node, ast.ClassDef):
            # a class body runs now, with the build names as they stand; what it binds is the class's: the functions
            # in it, and a name it unbinds, read the scope enclosing the class
            # (a name the class declares global is the module's: unbinding it unbinds the module's)
            if enclosing_class is None:
                # the module's names as the classes of the nest read them: what the scope enclosing the class reads
                # of the module's, and nothing of a name a function enclosing it binds itself
                self.class_enclosing = (set(self.build_call_names), set(self.build_modules),
                                        len(self.enclosing_scopes) == 1, _declared_in_scope(node, ast.Global),
                                        {name for name in self.build_call_names if self._reads_module_name(name)},
                                        {module for module in self.build_modules
                                         if self._reads_module_name(module.split('.')[0])})
            else:
                # the enclosing class's bindings of the names it declares global are the module's by now
                self._sync_class_globals()
                self.class_enclosing = (enclosing_class[:3] + (_declared_in_scope(node, ast.Global),)
                                        + enclosing_class[4:])
            # the scope enclosing the nest and the module's names, as the class body starts
            nest_before = tuple(set(part) for part in self.class_enclosing[:2] + self.class_enclosing[4:])
            self._read_class_globals()
            enclosing_scope_node = self.scope_node
            self.scope_node = node
            enclosing_loops = self.loop_contexts
            self.loop_contexts = []
            try:
                self._visit_field(node, 'body')
                self._declare_scope_globals(node)
                self._sync_class_globals()
                # what the class, and the classes nested in it, bind of the names they declare global, and the
                # bindings of the scope enclosing the class as they leave them
                class_globals = _class_global_writes([node], self.eager_annotations).bound
                enclosing_after = (set(self.class_enclosing[0]), set(self.class_enclosing[1]))
                module_after = (set(self.class_enclosing[4]), set(self.class_enclosing[5]))
            finally:
                self.loop_contexts = enclosing_loops
                self.class_enclosing = enclosing_class
                self.scope_node = enclosing_scope_node
        else:
            if enclosing_class is not None:
                # a function in a class body reads the names of the scope enclosing the class, never the class's,
                # but for those the class declares global and has bound by then
                self._sync_class_globals()
                self.build_call_names, self.build_modules = set(enclosing_class[0]), set(enclosing_class[1])
            self.class_enclosing = None
            own = _scope_bindings(node.body if isinstance(node.body, list) else [node.body], function_scope=True,
                                  eager_annotations=self.eager_annotations)
            own.declared_global = _declared_in_scope(node, ast.Global)
            own.declared_nonlocal = _declared_in_scope(node, ast.Nonlocal)
            own.bound = (own.bound | _parameter_names(node.args)) - own.declared_global - own.declared_nonlocal
            own.imports_build_package = isinstance(node.body, list) and any(
                isinstance(statement, ast.Import)
                and any(alias.name == PYRONAUT_BUILD_MODULE and alias.asname is None for alias in statement.names)
                for statement in _scope_nodes(node.body))
            # a function nested in this one that declares a name nonlocal and binds it may rebind this one's
            writes = _declared_writes(node, ast.Nonlocal, self.eager_annotations)
            own.calls |= writes.calls
            own.modules |= writes.modules
            # what the function makes its own is unbound when its body starts, its build imports bind it again
            self._forget_build_names(own.bound)
            enclosing_imports = self.imports_before_definition
            if len(self.enclosing_scopes) == 1:
                # a function the module defines: what it calls, and the functions in it, run after it is defined
                self.imports_before_definition = self.imports_before_definitions.get(id(node), frozenset())
            if self.enclosing_scopes:
                self.enclosing_scopes.append(own)
                # the body runs when the function is called, and reads any other name from the nearest scope binding
                # it: a build name there stays one only where nothing else in that scope binds it, as it may have by
                # then; a call through it otherwise is the application's
                self.build_call_names = {name for name in self.build_call_names
                                         if self._binds_only_to_build(name, module=False)}
                self.build_modules = {module for module in self.build_modules
                                      if self._binds_only_to_build(module, module=True)}
            else:
                self.enclosing_scopes.append(own)
            enclosing_scope_node = self.scope_node
            self.scope_node = node
            enclosing_loops = self.loop_contexts
            self.loop_contexts = []
            try:
                self._visit_field(node, 'body')
                self._declare_scope_globals(node)
            finally:
                self.loop_contexts = enclosing_loops
                self.enclosing_scopes.pop()
                self.imports_before_definition = enclosing_imports
                self.class_enclosing = enclosing_class
                self.scope_node = enclosing_scope_node
        self.build_call_names, self.build_modules = enclosing
        self.class_own_builds = enclosing_own
        if isinstance(node, ast.ClassDef):
            # what the class body forgot of the names the statements after it read, where it ran in the body (a call
            # that may bind one): a later binding in the body leaves it bound
            if enclosing_class is None:
                self._forget_build_kinds(nest_before[0] - enclosing_after[0], nest_before[1] - enclosing_after[1])
            else:
                # an enclosing class reads a name it declares global from the module, another it has not bound
                # itself from the scope enclosing the nest
                declared = enclosing_class[3]
                self._forget_build_kinds(
                    {name for name in nest_before[2] - module_after[0] if name in declared}
                    | {name for name in nest_before[0] - enclosing_after[0]
                       if name not in declared and name not in self.class_own_builds},
                    {module for module in nest_before[3] - module_after[1] if module.split('.')[0] in declared}
                    | {module for module in nest_before[1] - enclosing_after[1]
                       if module.split('.')[0] not in declared and module.split('.')[0] not in self.class_own_builds})
        if isinstance(node, ast.ClassDef) and class_globals:
            if enclosing_class is None:
                # the statements after the class read what it, and the classes nested in it, bound of the names they
                # declare global as the class body left them, where they read the module's: a function binding one
                # itself reads its own
                module_names = {name for name in class_globals if self._reads_module_name(name)}
                self._forget_build_names(module_names)
                self.build_call_names |= enclosing_after[0] & module_names
                self.build_modules |= {module for module in enclosing_after[1]
                                       if module.split('.')[0] in module_names}
            else:
                # a class body reads a name it declares global from the module, as the nested class left it
                declared = class_globals & enclosing_class[3]
                self._forget_build_names(declared)
                self.build_call_names |= module_after[0] & declared
                self.build_modules |= {module for module in module_after[1] if module.split('.')[0] in declared}
                # and another where it binds none itself from the scope enclosing the nest: a path stays a build name
                # where it is one before and after the nested class
                others = class_globals - declared
                self._forget_build_kinds(others - enclosing_after[0],
                                         {module for module in self.build_modules
                                          if module.split('.')[0] in others
                                          and module not in enclosing_after[1]})
        return node

    def _declare_global_in_scope(self, name: str):
        """Has the scope of the statement visited declare a name global, once, at the top of its body."""
        self.scope_globals.setdefault(id(self.scope_node), set()).add(name)

    def _declare_nonlocal_in_scope(self, name: str):
        """Has the scope of the statement visited declare a name nonlocal, once, at the top of its body."""
        self.scope_nonlocals.setdefault(id(self.scope_node), set()).add(name)

    def _declare_scope_globals(self, node):
        """
        Declares the names generated statements of a class or function body bind in the module global, before any
        statement of the body (after its docstring), as Python requires of a name a scope binds before declaring it.
        """
        declarations = [kind(names=sorted(names)) for kind, names in (
            (ast.Global, self.scope_globals.pop(id(node), None)),
            (ast.Nonlocal, self.scope_nonlocals.pop(id(node), None))) if names]
        if not declarations or not isinstance(node.body, list):
            return
        first = node.body[0] if node.body else None
        docstring = (isinstance(first, ast.Expr) and isinstance(first.value, ast.Constant)
                     and isinstance(first.value.value, str))
        for declaration in reversed(declarations):
            if first is not None:
                ast.copy_location(declaration, first)
            node.body.insert(1 if docstring else 0, declaration)

    def _declares_nonlocal(self, name: str) -> bool:
        """Whether the scope of the statement visited, a class body or a function, declares a name nonlocal."""
        if self.scope_node is None or not isinstance(self.scope_node, (ast.FunctionDef, ast.AsyncFunctionDef,
                                                                       ast.ClassDef)):
            return False
        return name in _declared_in_scope(self.scope_node, ast.Nonlocal)

    def _binds_build_package_nonlocally(self) -> bool:
        """
        Whether the function a scope declaring pyronaut nonlocal reads it from binds it by an unaliased import
        pyronaut.build, which binds the name of the build module beside it (functions declaring it nonlocal in between
        bind that function's).
        """
        scopes = self.enclosing_scopes[1:]
        if isinstance(self.scope_node, (ast.FunctionDef, ast.AsyncFunctionDef)):
            # its own
            scopes = scopes[:-1]
        name = PYRONAUT_BUILD_MODULE.split('.')[0]
        for scope in reversed(scopes):
            if name in scope.declared_global:
                return False
            if name in scope.bound:
                return scope.imports_build_package
        return False

    def _declares_global(self, name: str) -> bool:
        """Whether the scope of the statement visited, a class body or a function, declares a name global."""
        if self.class_enclosing is not None:
            return name in self.class_enclosing[3]
        return len(self.enclosing_scopes) > 1 and name in self.enclosing_scopes[-1].declared_global

    def _reads_module_name(self, name: str) -> bool:
        """
        Whether the scope enclosing the class body visited reads a name from the module: unless a function enclosing
        the class binds it itself, or declares it nonlocal, before one declares it global.
        """
        for scope in reversed(self.enclosing_scopes[1:]):
            if name in scope.declared_global:
                return True
            if name in scope.declared_nonlocal or name in scope.bound:
                return False
        return True

    def _binds_only_to_build(self, name: str, module: bool) -> bool:
        """
        Whether the nearest enclosing scope that binds a name binds it only to a build call (``module``: a path, to
        pyronaut.build). A name a function declares global is the module's, for the functions nested in it too; one
        it declares nonlocal is that of a function enclosing it. A class body is no scope of the functions in it; a
        name no scope binds is a builtin, or unbound.
        """
        path = name
        name = path.split('.')[0]
        declared_nonlocal = False
        for scope in reversed(self.enclosing_scopes[1:]):
            if name in scope.declared_global:
                break
            if name in scope.declared_nonlocal:
                declared_nonlocal = True
            elif name in scope.bound:
                return not scope.rebinds(path, module)
        else:
            if declared_nonlocal:
                return False
        scope = self.enclosing_scopes[0]
        if scope.wildcard_may_rebind(name, module, self.module_position):
            return False
        if name in _BUILTIN_NAMES and (name, module) not in self.imports_before_definition:
            # the function may run before the module's build import, when the name is still the builtin
            return False
        return name in scope.bound and not scope.rebinds(path, module)

    def _visit_field(self, node, field: str):
        """Visits a field of a node as ast.NodeTransformer.generic_visit does."""
        value = getattr(node, field, None)
        if isinstance(value, list):
            setattr(node, field, self._visit_statements(value))
        elif isinstance(value, ast.AST):
            visited = self.visit(value)
            if visited is None:
                delattr(node, field)
            else:
                setattr(node, field, visited)

    def _visit_branches(self, node: ast.If):
        """
        Visits the arms of an ``if`` each with the build names bound before it: a name one arm rebinds is still a
        build name in the other. After it, a name is a build name only where neither arm rebound it.
        """
        node.test = self.visit(node.test)
        before = self._build_state()
        node.body = self._visit_statements(node.body)
        after_body = self._build_state()
        self._set_build_state(before)
        node.orelse = self._visit_statements(node.orelse)
        self._meet_build_states([after_body, self._build_state()])
        return node

    def _visit_statements(self, statements: list) -> list:
        """The statements of a block as visiting each leaves them, as ast.NodeTransformer.generic_visit does."""
        visited = []
        for statement in statements:
            if not isinstance(statement, ast.AST):
                # the None of a keyword-only parameter without a default
                visited.append(statement)
                continue
            value = self.visit(statement)
            if value is None:
                continue
            if isinstance(value, ast.AST):
                visited.append(value)
            else:
                visited.extend(value)
        return visited

    # A block that may not run, may run more than once or may stop part of the way through leaves a name a build
    # name after it only where it is one on every path through it: a build import in it does not erase a callback
    # bound before it, and a name it binds anywhere is no longer known to be a build name after it.

    # In a class body, the state also holds the build names of the scope enclosing the class, which a class nested in
    # it that declares a name global rebinds: a path that may not run, or may stop part of the way through, leaves them
    # as it leaves the class body's own.

    def _build_state(self) -> tuple:
        state = (set(self.build_call_names), set(self.build_modules))
        if self.class_enclosing is not None:
            state += tuple(set(part) for part in self.class_enclosing[:2] + self.class_enclosing[4:])
            state += (set(self.class_own_builds),)
        return state

    def _set_build_state(self, state: tuple):
        self.build_call_names, self.build_modules = set(state[0]), set(state[1])
        if self.class_enclosing is not None:
            # in place: the classes nested in the class body share them
            for current, value in zip(self.class_enclosing[:2] + self.class_enclosing[4:], state[2:6]):
                current.clear()
                current.update(value)
            self.class_own_builds = set(state[6])

    def _meet_build_states(self, states: list):
        """The build names bound on every one of the paths the states end."""
        self._set_build_state(tuple(set.intersection(*parts) for parts in zip(*states)))

    def _block_rebindings(self, statements: list) -> tuple:
        """
        What a block may bind anywhere in it to something else than a build name of its kind (a value, a del, an
        except target), read before the block is visited, which rewrites its build imports: the names it rebinds from
        a build call, those it rebinds from pyronaut.build, the same of the module's names, and whether it holds a
        wildcard import of another module, which may bind any name. A name it binds only to build names of the kind
        stays one all through it, as it is one before it. The block binds what its scope's statements bind, and, where
        the scope reads the module's name, what a class body in it, not in a function, declares global and binds; so
        do the module's bindings a class body reads.
        """
        function_scope = self.class_enclosing is None and len(self.enclosing_scopes) > 1
        own = _scope_bindings(statements, function_scope, self.eager_annotations)
        written = _class_global_writes(statements, self.eager_annotations)
        if self.writer_graph.may_run_writer(statements):
            # a call in the block may run a function binding a name it declares global
            written = _ScopeBindings(set(), written.calls | self.function_global_writes.calls,
                                     written.modules | self.function_global_writes.modules)
        global_calls = {name for name in written.calls if self._reads_module_name(name)}
        global_modules = {module for module in written.modules if self._reads_module_name(module.split('.')[0])}
        wildcard = any(_is_wildcard_import(node) for node in _scope_nodes(statements))
        return (own.calls | global_calls, own.modules | global_modules, global_calls, global_modules, wildcard,
                written.calls, written.modules)

    def _certain_build_names(self, statements: list) -> tuple:
        """
        The build calls and the paths read as pyronaut.build that statements bind on every path through them, whatever
        is bound before them, read before they are visited: their build imports, in order, but where a statement after
        one may bind the name otherwise; an if binds what both its blocks do, another statement with blocks nothing.
        """
        saved = self.build_call_names, self.build_modules
        saved_class = self.class_enclosing
        saved_own = self.class_own_builds
        self.build_call_names, self.build_modules = set(), set()
        self.class_own_builds = set()
        # (the bindings a class body reads of the scope enclosing it are not those of the statements)
        self.class_enclosing = None if saved_class is None else (
            (set(saved_class[0]), set(saved_class[1])) + saved_class[2:4] + (set(saved_class[4]), set(saved_class[5])))
        try:
            self._bind_certainly(statements)
            return self.build_call_names, self.build_modules
        finally:
            self.build_call_names, self.build_modules = saved
            self.class_enclosing = saved_class
            self.class_own_builds = saved_own

    def _bind_certainly(self, statements: list):
        for statement in statements:
            if isinstance(statement, ast.ImportFrom) and statement.module == PYRONAUT_BUILD_MODULE \
                    and statement.level == 0:
                self._track_build_import_from(statement)
            elif isinstance(statement, ast.Import):
                self._track_build_module_import(statement)
            elif isinstance(statement, ast.If):
                self._forget_build_kinds(*self._block_rebindings([statement.test])[:2])
                if self.writer_graph.may_run_writer([statement.test]):
                    self._forget_called_global_writes()
                before = self.build_call_names, self.build_modules
                self.build_call_names, self.build_modules = set(before[0]), set(before[1])
                self._bind_certainly(statement.body)
                after_body = self.build_call_names, self.build_modules
                self.build_call_names, self.build_modules = set(before[0]), set(before[1])
                self._bind_certainly(statement.orelse)
                self.build_call_names &= after_body[0]
                self.build_modules &= after_body[1]
            else:
                # (what the statement may call binds is in its rebindings)
                rebindings = self._block_rebindings([statement])
                if rebindings[4]:
                    self.build_call_names.clear()
                    self.build_modules.clear()
                self._forget_build_kinds(*rebindings[:2])

    def _forget_rebindings(self, rebindings: tuple):
        """Forgets the build names a block may rebind (_block_rebindings)."""
        calls, modules, global_calls, global_modules, wildcard, module_calls, module_modules = rebindings
        if wildcard:
            self.build_call_names.clear()
            self.build_modules.clear()
        self._forget_build_kinds(calls, modules)
        if self.class_enclosing is not None:
            enclosing_calls, enclosing_modules = self.class_enclosing[:2]
            enclosing_calls.difference_update(global_calls)
            enclosing_modules.difference_update(global_modules)
            self.class_enclosing[4].difference_update(module_calls)
            self.class_enclosing[5].difference_update(module_modules)

    def _forget_called_global_writes(self):
        """
        A call may run a function of the module that binds a name it declares global (or a class body in one): where
        the scope reads the module's name, and in the module's names a class body reads, it is not a build name after.
        """
        writes = self.function_global_writes
        if not (writes.calls or writes.modules):
            return
        calls = {name for name in writes.calls if self._reads_module_name(name)}
        modules = {module for module in writes.modules if self._reads_module_name(module.split('.')[0])}
        if self.class_enclosing is None:
            self._forget_build_kinds(calls, modules)
        else:
            # a class body reads the module's binding of a name it declares global, and its own of one it has bound
            # by an import of its own: the call binds the module's
            declared = self.class_enclosing[3]
            self._forget_build_kinds(
                {name for name in writes.calls
                 if name in declared or (name in calls and name not in self.class_own_builds)},
                {module for module in writes.modules if module.split('.')[0] in declared
                 or (module in modules and module.split('.')[0] not in self.class_own_builds)})
            self.class_enclosing[0].difference_update(calls)
            self.class_enclosing[1].difference_update(modules)
            self.class_enclosing[4].difference_update(writes.calls)
            self.class_enclosing[5].difference_update(writes.modules)

    def _forget_build_kinds(self, calls: set, modules: set):
        """Forgets the build calls bound by the names ``calls``, and pyronaut.build read through the paths ``modules``."""
        self.build_call_names.difference_update(calls)
        self.build_modules.difference_update(modules)

    def _leave_partial_block(self, entry: tuple, rebindings: tuple):
        """
        After a block that may stop at any of its statements: what is a build name before it, all through it (the
        block's _block_rebindings).
        """
        self._meet_build_states([entry, self._build_state()])
        self._forget_rebindings(rebindings)

    def _visit_loop(self, node):
        """
        A loop's body may run any number of times, none included, and an iteration runs after the one before it: a name
        the body may rebind on a path back to the loop's head (falling through its end, or a continue) is not a build
        name at its start, nor where the loop ends without a break, unless it is one before it. A break leaves it
        with what is bound where it runs.
        """
        if isinstance(node, ast.While):
            node.test = self.visit(node.test)
        else:
            # the iterable is evaluated before the target is bound, and the target before the body runs
            iterates_writer = self.writer_graph.protocol_runs_writer(node.iter)
            node.iter = self.visit(node.iter)
            # the iterator runs before each iteration
            if iterates_writer:
                self._forget_called_global_writes()
            node.target = self.visit(node.target)
            self._forget_build_names(_stored_names(node.target))
        self._forget_rebindings(self._block_rebindings(_reaching_loop_head(node.body)[0]))
        entry = self._build_state()
        loop = {'breaks': [], 'exits': []}
        self.loop_contexts.append(loop)
        try:
            node.body = self._visit_statements(node.body)
        finally:
            self.loop_contexts.pop()
        self._meet_build_states([entry, self._build_state()])
        # else runs where the loop ends without a break, which skips it
        node.orelse = self._visit_statements(node.orelse)
        self._meet_build_states([self._build_state()] + loop['breaks'])
        return node

    def _visit_try(self, node):
        """
        The body may stop at any statement, a handler may run after any of them, and ``else`` runs after the whole
        body; after the try, a name is a build name where it is one after ``else`` and after every handler, and where
        ``finally``, which may run after any of them, leaves it one.
        """
        entry = self._build_state()
        body_rebindings = self._block_rebindings(node.body)
        stopped_rebindings = self._block_rebindings(node.body + node.orelse + node.handlers)
        finally_rebindings = self._block_rebindings(node.finalbody)
        # a break in the body, else or a handler runs finally before it leaves the loop
        loop_exits = self.loop_contexts[-1]['exits'] if node.finalbody and self.loop_contexts else None
        if loop_exits is not None:
            loop_exits.append(('finally', (finally_rebindings, self._certain_build_names(node.finalbody))))
        try:
            node.body = self._visit_statements(node.body)
            after_body = self._build_state()
            self._leave_partial_block(entry, body_rebindings)
            handler_entry = self._build_state()
            self._set_build_state(after_body)
            node.orelse = self._visit_statements(node.orelse)
            ends = [self._build_state()]
            handlers = []
            for handler in node.handlers:
                self._set_build_state(handler_entry)
                handlers.append(self.visit(handler))
                ends.append(self._build_state())
            node.handlers = handlers
            self._meet_build_states(ends)
        finally:
            if loop_exits is not None:
                loop_exits.pop()
        if not node.finalbody:
            return node
        completed = self._build_state()
        # finally also runs after an exception any of the other blocks raises part of the way through it
        self._leave_partial_block(entry, stopped_rebindings)
        self._meet_build_states([completed, self._build_state()])
        node.finalbody = self._visit_statements(node.finalbody)
        after_finally = self._build_state()
        # the statements after the try run only once finally completes after the other blocks completed
        self._set_build_state(completed)
        self._forget_rebindings(finally_rebindings)
        self._set_build_state(tuple(kept | bound for kept, bound in zip(self._build_state(), after_finally)))
        return node

    def _visit_match(self, node: ast.Match):
        """
        No case may match, unless one with an irrefutable pattern and no guard always runs, and a pattern that fails
        may bind some of its names: a case runs with none of them. A guard that fails keeps what it binds (a walrus),
        so the cases after it, and the statements after the match when no case matches, run with what it may have
        bound.
        """
        node.subject = self.visit(node.subject)
        self._forget_build_names(scope_bindings([case.pattern for case in node.cases]))
        entry = self._build_state()
        ends = []
        for case in node.cases:
            self._set_build_state(entry)
            if case.guard is not None:
                case.guard = self.visit(case.guard)
                self._meet_build_states([entry, self._build_state()])
                entry = self._build_state()
            case.body = self._visit_statements(case.body)
            ends.append(self._build_state())
        if not matches_every_subject(node):
            ends.append(entry)
        self._meet_build_states(ends)
        return node

    def _unbind_build_names(self, names: set):
        """
        A del, or the end of a handler, unbinds the names. In a class body at module level a read of one then finds
        the module's: a build name there, as the class statement ran, is one again.
        """
        self._forget_build_names(names)
        if self.class_enclosing is not None and self.class_enclosing[2]:
            calls, modules, _, declared_global = self.class_enclosing[:4]
            # the class body keeps the module's binding up to date with what runs in it (_sync_class_globals), and
            # what the module runs after the class statement runs after the read: only a function the class body may
            # call, which declares the name global and binds it, may have changed it since
            writes = self.function_global_writes
            restored = names - declared_global
            self.build_call_names |= {name for name in calls & restored if not writes.rebinds(name, False)}
            self.build_modules |= {module for module in modules if module.split('.')[0] in restored
                                   and not writes.rebinds(module, True)}

    def _read_class_globals(self):
        """
        A class body reads the names it declares global from the module, not from the scope enclosing it (a class
        nested in a class binding the name itself, or a function enclosing the nest): as the module's names the classes
        of the nest read hold them.
        """
        declared_global, calls, modules = self.class_enclosing[3:]
        self._forget_build_names(declared_global)
        self.build_call_names |= calls & declared_global
        self.build_modules |= {module for module in modules if module.split('.')[0] in declared_global}

    def _sync_class_globals(self):
        """
        What a class body binds of the names it declares global is the module's: the module's names the classes of
        the nest read follow it, and so do the build names of the scope enclosing the class, which its functions
        read, where that scope reads the module's (a function enclosing the class binding the name itself does not).
        """
        calls, modules, _, declared_global, module_calls, module_modules = self.class_enclosing
        for name in declared_global:
            views = [(module_calls, module_modules)]
            if self._reads_module_name(name):
                views.append((calls, modules))
            for view_calls, view_modules in views:
                view_calls.discard(name)
                view_modules.difference_update({module for module in view_modules if module.split('.')[0] == name})
                if name in self.build_call_names:
                    view_calls.add(name)
                view_modules.update(module for module in self.build_modules if module.split('.')[0] == name)

    def _forget_build_names(self, names: set):
        self.build_call_names.difference_update(names)
        self.class_own_builds.difference_update(names)
        self.build_modules = {module for module in self.build_modules if module.split('.')[0] not in names}

    def _is_build_call(self, node: ast.Expr) -> bool:
        """Whether a statement is a call the build tools read: one of a name imported from pyronaut.build."""
        if not isinstance(node.value, ast.Call):
            return False
        function = node.value.func
        if isinstance(function, ast.Name):
            return function.id in self.build_call_names
        return (isinstance(function, ast.Attribute) and function.attr in PYRONAUT_BUILD_CALLS
                and _dotted_name(function.value) in self.build_modules)

    def _track_build_module_import(self, node: ast.Import):
        """Tracks what an import binds to pyronaut.build, alias by alias: the last alias of a name owns it."""
        for alias in node.names:
            if alias.asname:
                self._forget_build_names({alias.asname})
            else:
                # import a.b binds a to the package a, through which pyronaut.build stays reachable
                top = alias.name.split('.')[0]
                self.build_call_names.discard(top)
                self.build_modules.discard(top)
            if alias.name == PYRONAUT_BUILD_MODULE:
                # import pyronaut.build -> pyronaut.build.Dependency(...); as pb -> pb.Dependency(...)
                self.build_modules.add(alias.asname or alias.name)
                self._own_class_build((alias.asname or alias.name).split('.')[0])

    def _track_build_import_from(self, node: ast.ImportFrom):
        """Tracks the names a ``from pyronaut.build import ...`` binds, in their order."""
        for alias in node.names:
            if alias.name == '*':
                bound = {member: member for member in PYRONAUT_BUILD_SWITCHES | PYRONAUT_BUILD_CALLS}
            else:
                bound = {alias.name: alias.asname or alias.name}
            for member, name in bound.items():
                self._forget_build_names({name})
                if member in PYRONAUT_BUILD_CALLS:
                    self.build_call_names.add(name)
                    self._own_class_build(name)

    def _own_class_build(self, name: str):
        """A class body binds a name to a build name by an import of its own, unless it declares the name global."""
        if self.class_enclosing is not None and name not in self.class_enclosing[3]:
            self.class_own_builds.add(name)

    def visit_Expr(self, node: ast.Expr):
        if self._is_build_call(node):
            return None
        return self.generic_visit(node)

    def visit_Import(self, node: ast.Import):
        """
        Transform plain import statements like:
        import jakarta.inject as i
        import micronaut.context.annotation as a

        For such package-level imports, generate decorators for all annotation types
        found in the imported package so that alias-qualified usage like @i.Singleton
        or @a.Executable can be recognized at runtime without requiring the module to exist.
        If any decorators are generated, remove the import from the AST.
        """
        self._track_build_module_import(node)
        self._current_statement = node
        for alias in node.names:
            java_module_name = self._to_java_import_module(alias.name)
            # Scan the entire package for annotation types
            resolved = self._handle_package_import(java_module_name)
            if is_java_io_package(java_module_name):
                if not resolved:
                    self._error('unresolved-import', unresolved_java_io_import_error(java_module_name, 'package'), node)
                elif not alias.asname:
                    self._error(
                        'import-alias-required',
                        f"Java package import [import {alias.name}] requires an alias such as "
                        f"[import {alias.name} as {alias.name.split('.')[-1]}]: io is Python's built-in module, "
                        f"so the name io cannot refer to the Java package at runtime.",
                        node
                    )

        return node

    def _handle_package_import(self, java_package_name: str) -> bool:
        """
        Generate decorators for every annotation type of a Java package imported as a module
        (``import io.micronaut.context.annotation as a``). Returns whether the package exists.
        """
        class_elements = self.callback_get_class_elements(java_package_name)
        if not class_elements:
            return False
        # the package itself is imported at run time (import a.b as p; p.Cls), whether or not a class of it is:
        # recorded under its Java name, which the class elements know (micronaut.core.beans is io.micronaut.core.beans)
        java_package = str(class_elements[0].getName()).split('$')[0].rsplit('.', 1)[0]
        self.java_class_imports.setdefault(self._to_python_import_module(java_package), [])
        for class_element in class_elements:
            if self._is_annotation_class(class_element) and not self._is_nested_type(class_element):
                import_name = class_element.getSimpleName()
                decorator_code = self._generate_decorator_from_class_element(class_element, import_name)
                if decorator_code:
                    self.transformed_code.append(decorator_code)
        return True

    def _imports_compiled_python_class(self, java_module: str, import_name: str) -> bool:
        """
        Whether ``from <java_module> import <import_name>`` names the class generated for a Python class of
        another compilation (another source root, or a library): the import refers to the Python class at
        run time, so it stays a Python import and is not an unresolved Java import.
        """
        class_element = self._lookup_imported_class_element(java_module, import_name)
        return class_element is not None and _JavaTypes.isPythonClass(class_element)

    def _java_io_import_error(self, python_module: str, java_module: str, alias) -> str:
        """
        The error for ``from io.<x> import <name>`` that resolved to nothing: either the name is unknown on the
        classpath, or it is a Java annotation whose decorator name is already taken by another annotation
        imported earlier (``from micronaut.http.annotation import *`` followed by
        ``from io.swagger.v3.oas.annotations.headers import Header``), which needs an alias.
        """
        full_name = f'{java_module}.{alias.name}'
        variable_name = alias.asname or alias.name
        class_element = self._lookup_imported_class_element(java_module, alias.name)
        if class_element is not None and variable_name in self.generated_decorators:
            suggested_alias = f'{java_module.split(".")[1].capitalize()}{alias.name}'
            return (
                f"Java import [{full_name}] clashes with the decorator [{variable_name}] generated for another "
                f"Java annotation imported earlier in this module. Import it under an alias, such as "
                f"[from {python_module} import {alias.name} as {suggested_alias}]."
            )
        return unresolved_java_io_import_error(full_name)

    def visit_Module(self, node: ast.Module) -> ast.Module:
        """
        Process the entire module and add generated decorators and java.type assignments at the beginning.
        """
        self.scan_annotation_functions(node)
        # First visit all nodes to collect imports
        self.generic_visit(node)
        ensure_non_empty_bodies(node)

        if self.strip_java_interface_bases:
            self._ensure_future_annotations(node)

        if self.uses_builtin_exception and not any(
            isinstance(statement, ast.Import)
            and any(alias.name == 'builtins' and alias.asname is None for alias in statement.names)
            for statement in node.body
        ):
            builtins_import = ast.Import(names=[ast.alias(name='builtins', asname=None)])
            mark_generated([builtins_import])
            node.body.insert(self._generated_code_insert_index(node), builtins_import)

        # Add generated code at the beginning
        if (self.transformed_code or self.has_java_import
                or self.uses_builtin_exception or self.uses_java_interface_defaults or self.uses_java_base):
            # Create AST nodes for the generated code
            generated_nodes = []
            helper_nodes = []
            helper_nodes.extend(self._java_interface_defaults_nodes())
            if self.uses_java_base:
                helper_nodes.extend(self._java_base_helper_nodes())

            # Add import java statement if we have java.type() calls
            if self.has_java_import:
                helper_nodes.append(ast.Import(names=[ast.alias(name='java', asname=None)]))

            if helper_nodes:
                mark_generated(helper_nodes)
                generated_nodes.extend(helper_nodes)

            # Add the micronaut_annotation function first
            if self.transformed_code:
                generated_nodes.extend(_get_micronaut_annotation_nodes())

            # Add generated decorators. Their standalone snippets each carry
            # the helper prelude, but a combined source needs only one copy.
            decorator_ast_cache = self._caches.setdefault("decorator_asts", {})
            for decorator_code in self.transformed_code:
                cached_nodes = decorator_ast_cache.get(decorator_code)
                if cached_nodes is None:
                    try:
                        decorator_ast = ast.parse(decorator_code)
                    except SyntaxError as e:
                        raise RuntimeError(f"Error parsing generated decorator (generated code is not valid Python): {e}") from e
                    cached_nodes = []
                    for index, generated_node in enumerate(decorator_ast.body):
                        if (isinstance(generated_node, ast.FunctionDef)
                                and generated_node.name == 'micronaut_annotation'):
                            continue
                        # the same statement of the same snippet in every module: what scans it once goes by this
                        generated_node._mn_snippet = (decorator_code, index)
                        cached_nodes.append(generated_node)
                    mark_generated(cached_nodes)
                    decorator_ast_cache[decorator_code] = cached_nodes
                generated_nodes.extend(cached_nodes)

            insert_at = self._generated_code_insert_index(node)
            node.body = node.body[:insert_at] + generated_nodes + node.body[insert_at:]

        return node

    def scan_annotation_functions(self, node: ast.Module) -> None:
        """
        Record the names the module binds to custom annotation functions before its imports are rewritten.
        """
        scanner = AnnotationFunctionScanner(
            self.callback_get_class_element, self.package_name, self.source_root,
            self._caches.setdefault("scan", {}), self._caches.setdefault("loading", {}), self._caches.setdefault("imports", {}),
            self.python_source_dirs
        )
        self.annotation_functions.update(scanner.scan(node))

    def _java_interface_defaults_nodes(self):
        """The decorator that adds the default methods of the implemented Java interfaces to a class."""
        if not self.uses_java_interface_defaults:
            return []
        return ast.parse(JAVA_INTERFACE_DEFAULTS_DECORATOR_CODE).body

    def _generated_code_insert_index(self, node: ast.Module) -> int:
        insert_at = 0
        if node.body and self._is_module_docstring(node.body[0]):
            insert_at = 1
        while insert_at < len(node.body) and self._is_future_import(node.body[insert_at]):
            insert_at += 1
        return insert_at

    def _ensure_future_annotations(self, node: ast.Module) -> None:
        if self._has_future_annotations(node):
            return

        self.modified = True
        future_import = ast.ImportFrom(
            module='__future__',
            names=[ast.alias(name='annotations', asname=None)],
            level=0
        )
        ast.fix_missing_locations(future_import)
        mark_generated([future_import])

        insert_at = 0
        if node.body and self._is_module_docstring(node.body[0]):
            insert_at = 1
        while insert_at < len(node.body) and self._is_future_import(node.body[insert_at]):
            insert_at += 1
        node.body.insert(insert_at, future_import)

    def _has_future_annotations(self, node: ast.Module) -> bool:
        return any(
            self._is_future_import(statement) and any(alias.name == 'annotations' for alias in statement.names)
            for statement in node.body
        )

    def _is_module_docstring(self, node: ast.AST) -> bool:
        if not isinstance(node, ast.Expr):
            return False
        value = node.value
        return isinstance(value, ast.Constant) and isinstance(value.value, str)

    def _is_future_import(self, node: ast.AST) -> bool:
        return isinstance(node, ast.ImportFrom) and node.module == '__future__'

    def visit_ClassDef(self, node: ast.ClassDef) -> ast.ClassDef:
        """
        Track all class definitions and exported types separately.
        """
        is_module_level_class = self.class_depth == 0 and self.function_depth == 0
        if is_module_level_class:
            self.all_class_names.append(node.name)
        if not self.strip_java_interface_bases and self.function_depth > 0:
            self._warn_function_local_java_bases(node)
        if self.strip_java_interface_bases and node.bases:
            original_base_count = len(node.bases)
            runtime_bases = []
            java_interface_names = []
            replaced_throwable = False
            replaced_java_base = False
            keeps_java_interface_base = self._is_java_interface_adapter(node)
            has_python_exception_base = any(
                isinstance(base, ast.Name)
                and base.id == 'Exception'
                and not self._is_java_throwable_base(base)
                for base in node.bases
            )
            for base in node.bases:
                java_interface_name = self._java_interface_base_name(base)
                if java_interface_name is not None:
                    if keeps_java_interface_base:
                        # A class defined inside a function has no generated Java class: it keeps the
                        # Java interface as its base and GraalPy's host adapter implements it, so its
                        # instances are Java objects of the interface (see _is_java_interface_adapter).
                        # A type argument (Subscriber[str]) has no run time meaning: the raw interface
                        # is the base, as the host adapter cannot be built from a parameterized one
                        if isinstance(base, ast.Subscript):
                            runtime_bases.append(base.value)
                            self.modified = True
                        else:
                            runtime_bases.append(base)
                    else:
                        java_interface_names.append(java_interface_name)
                    continue
                if self._is_java_throwable_base(base):
                    if not replaced_throwable and not has_python_exception_base:
                        runtime_bases.append(ast.copy_location(
                            ast.Attribute(
                                value=ast.Name(id='builtins', ctx=ast.Load()),
                                attr='Exception',
                                ctx=ast.Load()
                            ),
                            base
                        ))
                        replaced_throwable = True
                        self.uses_builtin_exception = True
                    self.modified = True
                    continue
                java_class_name = self._java_class_name(base) if self.function_depth == 0 else None
                if java_class_name:
                    # The generated Java class extends the Java class; the Python class gets a
                    # Python base standing in for it (see PythonJavaBases in the runtime). A class
                    # defined inside a function has no generated Java class: it keeps the Java class
                    # as its base and GraalPy's host adapter implements the subclass, the Python
                    # constructor arguments being those of the Java constructor.
                    runtime_bases.append(ast.copy_location(self._java_base_call(java_class_name), base))
                    self.uses_java_base = True
                    replaced_java_base = True
                    self.modified = True
                    continue
                runtime_bases.append(base)
            node.bases = runtime_bases
            if len(node.bases) != original_base_count or replaced_java_base:
                self.modified = True
                node.keywords = [
                    keyword
                    for keyword in node.keywords
                    if keyword.arg != "new_style"
                ]
            if java_interface_names:
                # The stripped interfaces leave the instances without the default methods of the Java
                # interfaces; the outermost decorator adds them to the class after every other decorator ran
                self.uses_java_interface_defaults = True
                self.modified = True
                node.decorator_list.insert(0, ast.copy_location(ast.Call(
                    func=ast.Name(id=JAVA_INTERFACE_DEFAULTS_DECORATOR, ctx=ast.Load()),
                    args=[ast.Constant(name) for name in java_interface_names],
                    keywords=[]
                ), node))
        if is_module_level_class and node.decorator_list:
            for decorator in node.decorator_list:
                decorator_name = self._get_decorator_name(decorator)
                if decorator_name in self.generated_decorators:
                    self.exported_types.append(node.name)
                    break
        node.decorator_list = [
            self._normalize_decorator(decorator)
            for decorator in node.decorator_list
        ]
        self.class_depth += 1
        try:
            self.generic_visit(node)
            return node
        finally:
            self.class_depth -= 1

    def visit_FunctionDef(self, node: ast.FunctionDef) -> ast.FunctionDef:
        node.decorator_list = [
            self._normalize_decorator(decorator)
            for decorator in node.decorator_list
        ]
        self.function_depth += 1
        try:
            self.generic_visit(node)
            return node
        finally:
            self.function_depth -= 1

    def visit_AsyncFunctionDef(self, node: ast.AsyncFunctionDef) -> ast.AsyncFunctionDef:
        if self.class_depth > 0 and self.function_depth == 0:
            if node.name == "__init__":
                self._error('unsupported-async', "Async constructors are not supported", node)
            if self._is_python_property_decorator(node):
                self._error('unsupported-async', f"Async property [{node.name}] is not supported", node)
        node.decorator_list = [
            self._normalize_decorator(decorator)
            for decorator in node.decorator_list
        ]
        self.function_depth += 1
        try:
            self.generic_visit(node)
            return node
        finally:
            self.function_depth -= 1

    def _is_python_property_decorator(self, node) -> bool:
        for decorator in node.decorator_list:
            if isinstance(decorator, ast.Name) and decorator.id == "property":
                return True
            if (
                isinstance(decorator, ast.Attribute)
                and decorator.attr in ("setter", "deleter")
                and isinstance(decorator.value, ast.Name)
                and decorator.value.id == node.name
            ):
                return True
        return False

    def visit_Assign(self, node: ast.Assign):
        """
        Track direct java.type() aliases so Java interface bases can be stripped
        from runtime Python classes before GraalPy creates host adapters.
        """
        if self._track_java_type_assignment(node):
            self.modified = True
            return None
        return self.generic_visit(node)

    def visit_Attribute(self, node: ast.Attribute):
        self.generic_visit(node)
        java_method_name = self._java_keyword_method_name(node)
        if java_method_name is None:
            return node

        self.modified = True
        return ast.copy_location(
            ast.Call(
                func=ast.Name(id='getattr', ctx=ast.Load()),
                args=[node.value, ast.Constant(java_method_name)],
                keywords=[]
            ),
            node
        )

    def _get_decorator_name(self, decorator) -> str | None:
        """
        Extract the decorator name from an AST decorator node.
        """
        if isinstance(decorator, ast.Name):
            return decorator.id
        elif isinstance(decorator, ast.Call):
            if isinstance(decorator.func, ast.Name):
                return decorator.func.id
        elif isinstance(decorator, ast.Attribute):
            # If attribute corresponds to a generated decorator (e.g. @a.Executable),
            # return the attribute name to match generated decorator function name.
            if hasattr(decorator, 'attr') and decorator.attr in self.generated_decorators:
                return decorator.attr
            # Handle decorated decorators like @micronaut_annotation("...")
            if isinstance(decorator.value, ast.Name) and decorator.value.id in self.generated_decorators:
                return decorator.value.id
        return None

    def _normalize_decorator(self, decorator):
        decorator = self._normalize_bare_annotation_decorator(decorator)
        if isinstance(decorator, ast.Call) and self._is_generated_annotation_call(decorator):
            self._normalize_annotation_keyword_arguments(decorator)
        return decorator

    def _is_generated_annotation_call(self, call: ast.Call) -> bool:
        if isinstance(call.func, ast.Name):
            return call.func.id in self.generated_decorators
        if isinstance(call.func, ast.Attribute):
            return call.func.attr in self.generated_decorators
        return False

    def _normalize_bare_annotation_decorator(self, decorator):
        """
        Convert a bare @Annotation to @Annotation(): the syntactic form of the decorator decides whether it is
        applied bare or called as a factory, so a generated decorator or a custom annotation function is always
        called, and a single positional argument is always an annotation value.
        """
        if isinstance(decorator, ast.Call):
            return decorator
        if self._is_annotation_decorator(decorator):
            self.modified = True
            call = ast.Call(func=decorator, args=[], keywords=[])
            return ast.copy_location(call, decorator)
        return decorator

    def _is_annotation_decorator(self, decorator) -> bool:
        """
        Whether a bare decorator names a generated annotation decorator or a custom annotation function that
        a bare application does not pass the target to.
        """
        decorator_name = self._get_decorator_name(decorator)
        if decorator_name in self.generated_decorators:
            return True
        return decorator_name in self.annotation_functions and not self.annotation_functions[decorator_name]

    def _normalize_annotation_keyword_arguments(self, call: ast.Call):
        """
        Rewrite decorator keyword aliases such as global_=True to **{"global": True}
        so generated runtime Python sources remain syntactically valid.
        """
        normalized_keywords = []
        for kw in call.keywords:
            if kw.arg is None:
                normalized_keywords.append(kw)
                continue

            normalized_name = normalize_python_keyword_alias(kw.arg)
            if normalized_name == kw.arg:
                normalized_keywords.append(kw)
                continue

            expansion = ast.keyword(
                arg=None,
                value=ast.Dict(
                    keys=[ast.Constant(normalized_name)],
                    values=[kw.value]
                )
            )
            normalized_keywords.append(expansion)
        call.keywords = normalized_keywords

    def _handle_specific_import(self, original_module_name: str, transformed_module_name: str, alias):
        """
        Handle specific imports like 'from jakarta.inject import Singleton' or 'from jakarta.inject import Singleton as S'.
        The module may also name a Java type: 'from a.b.Outer import Inner' imports a nested type and
        'from a.b.Outer import Outer' the type itself.
        Returns the ``java.type()`` assignment replacing the import of a Java class, True for an import
        replaced by a generated decorator, and False if the import was not transformed.
        """
        import_name = alias.name  # The actual name being imported (e.g., "Singleton")
        variable_name = alias.asname if alias.asname else alias.name  # The name to use for the variable (e.g., "S" or "Singleton")

        class_element = self._resolve_imported_java_type(original_module_name, import_name)
        if class_element is None or _JavaTypes.isPythonClass(class_element):
            # The bridge of a Python class compiled by another source root or into a library:
            # the import refers to the Python class at run time, so it stays a Python import.
            return False
        if self._is_annotation_class(class_element):
            # Generate decorator for annotations
            decorator_code = self._generate_decorator_from_class_element(class_element, variable_name)
            if decorator_code:
                self.transformed_code.append(decorator_code)
                return True
            # The same annotation was already imported under this name
            return class_element.getName() in self.generated_decorator_code
        self._track_java_class(variable_name, class_element)
        # Collect Java class import for VFS generation
        self._collect_java_class_import(transformed_module_name, import_name, class_element)
        # Generate java.type() assignment for regular Java types
        self.has_java_import = True
        return _java_type_assign_node(variable_name, class_element.getName())

    def _resolve_imported_java_type(self, module_name: str, import_name: str):
        """
        The Java type a 'from module import name' statement imports, or None when the import is not a Java
        type. A module that itself names a Java type exports the type's nested types and, under its own
        simple name, the type itself; naming anything else there is an error, because no Python module can
        provide it at run time.
        """
        if self._is_project_python_file_module(module_name):
            return None
        class_element = self._lookup_imported_class_element(module_name, import_name)
        if class_element is not None:
            return class_element
        outer_element = self._java_type_module(module_name)
        if outer_element is None:
            return None
        if import_name == module_name.rsplit('.', 1)[-1]:
            return outer_element
        self._error(
            'unresolved-import',
            f"Cannot import [{import_name}] from [{module_name}]: Java type [{outer_element.getName()}] "
            f"has no nested type named [{import_name}]"
        )
        return None

    def _lookup_imported_class_element(self, java_module: str, import_name: str):
        """
        The ClassElement named by ``from <java_module> import <import_name>``, accepting the Python
        snake_case spelling of the Java name (``singleton`` for ``Singleton``) as well.
        """
        class_element = self.callback_get_class_element(f"{java_module}.{import_name}")
        if class_element is None:
            alt_name = self._to_python_case(import_name)
            if alt_name != import_name:
                class_element = self.callback_get_class_element(f"{java_module}.{alt_name}")
        return class_element

    def _java_type_module(self, module_name: str):
        """
        The Java type named by the module of a from-import, or None when the module is a package or a Python
        module. A class generated from a Python source is not a Java type module.
        """
        class_element = self.callback_get_class_element(module_name)
        if class_element is None or _JavaTypes.isPythonClass(class_element):
            return None
        return class_element

    def _is_nested_type(self, class_element) -> bool:
        return '$' in str(class_element.getName())

    def _check_unresolved_java_import(self, python_module_name: str, java_module_name: str, import_name: str):
        """
        Report a from-import of a name that has to be a Java class but is not on the compile classpath, instead
        of leaving it to resolve to ``Object`` in the generated signatures. An import is a Java import when its
        module is a Java package with classes on the classpath, or lies in a namespace reserved for Java; a module
        of the project's Python sources or an importable Python module (the standard library) is never one.
        """
        if self._is_project_python_file_module(python_module_name):
            # a module of the project's sources: never a Java import, so no class or package lookups
            return
        if self._resolves_to_java_class(java_module_name, import_name):
            # a known class: the import was handled before (a decorator generated by an earlier import, say)
            return
        if self._resolves_to_compiled_python_class(python_module_name, import_name):
            # the generated bridge of a Python class compiled by another source root or into a library
            return
        if self._is_java_package(f"{java_module_name}.{import_name}"):
            # a package imported as a name: from jakarta import inject
            return
        if self.callback_get_class_element(java_module_name) is not None:
            # the module names a Java type (from a.b.Outer import Outer): not a package import
            return
        if self._is_project_python_module(python_module_name) or self._is_python_module(python_module_name):
            return
        if java_module_name.split('.')[0] not in JAVA_IMPORT_NAMESPACES and not self._is_java_package(java_module_name):
            return
        self._error(
            'unresolved-import',
            f"Cannot import [{import_name}] from [{python_module_name}]: the Java type "
            f"[{self._java_type_name_of_import(java_module_name, import_name)}] is not on the compile classpath. "
            "Check the imported name, or add the dependency that provides it."
        )

    def _resolves_to_compiled_python_class(self, python_module_name: str, import_name: str) -> bool:
        """
        Whether the import names a Python class compiled earlier (by another source root of the project, or
        into a library) whose generated bridge is on the class path: the class of a module is generated into
        the package of the module.
        """
        parent_name = python_module_name.rsplit('.', 1)[0] if '.' in python_module_name else 'python'
        for candidate in (f"{python_module_name}.{import_name}", f"{parent_name}.{import_name}"):
            class_element = self.callback_get_class_element(candidate)
            if class_element is not None and _JavaTypes.isPythonClass(class_element):
                return True
        return False

    def _resolves_to_java_class(self, java_module_name: str, import_name: str) -> bool:
        for name in (import_name, self._to_python_case(import_name)):
            if self.callback_get_class_element(f"{java_module_name}.{name}") is not None:
                return True
        return False

    def _java_type_name_of_import(self, java_module_name: str, import_name: str) -> str:
        if not java_module_name.startswith('io.') and java_module_name.startswith('micronaut.'):
            java_module_name = f"io.{java_module_name}"
        return f"{java_module_name}.{import_name}"

    def _is_project_python_file_module(self, module_name: str) -> bool:
        """
        Whether the module is a plain Python source file (.py, not a package directory) of the project's
        source roots outside reserved Java namespaces, decided as the annotation function scan decides it.
        """
        if not self.source_roots or module_name.split('.')[0] in JAVA_IMPORT_NAMESPACES:
            return False
        cache = self._caches.setdefault("project_py_modules", {})
        key = (self.source_roots, module_name)
        cached = cache.get(key)
        if cached is not None:
            return cached
        result = is_local_python_file_module(resolve_absolute_import(self.source_roots, module_name), module_name)
        cache[key] = result
        return result

    def _is_project_python_module(self, module_name: str) -> bool:
        """
        Whether the module is a Python module or package of the project's source roots.
        """
        module_path = os.path.join(*module_name.split('.'))
        for source_dir in self.source_roots:
            if os.path.isdir(os.path.join(source_dir, module_path)) or os.path.isfile(os.path.join(source_dir, f"{module_path}.py")):
                return True
        return False

    def _is_python_module(self, module_name: str) -> bool:
        """
        Whether the module is a dependency's Python VFS source or is importable in the compiler's
        Python environment, as the standard library is.
        The ``java`` namespace is never a Python module: GraalPy's ``java`` import hook finds a spec for any
        ``java.*`` name, whether or not such a package exists.
        """
        if module_name.split('.')[0] == 'java':
            return False
        if self.callback_is_dependency_python_module is not None and self.callback_is_dependency_python_module(module_name):
            return True
        try:
            return importlib.util.find_spec(module_name) is not None
        except Exception:
            return False

    def _is_java_package(self, java_module_name: str) -> bool:
        """
        Whether the module names a Java package with classes on the compile classpath.
        """
        class_elements = self.callback_get_class_elements(java_module_name)
        return class_elements is not None and len(class_elements) > 0

    def _track_java_type_assignment(self, node: ast.Assign):
        if len(node.targets) != 1 or not isinstance(node.targets[0], ast.Name):
            return False
        class_name = self._java_type_name(node.value)
        if not class_name:
            return False
        variable_name = node.targets[0].id
        self._track_java_keyword_method_aliases(variable_name)
        class_element = self.callback_get_class_element(class_name)
        if class_element:
            if self._is_annotation_class(class_element):
                decorator_code = self._generate_decorator_from_class_element(class_element, variable_name)
                if decorator_code:
                    self.transformed_code.append(decorator_code)
                    return True
                return variable_name in self.generated_decorators
            self._track_java_class(variable_name, class_element)
        return False

    def _track_java_class(self, variable_name: str, class_element):
        self.java_class_elements[variable_name] = class_element
        if class_element.isInterface():
            self.java_interface_names.add(variable_name)
        self._track_java_keyword_method_aliases(variable_name)

    def _track_java_keyword_method_aliases(self, variable_name: str):
        self.java_keyword_method_aliases[variable_name] = PYTHON_KEYWORD_METHOD_ALIASES

    def _java_keyword_method_name(self, node: ast.Attribute) -> str | None:
        if not isinstance(node.ctx, ast.Load):
            return None
        if not node.attr.endswith('_'):
            return None

        method_name = node.attr[:-1]
        if not keyword.iskeyword(method_name):
            return None

        owner_name = self._base_name(node.value)
        if owner_name is None:
            return None

        aliases = self.java_keyword_method_aliases.get(owner_name)
        if aliases is None:
            return None

        return aliases.get(node.attr)

    def _is_java_interface_base(self, base: ast.AST) -> bool:
        return self._java_interface_base_name(base) is not None

    def _java_interface_base_name(self, base: ast.AST) -> str | None:
        """The Java name of a base that is a Java interface, or None for any other base."""
        class_name = self._java_type_name(base)
        if class_name:
            class_element = self.callback_get_class_element(class_name)
            if class_element:
                return class_element.getName() if class_element.isInterface() else None
        base_name = self._base_name(base)
        if base_name in self.java_interface_names:
            return self.java_class_elements[base_name].getName()
        class_element = self._tracked_java_class_element(base)
        if class_element is not None and class_element.isInterface():
            return class_element.getName()
        return None

    def _is_java_interface_adapter(self, node: ast.ClassDef) -> bool:
        """
        Whether a class defined inside a function keeps its Java interface base at run time.

        A class at module level, or nested in a class, is stripped of its Java interface bases: its
        generated Java class implements the interfaces and stands for its instances in Java. A class
        defined inside a function (a factory function, a test method) has no generated Java class, so
        an instance of it stripped of the interface is a plain Python object, which Java receives as an
        interface proxy that no overloaded method can select (``Mono.subscribe(Subscriber)`` against
        ``subscribe(Consumer)``). Such a class keeps the interface as its base, and GraalPy's host
        adapter implements it: the instances are Java objects of the interface. The adapter takes the
        constructor arguments for the Java constructor, which an interface has none of, and cannot
        combine the interface with another base, so a class with constructor parameters or with more
        than one base is stripped as before and stays a plain Python object. A decorated class counts
        as having constructor parameters: a decorator may generate the constructor (``@dataclass``,
        ``attrs``), which the class body does not show.
        """
        if self.function_depth == 0 or len(node.bases) != 1 or node.decorator_list:
            return False
        if self._java_interface_base_name(node.bases[0]) is None:
            return False
        return not self._has_constructor_parameters(node)

    @staticmethod
    def _has_constructor_parameters(node: ast.ClassDef) -> bool:
        """Whether the class body defines an ``__init__`` taking parameters besides ``self``."""
        for statement in node.body:
            if isinstance(statement, (ast.FunctionDef, ast.AsyncFunctionDef)) and statement.name == '__init__':
                arguments = statement.args
                parameters = arguments.posonlyargs + arguments.args + arguments.kwonlyargs
                return len(parameters) > 1 or arguments.vararg is not None or arguments.kwarg is not None
        return False

    def _warn_function_local_java_bases(self, node: ast.ClassDef) -> None:
        """
        Warn about a class defined inside a function that GraalPy has to adapt to a Java type.

        Only a class at module level, or nested in a class, gets a generated Java class. A class
        defined inside a function keeps a Java class as its base, and a Java interface when it is
        an interface adapter (see _is_java_interface_adapter), and GraalPy implements it with a
        host adapter, which it only supports on a JVM: a native executable fails with
        ``SystemError: Java Class can be extended only in JVM mode`` when the class statement runs.
        """
        keeps_java_interface_base = self._is_java_interface_adapter(node)
        for base in node.bases:
            java_interface_name = self._java_interface_base_name(base)
            if java_interface_name is not None:
                if keeps_java_interface_base:
                    self._warning("function-local-java-base", self._function_local_java_base_warning(
                        node, f"implements the Java interface [{java_interface_name}]"
                    ), node)
                continue
            if self._is_java_throwable_base(base):
                continue
            java_class_name = self._java_class_name(base)
            if java_class_name is not None:
                self._warning("function-local-java-base", self._function_local_java_base_warning(
                    node, f"extends the Java class [{java_class_name}]"
                ), node)

    @staticmethod
    def _function_local_java_base_warning(node: ast.ClassDef, relation: str) -> str:
        return (
            f"Python class [{node.name}] (line {node.lineno}) is defined inside a function and {relation}: "
            "only a class defined at module level or nested in a class gets a generated Java class. "
            "GraalPy adapts this class to the Java type at run time, which only a JVM supports; a native "
            "executable fails with \"Java Class can be extended only in JVM mode\". Define the class at "
            "module level."
        )

    def _is_java_throwable_base(self, base: ast.AST) -> bool:
        """Strip Java Throwable bases from native runtime bytecode.

        GraalPy native cannot create a Python subclass of a concrete Java
        Throwable. The compile-time model still keeps the Java base so
        Micronaut metadata and handler matching remain unchanged; only the
        executable runtime class is made a regular Python exception.
        """
        class_name = self._java_type_name(base)
        class_element = self.callback_get_class_element(class_name) if class_name else None
        if class_element is None:
            class_element = self._tracked_java_class_element(base)
        return _JavaTypes.isThrowable(class_element)

    def _java_class_name(self, base: ast.AST) -> str | None:
        """The binary name of a Java class base (not an interface, not a throwable), or None."""
        class_name = self._java_type_name(base)
        class_element = self.callback_get_class_element(class_name) if class_name else None
        if class_element is None:
            class_element = self._tracked_java_class_element(base)
        return class_element.getName() if _JavaTypes.isExtensibleClass(class_element) else None

    def _tracked_java_class_element(self, base: ast.AST):
        """The class element of a base naming an imported Java class, or a class nested in one
        (``Outer.Inner`` for the Java ``Outer$Inner``)."""
        base_name = self._base_name(base)
        if not base_name:
            return None
        facade_class_element = self._facade_class_element(base_name)
        if facade_class_element is not None:
            return facade_class_element
        class_element = self.java_class_elements.get(base_name)
        if class_element is not None or '.' not in base_name:
            return class_element
        root, _, nested = base_name.partition('.')
        outer = self.java_class_elements.get(root)
        if outer is None:
            return None
        # the element lookup takes the canonical name; the binary name is tried for a nested class
        # that is not resolvable through it
        return (
            self.callback_get_class_element(outer.getName() + '.' + nested)
            or self.callback_get_class_element(outer.getName() + '$' + nested.replace('.', '$'))
        )

    def _facade_class_element(self, dotted: str):
        """The class element of a Java type referenced through a facade bound at run time (``inject.Listener``)."""
        root, _, rest = dotted.partition('.')
        facade_name = self.facade_bindings.get(root)
        if facade_name is None or not rest or self.facades is None:
            return None
        parts = rest.split('.')
        facade = self.facades.facade(facade_name)
        while facade is not None and parts:
            member = facade.members.get(parts[0])
            if member is None:
                return None
            parts = parts[1:]
            if member.kind == 'MODULE':
                facade = self.facades.facade(member.binary_name)
                continue
            if member.kind not in ('INTERFACE', 'CLASS', 'ENUM'):
                return None
            name = member.binary_name + ''.join('$' + part for part in parts)
            return self.callback_get_class_element(name)
        return None

    # a single leading underscore: a name starting with two underscores is mangled inside a class body,
    # which would turn the base call of a nested class into _Outer__micronaut_java_base
    JAVA_BASE_HELPER = '_micronaut_java_base'

    def _java_base_call(self, java_class_name: str) -> ast.Call:
        return ast.Call(
            func=ast.Name(id=self.JAVA_BASE_HELPER, ctx=ast.Load()),
            args=[ast.Constant(java_class_name)],
            keywords=[]
        )

    def _java_base_helper_nodes(self) -> list:
        """The module-level function resolving the Python base standing in for a Java class."""
        return ast.parse(f'''
def {self.JAVA_BASE_HELPER}(name):
    import java
    return java.type('io.micronaut.context.python.PythonJavaBases').baseClass(java.type(name))
''').body

    def _java_type_name(self, node: ast.AST) -> str | None:
        if not isinstance(node, ast.Call):
            return None
        func = node.func
        if not (
            isinstance(func, ast.Attribute)
            and func.attr == "type"
            and isinstance(func.value, ast.Name)
            and func.value.id == "java"
        ):
            return None
        if len(node.args) != 1:
            return None
        arg = node.args[0]
        if isinstance(arg, ast.Constant) and isinstance(arg.value, str):
            return arg.value
        return None

    def _base_name(self, base: ast.AST) -> str | None:
        if isinstance(base, ast.Subscript):
            return self._base_name(base.value)
        if isinstance(base, ast.Name):
            return base.id
        if isinstance(base, ast.Attribute):
            parts = []
            current = base
            while isinstance(current, ast.Attribute):
                parts.insert(0, current.attr)
                current = current.value
            if isinstance(current, ast.Name):
                parts.insert(0, current.id)
            return ".".join(parts)
        return None

    def _handle_star_import(self, original_module_name: str, transformed_module_name: str) -> list:
        """
        Handle star imports like 'from jakarta.inject import *': every annotation of the package becomes a
        decorator and every other top-level class is bound under its simple name, as an explicit import of it
        would be, so the generated package module exports it at run time.
        Returns the ``java.type()`` assignments binding the classes of the package (``True`` alone when only
        decorators were generated), or an empty list when the import was not transformed.
        """
        # Get all ClassElements in the package
        class_elements = self.callback_get_class_elements(original_module_name)
        if class_elements:
            transformed_any = []
            for class_element in class_elements:
                if self._is_nested_type(class_element):
                    # A package scan also lists nested types; a star import binds top-level names only.
                    # The generated bridge of a Python class compiled by another source root or into a
                    # library is bound like any other class: unlike an explicit import, nothing resolves a
                    # star-imported Python class on the processor side, so its bridge is what makes the
                    # name usable in a signature, and the bridge delegates to the Python object.
                    continue
                import_name = str(class_element.getSimpleName())
                # Check if it's an annotation
                if self._is_annotation_class(class_element):
                    decorator_code = self._generate_decorator_from_class_element(class_element, import_name)
                    if decorator_code:
                        self.transformed_code.append(decorator_code)
                        transformed_any.append(True)
                else:
                    self._track_java_class(import_name, class_element)
                    self._collect_java_class_import(transformed_module_name, import_name, class_element)
                    self.has_java_import = True
                    transformed_any.append(_java_type_assign_node(import_name, class_element.getName()))
            return transformed_any

        return []

    def _star_imported_class_names(self, java_module_name: str) -> list:
        """
        The simple names of the top-level, non-annotation classes a star import of the package binds.
        """
        class_elements = self.callback_get_class_elements(java_module_name)
        if not class_elements:
            return []
        return [
            str(class_element.getSimpleName())
            for class_element in class_elements
            if not self._is_nested_type(class_element) and not self._is_annotation_class(class_element)
        ]

    def _is_annotation_class(self, class_element) -> bool:
        """
        Whether a ClassElement is an annotation type; answered by the Java side.
        """
        return _AnnotationTypes.isAnnotationType(class_element)

    def _targets_annotation_type(self, class_element) -> bool:
        """
        Whether the annotation type may be placed on other annotation types; answered by the Java side.
        """
        return _AnnotationTypes.targetsAnnotationType(class_element)

    def _generate_decorator_from_class_element(self, class_element, import_name: str) -> str | None:
        """
        Generate the Python decorator standing for a Java annotation type, including decorators for its
        meta-annotations, and register it under the annotation's own name.
        """
        annotation_name = class_element.getName()
        return self._generate_decorator(class_element, import_name, annotation_name, with_meta_annotations=True)

    def _generate_decorator_from_class_element_with_name(self, class_element, import_name: str, custom_annotation_name: str) -> str | None:
        """
        Generate the decorator for an annotation type referenced from another annotation's members, registered
        under the name that member uses; meta-annotations are not mirrored on it.
        """
        return self._generate_decorator(class_element, import_name, custom_annotation_name, with_meta_annotations=False)

    def _generate_decorator(self, class_element, decorator_name: str, annotation_name: str, with_meta_annotations: bool) -> str | None:
        if decorator_name in self.generated_decorators:
            return None
        self.generated_decorators.add(decorator_name)

        decorator_cache = self._caches.setdefault("decorators", {})
        cache_key = (annotation_name, decorator_name, with_meta_annotations)
        cached = decorator_cache.get(cache_key)
        if cached is not None:
            decorator_code, nested_decorator_names, meta_annotations, nested_return_annotations = cached
            self.generated_decorators.update(nested_decorator_names)
            for meta_class_element, meta_decorator_name in meta_annotations:
                if meta_decorator_name not in self.generated_decorators:
                    meta_decorator_code = self._generate_decorator_from_class_element(meta_class_element, meta_decorator_name)
                    if meta_decorator_code:
                        self.transformed_code.append(meta_decorator_code)
            self.generated_decorator_code[annotation_name] = decorator_code
            for nested_annotation_element, annotation_simple_name, nested_name in nested_return_annotations:
                if annotation_simple_name not in self.generated_decorators:
                    nested_code = self._generate_decorator_from_class_element_with_name(
                        nested_annotation_element, annotation_simple_name, nested_name)
                    if nested_code:
                        self.transformed_code.append(nested_code)
            return decorator_code

        annotation_metadata = class_element.getAnnotationMetadata()
        repeatable_name = self._get_repeatable_name(annotation_metadata, class_element)
        repeatable_info = f', repeated="{repeatable_name}"' if repeatable_name else ''
        annotation_target_info = ', annotationTypeTarget=True' if self._targets_annotation_type(class_element) else ''
        param_signature = self._get_annotation_parameters(class_element)['signature']

        decorator_lines = [f'@micronaut_annotation("{annotation_name}"{repeatable_info}{annotation_target_info})']
        nested_members_prelude, nested_members_code, nested_member_names, nested_decorator_names = self._generate_nested_members_sections(class_element, decorator_name)
        import_lines = []
        cached_meta = []
        if with_meta_annotations:
            meta_annotations = self._meta_annotations(class_element, annotation_name, repeatable_name, decorator_name, nested_member_names)
            for meta_annotation_name, meta_class_element, meta_decorator_name in meta_annotations:
                cached_meta.append((meta_class_element, meta_decorator_name))
                if meta_decorator_name not in self.generated_decorators:
                    meta_decorator_code = self._generate_decorator_from_class_element(meta_class_element, meta_decorator_name)
                    if meta_decorator_code:
                        self.transformed_code.append(meta_decorator_code)
                decorator_lines.append(f'@{meta_decorator_name}()')
            import_lines = self._meta_annotation_imports(meta_annotations)

        exported_decorator_name = str(class_element.getSimpleName()).split('$')[-1]
        export_alias = (
            f'\n{exported_decorator_name} = {decorator_name}\n'
            if exported_decorator_name != decorator_name else ''
        )
        decorator_code = self._decorator_source(
            import_lines, nested_members_prelude, decorator_lines, decorator_name, annotation_name,
            param_signature, nested_members_code, export_alias,
            self._bare_target_guard(class_element, decorator_name)
        )
        self.generated_decorator_code[annotation_name] = decorator_code
        nested_return_annotations = self._generate_nested_decorators(class_element, decorator_name)
        decorator_cache[cache_key] = (
            decorator_code,
            tuple(nested_decorator_names),
            tuple(cached_meta),
            tuple(nested_return_annotations),
        )
        return decorator_code

    def _meta_annotations(self, class_element, annotation_name: str, repeatable_name, decorator_name: str, nested_member_names):
        """
        The meta-annotations of an annotation type the processor can resolve, as (name, element, decorator name).
        """
        meta_annotations = []
        for meta_annotation_name in class_element.getAnnotationMetadata().getAnnotationNames():
            if repeatable_name and self._same_annotation_name(meta_annotation_name, repeatable_name):
                continue
            if self._skip_meta_annotation_in_source(meta_annotation_name):
                continue
            meta_class_element = self.callback_get_class_element(meta_annotation_name)
            if not meta_class_element or not self._is_annotation_class(meta_class_element):
                continue
            meta_decorator_name = self._meta_decorator_name(meta_annotation_name, annotation_name, decorator_name, meta_class_element)
            if meta_decorator_name == decorator_name and meta_annotation_name != annotation_name:
                continue
            if '$' in meta_annotation_name and meta_decorator_name not in nested_member_names:
                continue
            meta_annotations.append((meta_annotation_name, meta_class_element, meta_decorator_name))
        return meta_annotations

    def _meta_annotation_imports(self, meta_annotations):
        import_lines = set()
        for meta_annotation_name, _, _ in meta_annotations:
            if '$' in meta_annotation_name:
                continue
            meta_package = '.'.join(meta_annotation_name.split('.')[:-1])
            meta_simple_name = meta_annotation_name.split('.')[-1]
            # Transform io. prefixed packages to avoid conflict with Python's builtin io module
            import_package = self._to_python_import_module(meta_package)
            if import_package.startswith('io.'):
                import_package = import_package[3:]
            # Import from the concrete annotation module so duplicate VFS package
            # roots cannot resolve the package member as a module object.
            import_lines.add(f"from {import_package}.{meta_simple_name} import {meta_simple_name}")
        return sorted(import_lines)

    @staticmethod
    def _bare_target_guard(class_element, decorator_name: str) -> str:
        """
        The check a generated factory makes when its single positional argument is a class or a function: unless
        the annotation's ``value`` member holds a class, the factory was applied bare through a name the
        transformer could not recognise (``Bean = Singleton`` in another module, ``getattr``), and the target
        would silently become the inner decorator. A nested annotation value, the inner ``decorator`` of another
        factory, is not a target.
        """
        value_type = _AnnotationTypes.valueMemberTypeName(class_element)
        if value_type is not None and value_type.startswith('java.lang.Class'):
            return ''
        return f'''
    if len(args) == 1 and not kwargs and (isinstance(args[0], type) or (
            hasattr(args[0], '__code__') and not getattr(args[0], '__qualname__', '').endswith('.decorator'))):
        raise TypeError(
            f"@{decorator_name} was applied bare to {{args[0]!r}} through a name the compiler did not recognise "
            f"as the annotation; write @{decorator_name}() or apply it under the name it is imported as")'''

    @staticmethod
    def _decorator_source(import_lines, nested_members_prelude, decorator_lines, decorator_name, annotation_name,
                          param_signature, nested_members_code, export_alias, bare_target_guard='') -> str:
        """
        The Python source of a generated decorator. The ``micronaut_annotation`` shim is repeated in every
        snippet so each one can be evaluated on its own. The decorator is a factory: every argument is an
        annotation value, a bare ``@Foo`` having been rewritten to ``@Foo()`` by the transformer; a bare
        application that escaped the rewrite is reported by the guard.
        """
        imports_section = '\n'.join(import_lines) + '\n\n' if import_lines else ''
        return f'''
{imports_section}def micronaut_annotation(name, repeated=None, annotationTypeTarget=False):
    """
    Decorator to mark functions as Micronaut annotations. The decorator function stands for the
    annotation type: ``java_class`` is the annotation's Java class when it is on the class path.
    """
    def decorator(func):
        func.java_class_name = name
        try:
            func.java_class = getattr(__import__('java').type(name), 'class')
        except Exception:
            func.java_class = None
        return func
    return decorator

{nested_members_prelude}
{chr(10).join(decorator_lines)}
def {decorator_name}({param_signature}):
    """
    Micronaut annotation decorator for {annotation_name}.
    """{bare_target_guard}
    def decorator(target):
        return target

    return decorator
{nested_members_code}
{export_alias}
'''

    def _skip_meta_annotation_in_source(self, meta_annotation_name: str) -> bool:
        return (
            meta_annotation_name in META_ANNOTATIONS_TO_SKIP_IN_SOURCE
            or meta_annotation_name.startswith(META_ANNOTATION_PACKAGES_TO_SKIP_IN_SOURCE)
        )

    def _same_annotation_name(self, left: str, right: str) -> bool:
        return left == right or left.replace('$', '.') == right.replace('$', '.')

    def _get_annotation_parameters(self, class_element) -> dict:
        """
        Analyze annotation class to determine parameters and generate function signature.
        """
        # For now, provide a flexible signature that can handle most cases
        # In a full implementation, this would analyze the annotation methods
        return {
            'signature': '*args, **kwargs',
            'handling': '''
        annotation_data['args'] = args
        annotation_data['kwargs'] = kwargs
'''
        }

    def _get_repeatable_name(self, annotation_metadata, class_element) -> str | None:
        """
        The container annotation name of a repeatable annotation, or None; answered by the Java side.
        """
        return _AnnotationTypes.repeatableContainerName(class_element)

    def _generate_nested_decorators(self, class_element, parent_name: str):
        """
        Generate decorators for the annotation types returned by the annotation's members.
        """
        own_nested_prefix = str(class_element.getName()) + '$'
        nested_return_annotations = []
        for return_type_name in _AnnotationTypes.memberReturnTypeNames(class_element):
            nested_annotation_element = self.callback_get_class_element(return_type_name)
            if not nested_annotation_element or not self._is_annotation_class(nested_annotation_element):
                continue
            # Skip annotations nested inside the current annotation; they are handled as nested members.
            nested_name = str(nested_annotation_element.getName())
            if nested_name.startswith(own_nested_prefix):
                continue
            if '$' in nested_name:
                annotation_simple_name = nested_name.split('$')[-1]
            else:
                annotation_simple_name = nested_annotation_element.getSimpleName()
            nested_return_annotations.append((nested_annotation_element, annotation_simple_name, nested_name))
            if annotation_simple_name in self.generated_decorators:
                continue
            decorator_code = self._generate_decorator_from_class_element_with_name(
                nested_annotation_element, annotation_simple_name, nested_name)
            if decorator_code:
                self.transformed_code.append(decorator_code)
        return nested_return_annotations

    def _generate_nested_members_sections(self, class_element, parent_name: str):
        """
        Generate Python definitions and post-definition assignments for Java nested types
        exposed through an annotation.
        """
        prelude_lines = []
        lines = []
        nested_member_names = set()
        nested_decorator_names = []
        needs_java = False
        for nested in self._get_nested_types(class_element):
            nested_name = nested.name()
            simple_name = nested.simpleName()
            nested_member_names.add(simple_name)
            if nested.annotation():
                repeatable_name = nested.repeatableName()
                repeatable_info = f', repeated="{repeatable_name}"' if repeatable_name else ''
                nested_decorator_name = f"_{parent_name}_{simple_name}"
                nested_member_names.add(nested_decorator_name)
                nested_decorator_names.append(nested_decorator_name)
                self.generated_decorators.add(nested_decorator_name)
                prelude_lines.append(f'''

@micronaut_annotation("{nested_name}"{repeatable_info})
def {nested_decorator_name}(*args, **kwargs):
    """
    Micronaut annotation decorator for {nested_name}.
    """
    def decorator(target):
        return target

    return decorator
''')
                lines.append(f'''

{simple_name} = {nested_decorator_name}
{parent_name}.{simple_name} = {nested_decorator_name}
''')
            else:
                binary_name = self._to_binary_nested_name(class_element.getName(), nested_name)
                needs_java = True
                lines.append(f'''
try:
    {simple_name} = java.type("{binary_name}")
except Exception:
    {simple_name} = None
{parent_name}.{simple_name} = {simple_name}
''')

        if needs_java:
            lines.insert(0, "\nimport java\n")
        return ''.join(prelude_lines), ''.join(lines), nested_member_names, nested_decorator_names

    def _meta_decorator_name(self, meta_annotation_name: str, annotation_name: str, decorator_name: str, meta_class_element) -> str:
        if meta_annotation_name.startswith(annotation_name + '$'):
            return f"_{decorator_name}_{meta_annotation_name.split('$')[-1]}"
        if '$' in meta_annotation_name:
            return meta_annotation_name.split('$')[-1]
        return meta_class_element.getSimpleName()

    def _get_nested_types(self, class_element):
        """
        The types nested in an annotation, each with the facts the generated members need; one
        Java call instead of a walk over the annotation's members from Python.
        """
        cache = self._caches.setdefault("nested", {})
        name = class_element.getName()
        nested = cache.get(name)
        if nested is None:
            try:
                nested = list(_AnnotationTypes.nestedTypes(class_element, self.callback_get_class_element))
            except Exception as e:
                warnings.warn(f"Error generating nested members for {name}: {e}")
                nested = []
            cache[name] = nested
        return nested

    def _to_binary_nested_name(self, parent_name: str, nested_name: str) -> str:
        if '$' in nested_name:
            return nested_name
        prefix = parent_name + '.'
        if nested_name.startswith(prefix):
            return parent_name + '$' + nested_name[len(prefix):]
        return nested_name

    def _collect_java_class_import(self, package_name: str, import_name: str, class_element):
        """
        Collect Java class import for VFS generation.
        """
        if package_name not in self.java_class_imports:
            self.java_class_imports[package_name] = []

        is_interface = class_element.isInterface()
        self.java_class_imports[package_name].append({
            'variable': import_name,
            'class_name': class_element.getName(),
            'interface': str(is_interface).lower()
        })

    def get_java_class_imports(self):
        """
        Get the Java class imports by package, for the generated package modules.
        """
        return self.java_class_imports

    def get_missing_runtime_decorator_code(self, tree: ast.Module):
        """
        Return compatibility stubs for generated decorators used without an import.
        """
        bound_names = set()
        missing_names = set()
        for statement in tree.body:
            for child in ast.walk(statement):
                decorator_lists = []
                if isinstance(child, (ast.ClassDef, ast.FunctionDef, ast.AsyncFunctionDef)):
                    decorator_lists.append(child.decorator_list)
                for decorators in decorator_lists:
                    for decorator in decorators:
                        decorator_name = self._get_decorator_name(decorator)
                        if decorator_name in self.generated_decorators and decorator_name not in bound_names:
                            missing_names.add(decorator_name)
            bound_names.update(self._statement_bound_names(statement))

        missing_code = []
        for decorator_name in missing_names:
            definition = f'def {decorator_name}('
            for decorator_code in self.generated_decorator_code.values():
                if definition in decorator_code:
                    missing_code.append(decorator_code)
                    break
        return missing_code

    def _statement_bound_names(self, statement: ast.AST):
        names = set()
        if isinstance(statement, ast.ImportFrom):
            names.update(
                alias.asname if alias.asname else alias.name
                for alias in statement.names
                if alias.name != '*'
            )
        elif isinstance(statement, ast.Import):
            names.update(
                alias.asname if alias.asname else alias.name.split('.')[0]
                for alias in statement.names
            )
        elif isinstance(statement, (ast.ClassDef, ast.FunctionDef, ast.AsyncFunctionDef)):
            names.add(statement.name)
        elif isinstance(statement, (ast.Assign, ast.AnnAssign)):
            targets = statement.targets if isinstance(statement, ast.Assign) else [statement.target]
            for target in targets:
                if isinstance(target, ast.Name):
                    names.add(target.id)
        return names

    def _to_java_import_module(self, module_name: str) -> str:
        """
        Convert Python-safe package segments such as async_ back to Java package segments.
        """
        return '.'.join(
            part[:-1] if part.endswith('_') and keyword.iskeyword(part[:-1]) else part
            for part in module_name.split('.')
        )

    def _to_python_import_module(self, module_name: str) -> str:
        """
        Convert Java package segments that are Python keywords to importable Python segments.
        """
        return '.'.join(
            f'{part}_' if keyword.iskeyword(part) else part
            for part in module_name.split('.')
        )

    def _to_python_case(self, java_name: str) -> str:
        """
        Convert Java PascalCase to Python snake_case.
        """
        # General conversion: PascalCase to snake_case
        s1 = re.sub('(.)([A-Z][a-z]+)', r'\1_\2', java_name)
        return re.sub('([a-z0-9])([A-Z])', r'\1_\2', s1).lower()



    def get_generated_decorator_code(self) -> dict:
        """
        Get the generated decorator code as a dictionary mapping decorator name to code.
        """
        return self.generated_decorator_code

    def get_exported_types(self) -> list:
        """
        Get the list of types (classes/functions) that have Micronaut decorators.
        """
        return self.exported_types


def ast_equal(left, right) -> bool:
    """
    Structural equality of two trees, ignoring positions, with early exit.

    Equivalent to comparing ``ast.dump(tree, include_attributes=False)`` output, but a difference
    near the top of the module (the usual case: a rewritten import) is found immediately instead
    of after serialising both trees.
    """
    if type(left) is not type(right):
        return False
    if isinstance(left, ast.AST):
        for field in left._fields:
            if not ast_equal(getattr(left, field, None), getattr(right, field, None)):
                return False
        return True
    if isinstance(left, list):
        if len(left) != len(right):
            return False
        return all(ast_equal(a, b) for a, b in zip(left, right))
    return left == right


class MicronautRuntimeTransformer(MicronautTransformer):
    """
    Minimal runtime-only compatibility transformer.

    Generated VFS modules provide imported annotations and Java types. This
    transformer handles only constructs that cannot be represented by those
    imports while retaining the original locations on user AST nodes.
    """

    def __init__(self, callback_get_class_element, callback_get_class_elements, missing_decorator_code=None,
                 package_name='', source_root='', facades: FacadeRegistry | None = None, caches=None,
                 annotation_functions: dict | None = None, python_source_dirs=None):
        # the source roots decide, as they do at compile time, that a module of the project is never a Java import
        super().__init__(callback_get_class_element, callback_get_class_elements, True, package_name, source_root,
                         python_source_dirs=python_source_dirs, facades=facades, caches=caches)
        self._precomputed_annotation_functions = annotation_functions
        if annotation_functions is not None:
            self.annotation_functions.update(annotation_functions)
        if missing_decorator_code:
            self.transformed_code.extend(missing_decorator_code)
            # The stubs define generated decorators the module applies without importing them
            for decorator_code in missing_decorator_code:
                for statement in ast.parse(decorator_code).body:
                    if isinstance(statement, ast.FunctionDef) and statement.name != 'micronaut_annotation':
                        self.generated_decorators.add(statement.name)
                    elif isinstance(statement, ast.Assign):
                        self.generated_decorators.update(
                            target.id for target in statement.targets if isinstance(target, ast.Name)
                        )
        self.java_runtime_names = set()
        self.imported_java_interface_names = set()
        # The annotation names of the Java packages imported as modules, by the name the package is bound to
        # (``import jakarta.inject as i`` -> ``i``): applied qualified, as @i.Singleton, never bare
        self.package_decorators: dict = {}
        # The names the module defines or assigns itself: they shadow the names a star import binds
        self.locally_bound_names: set = set()
        # The names bound by the statements following each star import (by the id of the import statement): as
        # in Python, a star import rebinds the names defined before it and is shadowed by those defined after it
        self.names_bound_after_star_import: dict = {}
        # what the names generated for pyronaut.build start with: no name of the module does
        self.build_runtime_name = PYRONAUT_BUILD_RUNTIME_NAME
        # the names a from-import of pyronaut.build binds to a build call somewhere in the module, and the build calls
        # it binds: a statement calling one of the names the analysis cannot erase is guarded by the build calls of
        # the runtime module (visit_Expr)
        self.possible_build_calls: set = set()
        self.possible_build_roots: set = set()
        self.build_call_members: set = set()
        # the switches and stand-ins the module binds, to the runtime module's (PYRONAUT_BUILD_RUNTIME_MODULE)
        self.build_switch_members: set = set()
        # whether a statement is guarded: the module then binds the guard's helpers (PYRONAUT_BUILD_GUARD_HELPERS)
        self.guards_build_calls = False

    def visit_Module(self, node: ast.Module) -> ast.Module:
        if self._precomputed_annotation_functions is None:
            self.scan_annotation_functions(node)
        self.build_runtime_name = _unused_prefix(node, PYRONAUT_BUILD_RUNTIME_NAME)
        (self.possible_build_calls, self.possible_build_roots, self.build_call_members,
         self.build_switch_members) = _build_call_imports(node)
        bound_after: set = set()
        for statement in reversed(node.body):
            if isinstance(statement, ast.ImportFrom) and any(alias.name == '*' for alias in statement.names):
                self.names_bound_after_star_import[id(statement)] = set(bound_after)
            elif not isinstance(statement, (ast.Import, ast.ImportFrom)):
                bound_after.update(self._statement_bound_names(statement))
        self.locally_bound_names.update(bound_after)
        self.generic_visit(node)
        if ensure_non_empty_bodies(node):
            self.modified = True
        if self.build_call_members or self.build_switch_members:
            # the imports of pyronaut.build read the stand-ins, and the guarded calls the helpers, wherever they run
            members = self.build_switch_members & {PYRONAUT_BUILD_STAND_IN, PYRONAUT_BUILD_PACKAGE_STAND_IN,
                                                   PYRONAUT_BUILD_IMPORT_HELPER, PYRONAUT_BUILD_STAR_HELPER}
            if self.guards_build_calls:
                members |= set(PYRONAUT_BUILD_GUARD_HELPERS)
            sentinel_nodes = ast.parse(pyronaut_build_runtime_import(self.build_runtime_name, members)).body
            mark_generated(sentinel_nodes)
            self.modified = True
            insert_at = self._generated_code_insert_index(node)
            node.body[insert_at:insert_at] = sentinel_nodes

        if (self.java_runtime_names or self.facade_bindings) and not self._has_future_annotations(node) and self._has_java_annotations(node):
            self._ensure_future_annotations(node)

        if self.uses_builtin_exception and not any(
            isinstance(statement, ast.Import)
            and any(alias.name == 'builtins' and alias.asname is None for alias in statement.names)
            for statement in node.body
        ):
            self.modified = True
            node.body.insert(
                self._generated_code_insert_index(node),
                ast.Import(names=[ast.alias(name='builtins', asname=None)])
            )

        if not (self.transformed_code or self.uses_builtin_exception
                or self.uses_java_interface_defaults or self.uses_java_base):
            return node

        self.modified = True
        generated_nodes = list(self._java_interface_defaults_nodes())
        if self.uses_java_base:
            generated_nodes.extend(self._java_base_helper_nodes())
        if self.transformed_code:
            generated_nodes.extend(_get_micronaut_annotation_nodes())

        for decorator_code in self.transformed_code:
            for generated_node in ast.parse(decorator_code).body:
                if (isinstance(generated_node, ast.FunctionDef)
                        and generated_node.name == 'micronaut_annotation'):
                    continue
                generated_nodes.append(generated_node)

        insert_at = self._generated_code_insert_index(node)
        node.body = node.body[:insert_at] + generated_nodes + node.body[insert_at:]
        return node

    def visit_ImportFrom(self, node: ast.ImportFrom):
        if not node.module:
            return node
        if node.module == PYRONAUT_BUILD_MODULE and node.level == 0:
            self.modified = True
            self._track_build_import_from(node)
            # the switches are bound to decorators returning their target, the build names to calls doing nothing
            # (their statements are removed, but a name another path rebinds keeps its calls)
            code = pyronaut_build_runtime_code(node, self.build_runtime_name)
            definitions = [ast.copy_location(statement, node) for statement in ast.parse(code).body]
            return definitions or None
        if self._track_facade_import_from(node):
            # served by the Java import finder at run time, as the facade it is
            return node

        java_module = self._to_java_import_module(node.module)
        for alias in node.names:
            variable_name = alias.asname if alias.asname else alias.name
            if alias.name == '*':
                # the annotations of the package are bound to their own names, unless the module binds a name itself
                # after the import (a star import nested in a block counts every name the module binds)
                shadowed = self.names_bound_after_star_import.get(id(node), self.locally_bound_names)
                self.generated_decorators.update(self._package_annotation_names(java_module) - shadowed)
                self.java_runtime_names.update(self._star_imported_class_names(java_module))
                continue
            class_element = self._resolve_imported_java_type(java_module, alias.name)
            if class_element is None:
                # from jakarta import inject: the decorators of the package are applied as inject.Singleton
                self._track_package_decorators(variable_name, f'{java_module}.{alias.name}')
            elif self._is_annotation_class(class_element):
                self.generated_decorators.add(variable_name)
            elif not _JavaTypes.isPythonClass(class_element):
                self._track_java_class(variable_name, class_element)
                self.java_runtime_names.add(variable_name)
                if class_element.isInterface():
                    self.imported_java_interface_names.add(variable_name)

        if node.level == 0 and is_java_io_package(java_module):
            self.modified = True
            # (a relative ``from .io.util import helper`` names an application sub-package, never Java)
            transformed_module = strip_java_io_prefix(self._to_python_import_module(java_module))
            return ast.copy_location(
                ast.ImportFrom(module=transformed_module, names=node.names, level=node.level),
                node
            )
        return node

    def visit_Import(self, node: ast.Import):
        """
        Record the annotation types of imported Java packages and rewrite
        ``import io.micronaut.context.annotation as a`` (any Java ``io.*`` package) to the generated
        runtime package, which lives without the ``io.`` prefix.
        """
        self._track_build_module_import(node)
        if not any(alias.name == PYRONAUT_BUILD_MODULE for alias in node.names):
            return self._visit_runtime_import(node)
        # pyronaut.build does not exist at run time: its calls are removed, and its alias (or the name pyronaut.build is
        # read through) is bound to its switches; the bindings keep the order of the aliases, so the last one owns a name
        self.modified = True
        statements = []
        others = []
        for alias in node.names:
            if alias.name != PYRONAUT_BUILD_MODULE:
                others.append(alias)
                continue
            if others:
                statements.append(self._visit_runtime_import(ast.copy_location(ast.Import(names=others), node)))
                others = []
            if alias.asname is None and self._declares_global('pyronaut'):
                # the name the rewritten reads use is bound where pyronaut is: a class body or a function declaring
                # pyronaut global binds the module's, which the module's reads of pyronaut.build after it read; the
                # scope declares it once, at the top of its body (an import in each arm of an if binds it twice)
                self._declare_global_in_scope(self.build_runtime_name)
            elif (alias.asname is None and self._declares_nonlocal('pyronaut')
                  and self._binds_build_package_nonlocally()):
                # one declaring it nonlocal binds that of the function it reads pyronaut from, where that function
                # binds it too
                self._declare_nonlocal_in_scope(self.build_runtime_name)
            statements.extend(
                ast.copy_location(statement, node)
                for statement in ast.parse(pyronaut_build_module_runtime_code(alias.asname, self.build_runtime_name)).body
            )
        if others:
            statements.append(self._visit_runtime_import(ast.copy_location(ast.Import(names=others), node)))
        return statements

    def visit_Attribute(self, node: ast.Attribute):
        package = PYRONAUT_BUILD_MODULE.split('.')[0]
        if (isinstance(node.ctx, ast.Load) and PYRONAUT_BUILD_MODULE in self.build_modules
                and _dotted_name(node) == PYRONAUT_BUILD_MODULE
                and (not self._declares_nonlocal(package) or self._binds_build_package_nonlocally())):
            # @pyronaut.build.CompileStatic after an unaliased import: read through the name the import is bound to,
            # which is bound where pyronaut is: a scope reading pyronaut as a global it declares reads it as one too,
            # not as a function enclosing the scope binds it; one reading pyronaut as nonlocal reads it as the
            # function binding pyronaut binds it, where that function's import binds it (otherwise it keeps the read)
            if self._declares_global(package):
                self._declare_global_in_scope(self.build_runtime_name)
            elif self._declares_nonlocal(package):
                self._declare_nonlocal_in_scope(self.build_runtime_name)
            self.modified = True
            return ast.copy_location(ast.Name(id=self.build_runtime_name, ctx=ast.Load()), node)
        return super().visit_Attribute(node)

    def _visit_runtime_import(self, node: ast.Import):
        for alias in node.names:
            if self.facades is not None and self.facades.facade(alias.name) is not None:
                # import pyronaut.http as http -> @http.Get; import pyronaut.http -> @pyronaut.http.Get
                bound_name = alias.asname or alias.name
                self.facade_bindings[bound_name] = alias.name
                runtime_facade_annotation_names(self.facades, alias.name, bound_name, self.package_decorators)
                continue
            # import jakarta.inject as i -> @i.Singleton; import jakarta.inject -> @jakarta.inject.Singleton
            self._track_package_decorators(alias.asname or alias.name, self._to_java_import_module(alias.name))
        if not any(is_java_io_package(alias.name) for alias in node.names):
            return node
        self.modified = True
        names = [
            ast.alias(name=strip_java_io_prefix(alias.name), asname=alias.asname)
            if is_java_io_package(alias.name) else alias
            for alias in node.names
        ]
        return ast.copy_location(ast.Import(names=names), node)

    def _track_facade_import_from(self, node: ast.ImportFrom) -> bool:
        """
        Record what a from-import of a facade binds (``from pyronaut.http import Get``, ``from pyronaut import http``):
        its annotations are applied as decorators, its Java types are classes whose interfaces a class strips.
        Returns whether the statement imports from a facade, which keeps it as written.
        """
        if self.facades is None or node.level != 0:
            return False
        facade = self.facades.facade(node.module)
        if facade is not None:
            shadowed = self.names_bound_after_star_import.get(id(node), self.locally_bound_names)
            for alias in node.names:
                if alias.name == '*':
                    for member in facade.members.values():
                        if member.name not in shadowed:
                            self._track_runtime_facade_member(member.name, member)
                else:
                    member = facade.members.get(alias.name)
                    if member is not None:
                        self._track_runtime_facade_member(alias.asname or alias.name, member)
            return True
        for alias in node.names:
            full_name = f'{node.module}.{alias.name}'
            if alias.name != '*' and self.facades.facade(full_name) is not None:
                bound_name = alias.asname or alias.name
                self.facade_bindings[bound_name] = full_name
                runtime_facade_annotation_names(self.facades, full_name, bound_name, self.package_decorators)
        return False

    def _track_runtime_facade_member(self, variable_name: str, member):
        if member.kind == 'ANNOTATION':
            self.generated_decorators.add(variable_name)
        elif member.kind == 'MODULE':
            self.facade_bindings[variable_name] = member.binary_name
            runtime_facade_annotation_names(self.facades, member.binary_name, variable_name, self.package_decorators)
        elif member.kind in ('INTERFACE', 'CLASS', 'ENUM'):
            class_element = self.callback_get_class_element(member.binary_name)
            if class_element is not None and not _JavaTypes.isPythonClass(class_element):
                self._track_java_class(variable_name, class_element)
                self.java_runtime_names.add(variable_name)
                if class_element.isInterface():
                    self.imported_java_interface_names.add(variable_name)

    def _track_package_decorators(self, bound_name: str, java_module: str):
        """
        Record the annotation types of an imported package under the name the package is bound to: they are
        applied as attributes of that name, so an unrelated local decorator of the same simple name is not one.
        """
        names = self._package_annotation_names(java_module)
        if names:
            self.package_decorators.setdefault(bound_name, set()).update(names)

    def _package_annotation_names(self, java_module: str) -> set:
        return {
            str(class_element.getSimpleName())
            for class_element in self.callback_get_class_elements(java_module) or []
            if self._is_annotation_class(class_element)
        }

    def visit_AnnAssign(self, node: ast.AnnAssign):
        """
        Drop the marker value of a module attribute (``embedded_server: EmbeddedServer = Inject()``): the injection
        sets the attribute when the module's bean is created, and the module body would otherwise bind the marker
        over it. The statement keeps its annotation and its source position.
        """
        if (self.class_depth == 0 and self.function_depth == 0 and node.value is not None
                and isinstance(node.target, ast.Name) and self._is_annotation_marker(node.value)):
            node.value = None
            self.modified = True
        return self.generic_visit(node)

    def _is_annotation_marker(self, node) -> bool:
        """Whether a value calls annotations: ``Inject()``, ``inject.Named("a") & inject.Inject()``."""
        if isinstance(node, ast.BinOp) and isinstance(node.op, ast.BitAnd):
            return self._is_annotation_marker(node.left) and self._is_annotation_marker(node.right)
        return isinstance(node, ast.Call) and self._is_annotation_decorator(node.func)

    def _is_annotation_decorator(self, decorator) -> bool:
        if isinstance(decorator, ast.Attribute):
            qualifier = dotted_name(decorator.value)
            if qualifier in self.package_decorators:
                return decorator.attr in self.package_decorators[qualifier]
            # @Outer.Inner, a nested annotation of a generated decorator bound by name; never the attribute alone
            return isinstance(decorator.value, ast.Name) and decorator.value.id in self.generated_decorators
        return super()._is_annotation_decorator(decorator)

    def _normalize_decorator(self, decorator):
        # The runtime source keeps its keyword arguments as written: generated decorators accept them all.
        return self._normalize_bare_annotation_decorator(decorator)

    def visit_ClassDef(self, node: ast.ClassDef) -> ast.ClassDef:
        has_imported_interface_base = any(
            self._base_name(base) in self.imported_java_interface_names
            for base in node.bases
        )
        transformed = super().visit_ClassDef(node)
        if has_imported_interface_base:
            filtered = [
                class_keyword
                for class_keyword in transformed.keywords
                if class_keyword.arg != 'new_style'
            ]
            if len(filtered) != len(transformed.keywords):
                self.modified = True
            transformed.keywords = filtered
        return transformed

    def visit_Assign(self, node: ast.Assign):
        variable_name = self._java_type_assignment_name(node)
        if variable_name is not None:
            class_name = self._java_type_name(node.value)
            class_element = self.callback_get_class_element(class_name)
            if not class_element or not self._is_annotation_class(class_element):
                self.java_runtime_names.add(variable_name)
        elif isinstance(node.value, ast.Name) and node.value.id in self.generated_decorators:
            # Bean = Singleton: the alias is the same factory, a bare @Bean is @Bean()
            self.generated_decorators.update(target.id for target in node.targets if isinstance(target, ast.Name))
        return super().visit_Assign(node)

    def visit_Expr(self, node: ast.Expr):
        # a call the analysis proves is a build call is guarded as one it cannot tell is: pyronaut.build is one object
        # at run time, which a module may set a name of (pb.Dependency = callback), so what a build name holds is known
        # only as the call runs, as in Python
        proven = self._is_build_call(node)
        visited = self.generic_visit(node)
        call = visited.value
        if isinstance(call, ast.Call) and (proven or self._may_call_build(call.func)):
            # a callee that may be a build call: the call runs only where it is something else, its arguments evaluated
            # only then (they may name what exists only in the build), the callee evaluated once, as the call evaluates
            # it, before the arguments (a name read, an attribute path such as pb.Dependency walked), and no name bound
            # (PYRONAUT_BUILD_RUNTIME_MODULE). A guard is only ever a statement: no comprehension or lambda holds one
            self.modified = True
            return self._guarded_build_call(visited)
        return visited

    def _may_call_build(self, function) -> bool:
        """
        Whether a callee may be a build call at run time: a name a from-import of pyronaut.build binds to one, or a
        plain assignment binds to one (cb = pb.Dependency), or a build call read through a name an import of
        pyronaut.build binds (pb.Dependency, pyronaut.build.Dependency) or a plain assignment binds to one (m = pb).
        """
        return _may_reach_build_call(function, self.possible_build_calls, self.possible_build_roots)

    def _build_guard_helpers(self) -> tuple:
        """The names of the guard's helpers, hold and take (PYRONAUT_BUILD_GUARD_HELPERS)."""
        return f'{self.build_runtime_name}_build_hold', f'{self.build_runtime_name}_build_take'

    def _guarded_build_call(self, statement: ast.Expr) -> ast.If:
        """
        A statement calling a name that may hold a build call, run only where it holds none, on the call's line:
        ``if {hold}(configure): {take}()(arguments)``.
        """
        self.guards_build_calls = True
        hold, take = self._build_guard_helpers()
        call = statement.value
        held = ast.Call(func=ast.Name(id=hold, ctx=ast.Load()), args=[call.func], keywords=[])
        guard = ast.If(test=held, body=[statement], orelse=[])
        for part in (guard, held, held.func):
            ast.copy_location(part, statement)
        taken = ast.Call(func=ast.Name(id=take, ctx=ast.Load()), args=[], keywords=[])
        for part in (taken, taken.func):
            ast.copy_location(part, call.func)
        call.func = taken
        return guard

    def _java_type_assignment_name(self, node: ast.Assign) -> str | None:
        if len(node.targets) != 1 or not isinstance(node.targets[0], ast.Name):
            return None
        if self._java_type_name(node.value):
            return node.targets[0].id
        return None

    def _has_java_annotations(self, node: ast.Module) -> bool:
        for child in ast.walk(node):
            annotations = []
            if isinstance(child, ast.arg) and child.annotation is not None:
                annotations.append(child.annotation)
            elif isinstance(child, (ast.FunctionDef, ast.AsyncFunctionDef)) and child.returns is not None:
                annotations.append(child.returns)
            elif isinstance(child, ast.AnnAssign):
                annotations.append(child.annotation)

            for annotation in annotations:
                for annotation_node in ast.walk(annotation):
                    if isinstance(annotation_node, ast.Name) and (
                            annotation_node.id in self.java_runtime_names or annotation_node.id in self.facade_bindings):
                        return True
        return False
