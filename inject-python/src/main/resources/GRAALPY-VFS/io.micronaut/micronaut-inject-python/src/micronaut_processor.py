import ast
import builtins
import enum
import keyword
import sys
import os
import re
import types
import java
from collections import OrderedDict

from micronaut_facades import SCOPE_NODES, _bound_by, matches_every_subject, scope_bindings

PYTHON_KEYWORD_METHOD_ALIASES = {
    f"{name}_": name
    for name in keyword.kwlist
}

def normalize_python_keyword_alias(name):
    if isinstance(name, str) and name.endswith("_") and keyword.iskeyword(name[:-1]):
        return name[:-1]
    return name

JavaClassDef = java.type("io.micronaut.python.processing.model.ClassDef")
JavaFuncDef = java.type("io.micronaut.python.processing.model.FunctionDef")
JavaAttributeDef = java.type("io.micronaut.python.processing.model.AttributeDef")
PropertyDef = java.type("io.micronaut.python.processing.model.PropertyDef")
DecoratorDef = java.type("io.micronaut.python.processing.model.DecoratorDef")
ArgumentsDef = java.type("io.micronaut.python.processing.model.ArgumentsDef")
ArgumentDef = java.type("io.micronaut.python.processing.model.ArgumentDef")
DefaultFactoryDef = java.type("io.micronaut.python.processing.model.DefaultFactoryDef")
UnevaluatedDefaultDef = java.type("io.micronaut.python.processing.model.UnevaluatedDefaultDef")
ExcludedFromInitDef = java.type("io.micronaut.python.processing.model.ExcludedFromInitDef")
AssignedInInitDef = java.type("io.micronaut.python.processing.model.AssignedInInitDef")
ReturnDef = java.type("io.micronaut.python.processing.model.ReturnDef")
TypeRef = java.type("io.micronaut.python.processing.model.TypeRef")
ScriptDef = java.type("io.micronaut.python.processing.model.ScriptDef")
SourceSpan = java.type("io.micronaut.python.processing.model.SourceSpan")
PythonDiagnostic = java.type("io.micronaut.python.processing.diagnostic.PythonDiagnostic")
SuperArgumentDef = java.type("io.micronaut.python.processing.model.SuperArgumentDef")
_AnnotationTypes = java.type("io.micronaut.python.processing.util.PythonAnnotationTypes")
_JavaTypes = java.type("io.micronaut.python.processing.util.PythonJavaTypes")
ElementQuery = java.type("io.micronaut.inject.ast.ElementQuery")
TypeVar = java.type("io.micronaut.python.processing.model.TypeVar")


_JAVA_INT_MIN = -2 ** 31
_JAVA_INT_MAX = 2 ** 31 - 1

# CPython reports the columns of AST nodes as UTF-8 byte offsets, GraalPy as character offsets; the
# probe finds out which, so the spans always count characters. It runs on first use, not at import:
# a module imported from its bytecode cache must not need the compiler.
_ast_columns_are_bytes = None


def ast_columns_are_bytes():
    global _ast_columns_are_bytes
    if _ast_columns_are_bytes is None:
        _ast_columns_are_bytes = ast.parse('"\u00e9"; x\n').body[1].col_offset == 6
    return _ast_columns_are_bytes
# The Java types other than the default that a Python type can be declared to map to with Annotated, as in
# Annotated[datetime, Instant]: an aware datetime is an absolute instant, which LocalDateTime cannot hold.
# The runtime converts between each pair.
_DATETIME_JAVA_TYPES = frozenset((
    "java.time.LocalDateTime", "java.time.Instant", "java.time.OffsetDateTime", "java.time.ZonedDateTime",
))
ALTERNATIVE_JAVA_TYPES = {
    "datetime": _DATETIME_JAVA_TYPES,
    "datetime.datetime": _DATETIME_JAVA_TYPES,
}
# Marks the elements whose Java instant type stands for a Python datetime, so the generated code hands the
# value to Python as an aware datetime; a parameter declared with the Java type keeps the Java object
_PYTHON_DATETIME_ANNOTATION = "io.micronaut.context.python.annotation.PythonDateTime"


def _with_java_type(type_ref, java_type):
    """The type with its Python type (each non-None member of a union) replaced by the named Java type."""
    if type_ref.isUnion():
        members = [member if member.isNone() else _with_java_type(member, java_type)
                   for member in type_ref.typeArguments()]
        return TypeRef(type_ref.name(), members, type_ref.typeUseDecorators(), type_ref.nativeException())
    return TypeRef(java_type, type_ref.typeArguments(), type_ref.typeUseDecorators(), type_ref.nativeException())


class UnresolvedAnnotationMemberError(ValueError):
    """
    A decorator member value references a Java class member (Outer.NAME) that the class does not declare.
    """

# What ast.literal_eval raises for a node that is not a literal; anything else is a bug worth seeing.
_LITERAL_EVAL_ERRORS = (ValueError, TypeError, SyntaxError, MemoryError, RecursionError)

def literal_attribute_value(value_node):
    """
    Resolve an attribute initializer to a Python literal without executing user code.
    Non-literal initializers (calls, names, comprehensions) resolve to None; the source
    is compiled and run by GraalPy at runtime, never by the annotation processor.
    """
    try:
        return ast.literal_eval(value_node)
    except _LITERAL_EVAL_ERRORS:
        return None

def extract_decorator_name(node):
    """
    Extract the decorator name from an AST decorator node.
    Returns the decorator name as a string, or None if not extractable.
    """
    if isinstance(node, ast.Name):
        return node.id
    elif isinstance(node, ast.Attribute):
        # Handle qualified names like module.Decorator
        names = []
        current = node
        while isinstance(current, ast.Attribute):
            names.insert(0, current.attr)
            current = current.value
        if isinstance(current, ast.Name):
            names.insert(0, current.id)
        return '.'.join(names)
    elif isinstance(node, ast.Call):
        # For decorator calls like @decorator(args), extract the function name
        return extract_decorator_name(node.func)
    return None

def is_abstract_method(funcdef):
    """
    Returns True if the ast.FunctionDef has an @abstractmethod decorator.
    """
    for dec in funcdef.decorator_list:
        if extract_decorator_name(dec) == "abstractmethod":
            return True
    return False

def is_placeholder_method(funcdef):
    """
    Returns True if the function body is only a declaration placeholder: the ``...`` literal,
    optionally preceded by a docstring documenting the declared method.
    """
    body = funcdef.body
    if len(body) == 2 and _is_docstring_statement(body[0]):
        body = body[1:]
    if len(body) == 1:
        stmt = body[0]
        if isinstance(stmt, ast.Expr):
            value = stmt.value
            if isinstance(value, ast.Constant) and value.value is Ellipsis:
                return True
            if isinstance(value, ast.Ellipsis):
                return True
    return False

def _is_docstring_statement(stmt):
    return (
        isinstance(stmt, ast.Expr)
        and isinstance(stmt.value, ast.Constant)
        and isinstance(stmt.value.value, str)
    )

def has_return_value(funcdef):
    """
    Returns True if the function body contains a return statement with a value.
    Bare `return` and `return None` keep the method void for Java/JUnit callers.
    """
    class ReturnValueVisitor(ast.NodeVisitor):
        def __init__(self):
            self.found = False

        def visit_Return(self, node):
            value = node.value
            if (
                value is not None
                and not (isinstance(value, ast.Constant) and value.value is None)
                and not (isinstance(value, ast.NameConstant) and value.value is None)
            ):
                self.found = True

        def visit_FunctionDef(self, node):
            return

        def visit_AsyncFunctionDef(self, node):
            return

        def visit_ClassDef(self, node):
            return

    visitor = ReturnValueVisitor()
    for stmt in funcdef.body:
        visitor.visit(stmt)
        if visitor.found:
            return True
    return False

def has_yield(funcdef):
    """
    Returns True if the function body contains a yield expression of its own, which makes the
    function a generator: an ``async def`` with a yield is an async generator, bridged as a Publisher.
    """
    class YieldVisitor(ast.NodeVisitor):
        def __init__(self):
            self.found = False

        def visit_Yield(self, node):
            self.found = True

        def visit_YieldFrom(self, node):
            self.found = True

        def visit_FunctionDef(self, node):
            return

        def visit_AsyncFunctionDef(self, node):
            return

        def visit_Lambda(self, node):
            return

        def visit_ClassDef(self, node):
            return

    visitor = YieldVisitor()
    for stmt in funcdef.body:
        visitor.visit(stmt)
        if visitor.found:
            return True
    return False

def is_static_method(func_node):
    """
    Check if a function node represents a static method (has @staticmethod or @classmethod decorator).
    """
    for decorator in func_node.decorator_list:
        if isinstance(decorator, ast.Name):
            if decorator.id in ("staticmethod", "classmethod"):
                return True
        elif isinstance(decorator, ast.Attribute):
            if decorator.attr in ("staticmethod", "classmethod"):
                return True
    return False

def is_protocol_type_name(type_name):
    """
    Returns True if the type name references typing.Protocol.
    """
    return type_name in ("typing.Protocol", "typing_extensions.Protocol", "Protocol")

def is_abc_type_name(type_name):
    """
    Returns True if the type name references abc.ABC.
    """
    return type_name in ("abc.ABC", "ABC")


def _cleandoc(doc):
    """
    ``inspect.cleandoc``: the common indentation of the lines after the first removed, the first line
    stripped, the blank lines at both ends dropped. Its own copy: importing ``inspect`` costs every
    fresh context a fifth of a second, for this one function.
    """
    lines = doc.expandtabs().split("\n")
    margin = sys.maxsize
    for line in lines[1:]:
        content = len(line.lstrip(" "))
        if content:
            margin = min(margin, len(line) - content)
    if lines:
        lines[0] = lines[0].lstrip(" ")
    if margin < sys.maxsize:
        for i in range(1, len(lines)):
            lines[i] = lines[i][margin:]
    while lines and not lines[-1]:
        lines.pop()
    while lines and not lines[0]:
        lines.pop(0)
    return "\n".join(lines)


