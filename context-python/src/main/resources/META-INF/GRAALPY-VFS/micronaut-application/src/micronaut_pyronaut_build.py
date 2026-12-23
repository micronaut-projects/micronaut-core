"""
What the names of ``pyronaut.build`` are at run time, where that module does not exist.

The compiler binds the names an application imports from ``pyronaut.build`` to the functions of this module, under
names of its own: the build calls the build tools read (Dependency, MavenRepository, AppConfig), which do nothing at
run time, and the compiler switches (CompileStatic, TypeChecked), which return what they decorate. Every module of
the interpreter binds the same functions, so a module reads a build call another module bound (the pyronaut package's
build, which the first import of ``pyronaut.build`` sets, or a name it exports) as one of its own, and a build call
pickles by reference, as this module's function, and reads back as itself in any interpreter. Their globals are this
module's: whatever holds one keeps no module of the application alive.

A statement calling a name that may hold a build call, which the compiler cannot erase, reads the name once and calls
what it read only where that is no build call: ``if hold(configure): take()(build_only())``. hold compares what it is
given with each build call by identity alone (no == nor __hash__ of it runs) and holds it, where it is none, on a stack
of the thread running it; take, the callee expression of the call, which Python evaluates before the arguments, hands
it back. The statement binds no name in its scope (a class body's namespace, an Enum's included, or a function's
locals(), stay as the application wrote them), and nothing runs between the two but the if: an argument running
another guarded call, on this thread or another, finds its own callee on top of the stack.
"""
import sys
import threading
import types

# A reload (importlib.reload, which a reused context's reset runs on every module) runs this source again in the
# module's own namespace. The modules imported before it hold the objects of the first run, as aliases of a build call
# or a switch, in the pyronaut package's build or as keys of a dict, so a run after the first keeps every object: it
# defines nothing, and a build call stays the one hold tells apart and pickle finds under its name.
if not globals().get('_defined', False):
    def AppConfig(*arguments, **members):
        return None

    def Dependency(*arguments, **members):
        return None

    def MavenRepository(*arguments, **members):
        return None

    def CompileStatic(*arguments, **members):
        # a single argument that is no switch value is the decorated target, which may be a descriptor (a property)
        # rather than a callable
        if len(arguments) == 1 and not members and not isinstance(arguments[0], (bool, int, str)):
            return arguments[0]
        return _decorated

    def TypeChecked(*arguments, **members):
        if len(arguments) == 1 and not members and not isinstance(arguments[0], (bool, int, str)):
            return arguments[0]
        return _decorated

    def _decorated(target):
        return target

    _BUILD_CALLS = (AppConfig, Dependency, MavenRepository)

    class _Held(threading.local):
        def __init__(self):
            self.stack = []

    _held = _Held()

    def hold(callee):
        for call in _BUILD_CALLS:
            if callee is call:
                return False
        _held.stack.append(callee)
        return True

    def take():
        return _held.stack.pop()

    def load(name):
        # ``from pyronaut.build import name``, as Python's from-import runs it: the name read once from the stand-in,
        # then a submodule of that name, or the ImportError the import of a name a module does not hold raises, so an
        # application's ``except ImportError`` runs
        try:
            return getattr(build, name)
        except AttributeError:
            pass
        submodule = sys.modules.get(f'pyronaut.build.{name}')
        if submodule is not None:
            return submodule
        raise ImportError(f"cannot import name {name!r} from 'pyronaut.build' (unknown location)",
                          name='pyronaut.build', path=None)

    def exported():
        # ``from pyronaut.build import *``, as Python's star import runs it: the names of __all__ where the stand-in
        # has one, otherwise the keys of its __dict__ not starting with an underscore, each read once with getattr
        try:
            names = build.__all__
            public = False
        except AttributeError:
            try:
                namespace = build.__dict__
            except AttributeError:
                raise ImportError('from-import-* object has no __dict__ and no __all__') from None
            names = list(namespace.keys())
            public = True
        values = {}
        for name in names:
            if public and name.startswith('_'):
                continue
            values[name] = getattr(build, name)
        return values

    # what ``import pyronaut.build`` binds: one module object for the interpreter, as every import of a module gives
    # the same object (a name one module sets on it is read by another), holding the build calls and the switches alone
    build = types.ModuleType('pyronaut.build')
    build.AppConfig = AppConfig
    build.Dependency = Dependency
    build.MavenRepository = MavenRepository
    build.CompileStatic = CompileStatic
    build.TypeChecked = TypeChecked

    # what ``import pyronaut.build`` binds pyronaut to where there is no pyronaut package: one object for the
    # interpreter too, whose build is the one above
    package = types.ModuleType('pyronaut')
    package.build = build

    _defined = True
