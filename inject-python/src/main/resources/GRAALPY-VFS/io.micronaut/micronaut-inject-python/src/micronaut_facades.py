"""
Curated Python modules (facades) at compile time.

A facade gathers the names of several Java packages behind one import (``from pyronaut import http``,
then ``@http.Get``, ``http.HttpResponse``, ``http.ok(...)``, ``http.CREATED``). It exists only in the
Python namespace: the compiler resolves every facade name to the Java type, static method or enum constant
it stands for. ``FacadeImportRewriter`` rewrites the compile-time tree of a module so its facade imports
and references become the equivalent Java imports and references, which the transformer and the processor
already understand: the annotation metadata and the generated classes are those a direct import of the Java
packages gives. The source that runs keeps its facade imports, which the Java import finder serves.

A facade is resolved by the Java side (``io.micronaut.python.imports.PythonImportMappings``):
``callback_get_facade(name)`` returns the resolved module, an error message, or None for a name that is
no facade.
"""
import ast
import keyword
from typing import Dict, List, Optional, Set, Tuple

TYPE_KINDS = frozenset({'ANNOTATION', 'INTERFACE', 'CLASS', 'ENUM'})
GENERATED_PREFIX = '_facade_'


class FacadeMember:
    """A name a facade exports: a Java type, a static method or enum constant of one, or a nested facade."""

    __slots__ = ('name', 'kind', 'binary_name', 'member_name')

    def __init__(self, name: str, kind: str, binary_name: str, member_name: Optional[str]):
        self.name = name
        self.kind = kind
        self.binary_name = binary_name
        self.member_name = member_name

    def target(self) -> str:
        return self.binary_name if self.member_name is None else f'{self.binary_name}#{self.member_name}'


class Facade:
    """A resolved facade."""

    def __init__(self, name: str, active: bool, inactive_reason: Optional[str], members: Dict[str, FacadeMember]):
        self.name = name
        self.active = active
        self.inactive_reason = inactive_reason
        self.members = members

    def annotation_names(self) -> Set[str]:
        return {name for name, member in self.members.items() if member.kind == 'ANNOTATION'}

    def nested_modules(self) -> List[FacadeMember]:
        return [member for member in self.members.values() if member.kind == 'MODULE']


class FacadeRegistry:
    """The facades the Java side resolves, cached per module name."""

    def __init__(self, callback_get_facade, facade_names=None):
        self.callback_get_facade = callback_get_facade
        # the mapped module names: a name outside them is no facade, without asking the Java side
        self.names = {str(name) for name in facade_names} if facade_names is not None else None
        self._cache: Dict[str, object] = {}

    def get(self, name: Optional[str]):
        """The facade of a module name, an error message, or None when the name is no facade."""
        if not name or self.callback_get_facade is None or (self.names is not None and name not in self.names):
            return None
        if name in self._cache:
            return self._cache[name]
        result = self.callback_get_facade(name)
        if result is None or isinstance(result, str):
            facade = result
        else:
            members = {}
            for member in result.members().values():
                member_name = member.memberName()
                members[str(member.name())] = FacadeMember(
                    str(member.name()), str(member.kind().name()), str(member.binaryName()),
                    str(member_name) if member_name is not None else None)
            inactive_reason = result.inactiveReason()
            facade = Facade(name, bool(result.active()), str(inactive_reason) if inactive_reason is not None else None, members)
        self._cache[name] = facade
        return facade

    def facade(self, name: Optional[str]) -> Optional[Facade]:
        """The facade of a module name when it is one and resolves, else None."""
        facade = self.get(name)
        return facade if isinstance(facade, Facade) else None


def python_module_of(java_package: str) -> str:
    """The Python module a Java package imports as: without ``io.`` for Micronaut, keyword-safe."""
    name = java_package[3:] if java_package.startswith('io.micronaut.') else java_package
    return '.'.join(f'{part}_' if keyword.iskeyword(part) else part for part in name.split('.'))


def import_of_type(binary_name: str, local_name: str) -> ast.ImportFrom:
    """``from <package> import <Type> as <local>`` for a Java type; a nested type imports from its outer type."""
    outer, _, nested = binary_name.partition('$')
    package, _, simple_name = outer.rpartition('.')
    module = python_module_of(package)
    if nested:
        parts = nested.split('$')
        module = f'{module}.{simple_name}' if not parts[:-1] else f"{module}.{simple_name}.{'.'.join(parts[:-1])}"
        simple_name = parts[-1]
    return ast.ImportFrom(
        module=module,
        names=[ast.alias(name=simple_name, asname=None if local_name == simple_name else local_name)],
        level=0
    )


def simple_name_of(binary_name: str) -> str:
    return binary_name.rsplit('.', 1)[-1].split('$')[-1]


def module_bound_names(tree: ast.Module) -> Set[str]:
    """Every name the module binds somewhere, so a generated alias never shadows one."""
    names = set()
    for node in ast.walk(tree):
        # a pattern capture, an except name and a PEP 695 type parameter bind a name too
        _bound_by(node, names)
        if isinstance(node, ast.arg):
            names.add(node.arg)
        names |= type_parameter_names(node)
    return names


SCOPE_NODES = (ast.FunctionDef, ast.AsyncFunctionDef, ast.Lambda, ast.ClassDef,
               ast.ListComp, ast.SetComp, ast.DictComp, ast.GeneratorExp)


def _bound_by(node: ast.AST, names: Set[str]):
    """Adds the names a node binds in the scope it belongs to, without entering nested scopes."""
    if isinstance(node, ast.Name) and isinstance(node.ctx, (ast.Store, ast.Del)):
        names.add(node.id)
    elif isinstance(node, (ast.FunctionDef, ast.AsyncFunctionDef, ast.ClassDef)):
        names.add(node.name)
    elif isinstance(node, (ast.Import, ast.ImportFrom)):
        for alias in node.names:
            if alias.name != '*':
                names.add(alias.asname or alias.name.split('.')[0])
    elif isinstance(node, ast.ExceptHandler) and node.name:
        names.add(node.name)
    elif isinstance(node, (ast.MatchAs, ast.MatchStar)) and node.name:
        names.add(node.name)
    elif isinstance(node, ast.MatchMapping) and node.rest:
        names.add(node.rest)