class MicronautAstVisitor(ast.NodeVisitor):

    def __init__(self, callback, package_name="", file_name = "Script.py", visitor_context=None, source_root="",
                 source_path=None, source_text=None, type_checker=None, caches=None):
        self.callback = callback
        # the lookups shared by the modules of one compilation: the Java class elements of the compiled
        # Python classes the modules import, which every importing module would otherwise ask javac for
        self._caches = caches if caches is not None else {}
        # The type checker collecting the definitions of the compilation, or None when nothing is checked
        self.type_checker = type_checker
        self.package_name = package_name
        self.visitor_context = visitor_context
        self.source_root = source_root or ""
        # Where the definitions come from: the path of the source when it has one, else its name. The
        # source text is needed on a runtime whose AST counts UTF-8 bytes rather than characters (see _span).
        self.source_path = source_path or file_name or "Unknown"
        self._source_lines = re.split(r"\r\n|\r|\n", source_text) if source_text is not None else None
        if type_checker is not None:
            type_checker.begin_module(self.source_path, self)
        # maintain insertion order
        self.known_decorators = OrderedDict()
        self.known_decorator_functions = OrderedDict()
        self.annotation_type_target_decorators = set()
        self.python_annotation_decorators = set()
        self.current_class = None
        self.current_class_attributes = []
        # attribute name -> source of a default that is not a literal (an enum member, a call, a name)
        self.current_class_unevaluated_defaults = {}
        # names of the dataclass fields declared with field(init=False), which __init__ does not take
        self.current_class_non_init_fields = set()
        self.current_class_properties = {}  # Track properties being built: name -> PropertyDef
        self.last_attribute = None  # Track last processed attribute for docstring handling
        self.in_function = False  # Track if we're inside a function definition
        self.java_type_assignments = {}  # Track java.type() assignments: variable_name -> full_qualified_name
        self.java_keyword_method_aliases = {}  # Track keyword-safe aliases on Java type references
        self.type_vars = {}  # Track TypeVar assignments: variable_name -> TypeVar
        self.imported_types = {}  # Track imported types: simple_name -> full_qualified_name
        self.annotated_aliases = {}  # Module-level aliases of Annotated[...]: alias name -> the Annotated subscript
        self.imported_source_files = {}  # Track local Python imports: simple_name -> source file
        self.imported_source_modules = {}  # Track local Python module imports: bound name -> source file
        self.local_annotation_definition_cache = {}
        self.local_annotation_source_loading = set()
        self.local_classes = set()  # Track class names defined in this file
        self.local_constant_values = {}  # Track local class constants visible to annotation expressions
        self.module_node = None  # The module's AST once visited: how it binds its names, for the static compilation
        self.annotation_instance_assignments = {}  # Module-level names bound to an annotation call, to diagnose Annotated[..., NAME]
        self.diagnostics = []  # The problems found in the module, as located PythonDiagnostic values
        self.current_class_nested_types = {}  # Track nested classes visible in the current class body
        # Script handling
        self.current_script = None
        self.current_script_attributes = []
        self.current_script_functions = []
        self.current_script_function_candidates = []
        self.current_script_decorators = []
        self.script_name = file_name

    def _span(self, node):
        """
        The location of a node in the original source, or None for a node the transformer generated
        (marked _mn_generated) or a node without a position. Lines are one-based; columns are one-based
        character offsets, the end column exclusive.
        """
        if node is None or getattr(node, "_mn_generated", False):
            return None
        line = getattr(node, "lineno", None)
        if line is None:
            return None
        end_line = getattr(node, "end_lineno", None) or line
        column = self._char_column(line, getattr(node, "col_offset", 0))
        end_offset = getattr(node, "end_col_offset", None)
        end_column = self._char_column(end_line, end_offset) if end_offset is not None else column + 1
        return SourceSpan(self.source_path, line, column + 1, end_line, end_column + 1)

    def _char_column(self, line, column):
        """
        The character offset of an AST column: a byte offset on a runtime whose AST counts UTF-8 bytes,
        already a character offset otherwise.
        """
        if not column or not ast_columns_are_bytes() or self._source_lines is None or line < 1 or line > len(self._source_lines):
            return column or 0
        return len(self._source_lines[line - 1].encode("utf-8")[:column].decode("utf-8", "replace"))

    def _module_span(self):
        last = self._source_lines[-1] if self._source_lines else ""
        lines = len(self._source_lines) if self._source_lines else 1
        return SourceSpan(self.source_path, 1, 1, lines, len(last) + 1)

    def _resolve_top_level_import(self, module_name, imported_name):
        """
        Resolve absolute imports from source-root modules.
        Source-root files are represented in the synthetic "python" package,
        while source-root directories map to real packages.
        """
        if not self.source_root:
            return None

        module_path = module_name.replace(".", os.sep)
        package_dir = os.path.join(self.source_root, module_path)
        if os.path.isdir(package_dir):
            imported_module = os.path.join(package_dir, f"{imported_name}.py")
            if os.path.isfile(imported_module):
                return f"{module_name}.{imported_name}"
            return None

        module_file = os.path.join(self.source_root, f"{module_path}.py")
        if os.path.isfile(module_file):
            package_name = module_name.rsplit(".", 1)[0] if "." in module_name else "python"
            return f"{package_name}.{imported_name}"

        return None

    def _resolve_compiled_python_class(self, module_name, imported_name):
        """
        Resolve an import of a Python class compiled by another source root (the main sources
        imported by the tests of a project) or into a library: its generated bridge class is on
        the compile class path, named after the package and the class. The import names either
        the package (a member the package exports) or the module defining the class.
        """
        if self.visitor_context is None or not module_name:
            return None
        cache = self._caches.setdefault("compiled", {})
        # the source root is part of the answer: a top-level module of another root may be a package of this one
        key = (self.source_root, module_name, imported_name)
        if key in cache:
            return cache[key]
        resolved = self._resolve_compiled_python_class_uncached(module_name, imported_name)
        cache[key] = resolved
        return resolved

    def _resolve_compiled_python_class_uncached(self, module_name, imported_name):
        candidates = [f"{module_name}.{imported_name}"]
        if "." in module_name:
            candidates.append(f"{module_name.rsplit('.', 1)[0]}.{imported_name}")
        elif not self._is_compiled_python_package(module_name):
            # the classes of a top-level module (from greeting_service import GreetingService) are
            # compiled into the synthetic "python" package; a package of that name is a package
            candidates.append(f"python.{imported_name}")
        for candidate in candidates:
            class_element = self.visitor_context.getClassElement(candidate).orElse(None)
            if class_element is not None:
                # a Java class of that name: the import is a Java import, not a compiled Python class
                # (asking javac for the package form of a Java import would search the class path in vain)
                return candidate if _JavaTypes.isPythonClass(class_element) else None
        return None

    def _is_compiled_python_package(self, name):
        """
        Whether a top-level name is a Python package: a directory of the source root being
        compiled, or a package of compiled Python classes on the compile class path.
        """
        if self.source_root and os.path.isdir(os.path.join(self.source_root, name)):
            return True
        return any(
            _JavaTypes.isPythonClass(class_element)
            for class_element in self.visitor_context.getClassElements(name, "*")
        )

    def _resolve_relative_import(self, level, module_name, imported_name):
        """
        Resolve relative imports from source-root modules.
        """
        parts = self.package_name.split('.') if self.package_name else []
        if level == 1:
            base_pkg = self.package_name
        else:
            up = level - 1
            base_pkg = '.'.join(parts[:max(0, len(parts) - up)])

        if module_name:
            absolute_module = f"{base_pkg}.{module_name}" if base_pkg else module_name
            local_import = self._resolve_top_level_import(absolute_module, imported_name)
            if local_import is not None:
                return local_import
            compiled_import = self._resolve_compiled_python_class(absolute_module, imported_name)
            if compiled_import is not None:
                return compiled_import
            return f"{absolute_module}.{imported_name}"

        return f"{base_pkg}.{imported_name}" if base_pkg else imported_name

    def _import_target(self, level, module_name, imported_name):
        """
        What ``from <module> import <name>`` binds the name to, as the warning of a dynamic decorator matches it: the
        dotted name it imports, a relative one resolved against the package of the module. The name of an annotation
        declared in Python leaves its module out, so where the module is a source of the project, what that module
        binds the name to when it has run decides (_module_export); a name it does not bind is not known (``None``).
        """
        if level > 0:
            target = self._resolve_relative_import(level, module_name, imported_name)
        else:
            target = f"{module_name}.{imported_name}"
        source_file = self._source_file_for_import(level, module_name)
        if source_file is None:
            return target
        exported = self._module_export(source_file, imported_name)
        return None if exported is _NOT_BOUND else exported

    def _module_export(self, source_file, name):
        """
        What a module of the project's sources binds ``name`` to once it has run, as the warning of a dynamic
        decorator matches it, or ``_NOT_BOUND`` where it binds nothing to it. Each module and name is read once for
        the compilation, and a cycle of imports back to one being read finds nothing known (``None``).
        """
        cache = self._caches.setdefault("module_exports", {})
        key = (os.path.realpath(source_file), name)
        if key in cache:
            return cache[key]
        cache[key] = None
        cache[key] = exported = self._read_module_export(source_file, name)
        return exported

    def _read_module_export(self, source_file, name):
        """
        Reads a module's statements in order, the last binding of ``name`` winning: a def or class the module
        defines, what an import gives it, a star import of a module of the project as that module exports it, and
        any other value as not an annotation (``None``). A block that may or may not run, and a star import of a
        module outside the project, leave the name unknown if they may bind it; a block only type checkers read
        binds nothing. A def is an annotation only where the compiler reads the module as declaring one by the
        name and the module defines nothing else by it. A name a function, or a class body in a function or in
        another class, declares ``global`` and binds is not known: it may run before the module's importers read it.
        The body of a class the module's statements define runs with them, and binds the name there.
        """
        try:
            tree = _parsed_module_ast(self, source_file)
        except (OSError, SyntaxError, ValueError):
            return None
        module = self._source_module_visitor(source_file)
        guard = _type_checking_guard(tree)
        if _rebound_by_functions(tree, name, guard):
            return None
        value = _NOT_BOUND
        definitions = 0
        unset = object()
        scope_guards = []

        def class_value(cls):
            """
            What the body of a class binds the name to with ``global``, its statements read in order: what an import of
            its own gives it, and anything else that binds it, an assignment expression in an annotation among them,
            as not an annotation (``None``); ``unset`` where it does not bind the name. A private name the body
            writes is the class's (``_mangled``). The guards of the module's functions are read once, for the first
            class.
            """
            if not scope_guards:
                scope_guards.append((_guard_in_functions(tree, guard), _flag_tests_kept(tree) == (True, True)))
            scope_guard, own_imports = scope_guards[0]
            if not _binds_global(cls, name, scope_guard, own_imports, cls.name):
                return unset
            body_guard = _guard_of_own_import(cls, scope_guard) if own_imports else scope_guard
            bound_value = None
            for own in cls.body:
                if isinstance(own, (ast.Import, ast.ImportFrom)):
                    for alias in own.names:
                        # the module it imports, unless it is dotted, and the name it imports are mangled too
                        if isinstance(own, ast.Import):
                            if _mangled(alias.asname or alias.name.split('.')[0], cls.name) == name:
                                bound_value = _imported(own, ast.alias(name=_mangled(alias.name, cls.name),
                                                                       asname=alias.asname))
                        elif alias.name == '*' or _mangled(alias.asname or alias.name, cls.name) == name:
                            bound_value = None if alias.name == '*' else module._import_target(
                                own.level, own.module and _mangled(own.module, cls.name), _mangled(alias.name, cls.name))
                else:
                    written = {_mangled(written_name, cls.name) for written_name
                               in _module_scope_names([own], body_guard) | _annotation_targets([own], body_guard)}
                    if name in written or "*" in written:
                        bound_value = None
            return bound_value

        for statement in _statements_that_run(tree.body, guard):
            # a class in a block of the statement may or may not run, and leaves the name unknown if it may set it to
            # something else
            for nested in _module_scope_nodes([statement], guard):
                if isinstance(nested, ast.ClassDef) and nested is not statement:
                    bound_value = class_value(nested)
                    if bound_value is not unset and bound_value != value:
                        value = None
            if isinstance(statement, (ast.FunctionDef, ast.AsyncFunctionDef, ast.ClassDef)):
                # its decorators, defaults, bases and annotations run first, and an assignment expression among them
                # binds here
                if any(name in _assignment_expression_targets(expression)
                       for expression in _enclosing_expressions(statement)) or name in _annotation_targets([statement]):
                    value = None
                # then the body of a class, which may set the name with global
                if isinstance(statement, ast.ClassDef):
                    bound_value = class_value(statement)
                    if bound_value is not unset:
                        value = bound_value
                if statement.name == name:
                    value = _OUTER
                    definitions += 1
            elif isinstance(statement, ast.Import):
                for alias in statement.names:
                    if (alias.asname or alias.name.split('.')[0]) == name:
                        value = _imported(statement, alias)
            elif isinstance(statement, ast.ImportFrom):
                for alias in statement.names:
                    if alias.name == '*':
                        value = module._star_import_export(statement, name, value)
                    elif (alias.asname or alias.name) == name:
                        value = module._import_target(statement.level, statement.module, alias.name)
            else:
                bound = {}
                _bound_names([statement], bound, module=True, type_checking=guard)
                # and the annotations of the defs of a block, which run where they are defined, and those of the
                # module's variables, which run even where no value is assigned, as does the target of one that is
                # not a plain name
                if name in _annotation_targets([statement], guard) or any(
                        isinstance(node, ast.AnnAssign) and (
                            name in _annotation_assignment_expression_targets(node)
                            or not isinstance(node.target, ast.Name)
                            and name in _target_assignment_expression_targets(node.target))
                        for node in _module_scope_nodes([statement], guard)):
                    bound[name] = True
                # an annotation alone records the name without a value: it binds nothing; a star import in a block
                # that may or may not run binds what the module it imports exports by the name, if it may be other
                # than what the name was
                starred = (module._star_import_export(star, name, _NOT_BOUND) for star in _star_imports(statement, guard))
                if bound.get(name) or any(exported is not _NOT_BOUND and exported != value for exported in starred):
                    deleted = isinstance(statement, ast.Delete)
                    value = _NOT_BOUND if deleted else None
        if value is not _OUTER:
            return value
        if definitions != 1:
            return None
        package_name = module.package_name or "python"
        return local_annotation_decorators(self, source_file, f"{package_name}.{name}").get(name)

    def _star_import_export(self, statement, name, value):
        """
        What ``from <module> import *`` leaves ``name`` bound to, ``value`` before it: what a module of the project
        exports by the name, if it exports it, what typing exports, whose names are known (``_typing_star_names``),
        and for any other module, not known (``None``).
        """
        star_file = self._source_file_for_import(statement.level, statement.module)
        if star_file is None and statement.level == 0 and _typing_star_names(statement.module) is not None:
            # typing binds what it lists, none of them an annotation, and leaves any other name as it was
            return None if name in _typing_star_names(statement.module) else value
        if star_file is None:
            return None
        try:
            star_visitor = self._source_module_visitor(star_file)
            exported_names = _declared_all(_parsed_module_ast(self, star_file),
                                           lambda inner: star_visitor._star_binds_all(inner, frozenset([star_file])))
        except (OSError, SyntaxError, ValueError):
            return None
        if exported_names is _UNKNOWN_ALL:
            return None
        # without __all__ a star import binds the names that do not start with an underscore
        if name not in exported_names if exported_names is not None else name.startswith('_'):
            return value
        exported = self._module_export(star_file, name)
        return value if exported is _NOT_BOUND else exported

    def _star_binds_all(self, statement, visiting):
        """
        Whether ``from <module> import *`` in this module may bind ``__all__``: unless a module of the project shows
        it does not, by listing names without it or by listing none, as a star import then binds only names that do
        not start with an underscore, or the module is typing, whose names are known (``_typing_star_names``). ``visiting`` are the modules whose star imports are being read.
        """
        star_file = self._source_file_for_import(statement.level, statement.module)
        if star_file is None and statement.level == 0 and _typing_star_names(statement.module) is not None:
            # typing, whose names the processor knows
            return "__all__" in _typing_star_names(statement.module)
        if star_file is None or star_file in visiting:
            return True
        # a module is read once, as Python imports it once: an answer given within a cycle is the cautious one
        cache = self._caches.setdefault("star_binds_all", {})
        if star_file not in cache:
            try:
                star_visitor = self._source_module_visitor(star_file)
                exported = _declared_all(_parsed_module_ast(self, star_file),
                                         lambda inner: star_visitor._star_binds_all(inner, visiting | {star_file}))
                cache[star_file] = exported is _UNKNOWN_ALL or exported is not None and "__all__" in exported
            except (OSError, SyntaxError, ValueError):
                cache[star_file] = True
        return cache[star_file]

    def _source_module_visitor(self, source_file):
        """A visitor of a module of the project's sources, for resolving the imports of that module."""
        relative = os.path.relpath(os.path.realpath(source_file), os.path.realpath(self.source_root))
        parts = os.path.splitext(relative)[0].split(os.sep)
        package_name = ".".join(parts[:-1])

        class NoOpCallback:
            def apply(self, ignored):
                return None

        return MicronautAstVisitor(NoOpCallback(), package_name, os.path.basename(source_file), self.visitor_context,
                                   self.source_root, caches=self._caches)

    def _track_imported_source_module(self, binding, source_file):
        # only an import of the module itself binds a name module-level calls see: import pathlib as defs inside a
        # function binds a local of that function, and leaves the module's defs as it was
        if self.in_function or self.current_class is not None:
            return
        if source_file is None:
            self.imported_source_modules.pop(binding, None)
        else:
            self.imported_source_modules[binding] = source_file

    def _source_file_for_import(self, level, module_name):
        if not self.source_root:
            return None

        if level > 0:
            parts = self.package_name.split('.') if self.package_name else []
            up = max(0, level - 1)
            module_parts = parts[:max(0, len(parts) - up)]
            if module_name:
                module_parts.extend(module_name.split('.'))
        else:
            if not module_name:
                return None
            module_parts = module_name.split('.')

        module_path = os.path.join(self.source_root, *module_parts)
        module_file = f"{module_path}.py"
        if os.path.isfile(module_file):
            return module_file

        package_init = os.path.join(module_path, "__init__.py")
        if os.path.isfile(package_init):
            return package_init
        return None

    def _find_module_literal_constant(self, tree, imported_name):
        for statement in tree.body:
            value_node = None
            targets = []
            if isinstance(statement, ast.Assign):
                value_node = statement.value
                targets = statement.targets
            elif isinstance(statement, ast.AnnAssign):
                value_node = statement.value
                targets = [statement.target]
            if value_node is None:
                continue

            for target in targets:
                if isinstance(target, ast.Name) and target.id == imported_name:
                    return self._literal_constant_value(value_node)
        return False, None

    def _track_imported_constant_assignment(self, exposed_name, level, module_name, imported_name):
        module_file = self._source_file_for_import(level, module_name)
        if module_file is None:
            return

        try:
            tree = _parsed_module_ast(self, module_file)
        except (OSError, SyntaxError, ValueError):
            return

        resolved, value = self._find_module_literal_constant(tree, imported_name)
        if resolved:
            self.local_constant_values[exposed_name] = value

    def visit(self, node: ast.AST) -> ast.AST:
        match node:
            case ast.ClassDef():
                if self.in_function:
                    return node
                return self._visit_class_def(node)
            case ast.FunctionDef() | ast.AsyncFunctionDef():
                # Track function nesting to avoid processing nested functions as micronaut decorators
                was_in_function = self.in_function
                self.in_function = True
                try:
                    is_async = isinstance(node, ast.AsyncFunctionDef)
                    # Handle property decorators (a function defined inside a method is not a member)
                    if self.current_class is not None and not was_in_function:
                        property_info = self._parse_property_decorators(node)
                        if property_info:
                            if is_async:
                                raise ValueError(f"Async property [{node.name}] is not supported")
                            property_name, property_type = property_info
                            self._handle_property_function(property_name, property_type, node)
                            return node

                    # Only check for micronaut decorators on top-level functions (not nested)
                    if self.current_class is None and not was_in_function and is_micronaut_decorator(node, self):
                        arg_dict = extract_arg_defaults(node, self)
                        member_decorators = extract_arg_decorators(self, node)
                        member_types = extract_arg_types(self, node)
                        # Filter out micronaut_annotation decorators as they are internal helpers
                        stereotypes = [
                            dec
                            for d in node.decorator_list
                            if not is_micronaut_annotation_decorator(d)
                            and (dec := decorator_to_function(self, d)) is not None
                        ]
                        annotation_name = qualify_local_annotation_name(
                            self,
                            get_micronaut_annotation_value('name', node)
                        )
                        is_python_defined_annotation_decorator = annotation_name is None
                        repeated_name = qualify_local_annotation_name(
                            self,
                            get_micronaut_annotation_value('repeated', node)
                        )
                        annotation_type_target = bool(get_micronaut_annotation_value('annotationTypeTarget', node))

                        # For decorators defined with Micronaut annotations like @Around, use package naming
                        if annotation_name is None:
                            annotation_name = f"{self.package_name}.{node.name}" if self.package_name else node.name

                        # Track the annotation name for type resolution
                        if annotation_name:
                            self.java_type_assignments[node.name] = annotation_name
                            if is_python_defined_annotation_decorator:
                                self.python_annotation_decorators.add(annotation_name)
                                self.python_annotation_decorators.add(node.name)
                            if annotation_type_target:
                                self.annotation_type_target_decorators.add(annotation_name)
                                self.annotation_type_target_decorators.add(node.name)

                        decorator_def = DecoratorDef(node.name, annotation_name, repeated_name, arg_dict, stereotypes, member_decorators, member_types).withSpan(self._span(node))
                        self.known_decorators[node.name] = decorator_def
                        self.callback.apply(decorator_def)
                        return node
                    else:
                        decorators = [
                            dec
                            for d in node.decorator_list
                            if (dec := decorator_to_function(self, d)) is not None
                        ]

                        # Parse function arguments and return type
                        arguments = self.parse_function_arguments(node)
                        return_type = self.parse_function_return_type(node)
                        # Extract function type parameters
                        func_type_params = self._parse_function_type_params(node)
                        # Extract function docstring
                        func_doc = self._extract_docstring(node)

                        is_placeholder = is_placeholder_method(node)
                        # A placeholder body declares an abstract method only where Python itself would not
                        # instantiate the class: an ABC or a Protocol. Whether an introduction type makes it
                        # abstract too is decided by the Java element model, which knows the class stereotypes.
                        is_abstract = (
                            is_abstract_method(node) or
                            self._current_class_is_protocol() or
                            (is_placeholder and self._current_class_is_abc())
                        )
                        is_static = is_static_method(node)

                        # only an async generator changes the bridge (a Publisher); a plain generator keeps its declared type
                        is_generator = is_async and has_yield(node)
                        func_def = JavaFuncDef(node.name, arguments, decorators, return_type, "", func_type_params, func_doc, is_abstract, is_static, is_async, has_return_value(node), is_placeholder, is_generator).withSpan(self._span(node))
                        if self.current_class is not None and not was_in_function:
                            if node.name == "__init__":
                                if is_async:
                                    raise ValueError("Async constructors are not supported")
                                self._handle_constructor_instance_attributes(node, arguments)
                                super_arguments = self._constructor_super_arguments(node, arguments)
                                if super_arguments is not None:
                                    func_def = func_def.withSuperArguments(super_arguments)
                                # Set as constructor
                                self.current_class = self.current_class.withConstructor(func_def)
                            else:
                                self.current_class = self.current_class.withFunction(func_def)
                        elif self.current_class is None and not was_in_function and node.name != 'micronaut_annotation':
                            if self.type_checker is not None:
                                self.type_checker.add_function(self.source_path, func_def, node)
                            if self._is_script_function(node):
                                self._handle_script_function(func_def)
                            else:
                                self.current_script_function_candidates.append(func_def)
                        return super().visit(node)
                finally:
                    self.in_function = was_in_function
            case ast.Assign():
                # Track java.type() assignments first
                self._track_java_type_assignments(node)
                self._track_type_var_assignment(node)
                self._track_local_constant_assignment(node)
                # Handle class attribute assignments (only at class body level, not inside methods)
                if self.current_class is not None and not self.in_function:
                    self._handle_assign(node)
                # Handle script attribute assignments
                elif self.current_class is None and self._is_script_assignment(node):
                    self._handle_script_assign(node)
                return node
            case ast.AnnAssign():
                self._track_local_constant_assignment(node)
                # Handle annotated assignments (type hints) only at class body level, not inside methods
                if self.current_class is not None and not self.in_function:
                    self._handle_ann_assign(node)
                # Handle script attribute assignments
                elif self.current_class is None and self._is_script_assignment(node):
                    self._handle_script_ann_assign(node)
                return node
            case ast.ImportFrom():
                # from annotations import defaults as defs binds a module of the application: its decorators are called
                # through the name it is bound to. Any other binding replaces the module the name may have held.
                for alias in node.names:
                    submodule = ".".join(part for part in (node.module, alias.name) if part)
                    self._track_imported_source_module(alias.asname or alias.name,
                                                       self._source_file_for_import(node.level, submodule))
                # Track imported types for name resolution
                if node.module:
                    for alias in node.names:
                        # Handle relative imports
                        is_relative = node.level > 0
                        level = node.level
                        base_pkg = node.module

                        if is_relative:
                            full_name = self._resolve_relative_import(level, node.module, alias.name)
                        else:
                            local_import = self._resolve_top_level_import(node.module, alias.name)
                            if local_import is None:
                                local_import = self._resolve_compiled_python_class(node.module, alias.name)
                            if local_import is not None:
                                full_name = local_import
                            else:
                                # Absolute import: map Python import modules to Java packages
                                # Micronaut packages (micronaut.*) need 'io.' prefix added back
                                # Other packages (jakarta.*, user packages) keep their names
                                base_pkg = self._to_java_import_module(base_pkg)
                                if not node.module.startswith('io.') and base_pkg.startswith('micronaut.'):
                                    base_pkg = f"io.{base_pkg}"
                                if base_pkg.split('.')[-1] == alias.name:
                                    full_name = base_pkg
                                else:
                                    full_name = f"{base_pkg}.{alias.name}"

                        if alias.asname:
                            self.imported_types[alias.asname] = full_name
                            self._track_java_keyword_method_aliases(alias.asname, full_name)
                            self._track_imported_constant_assignment(alias.asname, node.level, node.module, alias.name)
                            source_file = self._source_file_for_import(node.level, node.module)
                            if source_file is not None:
                                self.imported_source_files[alias.asname] = source_file
                        else:
                            existing = self.imported_types.get(alias.name)
                            if existing is not None:
                                existing_nested_annotation_member = is_nested_annotation_member_import(self, existing)
                                new_nested_annotation_member = is_nested_annotation_member_import(self, full_name)
                                if new_nested_annotation_member and not existing_nested_annotation_member:
                                    continue
                                if existing_nested_annotation_member and not new_nested_annotation_member:
                                    pass
                                else:
                                    continue
                            if existing is None or full_name != f"{existing}.{alias.name}":
                                self.imported_types[alias.name] = full_name
                                self._track_java_keyword_method_aliases(alias.name, full_name)
                                self._track_imported_constant_assignment(alias.name, node.level, node.module, alias.name)
                                source_file = self._source_file_for_import(node.level, node.module)
                                if source_file is not None:
                                    self.imported_source_files[alias.name] = source_file

                return super().visit(node)
            case ast.Import():

                # Track imported modules/types for name resolution
                for alias in node.names:
                    mod_name = alias.name
                    # Normalize Micronaut packages to io.micronaut.*
                    mod_name = self._to_java_import_module(mod_name)
                    if not mod_name.startswith('io.') and mod_name.startswith('micronaut.'):
                        mod_name = f"io.{mod_name}"
                    if alias.asname:
                        self.imported_types[alias.asname] = mod_name
                    else:
                        # For 'import module', the module name becomes available
                        self.imported_types[alias.name] = mod_name
                    # a module of the application: its decorators are called through the name it is bound to. Any
                    # other module replaces the one the name may have held: import pathlib after
                    # import annotations.paths as pathlib.
                    self._track_imported_source_module(alias.asname or alias.name,
                                                       self._source_file_for_import(0, alias.name))
                    # Also expose the last segment of a dotted module for attribute-style usage:
                    # e.g., `import micronaut.context.annotation` allows `annotation.Executable`
                    if '.' in alias.name:
                        last_seg = alias.name.split('.')[-1]
                        self.imported_types[last_seg] = mod_name
                return super().visit(node)
            case ast.If():
                if self._is_type_checking_guard(node.test):
                    for statement in node.body:
                        if isinstance(statement, (ast.Import, ast.ImportFrom)):
                            self.visit(statement)
                else:
                    self._visit_guarded_bindings(node)
                return node
            case ast.Try() | ast.TryStar():
                self._visit_guarded_bindings(node)
                return node
            case ast.Expr():
                # Handle potential field docstrings - string literals that follow attribute assignments
                if self.current_class is not None and self.last_attribute is not None:
                    self._handle_field_docstring(node)
                elif self.current_class is None and not self.in_function:
                    self._handle_script_annotation(node)
                return node
            case ast.Module():
                # Process the module and create script element if we have script-level constructs
                self.current_class = None
                self.module_node = node
                self.annotated_aliases.update(self._collect_annotated_aliases(node.body))
                self.local_classes.update(
                    stmt.name for stmt in node.body if isinstance(stmt, ast.ClassDef)
                )
                result = super().visit(node)
                self._report_dynamic_decorators(node)
                if self.type_checker is not None:
                    self.type_checker.add_module(self.source_path, self.current_script_decorators)

                # A MicronautTest module owns all of its top-level functions. Other
                # scripts retain the existing decorated-function-only behavior.
                micronaut_test_decorator = next(
                    (decorator for decorator in self.current_script_decorators
                     if decorator.annotationName() == "io.micronaut.test.extensions.junit5.annotation.MicronautTest"),
                    None
                )
                script_functions = list(self.current_script_functions)
                if micronaut_test_decorator is not None:
                    script_functions.extend(self.current_script_function_candidates)

                # Create script element if we have collected script attributes,
                # functions, or module-level annotations.
                if self.current_script_attributes or script_functions or self.current_script_decorators:
                    script_def = ScriptDef(
                        self.script_name,
                        self.package_name,
                        script_functions,
                        self.current_script_attributes,
                        None,
                        self.current_script_decorators
                    ).withSpan(self._module_span())
                    self.callback.apply(script_def)
                    if self.type_checker is not None:
                        self.type_checker.set_script(self.source_path, script_def)

                    # Reset script state
                    self.current_script = None
                    self.current_script_attributes = []
                    self.current_script_functions = []
                    self.current_script_function_candidates = []
                    self.current_script_decorators = []

                return result
            case _:
                return node

    def _visit_guarded_bindings(self, node):
        """
        Track the imports and java.type() aliases a module binds inside try/except or if blocks,
        such as an optional import guarded by ``except ImportError``. Only the bindings are
        recorded, so a name used later in an annotation member or a generic base resolves to the
        same qualified Java type as a module-level import.
        """
        if self.current_class is not None or self.in_function:
            return
        blocks = [getattr(node, 'body', []), getattr(node, 'orelse', []), getattr(node, 'finalbody', [])]
        blocks.extend(handler.body for handler in getattr(node, 'handlers', []))
        for block in blocks:
            for statement in block:
                if isinstance(statement, (ast.Import, ast.ImportFrom)):
                    self.visit(statement)
                elif isinstance(statement, ast.Assign):
                    self._track_java_type_assignments(statement)
                elif isinstance(statement, (ast.If, ast.Try, ast.TryStar)):
                    self._visit_guarded_bindings(statement)

    def _is_type_checking_guard(self, test_node):
        if isinstance(test_node, ast.Name):
            return test_node.id == "TYPE_CHECKING"
        if isinstance(test_node, ast.Attribute):
            return self._extract_type_name(test_node) in ("typing.TYPE_CHECKING", "TYPE_CHECKING")
        return False

    def _visit_class_def(self, node):
        parent_class = self.current_class
        class_name = node.name if parent_class is None else f"{parent_class.name()}${node.name}"

        if parent_class is None:
            self.local_classes.add(node.name)

        nested_types = {
            stmt.name: f"{self.package_name}.{class_name}${stmt.name}" if self.package_name else f"{class_name}${stmt.name}"
            for stmt in node.body
            if isinstance(stmt, ast.ClassDef)
        }

        previous_class = self.current_class
        previous_class_attributes = self.current_class_attributes
        previous_class_unevaluated_defaults = self.current_class_unevaluated_defaults
        previous_class_non_init_fields = self.current_class_non_init_fields
        previous_class_properties = self.current_class_properties
        previous_nested_types = self.current_class_nested_types
        previous_last_attribute = self.last_attribute

        try:
            self.current_class_nested_types = nested_types

            # Capture all decorator names, not just Micronaut annotations
            # This allows us to detect @dataclass and other non-Micronaut decorators
            decorators = []
            for d in node.decorator_list:
                if self._is_dataclass_decorator(d):
                    # Keep the marker spelling understood by the Java element model, including aliases;
                    # @dataclass(init=False) keeps its init member, which tells the class element that the
                    # class inherits its __init__
                    members = {"init": False} if self._is_no_init_dataclass_decorator(d) else {}
                    decorators.append(DecoratorDef("dataclass", "dataclasses.dataclass", None, members, []))
                    continue
                # First try to get it as a Micronaut decorator
                micronaut_decorator = decorator_to_function(self, d)
                if micronaut_decorator is not None:
                    decorators.append(micronaut_decorator)
                else:
                    # For non-Micronaut decorators, extract the name and create a simple DecoratorDef
                    decorator_name = extract_decorator_name(d)
                    if decorator_name:
                        # Create a DecoratorDef for non-Micronaut decorators
                        simple_decorator = DecoratorDef(decorator_name, decorator_name, None, {}, []).withSpan(self._span(d))
                        decorators.append(simple_decorator)

            # Extract base classes
            bases = []
            for base in node.bases:
                base_class_def = self._parse_base_class(base)
                if base_class_def:
                    bases.append(base_class_def)

            # Extract type parameters
            type_params = self._parse_type_params(node)

            # Extract class docstring
            class_doc = self._extract_docstring(node)
            frozen_dataclass = any(
                self._is_frozen_dataclass_decorator(dec)
                for dec in node.decorator_list
            )
            self.current_class = JavaClassDef(class_name, self.package_name, bases, decorators, type_params, [], [], [], None, frozen_dataclass, False, [], class_doc).withSpan(self._span(node))
            self.current_class_attributes = []
            self.current_class_unevaluated_defaults = {}
            self.current_class_non_init_fields = set()
            self.current_class_properties = {}
            self.last_attribute = None

            # Check if this is an enum class
            is_enum = self._is_enum_class(node)
            enum_values = []
            if is_enum:
                enum_values = self._extract_enum_values(node)

            try:
                result = super().visit(node)
            finally:
                # Check if this is a dataclass and generate constructor if needed
                # @dataclass(init=False) generates no __init__: the class inherits one, as in Python
                is_dataclass = any(self._is_dataclass_decorator(dec) and not self._is_no_init_dataclass_decorator(dec)
                                   for dec in node.decorator_list)

                if is_dataclass:
                    # Data's MappedEntity mapper supplies identity indexes; do not shadow it
                    # with the default introspection inferred for an ordinary dataclass.
                    decorators = list(self.current_class.decorators())
                    mapped_entity = "io.micronaut.data.annotation.MappedEntity"
                    if (any(self._has_stereotype(attr.decorators(), marker)
                            for attr in self.current_class_attributes
                            for marker in ("io.micronaut.data.annotation.Id", "io.micronaut.data.annotation.GeneratedValue"))
                            and not self._has_stereotype(decorators, mapped_entity)):
                        decorators.append(DecoratorDef("MappedEntity", mapped_entity, None, {}, []))
                    if not self._has_introspection(decorators) and not self._has_stereotype(decorators, mapped_entity):
                        decorators.append(DecoratorDef("Introspected", "io.micronaut.core.annotation.Introspected", None, {}, []))
                    current = self.current_class
                    self.current_class = JavaClassDef(current.name(), current.packageName(), current.bases(), decorators,
                        current.typeParams(), current.functions(), current.attributes(), current.properties(),
                        current.nestedClasses(), current.constructor(), current.frozenDataclass(), current.isEnum(),
                        current.values(), current.documentation())

                if is_dataclass and self.current_class.constructor() is None:
                    # Generate constructor from dataclass attributes
                    dataclass_args = []
                    for attr in self.current_class_attributes:
                        # Only annotated attributes are dataclass fields; an unannotated
                        # class attribute (typed from its literal) is a plain class variable
                        if not attr.isStatic() and attr.annotation() is not None and attr.typeName() and attr.typeName() != "None" \
                                and attr.name() not in self.current_class_non_init_fields:
                            # Create argument with same name as attribute
                            # a default factory is called by Python: it is not a value the generated code can reproduce
                            default_value = DefaultFactoryDef(attr.defaultFactoryName()) if attr.defaultFactoryName() is not None else attr.value()
                            unevaluated_default = self.current_class_unevaluated_defaults.get(attr.name())
                            if unevaluated_default is not None:
                                # Python evaluates it: the generated code cannot reproduce it, nor take it for None
                                default_value = UnevaluatedDefaultDef(unevaluated_default)
                            arg_def = ArgumentDef.of(
                                attr.name(),  # arg_name
                                attr.annotation() or "",  # annotation
                                attr.typeName(),  # type_annotation
                                default_value,  # default_value (may be None)
                                attr.hasDefaultValue(),  # default may be explicit None or an unevaluable expression
                                attr.decorators(),  # decorators
                                None  # param_doc
                            )
                            dataclass_args.append(arg_def)

                    if dataclass_args:
                        # Create constructor function def
                        arguments_def = ArgumentsDef.of(dataclass_args)
                        return_def = ReturnDef.none()
                        # The dataclass marker tells the class element that this __init__ was derived
                        # from the fields, so the fields of dataclass bases (declared in other modules)
                        # can be prepended when the class is resolved; an explicit __init__ keeps its
                        # own signature, as in Python.
                        dataclass_constructor = JavaFuncDef(
                            "__init__",  # name
                            arguments_def,  # arguments
                            [DecoratorDef("dataclass", "dataclass", None, {}, [])],  # decorators
                            return_def,  # return_type
                            "",  # type_comment
                            [],  # type_params
                            None,  # documentation
                            False,  # is_abstract
                            False,  # is_static
                            False  # has_return_value
                        )
                        self.current_class = self.current_class.withConstructor(dataclass_constructor)

                # Add collected attributes to the class before applying callback
                for attr in self.current_class_attributes:
                    self.current_class = self.current_class.withAttribute(attr)

                # Add collected properties to the class
                for property_def in self.current_class_properties.values():
                    self.current_class = self.current_class.withProperty(property_def)

                # Set enum information if applicable
                if is_enum:
                    self.current_class = self.current_class.withEnum(True, enum_values)

                completed_class = self.current_class
                self.callback.apply(completed_class)
                if self.type_checker is not None:
                    self.type_checker.add_class(self.source_path, completed_class, node)
                if previous_class is not None:
                    # Keep Python nesting in the AST model. Micronaut's bean definition writer
                    # discovers nested configuration readers through enclosed ClassElement
                    # queries, so the parent ClassDef must carry its direct nested classes
                    # instead of forcing later source-model code to infer them from "$" names.
                    previous_class = previous_class.withNestedClass(completed_class)
            return result
        finally:
            self.current_class = previous_class
            self.current_class_attributes = previous_class_attributes
            self.current_class_unevaluated_defaults = previous_class_unevaluated_defaults
            self.current_class_non_init_fields = previous_class_non_init_fields
            self.current_class_properties = previous_class_properties
            self.current_class_nested_types = previous_nested_types
            self.last_attribute = previous_last_attribute

    def _has_introspection(self, decorators):
        return self._has_stereotype(decorators, "io.micronaut.core.annotation.Introspected")

    def _has_stereotype(self, decorators, annotation_name):
        for decorator in decorators:
            if (decorator.annotationName() == annotation_name
                    or self._has_stereotype(decorator.stereotypes(), annotation_name)):
                return True
            annotation_type = _java_class_element(self.visitor_context, decorator.annotationName())
            if annotation_type is not None and annotation_type.getAnnotationMetadata().hasStereotype(annotation_name):
                return True
        return False

    def _is_dataclass_decorator(self, decorator):
        target = decorator.func if isinstance(decorator, ast.Call) else decorator
        return self._resolved_callable_name(target) == "dataclasses.dataclass"

    def _is_no_init_dataclass_decorator(self, decorator):
        """
        Whether a decorator is @dataclass(init=False), which generates no __init__.
        """
        if not isinstance(decorator, ast.Call) or not self._is_dataclass_decorator(decorator):
            return False
        for keyword in decorator.keywords:
            if keyword.arg == "init" and isinstance(keyword.value, ast.Constant):
                return keyword.value.value is False
        return False

    def _is_frozen_dataclass_decorator(self, decorator):
        if not isinstance(decorator, ast.Call) or not self._is_dataclass_decorator(decorator):
            return False
        for keyword in decorator.keywords:
            if keyword.arg == "frozen" and isinstance(keyword.value, ast.Constant):
                return keyword.value.value is True
        return False

    def _handle_assign(self, node):
        """
        Handle ast.Assign nodes for class attributes.
        """
        # Only handle simple assignments to names (not complex expressions)
        if len(node.targets) == 1 and isinstance(node.targets[0], ast.Name):
            attr_name = node.targets[0].id
            # Skip special dunder attributes and private attributes
            if not attr_name.startswith('__') and not attr_name.startswith('_'):
                value = literal_attribute_value(node.value)

                # Determine if it's a class variable (static) or instance variable
                # For Micronaut properties, treat class attributes as instance fields
                is_static = False  # Regular Python attributes should be writable
                # No type annotation: the type of the assigned literal, otherwise object
                type_name = self._literal_type(node.value)

                self._track_current_class_constant(attr_name, node.value)
                attr_def = JavaAttributeDef(attr_name, None, type_name, value, True, [], None, is_static, None).withSpan(self._span(node))
                self.current_class_attributes.append(attr_def)

    def _handle_ann_assign(self, node):
        """
        Handle ast.AnnAssign nodes for annotated assignments.
        """
        if isinstance(node.target, ast.Name):
            attr_name = node.target.id
            # Skip special dunder attributes and private attributes
            if not attr_name.startswith('__') and not attr_name.startswith('_'):
                # Extract type annotation
                try:
                    annotation = ast.unparse(node.annotation)
                except AttributeError:
                    # Fallback for older Python versions
                    annotation = ast.dump(node.annotation)

                value = literal_attribute_value(node.value) if node.value else None

                # Check for typing.Annotated and extract decorators from metadata
                decorators = []
                type_name = annotation  # Default to full annotation

                if self._is_annotated_subscript(node.annotation):
                    parsed_annotation, parsed_decorators = self._parse_annotated_type(node.annotation)
                    if parsed_annotation:
                        type_name = parsed_annotation   # Use extracted type for typeName
                        decorators = parsed_decorators  # Add any decorators found

                        # Check if the parsed type annotation is nullable and add @Nullable decorator
                        if self._is_nullable_type_annotation(parsed_annotation):
                            nullable_decorator = DecoratorDef("Nullable", "jakarta.annotation.Nullable", None, {}, [])
                            decorators.append(nullable_decorator)
                else:
                    # Parse type into TypeRef structure
                    type_name = self._parse_type(node.annotation)

                    # For non-Annotated types, check if the type itself is nullable
                    if self._is_nullable_union_type(node.annotation):
                        nullable_decorator = DecoratorDef("Nullable", "jakarta.annotation.Nullable", None, {}, [])
                        decorators.append(nullable_decorator)

                # Only a top-level ClassVar is static; Annotated[ClassVar[T], ...] is a dataclass field.
                type_node = node.annotation
                if isinstance(type_node, ast.Constant) and isinstance(type_node.value, str):
                    type_node = self._parse_forward_reference_type(type_node.value)
                if isinstance(type_node, ast.Subscript):
                    type_node = type_node.value
                is_static = type_node is not None and self._extract_type_name(type_node) in ("typing.ClassVar", "typing_extensions.ClassVar")
                if is_static:
                    type_name = type_name.typeArguments()[0] if type_name.typeArguments() else TypeRef("object")

                if node.value:
                    self._track_current_class_constant(attr_name, node.value)
                has_default = node.value is not None
                default_factory_name = None
                if (any(d.annotationName() == "dataclasses.dataclass" for d in self.current_class.decorators())
                        and isinstance(node.value, ast.Call)
                        and self._resolved_callable_name(node.value.func) == "dataclasses.field"):
                    keywords = {}
                    for keyword in node.value.keywords:
                        if keyword.arg is not None:
                            keywords[keyword.arg] = keyword.value
                        else:
                            for key, keyword_value in self._literal_dict_entries(keyword.value):
                                if isinstance(key, ast.Constant) and isinstance(key.value, str):
                                    keywords[key.value] = keyword_value
                                else:
                                    keywords[None] = keyword_value
                    default = keywords.get("default")
                    factory = keywords.get("default_factory")
                    has_default = default is not None or factory is not None or None in keywords
                    value = literal_attribute_value(default) if default is not None else None
                    default_factory_name = self._callable_name(factory) if factory is not None else None
                    init = keywords.get("init")
                    if isinstance(init, ast.Constant) and init.value is False:
                        self.current_class_non_init_fields.add(attr_name)
                        # the value of a field(...) call is not a literal: record that the field is not an __init__
                        # argument, which tells the class element that only Python initializes the field, whatever
                        # the signature of __init__ (generated or written by hand)
                        value = ExcludedFromInitDef(ast.unparse(node.value))
                    elif default is not None and not self._literal_constant_value(default)[0]:
                        self.current_class_unevaluated_defaults[attr_name] = ast.unparse(default)
                    elif factory is not None and default_factory_name is None:
                        # a factory the processor cannot name (a lambda): Python calls it
                        self.current_class_unevaluated_defaults[attr_name] = ast.unparse(factory)
                    elif None in keywords:
                        # **options the processor cannot read: Python applies what they declare
                        self.current_class_unevaluated_defaults[attr_name] = ast.unparse(node.value)
                elif has_default and not self._literal_constant_value(node.value)[0]:
                    self.current_class_unevaluated_defaults[attr_name] = ast.unparse(node.value)
                attr_def = JavaAttributeDef(attr_name, annotation, type_name, value, has_default, decorators, None, is_static, None, default_factory_name).withSpan(self._span(node))
                self.current_class_attributes.append(attr_def)
                self.last_attribute = attr_def

    def _literal_type(self, value_node):
        """
        The Python type of a literal initializer (CONNECTION_TIMEOUT = 25000 is an int) as a TypeRef;
        an initializer that is not a literal, or None, is typed object.
        """
        resolved, value = self._literal_constant_value(value_node)
        if not resolved or value is None:
            return TypeRef("object")
        if isinstance(value, bool):
            return TypeRef("bool")
        if isinstance(value, int):
            # an int is a Java int; a value the Java int cannot hold stays an object
            return TypeRef("int") if _JAVA_INT_MIN <= value <= _JAVA_INT_MAX else TypeRef("object")
        if isinstance(value, float):
            return TypeRef("float")
        if isinstance(value, str):
            return TypeRef("str")
        if isinstance(value, (bytes, bytearray)):
            return TypeRef("bytes")
        if isinstance(value, (list, tuple)):
            return TypeRef("list")
        if isinstance(value, dict):
            return TypeRef("dict")
        if isinstance(value, (set, frozenset)):
            return TypeRef("set")
        return TypeRef("object")

    def _literal_dict_entries(self, node):
        # Resolve literal **field_options without evaluating user expressions.
        if isinstance(node, (ast.Name, ast.Attribute)):
            value = convert_ast_value(node, self)
            if isinstance(value, dict):
                node = ast.parse(repr(value), mode="eval").body
        if not isinstance(node, ast.Dict):
            yield None, node
            return
        for key, value in zip(node.keys, node.values):
            if key is None:
                yield from self._literal_dict_entries(value)
            else:
                yield key, value

    def _resolved_callable_name(self, node):
        name = self._callable_name(node)
        return self._resolve_dotted_name(name.split(".")) if name else None

    def _callable_name(self, node):
        if isinstance(node, ast.Name):
            return node.id
        if isinstance(node, ast.Attribute):
            owner = self._callable_name(node.value)
            return f"{owner}.{node.attr}" if owner else node.attr
        return None

    def _literal_constant_value(self, value_node):
        try:
            return True, ast.literal_eval(value_node)
        except _LITERAL_EVAL_ERRORS:
            return False, None

    def _track_current_class_constant(self, attr_name, value_node):
        if self.current_class is None:
            return
        resolved, value = self._literal_constant_value(value_node)
        if not resolved:
            return
        class_name = self.current_class.name().replace("$", ".")
        self.local_constant_values[f"{class_name}.{attr_name}"] = value

    def _track_local_constant_assignment(self, node):
        if self.in_function:
            return
        targets = []
        value_node = None
        if isinstance(node, ast.Assign):
            targets = node.targets
            value_node = node.value
        elif isinstance(node, ast.AnnAssign):
            targets = [node.target]
            value_node = node.value
        if value_node is None:
            return

        self._track_annotation_instance_assignment(targets, value_node)

        resolved, value = self._literal_constant_value(value_node)
        if not resolved:
            return

        for target in targets:
            if isinstance(target, ast.Name):
                if self.current_class is None:
                    self.local_constant_values[target.id] = value
                continue
            if not isinstance(target, ast.Attribute):
                continue
            names = []
            current = target
            while isinstance(current, ast.Attribute):
                names.insert(0, current.attr)
                current = current.value
            if isinstance(current, ast.Name):
                names.insert(0, current.id)
            if names and names[0] in self.local_classes:
                self.local_constant_values[".".join(names)] = value

    def _track_annotation_instance_assignment(self, targets, value_node):
        """
        Remember a module-level name bound to an annotation call -- ``PASSWORD = Size(min=8, max=128)``.

        Such a name reads like ordinary de-duplication but cannot be used as ``Annotated[str, PASSWORD]``:
        the processor reads annotations from source and never evaluates the module, so the name resolves to
        nothing and the constraint would be dropped without a word. Recording it here lets
        ``_parse_annotated_metadata`` say so.

        Any other call -- ``STATE = Path(os.environ.get("STATE", "/tmp/state"))`` -- is runtime code the
        processor has no use for, and its arguments are not read: they need not be constants.
        """
        if self.current_class is not None or not isinstance(value_node, ast.Call):
            return
        callable_reference = extract_decorator_name(value_node.func)
        if callable_reference is None or not _resolves_to_annotation_type(self, callable_reference):
            return
        # The reference names an annotation, so convert the call as one: convert_ast_call_to_decorator looks only at
        # imported and known names, and would miss CustomSerde.Serializable(...) when only CustomSerde is imported.
        if decorator_to_function(self, value_node) is None:
            return
        for target in targets:
            if isinstance(target, ast.Name):
                self.annotation_instance_assignments[target.id] = ast.unparse(value_node)

    def _handle_field_docstring(self, node):
        """
        Handle ast.Expr nodes that might be field docstrings following attribute assignments.
        """
        if isinstance(node.value, ast.Constant):
            if isinstance(node.value.value, str):
                docstring = node.value.value
            else:
                return

            # If we have a last attribute and no documentation yet, set it
            if self.last_attribute is not None and self.last_attribute.documentation() is None:
                # Create a new attribute with documentation
                updated_attr = JavaAttributeDef(
                    self.last_attribute.name(),
                    self.last_attribute.annotation(),
                    self.last_attribute.typeName(),
                    self.last_attribute.value(),
                    self.last_attribute.hasDefaultValue(),
                    self.last_attribute.decorators(),
                    _cleandoc(docstring),
                    self.last_attribute.isStatic(),
                    None,
                    self.last_attribute.defaultFactoryName()
                )
                # Replace the last attribute in the list
                if self.current_class_attributes and self.current_class_attributes[-1] == self.last_attribute:
                    self.current_class_attributes[-1] = updated_attr
                # Update last_attribute reference
                self.last_attribute = updated_attr

    def _handle_constructor_instance_attributes(self, func_node, arguments):
        """
        Add simple self.x = parameter assignments from __init__ as readable attributes.
        """
        if self.current_class is None:
            return
        parameter_by_name = {arg.name(): arg for arg in arguments.arguments()}
        existing_attributes = {attr.name() for attr in self.current_class_attributes}
        existing_properties = set(self.current_class_properties.keys())
        for stmt in func_node.body:
            if not isinstance(stmt, ast.Assign) or len(stmt.targets) != 1:
                continue
            target = stmt.targets[0]
            if not (
                isinstance(target, ast.Attribute)
                and isinstance(target.value, ast.Name)
                and target.value.id == "self"
                and isinstance(stmt.value, ast.Name)
            ):
                continue
            attr_name = target.attr
            if attr_name.startswith("_") or attr_name in existing_attributes or attr_name in existing_properties:
                continue
            parameter = parameter_by_name.get(stmt.value.id)
            if parameter is None:
                continue
            if not self._is_constructor_readable_attribute_parameter(parameter):
                continue
            # Constructor-assigned instance attributes need to be part of the Python
            # source model so generated stubs expose host-readable bean properties.
            # Do not copy injection decorators like @Parameter to the attribute; the
            # constructor parameter remains the injection point. The value marks an attribute the class body does
            # not declare: it is not a dataclass field a dataclass subclass takes as an __init__ argument.
            attr_def = JavaAttributeDef(attr_name, parameter.annotation(), parameter.typeAnnotation(), AssignedInInitDef(stmt.value.id), False, [], parameter.documentation(), False, None).withSpan(self._span(stmt))
            self.current_class_attributes.append(attr_def)
            existing_attributes.add(attr_name)

    def _constructor_super_arguments(self, func_node, arguments):
        """
        The arguments of the super().__init__(...) call of a constructor, with what the
        processor can tell about them statically, or None when the constructor does not
        call the super constructor. A Python class extending a Java class needs them to
        pick the Java super constructor; a constructor calling super().__init__ in more
        than one way (on different branches) is recorded as conflicting, and a call that
        passes the constructor's own *args/**kwargs through records them as spread
        arguments: an error for a class extending a Java class, the fallback to the
        message constructor for a subclass of a Java exception.
        """
        calls = self._super_init_calls(func_node.body)
        if not calls:
            return None
        call = calls[0]
        for other in calls[1:]:
            if ast.unparse(other) != ast.unparse(call):
                return [SuperArgumentDef.conflicting(ast.unparse(call), ast.unparse(other))]
        parameter_names = {arg.name() for arg in arguments.arguments()}
        super_arguments = [
            self._super_argument(argument, parameter_names)
            for argument in call.args
        ]
        for keyword_argument in call.keywords:
            source = ast.unparse(keyword_argument)
            super_arguments.append(SuperArgumentDef.keyword(source, keyword_argument.arg or "**"))
        return super_arguments

    def _super_init_calls(self, statements):
        """
        The super().__init__(...) calls of a constructor body, in source order; nested
        functions, lambdas and classes have their own constructors and are not searched.
        """
        calls = []
        pending = list(statements)
        while pending:
            node = pending.pop(0)
            if isinstance(node, (ast.FunctionDef, ast.AsyncFunctionDef, ast.Lambda, ast.ClassDef)):
                continue
            if isinstance(node, ast.Expr) and isinstance(node.value, ast.Call):
                func = node.value.func
                if (
                    isinstance(func, ast.Attribute)
                    and func.attr == "__init__"
                    and isinstance(func.value, ast.Call)
                    and isinstance(func.value.func, ast.Name)
                    and func.value.func.id == "super"
                ):
                    calls.append(node.value)
                    continue
            pending[0:0] = list(ast.iter_child_nodes(node))
        return calls

    def _super_argument(self, node, parameter_names):
        source = ast.unparse(node)
        if isinstance(node, ast.Starred):
            return SuperArgumentDef.keyword(source, "*")
        if isinstance(node, ast.Name) and node.id in parameter_names:
            return SuperArgumentDef.parameter(source, node.id)
        type_name = self._static_python_type_name(node)
        if type_name is not None:
            return SuperArgumentDef.typed(source, TypeRef(type_name))
        if isinstance(node, ast.Call) and isinstance(node.func, (ast.Name, ast.Attribute)):
            # a constructor call: the argument is an instance of the called class when the
            # name resolves to a class; a function call resolves to nothing on the Java side
            return SuperArgumentDef.typed(source, self._parse_type(node.func))
        return SuperArgumentDef.unknown(source)

    def _static_python_type_name(self, node):
        value = None
        resolved = False
        if isinstance(node, ast.JoinedStr):
            return "str"
        if isinstance(node, ast.Constant):
            value, resolved = node.value, True
        elif isinstance(node, ast.Name) and node.id in self.local_constant_values:
            value, resolved = self.local_constant_values[node.id], True
        if not resolved:
            return None
        if value is None:
            return "None"
        if isinstance(value, bool):
            return "bool"
        if isinstance(value, int):
            return "int"
        if isinstance(value, float):
            return "float"
        if isinstance(value, str):
            return "str"
        return None

    def _is_constructor_readable_attribute_parameter(self, parameter):
        for decorator in parameter.decorators():
            annotation_name = decorator.annotationName()
            if annotation_name == "io.micronaut.context.annotation.Parameter" or decorator.name() == "Parameter":
                return True
        return False

    def _is_script_assignment(self, node):
        if isinstance(getattr(node, "parent", None), ast.ClassDef):
            return False
        """
        Check if an assignment node represents a script-level attribute assignment.
        Script assignments are module-level variable assignments that can be dependency injection targets.
        """
        if isinstance(node, ast.Assign) and len(node.targets) == 1 and isinstance(node.targets[0], ast.Name):
            attr_name = node.targets[0].id
            # Skip special dunder attributes, private attributes and aliases of Annotated[...]
            if not attr_name.startswith('__') and not attr_name.startswith('_') and attr_name not in self.annotated_aliases:
                return True
        elif isinstance(node, ast.AnnAssign) and isinstance(node.target, ast.Name):
            attr_name = node.target.id
            if attr_name in self.annotated_aliases:
                return False
            # Skip special dunder attributes and private attributes
            if not attr_name.startswith('__') and not attr_name.startswith('_'):
                return True
        return False

    def _handle_script_assign(self, node):
        """
        Handle ast.Assign nodes for script attributes.
        """
        # Only handle simple assignments to names (not complex expressions)
        if len(node.targets) == 1 and isinstance(node.targets[0], ast.Name):
            attr_name = node.targets[0].id
            # Skip special dunder attributes and private attributes
            if not attr_name.startswith('__') and not attr_name.startswith('_'):
                value = literal_attribute_value(node.value)

                # Determine if it's a static attribute (script attributes are typically static)
                is_static = False  # Script attributes should be injectable
                type_name = None  # No type annotation for simple assignments

                attr_def = JavaAttributeDef(attr_name, None, type_name, value, True, [], None, is_static, None).withSpan(self._span(node))
                self.current_script_attributes.append(attr_def)

    def _handle_script_ann_assign(self, node):
        """
        Handle ast.AnnAssign nodes for script attributes.
        """
        if isinstance(node.target, ast.Name):
            attr_name = node.target.id
            # Skip special dunder attributes and private attributes
            if not attr_name.startswith('__') and not attr_name.startswith('_'):
                # Extract type annotation
                try:
                    annotation = ast.unparse(node.annotation)
                except AttributeError:
                    # Fallback for older Python versions
                    annotation = ast.dump(node.annotation)

                value = literal_attribute_value(node.value) if node.value else None
                # a value that calls annotations (embedded_server: EmbeddedServer = Inject()) is a marker: it
                # annotates the attribute, whose value the injection sets
                markers = self._annotation_marker_decorators(node.value) if node.value else None
                has_value = node.value is not None and not markers
                if markers:
                    value = None

                # Check for typing.Annotated and extract decorators from metadata
                decorators = list(markers) if markers else []
                type_name = annotation  # Default to full annotation

                if self._is_annotated_subscript(node.annotation):
                    parsed_annotation, parsed_decorators = self._parse_annotated_type(node.annotation)
                    if parsed_annotation:
                        type_name = parsed_annotation   # Use extracted type for typeName
                        decorators = list(parsed_decorators) + decorators  # the Annotated metadata, then any markers

                        # Check if the parsed type annotation is nullable and add @Nullable decorator
                        if self._is_nullable_type_annotation(parsed_annotation):
                            nullable_decorator = DecoratorDef("Nullable", "jakarta.annotation.Nullable", None, {}, [])
                            decorators.append(nullable_decorator)
                else:
                    # Parse type into TypeRef structure
                    type_name = self._parse_type(node.annotation)

                    # For non-Annotated types, check if the type itself is nullable
                    if self._is_nullable_union_type(node.annotation):
                        nullable_decorator = DecoratorDef("Nullable", "jakarta.annotation.Nullable", None, {}, [])
                        decorators.append(nullable_decorator)

                # Script attributes are typically static
                is_static = False

                attr_def = JavaAttributeDef(attr_name, annotation, type_name, value, has_value, decorators, None, is_static, None).withSpan(self._span(node))
                self.current_script_attributes.append(attr_def)

    def _declare_injected_argument(self, func_node, arg, type_annotation, markers):
        """
        Declare the attribute a parameter injected with a bean (``ctx: ApplicationContext = Inject()``) is injected
        into, on the class of a method or on the module of a function: the generated bridge passes the bean from it,
        the parameter being no argument of the method Micronaut sees. The name is the one PythonMethodElement uses.
        """
        # the bridges that pass the bean cover instance methods and module functions without *args: reject the rest
        # rather than let the function receive the marker in place of the bean
        unsupported = None
        if func_node.args.vararg is not None:
            unsupported = "a function that declares *args"
        elif self.current_class is not None and is_static_method(func_node):
            unsupported = "a static or class method"
        if unsupported is not None:
            self.diagnostics.append(PythonDiagnostic.error(
                "injected-parameter",
                f"The parameter [{arg.arg}] of [{func_node.name}] is injected with Inject(), which {unsupported} "
                f"does not support: inject the bean into an attribute instead",
                self._span(arg)
            ))
            return False
        name = f"micronaut_inject_{func_node.name}_{arg.arg}"
        annotation = ast.unparse(arg.annotation) if arg.annotation is not None else ""
        attribute = JavaAttributeDef(name, annotation, type_annotation, None, False, list(markers), None, False, None)
        if self.current_class is not None:
            self.current_class_attributes.append(attribute)
        else:
            self.current_script_attributes.append(attribute)
        return True

    def _annotation_marker_decorators(self, node):
        """
        The annotations a parameter default or a module attribute value applies as a marker, or None when the
        value is no marker: a call of an annotation (``Header()``, ``http.Header("X-Trace")``), or several joined
        with ``&`` (``NotBlank() & Size(max=50)``). The call reads as it does as a decorator. An annotation used
        without a call (``= Header``) is reported, since it would be a default of the annotation's own type.
        """
        if isinstance(node, ast.BinOp) and isinstance(node.op, ast.BitAnd):
            left = self._annotation_marker_decorators(node.left)
            right = self._annotation_marker_decorators(node.right) if left else None
            return left + right if left and right else None
        if isinstance(node, ast.Call) and self._names_annotation(node.func):
            decorator = self._parse_metadata_call(node)
            return [decorator] if decorator is not None else None
        if isinstance(node, (ast.Name, ast.Attribute)) and self._names_annotation(node):
            self.diagnostics.append(PythonDiagnostic.error(
                "annotation-not-called",
                f"The annotation [{ast.unparse(node)}] is a default value without being called: write "
                f"[{ast.unparse(node)}()] to apply it to the parameter or attribute as a marker",
                self._span(node)
            ))
        return None

    def _report_dynamic_decorators(self, module):
        """
        Warn where a known route or bean decorator is applied while the code runs: called as a function
        (``http.get("/items")(handler)``), or on a function or class defined inside a loop, a function body,
        or a conditional, ``try`` or ``with`` block. The processor reads decorators from source and sees only
        those applied with ``@`` to a definition at module level or in a class body, so such a registration is
        ignored, and a route answers 404 with no message. A name bound in an enclosing function, such as a
        parameter that shadows an imported decorator, is not the decorator and is not reported.
        """
        # what a node binds and how a statement leaves, by node, for loops; the loops and finally blocks being
        # read, innermost last, and the bindings at each point an exception may leave the try and with bodies
        # being read, in the function being read
        summaries = {}
        flows = {}
        frames = []
        tries = []

        def report(node, decorator, how):
            self.diagnostics.append(PythonDiagnostic.warning(
                "dynamic-decorator",
                f"The decorator [{ast.unparse(decorator)}] is {how}, so it is applied when the code runs and "
                "the compiler does not see it: the registration is ignored. Apply it with @ to a function or "
                "class defined at module level or in a class body",
                self._span(node)
            ))

        def names_annotation(expression, local_names):
            parts = []
            root = expression
            while isinstance(root, ast.Attribute):
                parts.insert(0, root.attr)
                root = root.value
            if isinstance(root, ast.Name) and root.id in local_names:
                # bound in an enclosing function: an import of the decorator there is still the decorator
                imported = local_names[root.id]
                if imported is _OUTER:
                    return self._names_annotation(expression)
                if imported is None or imported is _UNBOUND:
                    return False
                # the name the import gave, as it is: its last part is not read again as a name of this module
                full_name = ".".join([imported, *parts])
                if full_name.startswith(("micronaut.", "io.micronaut.")):
                    full_name = self._to_java_import_module(full_name)
                if full_name.startswith("micronaut."):
                    full_name = f"io.{full_name}"
                return find_known_decorator_by_annotation_name(self, full_name) is not None
            return self._names_annotation(expression)

        def check_definition(definition, scope, local_names):
            for decorator in definition.decorator_list:
                target = decorator.func if isinstance(decorator, ast.Call) else decorator
                if names_annotation(target, local_names):
                    report(decorator, target, f"applied to [{definition.name}] {scope}")

        def fork(local_names):
            # the bindings of one path through the code
            branch = _FunctionScope(local_names)
            branch.own = getattr(local_names, "own", frozenset())
            branch.closure = getattr(local_names, "closure", {})
            branch.dead = getattr(local_names, "dead", False)
            branch.initial = getattr(local_names, "initial", {})
            branch.enclosing = getattr(local_names, "enclosing", None)
            branch.module = getattr(local_names, "module", False)
            branch.globals = getattr(local_names, "globals", {})
            branch.resolve = getattr(local_names, "resolve", None)
            return branch

        def outside_class(local_names):
            # the scope the functions, lambdas and comprehensions of a class body see: not the class body's own
            enclosing = getattr(local_names, "enclosing", None)
            return local_names if enclosing is None else enclosing

        def merge(local_names, branches):
            # where paths join, a name holds the value every path that gets there gives it, or one that is not known;
            # a path that returned, raised, broke or continued does not get there
            live = [branch for branch in branches if not branch.dead]
            local_names.dead = not live
            for name in local_names.own:
                local_names[name] = single({branch.get(name) for branch in live})

        def single(values):
            # a path on which the name is not bound yet cannot call it, so it does not make the value unknown
            if len(values) > 1:
                values.discard(_UNBOUND)
            return values.pop() if len(values) == 1 else None

        def bound_values(node):
            # the values a statement or expression may bind to each name of the scope it runs in, once per node
            key = id(node)
            summary = summaries.get(key)
            if summary is not None:
                return summary
            summary = {}

            def bind(name, value):
                summary.setdefault(name, set()).add(value)

            nested = ()
            if isinstance(node, (ast.FunctionDef, ast.AsyncFunctionDef, ast.ClassDef)):
                bind(node.name, None)
                # its decorators and defaults run here
                nested = _enclosing_expressions(node)
            elif isinstance(node, ast.Lambda):
                nested = _enclosing_expressions(node)
            elif isinstance(node, (ast.ListComp, ast.SetComp, ast.GeneratorExp, ast.DictComp)):
                # only an assignment expression in a comprehension binds outside it
                for name in _assignment_expression_targets(node):
                    bind(name, None)
            elif isinstance(node, ast.AnnAssign) and node.value is None:
                pass
            else:
                nested = ast.iter_child_nodes(node)
                if isinstance(node, ast.Name) and isinstance(node.ctx, (ast.Store, ast.Del)):
                    bind(node.id, None)
                elif isinstance(node, ast.Import):
                    for alias in node.names:
                        bind(alias.asname or alias.name.split('.')[0], _imported(node, alias))
                elif isinstance(node, ast.ImportFrom):
                    for alias in node.names:
                        if alias.name != '*':
                            bind(alias.asname or alias.name, _imported(node, alias, self._import_target))
                elif isinstance(node, (ast.ExceptHandler, ast.MatchAs, ast.MatchStar)) and node.name:
                    bind(node.name, None)
                elif isinstance(node, ast.MatchMapping) and node.rest:
                    bind(node.rest, None)
            for child in nested:
                for name, values in bound_values(child).items():
                    summary.setdefault(name, set()).update(values)
            summaries[key] = summary
            return summary

        # how a statement leaves ("normal", "break", "continue", "return" or "raise") and, for each way, what each
        # name it may bind may hold then: the values, and whether every path that leaves that way binds it
        def effect(node, definite=True):
            if node is None:
                return {}
            # an assignment expression may be skipped by a short-circuit or a conditional expression
            definite = definite and not any(isinstance(inner, ast.NamedExpr) for inner in ast.walk(node))
            return {name: (values, definite) for name, values in bound_values(node).items()}

        def maybe(first):
            return {name: (values, False) for name, (values, _) in first.items()}

        def compose(first, second):
            # what the names hold after the first, then the second
            result = dict(first)
            for name, (values, definite) in second.items():
                if definite or name not in first:
                    result[name] = (values, definite)
                else:
                    result[name] = (first[name][0] | values, first[name][1])
            return result

        def alternative(first, second):
            # what the names hold after one or the other
            result = {}
            for name in first.keys() | second.keys():
                if name in first and name in second:
                    result[name] = (first[name][0] | second[name][0], first[name][1] and second[name][1])
                else:
                    result[name] = ((first.get(name) or second.get(name))[0], False)
            return result

        def then(first, second):
            result = {kind: value for kind, value in first.items() if kind != "normal"}
            if "normal" in first:
                for kind, value in second.items():
                    composed = compose(first["normal"], value)
                    result[kind] = alternative(result[kind], composed) if kind in result else composed
            return result

        def either(*flows):
            result = {}
            for flow in flows:
                for kind, value in flow.items():
                    result[kind] = alternative(result[kind], value) if kind in result else value
            return result

        def may_raise(statement):
            return not (isinstance(statement, (ast.Pass, ast.Break, ast.Continue, ast.Global, ast.Nonlocal))
                        or isinstance(statement, ast.Return)
                        and (statement.value is None or isinstance(statement.value, ast.Constant)))

        def flow_of(statements):
            result = {"normal": {}}
            for statement in statements:
                result = then(result, flow_statement(statement))
            return result

        def flow_statement(statement):
            key = id(statement)
            result = flows.get(key)
            if result is None:
                result = compute_flow(statement)
                if may_raise(statement):
                    result = either(result, {"raise": {}})
                flows[key] = result
            return result

        def iteration(loop):
            # what the names hold when an iteration goes on to the next one: at the end of the body or a continue
            is_while = isinstance(loop, ast.While)
            body = flow_of(loop.body) if is_while else then({"normal": effect(loop.target)}, flow_of(loop.body))
            went_on = None
            for kind in ("normal", "continue"):
                if kind in body:
                    went_on = body[kind] if went_on is None else alternative(went_on, body[kind])
            return body, went_on

        def compute_flow(statement):
            if isinstance(statement, ast.Return):
                return {"return": effect(statement.value)}
            if isinstance(statement, ast.Raise):
                return {"raise": maybe(effect(statement))}
            if isinstance(statement, ast.Break):
                return {"break": {}}
            if isinstance(statement, ast.Continue):
                return {"continue": {}}
            if isinstance(statement, ast.If):
                if self._is_type_checking_guard(statement.test):
                    return flow_of(statement.orelse)
                return then({"normal": effect(statement.test, False)},
                            either(flow_of(statement.body), flow_of(statement.orelse)))
            if isinstance(statement, (ast.For, ast.AsyncFor, ast.While)):
                is_while = isinstance(statement, ast.While)
                body, went_on = iteration(statement)
                if is_while and went_on is not None:
                    # the test runs again before the next iteration
                    went_on = compose(went_on, effect(statement.test, False))
                # before the loop runs its else block or breaks, it has run any number of iterations
                ran = compose(effect(statement.test if is_while else statement.iter, not is_while),
                              maybe(went_on or {}))
                result = {}
                if not (is_while and isinstance(statement.test, ast.Constant) and statement.test.value):
                    result = then({"normal": ran}, flow_of(statement.orelse))
                if "break" in body:
                    result = either(result, {"normal": compose(ran, body["break"])})
                for kind in ("return", "raise"):
                    if kind in body:
                        result = either(result, {kind: compose(ran, body[kind])})
                return result
            if isinstance(statement, ast.Match):
                # as visit_match reads it: a case binds its captures, a failed guard keeps them for the cases
                # after it, and no case runs only if none of them is unguarded and irrefutable
                pending = {}
                cases = []
                for case in statement.cases:
                    matched = compose(pending, effect(case.pattern))
                    if case.guard is not None:
                        matched = compose(matched, effect(case.guard, False))
                    cases.append(then({"normal": matched}, flow_of(case.body)))
                    if case.guard is not None:
                        pending = alternative(pending, matched)
                    elif irrefutable(case.pattern):
                        pending = None
                        break
                if pending is not None:
                    cases.append({"normal": pending})
                return then({"normal": effect(statement.subject, False)}, either(*cases))
            if isinstance(statement, (ast.Try, ast.TryStar)):
                body = flow_of(statement.body)
                result = then(body, flow_of(statement.orelse))
                if "raise" in body:
                    for handler in statement.handlers:
                        caught = compose(body["raise"], effect(handler.type, False))
                        if handler.name:
                            caught = compose(caught, {handler.name: ({None}, True)})
                        result = either(result, then({"normal": caught}, flow_of(handler.body)))
                if not statement.finalbody:
                    return result
                final = flow_of(statement.finalbody)
                resumed = {}
                for kind, value in result.items():
                    for final_kind, final_value in then({"normal": value}, final).items():
                        exit_kind = kind if final_kind == "normal" else final_kind
                        resumed = either(resumed, {exit_kind: final_value})
                return resumed
            if isinstance(statement, (ast.With, ast.AsyncWith)):
                items = {}
                for item in statement.items:
                    items = compose(items, effect(item))
                body = flow_of(statement.body)
                result = then({"normal": items}, body)
                if "raise" in body:
                    # the context manager may suppress an exception raised in the body
                    result = either(result, {"normal": compose(items, body["raise"])})
                return result
            return {"normal": effect(statement)}

        def resume(value, local_names):
            # the names after a statement that leaves as value says, from what they held before it
            for name, (values, definite) in value.items():
                if name in local_names.own:
                    local_names[name] = single(set(values) | (set() if definite else {local_names.get(name)}))
            return local_names

        def leave(kind, local_names):
            # a return, break or continue runs the finally blocks it leaves first
            for frame in reversed(frames):
                if frame["kind"] == "finally":
                    frame["exits"].append((kind, fork(local_names)))
                    break
                if kind != "return" and frame["kind"] == "loop":
                    frame[kind].append(fork(local_names))
                    break
            local_names.dead = True

        def visit_function(function, scope, local_names, body_scope):
            # decorators, defaults and annotations are evaluated where the function is defined, the body in its scope;
            # annotations a module postpones are not
            arguments = function.args
            outer = [*arguments.defaults, *(d for d in arguments.kw_defaults if d is not None)]
            if not isinstance(function, ast.Lambda):
                outer += function.decorator_list
            if not isinstance(function, ast.Lambda) and not postponed:
                outer += [a.annotation for a in (*arguments.posonlyargs, *arguments.args, *arguments.kwonlyargs,
                                                 arguments.vararg, arguments.kwarg)
                          if a is not None and a.annotation is not None]
                if function.returns is not None:
                    outer.append(function.returns)
            for expression in outer:
                visit(expression, scope, local_names)
            inner = _function_scope(function, outside_class(local_names))
            # the loops and try blocks of the enclosing code do not reach into the body
            enclosing_frames, enclosing_tries = frames[:], tries[:]
            frames.clear()
            tries.clear()
            try:
                for statement in (function.body if isinstance(function.body, list) else [function.body]):
                    visit(statement, body_scope, inner)
            finally:
                frames[:] = enclosing_frames
                tries[:] = enclosing_tries

        def visit_comprehension(comprehension, scope, local_names):
            # the first iterable is evaluated in the enclosing scope, the rest in the comprehension's own scope
            generators = comprehension.generators
            visit(generators[0].iter, scope, local_names)
            inner = fork(outside_class(local_names))
            for generator in generators:
                for node in ast.walk(generator.target):
                    if isinstance(node, ast.Name):
                        inner[node.id] = None
            for index, generator in enumerate(generators):
                if index > 0:
                    visit(generator.iter, scope, inner)
                for condition in generator.ifs:
                    visit(condition, scope, inner)
            elements = [comprehension.key, comprehension.value] if isinstance(comprehension, ast.DictComp) \
                else [comprehension.elt]
            for element in elements:
                visit(element, scope, inner)
            # an assignment expression binds in the function or module the comprehension is in, if it runs at all: a
            # generator expression runs whenever it is iterated, so from here on the name may hold either value
            for name in _assignment_expression_targets(comprehension):
                if name in local_names.own:
                    local_names[name] = single({local_names.get(name), None})

        def rebind(child, local_names):
            # a function body is read in order: an import or assignment changes the name from that statement on; in
            # module-level code a statement the transformer generated (the decorators an import of an annotation
            # becomes) binds what the processor read from it
            own = local_names.own
            module = getattr(local_names, "module", False)
            generated = module and getattr(child, "_mn_generated", False)
            if generated and isinstance(child, ast.Name) and isinstance(child.ctx, ast.Store) and child.id in own:
                local_names[child.id] = _OUTER
            elif isinstance(child, (ast.Import, ast.ImportFrom)):
                for alias in child.names:
                    name = alias.asname or (alias.name.split('.')[0] if isinstance(child, ast.Import) else alias.name)
                    if name in own and alias.name != '*':
                        local_names[name] = _OUTER if generated \
                            else _imported(child, alias, self._import_target)
            elif isinstance(child, ast.Name) and isinstance(child.ctx, (ast.Store, ast.Del)) and child.id in own:
                local_names[child.id] = None if isinstance(child.ctx, ast.Store) \
                    else getattr(local_names, "initial", {}).get(child.id, _UNBOUND)

        def bind_definition(definition, local_names):
            # a def or class binds its name once its decorators have run; in module-level code, the definition the
            # processor read
            if definition.name in local_names.own:
                local_names[definition.name] = _OUTER if getattr(local_names, "module", False) else None

        def visit_loop(loop, scope, local_names):
            is_while = isinstance(loop, ast.While)
            # an iteration starts with what the loop had before it, or with what an earlier iteration that went on
            # to the next one bound: one that ran to the end of the body or continued, not one that broke
            _, went_on = iteration(loop)
            if is_while:
                # the test runs before every iteration, so it sees the same
                if went_on is not None:
                    merge(local_names, [fork(local_names), resume(went_on, fork(local_names))])
                visit(loop.test, scope, local_names)
            else:
                visit(loop.iter, scope, local_names)
            start = fork(local_names)
            entry = fork(local_names)
            if went_on is not None and not is_while:
                merge(entry, [start, resume(went_on, fork(start))])
            frames.append({"kind": "loop", "break": [], "continue": []})
            try:
                if not is_while:
                    visit(loop.target, scope, entry)
                visit_all(loop.body, scope, entry)
            finally:
                exits = frames.pop()
            # the loop ends when its test fails, before the first iteration or after any other, and runs its else
            # block then; a break leaves it without the else block
            normal = fork(local_names)
            merge(normal, [start, entry] + exits["continue"])
            if is_while and isinstance(loop.test, ast.Constant) and loop.test.value:
                normal.dead = True
            visit_all(loop.orelse, scope, normal)
            merge(local_names, [normal] + exits["break"])

        def irrefutable(pattern):
            if isinstance(pattern, ast.MatchAs):
                return pattern.pattern is None or irrefutable(pattern.pattern)
            return isinstance(pattern, ast.MatchOr) and any(irrefutable(option) for option in pattern.patterns)

        def visit_match(match, scope, local_names):
            visit(match.subject, scope, local_names)
            # the path on which no case has run yet: a case whose guard fails has bound its captures already
            pending = fork(local_names)
            branches = []
            for case in match.cases:
                branch = fork(pending)
                # the names the pattern captures are bound before the guard and the body run
                for node in ast.walk(case.pattern):
                    name = node.rest if isinstance(node, ast.MatchMapping) \
                        else node.name if isinstance(node, (ast.MatchAs, ast.MatchStar)) else None
                    if name and name in branch.own:
                        branch[name] = None
                visit(case.pattern, scope, branch)
                failed = None
                if case.guard is not None:
                    visit(case.guard, scope, branch)
                    failed = fork(branch)
                visit_all(case.body, scope, branch)
                branches.append(branch)
                if failed is not None:
                    merge(pending, [fork(pending), failed])
                elif irrefutable(case.pattern):
                    pending.dead = True
            # no case may run
            branches.append(pending)
            merge(local_names, branches)

        def visit_try(statement, scope, local_names):
            final = None
            if statement.finalbody:
                # the finally block also runs when the code before it raises, returns, breaks or continues
                final = {"kind": "finally", "exits": [], "raised": []}
                frames.append(final)
                tries.append(final["raised"])
            try:
                # an exception may leave the body before any of its statements, so a handler starts with the
                # bindings of any of those points
                exits = [fork(local_names)]
                tries.append(exits)
                body = fork(local_names)
                try:
                    visit_all(statement.body, scope, body)
                finally:
                    tries.pop()
                exits.append(fork(body))
                handler_entry = fork(local_names)
                merge(handler_entry, exits)
                branches = []
                for handler in statement.handlers:
                    branch = fork(handler_entry)
                    if handler.type is not None:
                        visit(handler.type, scope, branch)
                    if handler.name and handler.name in branch.own:
                        branch[handler.name] = None
                    visit_all(handler.body, scope, branch)
                    branches.append(branch)
                visit_all(statement.orelse, scope, body)
                merge(local_names, [body] + branches)
            finally:
                if final is not None:
                    tries.pop()
                    frames.pop()
            if final is None:
                return
            entry = fork(local_names)
            merge(entry, [fork(local_names)] + final["raised"] + [state for _, state in final["exits"]])
            visit_all(statement.finalbody, scope, entry)
            # each path goes on from the finally block with what the block leaves it, if the block ends normally
            final_flow = flow_of(statement.finalbody)
            for kind, state in final["exits"]:
                if not state.dead and "normal" in final_flow:
                    leave(kind, resume(final_flow["normal"], state))
            if "normal" in final_flow:
                resume(final_flow["normal"], local_names)
            else:
                local_names.dead = True

        def visit_with(statement, scope, local_names):
            for item in statement.items:
                visit(item.context_expr, scope, local_names)
                if item.optional_vars is not None:
                    visit(item.optional_vars, scope, local_names)
            # the context manager may suppress an exception raised in the body, and the code after the block runs
            suppressed = []
            tries.append(suppressed)
            try:
                visit_all(statement.body, scope, local_names)
            finally:
                tries.pop()
            merge(local_names, [fork(local_names)] + suppressed)

        def visit(child, scope, local_names):
            if isinstance(child, ast.stmt) and may_raise(child):
                for exits in tries:
                    exits.append(fork(local_names))
            rebind(child, local_names)
            if (isinstance(child, ast.Call) and isinstance(child.func, ast.Call)
                    and names_annotation(child.func.func, local_names)):
                report(child, child.func.func, "called as a function")
            if isinstance(child, (ast.Assign, ast.AnnAssign, ast.AugAssign)):
                # the value is evaluated before the targets are bound; an annotation alone binds nothing
                if child.value is not None:
                    visit(child.value, scope, local_names)
                    targets = child.targets if isinstance(child, ast.Assign) else [child.target]
                    for target in targets:
                        visit(target, scope, local_names)
                elif isinstance(child, ast.AnnAssign) and isinstance(child.target, (ast.Subscript, ast.Attribute)):
                    # the parts of a target that is not a plain name are evaluated without a value too, and dropped:
                    # a generator expression among them runs only its first iterable
                    for part in _dropped_parts(child.target):
                        visit(part.generators[0].iter if isinstance(part, ast.GeneratorExp) else part, scope,
                              local_names)
                if isinstance(child, ast.AnnAssign) and not postponed and (
                        getattr(local_names, "module", False) or getattr(local_names, "enclosing", None) is not None):
                    # the annotation of a variable is evaluated in a module or class body, never in a function nor
                    # where the module postpones annotations, and that of a target that is not a plain name is dropped
                    annotation = [child.annotation] if child.simple else _dropped_values([child.annotation])
                    for part in annotation:
                        visit(part.generators[0].iter if isinstance(part, ast.GeneratorExp) and not child.simple
                              else part, scope, local_names)
            elif isinstance(child, (ast.FunctionDef, ast.AsyncFunctionDef)):
                if scope is not None:
                    check_definition(child, scope, local_names)
                visit_function(child, scope, local_names, f"inside the function [{child.name}]")
                bind_definition(child, local_names)
            elif isinstance(child, ast.Lambda):
                visit_function(child, scope, local_names, scope)
            elif isinstance(child, (ast.ListComp, ast.SetComp, ast.GeneratorExp, ast.DictComp)):
                visit_comprehension(child, scope, local_names)
            elif isinstance(child, ast.ClassDef):
                if scope is not None:
                    check_definition(child, scope, local_names)
                # the class body runs now, in a scope of its own that it reads in order; the loops and try blocks of
                # the enclosing code see the class statement, which may raise, not the bindings of its body
                body = _class_scope(child, outside_class(local_names))
                body.dead = local_names.dead
                enclosing_frames, enclosing_tries = frames[:], tries[:]
                frames.clear()
                tries.clear()
                try:
                    walk(child, scope, body)
                finally:
                    frames[:] = enclosing_frames
                    tries[:] = enclosing_tries
                bind_definition(child, local_names)
            elif isinstance(child, (ast.For, ast.AsyncFor, ast.While)):
                visit_loop(child, scope or "inside a loop", local_names)
            elif isinstance(child, ast.If) and self._is_type_checking_guard(child.test):
                # the guarded body never runs; its else branch does
                visit_all(child.orelse, scope or "inside a conditional block", local_names)
            elif isinstance(child, ast.If):
                inner = scope or "inside a conditional block"
                visit(child.test, inner, local_names)
                body = fork(local_names)
                visit_all(child.body, inner, body)
                orelse = fork(local_names)
                visit_all(child.orelse, inner, orelse)
                merge(local_names, [body, orelse])
            elif isinstance(child, ast.Match):
                visit_match(child, scope or "inside a conditional block", local_names)
            elif isinstance(child, (ast.Try, ast.TryStar)):
                visit_try(child, scope or "inside a try block", local_names)
            elif isinstance(child, (ast.With, ast.AsyncWith)):
                visit_with(child, scope or "inside a with block", local_names)
            elif isinstance(child, ast.Return):
                walk(child, scope, local_names)
                leave("return", local_names)
            elif isinstance(child, ast.Raise):
                walk(child, scope, local_names)
                local_names.dead = True
            elif isinstance(child, (ast.Break, ast.Continue)):
                leave("break" if isinstance(child, ast.Break) else "continue", local_names)
            else:
                walk(child, scope, local_names)

        def walk(node, scope, local_names):
            for child in ast.iter_child_nodes(node):
                visit(child, scope, local_names)

        def visit_all(nodes, scope, local_names):
            for node in nodes:
                visit(node, scope, local_names)

        # from __future__ import annotations keeps every annotation as a string, never evaluated
        postponed = _postpones_annotations(module)
        walk(module, None, _module_scope(module, self._is_type_checking_guard, self._import_target))

    def _names_annotation(self, node):
        """Whether an expression names an annotation: a generated or Python-defined decorator, or a qualified one."""
        if isinstance(node, ast.Name):
            return node.id in self.known_decorators
        if isinstance(node, ast.Attribute):
            parts = []
            current = node
            while isinstance(current, ast.Attribute):
                parts.insert(0, current.attr)
                current = current.value
            if not isinstance(current, ast.Name):
                return False
            parts.insert(0, current.id)
            return find_known_decorator_by_annotation_name(self, self._resolve_dotted_name(parts)) is not None
        return False

    def _is_script_function(self, node):
        parent = getattr(node, "parent", None)
        if isinstance(parent, ast.ClassDef) or node.name == 'micronaut_annotation':
            return False

        decorators = [
            dec
            for d in node.decorator_list
            if (dec := decorator_to_function(self, d)) is not None
        ]
        if not decorators:
            return False
        """
        Check if a function node represents a script-level function.
        Script functions are module-level functions that can be executed.
        """
        # For now, we'll consider all module-level functions as script functions
        # In the future, we might want to check for specific decorators like @Executable
        return True

    def _handle_script_function(self, func_def):
        """
        Handle ast.FunctionDef nodes for script functions.
        """
        # Add the function to the script
        self.current_script_functions.append(func_def)

    def _handle_script_annotation(self, node):
        """Collect a resolvable annotation invocation used as a module annotation."""
        if not isinstance(getattr(node, "value", None), ast.Call):
            return
        decorator = decorator_to_function(self, node.value)
        if decorator is None and isinstance(node.value.func, ast.Name):
            imported_name = self.imported_types.get(node.value.func.id)
            if imported_name is not None:
                decorator = DecoratorDef(node.value.func.id, imported_name, None, {}, [])
        if decorator is not None and decorator.annotationName() == decorator.name():
            known_decorator = self.known_decorators.get(decorator.name())
            if known_decorator is not None:
                decorator = known_decorator
        if decorator is not None and decorator.annotationName().startswith("micronaut."):
            decorator = DecoratorDef(
                decorator.name(),
                "io." + decorator.annotationName(),
                decorator.repeatedName(),
                decorator.members(),
                decorator.stereotypes()
            )
        if decorator is None:
            return
        self.current_script_decorators.append(decorator.withSpan(self._span(node)))


    # Flag and IntFlag are left out: a combination such as Mode.READ | Mode.WRITE is a member of
    # the Python enum that no constant of a Java enum can stand for.
    _ENUM_BASE_NAMES = frozenset({'Enum', 'IntEnum', 'StrEnum', 'ReprEnum'})

    def _is_enum_class(self, node):
        """
        Determine if the given ClassDef node represents an enum class: a base bound to
        enum.Enum, IntEnum, StrEnum or ReprEnum by an import of the enum module, under its own
        name, an alias, a star import (``from enum import *``) or through the module
        (``enum.Enum``, ``import enum as e``). A base reads the binding in effect where the class
        statement runs: a name the scope binds in any other way before it, an assignment
        (``IntEnum = int``), a definition or another import, is not the enum module's.
        """
        bindings = self._enum_bindings_at(node)
        for base in node.bases:
            if isinstance(base, ast.Name):
                if bindings.get(base.id) in self._ENUM_BASES:
                    return True
            elif (isinstance(base, ast.Attribute) and base.attr in self._ENUM_BASE_NAMES
                  and isinstance(base.value, ast.Name) and bindings.get(base.value.id) == 'enum'):
                return True
        return False

    # A name that every path binds to one of the supported enum bases, though not the same one on each: the
    # generated Java enum is the same for each of them, its constants the class's members.
    _ANY_ENUM_BASE = 'enum.*'

    _ENUM_BASES = frozenset(f'enum.{name}' for name in _ENUM_BASE_NAMES) | {_ANY_ENUM_BASE}

    # the compound statements whose blocks may run in part, more than once or not at all
    _ENUM_BINDING_BRANCHES = (ast.If, ast.For, ast.AsyncFor, ast.While, ast.With, ast.AsyncWith,
                              ast.Try, ast.TryStar, ast.Match)

    def _enum_bindings_at(self, node):
        """
        What the names the bases of a class statement read are bound to where it runs: ``enum.<member>``
        for a name an import from the enum module binds, ``enum`` for a name ``import enum`` binds, and an
        empty string for a name bound in any other way; an unbound name is left out. Computed once per
        module, in source order; a class without bases records nothing.
        """
        tree = self.module_node
        cached = getattr(self, "_enum_bindings_cache", None)
        if cached is None or cached[0] is not tree:
            recorded = {}
            if tree is not None:
                self._record_enum_bindings(tree.body, {}, None, recorded, set())
            cached = (tree, recorded)
            self._enum_bindings_cache = cached
        recorded = cached[1].get(id(node))
        return recorded[1] if recorded is not None and recorded[0] is node else {}

    def _record_enum_bindings(self, statements, local, module, recorded, rebound, declared_global=frozenset()):
        """
        Walks the statements of one scope in source order, updating ``local``, the scope's own bindings, and
        recording for each class statement the bindings of the names its bases read. The module's scope has no
        ``module``. A class body is a scope of its own over ``module``: a name it does not bind (yet), or declares
        global, is the module's. A function that declares a name global may rebind the module's name whenever it
        runs, so for every statement after its definition: ``rebound`` collects those names as the walk goes. The
        blocks of a compound statement are walked path by path, and their bindings joined where the paths meet.
        """
        for statement in statements:
            self._record_enum_statement(statement, local, module, recorded, rebound, declared_global)
            for name in declared_global:
                local.pop(name, None)
            rebound.update(name for node in ast.walk(statement) if isinstance(node, ast.Global) for name in node.names)

    def _record_enum_statement(self, statement, local, module, recorded, rebound, declared_global):
        """Records the class statements of one statement and updates ``local`` with what it binds."""
        def walk(statements, start):
            self._record_enum_bindings(statements, start, module, recorded, rebound, declared_global)
            return start

        if isinstance(statement, ast.ClassDef):
            read = {name.id for base in statement.bases for name in ast.walk(base) if isinstance(name, ast.Name)}
            if read:
                recorded[id(statement)] = (statement, {
                    name: value for name in read
                    if (value := self._enum_binding(name, local, module, rebound)) is not None
                })
            # the body runs once, now, over the module's bindings as they stand
            self._record_enum_bindings(statement.body, {}, local if module is None else module, recorded, rebound,
                                       self._declared_global(statement.body))
            local[statement.name] = ''
        elif isinstance(statement, (ast.Import, ast.ImportFrom)):
            local.update(self._enum_import_bindings(statement))
        elif isinstance(statement, ast.If):
            self._bind_other_names([statement.test], local)
            # an absent else is a path that leaves every binding in place
            ends = [walk(arm, dict(local)) for arm in (statement.body, statement.orelse)]
            self._join_enum_bindings(local, ends)
        elif isinstance(statement, (ast.Try, ast.TryStar)):
            # a handler runs from wherever the body stopped; an exception it raises leaves the statement, and so
            # does one the else block raises
            raised = self._enum_bindings_anywhere(statement.body, local)
            ends = [walk(statement.body + statement.orelse, dict(local))]
            for handler in statement.handlers:
                start = dict(raised)
                if isinstance(statement, ast.TryStar) and len(ends) > 1:
                    # one exception group may run several except* handlers, each after the ones before it
                    self._join_enum_bindings(start, [raised] + ends[1:])
                if handler.name:
                    start[handler.name] = ''
                end = walk(handler.body, start)
                if handler.name:
                    # the name of the exception is deleted when the handler completes
                    end.pop(handler.name, None)
                ends.append(end)
            self._join_enum_bindings(local, ends)
            walk(statement.finalbody, local)
        elif isinstance(statement, ast.Match):
            self._bind_other_names([statement.subject], local)
            # a pattern that fails to match may have bound some of its names, a guard that fails any of its own
            tried = self._enum_bindings_anywhere(
                [case.pattern for case in statement.cases]
                + [case.guard for case in statement.cases if case.guard is not None], local)
            ends = []
            for case in statement.cases:
                start = dict(tried)
                self._bind_other_names([case.pattern] + ([case.guard] if case.guard is not None else []), start)
                ends.append(walk(case.body, start))
            if not matches_every_subject(statement):
                ends.append(tried)
            self._join_enum_bindings(local, ends)
        elif isinstance(statement, self._ENUM_BINDING_BRANCHES):
            # a loop may run its blocks any number of times and stop at any statement, and a context manager may
            # suppress an exception raised at any statement of its body: each block starts, and the statement
            # ends, with any binding the statement may make
            anywhere = self._enum_bindings_anywhere([statement], local)
            for block in (statement.body, getattr(statement, 'orelse', [])):
                walk(block, dict(anywhere))
            local.update(anywhere)
        else:
            self._bind_other_names([statement], local)

    class _PartlyBound:
        """
        A scope's binding of a name on some of the paths to where the walk stands: on the others the scope leaves the
        name unbound, and a read of it finds what the enclosing scope, or the builtins, give it then.
        """
        __slots__ = ('value',)

        def __init__(self, value):
            self.value = value

    _BUILTIN_NAMES = frozenset(dir(builtins))

    def _enum_binding(self, name, local, module, rebound):
        """What a name is bound to where the walk stands, or None where it is unbound."""
        entry = local.get(name)
        if module is not None:
            # a class body reads its own binding, else the module's, as the module's stands now
            if isinstance(entry, str):
                return entry
            enclosing = self._enum_binding(name, module, None, rebound)
        elif name in rebound:
            return ''
        elif isinstance(entry, str):
            return entry
        else:
            # a builtin is none of the enum module's
            enclosing = '' if name in self._BUILTIN_NAMES else None
        if entry is None or enclosing is None:
            return enclosing if entry is None else entry.value
        return self._join_enum_values({entry.value, enclosing})

    def _join_enum_bindings(self, local, ends):
        """Sets ``local`` to the bindings where the paths that end with the bindings ``ends`` meet."""
        joined = {name: self._join_enum_entries([end.get(name) for end in ends]) for name in set().union(*ends)}
        local.clear()
        local.update(joined)

    def _join_enum_entries(self, entries):
        """
        One entry for a name a scope binds as ``entries`` do on the paths that meet: None where a path leaves it
        unbound, a :class:`_PartlyBound` where some path may.
        """
        values = set()
        partly = False
        for entry in entries:
            if isinstance(entry, str):
                values.add(entry)
            else:
                partly = True
                if entry is not None:
                    values.add(entry.value)
        if not values:
            return None
        value = self._join_enum_values(values)
        return self._PartlyBound(value) if partly else value

    def _join_enum_values(self, values):
        """
        One binding for a name that may have any of ``values``: the one, an enum base where every one is, or
        none of the enum module's.
        """
        if len(values) == 1:
            return next(iter(values))
        return self._ANY_ENUM_BASE if values <= self._ENUM_BASES else ''

    def _enum_bindings_anywhere(self, nodes, local):
        """``local`` updated with what the walk may have bound having stopped anywhere in ``nodes``."""
        possible = {}
        for node in nodes:
            for name, value in self._enum_bindings_in(node):
                possible.setdefault(name, []).append(value)
        anywhere = dict(local)
        for name, values in possible.items():
            anywhere[name] = self._join_enum_entries([local.get(name)] + values)
        return anywhere

    @staticmethod
    def _bind_other_names(nodes, local):
        """Binds the names the nodes bind in their scope other than by an import to none of the enum module's."""
        local.update(dict.fromkeys(scope_bindings(nodes), ''))

    @staticmethod
    def _declared_global(body):
        """The names a class body declares global, outside the scopes nested in it."""
        names = set()
        pending = list(body)
        while pending:
            node = pending.pop()
            if isinstance(node, ast.Global):
                names.update(node.names)
            elif not isinstance(node, SCOPE_NODES):
                pending.extend(ast.iter_child_nodes(node))
        return frozenset(names)

    def _enum_bindings_in(self, statement):
        """The names a node and the nodes in it bind in its scope, each with what one binding binds it to."""
        found = []
        pending = [statement]
        while pending:
            node = pending.pop()
            if isinstance(node, (ast.Import, ast.ImportFrom)):
                found.extend(self._enum_import_bindings(node).items())
                continue
            names = set()
            _bound_by(node, names)
            found.extend((name, '') for name in names)
            if not isinstance(node, SCOPE_NODES):
                # the body of a definition, a lambda or a comprehension binds names of its own scope
                pending.extend(ast.iter_child_nodes(node))
        return found

    @staticmethod
    def _enum_import_bindings(statement):
        """What an import binds its names to: a member of the enum module, the module, or neither."""
        bound = {}
        if isinstance(statement, ast.ImportFrom):
            from_enum = statement.module == 'enum' and statement.level == 0
            for alias in statement.names:
                if alias.name == '*':
                    if from_enum:
                        bound.update({name: f'enum.{name}' for name in enum.__all__})
                else:
                    bound[alias.asname or alias.name] = f'enum.{alias.name}' if from_enum else ''
        else:
            for alias in statement.names:
                bound[alias.asname or alias.name.split('.')[0]] = 'enum' if alias.name == 'enum' else ''
        return bound

    def _extract_enum_values(self, node):
        """
        Extract enum values from the class body.
        Supports both regular assignments and annotated assignments (``NAME: T = value``).
        """
        enum_values = []
        for item in node.body:
            target = None
            if isinstance(item, ast.Assign) and len(item.targets) == 1:
                target = item.targets[0]
            elif isinstance(item, ast.AnnAssign) and item.value is not None:
                target = item.target
            if isinstance(target, ast.Name):
                name = target.id
                if not name.startswith('_'):
                    enum_values.append(name)
        return enum_values

    def _is_annotated_name(self, node):
        """
        Whether an AST node names ``typing.Annotated``: the bare name, the qualified ``typing.Annotated``
        attribute, or a name bound by ``from typing import Annotated as ...``.
        """
        if isinstance(node, ast.Name):
            return node.id == 'Annotated' or self.imported_types.get(node.id) in ('typing.Annotated', 'typing_extensions.Annotated')
        if isinstance(node, ast.Attribute) and node.attr == 'Annotated' and isinstance(node.value, ast.Name):
            # typing.Annotated, typing_extensions.Annotated, or a module alias such as "import typing as t"
            module = self.imported_types.get(node.value.id, node.value.id)
            return module in ('typing', 'typing_extensions')
        return False

    def _is_annotated_subscript(self, node):
        """Whether an annotation is ``Annotated[...]`` under any of its spellings, or an alias of one."""
        node = self._alias_target(node)
        return isinstance(node, ast.Subscript) and self._is_annotated_name(node.value)

    def _collect_annotated_aliases(self, body):
        """
        The module-level aliases of ``Annotated[...]``: ``type Name = Annotated[...]`` (PEP 695),
        ``Name: TypeAlias = Annotated[...]`` and ``Name = Annotated[...]``. A parameter, attribute or field annotated
        with the alias carries the alias's metadata, so constraints are written once and reused.
        """
        aliases = {}
        type_alias = getattr(ast, 'TypeAlias', None)
        for statement in body:
            name = value = None
            if type_alias is not None and isinstance(statement, type_alias) and isinstance(statement.name, ast.Name) \
                    and not statement.type_params:
                name, value = statement.name.id, statement.value
            elif isinstance(statement, ast.AnnAssign) and isinstance(statement.target, ast.Name) and statement.value is not None \
                    and ast.unparse(statement.annotation) in ('TypeAlias', 'typing.TypeAlias', 'typing_extensions.TypeAlias'):
                name, value = statement.target.id, statement.value
            elif isinstance(statement, ast.Assign) and len(statement.targets) == 1 and isinstance(statement.targets[0], ast.Name):
                name, value = statement.targets[0].id, statement.value
            if name is not None and isinstance(value, ast.Subscript) and self._is_annotated_name(value.value):
                aliases[name] = value
        return aliases

    def _alias_target(self, node):
        """The ``Annotated[...]`` an annotation names through a module-level alias, else the annotation itself."""
        seen = set()
        while isinstance(node, ast.Name) and node.id in self.annotated_aliases and node.id not in seen:
            seen.add(node.id)
            node = self.annotated_aliases[node.id]
        return node

    def _parse_annotated_type(self, annotation_node):
        """
        Parse a typing.Annotated type annotation and extract the actual type and metadata decorators.
        Returns (type_annotation, decorators_list) where type_annotation is now a TypeRef
        """
        decorators = []
        type_annotation = TypeRef("object")  # default fallback
        annotation_node = self._alias_target(annotation_node)

        # Parse the Annotated subscript arguments
        if isinstance(annotation_node, ast.Subscript):
            # Check if it's Annotated[...] under any of its spellings
            if self._is_annotated_name(annotation_node.value):
                # Extract from AST nodes
                args = self._extract_subscript_args(annotation_node)
                if args:
                    type_annotation = self._parse_type(args[0]) or TypeRef("object")
                    # Remaining args are metadata
                    for metadata in args[1:]:
                        if isinstance(metadata, ast.Call):
                            decorator = self._parse_metadata_call(metadata)
                            if decorator:
                                decorators.append(decorator)
                        elif isinstance(metadata, ast.Name):
                            # Handle simple decorator names like NotBlank or Inject
                            decorator_reference = metadata.id
                            if (decorator_reference in self.annotation_instance_assignments
                                    and decorator_reference not in self.known_decorators
                                    and decorator_reference not in self.imported_types):
                                self.diagnostics.append(PythonDiagnostic.error(
                                    "annotation-alias",
                                    f"[{decorator_reference}] in Annotated[...] is a name bound to "
                                    f"[{self.annotation_instance_assignments[decorator_reference]}], not an annotation. "
                                    "Annotations are read from source and never evaluated, so this one would be "
                                    "dropped, taking any constraint it carries with it. Write the annotation inline.",
                                    self._span(metadata)
                                ))
                                continue
                            decorator = self.to_decorator_from_reference(decorator_reference)
                            decorators.append(decorator)
                        elif isinstance(metadata, ast.Attribute):
                            # Handle qualified decorator names like validation.NotBlank or Outer.Inner
                            decorators.append(self._parse_attribute_metadata(metadata, {}))
                        # For other metadata types (strings, numbers), we could handle them
                        # but for now, focus on decorator names and calls
                    type_annotation, decorators = self._select_java_type(type_annotation, decorators)
                else:
                    # Fallback to original annotation if no args
                    type_annotation = TypeRef(ast.unparse(annotation_node))
            else:
                # Not Annotated, fallback to original annotation
                type_annotation = TypeRef(ast.unparse(annotation_node))
        else:
            # Not a subscript, fallback to original annotation
            type_annotation = TypeRef(ast.unparse(annotation_node))

        return type_annotation, decorators

    def _select_java_type(self, type_annotation, decorators):
        """
        Apply an ``Annotated`` metadata argument that names the Java type of the annotated Python type
        rather than an annotation, as ``Instant`` does in ``Annotated[datetime, Instant]``. The Python type
        (the non-None member of a nullable union) is replaced by the Java type, and the argument is replaced
        by the PythonDateTime marker (dropped for LocalDateTime, the default).
        """
        members = [member for member in type_annotation.typeArguments() if not member.isNone()] \
            if type_annotation.isUnion() else [type_annotation]
        if len(members) != 1:
            return type_annotation, decorators
        alternatives = ALTERNATIVE_JAVA_TYPES.get(members[0].name())
        if not alternatives:
            return type_annotation, decorators
        for decorator in decorators:
            java_type = self._java_type_name(decorator.annotationName())
            if java_type in alternatives:
                remaining = [other for other in decorators if other is not decorator]
                if java_type != "java.time.LocalDateTime":
                    remaining.append(DecoratorDef("PythonDateTime", _PYTHON_DATETIME_ANNOTATION, None, {}, []))
                return _with_java_type(type_annotation, java_type), remaining
        return type_annotation, decorators

    def _java_type_name(self, name):
        """
        The qualified name of a Java type referenced by a simple name: a Java import such as
        ``from java.time import Instant`` reaches the processor as ``Instant = java.type("java.time.Instant")``.
        """
        if '.' in name:
            return name
        return self.java_type_assignments.get(name) or self.imported_types.get(name) or name

    def to_decorator_from_reference(self, decorator_reference):
        return self.to_decorator_from_reference_with_members(decorator_reference, {})

    def to_decorator_from_reference_with_members(self, decorator_reference, members):
        imported_name = self.imported_types.get(decorator_reference)
        known_decorator = self.known_decorators.get(decorator_reference)
        if imported_name and (known_decorator is None or known_decorator.annotationName() != imported_name):
            matching_decorator = find_known_decorator_by_annotation_name(self, imported_name)
            if matching_decorator is not None:
                decorator = DecoratorDef(decorator_reference, imported_name, matching_decorator.repeatedName(), members,
                                         matching_decorator.stereotypes())
            else:
                # Use the fully qualified name from the import
                decorator = DecoratorDef(decorator_reference, imported_name, None, members, [])
        elif known_decorator:
            # Use the fully qualified annotation name from the known decorator
            annotation_name = known_decorator.annotationName()
            repeated_name = known_decorator.repeatedName()
            decorator = DecoratorDef(decorator_reference, annotation_name, repeated_name, members,
                                     known_decorator.stereotypes())
        else:
            # Check if this is an imported type
            if imported_name:
                # Use the fully qualified name from the import
                decorator = DecoratorDef(decorator_reference, imported_name, None, members, [])
            else:
                # Not a known decorator or imported type, use as-is
                decorator = DecoratorDef(decorator_reference, decorator_reference, None, members, [])
        return decorator

    def _extract_subscript_args(self, subscript_node):
        """
        Extract arguments from a subscript AST node.
        """
        args = []
        slice_node = subscript_node.slice

        # Handle different slice formats
        if isinstance(slice_node, ast.Index):  # Python < 3.9
            slice_node = slice_node.value

        if isinstance(slice_node, ast.Tuple):
            args = slice_node.elts
        elif slice_node:  # Single argument
            args = [slice_node]

        return args

    def _resolve_dotted_name(self, parts):
        """
        Resolve a dotted name given as a list of parts, applying import alias mapping and
        micronaut -> io.micronaut normalization.
        """
        if not parts:
            return ""
        root = parts[0]
        tail = parts[1:]
        if tail and root in self.local_classes:
            nested_name = f"{root}${'$'.join(tail)}"
            return f"{self.package_name}.{nested_name}" if self.package_name else nested_name
        base = self.imported_types.get(root) or self.java_type_assignments.get(root, root)
        if root in self.java_keyword_method_aliases:
            tail = [self._java_keyword_member_name(root, part) for part in tail]
        if len(tail) == 1:
            nested_type = self.java_type_assignments.get(tail[0])
            if nested_type and (
                # a root that is not a known name; an imported module (import pathlib) maps to itself too, and
                # pathlib.Path is not the Path this module defines
                (base == root and root not in self.imported_types)
                or nested_type.startswith(f"{base}.")
                or nested_type.startswith(f"{base}$")
            ):
                return nested_type
        full = ".".join([base] + tail) if tail else base
        if full.startswith("micronaut.") or full.startswith("io.micronaut."):
            full = self._to_java_import_module(full)
        if full.startswith("micronaut."):
            full = f"io.{full}"
        return full

    def _to_java_import_module(self, module_name):
        """
        Convert Python-safe Java package segments such as async_ back to async.
        """
        return ".".join(
            part[:-1] if part.endswith("_") and keyword.iskeyword(part[:-1]) else part
            for part in module_name.split(".")
        )

    def _resolve_local_type_name(self, type_name):
        nested_type = self.current_class_nested_types.get(type_name)
        if nested_type:
            return nested_type
        if type_name in self.local_classes:
            return f"{self.package_name}.{type_name}" if self.package_name else type_name
        return None

    def _parse_forward_reference_type(self, type_name):
        if not isinstance(type_name, str) or not type_name.strip():
            return None
        try:
            parsed = ast.parse(type_name, mode='eval').body
        except (SyntaxError, ValueError):
            return None
        if isinstance(parsed, ast.Constant) and parsed.value == type_name:
            return None
        return parsed

    def _extract_type_name(self, type_node):
        """
        Extract a type name from an AST type node.
        Handles quoted strings by unquoting them and qualifying local class names.
        """
        if isinstance(type_node, ast.Constant):
            # Handle string literals like 'Engine' or "Engine"
            if isinstance(type_node.value, str):
                type_name = type_node.value
                parsed_type = self._parse_forward_reference_type(type_name)
                if parsed_type is not None:
                    return self._extract_type_name(parsed_type)
                # Check if this is a local class and qualify it
                local_name = self._resolve_local_type_name(type_name)
                if local_name:
                    return local_name
                return self._resolve_bound_type_name(type_name)
        elif isinstance(type_node, ast.Name):
            # Check if this is a local class
            local_name = self._resolve_local_type_name(type_node.id)
            if local_name:
                return local_name
            return self._resolve_bound_type_name(type_node.id)
        elif isinstance(type_node, ast.Attribute):
            # Handle qualified names like typing.List
            names = []
            current = type_node
            while isinstance(current, ast.Attribute):
                names.insert(0, current.attr)
                current = current.value
            if isinstance(current, ast.Name):
                names.insert(0, current.id)
            return self._resolve_dotted_name(names)
        elif isinstance(type_node, ast.Subscript):
            # Handle generic types like List[SomeClass] or Dict[str, SomeClass]
            base_name = self._extract_type_name(type_node.value)  # e.g., "List"

            # Process the subscript arguments
            args = self._extract_subscript_args(type_node)
            if args:
                # Recursively extract type names for each argument
                arg_names = [self._extract_type_name(arg) for arg in args]
                return f"{base_name}[{', '.join(arg_names)}]"
            else:
                return base_name
        elif isinstance(type_node, ast.BinOp) and isinstance(type_node.op, ast.BitOr):
            # Handle union types like X | Y, extract non-None types
            return self._extract_union_type(type_node)
        elif self._java_type_call_name(type_node) is not None:
            return self._java_type_call_name(type_node)
        else:
            return ast.unparse(type_node)

    def _resolve_bound_type_name(self, type_name):
        imported_name = self.imported_types.get(type_name)
        if imported_name and imported_name.startswith("typing."):
            return imported_name
        assigned_name = self.java_type_assignments.get(type_name)
        if assigned_name:
            return assigned_name
        if imported_name:
            return imported_name
        return type_name

    def _extract_union_type(self, type_node):
        """
        Extract type from union, removing None types.
        For unions like X | Y | None, returns X | Y.
        For unions like X | None, returns X.
        """
        if isinstance(type_node, ast.BinOp) and isinstance(type_node.op, ast.BitOr):
            left = self._extract_union_type(type_node.left)
            right = self._extract_union_type(type_node.right)
            types = []
            if left and left != 'None':
                types.append(left)
            if right and right != 'None':
                types.append(right)
            return ' | '.join(types) if types else 'object'
        else:
            return self._extract_type_name(type_node)

    def _is_nullable_union_type(self, type_node):
        """
        Check if type annotation represents a nullable union type.
        Returns True if the type contains None in a union.
        """
        if isinstance(type_node, ast.BinOp) and isinstance(type_node.op, ast.BitOr):
            left_nullable = self._is_nullable_union_type(type_node.left)
            right_nullable = self._is_nullable_union_type(type_node.right)
            if left_nullable or right_nullable:
                return True
            left = self._extract_type_name(type_node.left)
            right = self._extract_type_name(type_node.right)
            return left == 'None' or right == 'None'
        elif isinstance(type_node, ast.Subscript) and self._is_typing_union_name(self._extract_type_name(type_node.value)):
            # Union[str, None]
            return any(self._is_nullable_union_type(arg) for arg in self._extract_subscript_args(type_node))
        elif isinstance(type_node, ast.Name):
            return type_node.id == 'None'
        elif isinstance(type_node, ast.Constant) and type_node.value is None:
            return True
        return False

    def _is_typing_union_name(self, type_name):
        return type_name in ("Union", "typing.Union")

    def _is_nullable_type_annotation(self, type_annotation):
        """
        Check if a type annotation represents a nullable type.
        This checks for union types containing None.
        """
        if isinstance(type_annotation, str):
            # Legacy string handling
            return type_annotation == 'None' or any(part.strip() == 'None' for part in type_annotation.split('|'))
        elif hasattr(type_annotation, 'name'):
            # TypeRef object: None itself or a union containing None; a nullable type argument
            # (list[str | None]) makes the elements nullable, not the attribute
            return type_annotation.isNone() or type_annotation.isNullableUnion()
        else:
            return False

    def _parse_attribute_metadata(self, attribute_node, members):
        """
        Parse qualified ``Annotated[...]`` metadata such as ``validation.NotBlank`` or the nested annotation
        ``Outer.Inner`` into a DecoratorDef, resolving the qualifier through the imports and generated
        decorators of the module.
        """
        names = []
        current = attribute_node
        while isinstance(current, ast.Attribute):
            names.insert(0, current.attr)
            current = current.value
        if isinstance(current, ast.Name):
            names.insert(0, current.id)
        else:
            names.insert(0, ast.unparse(current))
        resolved_name = self._resolve_dotted_name(names)
        known_decorator = find_known_decorator_by_annotation_name(self, resolved_name)
        if known_decorator is not None:
            return DecoratorDef(names[-1], known_decorator.annotationName(), known_decorator.repeatedName(), members,
                                known_decorator.stereotypes())
        return DecoratorDef(names[-1], resolved_name, None, members, [])

    def _parse_metadata_call(self, call_node):
        """
        Parse a metadata call like Gt(0) or Outer.Inner(0) into a DecoratorDef.
        """
        if isinstance(call_node, ast.Call) and isinstance(call_node.func, (ast.Name, ast.Attribute)):
            decorator_name = ast.unparse(call_node.func)
            # Extract arguments
            members = {}

            # For positional args
            for i, arg in enumerate(call_node.args):
                member_name = 'value' if i == 0 else f'arg{i}'
                members[member_name] = convert_annotation_member_value(decorator_name, member_name, arg, self)

            # For keyword args
            for kw in call_node.keywords:
                if kw.arg:
                    member_name = normalize_python_keyword_alias(kw.arg)
                    members[member_name] = convert_annotation_member_value(decorator_name, member_name, kw.value, self)

            if isinstance(call_node.func, ast.Attribute):
                return self._parse_attribute_metadata(call_node.func, members)
            # Create DecoratorDef with annotationName = name (assuming it's a Micronaut annotation)
            return self.to_decorator_from_reference_with_members(call_node.func.id, members)

        return None

    def _parse_property_decorators(self, func_node):
        """
        Parse property decorators from a function node.
        Returns (property_name, property_type) if this is a property decorator, None otherwise.
        property_type can be 'getter', 'setter', or 'deleter'
        """
        for decorator in func_node.decorator_list:
            if isinstance(decorator, ast.Name) and decorator.id == "property":
                # This is a @property getter
                return func_node.name, "getter"
            elif isinstance(decorator, ast.Attribute):
                # Handle @property.setter or @property.deleter
                if isinstance(decorator.value, ast.Name) and decorator.value.id == func_node.name:
                    if decorator.attr == "setter":
                        return func_node.name, "setter"
                    elif decorator.attr == "deleter":
                        return func_node.name, "deleter"
        return None

    def _is_python_property_decorator(self, decorator, func_name):
        if isinstance(decorator, ast.Name) and decorator.id == "property":
            return True
        if isinstance(decorator, ast.Attribute):
            return (
                decorator.attr in ("setter", "deleter")
                and isinstance(decorator.value, ast.Name)
                and decorator.value.id == func_name
            )
        return False

    def _handle_property_function(self, property_name, property_type, func_node):
        """
        Handle a property function (getter, setter, or deleter).
        Creates or updates PropertyDef instances in self.current_class_properties.
        """
        if property_name not in self.current_class_properties:
            # Create new property, located at its first accessor
            self.current_class_properties[property_name] = PropertyDef(property_name).withSpan(self._span(func_node))

        property_def = self.current_class_properties[property_name]

        # Parse function arguments and return type
        arguments = self.parse_function_arguments(func_node)
        return_type_annotation = self.parse_function_return_type(func_node)
        func_doc = self._extract_docstring(func_node)

        decorators = [
            dec
            for d in func_node.decorator_list
            if not self._is_python_property_decorator(d, func_node.name)
            and (dec := decorator_to_function(self, d)) is not None
        ]

        is_abstract = is_abstract_method(func_node)
        is_static = is_static_method(func_node)

        func_def = JavaFuncDef(func_node.name, arguments, decorators, return_type_annotation, "", [], func_doc, is_abstract, is_static, False, has_return_value(func_node), is_placeholder_method(func_node), None).withSpan(self._span(func_node))

        # Update the property based on type
        if property_type == "getter":
            property_def = property_def.withGetter(func_def)
        elif property_type == "setter":
            property_def = property_def.withSetter(func_def)
        elif property_type == "deleter":
            property_def = property_def.withDeleter(func_def)

        self.current_class_properties[property_name] = property_def

    def _parse_type_params(self, node):
        """
        Parse type parameters from an ast.ClassDef node.
        Returns a list of TypeVar objects.
        Handles both Python 3.12+ type_params and Generic[T] syntax.
        """
        type_params = []

        def add_type_var(name):
            if any(existing.name() == name for existing in type_params):
                return
            type_var = self.type_vars.get(name)
            if type_var is not None:
                type_params.append(type_var)

        # Check if the node has type_params (Python 3.12+)
        if hasattr(node, 'type_params') and node.type_params:
            for type_param in node.type_params:
                if isinstance(type_param, ast.TypeVar):
                    # Extract name
                    name = type_param.name

                    # Extract bound if present
                    bound = None
                    if type_param.bound is not None:
                        bound = self._extract_type_name(type_param.bound)

                    # Extract constraints (for TypeVar with constraints)
                    constraints = []
                    if hasattr(type_param, 'constraints') and type_param.constraints:
                        for constraint in type_param.constraints:
                            constraint_name = self._extract_type_name(constraint)
                            constraints.append(constraint_name)

                    # Create TypeVar object
                    type_var = TypeVar(name, bound, constraints)
                    type_params.append(type_var)
        else:
            # Check for Generic[T] syntax in bases (Python < 3.12). A Generic[...] base fixes the order of the type
            # parameters, whatever the other bases name before it: class C(Base[B, A], Generic[A, B]) is C<A, B>
            generic_bases = [base for base in node.bases if isinstance(base, ast.Subscript)
                             and isinstance(base.value, ast.Name) and base.value.id == 'Generic']
            for base in (generic_bases or node.bases):
                if isinstance(base, ast.Subscript):
                    # Check if it's Generic[...]
                    if isinstance(base.value, ast.Name) and base.value.id == 'Generic':
                        # Extract type arguments from Generic[T1, T2, ...]
                        args = self._extract_subscript_args(base)
                        for arg in args:
                            if isinstance(arg, ast.Name):
                                # Simple TypeVar reference like T
                                name = arg.id
                                type_var = self.type_vars.get(name) or TypeVar(name, None, [])
                                if not any(existing.name() == name for existing in type_params):
                                    type_params.append(type_var)
                            elif isinstance(arg, ast.Call) and isinstance(arg.func, ast.Name) and arg.func.id == 'TypeVar':
                                # TypeVar call like TypeVar('T', bound=SomeType)
                                type_var = self._parse_type_var_call(arg)
                                if type_var and not any(existing.name() == type_var.name() for existing in type_params):
                                    type_params.append(type_var)
                    else:
                        for arg in self._extract_subscript_args(base):
                            if isinstance(arg, ast.Name):
                                add_type_var(arg.id)

        return type_params

    def _parse_function_type_params(self, func_node):
        """
        Parse type parameters from an ast.FunctionDef node.
        Returns a list of TypeVar objects.
        Handles Python 3.12+ type_params syntax and older syntax by parsing from type annotations.
        """
        type_params = []

        # Check if the function node has type_params (Python 3.12+)
        if hasattr(func_node, 'type_params') and func_node.type_params:
            for type_param in func_node.type_params:
                if isinstance(type_param, ast.TypeVar):
                    # Extract name
                    name = type_param.name

                    # Extract bound if present
                    bound = None
                    if type_param.bound is not None:
                        bound = self._extract_type_name(type_param.bound)

                    # Extract constraints (for TypeVar with constraints)
                    constraints = []
                    if hasattr(type_param, 'constraints') and type_param.constraints:
                        for constraint in type_param.constraints:
                            constraint_name = self._extract_type_name(constraint)
                            constraints.append(constraint_name)

                    # Create TypeVar object
                    type_var = TypeVar(name, bound, constraints)
                    type_params.append(type_var)
        else:
            # Try to parse type parameters from function annotations (fallback for older Python)
            type_params = self._parse_type_params_from_annotations(func_node)

        return type_params

    def _parse_type_params_from_annotations(self, func_node):
        """
        Parse type parameters from function annotations by looking for TypeVar usage.
        This is a fallback for Python versions that don't support type_params.
        """
        type_params = []

        # Look for type parameters in the function signature by examining type annotations
        # For Python versions before PEP 695 support, module-level TypeVar
        # assignments are referenced from parameter and return annotations.
        seen = set()
        class_type_param_names = set()
        if self.current_class is not None:
            for type_param in self.current_class.typeParams():
                class_type_param_names.add(type_param.name())

        def collect(annotation):
            if annotation is None:
                return
            for child in ast.walk(annotation):
                if isinstance(child, ast.Name):
                    type_var = self.type_vars.get(child.id)
                    if type_var is not None and child.id not in seen and child.id not in class_type_param_names:
                        seen.add(child.id)
                        type_params.append(type_var)

        for arg in getattr(func_node.args, "posonlyargs", []):
            collect(arg.annotation)
        for arg in func_node.args.args:
            collect(arg.annotation)
        for arg in func_node.args.kwonlyargs:
            collect(arg.annotation)
        if func_node.args.vararg is not None:
            collect(func_node.args.vararg.annotation)
        if func_node.args.kwarg is not None:
            collect(func_node.args.kwarg.annotation)
        collect(func_node.returns)

        # Check if the function name contains type parameters (e.g., def func[S](...))
        func_name = func_node.name

        if '[' in func_name and func_name.endswith(']'):
            # Extract type parameter names from function name
            # e.g., "singleton_list[S]" -> ["S"]
            bracket_content = func_name.split('[', 1)[1].rstrip(']')
            if bracket_content:
                param_names = [name.strip() for name in bracket_content.split(',')]
                for param_name in param_names:
                    # Create TypeVar objects for each parameter name
                    if param_name and param_name not in seen:
                        seen.add(param_name)
                        type_params.append(self.type_vars.get(param_name) or TypeVar(param_name, None, []))

        return type_params

    def _parse_type_var_call(self, call_node):
        """
        Parse a TypeVar call like TypeVar('T', bound=SomeType) into a TypeVar object.
        Returns a TypeVar object or None if parsing fails.
        """
        if not (isinstance(call_node, ast.Call) and isinstance(call_node.func, ast.Name) and call_node.func.id == 'TypeVar'):
            return None

        # Extract arguments
        args = call_node.args
        kwargs = {kw.arg: kw.value for kw in call_node.keywords if kw.arg}

        # First argument should be the name (string literal)
        name = None
        if args and len(args) >= 1:
            try:
                name = ast.literal_eval(args[0])
            except _LITERAL_EVAL_ERRORS:
                return None

        if not name or not isinstance(name, str):
            return None

        # Extract bound
        bound = None
        if 'bound' in kwargs:
            bound = self._extract_type_name(kwargs['bound'])
        elif len(args) >= 2:
            bound = self._extract_type_name(args[1])

        # Extract constraints
        constraints = []
        if 'constraints' in kwargs:
            # constraints should be a list/tuple
            constraint_node = kwargs['constraints']
            if isinstance(constraint_node, (ast.List, ast.Tuple)):
                for item in constraint_node.elts:
                    constraint_name = self._extract_type_name(item)
                    constraints.append(constraint_name)

        return TypeVar(name, bound, constraints)

    def _parse_base_class(self, base_node):
        """
        Parse a base class AST node and return a TypeDef.
        Handles simple names like 'str' and subscripted types like 'MyBase[str]'.
        """
        base = self._parse_type(base_node)
        if isinstance(base_node, ast.Name) and self._resolve_local_type_name(base_node.id):
            return base
        name = base.name()
        # Resolve imports and local classes first: a user-defined RuntimeError is not a builtin.
        builtin_name = name.removeprefix("builtins.")
        if "." not in builtin_name and "$" not in builtin_name:
            builtin = getattr(builtins, builtin_name, None)
            if isinstance(builtin, type) and issubclass(builtin, Exception):
                return TypeRef("builtins." + builtin_name, base.typeArguments(), base.typeUseDecorators(), True)
        return base

    def _current_class_is_protocol(self):
        """
        Returns True if the current class directly extends typing.Protocol.
        """
        if self.current_class is None:
            return False
        for base in self.current_class.bases():
            if is_protocol_type_name(base.name()):
                return True
        return False

    def _current_class_is_abc(self):
        """
        Returns True if the current class directly extends abc.ABC.
        """
        if self.current_class is None:
            return False
        for base in self.current_class.bases():
            if is_abc_type_name(base.name()):
                return True
        return False


    def _parse_type(self, type_node):
        """
        Parse a type AST node and return a TypeDef.
        Handles simple names, qualified names, and subscripted types recursively.
        """
        if isinstance(type_node, ast.Name):
            # Simple type like 'str' or 'MyBase'
            name = self._extract_type_name(type_node)
            return TypeRef(name)
        elif isinstance(type_node, ast.Attribute):
            # Qualified type like 'module.MyClass'
            name = self._extract_type_name(type_node)
            return TypeRef(name)
        elif isinstance(type_node, ast.Constant):
            # Handle string literals (forward references) like "Engine"
            if isinstance(type_node.value, str):
                parsed_type = self._parse_forward_reference_type(type_node.value)
                if parsed_type is not None:
                    return self._parse_type(parsed_type)
                name = self._extract_type_name(type_node)
                return TypeRef(name)
            else:
                # Fallback for other constant types
                name = str(type_node.value)
                return TypeRef(name)
        elif isinstance(type_node, ast.Subscript):
            # Generic type like 'MyBase[str]' or 'dict[str, int]'
            base_name = self._extract_type_name(type_node.value)
            if self._is_annotated_name(type_node.value):
                parsed_type, parsed_decorators = self._parse_annotated_type(type_node)
                if parsed_type:
                    return TypeRef(parsed_type.name(), parsed_type.typeArguments(), parsed_decorators)
                return TypeRef("object")
            type_args = self._extract_subscript_args(type_node)
            # Recursively parse each type argument
            type_arg_defs = [self._parse_type(arg) for arg in type_args]
            if self._is_typing_union_name(base_name):
                # Union[str, None] is str | None
                return TypeRef.unionOf(type_arg_defs)
            return TypeRef(base_name, type_arg_defs)
        elif isinstance(type_node, ast.BinOp) and isinstance(type_node.op, ast.BitOr):
            # PEP 604 unions stay structured: TypeRef("|", [members...]), None included, so the Java
            # side can box primitives and mark the element nullable without parsing strings.
            return TypeRef.unionOf([self._parse_type(member) for member in self._union_members(type_node)])
        elif self._java_type_call_name(type_node) is not None:
            # An inline java.type("a.b.C") base names the Java type directly
            return TypeRef(self._java_type_call_name(type_node))
        else:
            # Fallback for other expression types
            return TypeRef(ast.unparse(type_node))

    def _java_type_call_name(self, node):
        """
        The class name of an inline ``java.type("a.b.C")`` call, or None for any other node.
        """
        if not (isinstance(node, ast.Call) and isinstance(node.func, ast.Attribute)):
            return None
        if not (isinstance(node.func.value, ast.Name) and node.func.value.id == 'java' and node.func.attr == 'type'):
            return None
        if len(node.args) != 1 or node.keywords:
            return None
        argument = node.args[0]
        if isinstance(argument, ast.Constant) and isinstance(argument.value, str):
            return argument.value
        return None

    def _union_members(self, type_node):
        """
        The members of a PEP 604 union, flattened left to right.
        """
        if isinstance(type_node, ast.BinOp) and isinstance(type_node.op, ast.BitOr):
            return self._union_members(type_node.left) + self._union_members(type_node.right)
        return [type_node]

    def _track_java_type_assignments(self, node):
        """
        Track assignments that look like java.type() calls.
        This helps resolve fully qualified names for imported Java types.
        """
        if len(node.targets) == 1 and isinstance(node.targets[0], ast.Name):
            var_name = node.targets[0].id
            # Check if the value is a call to java.type()
            if isinstance(node.value, ast.Call) and isinstance(node.value.func, ast.Attribute):
                if (isinstance(node.value.func.value, ast.Name) and
                    node.value.func.value.id == 'java' and
                    node.value.func.attr == 'type' and
                    len(node.value.args) == 1):
                    # Extract the string value using ast.literal_eval which handles both Constant and Str
                    try:
                        full_qualified_name = ast.literal_eval(node.value.args[0])
                        if isinstance(full_qualified_name, str):
                            self.java_type_assignments[var_name] = full_qualified_name
                            self._track_java_keyword_method_aliases(var_name, full_qualified_name, explicit_java_type=True)
                    except (ValueError, TypeError):
                        # Fallback to manual extraction for edge cases
                        arg_node = node.value.args[0]
                        if hasattr(arg_node, 'value') and isinstance(arg_node.value, str):
                            self.java_type_assignments[var_name] = arg_node.value
                            self._track_java_keyword_method_aliases(var_name, arg_node.value, explicit_java_type=True)

    def _track_type_var_assignment(self, node):
        """
        Track module-level TypeVar assignments so pre-PEP 695 function generic
        annotations such as `def build() -> Cache[K, V]` expose method type
        variables to Micronaut.
        """
        if self.current_class is not None or len(node.targets) != 1 or not isinstance(node.targets[0], ast.Name):
            return
        type_var = self._parse_type_var_call(node.value)
        if type_var is not None:
            self.type_vars[node.targets[0].id] = type_var

    def _track_java_keyword_method_aliases(self, var_name, full_qualified_name, explicit_java_type=False):
        if explicit_java_type:
            self.java_keyword_method_aliases[var_name] = PYTHON_KEYWORD_METHOD_ALIASES
            return
        if self.visitor_context is None:
            return
        class_element = self.visitor_context.getClassElement(full_qualified_name).orElse(None)
        if class_element is None:
            return
        self.java_keyword_method_aliases[var_name] = PYTHON_KEYWORD_METHOD_ALIASES

    def _java_keyword_member_name(self, root, member_name):
        aliases = self.java_keyword_method_aliases.get(root)
        if aliases is None:
            return member_name
        return aliases.get(member_name, member_name)

    def _extract_docstring(self, node):
        """
        Extract the docstring from a class or function node.
        In Python AST, docstrings are the first statement if it's a string literal.
        The docstring is rendered the way ``inspect.getdoc`` renders it: without the
        indentation of the source and the blank lines around the text, so that the
        documentation of a class reads like that of an attribute.
        """
        if hasattr(node, 'body') and node.body:
            first_stmt = node.body[0]
            if isinstance(first_stmt, ast.Expr) and isinstance(first_stmt.value, ast.Constant):
                # Python 3.8+ uses ast.Constant for string literals
                if isinstance(first_stmt.value.value, str):
                    return _cleandoc(first_stmt.value.value)
        return None

    def parse_function_arguments(self, func_node):
        """
        Parse the arguments of an ast.FunctionDef node and return ArgumentsDef.
        """
        # positional-only parameters come first and share the defaults with the others
        args_list = func_node.args.posonlyargs + func_node.args.args
        defaults = func_node.args.defaults

        # Only the last len(defaults) arguments have defaults
        num_no_defaults = len(args_list) - len(defaults)
        default_values = [None] * num_no_defaults + defaults

        # Skip 'self' parameter for instance methods (methods inside classes)
        # Check if this is an instance method by looking for a 'self' parameter
        skip_self = (len(args_list) > 0 and args_list[0].arg == 'self')

        # Extract parameter documentation from docstring
        param_docs = extract_parameter_documentation(func_node)

        arguments = []
        for i, arg in enumerate(args_list):
            arg_name = arg.arg

                    # Skip self parameter for instance methods
            if skip_self and arg_name == 'self':
                continue

            # Extract type annotation if present
            annotation = ""
            type_annotation = None
            decorators = []
            if hasattr(arg, 'annotation') and arg.annotation is not None:
                try:
                    annotation = ast.unparse(arg.annotation)
                except AttributeError:
                    annotation = ast.dump(arg.annotation)

                # Check for typing.Annotated and extract decorators from metadata
                if self._is_annotated_subscript(arg.annotation):
                    parsed_type, parsed_decorators = self._parse_annotated_type(arg.annotation)
                    type_annotation = parsed_type   # Use extracted type for typeAnnotation
                    decorators = parsed_decorators  # Add any decorators found
                else:
                    # Parse type into TypeRef structure
                    type_annotation = self._parse_type(arg.annotation)

                # Check for nullable union types and add @Nullable decorator
                if self._is_nullable_union_type(arg.annotation):
                    nullable_decorator = DecoratorDef("Nullable", "jakarta.annotation.Nullable", None, {}, [])
                    decorators.append(nullable_decorator)


            # Get default value
            default_value = default_values[i]
            has_default = i >= num_no_defaults
            # a default that calls annotations (content_type: str = Header(), q: str = NotBlank() & Size(max=50))
            # is a marker: it annotates the parameter, which has no default on the Java side
            injected = False
            markers = self._annotation_marker_decorators(default_value) if default_value is not None else None
            if markers:
                decorators.extend(markers)
                default_value = None
                has_default = False
                if any(marker.annotationName() == 'jakarta.inject.Inject' for marker in markers):
                    injected = self._declare_injected_argument(func_node, arg, type_annotation, markers)
            if default_value is not None:
                try:
                    # Try to evaluate the value
                    default_value = ast.literal_eval(default_value)
                except _LITERAL_EVAL_ERRORS:
                    default_value = None

            # Get parameter documentation
            param_doc = param_docs.get(arg_name, None)

            argument = ArgumentDef.of(arg_name, annotation, type_annotation, default_value, has_default, decorators, param_doc).withSpan(self._span(arg))
            arguments.append(argument.withInjected(True) if injected else argument)

        vararg = func_node.args.vararg
        if vararg is not None:
            # `*args` collects the remaining positional arguments: it is exposed to Java as a
            # varargs array of the annotated element type (or Object when unannotated).
            annotation = ""
            type_annotation = None
            decorators = []
            if vararg.annotation is not None:
                annotation = ast.unparse(vararg.annotation)
                if self._is_annotated_subscript(vararg.annotation):
                    type_annotation, decorators = self._parse_annotated_type(vararg.annotation)
                else:
                    type_annotation = self._parse_type(vararg.annotation)
            param_doc = param_docs.get(vararg.arg, None)
            arguments.append(
                ArgumentDef.of(vararg.arg, annotation, type_annotation, None, False, decorators, param_doc).withVariadic(True).withSpan(self._span(vararg))
            )

        return ArgumentsDef.of(arguments)

    def parse_function_return_type(self, func_node):
        """
        Parse the return type annotation of an ast.FunctionDef node and return a ReturnDef.
        """
        if hasattr(func_node, 'returns') and func_node.returns is not None:
            # Check for typing.Annotated and extract decorators from metadata
            if self._is_annotated_subscript(func_node.returns):
                parsed_type, parsed_decorators = self._parse_annotated_type(func_node.returns)
                return ReturnDef.of(parsed_type, parsed_decorators)
            else:
                # Parse type into TypeRef structure
                type_annotation = self._parse_type(func_node.returns)
                return ReturnDef.of(type_annotation)

        return ReturnDef.none()