def irrefutable_pattern(pattern: ast.AST) -> bool:
    """Whether a match pattern matches every subject: a wildcard or a capture, alone or as an alternative."""
    if isinstance(pattern, ast.MatchAs):
        return pattern.pattern is None or irrefutable_pattern(pattern.pattern)
    return isinstance(pattern, ast.MatchOr) and any(irrefutable_pattern(p) for p in pattern.patterns)


def matches_every_subject(match: ast.Match) -> bool:
    """Whether a case of a match always runs: one whose pattern is irrefutable, without a guard."""
    return any(case.guard is None and irrefutable_pattern(case.pattern) for case in match.cases)


def scope_bindings(body: List[ast.AST]) -> Set[str]:
    """The names the statements of one scope bind, minus those declared global or nonlocal."""
    return scope_declarations(body)[0]


def scope_declarations(body: List[ast.AST]) -> Tuple[Set[str], Set[str]]:
    """
    The names the statements of one scope bind, minus those declared global or nonlocal, and the names they
    declare global, without entering nested scopes.
    """
    names, declared_global, declared_nonlocal = _scope_names(body)
    return names - declared_global - declared_nonlocal, declared_global


def _scope_names(body: List[ast.AST]) -> Tuple[Set[str], Set[str], Set[str]]:
    """Every name the statements of one scope bind, the names they declare global and those they declare nonlocal."""
    names: Set[str] = set()
    declared_global: Set[str] = set()
    declared_nonlocal: Set[str] = set()
    pending = list(body)
    while pending:
        node = pending.pop()
        _bound_by(node, names)
        if isinstance(node, ast.Global):
            declared_global.update(node.names)
        elif isinstance(node, ast.Nonlocal):
            declared_nonlocal.update(node.names)
        if isinstance(node, (ast.FunctionDef, ast.AsyncFunctionDef, ast.ClassDef)):
            # the decorators, defaults and annotations belong to this scope, the body does not
            pending.extend(node.decorator_list)
            if isinstance(node, ast.ClassDef):
                pending.extend(node.bases)
                pending.extend(class_keyword.value for class_keyword in node.keywords)
            else:
                pending.extend(d for d in node.args.defaults + node.args.kw_defaults if d is not None)
            continue
        if isinstance(node, COMPREHENSION_NODES):
            # an assignment expression in a comprehension binds in the scope that contains the comprehension, and
            # the first iterable is evaluated there
            names |= comprehension_assignment_targets(node)
            pending.append(node.generators[0].iter)
            continue
        if isinstance(node, SCOPE_NODES):
            continue
        pending.extend(ast.iter_child_nodes(node))
    return names, declared_global, declared_nonlocal


COMPREHENSION_NODES = (ast.ListComp, ast.SetComp, ast.DictComp, ast.GeneratorExp)


def comprehension_assignment_targets(node: ast.AST) -> Set[str]:
    """The names the assignment expressions of a comprehension, and of those nested in it, bind outside it."""
    names: Set[str] = set()
    pending = list(ast.iter_child_nodes(node))
    while pending:
        child = pending.pop()
        if isinstance(child, ast.NamedExpr):
            names.add(child.target.id)
        if isinstance(child, (ast.FunctionDef, ast.AsyncFunctionDef, ast.Lambda, ast.ClassDef)):
            continue
        pending.extend(ast.iter_child_nodes(child))
    return names


def global_rebindings(tree: ast.Module) -> Set[str]:
    """The module globals a function or class body assigns through a ``global`` declaration."""
    names: Set[str] = set()
    for node in ast.walk(tree):
        if isinstance(node, (ast.FunctionDef, ast.AsyncFunctionDef, ast.ClassDef)):
            bound, declared_global, _ = _scope_names(node.body)
            names |= bound & declared_global
    return names


# the statements that bind their targets whenever they complete; any other statement may or may not bind a name
CERTAIN_BINDINGS = (ast.Assign, ast.AugAssign, ast.AnnAssign, ast.FunctionDef, ast.AsyncFunctionDef, ast.ClassDef,
                    ast.Import, ast.ImportFrom, ast.TypeAlias)


def statement_bindings(statement: ast.stmt) -> Tuple[Set[str], Set[str], Set[str]]:
    """
    What one statement of a class body does to the class namespace once it completes: the names it certainly
    binds, the names it may bind (in a branch, a loop, a ``with`` body, an assignment expression, ...) and the
    names it certainly unbinds (``del``).
    """
    if isinstance(statement, ast.Delete):
        unbound: Set[str] = set()
        for target in statement.targets:
            for node in ast.walk(target):
                _bound_by(node, unbound)
        return set(), set(), unbound
    possible = _scope_names([statement])[0]
    certain: Set[str] = set()
    if isinstance(statement, CERTAIN_BINDINGS) and not (isinstance(statement, ast.AnnAssign) and statement.value is None):
        if isinstance(statement, ast.Assign):
            targets = statement.targets
        elif isinstance(statement, (ast.AugAssign, ast.AnnAssign)):
            targets = [statement.target]
        elif isinstance(statement, ast.TypeAlias):
            targets = [statement.name]
        else:
            targets = []
            _bound_by(statement, certain)
        for target in targets:
            for node in ast.walk(target):
                _bound_by(node, certain)
    return certain, possible - certain, set()


def type_parameter_names(node: ast.AST) -> Set[str]:
    """The names the PEP 695 type parameters of a function or class bind (``def f[T]``, ``class C[T]``)."""
    return {parameter.name for parameter in getattr(node, 'type_params', None) or []}


def parameter_names(arguments: ast.arguments) -> Set[str]:
    parameters = arguments.posonlyargs + arguments.args + arguments.kwonlyargs
    names = {parameter.arg for parameter in parameters}
    if arguments.vararg:
        names.add(arguments.vararg.arg)
    if arguments.kwarg:
        names.add(arguments.kwarg.arg)
    return names