def find_known_decorator_by_annotation_name(visitor, annotation_name):
    nested_annotation_name = to_nested_annotation_name(annotation_name)
    for decorator in visitor.known_decorators.values():
        if decorator.annotationName() == annotation_name or decorator.annotationName() == nested_annotation_name:
            return decorator
    return None

def to_nested_annotation_name(annotation_name):
    if annotation_name is None or "$" in annotation_name:
        return annotation_name
    last_dot = annotation_name.rfind(".")
    if last_dot < 0:
        return annotation_name
    return annotation_name[:last_dot] + "$" + annotation_name[last_dot + 1:]

def is_nested_annotation_member_import(visitor, annotation_name):
    if visitor is None or annotation_name is None:
        return False
    parent_name = annotation_name.rsplit('.', 1)[0] if '.' in annotation_name else None
    if not parent_name:
        return False
    visitor_context = getattr(visitor, 'visitor_context', None)
    if visitor_context is None:
        return False
    try:
        class_element = visitor_context.getClassElement(parent_name).orElse(None)
        return class_element is not None and class_element_is_annotation_type(class_element)
    except Exception:
        return False

def decorator_to_function(visitor, node):
    """
    The DecoratorDef a decorator expression resolves to, located at that expression, or None when the
    expression is not a decorator the processor knows.
    """
    decorator = _resolve_decorator(visitor, node)
    if decorator is None or visitor is None or not hasattr(visitor, "_span"):
        return decorator
    span = visitor._span(node)
    return decorator.withSpan(span) if span is not None else decorator