def module_rebindings(tree: ast.Module, facades: FacadeRegistry) -> Set[str]:
    """
    The names the module binds at module level other than through a facade import, or that a function or class
    assigns through a ``global`` declaration: they shadow what a facade import binds, as a definition after a
    star import shadows its name.
    """
    statements = [
        statement for statement in tree.body
        if not (isinstance(statement, ast.ImportFrom) and statement.module and (
            facades.get(statement.module) is not None
            or any(facades.get(f'{statement.module}.{alias.name}') is not None for alias in statement.names)))
        and not (isinstance(statement, ast.Import) and any(facades.get(alias.name) is not None for alias in statement.names))
    ]
    # a module level global declaration changes nothing, so every name the statements bind counts
    return _scope_names(statements)[0] | global_rebindings(tree)


class FacadeImportRewriter:
    """
    Rewrites the facade imports and references of a module's compile-time tree to Java imports and references.

    * ``from pyronaut.http import Get, HttpResponse`` becomes ``from micronaut.http.annotation import Get`` and
      ``from micronaut.http import HttpResponse``; a star import imports every member.
    * ``from pyronaut import http``, ``import pyronaut.http as http`` and ``from pyronaut.http import client``
      bind a facade: ``http.Get`` becomes a reference to an imported ``Get``, ``http.HttpStatus.OK`` to the
      imported ``HttpStatus``'s ``OK``, and ``import pyronaut.http`` lets ``pyronaut.http.Get`` resolve likewise.
    * A static method or an enum constant (``http.ok``, ``CREATED``) becomes an attribute of its imported
      declaring type, so ``@http.Status(http.CREATED)`` carries the enum value.

    Unknown members, inactive facades and a bare ``import pyronaut.http`` used as ``http`` are reported.
    """

    def __init__(self, facades: FacadeRegistry):
        self.facades = facades
        self.validation_errors: List[str] = []
        # the statement or expression each error is about, in the order of validation_errors: its location
        self.validation_error_nodes: List[Optional[ast.AST]] = []
        # the facades the module imports, nested ones included: the run time serves them
        self.imported_facades: List[str] = []
        # bound name -> facade name, for a name bound to a facade (``http``) or to a namespace (``pyronaut``)
        self.module_bindings: Dict[str, str] = {}
        # bound name -> member, for a static method or an enum constant imported by name
        self.member_bindings: Dict[str, FacadeMember] = {}
        # the last segment of ``import pyronaut.http`` -> the facade, to report ``http.Get`` without a binding
        self.unbound_facade_names: Dict[str, str] = {}
        # binary name of a Java type -> the local names facade imports of the module body bind it to, with the
        # position of each import among the module's statements: a reference after one may use its name
        self.type_locals: Dict[str, List[Tuple[int, str]]] = {}
        # local name -> what the facade imports binding it stand for (member targets, facade names)
        self.facade_bound: Dict[str, Set[str]] = {}
        # the position of each statement of the module body, before the rewrite
        self.statement_positions: Dict[int, int] = {}
        # binary name of a Java type -> a local name a generated import binds at the top of the module
        self.generated_type_locals: Dict[str, str] = {}
        self.generated_imports: List[ast.stmt] = []
        self.bound_names: Set[str] = set()
        # the names the module binds at module level besides its facade imports
        self.module_rebound: Set[str] = set()
        # the facade names a read was left as written for where it may find the module binding (a class body that
        # may not have bound the name yet): the module keeps the binding the facade import makes
        self.kept_global_reads: Set[str] = set()
        self.star_imports_java = False

    # ----------------------------------------------------------------------------------------------------
    # entry point

    def rewrite(self, tree: ast.Module) -> ast.Module:
        if not self._imports_facades(tree):
            return tree
        self.bound_names = module_bound_names(tree) | self._star_imported_names(tree)
        self.module_rebound = module_rebindings(tree, self.facades)
        self.statement_positions = {id(statement): index for index, statement in enumerate(tree.body)}
        _ImportPass(self).visit(tree)
        _ReferencePass(self).visit(tree)
        _InitialBindingPass(self).visit(tree)
        if self.generated_imports:
            insert_at = 0
            for index, statement in enumerate(tree.body):
                if index == 0 and isinstance(statement, ast.Expr) and isinstance(getattr(statement, 'value', None), ast.Constant) \
                        and isinstance(statement.value.value, str):
                    insert_at = 1
                elif isinstance(statement, ast.ImportFrom) and statement.module == '__future__':
                    insert_at = index + 1
            tree.body[insert_at:insert_at] = self.generated_imports
        ast.fix_missing_locations(tree)
        return tree

    def _star_imported_names(self, tree: ast.Module) -> Set[str]:
        """
        The names the star imports of facades bind: the rewrite expands each into imports of the members, so a
        generated import must not use one (``from pyronaut.http import *`` binds ``HttpResponse``).
        """
        names: Set[str] = set()
        for node in ast.walk(tree):
            if isinstance(node, ast.ImportFrom) and node.level == 0 and any(alias.name == '*' for alias in node.names):
                facade = self.facades.facade(node.module)
                if facade is not None:
                    names.update(facade.members)
        return names

    def _imports_facades(self, tree: ast.Module) -> bool:
        """Whether the module imports a facade at all, so modules without one are left untouched cheaply."""
        found = False
        for node in ast.walk(tree):
            if isinstance(node, ast.ImportFrom) and node.level == 0 and node.module:
                if node.module == '__future__':
                    continue
                if any(alias.name == '*' for alias in node.names) and self.facades.get(node.module) is None:
                    self.star_imports_java = True
                if self.facades.get(node.module) is not None:
                    found = True
                elif any(self.facades.get(f'{node.module}.{alias.name}') is not None for alias in node.names if alias.name != '*'):
                    found = True
            elif isinstance(node, ast.Import):
                if any(self.facades.get(alias.name) is not None for alias in node.names):
                    found = True
        return found

    # ----------------------------------------------------------------------------------------------------
    # resolution

    def record_facade(self, facade: Facade):
        if facade.name in self.imported_facades:
            return
        self.imported_facades.append(facade.name)
        for nested in facade.nested_modules():
            nested_facade = self.facades.facade(nested.binary_name)
            if nested_facade is not None and nested_facade.active:
                self.record_facade(nested_facade)

    def error(self, message: str, node: Optional[ast.AST]):
        """Records a problem of the module with the node it is about, which locates it."""
        self.validation_errors.append(message)
        self.validation_error_nodes.append(node)

    def usable_facade(self, name: str, statement: str, node: Optional[ast.AST] = None) -> Optional[Facade]:
        """The facade a statement imports, reporting one that fails to resolve or whose sources are missing."""
        facade = self.facades.get(name)
        if isinstance(facade, str):
            self.error(f"Cannot import [{name}] in [{statement}]: {facade}", node)
            return None
        if facade is None:
            return None
        if not facade.active:
            self.error(f"Cannot import [{name}] in [{statement}]: {facade.inactive_reason}", node)
            return None
        self.record_facade(facade)
        return facade

    def unknown_member(self, facade: Facade, name: str) -> str:
        message = f"Python module [{facade.name}] has no member [{name}]"
        # imported on first use: the transformer module loads from its bytecode cache, without compiling
        import difflib
        suggestions = difflib.get_close_matches(name, list(facade.members), n=3)
        if suggestions:
            message += ". Did you mean " + ", ".join(f"[{s}]" for s in suggestions) + "?"
        return message

    def record_type_local(self, binary_name: str, local: str, node: ast.AST):
        """
        A facade import binds a Java type to a local name: a reference may use that name where it is certainly
        bound, after the import, when the import stands in the module body and nothing else binds the name.
        """
        position = self.statement_positions.get(id(node))
        if position is not None and local not in self.module_rebound:
            self.type_locals.setdefault(binary_name, []).append((position, local))

    def record_facade_binding(self, local: str, target: str):
        self.facade_bound.setdefault(local, set()).add(target)

    def local_for_type(self, binary_name: str, position: Optional[int] = None, visible=None) -> str:
        """
        The local name a reference to a Java type uses where it stands, in the statement of the module body at
        ``position``: the name a facade import before that statement binds the type to, when no other facade import
        binds it and ``visible`` finds the module binding of it there, else the name of a generated import.
        """
        if position is not None and not self.star_imports_java:
            for import_position, local in self.type_locals.get(binary_name, ()):
                if import_position < position and len(self.facade_bound.get(local, ())) == 1 \
                        and (visible is None or visible(local)):
                    return local
        return self.generated_local_for_type(binary_name)

    def _generate_import(self, binary_name: str, local: str):
        self.generated_type_locals.setdefault(binary_name, local)
        self.generated_imports.append(import_of_type(binary_name, local))

    def generated_local_for_type(self, binary_name: str) -> str:
        """
        A local name for a Java type that a generated import binds, at the top of the module, so it is bound before
        any statement runs and the module binds the name nowhere else: the local a facade import binds
        (``from pyronaut.http import HttpResponse``) is bound only where that import stands.
        """
        local = self.generated_type_locals.get(binary_name)
        if local is not None:
            return local
        simple_name = simple_name_of(binary_name)
        taken = set(self.generated_type_locals.values()) | self.bound_names
        local = simple_name if not self.star_imports_java and simple_name not in taken else GENERATED_PREFIX + simple_name
        counter = 2
        while local in taken:
            local = f'{GENERATED_PREFIX}{simple_name}_{counter}'
            counter += 1
        self._generate_import(binary_name, local)
        return local

    def reference_to(self, member: FacadeMember, generated: bool = False, position: Optional[int] = None,
                     visible=None) -> ast.expr:
        """
        The expression standing for a type, static method or enum constant member where it stands (see
        ``local_for_type``); ``generated`` refers to the type through a generated import, which is bound wherever
        the expression stands.
        """
        if generated:
            local = self.generated_local_for_type(member.binary_name)
        else:
            local = self.local_for_type(member.binary_name, position, visible)
        if member.kind in TYPE_KINDS:
            return ast.Name(id=local, ctx=ast.Load())
        owner = ast.Name(id=local, ctx=ast.Load())
        return ast.Attribute(value=owner, attr=member.member_name, ctx=ast.Load())