def _resolve_decorator(visitor, node):
    match node:
        # when only a decorator is specified it is represented as ast.Name with an ID
        case ast.Name():
            imported_name = visitor.imported_types.get(node.id)
            decorator_declaration = visitor.known_decorators.get(node.id)
            if imported_name and (decorator_declaration is None or decorator_declaration.annotationName() != imported_name):
                matching_decorator = find_known_decorator_by_annotation_name(visitor, imported_name)
                if matching_decorator is not None:
                    return matching_decorator
                return DecoratorDef(node.id, imported_name, None, {}, [])
            elif decorator_declaration is not None:
                return decorator_declaration
            else:
                # Check if this is an imported Micronaut/jakarta.inject annotation
                if imported_name:
                    # Create a DecoratorDef for the Micronaut/jakarta.inject annotation
                    return DecoratorDef(node.id, imported_name, None, {}, [])
                else:
                    # If not a known micronaut decorator, treat as direct annotation
                    return None
        case ast.Attribute():
            # Handle qualified decorator names like alias.Decorator used without parentheses
            names = []
            current = node
            while isinstance(current, ast.Attribute):
                names.insert(0, current.attr)
                current = current.value
            if isinstance(current, ast.Name):
                names.insert(0, current.id)
            simple_name = names[-1] if names else None
            # Resolve through visitor alias mapping if available
            resolved_name = '.'.join(names)
            if visitor is not None and hasattr(visitor, '_resolve_dotted_name'):
                resolved_name = visitor._resolve_dotted_name(names)
            known_decorator = find_known_decorator_by_annotation_name(visitor, resolved_name) if visitor is not None else None
            if known_decorator is not None:
                # A nested annotation of a generated decorator (@Outer.Inner) keeps that decorator's metadata
                return DecoratorDef(simple_name or resolved_name, known_decorator.annotationName(),
                                    known_decorator.repeatedName(), {}, known_decorator.stereotypes())
            return DecoratorDef(simple_name or resolved_name, resolved_name, None, {}, [])
        # when a decorator takes argument values it is represented by ast.Call
        # here we parse out the constants to the call and set them as the named
        # values to the decorator
        case ast.Call():
            # Support both simple names and qualified attributes as decorator functions
            # Determine decorator simple name and resolved annotation name
            imported_name = None
            if isinstance(node.func, ast.Name):
                decorator_name = node.func.id
                decorator_declaration = visitor.known_decorators.get(decorator_name)
                resolved_decorator_fqn = None
                if visitor is not None:
                    # Try imported types first, then java.type assignments
                    imported_name = visitor.imported_types.get(decorator_name)
                    resolved_decorator_fqn = imported_name or visitor.java_type_assignments.get(decorator_name, decorator_name)
            elif isinstance(node.func, ast.Attribute):
                # Build qualified name parts for alias resolution
                names = []
                current = node.func
                while isinstance(current, ast.Attribute):
                    names.insert(0, current.attr)
                    current = current.value
                if isinstance(current, ast.Name):
                    names.insert(0, current.id)
                decorator_name = names[-1] if names else ''
                decorator_declaration = visitor.known_decorators.get(decorator_name)
                resolved_decorator_fqn = '.'.join(names)
                if visitor is not None and hasattr(visitor, '_resolve_dotted_name'):
                    resolved_decorator_fqn = visitor._resolve_dotted_name(names)
                if decorator_declaration is None:
                    decorator_declaration = find_known_decorator_by_annotation_name(visitor, resolved_decorator_fqn)
            else:
                # Unknown node.func form; fallback
                decorator_name = getattr(getattr(node.func, 'id', None), '__str__', lambda: '')() or 'unknown'
                decorator_declaration = visitor.known_decorators.get(decorator_name)
                resolved_decorator_fqn = decorator_name

            if imported_name and (decorator_declaration is None or decorator_declaration.annotationName() != imported_name):
                decorator_declaration = find_known_decorator_by_annotation_name(visitor, imported_name)

            if decorator_declaration is not None:
                members = extract_call_arguments_with_defaults(decorator_declaration, node, visitor, decorator_declaration.annotationName())
                return DecoratorDef(
                    decorator_name,
                    decorator_declaration.annotationName(),
                    decorator_declaration.repeatedName(),
                    members,
                    decorator_declaration.stereotypes()
                )
            else:
                # Direct annotation or Java annotation used as a decorator
                members = extract_call_arguments_with_defaults(None, node, visitor, resolved_decorator_fqn)
                # Resolve names in member values
                resolved_members = {}
                for key, value in members.items():
                    if isinstance(value, str):
                        if visitor is not None:
                            imported_name = visitor.imported_types.get(value)
                            if imported_name:
                                resolved_members[key] = imported_name
                                continue
                            resolved_value = visitor.java_type_assignments.get(value, value)
                            if resolved_value == value:
                                local_value = visitor._resolve_local_type_name(value) if hasattr(visitor, '_resolve_local_type_name') else None
                                if local_value:
                                    resolved_value = local_value
                            resolved_members[key] = resolved_value
                        else:
                            resolved_members[key] = value
                    else:
                        resolved_members[key] = value

                # resolved_decorator_fqn may be None for simple names
                if resolved_decorator_fqn is None:
                    resolved_decorator_fqn = decorator_name
                    if visitor is not None:
                        resolved_decorator_fqn = visitor.imported_types.get(decorator_name) or visitor.java_type_assignments.get(decorator_name, decorator_name)

                return DecoratorDef(decorator_name, resolved_decorator_fqn, None, resolved_members, [])
        case _:
            return None

def _current_class_constant_key(visitor, name):
    """
    The key under which a constant of the class being visited is tracked, or None outside a class.
    """
    current_class = getattr(visitor, 'current_class', None)
    if current_class is None:
        return None
    return f"{current_class.name().replace('$', '.')}.{name}"


def convert_ast_value(node, visitor=None):
    """
    Convert an AST node to a Python value, handling complex expressions like lists.
    If visitor is provided, resolve Java type names to fully qualified names and Java constants to their values.
    """
    # Handle different AST node types first, before trying ast.literal_eval
    if isinstance(node, ast.Name):
        # Class references - check if this is a type that should be resolved
        name = node.id
        if visitor is not None:
            if hasattr(visitor, 'local_constant_values') and name in visitor.local_constant_values:
                return visitor.local_constant_values[name]
            # a constant of the class being visited (SAVE_PATH = "/save" used as @Post(SAVE_PATH))
            class_constant_key = _current_class_constant_key(visitor, name)
            if class_constant_key is not None and class_constant_key in visitor.local_constant_values:
                return visitor.local_constant_values[class_constant_key]
            # Check imported types first
            imported_name = visitor.imported_types.get(name)
            if imported_name:
                if hasattr(visitor, 'local_constant_values') and imported_name in visitor.local_constant_values:
                    return visitor.local_constant_values[imported_name]
                return imported_name
            # Then check Java type assignments
            resolved_name = visitor.java_type_assignments.get(name, name)
            if resolved_name != name:
                return resolved_name
            local_name = visitor._resolve_local_type_name(name) if hasattr(visitor, '_resolve_local_type_name') else None
            if local_name:
                return local_name
            return name
        else:
            return name
    elif isinstance(node, ast.List):
        # Handle lists like [str, int]
        return [convert_ast_value(elt, visitor) for elt in node.elts]
    elif isinstance(node, ast.Tuple):
        # Handle tuples
        return tuple(convert_ast_value(elt, visitor) for elt in node.elts)
    elif isinstance(node, ast.Dict):
        return {
            convert_ast_value(key, visitor): convert_ast_value(value, visitor)
            for key, value in zip(node.keys, node.values)
            if key is not None
        }
    elif isinstance(node, ast.Call):
        nested_decorator = convert_ast_call_to_decorator(node, visitor)
        if nested_decorator is not None:
            return nested_decorator
    elif isinstance(node, ast.Attribute):
        # Handle qualified names like module.Class or constant references like StringUtils.TRUE
        names = []
        current = node
        while isinstance(current, ast.Attribute):
            names.insert(0, current.attr)
            current = current.value
        if isinstance(current, ast.Name):
            names.insert(0, current.id)

        # Special handling for __qualname__ and __name__ attributes on local classes/functions
        if visitor is not None and len(names) == 2 and names[1] in ('__qualname__', '__name__'):
            if names[0] in visitor.java_type_assignments:
                return visitor.java_type_assignments[names[0]]
            else:
                local_name = visitor._resolve_local_type_name(names[0]) if hasattr(visitor, '_resolve_local_type_name') else None
                if local_name:
                    return local_name

        # Check if this might be a Java constant reference (e.g., StringUtils.TRUE)
        if visitor is not None and len(names) >= 2:
            constant_key = '.'.join(names)
            if hasattr(visitor, 'local_constant_values') and constant_key in visitor.local_constant_values:
                return visitor.local_constant_values[constant_key]

            # Try to resolve as a Java constant
            constant_value = _resolve_java_constant(visitor, names)
            if constant_value is not None:
                return constant_value

        # Fallback for __qualname__ and __name__ attributes
        if visitor is not None and len(names) >= 2 and names[-1] in ('__qualname__', '__name__'):
            base_name = '.'.join(names[:-1])
            if base_name:
                return f"{visitor.package_name}.{base_name}"

        # Return as qualified name string, applying alias resolution when possible
        if visitor is not None and hasattr(visitor, '_resolve_dotted_name'):
            return visitor._resolve_dotted_name(names)
        return '.'.join(names)

    # Try to evaluate the value if it's a constant or simple expression
    try:
        return ast.literal_eval(node)
    except _LITERAL_EVAL_ERRORS:
        # Fallback to AST dump for complex expressions
        return ast.dump(node)