class _InitialBinding(ast.Pass):
    """
    Where a facade import binds a name the rewrite replaces: the module keeps the binding when the name may be
    read as written while it still holds what the import bound (the name is rebound at run time, by a ``global``
    declaration or a later statement, or a class body may not have bound it yet). The binding is the assignment of
    the member (``ok = HttpResponse.ok``), or the facade import itself for a facade module.
    """

    _fields = ()

    def __init__(self, local_name: str, member: Optional[FacadeMember] = None, statement: Optional[ast.stmt] = None,
                 always: bool = False):
        super().__init__()
        self.local_name = local_name
        self.member = member
        self.statement = statement
        self.always = always


class _ImportPass(ast.NodeTransformer):
    """Rewrites the facade imports, recording what each binds."""

    def __init__(self, rewriter: FacadeImportRewriter):
        self.rewriter = rewriter

    def visit_ImportFrom(self, node: ast.ImportFrom):
        if node.level != 0 or not node.module or node.module == '__future__':
            return node
        rewriter = self.rewriter
        statement = f"from {node.module} import {', '.join(a.name for a in node.names)}"
        facade_or_error = rewriter.facades.get(node.module)
        if facade_or_error is not None:
            facade = rewriter.usable_facade(node.module, statement, node)
            if facade is None:
                return None
            replacements = []
            for alias in node.names:
                if alias.name == '*':
                    for member in facade.members.values():
                        if member.name in rewriter.module_rebound:
                            # a name the module binds itself shadows the one a star import binds, once it runs
                            replacements.extend(self._bind_rebound(member, node))
                        else:
                            replacements.extend(self._bind(member.name, member, node))
                    continue
                member = facade.members.get(alias.name)
                if member is None:
                    rewriter.error(f"Cannot import [{alias.name}] from [{node.module}]: {rewriter.unknown_member(facade, alias.name)}", node)
                    continue
                replacements.extend(self._bind(alias.asname or alias.name, member, node, alias))
            return replacements or None
        # from pyronaut import http: the module of a facade imported by name
        kept = []
        initial_bindings = []
        for alias in node.names:
            full_name = f'{node.module}.{alias.name}'
            if alias.name != '*' and rewriter.facades.get(full_name) is not None:
                facade = rewriter.usable_facade(full_name, statement, node)
                if facade is not None:
                    local_name = alias.asname or alias.name
                    rewriter.module_bindings[local_name] = facade.name
                    rewriter.record_facade_binding(local_name, facade.name)
                    initial_bindings.append(self._initial_binding(local_name, ast.ImportFrom(module=node.module, names=[alias], level=0), node))
            else:
                kept.append(alias)
        if len(kept) == len(node.names):
            return node
        if not kept:
            return initial_bindings or None
        return [ast.copy_location(ast.ImportFrom(module=node.module, names=kept, level=0), node)] + initial_bindings

    def visit_Import(self, node: ast.Import):
        rewriter = self.rewriter
        kept = []
        initial_bindings = []
        for alias in node.names:
            if rewriter.facades.get(alias.name) is None:
                kept.append(alias)
                continue
            facade = rewriter.usable_facade(alias.name, f"import {alias.name}", node)
            if facade is None:
                continue
            if alias.asname:
                rewriter.module_bindings[alias.asname] = facade.name
                local_name = alias.asname
            else:
                # import pyronaut.http binds pyronaut, whose attributes lead to the facade
                local_name = alias.name.split('.')[0]
                rewriter.module_bindings.setdefault(local_name, local_name)
                rewriter.unbound_facade_names[alias.name.rsplit('.', 1)[-1]] = alias.name
            rewriter.record_facade_binding(local_name, rewriter.module_bindings[local_name])
            initial_bindings.append(self._initial_binding(local_name, ast.Import(names=[alias]), node))
        if len(kept) == len(node.names):
            return node
        if not kept:
            return initial_bindings or None
        return [ast.copy_location(ast.Import(names=kept), node)] + initial_bindings

    def _initial_binding(self, local_name: str, statement: ast.stmt, node: ast.AST, always: bool = False) -> _InitialBinding:
        return ast.copy_location(_InitialBinding(local_name, statement=ast.copy_location(statement, node), always=always), node)

    def _bind(self, local_name: str, member: FacadeMember, node: ast.AST, alias: Optional[ast.alias] = None) -> List[ast.stmt]:
        rewriter = self.rewriter
        rewriter.record_facade_binding(local_name, member.target() if member.kind != 'MODULE' else member.binary_name)
        if member.kind in TYPE_KINDS:
            rewriter.record_type_local(member.binary_name, local_name, node)
            return [ast.copy_location(import_of_type(member.binary_name, local_name), node)]
        if member.kind == 'MODULE':
            facade = rewriter.facades.facade(member.binary_name)
            if facade is None:
                return []
            rewriter.module_bindings[local_name] = facade.name
            if alias is None:
                alias = ast.alias(name=member.name, asname=None if local_name == member.name else local_name)
            return [self._initial_binding(local_name, ast.ImportFrom(module=node.module, names=[alias], level=0), node)]
        # a static method or enum constant: references become attributes of the imported declaring type
        rewriter.member_bindings[local_name] = member
        return [ast.copy_location(_InitialBinding(local_name, member=member), node)]

    def _bind_rebound(self, member: FacadeMember, node: ast.ImportFrom) -> List[ast.stmt]:
        """What a star import binds under a name the module rebinds: the member, until the rebinding runs."""
        if member.kind in TYPE_KINDS:
            return [ast.copy_location(import_of_type(member.binary_name, member.name), node)]
        if member.kind == 'MODULE':
            statement = ast.ImportFrom(module=node.module, names=[ast.alias(name=member.name)], level=0)
            return [self._initial_binding(member.name, statement, node, always=True)]
        return [ast.copy_location(_InitialBinding(member.name, member=member, always=True), node)]