def _is_ast_dump_fallback(node, value):
    """Whether convert_ast_value gave up on this node and returned ``ast.dump`` of it."""
    return isinstance(value, str) and value == ast.dump(node)


def _names_a_real_annotation(visitor, annotation_name):
    """
    Whether ``annotation_name`` is an annotation rather than any other call the walker passes through here.

    This path also sees ordinary calls in a module body -- ``print(f'...')`` arrives as a member of
    ``@print``, ``Path(os.environ.get(...))`` as a member of ``@pathlib.Path`` -- and those are not
    annotations, carry no metadata and must not be diagnosed.
    """
    if not annotation_name:
        return False
    return _resolves_to_annotation_type(visitor, annotation_name)


def _resolves_to_annotation_type(visitor, reference):
    """
    Whether a callable reference -- ``Named``, ``inject.Named``, ``jakarta.inject.Named`` -- names an annotation:
    a decorator the processor knows, a decorator defined in an imported Python module or a Java annotation type.

    Being imported is not enough: ``from pathlib import Path`` is an import too, and ``Path(...)`` is runtime code
    the processor neither reads nor evaluates. Without a visitor context nothing can be looked up, so an imported
    name keeps counting as an annotation, as it always has.

    Only an unqualified reference names a decorator of this module by its simple name: ``pathlib.Path`` is not the
    module's own ``Path`` decorator.
    """
    parts = reference.split(".")
    simple_name = parts[-1]
    if len(parts) == 1 and simple_name in visitor.known_decorators:
        return True
    resolved = visitor._resolve_dotted_name(parts) if hasattr(visitor, "_resolve_dotted_name") else reference
    if find_known_decorator_by_annotation_name(visitor, resolved) is not None:
        return True
    visitor_context = getattr(visitor, "visitor_context", None)
    if visitor_context is None:
        return simple_name in visitor.imported_types or reference in visitor.imported_types
    cache = visitor._caches.setdefault("annotation_types", {}) if isinstance(getattr(visitor, "_caches", None), dict) else {}
    if resolved not in cache:
        class_element = _java_class_element(visitor_context, resolved)
        cache[resolved] = class_element is not None and class_element_is_annotation_type(class_element)
    if cache[resolved]:
        return True
    if len(parts) == 1:
        # An imported Python decorator: a class named after its annotation, or a function such as nested_ann that
        # declares one with @micronaut_annotation("defaults.Nested"). The binding names the function, which the
        # import resolved as package.function, whatever the name it is bound to here.
        source_file = getattr(visitor, "imported_source_files", {}).get(simple_name)
        if source_file is None:
            return False
        decorators = local_annotation_decorators(visitor, source_file, resolved)
        return resolved in decorators.values() or resolved.rsplit(".", 1)[-1] in decorators
    # A qualified reference names a Python decorator only through the module of the application that defines it
    # (defs.nested_ann with annotations.defaults imported as defs), never by its last name: with Path imported from
    # a module of the application, pathlib.Path is still not that decorator.
    source_file = getattr(visitor, "imported_source_modules", {}).get(".".join(parts[:-1]))
    if source_file is None:
        return False
    return simple_name in local_annotation_decorators(visitor, source_file, resolved)


def convert_ast_call_to_decorator(node, visitor=None):
    if visitor is None or not isinstance(node, ast.Call):
        return None
    decorator_reference = extract_decorator_name(node.func)
    if decorator_reference is None:
        return None
    simple_name = decorator_reference.split(".")[-1]
    resolved_reference = decorator_reference
    if "." in decorator_reference and hasattr(visitor, '_resolve_dotted_name'):
        resolved_reference = visitor._resolve_dotted_name(decorator_reference.split("."))
    if "." in decorator_reference:
        # a qualified call is an annotation only by its full reference: pathlib.Path(...) is neither the module's own
        # Path decorator nor a Path imported from elsewhere
        is_annotation = (decorator_reference in visitor.imported_types
                         or _resolves_to_annotation_type(visitor, decorator_reference))
    else:
        is_annotation = (simple_name in visitor.known_decorators
                         or simple_name in visitor.imported_types
                         or find_known_decorator_by_annotation_name(visitor, resolved_reference) is not None)
    return decorator_to_function(visitor, node) if is_annotation else None

def convert_annotation_member_value(annotation_name, member_name, node, visitor=None):
    try:
        value = convert_ast_value(node, visitor)
        if (visitor is not None
                and _is_ast_dump_fallback(node, value)
                and _names_a_real_annotation(visitor, annotation_name)):
            # convert_ast_value could not make a constant of this expression and fell back to dumping the
            # AST. Left alone that dump becomes the member's value, so the annotation carries nonsense --
            # a computed `defaultValue` publishes the parameter as required, a computed constraint bound
            # stops constraining. Say so rather than emit it.
            visitor.diagnostics.append(PythonDiagnostic.error(
                "annotation-member-constant",
                f"The value [{ast.unparse(node)}] of member [{member_name}] of @{annotation_name} is not a "
                "compile-time constant. Annotation arguments are read from source and never evaluated; "
                "use a literal, a module or class attribute bound to a literal, or a Java constant. "
                "A value only known at run time, such as an environment variable, belongs in configuration "
                "(a ${...} placeholder where the member supports one).",
                visitor._span(node) if hasattr(visitor, "_span") else None
            ))
            return ast.unparse(node)
        return value
    except UnresolvedAnnotationMemberError as e:
        # reported with the module's other problems; the value stays the dotted name meanwhile
        visitor.diagnostics.append(PythonDiagnostic.error(
            "unresolved-annotation-member",
            f"Cannot resolve the value [{ast.unparse(node)}] of member [{member_name}] of @{annotation_name}: {e}",
            visitor._span(node) if hasattr(visitor, "_span") else None
        ))
        return ast.unparse(node)


def merge_keyword_argument(result, kw, visitor=None, annotation_name=None):
    if kw.arg is not None:
        member_name = normalize_python_keyword_alias(kw.arg)
        value = convert_annotation_member_value(annotation_name, member_name, kw.value, visitor)
        result[member_name] = value
        return

    for key, value in extract_keyword_expansion(kw.value, visitor, annotation_name).items():
        result[key] = value

def extract_keyword_expansion(node, visitor=None, annotation_name=None):
    if isinstance(node, ast.Dict):
        result = {}
        for key_node, value_node in zip(node.keys, node.values):
            if key_node is None:
                result.update(extract_keyword_expansion(value_node, visitor, annotation_name))
                continue
            key = convert_ast_value(key_node, visitor)
            if isinstance(key, str):
                result[key] = convert_annotation_member_value(annotation_name, key, value_node, visitor)
        return result

    try:
        value = ast.literal_eval(node)
    except _LITERAL_EVAL_ERRORS:
        return {}

    if isinstance(value, dict):
        return {
            key: val
            for key, val in value.items()
            if isinstance(key, str)
        }
    return {}

def _resolve_java_constant(visitor, name_parts):
    """
    Try to resolve a qualified name as a Java constant (e.g., ['StringUtils', 'TRUE'] -> "true").
    Returns the constant value if found, None if the name does not denote a Java class or the
    member is not a compile-time constant (an enum constant, a nested type), and raises
    UnresolvedAnnotationMemberError when the class declares no such member at all.
    """
    if visitor is None or len(name_parts) < 2:
        return None
    visitor_context = getattr(visitor, 'visitor_context', None)
    if visitor_context is None:
        return None

    # The last part is the field name, everything before is the class name
    field_name = name_parts[-1]
    class_name = '.'.join(name_parts[:-1])

    # Resolve the class through the java.type() alias of an import, an import or a local class
    resolved_class_name = visitor.java_type_assignments.get(class_name)
    if resolved_class_name is None:
        resolved_class_name = visitor.imported_types.get(class_name)
    if resolved_class_name is None and hasattr(visitor, '_resolve_dotted_name'):
        resolved_class_name = visitor._resolve_dotted_name(name_parts[:-1])
    if resolved_class_name is None:
        resolved_class_name = class_name

    class_element = _java_class_element(visitor_context, resolved_class_name)
    if class_element is None:
        return None
    if _is_python_class_element(class_element):
        # a class attribute of a Python class from another module (Paths.SAVE_PATH); any other
        # attribute may exist at runtime and is left to the runtime decorator
        for field in class_element.getFields():
            if field.getName() == field_name:
                return field.getConstantValue()
        return None
    # Look the field up by name: materialising every field of the class (getFields()) resolves the types
    # of the other fields too, and one whose type is not on the classpath postpones the processing round
    field = class_element.getEnclosedElement(ElementQuery.ALL_FIELDS.includeEnumConstants().named(field_name)).orElse(None)
    if field is not None:
        return field.getConstantValue()
    if _java_class_element(visitor_context, f"{resolved_class_name}.{field_name}") is not None:
        # a nested type (Outer.Inner), resolved by name
        return None
    if _is_generated_python_class(class_element):
        # the generated class of a Python class from another compilation (the main sources seen
        # from the tests, a dependency) carries no field for a class attribute: the runtime
        # decorator reads the attribute from the Python class
        return None
    raise UnresolvedAnnotationMemberError(
        f"class [{class_element.getName()}] declares no constant or nested type named [{field_name}]"
    )


def _is_python_class_element(class_element):
    try:
        return class_element.getClass().getName().startswith("io.micronaut.python.")
    except Exception:
        return False


def _is_generated_python_class(class_element):
    try:
        return class_element.hasDeclaredAnnotation("io.micronaut.context.python.annotation.PythonClass")
    except Exception:
        return False


def _java_class_element(visitor_context, class_name):
    try:
        return _find_class_element(visitor_context, class_name)
    except Exception:
        return None


def _find_class_element(visitor_context, class_name):
    """
    Look up a class by its qualified name, trying the nested-class spellings (a.b.Outer$Nested) when the dotted
    name (a.b.Outer.Nested) is not a class.
    """
    candidate = class_name
    while True:
        class_element = visitor_context.getClassElement(candidate).orElse(None)
        if class_element is not None:
            return class_element
        last_dot = candidate.rfind('.')
        if last_dot <= 0:
            return None
        candidate = f"{candidate[:last_dot]}${candidate[last_dot + 1:]}"


def _is_convertible_default(node, visitor=None):
    """
    Whether convert_ast_value turns the given default expression into a real value. For any other
    shape it falls back to ast.dump, and a dump is indistinguishable, once it reaches the Java side,
    from a string default that happens to read the same, so such a default is reported as absent
    instead (see extract_arg_defaults).
    """
    if isinstance(node, (ast.Name, ast.Attribute)):
        return True
    if isinstance(node, (ast.List, ast.Tuple)):
        return all(_is_convertible_default(element, visitor) for element in node.elts)
    if isinstance(node, ast.Dict):
        return all(
            key is not None and _is_convertible_default(key, visitor) and _is_convertible_default(value, visitor)
            for key, value in zip(node.keys, node.values)
        )
    if isinstance(node, ast.Call):
        return convert_ast_call_to_decorator(node, visitor) is not None
    try:
        ast.literal_eval(node)
        return True
    except _LITERAL_EVAL_ERRORS:
        return False


def extract_arg_defaults(func_node, visitor=None):
    """
    Given an ast.FunctionDef node, return an ordered dictionary
    mapping argument names to their default values (or None).

    Defaults are converted the same way member values given at a usage site are, so that an
    enum constant, a class reference, a list or a nested decorator reaches the Java side in the
    shape the stub generator expects. A default expression the converter cannot read is reported
    as None, which is no default at all, rather than as an AST repr: the Java side has no reliable
    way to tell a dump from a string default with the same text.
    """
    arg_names = [a.arg for a in func_node.args.posonlyargs + func_node.args.args]
    defaults = func_node.args.defaults

    # Only the last len(defaults) arguments have defaults
    num_no_defaults = len(arg_names) - len(defaults)
    default_values = [None]*num_no_defaults + defaults

    arg_dict = {}
    for arg, default in zip(arg_names, default_values):
        member_name = normalize_python_keyword_alias(arg)
        if default is None or not _is_convertible_default(default, visitor):
            arg_dict[member_name] = None
        else:
            arg_dict[member_name] = convert_annotation_member_value(func_node.name, member_name, default, visitor)

    return arg_dict

def extract_arg_decorators(visitor, func_node):
    """
    Given an ast.FunctionDef node for a Python decorator, return decorators applied to its members
    through typing.Annotated metadata.
    """
    member_decorators = {}
    for arg in func_node.args.posonlyargs + func_node.args.args:
        annotation = getattr(arg, 'annotation', None)
        if visitor._is_annotated_subscript(annotation):
            _, decorators = visitor._parse_annotated_type(annotation)
            if decorators:
                member_decorators[normalize_python_keyword_alias(arg.arg)] = decorators
    return member_decorators

def extract_arg_types(visitor, func_node):
    """
    Given an ast.FunctionDef node for a Python decorator, return the parsed member
    types keyed by argument name.
    """
    member_types = {}
    for arg in func_node.args.posonlyargs + func_node.args.args:
        annotation = getattr(arg, 'annotation', None)
        if annotation is None:
            continue
        if visitor._is_annotated_subscript(annotation):
            parsed_type, _ = visitor._parse_annotated_type(annotation)
            if parsed_type is not None:
                member_types[normalize_python_keyword_alias(arg.arg)] = parsed_type
        else:
            parsed_type = visitor._parse_type(annotation)
            if parsed_type is not None:
                member_types[normalize_python_keyword_alias(arg.arg)] = parsed_type
    return member_types

def extract_call_arguments_with_defaults(funcdef, call, visitor=None, annotation_name=None):
    """
    Given an ast.FunctionDef (can be None) and an ast.Call node,
    return a dict mapping argument names (from funcdef) or integer indices (if funcdef is None)
    to values from the call (and funcdef defaults if available).
    If visitor is provided, use it for type name resolution.
    """
    result = {}
    if funcdef is None:
        # For Java annotations used as decorators (funcdef is None),
        # we need to map positional args to parameter names.
        # Java annotations conventionally use "value" for the first positional argument,
        # including mixed calls like @Get("/path", produces="text/plain").
        for i, arg in enumerate(call.args):
            member_name = "value" if i == 0 else f"arg{i}"
            value = convert_annotation_member_value(annotation_name, member_name, arg, visitor)
            result[member_name] = value
        # Handle keyword arguments
        for kw in call.keywords:
            merge_keyword_argument(result, kw, visitor, annotation_name)
    else:
        # Get parameter names from function definition
        param_names = [entry.getKey() for entry in funcdef.members().entrySet()]

        # Special handling for Java annotations that use *args, **kwargs
        # If no named parameters but we have positional args, assume single arg uses "value"
        if len(param_names) == 0:
            for i, arg in enumerate(call.args):
                member_name = "value" if i == 0 else f"arg{i}"
                value = convert_annotation_member_value(annotation_name, member_name, arg, visitor)
                result[member_name] = value
            # Handle keyword arguments
            for kw in call.keywords:
                merge_keyword_argument(result, kw, visitor, annotation_name)
        else:
            # Normal case with named parameters
            # Map positional arguments by their position in the parameter list
            for i, arg in enumerate(call.args):
                if i < len(param_names):
                    param_name = param_names[i]
                    value = convert_annotation_member_value(annotation_name, param_name, arg, visitor)
                    result[param_name] = value

            # Map keyword arguments by their parameter names
            for kw in call.keywords:
                merge_keyword_argument(result, kw, visitor, annotation_name)

    return result

def is_micronaut_annotation_decorator(decorator_node):
    """
    Returns True if the decorator node is a @micronaut_annotation decorator.
    This is an internal decorator that should not be treated as a stereotype.
    """
    if isinstance(decorator_node, ast.Call):
        # Check decorator name
        is_target = (
                (isinstance(decorator_node.func, ast.Name) and decorator_node.func.id == 'micronaut_annotation')
                or (isinstance(decorator_node.func, ast.Attribute) and decorator_node.func.attr == 'micronaut_annotation')
        )
        return is_target
    return False

def is_micronaut_decorator(funcdef, visitor=None):
    """
    Returns True if the ast.FunctionDef is a generated Micronaut annotation
    decorator, or a top-level Python decorator function decorated by an
    annotation that can target annotation types.
    """
    if not isinstance(funcdef, ast.FunctionDef):
        return False

    # Check if this function has a @micronaut_annotation decorator
    for dec in funcdef.decorator_list:
        if isinstance(dec, ast.Call):
            # Check decorator name
            is_target = (
                    (isinstance(dec.func, ast.Name) and dec.func.id == 'micronaut_annotation')
                    or (isinstance(dec.func, ast.Attribute) and dec.func.attr == 'micronaut_annotation')
            )
            if is_target:
                return True

    if visitor is None or not is_python_decorator_function(funcdef):
        return False

    # A top-level Python decorator function is an annotation declaration only
    # when at least one annotation on that function is itself applicable to
    # annotation types.
    if visitor is not None:
        for dec in funcdef.decorator_list:
            decorator = decorator_to_function(visitor, dec)
            if decorator is not None:
                if decorator_targets_annotation_type(decorator, visitor):
                    return True

    return False

def is_python_decorator_function(funcdef):
    """
    Returns true for top-level Python functions that have the normal decorator
    shape, either `def ann(target): return target` or a decorator factory that
    returns a nested decorator function.
    """
    if funcdef.name == "micronaut_annotation":
        return False

    nested_function_names = {
        stmt.name
        for stmt in funcdef.body
        if isinstance(stmt, ast.FunctionDef)
    }
    positional_argument_names = [arg.arg for arg in funcdef.args.posonlyargs + funcdef.args.args]
    single_target_argument = positional_argument_names[0] if len(positional_argument_names) == 1 else None

    for stmt in ast.walk(funcdef):
        if not isinstance(stmt, ast.Return):
            continue
        value = stmt.value
        if isinstance(value, ast.Name):
            if value.id in nested_function_names:
                return True
            if value.id == single_target_argument:
                return True
    return False

def decorator_targets_annotation_type(decorator, visitor=None, seen=None):
    if decorator is None:
        return False
    if seen is None:
        seen = set()
    annotation_name = decorator.annotationName()
    if annotation_name in seen:
        return False
    seen.add(annotation_name)
    if visitor is not None:
        python_annotation_decorators = getattr(visitor, 'python_annotation_decorators', set())
        if annotation_name in python_annotation_decorators or decorator.name() in python_annotation_decorators:
            return True
        annotation_type_targets = getattr(visitor, 'annotation_type_target_decorators', set())
        if annotation_name in annotation_type_targets or decorator.name() in annotation_type_targets:
            return True
    if annotation_targets_annotation_type(annotation_name, visitor):
        return True
    return local_decorator_targets_annotation_type(decorator, visitor)

def local_decorator_targets_annotation_type(decorator, visitor=None):
    """
    A decorator defined in an imported Python module is applicable to an annotation, the way a Java annotation
    without @Target is: Python has no @Target to narrow it with, so being a decorator at all is the answer.
    """
    if visitor is None:
        return False
    visitor_context = getattr(visitor, "visitor_context", None)
    if visitor_context is not None:
        try:
            # A decorator the compiler can resolve was already answered for by annotation_targets_annotation_type,
            # which reads its @Target. Reading its source too would let this override that answer.
            if visitor_context.getClassElement(decorator.annotationName()).orElse(None) is not None:
                return False
        except Exception:
            pass
    source_file = getattr(visitor, "imported_source_files", {}).get(decorator.name())
    if source_file is None:
        return False

    return decorator.annotationName() in local_annotation_definitions(visitor, source_file, decorator.annotationName())

def _parsed_module_ast(visitor, source_file):
    caches = getattr(visitor, "_caches", None)
    ast_cache = caches.setdefault("parsed_module_asts", {}) if isinstance(caches, dict) else None
    key = os.path.realpath(source_file)
    if ast_cache is not None and key in ast_cache:
        return ast_cache[key]
    with open(source_file, "r", encoding="utf-8") as source:
        tree = ast.parse(source.read(), filename=source_file)
    if ast_cache is not None:
        ast_cache[key] = tree
    return tree


def local_annotation_definitions(visitor, source_file, annotation_name):
    """
    The annotation names the decorators of an imported module define, parsed once per module. Every decorator
    imported from a module belongs to that module's package, so any one of their names gives the package the
    nested visitor qualifies the definitions it finds with.
    """
    return frozenset(local_annotation_decorators(visitor, source_file, annotation_name).values())


_NO_LOCAL_DECORATORS = types.MappingProxyType({})


def local_annotation_decorators(visitor, source_file, annotation_name):
    """
    The decorators an imported module defines, by the name of the function or class that defines each, with the
    annotation name it declares; parsed once per module, as for local_annotation_definitions.
    """
    caches = getattr(visitor, "_caches", None)
    cache = caches.setdefault("local_annotation_definitions", {}) if isinstance(caches, dict) else getattr(visitor, "local_annotation_definition_cache", {})
    key = os.path.realpath(source_file)
    cached = cache.get(key)
    if cached is not None:
        return cached

    loading = getattr(visitor, "local_annotation_source_loading", set())
    if key in loading:
        return _NO_LOCAL_DECORATORS
    loading.add(key)
    try:
        tree = _parsed_module_ast(visitor, source_file)

        package_name = annotation_name.rsplit(".", 1)[0] if "." in annotation_name else ""
        class NoOpCallback:
            def apply(self, ignored):
                return None

        nested_visitor = MicronautAstVisitor(
            NoOpCallback(),
            package_name,
            os.path.basename(source_file),
            visitor.visitor_context,
            visitor.source_root,
            caches=caches
        )
        nested_visitor.local_annotation_definition_cache = cache
        nested_visitor.local_annotation_source_loading = loading
        nested_visitor.visit(tree)
        decorators = types.MappingProxyType({
            name: definition.annotationName()
            for name, definition in nested_visitor.known_decorators.items()
        })
        cache[key] = decorators
        return decorators
    except (OSError, SyntaxError, ValueError):
        # The imported module cannot be read or parsed: it defines no decorators the compiler can see.
        cache[key] = _NO_LOCAL_DECORATORS
        return _NO_LOCAL_DECORATORS
    finally:
        loading.discard(key)

def annotation_targets_annotation_type(annotation_name, visitor=None):
    """
    Whether the Java annotation type behind ``annotation_name`` may be placed on annotation types.
    Answered by the Java side, which owns the javax.lang.model details.
    """
    if visitor is None or annotation_name is None:
        return False
    visitor_context = getattr(visitor, 'visitor_context', None)
    if visitor_context is None:
        return False
    class_element = visitor_context.getClassElement(annotation_name).orElse(None)
    return _AnnotationTypes.targetsAnnotationType(class_element)

def class_element_is_annotation_type(class_element):
    return _AnnotationTypes.isAnnotationType(class_element)