class _InitialBindingPass(ast.NodeTransformer):
    """Replaces each initial binding with the binding where the module needs it, and drops it elsewhere."""

    def __init__(self, rewriter: FacadeImportRewriter):
        self.rewriter = rewriter

    def visit__InitialBinding(self, node: _InitialBinding):
        rewriter = self.rewriter
        if not (node.always or node.local_name in rewriter.module_rebound or node.local_name in rewriter.kept_global_reads):
            return None
        if node.statement is not None:
            return node.statement
        target = ast.Name(id=node.local_name, ctx=ast.Store())
        # the type through a generated import: the facade import may bind the type's name after the member's
        # (``from pyronaut.http import ok, HttpResponse``), and the module may rebind it
        value = rewriter.reference_to(node.member, generated=True)
        return ast.copy_location(ast.Assign(targets=[target], value=value), node)


FUNCTION_SCOPE = 'function'
CLASS_SCOPE = 'class'
ANNOTATION_SCOPE = 'annotation'
COMPREHENSION_SCOPE = 'comprehension'

# when an expression is evaluated: as its statement runs, on access (type parameter bounds and defaults, type
# alias values), or either (annotations: as the definition runs before Python 3.14, on access since)
EAGER = 'eager'
LAZY = 'lazy'
ANNOTATION = 'annotation'


class _Scope:
    """One scope of the reference pass: the names it binds, and those it declares global."""

    def __init__(self, kind: str, names: Set[str], declared_global: Set[str] = frozenset()):
        self.kind = kind
        self.names = names
        self.declared_global = declared_global
        # a class body only: the names its statements so far certainly bind, and those they may bind
        self.bound: Set[str] = set()
        self.maybe_bound: Set[str] = set()

    def binds_before(self, name: str, timing: str) -> bool:
        """
        Whether a name the class body binds is, or may be, bound when an expression of the current statement is
        evaluated: an eagerly evaluated one sees the statements before it, one evaluated on access the finished
        body. Where it is uncertain the name counts as bound, and is left as written.
        """
        if timing != EAGER:
            return True
        return name in self.bound or name in self.maybe_bound

    def certainly_binds_before(self, name: str, timing: str) -> bool:
        """Whether the class body has certainly bound a name when an expression of the current statement is evaluated."""
        return timing == EAGER and name in self.bound

    def state(self) -> Tuple[Set[str], Set[str]]:
        return set(self.bound), set(self.maybe_bound)

    def restore(self, state: Tuple[Set[str], Set[str]]):
        self.bound, self.maybe_bound = set(state[0]), set(state[1])

    def completed(self, statement: ast.stmt):
        certain, possible, unbound = statement_bindings(statement)
        self.bound = (self.bound - unbound) | (certain & self.names)
        self.maybe_bound = (self.maybe_bound - unbound - certain) | (possible & self.names)

    def binds(self, names: Set[str]):
        """The names are bound from here on (a ``for`` or ``with`` target, an ``except`` name, a case's captures)."""
        names = names & self.names
        self.bound |= names
        self.maybe_bound -= names

    def may_bind(self, names: Set[str]):
        """The names may be bound or unbound from here on (a compound statement, an earlier loop iteration, ...)."""
        names = names & self.names
        self.bound -= names
        self.maybe_bound |= names