def get_micronaut_annotation_value(name, funcdef):
    """
    If the ast.FunctionDef has a `@micronaut_annotation` decorator,
    returns the value used for `name` (either as keyword or first positional arg).
    Returns None if not found.
    """
    for dec in funcdef.decorator_list:
        # Handle @micronaut_annotation(...), i.e., ast.Call node
        if isinstance(dec, ast.Call):
            # Check decorator name
            is_target = (
                    (isinstance(dec.func, ast.Name) and dec.func.id == 'micronaut_annotation')
                    or (isinstance(dec.func, ast.Attribute) and dec.func.attr == 'micronaut_annotation')
            )
            if is_target:
                # 1. Prefer kwarg 'name'
                for kw in dec.keywords:
                    if kw.arg == name:
                        try:
                            return ast.literal_eval(kw.value)
                        except Exception:
                            return None

                # 2. Or first positional argument, if present
                if dec.args and name == 'name':
                    try:
                        return ast.literal_eval(dec.args[0])
                    except Exception:
                        return None
        # Handle @micronaut_annotation (no call): uncommon, but possible
        elif isinstance(dec, ast.Name) and dec.id == 'micronaut_annotation':
            return None  # no args: no name specified
        elif isinstance(dec, ast.Attribute) and dec.attr == 'micronaut_annotation':
            return None
    return None

def qualify_local_annotation_name(visitor, annotation_name):
    if annotation_name is None:
        return None
    if isinstance(annotation_name, str) and "." not in annotation_name and visitor.package_name:
        return f"{visitor.package_name}.{annotation_name}"
    return annotation_name





def extract_parameter_documentation(func_node):
    """
    Extract parameter documentation from a function's docstring.
    Returns a dictionary mapping parameter names to their documentation.
    """
    param_docs = {}

    # Get the function docstring
    docstring = None
    if hasattr(func_node, 'body') and func_node.body:
        first_stmt = func_node.body[0]
        if isinstance(first_stmt, ast.Expr) and isinstance(first_stmt.value, ast.Constant):
            # Python 3.8+ uses ast.Constant for string literals
            if isinstance(first_stmt.value.value, str):
                docstring = first_stmt.value.value

    if not docstring:
        return param_docs

    # Parse the docstring to extract parameter documentation
    lines = docstring.split('\n')
    current_section = None
    param_name = None
    param_description = []

    for line in lines:
        stripped = line.strip()
        lower_stripped = stripped.lower()

        # Check for parameter sections
        if lower_stripped in ['args:', 'arguments:', 'parameters:', 'param:']:
            current_section = 'params'
            continue
        elif lower_stripped in ['returns:', 'return:', 'raises:', 'exceptions:', 'note:', 'notes:', 'example:', 'examples:', 'see also:']:
            current_section = None
            if param_name:
                # Save previous parameter
                param_docs[param_name] = ' '.join(param_description).strip()
                param_name = None
                param_description = []
            continue

        if current_section == 'params':
            # Check if this line starts a parameter definition
            # Common formats: "param_name : description" or "param_name (type): description"
            if ':' in stripped:
                parts = stripped.split(':', 1)
                potential_param = parts[0].strip()

                # Extract parameter name (handle type annotations)
                param_name_candidate = potential_param.split('(')[0].strip() if '(' in potential_param else potential_param

                # Check if it's a parameter name (should be a valid identifier)
                if param_name_candidate and param_name_candidate.replace('_', '').isalnum() and not param_name_candidate[0].isdigit():
                    # Save previous parameter if any
                    if param_name:
                        param_docs[param_name] = ' '.join(param_description).strip()

                    param_name = param_name_candidate
                    param_description = [parts[1].strip()] if len(parts) > 1 else []
                elif param_name:
                    # Continuation of current parameter description
                    param_description.append(stripped)
            elif param_name and stripped:
                # Continuation of current parameter description
                param_description.append(stripped)

    # Save the last parameter
    if param_name:
        param_docs[param_name] = ' '.join(param_description).strip()

    return param_docs


def _function_scope(function, enclosing):
    """
    The names visible in the body of a function or lambda, each mapped to the dotted name it imports, or to ``None``
    for any other value. Names the function binds itself (``own``) start unbound (``_UNBOUND``), its parameters with
    ``None``, and _report_dynamic_decorators
    updates them as it reads the body in order. A name an enclosing function binds holds there the value every
    binding of that function gives it (``closure``), since the body runs when the function is called, after any of
    them. Names the function declares ``global`` start with what every binding of the module gives them
    (``globals``), and where the function binds them too, are read in order as its own names are; names it declares
    ``nonlocal`` keep the enclosing binding. A comprehension's own variables are left out: they are bound in its own
    scope. An import from a module is resolved as the enclosing scope resolves one (``resolve``).
    """
    enclosing_closure = getattr(enclosing, "closure", {})
    inherited = {name: enclosing_closure.get(name, value) for name, value in enclosing.items()}
    arguments = function.args
    values = {argument.arg: {None} for argument in (*arguments.posonlyargs, *arguments.args, *arguments.kwonlyargs)}
    values.update((argument.arg, {None}) for argument in (arguments.vararg, arguments.kwarg) if argument is not None)
    resolve = getattr(enclosing, "resolve", None)
    if isinstance(function, ast.Lambda):
        scope = _FunctionScope({**inherited, **{name: None for name in values}})
        scope.globals = getattr(enclosing, "globals", {})
        scope.resolve = resolve
        return scope
    declared, declared_global = _bound_names(function.body, values, resolve=resolve)
    scope = _FunctionScope((name, value) for name, value in inherited.items() if name not in declared_global)
    module_names = getattr(enclosing, "globals", {})
    scope.update((name, module_names.get(name)) for name in declared_global if name in values or name in module_names)
    # a global the function binds is read in order from the module's value; a function inside sees it as unknown
    bound_globals = frozenset(name for name in declared_global if name in values)
    local = frozenset(name for name in values if name not in declared)
    parameters = {argument.arg for argument in (*arguments.posonlyargs, *arguments.args, *arguments.kwonlyargs,
                                                arguments.vararg, arguments.kwarg) if argument is not None}
    scope.update((name, None if name in parameters else _UNBOUND) for name in local)
    scope.own = local | bound_globals
    scope.closure = {name: next(iter(values[name])) if len(values[name]) == 1 and name in local else None
                     for name in scope.own}
    scope.globals = getattr(enclosing, "globals", {})
    scope.resolve = resolve
    return scope


def _module_scope(module, type_checking=None, resolve=None):
    """
    The names module-level code binds, read in order as _report_dynamic_decorators reads a function body. A def, a
    class or a statement the transformer generated binds what the processor read from it (``_OUTER``), as does a
    name the code has not bound yet; an import the dotted name it imports, an import from a module the name
    ``resolve`` gives it, and any other binding a value that is not known. A function body sees the value
    every binding of the module gives a name (``closure``), since it runs when the function is called, after any of
    them, and so does a class body defined in a function, for the names it binds itself (``globals``).
    """
    values = {}
    _bound_names(module.body, values, module=True, type_checking=type_checking, resolve=resolve)
    scope = _FunctionScope((name, _OUTER) for name in values)
    scope.own = frozenset(values)
    scope.closure = {name: next(iter(bound)) if len(bound) == 1 else None for name, bound in values.items()}
    scope.globals = scope.closure
    scope.module = True
    scope.resolve = resolve
    return scope


def _class_scope(definition, enclosing):
    """
    The names visible in a class body, read in order as _report_dynamic_decorators reads a function body. A name the
    body binds (``own``) holds, until it does, the module's binding, as Python looks it up there and not in an
    enclosing function: in a class body at module level, what the module holds at that point, and in a class body
    defined in a function, the value every binding of the module gives it (``globals``), or ``_OUTER``. The functions,
    lambdas and comprehensions of the body do not see its names: they see ``enclosing``.
    """
    values = {}
    resolve = getattr(enclosing, "resolve", None)
    declared, declared_global = _bound_names(definition.body, values, resolve=resolve)
    scope = _FunctionScope((name, value) for name, value in enclosing.items() if name not in declared_global)
    scope.own = frozenset(name for name in values if name not in declared)
    module = enclosing if getattr(enclosing, "module", False) else getattr(enclosing, "globals", {})
    scope.initial = {name: module.get(name, _OUTER) for name in scope.own}
    scope.update(scope.initial)
    scope.closure = getattr(enclosing, "closure", {})
    scope.globals = getattr(enclosing, "globals", {})
    scope.enclosing = enclosing
    scope.resolve = resolve
    return scope


def _bound_names(body, values, module=False, type_checking=None, resolve=None):
    """
    Add to values each name the statements of a function or class body bind, with the dotted names it may import or
    ``None``, leaving out the bodies of the functions, classes and lambdas they define but not their decorators and
    defaults; return the names the body declares ``global`` or ``nonlocal``, and those it declares ``global``. An
    import from a module is resolved by ``resolve``, where it is given. For the body of a module, a def, a class or a
    statement the transformer generated binds ``_OUTER``, what the processor read from it, and the body of an
    ``if TYPE_CHECKING:`` block, as ``type_checking`` tells it, binds nothing, since it never runs. A function body
    keeps the names such a block binds or declares: they are local, global or nonlocal to the whole function all
    the same.
    """

    generated = [False]

    def bind(name, value):
        values.setdefault(name, set()).add(_OUTER if generated[0] else value)

    declared_global = set()
    declared = set()
    pending = list(body)
    while pending:
        node = pending.pop()
        # a statement the transformer generated in a module binds what the processor read from it
        generated[0] = module and getattr(node, "_mn_generated", False)
        if isinstance(node, (ast.Global, ast.Nonlocal)):
            declared.update(node.names)
            if isinstance(node, ast.Global):
                declared_global.update(node.names)
            continue
        if isinstance(node, (ast.FunctionDef, ast.AsyncFunctionDef, ast.ClassDef)):
            bind(node.name, _OUTER if module else None)
            # its decorators and defaults run here
            pending.extend(_enclosing_expressions(node))
            continue
        if isinstance(node, ast.Lambda):
            pending.extend(_enclosing_expressions(node))
            continue
        if isinstance(node, (ast.ListComp, ast.SetComp, ast.GeneratorExp, ast.DictComp)):
            # only an assignment expression inside binds in the function
            for name in _assignment_expression_targets(node):
                bind(name, None)
            continue
        if module and isinstance(node, ast.If) and type_checking is not None and type_checking(node.test):
            pending.extend(node.orelse)
            continue
        if isinstance(node, ast.AnnAssign) and node.value is None:
            # an annotation alone makes a name local without giving it a value
            if isinstance(node.target, ast.Name):
                values.setdefault(node.target.id, set())
            # but the parts of any other target are evaluated and dropped, and in a module so is its annotation, or
            # kept for a plain name: a generator expression dropped runs only its first iterable
            evaluated = list(_dropped_parts(node.target)) if isinstance(node.target, (ast.Subscript, ast.Attribute)) \
                else []
            if module:
                evaluated.extend([node.annotation] if node.simple else _dropped_values([node.annotation]))
            pending.extend(part.generators[0].iter if isinstance(part, ast.GeneratorExp)
                           and (part is not node.annotation or not node.simple) else part for part in evaluated)
            continue
        if isinstance(node, ast.Name) and isinstance(node.ctx, (ast.Store, ast.Del)):
            bind(node.id, None)
        elif isinstance(node, ast.Import):
            for alias in node.names:
                bind(alias.asname or alias.name.split('.')[0], _imported(node, alias, resolve))
        elif isinstance(node, ast.ImportFrom):
            for alias in node.names:
                if alias.name != '*':
                    bind(alias.asname or alias.name, _imported(node, alias, resolve))
        elif isinstance(node, (ast.ExceptHandler, ast.MatchAs, ast.MatchStar)) and node.name:
            bind(node.name, None)
        elif isinstance(node, ast.MatchMapping) and node.rest:
            bind(node.rest, None)
        pending.extend(ast.iter_child_nodes(node))
    return declared, declared_global


def _type_checking_guard(tree):
    """
    The test of an if whose body only type checkers read, as the module binds the names of the test where the if is:
    ``TYPE_CHECKING`` imported from typing or typing_extensions, by name or by a star import, or read from either as
    the module imports it, where nothing the module ran since has bound the name to anything else. A flag of the
    project is not one, nor is a name a function may bind with ``global``, a star import of another module may bind
    any name, and a block that may or may not run, or run again, may bind what it binds anywhere in it. An import in
    a branch or a block binds for the rest of that branch or block, which runs from its start each time, and after
    an if, what both of its branches bind alike. Where the module sets the flag of a module, as ``typing.TYPE_CHECKING
    = True``, no test of the attribute is one, and a test of the name imported from the module is one only where
    every import of it runs before what sets it (``_flag_tests_kept``).
    """
    attributes_kept, names_kept = _flag_tests_kept(tree)
    return _type_checking_tests(tree, attributes_kept, names_kept)


def _flag_tests_kept(tree):
    """
    Whether tests of ``typing.TYPE_CHECKING``, and of ``TYPE_CHECKING`` imported from it, still read false where the
    module sets the flag of a module: the attribute's never, and the name's where every import of the name is a
    statement of the module's own that runs before each statement that sets it, as the import copies what it was.
    """
    writes = [node for node in ast.walk(tree)
              if isinstance(node, ast.Attribute) and node.attr == "TYPE_CHECKING" and isinstance(node.ctx, (ast.Store, ast.Del))]
    if not writes:
        return True, True

    def imports_flag(node):
        return (isinstance(node, ast.ImportFrom) and node.module in ("typing", "typing_extensions")
                and any(alias.name in ("TYPE_CHECKING", "*") for alias in node.names))

    top = {id(node): index for index, statement in enumerate(tree.body) for node in ast.walk(statement)}
    imports = [node for node in ast.walk(tree) if imports_flag(node)]
    if not all(node in tree.body for node in imports):
        return False, False
    last_import = max((tree.body.index(node) for node in imports), default=-1)
    # a write in a function may run whenever it is called; one of the module's own runs where it is
    written_after = all(top.get(id(node), -1) > last_import and not _in_function(tree, node) for node in writes)
    return False, written_after


def _in_function(tree, target):
    """Whether a node is in a function, a lambda or a class body of the module."""
    for scope in ast.walk(tree):
        if isinstance(scope, (ast.FunctionDef, ast.AsyncFunctionDef, ast.Lambda, ast.ClassDef)):
            if any(node is target for node in ast.walk(scope)):
                return True
    return False


def _type_checking_tests(tree, attributes_kept, names_kept):
    """
    The tests of the ifs of a module that only type checkers read, as ``_type_checking_guard`` tells them: of the
    attribute of a module, and of a name imported from one, only where they are kept (``_flag_tests_kept``). An if
    whose test is not one runs, and what it binds is bound.
    """
    tests = set()
    declared_global = {name for node in ast.walk(tree) if isinstance(node, ast.Global) for name in node.names}

    def walk(body, flags, modules):
        def unbind(names):
            if "*" in names:
                flags.clear()
                modules.clear()
            flags.difference_update(names)
            modules.difference_update(names)

        def is_guard(test):
            if isinstance(test, ast.Name):
                return names_kept and test.id in flags
            return attributes_kept and (isinstance(test, ast.Attribute) and test.attr == "TYPE_CHECKING" and isinstance(test.value, ast.Name)
                    and test.value.id in modules)

        for statement in body:
            if isinstance(statement, ast.If):
                if is_guard(statement.test):
                    tests.add(id(statement.test))
                    walk(statement.orelse, flags, modules)
                else:
                    unbind(_module_scope_names([statement.test]))
                    # each branch goes on with what was bound before it, and binds for the rest of it alone; after
                    # the if, a name is typing's flag where both ways through it leave it so
                    body_flags, body_modules = set(flags), set(modules)
                    else_flags, else_modules = set(flags), set(modules)
                    walk(statement.body, body_flags, body_modules)
                    walk(statement.orelse, else_flags, else_modules)
                    flags.clear()
                    flags.update(body_flags & else_flags)
                    modules.clear()
                    modules.update(body_modules & else_modules)
            elif isinstance(statement, ast.ImportFrom) and statement.level == 0 and statement.module in _TYPING_MODULES:
                if any(alias.name == "*" for alias in statement.names):
                    # it binds every name the module exports, as typing.List: an alias of the flag by one of them is
                    # that name now; of a module whose names are not known, any of them may be
                    exported = _typing_star_names(statement.module)
                    if exported is None:
                        flags.clear()
                        modules.intersection_update(_TYPING_MODULES)
                    else:
                        flags.difference_update(exported)
                        modules.difference_update(exported)
                for alias in statement.names:
                    flag = alias.name in ("*", "TYPE_CHECKING")
                    name = alias.asname or ("TYPE_CHECKING" if alias.name == "*" else alias.name)
                    unbind({name})
                    if flag and name not in declared_global:
                        flags.add(name)
            elif isinstance(statement, ast.Import):
                for alias in statement.names:
                    name = alias.asname or alias.name.split('.')[0]
                    unbind({name})
                    if alias.name in _TYPING_MODULES and name not in declared_global:
                        modules.add(name)
            elif isinstance(statement, _BLOCKS):
                # it may run, or run again: what it binds anywhere in it may be bound at any if in it, and after it.
                # A run of one of its blocks goes from its start, with what it binds there for the rest of it alone.
                unbind(_module_scope_names([statement]))
                for block in _blocks_of(statement):
                    walk(block, set(flags), set(modules))
            else:
                unbind(_module_scope_names([statement]))

    walk(tree.body, set(), set())
    return lambda test: id(test) in tests


_TYPING_MODULES = ("typing", "typing_extensions")


def _typing_star_names(module):
    """
    The names ``from <module> import *`` binds, for typing; for another module not known (``None``), typing_extensions
    among them: the application's version of it may export names the processor's does not, if it has one.
    """
    if module == "typing":
        import typing
        return set(typing.__all__)
    return None


def _rebound_by_functions(tree, name, guard=lambda test: False):
    """
    Whether a function or a class body of the module declares ``name`` global in its own scope and binds it there,
    by any binding of the scope (``_module_scope_names``), a match capture among them: a function may run before the
    module's importers read the name, and so may a class body in a function or in another class. The body of a class
    the module's statements define, in a block of them or not, runs with them, and is read there in order.
    A function or class in a block only type checkers read (``guard``, or such a block of a function,
    ``_guard_in_functions``) is never defined, and what such a block of a function binds is never bound.
    """
    guard = _guard_in_functions(tree, guard)
    # where the module sets the flag of a module, a function's own import of it may copy what was set
    own_imports = _flag_tests_kept(tree) == (True, True)
    unread = {id(node) for branch in ast.walk(tree) if isinstance(branch, ast.If) and guard(branch.test)
              for statement in branch.body for node in ast.walk(statement)}
    in_order = {id(node) for node in _module_scope_nodes(tree.body, guard) if isinstance(node, ast.ClassDef)}
    # the private names of a class body and of the functions in it are the class's
    classes = {}
    pending = [(tree, None)]
    while pending:
        node, class_name = pending.pop()
        for child in ast.iter_child_nodes(node):
            inner = child.name if isinstance(child, ast.ClassDef) else class_name
            classes[id(child)] = inner
            pending.append((child, inner))
    for scope in ast.walk(tree):
        if (not isinstance(scope, (ast.FunctionDef, ast.AsyncFunctionDef, ast.ClassDef)) or id(scope) in unread
                or id(scope) in in_order):
            continue
        if _binds_global(scope, name, guard, own_imports, classes.get(id(scope))):
            return True
    return False


def _binds_global(scope, name, guard, own_imports, class_name=None):
    """
    Whether a function or a class body declares ``name`` global in its own scope and binds it there, an assignment
    expression in an annotation of a def of it among the bindings, what an if only type checkers read (``guard``)
    holds left out, and with ``own_imports`` what an if on its own import of the flag holds too
    (``_guard_of_own_import``). In a class body, or a function in one, (``class_name``) a private name is the class's.
    """
    declared = {_mangled(declared_name, class_name) for node in _scope_own_nodes(scope.body)
                if isinstance(node, ast.Global) for declared_name in node.names}
    if name not in declared:
        return False
    scope_guard = _guard_of_own_import(scope, guard) if own_imports else guard
    bound = {_mangled(bound_name, class_name) for bound_name
             in _module_scope_names(scope.body, scope_guard) | _annotation_targets(scope.body, scope_guard)}
    return name in bound or "*" in bound


def _mangled(identifier, class_name):
    """
    The name an identifier written in the body of a class, or of a function in it, stands for: a private name, two
    underscores first and not two last, has the class's name before it, as Python mangles it.
    """
    if (class_name is None or not identifier.startswith("__") or identifier.endswith("__") or "." in identifier
            or identifier == "*"):
        return identifier
    stripped = class_name.lstrip("_")
    return f"_{stripped}{identifier}" if stripped else identifier


def _guard_of_own_import(scope, guard):
    """
    ``guard``, and the tests of a function's ifs on ``TYPE_CHECKING`` it imports from typing or typing_extensions
    itself, by a statement of its body before them, where nothing else in it binds that name, nor a function in it
    by ``nonlocal``.
    """
    flags = {}
    for index, statement in enumerate(scope.body):
        if isinstance(statement, ast.ImportFrom) and statement.level == 0 and statement.module in _TYPING_MODULES:
            names = [alias.asname or alias.name for alias in statement.names]
            for alias in statement.names:
                # a name the statement binds to something else too is not the flag after it
                if alias.name == "TYPE_CHECKING" and names.count(alias.asname or alias.name) == 1:
                    flags.setdefault(alias.asname or alias.name, index)
    if not flags:
        return guard
    for flag, index in list(flags.items()):
        others = [statement for position, statement in enumerate(scope.body) if position != index]
        # what an if on the flag after its import holds never runs while the flag stays false, so it cannot set it
        later = _own_reads(scope.body[index + 1:], flag)
        local_guard = lambda test, flag=flag, later=later: guard(test) or (
            isinstance(test, ast.Name) and test.id == flag and id(test) in later)
        bound = _module_scope_names(others, local_guard) | _annotation_targets(others, local_guard)
        if flag in bound or "*" in bound or _nonlocal_reaches(scope, flag, local_guard):
            del flags[flag]
    after = {flag: _own_reads(scope.body[index + 1:], flag) for flag, index in flags.items()}
    return lambda test: guard(test) or (isinstance(test, ast.Name) and id(test) in after.get(test.id, ()))


def _own_reads(statements, name):
    """
    The ids of the nodes of statements of a function where ``name`` is the function's own: not in a nested function,
    lambda, class body or comprehension that binds the name itself or declares it ``global``. The functions, classes
    and comprehensions of a class body do not see what it binds, so they see the function's.
    """
    found = set()
    comprehensions = (ast.ListComp, ast.SetComp, ast.GeneratorExp, ast.DictComp)

    def binds(scope):
        if name in _scope_locals(scope):
            return True
        return isinstance(scope, (ast.FunctionDef, ast.AsyncFunctionDef, ast.ClassDef)) and any(
            isinstance(node, ast.Global) and name in node.names for node in _scope_own_nodes(scope.body))

    def visit(node, visible, enclosing):
        # visible: whether the name is the function's here; enclosing: whether it is in a function defined here
        if visible:
            found.add(id(node))
        if isinstance(node, (ast.FunctionDef, ast.AsyncFunctionDef, ast.Lambda)):
            for child in _enclosing_expressions(node):
                visit(child, visible, enclosing)
            inner = enclosing and not binds(node)
            for child in [node.body] if isinstance(node, ast.Lambda) else node.body:
                visit(child, inner, inner)
        elif isinstance(node, ast.ClassDef):
            for child in _enclosing_expressions(node):
                visit(child, visible, enclosing)
            own = enclosing and not binds(node)
            for child in node.body:
                visit(child, own, enclosing)
        elif isinstance(node, comprehensions):
            inner = enclosing and not binds(node)
            for child in ast.iter_child_nodes(node):
                visit(child, inner, enclosing)
        else:
            for child in ast.iter_child_nodes(node):
                visit(child, visible, enclosing)

    for statement in statements:
        visit(statement, True, True)
    return found


def _annotation_targets(statements, guard=None):
    """
    The names the assignment expressions in the annotations of the defs of a scope bind in it, as annotations that
    are evaluated where a def is defined do. With ``guard``, the defs of an if only type checkers read are left out.
    """
    names = set()
    for node in _module_scope_nodes(statements, guard):
        if isinstance(node, (ast.FunctionDef, ast.AsyncFunctionDef)):
            arguments = node.args
            parameters = [*arguments.posonlyargs, *arguments.args, *arguments.kwonlyargs, arguments.vararg,
                          arguments.kwarg]
            annotations = [parameter.annotation for parameter in parameters if parameter is not None]
            for annotation in [*annotations, node.returns]:
                if annotation is not None:
                    names.update(_assignment_expression_targets(annotation))
    return names


def _nonlocal_reaches(scope, name, guard=None):
    """
    Whether a function or a class body inside ``scope`` declares ``name`` nonlocal and binds or deletes it, and so
    changes the scope's own: where no function between them binds the name itself, as ``nonlocal`` binds the name of
    the nearest function around it that has it. A class body's names are not seen from the functions in it, so they
    shadow nothing, and a declaration that only reads the name changes nothing, nor a write in an if only type
    checkers read (``guard``).
    """
    def visit(node, shadowed):
        for child in ast.iter_child_nodes(node):
            if isinstance(child, (ast.FunctionDef, ast.AsyncFunctionDef, ast.ClassDef)):
                declares = any(isinstance(own, ast.Nonlocal) and name in own.names for own in _scope_own_nodes(child.body))
                if declares and not shadowed:
                    written = _module_scope_names(child.body, guard) | _annotation_targets(child.body, guard)
                    if name in written or "*" in written:
                        return True
                local = not isinstance(child, ast.ClassDef) and name in _scope_locals(child)
                if visit(child, shadowed or local):
                    return True
            elif isinstance(child, ast.Lambda):
                if visit(child, shadowed or name in _scope_locals(child)):
                    return True
            elif guard is not None and isinstance(child, ast.If) and guard(child.test):
                # what only type checkers read defines nothing that runs
                if visit(ast.Module(body=child.orelse, type_ignores=[]), shadowed):
                    return True
            elif visit(child, shadowed):
                return True
        return False

    return visit(scope, False)


_BLOCKS = tuple(getattr(ast, name) for name in ("For", "AsyncFor", "While", "Try", "TryStar", "With", "AsyncWith", "Match")
                if hasattr(ast, name))


def _blocks_of(statement):
    """The bodies of a compound statement other than an if: its own, its handlers', its cases', its else and finally."""
    blocks = [getattr(statement, field, None) for field in ("body", "orelse", "finalbody")]
    blocks += [handler.body for handler in getattr(statement, "handlers", ())]
    blocks += [case.body for case in getattr(statement, "cases", ())]
    return [block for block in blocks if block]


def _star_imports(statement, guard):
    """The star imports in a statement that run, as in a block that may or may not run."""
    pending = [statement]
    while pending:
        node = pending.pop()
        if isinstance(node, ast.ImportFrom) and any(alias.name == "*" for alias in node.names):
            yield node
        elif isinstance(node, ast.If) and guard(node.test):
            pending.extend(node.orelse)
        elif not isinstance(node, (ast.FunctionDef, ast.AsyncFunctionDef, ast.ClassDef, ast.Lambda)):
            pending.extend(ast.iter_child_nodes(node))


def _module_scope_nodes(statements, guard=None):
    """
    The nodes of statements that run in the module's scope: not the bodies of their defs, classes and lambdas, whose
    decorators, defaults and bases are, nor those of their comprehensions, nor, given the test of an if only type
    checkers read (``guard``), the body of such an if.
    """
    pending = list(statements)
    while pending:
        node = pending.pop()
        yield node
        if guard is not None and isinstance(node, ast.If) and guard(node.test):
            pending.extend(node.orelse)
        elif isinstance(node, (ast.FunctionDef, ast.AsyncFunctionDef, ast.ClassDef, ast.Lambda)):
            pending.extend(_enclosing_expressions(node))
        elif not isinstance(node, (ast.ListComp, ast.SetComp, ast.GeneratorExp, ast.DictComp)):
            pending.extend(ast.iter_child_nodes(node))


def _module_scope_names(statements, guard=None):
    """
    The names statements bind in the module's scope; ``*`` where a star import in them may bind any name. With
    ``guard``, what an if only type checkers read binds is left out.
    """
    names = set()
    for node in _module_scope_nodes(statements, guard):
        if isinstance(node, (ast.FunctionDef, ast.AsyncFunctionDef, ast.ClassDef)):
            names.add(node.name)
        elif isinstance(node, (ast.ListComp, ast.SetComp, ast.GeneratorExp, ast.DictComp)):
            names.update(_assignment_expression_targets(node))
        elif isinstance(node, ast.Name) and isinstance(node.ctx, (ast.Store, ast.Del)):
            names.add(node.id)
        elif isinstance(node, (ast.ExceptHandler, ast.MatchAs, ast.MatchStar)) and node.name:
            names.add(node.name)
        elif isinstance(node, ast.MatchMapping) and node.rest:
            names.add(node.rest)
        elif isinstance(node, (ast.Import, ast.ImportFrom)):
            names.update("*" if alias.name == "*" else alias.asname or alias.name.split('.')[0] for alias in node.names)
    return names


def _statements_that_run(body, guard):
    """A module's statements in order, with the else of an if only type checkers read in place of the if."""
    for statement in body:
        if isinstance(statement, ast.If) and guard(statement.test):
            yield from _statements_that_run(statement.orelse, guard)
        else:
            yield statement