class _ReferencePass(ast.NodeTransformer):
    """
    Rewrites the references to facade members, following Python's scopes: a name a function, a lambda, a
    comprehension or a class body binds itself (a parameter, a local, a ``for`` target, ...) is not the facade
    member of the same name, nor is a name the module rebinds.
    """

    def __init__(self, rewriter: FacadeImportRewriter):
        self.rewriter = rewriter
        # the enclosing scopes, innermost last
        self.scopes: List[_Scope] = []
        # when the expression being visited is evaluated
        self.timing = EAGER
        # the position among the module's statements of the one being visited
        self.position: Optional[int] = None

    def visit_Module(self, node: ast.Module):
        body = []
        for statement in node.body:
            self.position = self.rewriter.statement_positions.get(id(statement))
            body.extend(self._visit_list([statement]))
        self.position = None
        node.body = body
        return node

    def reference_to(self, member: FacadeMember) -> ast.expr:
        """The expression standing for a member here: its type through a name bound where the expression stands."""
        return self.rewriter.reference_to(member, position=self.position, visible=self.finds_module_binding)

    def finds_module_binding(self, name: str) -> bool:
        """Whether a read of a name here finds the module's binding of it, rather than one of an enclosing scope."""
        class_visible = True
        for scope in reversed(self.scopes):
            if scope.kind == CLASS_SCOPE and not class_visible:
                continue
            if name in scope.declared_global:
                return True
            if name in scope.names:
                # a class body that binds the name later still finds the module's: left to the generated import
                return False
            if scope.kind != ANNOTATION_SCOPE:
                class_visible = False
        return True

    def shadowed(self, name: str) -> bool:
        # a class body's names are visible in the class body, and in the annotation scopes (PEP 695 type
        # parameters) directly within it, not in the functions or classes nested in it
        class_visible = True
        for scope in reversed(self.scopes):
            if scope.kind == CLASS_SCOPE and not class_visible:
                continue
            if name in scope.declared_global:
                # global skips the enclosing functions and type parameters, down to the module
                break
            if scope.kind == CLASS_SCOPE and name in scope.names:
                if scope.binds_before(name, self.timing):
                    if not scope.certainly_binds_before(name, self.timing):
                        # left as written, the read may still find the module binding
                        self.rewriter.kept_global_reads.add(name)
                    return True
                # not bound yet: a class body, and an annotation scope in it, look the name up in the module
                # next, not in the enclosing functions
                break
            if name in scope.names:
                return True
            if scope.kind != ANNOTATION_SCOPE:
                class_visible = False
        return name in self.rewriter.module_rebound

    def _in_scope(self, scope: _Scope, visit):
        self.scopes.append(scope)
        try:
            return visit()
        finally:
            self.scopes.pop()

    def _timed(self, timing: str, visit):
        previous = self.timing
        self.timing = timing
        try:
            return visit()
        finally:
            self.timing = previous

    def _visit_list(self, nodes):
        result = []
        for node in nodes:
            visited = self.visit(node)
            if visited is None:
                continue
            if isinstance(visited, list):
                result.extend(visited)
            else:
                result.append(visited)
        return result

    def _visit_defaults(self, arguments: ast.arguments):
        # defaults are evaluated in the enclosing scope
        arguments.defaults = self._visit_list(arguments.defaults)
        arguments.kw_defaults = [self.visit(d) if d is not None else None for d in arguments.kw_defaults]

    def _visit_annotations(self, arguments: ast.arguments):
        # annotations are evaluated in the enclosing scope, where the type parameters of a generic function are bound
        for parameter in arguments.posonlyargs + arguments.args + arguments.kwonlyargs + [arguments.vararg, arguments.kwarg]:
            if parameter is not None and parameter.annotation is not None:
                parameter.annotation = self._timed(ANNOTATION, lambda annotation=parameter.annotation: self.visit(annotation))

    def _visit_arguments(self, arguments: ast.arguments):
        self._visit_defaults(arguments)
        self._visit_annotations(arguments)

    def _in_type_parameter_scope(self, node, visit):
        """
        Visits what the PEP 695 type parameters of a function or class are visible in: their own bounds and
        defaults, and the signature, bases and body. A type parameter shadows the facade member of its name there.
        Like the class body it is directly within, if any, the bounds, signature and bases see that body's names
        (PEP 695 annotation scope); the body of a method does not.
        """
        names = type_parameter_names(node)
        if not names:
            return visit()

        def visit_with_type_parameters():
            node.type_params = self._timed(LAZY, lambda: self._visit_list(node.type_params))
            return visit()
        return self._in_scope(_Scope(ANNOTATION_SCOPE, names), visit_with_type_parameters)

    def _visit_function(self, node):
        node.decorator_list = self._visit_list(node.decorator_list)
        self._visit_defaults(node.args)

        def visit_signature_and_body():
            self._visit_annotations(node.args)
            if node.returns is not None:
                node.returns = self._timed(ANNOTATION, lambda: self.visit(node.returns))
            names, declared_global = scope_declarations(node.body)
            names |= parameter_names(node.args)
            node.body = self._in_scope(_Scope(FUNCTION_SCOPE, names, declared_global), lambda: self._visit_list(node.body))
        self._in_type_parameter_scope(node, visit_signature_and_body)
        return node

    visit_FunctionDef = _visit_function
    visit_AsyncFunctionDef = _visit_function

    def visit_Lambda(self, node: ast.Lambda):
        self._visit_arguments(node.args)
        # an assignment expression in the body binds a local of the lambda
        names = parameter_names(node.args) | _scope_names([node.body])[0]
        node.body = self._in_scope(_Scope(FUNCTION_SCOPE, names), lambda: self.visit(node.body))
        return node

    def visit_ClassDef(self, node: ast.ClassDef):
        node.decorator_list = self._visit_list(node.decorator_list)

        def visit_bases_and_body():
            node.bases = self._visit_list(node.bases)
            node.keywords = self._visit_list(node.keywords)
            names, declared_global = scope_declarations(node.body)
            scope = _Scope(CLASS_SCOPE, names, declared_global)
            node.body = self._in_scope(scope, lambda: self._visit_class_body(node.body, scope))
        self._in_type_parameter_scope(node, visit_bases_and_body)
        return node

    def _visit_class_body(self, body: List[ast.stmt], scope: _Scope) -> List[ast.stmt]:
        return self._visit_suite(body, scope)

    def _visit_suite(self, body: List[ast.stmt], scope: _Scope) -> List[ast.stmt]:
        """
        Visits a suite of a class body, the body itself or one nested in a compound statement: its statements run
        in order, so each sees the names the ones before it bound.
        """
        result = []
        for statement in body:
            visit_compound = self._CLASS_COMPOUND_STATEMENTS.get(type(statement))
            if visit_compound is not None:
                before = scope.state()
                visit_compound(self, statement, scope)
                # what the compound statement bound depends on the path it took
                scope.restore(before)
                scope.may_bind(_scope_names([statement])[0])
                result.append(statement)
            else:
                result.extend(self._visit_list([statement]))
                scope.completed(statement)
        return result

    def _visit_header(self, node: ast.expr, scope: _Scope) -> ast.expr:
        """An expression of a compound statement's header; an assignment expression in it may bind a name."""
        visited = self.visit(node)
        scope.may_bind(_scope_names([node])[0])
        return visited

    def _visit_target(self, node: ast.expr, scope: _Scope) -> ast.expr:
        visited = self.visit(node)
        names: Set[str] = set()
        for child in ast.walk(node):
            _bound_by(child, names)
        scope.binds(names)
        return visited

    def _class_if(self, node: ast.If, scope: _Scope):
        node.test = self._visit_header(node.test, scope)
        before = scope.state()
        node.body = self._visit_suite(node.body, scope)
        scope.restore(before)
        node.orelse = self._visit_suite(node.orelse, scope)

    def _class_for(self, node, scope: _Scope):
        node.iter = self._visit_header(node.iter, scope)
        before = scope.state()
        # an iteration sees what the iterations before it bound or deleted
        scope.may_bind(_scope_names(node.body)[0])
        node.target = self._visit_target(node.target, scope)
        node.body = self._visit_suite(node.body, scope)
        scope.restore(before)
        scope.may_bind(_scope_names([node.target] + node.body)[0])
        node.orelse = self._visit_suite(node.orelse, scope)

    def _class_while(self, node: ast.While, scope: _Scope):
        before = scope.state()
        # the test runs again after each iteration, which sees what the iterations before it bound or deleted
        scope.may_bind(_scope_names([node.test] + node.body)[0])
        node.test = self._visit_header(node.test, scope)
        node.body = self._visit_suite(node.body, scope)
        scope.restore(before)
        scope.may_bind(_scope_names([node.test] + node.body)[0])
        node.orelse = self._visit_suite(node.orelse, scope)

    def _class_try(self, node, scope: _Scope):
        before = scope.state()
        node.body = self._visit_suite(node.body, scope)
        after_body = scope.state()
        # what the types of the handlers before a handler bound (an assignment expression) as they failed to match
        earlier_types: Set[str] = set()
        for handler in node.handlers:
            # a handler runs after any part of the body
            scope.restore(before)
            scope.may_bind(_scope_names(node.body)[0] | earlier_types)
            if handler.type is not None:
                earlier_types |= _scope_names([handler.type])[0]
                handler.type = self._visit_header(handler.type, scope)
            if handler.name:
                scope.binds({handler.name})
            handler.body = self._visit_suite(handler.body, scope)
        scope.restore(after_body)
        node.orelse = self._visit_suite(node.orelse, scope)
        # the final suite runs after any part of the rest
        scope.restore(before)
        scope.may_bind(_scope_names(node.body + node.handlers + node.orelse)[0])
        node.finalbody = self._visit_suite(node.finalbody, scope)

    def _class_with(self, node, scope: _Scope):
        for item in node.items:
            item.context_expr = self._visit_header(item.context_expr, scope)
            if item.optional_vars is not None:
                item.optional_vars = self._visit_target(item.optional_vars, scope)
        node.body = self._visit_suite(node.body, scope)

    def _class_match(self, node, scope: _Scope):
        node.subject = self._visit_header(node.subject, scope)
        before = scope.state()
        # what the cases before a case bound as they failed: a pattern that fails to match may have bound some of
        # its names, a guard that fails may have bound a name through an assignment expression
        earlier_cases: Set[str] = set()
        for case in node.cases:
            names: Set[str] = set()
            for child in ast.walk(case.pattern):
                _bound_by(child, names)
            scope.restore(before)
            scope.may_bind(earlier_cases | names)
            case.pattern = self.visit(case.pattern)
            scope.binds(names)
            earlier_cases |= names
            if case.guard is not None:
                earlier_cases |= _scope_names([case.guard])[0]
                case.guard = self._visit_header(case.guard, scope)
            case.body = self._visit_suite(case.body, scope)

    _CLASS_COMPOUND_STATEMENTS = {
        ast.If: _class_if,
        ast.For: _class_for,
        ast.AsyncFor: _class_for,
        ast.While: _class_while,
        ast.Try: _class_try,
        ast.With: _class_with,
        ast.AsyncWith: _class_with,
        ast.Match: _class_match,
    }
    if hasattr(ast, 'TryStar'):
        _CLASS_COMPOUND_STATEMENTS[ast.TryStar] = _class_try

    # the expressions of a statement are visited in the order they are evaluated: an assignment expression binds its
    # name in a class body for the operands evaluated after it

    def visit_NamedExpr(self, node: ast.NamedExpr):
        node.value = self.visit(node.value)
        # the name is bound in the scope that contains the comprehensions the expression is in, if any
        scope = next((scope for scope in reversed(self.scopes) if scope.kind != COMPREHENSION_SCOPE), None)
        if scope is not None and scope.kind == CLASS_SCOPE:
            # bound from here on when the expression is evaluated, which a short-circuit or a branch may skip
            scope.may_bind({node.target.id})
        return node

    def visit_Assign(self, node: ast.Assign):
        # the value is evaluated before the targets, whose subscripts and attributes are evaluated as they are assigned
        node.value = self.visit(node.value)
        node.targets = self._visit_list(node.targets)
        return node

    def visit_AnnAssign(self, node: ast.AnnAssign):
        if node.value is not None:
            node.value = self.visit(node.value)
        node.target = self.visit(node.target)
        node.annotation = self._timed(ANNOTATION, lambda: self.visit(node.annotation))
        return node

    def visit_Dict(self, node: ast.Dict):
        # each key is evaluated before its value, and both before the next key
        for index, (key, value) in enumerate(zip(node.keys, node.values)):
            if key is not None:
                node.keys[index] = self.visit(key)
            node.values[index] = self.visit(value)
        return node

    def visit_TypeAlias(self, node):
        # type Alias[T] = value: the value is evaluated on access, where the type parameters are bound
        node.name = self.visit(node.name)

        def visit_value():
            node.value = self._timed(LAZY, lambda: self.visit(node.value))
        self._in_type_parameter_scope(node, visit_value)
        return node

    def _visit_comprehension(self, node):
        # the first iterable is evaluated in the enclosing scope, the rest of the comprehension in its own scope
        first = node.generators[0]
        first.iter = self.visit(first.iter)
        names: Set[str] = set()
        for generator in node.generators:
            for target in ast.walk(generator.target):
                _bound_by(target, names)

        def visit_inside():
            for index, generator in enumerate(node.generators):
                generator.target = self.visit(generator.target)
                if index > 0:
                    generator.iter = self.visit(generator.iter)
                generator.ifs = self._visit_list(generator.ifs)
            if isinstance(node, ast.DictComp):
                node.key = self.visit(node.key)
                node.value = self.visit(node.value)
            else:
                node.elt = self.visit(node.elt)
        self._in_scope(_Scope(COMPREHENSION_SCOPE, names), visit_inside)
        return node

    visit_ListComp = _visit_comprehension
    visit_SetComp = _visit_comprehension
    visit_DictComp = _visit_comprehension
    visit_GeneratorExp = _visit_comprehension

    def visit_Name(self, node: ast.Name):
        if isinstance(node.ctx, ast.Load) and not self.shadowed(node.id):
            member = self.rewriter.member_bindings.get(node.id)
            if member is not None:
                return ast.copy_location(self.reference_to(member), node)
        return node

    def visit_Attribute(self, node: ast.Attribute):
        if not isinstance(node.ctx, ast.Load):
            return self.generic_visit(node)
        chain = []
        current = node
        while isinstance(current, ast.Attribute):
            chain.insert(0, current.attr)
            current = current.value
        if not isinstance(current, ast.Name):
            return self.generic_visit(node)
        rewriter = self.rewriter
        root = current.id
        if self.shadowed(root):
            return self.generic_visit(node)
        bound = rewriter.module_bindings.get(root)
        if bound is None:
            if root in rewriter.unbound_facade_names and root not in rewriter.bound_names:
                facade_name = rewriter.unbound_facade_names[root]
                rewriter.error(
                    f"[import {facade_name}] binds the name [{facade_name.split('.')[0]}], not [{root}]: "
                    f"write [from {facade_name.rsplit('.', 1)[0]} import {root}] to use [{root}.{chain[0]}]", node)
                rewriter.unbound_facade_names.pop(root)
            return self.generic_visit(node)
        replacement = self._resolve(bound, chain, node)
        return replacement if replacement is not None else node

    def _resolve(self, module_name: str, chain: List[str], node: ast.Attribute) -> Optional[ast.expr]:
        rewriter = self.rewriter
        index = 0
        facade = rewriter.facades.facade(module_name)
        # a namespace binding (import pyronaut.http binds pyronaut): walk to the facade
        while facade is None and index < len(chain):
            module_name = f'{module_name}.{chain[index]}'
            index += 1
            facade = rewriter.facades.facade(module_name)
        if facade is None or index >= len(chain):
            return None
        while index < len(chain):
            if chain[index].startswith('__') and chain[index].endswith('__'):
                # a module attribute (http.__all__, http.__doc__): resolved by the module at run time
                return None
            member = facade.members.get(chain[index])
            if member is None:
                rewriter.error(rewriter.unknown_member(facade, chain[index]), node)
                return None
            index += 1
            if member.kind != 'MODULE':
                expression = self.reference_to(member)
                for attribute in chain[index:]:
                    expression = ast.Attribute(value=expression, attr=attribute, ctx=ast.Load())
                return ast.copy_location(expression, node)
            nested = rewriter.facades.facade(member.binary_name)
            if nested is None:
                return None
            facade = nested
        # the chain names a facade itself (x = http.client): left as written
        return None


def runtime_facade_annotation_names(facades: FacadeRegistry, facade_name: str, prefix: str, into: Dict[str, Set[str]]):
    """
    The annotation names of a facade bound at run time under ``prefix`` (``http``), and of its nested facades
    under ``prefix.name``: the runtime transformer applies them as ``@http.Get()`` when written bare.
    """
    facade = facades.facade(facade_name)
    if facade is None or not facade.active:
        return
    names = facade.annotation_names()
    if names:
        into.setdefault(prefix, set()).update(names)
    for nested in facade.nested_modules():
        runtime_facade_annotation_names(facades, nested.binary_name, f'{prefix}.{nested.name}', into)