def _declared_all(tree, star_binds_all=None):
    """
    The names a module lists in ``__all__``, which a star import of it binds: ``None`` where it lists none, and
    ``_UNKNOWN_ALL`` where ``__all__`` is anything but one list or tuple of strings assigned once in the module's own
    code, as where it is added to, changed, built, imported or bound by a function with ``global``. A star import of
    the module may bind ``__all__`` too, where the module it imports lists it: ``star_binds_all`` tells whether it
    may, and without it every star import may.
    """
    guard = _type_checking_guard(tree)

    def binds_all(node):
        return (isinstance(node, ast.ImportFrom) and any(alias.name == "*" for alias in node.names)
                and (star_binds_all is None or star_binds_all(node)))

    if any(isinstance(node, ast.Global) and "__all__" in node.names for node in _run_nodes(tree, guard)):
        # a function may bind it whenever it is called
        return _UNKNOWN_ALL
    if any(isinstance(node, ast.NamedExpr) and isinstance(node.target, ast.Name) and node.target.id == "__all__"
           for node in _module_evaluated_nodes(tree.body, guard)):
        # bound by an assignment expression, as one in a comprehension of the module's binds it in the module
        return _UNKNOWN_ALL
    running = list(_statements_that_run(tree.body, guard))
    assignments = [_all_assignment(statement) for statement in running if _all_assignment(statement)]
    tuple_assigned = bool(assignments) and all(isinstance(value, ast.Tuple) for _, value in assignments)
    if not tuple_assigned and _all_changed_in_functions(tree, guard):
        # a function may change the list whenever it is called; a tuple it cannot change, and one the module binds
        # again, or more than once, is told below
        return _UNKNOWN_ALL
    # what the module's own scope does with it, as it runs: a function's names of its own are its, and an if only
    # type checkers read does not run
    nodes = list(_module_scope_nodes(tree.body, guard))
    if _postpones_annotations(tree):
        # the annotations of a module that postpones them are kept as strings, never evaluated
        postponed = {id(part) for node in nodes if isinstance(node, ast.AnnAssign) for part in ast.walk(node.annotation)}
        nodes = [node for node in nodes if id(node) not in postponed]
    else:
        # the annotations of the module's variables, and the parameter and return annotations of a def, run where
        # they are, as its defaults do: one that may change the list leaves what it lists unknown, while one that
        # only reads it, as an item of it, is not a use of it that binds or changes it
        def annotation_nodes(annotation):
            parents = {id(child): parent for parent in ast.walk(annotation) for child in ast.iter_child_nodes(parent)}
            found = list(_module_scope_nodes([annotation], guard))
            return found, any(_changes_all(node, parents.get(id(node))) for node in found)

        read_only = set()
        for statement in [node for node in nodes if isinstance(node, ast.AnnAssign)]:
            found, changed = annotation_nodes(statement.annotation)
            if changed:
                return _UNKNOWN_ALL
            read_only.update(id(node) for node in found)
        definitions = [node for node in nodes if isinstance(node, (ast.FunctionDef, ast.AsyncFunctionDef))]
        nodes = [node for node in nodes if id(node) not in read_only]
        while definitions:
            for annotation in _function_annotations(definitions.pop()):
                found, changed = annotation_nodes(annotation)
                if changed:
                    return _UNKNOWN_ALL
                definitions += [node for node in found if isinstance(node, (ast.FunctionDef, ast.AsyncFunctionDef))]
    if any(isinstance(node, (ast.Import, ast.ImportFrom)) and any((alias.asname or alias.name.split('.')[0]) == "__all__"
                                                                for alias in node.names) for node in nodes):
        # bound by an import: what it lists is another module's
        return _UNKNOWN_ALL
    # an annotation without a value declares the name and binds nothing
    declarations = {id(node.target) for node in nodes if isinstance(node, ast.AnnAssign) and node.value is None}

    def all_uses(candidates):
        # what reads, binds or deletes the name: a name of the tree, a capture of a case, the name of a handled
        # exception
        return [node for node in candidates
                if isinstance(node, ast.Name) and node.id == "__all__" and id(node) not in declarations
                or isinstance(node, (ast.MatchAs, ast.MatchStar, ast.ExceptHandler)) and node.name == "__all__"
                or isinstance(node, ast.MatchMapping) and node.rest == "__all__"]

    uses = all_uses(nodes)
    star = any(binds_all(node) for node in nodes)
    if not uses:
        # without one of its own the module has what a star import binds, if one may bind it
        return _UNKNOWN_ALL if star else None
    if all(isinstance(node, ast.ExceptHandler) for node in uses):
        # the name of a handled exception is deleted as the handler ends: the module is left without one, unless a
        # star import may have bound one that a handler not entered leaves
        return _UNKNOWN_ALL if star else None
    # what the module lists is what the last statement of its own that uses the name assigns it, in order: a list or
    # tuple of strings assigned alone; whatever came before it is replaced
    kept = {id(node) for node in nodes}
    last = None
    for statement in running:
        scope_nodes = [node for node in _module_scope_nodes([statement], guard) if id(node) in kept]
        own = all_uses(scope_nodes)
        if any(binds_all(node) for node in scope_nodes):
            # a star import may bind it too, where the other module lists it
            own.append(statement)
        if own:
            last = statement, own
    assignment = _all_assignment(last[0]) if last else None
    if (assignment is None or len(last[1]) != 1 or assignment[0] is not last[1][0]
            or not isinstance(assignment[1], (ast.List, ast.Tuple))
            or not all(isinstance(element, ast.Constant) and isinstance(element.value, str)
                       for element in assignment[1].elts)):
        return _UNKNOWN_ALL
    return {element.value for element in assignment[1].elts}


def _all_assignment(statement):
    """
    The target and the value of a statement that assigns ``__all__`` alone, as ``__all__ = [...]`` or
    ``__all__: list[str] = [...]`` does, or ``None``.
    """
    if (isinstance(statement, ast.Assign) and len(statement.targets) == 1
            and isinstance(statement.targets[0], ast.Name) and statement.targets[0].id == "__all__"):
        return statement.targets[0], statement.value
    if (isinstance(statement, ast.AnnAssign) and statement.value is not None
            and isinstance(statement.target, ast.Name) and statement.target.id == "__all__"):
        return statement.target, statement.value
    return None


def _run_nodes(tree, guard):
    """The nodes of a module, but those of the bodies of ifs only type checkers read (``guard``), which never run."""
    pending = [tree]
    while pending:
        node = pending.pop()
        yield node
        if isinstance(node, ast.If) and guard(node.test):
            pending.extend([node.test] + node.orelse)
        else:
            pending.extend(ast.iter_child_nodes(node))


def _guard_in_functions(tree, guard):
    """
    The test of an if only type checkers read, in the module (``guard``) or in a function: ``TYPE_CHECKING`` the
    module imports from typing or typing_extensions, or reads from either as it imports it, by a statement of its own
    that always runs, where nothing else binds that name in the module's scope, so that a function reads what the
    module imported whenever it is called, unless it, or a function or class around it, binds the name itself; and
    where the flag of a module is not set since (``_flag_tests_kept``).
    """
    attributes_kept, names_kept = _flag_tests_kept(tree)
    typing_modules = ("typing", "typing_extensions")
    flags, modules = set(), set()
    # an import of typing's flag in a block of the module's own code binds the same false value, as one in every way
    # through a version check does; a way that does not bind it leaves the name unbound, and its test raises
    for statement in _module_scope_nodes(tree.body):
        if isinstance(statement, ast.ImportFrom) and statement.module in typing_modules and not statement.level:
            # by name, or by a star import, which binds it as typing and typing_extensions both list it
            flags.update("TYPE_CHECKING" if alias.name == "*" else alias.asname or alias.name
                         for alias in statement.names if alias.name in ("TYPE_CHECKING", "*"))
        elif isinstance(statement, ast.Import):
            modules.update(alias.asname or alias.name for alias in statement.names if alias.name in typing_modules)

    if not names_kept:
        flags.clear()
    if not attributes_kept:
        modules.clear()
    # a name of the builtins reads the builtin, which is true, where nothing has bound it yet: such a name is the flag
    # (or typing) only as the imports the module opens with bind it, before any of its code runs that may read it; a
    # docstring, or a literal assigned to names, reads nothing: a constant, or a tuple of literals
    builtin_names = set(dir(builtins))

    def literal(node):
        return isinstance(node, ast.Constant) or (isinstance(node, ast.Tuple) and all(map(literal, node.elts)))

    opening = set()
    for statement in tree.body:
        if isinstance(statement, ast.ImportFrom):
            if statement.module in typing_modules and not statement.level:
                opening.update((alias.asname or alias.name, "flag") for alias in statement.names
                               if alias.name == "TYPE_CHECKING")
        elif isinstance(statement, ast.Import):
            opening.update((alias.asname or alias.name, "module") for alias in statement.names
                           if alias.name in typing_modules)
        elif not ((isinstance(statement, ast.Expr) and isinstance(statement.value, ast.Constant))
                  or (isinstance(statement, ast.Assign) and literal(statement.value)
                      and all(isinstance(target, ast.Name) for target in statement.targets))):
            break

    def may_be_builtin(key):
        return key[0] in builtin_names and key not in opening

    def key_of(test):
        # the name a test reads as typing's flag, and how: the flag itself, or the flag of typing as an attribute
        if isinstance(test, ast.Name) and test.id in flags:
            return test.id, "flag"
        if (isinstance(test, ast.Attribute) and test.attr == "TYPE_CHECKING" and isinstance(test.value, ast.Name)
                and test.value.id in modules):
            return test.value.id, "module"
        return None

    def counted(skipped):
        # how many statements bind each name, the bodies of the ifs ``skipped`` reads, which do not run, left out
        bindings = {name: 0 for name in flags | modules}
        # the names typing's flag is imported as, by name or by a star import, and apart from them the names typing and
        # typing_extensions are imported as: each import of one kind gives the name the same value, while a name bound
        # both ways holds the flag or a module, which are not the same
        typing_bound, typing_modules_bound = set(), set()
        # what binds the names in the module's scope, and a function that binds them there with global
        for node in _module_scope_nodes(tree.body, skipped):
            bound = []
            typing_star = (isinstance(node, ast.ImportFrom) and node.module in typing_modules and not node.level)
            if typing_star:
                typing_bound.update("TYPE_CHECKING" if alias.name == "*" else alias.asname or alias.name
                                    for alias in node.names if alias.name in ("TYPE_CHECKING", "*"))
                bound = ["*" if alias.name == "*" else alias.asname or alias.name
                         for alias in node.names if alias.name != "TYPE_CHECKING"]
            elif isinstance(node, ast.Import):
                typing_modules_bound.update(alias.asname or alias.name for alias in node.names if alias.name in typing_modules)
                bound = [alias.asname or alias.name.split('.')[0] for alias in node.names if alias.name not in typing_modules]
            elif isinstance(node, ast.ImportFrom):
                bound = ["*" if alias.name == "*" else (alias.asname or alias.name.split('.')[0]) for alias in node.names]
            elif isinstance(node, ast.Name) and isinstance(node.ctx, (ast.Store, ast.Del)):
                bound = [node.id]
            elif isinstance(node, (ast.FunctionDef, ast.AsyncFunctionDef, ast.ClassDef)):
                bound = [node.name]
            elif isinstance(node, (ast.ExceptHandler, ast.MatchAs, ast.MatchStar)) and node.name:
                bound = [node.name]
            elif isinstance(node, ast.MatchMapping) and node.rest:
                bound = [node.rest]
            elif isinstance(node, (ast.ListComp, ast.SetComp, ast.GeneratorExp, ast.DictComp)):
                bound = list(_assignment_expression_targets(node))
            for name in bound:
                if name == "*" and typing_star:
                    # a star import of typing binds its flag (typing_bound), and of the other names what it lists, where
                    # that is known
                    listed = _typing_star_names(node.module)
                    bindings = {key: count if key == "TYPE_CHECKING" or listed is not None and key not in listed else 2
                                for key, count in bindings.items()}
                elif name == "*":
                    # a star import may bind any name
                    bindings = {key: 2 for key in bindings}
                elif name in bindings:
                    bindings[name] += 1
        for name in typing_bound & set(bindings):
            bindings[name] += 1
        for name in typing_modules_bound & set(bindings):
            bindings[name] += 1
        for node in ast.walk(tree):
            if isinstance(node, ast.Global):
                for name in set(node.names) & set(bindings):
                    bindings[name] = 2
        # and the names a counted import of typing's flag, or of typing, binds, with which of them it is
        return bindings, ({(name, "flag") for name in typing_bound & flags}
                          | {(name, "module") for name in typing_modules_bound & modules})

    # a name only one statement binds, an import of typing's flag (or of typing), is the flag, and an if on it never
    # runs, nor does what binds the name in it, by a statement or by an assignment expression in the annotations of a
    # def, which run where the def is; from every name trusted, the names that what is counted, without the ifs on the
    # names trusted, binds more than once, or once but not by such an import, are dropped until none is: a binding
    # left out runs only if another, counted, gives the name a value that is true, and the bodies of the ifs on a name
    # that is dropped are counted from then on. A name nothing counted binds is kept, as an import of it may be in the
    # body of an if on a name that is dropped later; counts only grow as names are dropped, so none comes back. A name
    # is trusted as what its one import binds it to: the flag, read by name, or typing, whose flag is an attribute
    trusted = {key for key in {(name, "flag") for name in flags} | {(name, "module") for name in modules}
               if not may_be_builtin(key)}
    while True:
        bindings, typed = counted(lambda test, trusted=frozenset(trusted): key_of(test) in trusted)
        annotated = _annotation_targets(tree.body, lambda test, trusted=frozenset(trusted): key_of(test) in trusted)
        totals = {name: number + (name in annotated) for name, number in bindings.items()}
        found = {key for key in trusted if totals[key[0]] == 0 or totals[key[0]] == 1 and key in typed}
        if found == trusted:
            break
        trusted = found
    once = {key for key in trusted if totals[key[0]] == 1}
    once_names = {name for name, _ in once}
    # the tests in a function or a class that binds the name the test reads itself, and so reads its own
    shadowed = set()
    for scope in ast.walk(tree):
        if isinstance(scope, (ast.FunctionDef, ast.AsyncFunctionDef, ast.Lambda, ast.ClassDef)):
            own = _scope_locals(scope) & once_names
            if own:
                # a class's names are not seen by its methods, which read the module's
                inside = _scope_own_nodes(scope.body) if isinstance(scope, ast.ClassDef) else ast.walk(scope)
                shadowed.update(id(node.test) for node in inside if isinstance(node, ast.If)
                                and (key_of(node.test) or (None,))[0] in own)
    return lambda test: guard(test) or (key_of(test) in once and id(test) not in shadowed)


def _changes_all(node, parent):
    """
    Whether a node, whose parent is given, may change the list a bare ``__all__`` names there: a call of a method of
    it, an item of it assigned or deleted, an addition to it in place, or a read of it that hands it on.
    """
    return ((isinstance(node, ast.AugAssign) and isinstance(node.target, ast.Name) and node.target.id == "__all__")
            or (isinstance(node, ast.Attribute) and isinstance(node.value, ast.Name) and node.value.id == "__all__")
            or (isinstance(node, ast.Subscript) and isinstance(node.ctx, (ast.Store, ast.Del))
                and isinstance(node.value, ast.Name) and node.value.id == "__all__")
            or _all_escapes(node, parent))


def _all_escapes(node, parent):
    """
    Whether a read of ``__all__`` hands the list where it may be changed, as by another name: anything but a test of
    whether it holds something, which compares its items, a test of whether it is empty, a loop over it or an item of
    it. A call may be of a name the code binds to anything, and an object compared with it is handed it, as is the
    value of an and or an or.
    """
    if not (isinstance(node, ast.Name) and node.id == "__all__" and isinstance(node.ctx, ast.Load)):
        return False
    if isinstance(parent, ast.Compare):
        # the last operand of a test of whether it holds something: one before it is handed to the next test too
        return not (parent.comparators[-1] is node and isinstance(parent.ops[-1], (ast.In, ast.NotIn)))
    if isinstance(parent, (ast.For, ast.AsyncFor, ast.comprehension)) and parent.iter is node:
        return False
    if isinstance(parent, (ast.If, ast.While, ast.IfExp, ast.Assert)) and parent.test is node:
        # whether it holds anything: the test, not the list, is what the code goes on with
        return False
    if isinstance(parent, ast.UnaryOp) and isinstance(parent.op, ast.Not):
        return False
    return not (isinstance(parent, ast.Subscript) and parent.value is node and isinstance(parent.ctx, ast.Load))


def _all_changed_in_functions(tree, guard=lambda test: False):
    """
    Whether code that is not the module's own may change the module's ``__all__``: a function, a class body, a lambda
    or a comprehension that calls a method of it, assigns or deletes an item of it, or adds to it in place, where the
    name is the module's there. It is resolved as Python resolves it: a scope that binds it has its own, unless it
    says ``global``; a nested function sees the one of the function around it; a class body sees the module's until
    it binds one of its own. The body of an if only type checkers read (``guard``) never runs.
    """
    comprehensions = (ast.ListComp, ast.SetComp, ast.GeneratorExp, ast.DictComp)
    guard = _guard_in_functions(tree, guard)
    # from __future__ import annotations keeps the annotations of variables as strings, never evaluated, and those
    # of a function's own variables are never evaluated either
    postponed = _postpones_annotations(tree)
    unevaluated = set()

    changes = _changes_all

    def declared(scope, kind):
        # a global or nonlocal statement of the scope itself, not of one nested in it
        found = False
        for node in _scope_own_nodes(scope.body):
            if isinstance(node, kind) and "__all__" in node.names:
                found = True
        return found

    def visit(node, here, closure, counted, parent=None):
        # here: whether a bare __all__ is the module's at the node; closure: what it is for a function nested there;
        # counted: whether a change there is one code other than the module's makes
        if isinstance(node, (ast.FunctionDef, ast.AsyncFunctionDef, ast.Lambda)):
            arguments = node.args
            outer = list(getattr(node, "decorator_list", [])) + arguments.defaults + [d for d in arguments.kw_defaults if d is not None]
            if not isinstance(node, ast.Lambda) and not postponed:
                # its parameter and return annotations run where it is defined too, unless the module postpones them
                outer += _function_annotations(node)
            if any(visit(child, here, closure, counted) for child in outer):
                return True
            if not isinstance(node, ast.Lambda) and declared(node, ast.Global):
                inner = True
            elif not isinstance(node, ast.Lambda) and declared(node, ast.Nonlocal):
                inner = closure
            else:
                inner = closure and "__all__" not in _scope_locals(node)
            body = [node.body] if isinstance(node, ast.Lambda) else node.body
            if not isinstance(node, ast.Lambda):
                unevaluated.update(id(own) for own in _scope_own_nodes(node.body) if isinstance(own, ast.AnnAssign))
            return any(visit(child, inner, inner, True) for child in body)
        if isinstance(node, comprehensions):
            if visit(node.generators[0].iter, here, closure, counted, node.generators[0]):
                return True
            inner = closure and "__all__" not in _scope_locals(node)
            rest = [(child, node) for child in ([node.key, node.value] if isinstance(node, ast.DictComp) else [node.elt])]
            for index, generator in enumerate(node.generators):
                rest += [(child, generator) for child in generator.ifs + ([generator.iter] if index else [])]
            return any(visit(child, inner, inner, True, owner) for child, owner in rest)
        if isinstance(node, ast.ClassDef):
            outer = node.decorator_list + node.bases + [keyword.value for keyword in node.keywords]
            if any(visit(child, here, closure, counted) for child in outer):
                return True
            if declared(node, ast.Global):
                return any(visit(child, True, closure, True) for child in node.body)
            if declared(node, ast.Nonlocal) or "__all__" not in _scope_locals(node):
                # a name the class does not bind is the one of the function around it
                return any(visit(child, closure, closure, True) for child in node.body)
            # one the class binds is looked up in the class, then in the module: the module's until it is bound
            bound = False
            for statement in node.body:
                if visit(statement, not bound, closure, True):
                    return True
                bound = _all_bound_after(statement, bound)
            return False
        if isinstance(node, ast.If) and guard(node.test):
            return any(visit(child, here, closure, counted, node) for child in [node.test] + node.orelse)
        if isinstance(node, ast.AnnAssign) and (postponed or id(node) in unevaluated):
            return any(visit(child, here, closure, counted, node) for child in [node.target, node.value]
                       if child is not None)
        if here and counted and changes(node, parent):
            return True
        return any(visit(child, here, closure, counted, node) for child in ast.iter_child_nodes(node))

    return any(visit(statement, True, True, False) for statement in tree.body)


def _all_bound_after(statement, bound):
    """
    Whether a class body has ``__all__`` bound after a statement, given whether it had before: an if leaves it bound
    where both of its ways through do, and a statement that may delete it, as ``del`` or the end of a handler of an
    exception named so, leaves it unbound.
    """
    if isinstance(statement, ast.If):
        return _all_bound_after_each(statement.body, bound) and _all_bound_after_each(statement.orelse, bound)
    if getattr(statement, "finalbody", None) and _all_bound_after_each(statement.finalbody, False):
        # a finally that binds it runs last, whatever the rest of the try did
        return True
    if any((isinstance(node, ast.Name) and node.id == "__all__" and isinstance(node.ctx, ast.Del))
           or (isinstance(node, ast.ExceptHandler) and node.name == "__all__")
           for node in _scope_own_nodes([statement])):
        # deleted, as the name of a handled exception is when the handler ends
        return False
    return bound or _binds_all(statement)


def _all_bound_after_each(statements, bound):
    """Whether a class body has ``__all__`` bound after statements that run one after another."""
    for statement in statements:
        bound = _all_bound_after(statement, bound)
    return bound


def _binds_all(statement):
    """Whether a statement binds ``__all__`` whenever it runs: not in a branch or a block that may not run."""
    if isinstance(statement, ast.Assign):
        # the names a target binds: not those an item or an attribute it assigns reads
        pending = list(statement.targets)
        while pending:
            target = pending.pop()
            if isinstance(target, ast.Name) and target.id == "__all__":
                return True
            if isinstance(target, (ast.Tuple, ast.List)):
                pending.extend(target.elts)
            elif isinstance(target, ast.Starred):
                pending.append(target.value)
        return False
    if isinstance(statement, ast.Expr) and isinstance(statement.value, ast.NamedExpr):
        return isinstance(statement.value.target, ast.Name) and statement.value.target.id == "__all__"
    if isinstance(statement, ast.AnnAssign):
        return statement.value is not None and isinstance(statement.target, ast.Name) and statement.target.id == "__all__"
    if isinstance(statement, (ast.FunctionDef, ast.AsyncFunctionDef, ast.ClassDef)):
        return statement.name == "__all__"
    if isinstance(statement, (ast.Import, ast.ImportFrom)):
        return any((alias.asname or alias.name.split('.')[0]) == "__all__" for alias in statement.names)
    return False


def _module_evaluated_nodes(statements, guard):
    """
    The nodes of statements that the module's scope evaluates: its comprehensions, whose assignment expressions bind
    in it, and the decorators, defaults, annotations and bases of its defs, classes and lambdas, not their bodies,
    nor the bodies of ifs only type checkers read (``guard``).
    """
    pending = list(statements)
    while pending:
        node = pending.pop()
        yield node
        if isinstance(node, ast.If) and guard(node.test):
            pending.extend(node.orelse)
        elif isinstance(node, (ast.FunctionDef, ast.AsyncFunctionDef, ast.Lambda)):
            arguments = node.args
            pending.extend(getattr(node, "decorator_list", []))
            pending.extend(arguments.defaults)
            pending.extend(default for default in arguments.kw_defaults if default is not None)
            # annotations a module evaluates where it does not postpone them, which is not told here
            parameters = arguments.posonlyargs + arguments.args + arguments.kwonlyargs + [arguments.vararg, arguments.kwarg]
            pending.extend(parameter.annotation for parameter in parameters if parameter is not None and parameter.annotation is not None)
            if getattr(node, "returns", None) is not None:
                pending.append(node.returns)
        elif isinstance(node, ast.ClassDef):
            pending.extend(node.decorator_list + node.bases + [keyword.value for keyword in node.keywords])
        else:
            pending.extend(ast.iter_child_nodes(node))


def _scope_own_nodes(statements):
    """The nodes of the statements of a scope, without those of the functions, classes and lambdas nested in it."""
    pending = list(statements)
    while pending:
        node = pending.pop()
        yield node
        if not isinstance(node, (ast.FunctionDef, ast.AsyncFunctionDef, ast.ClassDef, ast.Lambda)):
            pending.extend(ast.iter_child_nodes(node))


def _scope_locals(scope):
    """
    The names a function, a lambda, a class body or a comprehension binds in its own scope: its parameters and what
    its body binds without ``global`` or ``nonlocal``, a lambda's assignment expressions, and a comprehension's
    targets.
    """
    if isinstance(scope, (ast.ListComp, ast.SetComp, ast.GeneratorExp, ast.DictComp)):
        return {node.id for generator in scope.generators for node in ast.walk(generator.target)
                if isinstance(node, ast.Name)}
    names = set()
    if isinstance(scope, (ast.FunctionDef, ast.AsyncFunctionDef, ast.Lambda)):
        arguments = scope.args
        for argument in arguments.posonlyargs + arguments.args + arguments.kwonlyargs + [arguments.vararg, arguments.kwarg]:
            if argument is not None:
                names.add(argument.arg)
    if isinstance(scope, ast.Lambda):
        names.update(node.target.id for node in _scope_own_nodes([scope.body])
                     if isinstance(node, ast.NamedExpr) and isinstance(node.target, ast.Name))
        return names
    declared = {name for node in _scope_own_nodes(scope.body) if isinstance(node, (ast.Global, ast.Nonlocal)) for name in node.names}
    names.update(set(_module_scope_names(scope.body)) - {"*"})
    # and the assignment expressions of the parameter and return annotations of its defs, which run in it
    names.update(target for node in _scope_own_nodes(scope.body) if isinstance(node, (ast.FunctionDef, ast.AsyncFunctionDef))
                 for annotation in _function_annotations(node) for target in _assignment_expression_targets(annotation))
    return names - declared


# an __all__ the processor does not read (_declared_all)
_UNKNOWN_ALL = object()


def _imported(statement, alias, resolve=None):
    """
    What an import binds a name to: the dotted name it imports, or for an import from a module, the name ``resolve``
    gives it, where it is given; a relative import without it is not known (``None``).
    """
    if isinstance(statement, ast.Import):
        return alias.name if alias.asname else alias.name.split('.')[0]
    if resolve is not None and (statement.level > 0 or statement.module):
        return resolve(statement.level, statement.module, alias.name)
    if statement.level == 0 and statement.module:
        return f"{statement.module}.{alias.name}"
    return None


def _enclosing_expressions(definition):
    """
    The expressions of a def, a class or a lambda that run where it is defined, not in its own scope: its decorators
    and defaults, and the bases and keywords of a class.
    """
    if isinstance(definition, ast.ClassDef):
        return [*definition.decorator_list, *definition.bases, *(keyword.value for keyword in definition.keywords)]
    arguments = definition.args
    defaults = [*arguments.defaults, *(default for default in arguments.kw_defaults if default is not None)]
    return defaults if isinstance(definition, ast.Lambda) else [*definition.decorator_list, *defaults]


def _assignment_expression_targets(expression):
    """
    The names the assignment expressions of an expression bind in the scope it runs in, as those of its
    comprehensions do, leaving out those in the body of a lambda, which binds them in its own scope.
    """
    names = []
    pending = [expression]
    while pending:
        node = pending.pop()
        if isinstance(node, (ast.Lambda, ast.FunctionDef, ast.AsyncFunctionDef, ast.ClassDef)):
            pending.extend(_enclosing_expressions(node))
            continue
        if isinstance(node, ast.NamedExpr) and isinstance(node.target, ast.Name):
            names.append(node.target.id)
        pending.extend(ast.iter_child_nodes(node))
    return names


def _function_annotations(function):
    """The parameter and return annotations of a def."""
    arguments = function.args
    annotations = [argument.annotation for argument in (*arguments.posonlyargs, *arguments.args, *arguments.kwonlyargs,
                                                        arguments.vararg, arguments.kwarg)
                   if argument is not None and argument.annotation is not None]
    return annotations + ([function.returns] if function.returns is not None else [])


def _postpones_annotations(module):
    """
    Whether a module imports ``annotations`` from ``__future__``, so that its annotations are never evaluated. The
    compiler reads the name of the module alone: ``from .__future__ import annotations`` postpones them too.
    """
    return any(isinstance(statement, ast.ImportFrom) and statement.module == "__future__"
               and any(alias.name == "annotations" for alias in statement.names) for statement in module.body)


def _dropped_values(expressions):
    """
    The values that evaluating expressions whose results are dropped gives and drops, in the order Python evaluates
    them: the expressions, the bounds and step of a slice, and the elements of a tuple, list or set display and the
    keys and values of a dictionary display among them, but for a starred element or a ``**`` entry, which unpacks its
    value.
    """
    pending = list(reversed(expressions))
    while pending:
        node = pending.pop()
        if isinstance(node, ast.Slice):
            pending.extend(part for part in (node.step, node.upper, node.lower) if part is not None)
        elif isinstance(node, (ast.Tuple, ast.List, ast.Set)):
            pending.extend(reversed(node.elts))
        elif isinstance(node, ast.Dict):
            entries = []
            for key, value in zip(node.keys, node.values):
                if key is None and isinstance(value, ast.Dict):
                    # a ** entry copies the entries of a dictionary display without using their values
                    entries.append(value)
                elif key is None:
                    # and unpacks any other value, as a starred element does
                    entries.append(ast.copy_location(ast.Starred(value=value, ctx=ast.Load()), value))
                else:
                    entries.extend([key, value])
            pending.extend(reversed(entries))
        else:
            yield node


def _dropped_parts(target):
    """
    The parts of the target of an annotated variable without a value that are evaluated and then dropped: the object
    and the subscript of a subscription, the object of an attribute (``_dropped_values``).
    """
    return _dropped_values([target.value, target.slice] if isinstance(target, ast.Subscript) else [target.value])


def _dropped_assignment_expression_targets(values):
    """
    The names the assignment expressions of dropped values bind, where a generator expression runs only its first
    iterable, as it is never iterated.
    """
    names = []
    for value in values:
        names.extend(_assignment_expression_targets(value.generators[0].iter if isinstance(value, ast.GeneratorExp)
                                                    else value))
    return names


def _target_assignment_expression_targets(target):
    """
    The names the assignment expressions bind that evaluating the target of an annotated variable without a value
    runs: those of its dropped parts (``_dropped_parts``).
    """
    if not isinstance(target, (ast.Subscript, ast.Attribute)):
        return _assignment_expression_targets(target)
    return _dropped_assignment_expression_targets(_dropped_parts(target))


def _annotation_assignment_expression_targets(statement):
    """
    The names the assignment expressions of the annotation of an annotated variable bind: the annotation of a plain
    name is kept in the annotations of the module, while that of any other target is evaluated and dropped.
    """
    if statement.simple:
        return _assignment_expression_targets(statement.annotation)
    return _dropped_assignment_expression_targets(_dropped_values([statement.annotation]))


# the value of a name a function has not bound yet on a path
_UNBOUND = object()
# a name a module of the project does not bind (_module_export)
_NOT_BOUND = object()
# the value of a name a class body has not bound yet, where the enclosing scope is the module: the module's binding
_OUTER = object()


class _FunctionScope(dict):
    """
    The names visible in a function body, as _function_scope gives them, or in a class body, as _class_scope gives
    them; ``own`` are those the function or class binds itself, whose value changes as the body is read in order, and
    ``closure`` the value each of them holds for the functions defined in the body. ``dead`` marks a path that
    returned, raised, broke or continued. In a class body, ``initial`` is the value each of its own names holds until
    the body binds it, and ``enclosing`` the scope its functions, lambdas and comprehensions see. ``module`` marks
    module-level code, and ``globals`` is the value every binding of the module gives each name it binds.
    ``resolve`` gives the name an import from a module binds, where it is known.
    """
    own = frozenset()
    closure = {}
    dead = False
    initial = {}
    enclosing = None
    module = False
    globals = {}
    resolve = None
