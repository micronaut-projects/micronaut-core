"""
Python-side helpers of the Micronaut GraalPy runtime.

Loaded once per context by PythonContextRuntime and looked up by name; each function is a small piece of
Python semantics that host interop does not provide (object.__new__ without __init__, descriptor binding,
datetime construction, async member adaptation).
"""
import datetime
import enum
import importlib
import importlib.machinery
import inspect
import keyword
import pkgutil
import sys
import threading
import uuid
import weakref


class _MicronautJavaWrites(threading.local):
    """Whether the current thread is writing the attributes Java holds to a Python object, which the write
    tracking of a handed-over object does not report back to Java."""
    active = False


_micronaut_java_writes = _MicronautJavaWrites()


def __micronaut_new_uninitialized_instance(cls):
    return object.__new__(cls)


def __micronaut_new_instance_omitting_defaults(cls, names, defaulted, *args):
    """Calls cls with every argument by name, leaving out a defaulted argument that is None, wherever it is,
    so that the default of the class applies. Passing by name keeps keyword-only fields working."""
    keywords = {}
    for i in range(len(args)):
        if args[i] is not None or not defaulted[i]:
            keywords[str(names[i])] = args[i]
    return cls(**keywords)


def __micronaut_allocate_instance(cls, *args):
    """Allocates an instance as cls(*args) would, through the __new__ of the class, without __init__.

    Returns the instance and whether it is initialized already: a metaclass customizing __call__
    creates it, so the class is called as it is.
    """
    if type(cls).__call__ is not type.__call__:
        return [cls(*args), True]
    new = cls.__new__
    if new is object.__new__:
        return [object.__new__(cls), False]
    return [new(cls, *args), False]


def __micronaut_initialize_instance(instance, cls, *args):
    """Runs __init__ on an instance __micronaut_allocate_instance returned, as cls(*args) would: only
    when the instance is one of the class, and __init__ has to return None."""
    if isinstance(instance, cls):
        result = type(instance).__init__(instance, *args)
        if result is not None:
            raise TypeError(f"__init__() should return None, not '{type(result).__name__}'")


def __micronaut_set_instance_property(instance, name, value):
    object.__setattr__(instance, name, None if value is None else value)
    return instance


class _MicronautCompiledObjects:
    """
    The objects bound to the compiled Java bodies of their classes (PythonStatic.bindCompiled), held
    weakly and by identity: outside the objects, so a copy, vars() and pickle see the object's own
    attributes only, and whatever __eq__ or __hash__ the class defines. A class whose methods were
    rewritten to delegate carries this registry as its __micronaut_compiled__ attribute once one of
    its objects is bound.
    """

    def __init__(self):
        self._bound = {}

    def bind(self, instance, owner, delegate):
        key = id(instance)
        entry = self._bound.get(key)
        if entry is None or entry[0]() is not instance:
            try:
                reference = weakref.ref(instance, lambda _, key=key, bound=self._bound: bound.pop(key, None))
            except TypeError:
                return False  # not weakly referenceable: the object keeps the Python bodies
            entry = self._bound[key] = (reference, {})
        entry[1][owner] = delegate
        return True

    def call(self, instance, owner, method, arguments, kinds, retry):
        """
        The result of the Java body of owner.method for a bound object, as a 1-tuple, or None when
        the Python body is to run: the object is not bound, an argument is not of the exact Python
        type and range the Java parameter holds, or the body may be run again in Python (retry) and
        failed, which a body without side effects allows, so that Python's result or exception is
        what the caller sees (an int that outgrows a long, a value the Java types reject).
        """
        entry = self._bound.get(id(instance))
        if entry is None or entry[0]() is not instance:
            return None
        delegate = entry[1].get(owner)
        if delegate is None:
            return None
        for argument, kind in zip(arguments, kinds):
            if not _micronaut_fits(argument, kind):
                return None
        if not retry:
            return (getattr(delegate, method)(instance, *arguments),)
        try:
            return (getattr(delegate, method)(instance, *arguments),)
        except Exception:
            return None


# the bounds of the Java integer parameter kinds
_MICRONAUT_INT_BOUNDS = {"int": 2 ** 31, "long": 2 ** 63, "short": 2 ** 15, "byte": 2 ** 7}


def _micronaut_fits(value, kind):
    """Whether a value reaches a Java parameter of the kind unchanged, as the Python body would see it."""
    if type(kind) is tuple:
        # ("python", cls): an object of exactly the plain class of the compilation, which its generated class wraps
        return type(value) is kind[1]
    if kind is None:
        return False
    if kind.startswith("?"):
        if value is None:
            return True
        kind = kind[1:]
    if kind in _MICRONAUT_INT_BOUNDS:
        bound = _MICRONAUT_INT_BOUNDS[kind]
        return type(value) is int and -bound <= value < bound
    if kind == "float":
        return type(value) is float
    if kind == "bool":
        return type(value) is bool
    if kind == "str":
        return type(value) is str
    if kind.startswith("java:"):
        # a Java object the body takes as itself: never a Python value, which the boundary converts
        return _micronaut_is_java_instance(value, kind[len("java:"):])
    return False


_MICRONAUT_JAVA_TYPES = {}


def _micronaut_is_java_instance(value, name):
    """Whether the value is a Java object of the named class, which reaches the Java parameter unchanged."""
    import java
    if value is None or not java.is_object(value):
        return False
    java_type = _MICRONAUT_JAVA_TYPES.get(name)
    if java_type is None:
        try:
            java_type = java.type(name)
        except Exception:
            return False
        _MICRONAUT_JAVA_TYPES[name] = java_type
    return isinstance(value, java_type)


__micronaut_compiled_objects = _MicronautCompiledObjects()


def __micronaut_bind_compiled(instance, owner, delegate):
    """Binds an object to the compiled bodies of one class: each class of its MRO with rewritten methods gets the registry."""
    for cls in type(instance).__mro__:
        if "__micronaut_compiled__" in cls.__dict__ and cls.__dict__["__micronaut_compiled__"] is None:
            setattr(cls, "__micronaut_compiled__", __micronaut_compiled_objects)
    return __micronaut_compiled_objects.bind(instance, owner, delegate)


# The epochs of the Java fields holding attributes fixed at construction (PythonFixedAttributes), by
# the class of the objects they hold attributes of, then by the name of the attribute a slot of the
# stub keeps, each by its id: a change of that attribute of such an object moves them on, and the Java
# side reads the attribute again. A write of any other attribute reports nothing. Held weakly by the
# class: a class created at run time goes with its objects.
_MICRONAUT_FIXED_EPOCHS = weakref.WeakKeyDictionary()
# The classes given hooks of their own (_micronaut_fixed_hooks), whether or not a slot then watched them:
# a hot patch may give a base class its own methods, which the hooks would then run in place of object's.
_MICRONAUT_FIXED_HOOKED = weakref.WeakSet()
# The hook functions themselves, known by identity: an attribute marking them would be copied onto an
# application's setter by functools.wraps, which would then pass for a hook whose writes are reported
_MICRONAUT_FIXED_HOOKS = weakref.WeakSet()
# The descriptors type itself reads a class's MRO and namespace with: a metaclass may declare either name,
# and the runtime runs none of an application's code to inspect a class
_MICRONAUT_TYPE_MRO = type.__dict__["__mro__"]
_MICRONAUT_TYPE_DICT = type.__dict__["__dict__"]


def _micronaut_mro(cls):
    return _MICRONAUT_TYPE_MRO.__get__(cls, type)


def _micronaut_own(cls):
    return _MICRONAUT_TYPE_DICT.__get__(cls, type)


_MICRONAUT_FUNCTION_TYPE = type(_micronaut_mro)


def _micronaut_fixed_changed(cls, name):
    watched = _MICRONAUT_FIXED_EPOCHS.get(cls)
    if watched:
        epochs = watched.get(name)
        if epochs:
            for epoch in list(epochs.values()):
                epoch.changed()


def _micronaut_fixed_is_hook(value):
    """Whether a class's __setattr__ or __delattr__ is one of the hooks the runtime gave a class."""
    return type(value) is _MICRONAUT_FUNCTION_TYPE and value in _MICRONAUT_FIXED_HOOKS


def _micronaut_fixed_shadows(cls):
    """Whether a base class of a class given hooks now has a __setattr__ or __delattr__ of its own.

    The hooks continue to it as super() would, but a class whose writes no longer end in object's gives
    them up, and inherits as it would have. A base class's own copy of the hooks is passed over: it hides
    nothing itself, and may be given up in the same pass, so stopping at it would make the answer depend on
    the order the classes are visited."""
    for klass in _micronaut_mro(cls)[1:]:
        if klass is object:
            break
        own = _micronaut_own(klass)
        for name in ("__setattr__", "__delattr__"):
            if name in own and not _micronaut_fixed_is_hook(own[name]):
                return True
    return False


def _micronaut_fixed_patched():
    """Moves every epoch on after a hot patch: the patch may have given a class its own __setattr__ or
    __delattr__ (or a base class one), which writes past the hooks that report changes, or a class
    attribute of a name a slot holds, so every slot asks __micronaut_fixed_member again. A class whose
    hooks now continue to a base class's new methods gives them up, and inherits them as it would have.

    Runs after the edit was applied, so it fails at nothing: a class it cannot inspect or change keeps its
    hooks, which run the methods of the classes after it all the same."""
    for cls in list(_MICRONAUT_FIXED_HOOKED):
        try:
            if _micronaut_fixed_shadows(cls):
                own = _micronaut_own(cls)
                for name in ("__setattr__", "__delattr__"):
                    if _micronaut_fixed_is_hook(own.get(name)):
                        type.__delattr__(cls, name)
                _MICRONAUT_FIXED_HOOKED.discard(cls)
        except Exception:
            pass
    epochs = {}
    for watched in list(_MICRONAUT_FIXED_EPOCHS.values()):
        for by_id in list(watched.values()):
            epochs.update(by_id)
    for epoch in epochs.values():
        epoch.changed()


def _micronaut_fixed_watched(cls, name):
    watched = _MICRONAUT_FIXED_EPOCHS.get(cls)
    return watched is not None and name in watched


def _micronaut_fixed_hooks(owner):
    """The __setattr__ and __delattr__ given to a class whose attributes a stub holds in Java fields,
    reporting a change of an attribute a stub holds that the object has.

    Each continues as super() would from the class it is given to, by the MRO of the object written: a class
    after it there, such as a sibling base of a subclass, runs its own method as if the class had none."""

    def _micronaut_fixed_setattr(self, name, value):
        cls = type(self)
        if not _micronaut_fixed_watched(cls, name):
            super(owner, self).__setattr__(name, value)
            return
        try:
            present = name in object.__getattribute__(self, "__dict__")
        except AttributeError:
            present = False
        super(owner, self).__setattr__(name, value)
        if present:
            _micronaut_fixed_changed(cls, name)

    def _micronaut_fixed_delattr(self, name):
        super(owner, self).__delattr__(name)
        _micronaut_fixed_changed(type(self), name)

    _MICRONAUT_FIXED_HOOKS.add(_micronaut_fixed_setattr)
    _MICRONAUT_FIXED_HOOKS.add(_micronaut_fixed_delattr)
    return _micronaut_fixed_setattr, _micronaut_fixed_delattr


def _micronaut_fixed_plain(cls):
    """Whether no class of the MRO writes or deletes attributes itself: each has object's methods, the
    runtime's hooks, or none of its own."""
    for klass in _micronaut_mro(cls):
        if klass is object:
            break
        own = _micronaut_own(klass)
        for name, plain in (("__setattr__", object.__setattr__), ("__delattr__", object.__delattr__)):
            if name in own and own[name] is not plain and not _micronaut_fixed_is_hook(own[name]):
                return False
    return True


def __micronaut_fixed_member(instance, name, epoch, epoch_id):
    """
    The attribute of an object a stub keeps in a Java field (PythonFixedAttributes.Slot), as a
    1-tuple: the entry of the object's __dict__, which is what reading the attribute gives while the
    class leaves the attribute protocol to object and declares nothing of the name, nor does any
    class of its MRO. The class is given a __setattr__ and __delattr__ of its own that report every change
    of the attributes slots hold, by name, that an object has from then on (a first assignment cannot change
    a value read before; a write of any other attribute is object's, reporting nothing), so the epoch
    moves on and the stub reads the attribute again; a class that declares object's methods itself keeps
    them, and is read every time. None when the object has no such attribute (yet); False when its class
    serves its attributes itself, so the stub reads the attribute every time.
    """
    cls = type(instance)
    if cls.__getattribute__ is not object.__getattribute__:
        return False
    if not _micronaut_fixed_plain(cls):
        return False
    if not _micronaut_fixed_is_hook(cls.__setattr__) or not _micronaut_fixed_is_hook(cls.__delattr__):
        if cls.__setattr__ is not object.__setattr__ or cls.__delattr__ is not object.__delattr__:
            return False
        own = _micronaut_own(cls)
        if "__setattr__" in own or "__delattr__" in own:
            # the class declares object's methods itself, perhaps over a base class's: hooks would take the
            # declaration's place, and a hot patch giving them up would leave the base class's
            return False
        hooks = _micronaut_fixed_hooks(cls)
        try:
            # recorded first: a class the hooks were given is one a hot patch may have to take them from
            _MICRONAUT_FIXED_HOOKED.add(cls)
            type.__setattr__(cls, "__setattr__", hooks[0])
            type.__setattr__(cls, "__delattr__", hooks[1])
        except (TypeError, AttributeError):
            return False
        if cls.__setattr__ is not hooks[0] or cls.__delattr__ is not hooks[1]:
            return False
    for klass in _micronaut_mro(cls):
        if name in _micronaut_own(klass):
            return False
    try:
        attributes = object.__getattribute__(instance, "__dict__")
    except AttributeError:
        return False
    if name not in attributes:
        return None
    watched = _MICRONAUT_FIXED_EPOCHS.get(cls)
    if watched is None:
        try:
            watched = _MICRONAUT_FIXED_EPOCHS[cls] = {}
        except TypeError:
            return False  # a class that cannot be referenced weakly: read every time
    epochs = watched.get(name)
    if epochs is None:
        epochs = watched[name] = {}
    if epoch_id not in epochs:
        epochs[epoch_id] = epoch
    return (attributes[name],)


def __micronaut_fixed_members(instance, names, epoch, epoch_id):
    """
    What __micronaut_fixed_member finds of each of the attributes, as a list: the slots of a stub
    primed in one call when the stub takes its object (PythonFixedAttributes.prime).
    """
    return [__micronaut_fixed_member(instance, str(name), epoch, epoch_id) for name in names]


_MICRONAUT_PYTHON_ERRORS = {"ZeroDivisionError": ZeroDivisionError, "TypeError": TypeError, "AssertionError": AssertionError}


def __micronaut_raise(kind, message):
    """Raises the Python exception a compiled body failed with (PythonStatic.forPython)."""
    error = _MICRONAUT_PYTHON_ERRORS[kind]
    raise error() if message is None else error(message)


def __micronaut_set_instance_properties(instance, names, values):
    previous = _micronaut_java_writes.active
    _micronaut_java_writes.active = True
    try:
        for i in range(len(names)):
            value = values[i]
            # the null element of a Java array reads as a foreign null: store this context's None
            setattr(instance, names[i], None if value is None else value)
    finally:
        _micronaut_java_writes.active = previous
    return instance


def __micronaut_find_class_in_package_modules(package_name, class_name):
    package = importlib.import_module(package_name)
    package_path = getattr(package, "__path__", None)
    if package_path is None:
        return None
    for module_info in pkgutil.iter_modules(package_path):
        try:
            module = importlib.import_module(package_name + "." + module_info.name)
        except Exception:
            continue
        member = getattr(module, class_name, None)
        if inspect.isclass(member):
            return member
    return None


__micronaut_inspect_isclass = inspect.isclass


__micronaut_import_module = importlib.import_module


def __micronaut_import_package_of_member(name):
    """The package a member is resolved from: imported, or None while its import runs on any thread.

    A package that was never imported is imported here, before the module named after the member,
    so the import holds the lock of the package alone: importing the module first would take its
    lock and then wait for the package, which a second thread importing another module of the
    package the same way waits for while holding the lock of its module (_DeadlockError, as the
    initialiser of a generated package imports every module of the package). A package whose
    import is running is not waited for: the caller imports the module named after the member,
    which the import system executes without the lock of its package.
    """
    module = sys.modules.get(name)
    if module is None:
        return importlib.import_module(name)
    spec = getattr(module, "__spec__", None)
    if spec is not None and getattr(spec, "_initializing", False):
        return None
    return module


def __micronaut_sync_after(result, sync):
    # the body of an async def has not run when the call returns its coroutine: sync once the coroutine completes
    if inspect.iscoroutine(result):
        return __micronaut_sync_after_coroutine(result, sync)
    sync()
    return result


async def __micronaut_sync_after_coroutine(coroutine, sync):
    try:
        return await coroutine
    finally:
        sync()


def __micronaut_put_member(target, name, value):
    previous = _micronaut_java_writes.active
    _micronaut_java_writes.active = True
    try:
        # a Java null read from a host array or argument may arrive as a foreign null: store this context's None
        setattr(target, name, None if value is None else value)
    finally:
        _micronaut_java_writes.active = previous


def __micronaut_python_list(items):
    return list(items)


def __micronaut_python_list_of(*items):
    """A list of the arguments: they enter Python with the call, rather than through an element read each."""
    return list(items)


_MICRONAUT_HOST_MEMBER = "__micronaut_value_coercible_host__"
_micronaut_host_members = None


# The back-references of the handed-over objects of this context, by the id of the object: the weak reference
# to the object and the back-reference to its wrapper (PythonHostMembers.HandedOverOwner, which refers to the
# wrapper weakly). They are kept outside the object, which a user may compare, serialize or copy, and a copy
# of an object (copy.copy, copy.deepcopy, pickle) is another object, which is not taken for the original.
_micronaut_owners = {}


def _micronaut_forget_owner(key):
    def forget(reference):
        entry = _micronaut_owners.get(key)
        if entry is not None and entry[0] is reference:
            del _micronaut_owners[key]
    return forget


def _micronaut_owner(value):
    """The back-reference to the wrapper of a handed-over object, or None."""
    entry = _micronaut_owners.get(id(value))
    if entry is not None and entry[0]() is value:
        return entry[1]
    return None


def _micronaut_associate(value, reference):
    """Associates an object with the back-reference to its wrapper; False for one without weak references."""
    key = id(value)
    entry = _micronaut_owners.get(key)
    if entry is not None and entry[0]() is value:
        _micronaut_owners[key] = (entry[0], reference)
        return True
    try:
        _micronaut_owners[key] = (weakref.ref(value, _micronaut_forget_owner(key)), reference)
    except TypeError:
        return False
    return True


def _micronaut_members():
    global _micronaut_host_members
    if _micronaut_host_members is None:
        import java
        _micronaut_host_members = java.type("io.micronaut.context.python.PythonHostMembers")
    return _micronaut_host_members


def _micronaut_track_writes(cls, value, reference, accessor_aliases=True):
    """Makes an attribute written on a handed-over object reach its wrapper, and exposes the back-reference.

    The class reports writes of the attributes the wrapper maps to readable Java properties, and answers the
    back-reference member Java reads to find the wrapper of an object it is handed (repository.update(book)).
    With accessor_aliases (the elements of a Java collection, not the arguments of a call), the class also
    gets the JavaBean accessors of the wrapper, also when its writes were tracked before without them.
    """
    if cls.__dict__.get("__micronaut_writes_tracked__"):
        if accessor_aliases and not cls.__dict__.get("__micronaut_accessor_aliases__"):
            _micronaut_install_accessor_aliases(cls, value, reference, _micronaut_members())
        return
    host_members = _micronaut_members()
    original = cls.__setattr__
    properties = _micronaut_install_accessor_aliases(cls, value, reference, host_members, accessor_aliases)

    def __setattr__(self, name, value):
        original(self, name, value)
        if name in properties and not _micronaut_java_writes.active:
            reference = _micronaut_owner(self)
            if reference is not None:
                try:
                    value = getattr(self, name)
                except AttributeError:
                    return  # a property without a getter: there is nothing Java could read back
                host_members.written(reference, name, value)

    def get_owner(self):
        reference = _micronaut_owner(self)
        if reference is None:
            # set otherwise (a pooled instance that was not handed over), or None
            return self.__dict__.get(_MICRONAUT_HOST_MEMBER)
        # None once the wrapper is collected: Java then wraps the object anew
        return host_members.hostObjectReference(reference)

    def set_owner(self, reference):
        self.__dict__[_MICRONAUT_HOST_MEMBER] = reference

    def delete_owner(self):
        self.__dict__.pop(_MICRONAUT_HOST_MEMBER, None)

    type.__setattr__(cls, "__setattr__", __setattr__)
    if _MICRONAUT_HOST_MEMBER not in cls.__dict__:
        type.__setattr__(cls, _MICRONAUT_HOST_MEMBER, property(get_owner, set_owner, delete_owner))
    type.__setattr__(cls, "__micronaut_writes_tracked__", True)


def _micronaut_accessor_getter(alias, attribute):
    def getter(self):
        return getattr(self, attribute)
    getter.__name__ = getter.__qualname__ = alias
    return getter


def _micronaut_accessor_setter(alias, attribute):
    def setter(self, value):
        setattr(self, attribute, value)
    setter.__name__ = setter.__qualname__ = alias
    return setter


def _micronaut_install_accessor_aliases(cls, value, reference, host_members, install=True):
    """Installs the JavaBean accessors of the wrapper (point.getX(), point.setX(1)) on the class of its object.

    Code written against the wrapper calls them. They are methods of the class rather than answers of a
    __getattr__, which Truffle interop sees as members that are both readable and insertable; a class that
    already has a member of the name keeps it. Returns the attributes the wrapper maps to readable properties;
    without install, it only returns them.
    """
    if install:
        type.__setattr__(cls, "__micronaut_accessor_aliases__", True)
    names = set(getattr(cls, "__dataclass_fields__", ()))
    names.update(name for name in value.__dict__ if not name.startswith("__"))
    for klass in cls.__mro__:
        names.update(name for name, member in vars(klass).items() if isinstance(member, property))
    if not names:
        return frozenset()
    aliases = list(host_members.accessorAliases(reference, sorted(names)))
    readable = set()
    installed = []
    for i in range(0, len(aliases), 3):
        alias, kind, attribute = str(aliases[i]), str(aliases[i + 1]), str(aliases[i + 2])
        if kind == "get":
            readable.add(attribute)
        if not install or hasattr(cls, alias):
            continue
        accessor = _micronaut_accessor_getter if kind == "get" else _micronaut_accessor_setter
        type.__setattr__(cls, alias, accessor(alias, attribute))
        installed.append(alias)
    if installed:
        host_members.accessorAliasesInstalled(reference, installed)
    return frozenset(readable)


def __micronaut_hand_over(size, accessor_aliases, *arguments):
    """The list handed to Python for the elements of a Java collection (or the arguments of a call).

    The first size arguments are the elements, the rest triples of the index of an element that is the object
    of a generated wrapper, the back-reference to the wrapper and a function returning the wrapper (which is
    converted only when it is needed), or None for the arguments of a call. The object is associated with
    its wrapper, and its class reports attribute writes to the wrapper, so that Java reads what Python wrote;
    an object that cannot be (a class with __slots__ and no __dict__ or weak references) is replaced by the
    wrapper. With accessor_aliases the class also gets the JavaBean accessors of the wrapper; the arguments of
    a call are handed over without them.
    """
    result = list(arguments[:size])
    for i in range(size, len(arguments), 3):
        index, reference = arguments[i], arguments[i + 1]
        value = result[index]
        attributes = getattr(value, "__dict__", None)
        # the back-reference a pooled instance's owner set (PythonPooledInstance.attachOwner) moves out of the
        # object, which a copy would otherwise carry, and resolve to the original's wrapper
        preset = attributes.get(_MICRONAUT_HOST_MEMBER) if attributes is not None else None
        if preset is not None:
            owner = _micronaut_members().handedOverOwner(preset)
            if owner is not None:
                reference = owner
            else:
                preset = None
        if attributes is None or not _micronaut_associate(value, reference):
            # an argument that cannot keep the back-reference is not handed over: the call converts it itself
            fallback = arguments[i + 2]
            result[index] = None if fallback is None else fallback()
        else:
            if preset is not None:
                attributes.pop(_MICRONAUT_HOST_MEMBER, None)
            _micronaut_track_writes(type(value), value, reference, accessor_aliases)
    return result


def __micronaut_python_dict(keys, values):
    return dict(zip(keys, values))


def __micronaut_python_dict_of_distinct_keys(keys, values):
    """
    A dict of the keys and values of a Java map, or None when a key is unhashable or two keys are equal
    in Python (Integer 1 and Long 1): the map then stays a Java map rather than losing an entry.
    """
    try:
        result = dict(zip(keys, values))
    except TypeError:
        return None
    return result if len(result) == len(keys) else None


def __micronaut_to_python_standard_type(kind, value, nanos=0, zone=None):
    if kind == "decimal":
        # imported on first use: importing decimal with this module made the imports of a nested
        # application's context walk into the frames of the enclosing context (Truffle rejects the
        # invalid sharing of AST nodes under -ea)
        import decimal
        return decimal.Decimal(value)
    if kind == "date":
        return datetime.date.fromisoformat(value)
    if kind == "time":
        return datetime.time.fromisoformat(value)
    if kind == "datetime":
        return datetime.datetime.fromisoformat(value)
    if kind == "zoned_datetime":
        result = datetime.datetime.fromisoformat(value)
        if zone is not None:
            try:
                import zoneinfo
                result = result.astimezone(zoneinfo.ZoneInfo(zone))
            except Exception:
                # no time zone data for the region here: the fixed offset still names the same instant
                pass
        return result
    if kind == "duration":
        return datetime.timedelta(seconds=value, microseconds=nanos // 1000)
    if kind == "zone_offset":
        if value == "Z":
            return datetime.timezone.utc
        return datetime.time.fromisoformat("00:00:00" + value).tzinfo
    if kind == "uuid":
        return uuid.UUID(value)
    raise ValueError("Unsupported Micronaut Python standard type: " + kind)


def _micronaut_reactive_context():
    # the reactive context of the running coroutine lives in the asyncio bridge module; a coroutine
    # that awaits Java values was scheduled through that module, so it is loaded whenever one exists
    asyncio_bridge = sys.modules.get("micronaut_asyncio")
    if asyncio_bridge is None:
        return None
    return asyncio_bridge.__micronaut_current_reactive_context()


def _micronaut_is_asyncio_future(value):
    # asyncio.isfuture, which is this check and no more: importing asyncio for it would cost every context
    # longer than the rest of this module, and a value may advertise the marker before asyncio is loaded
    return hasattr(value.__class__, "_asyncio_future_blocking") and value._asyncio_future_blocking is not None


_inspect_isawaitable = inspect.isawaitable


def _micronaut_async_adapt(adapter, context, value):
    """The value of a member of an async-bridged bean as the Java adapter turns it into an awaitable."""
    try:
        if _inspect_isawaitable(value) or _micronaut_is_asyncio_future(value):
            return value
    except Exception:
        pass
    adapted = adapter.adaptAwaitable(context, value, _micronaut_reactive_context())
    if adapted is not None:
        return adapted
    return value


class _MicronautAsyncMember:
    """Forwards every member of the target, adapting what it returns.

    Its own state is named with the reserved prefix and the adapter is a module function, so no member of the
    target (``_adapt``, ``_target``, ...) is shadowed by the wrapper.
    """

    __slots__ = ("_micronaut_async_target", "_micronaut_async_adapter", "_micronaut_async_context")

    def __init__(self, target, adapter, context):
        self._micronaut_async_target = target
        self._micronaut_async_adapter = adapter
        self._micronaut_async_context = context

    def __getattr__(self, name):
        member = getattr(self._micronaut_async_target, name)
        adapter = self._micronaut_async_adapter
        context = self._micronaut_async_context
        if callable(member):
            def invoke(*args, **kwargs):
                return _micronaut_async_adapt(adapter, context, member(*args, **kwargs))
            return invoke
        return _micronaut_async_adapt(adapter, context, member)


def __micronaut_async_member_value(target, adapter, context):
    return _MicronautAsyncMember(target, adapter, context)


def __micronaut_has_coroutine_methods(cls):
    for base in getattr(cls, "__mro__", (cls,)):
        if base is object:
            continue
        for member in vars(base).values():
            if isinstance(member, (staticmethod, classmethod)):
                member = member.__func__
            if inspect.iscoroutinefunction(member):
                return True
    return False


def __micronaut_async_function_kind(owner, name, member):
    """'coroutine' or 'async_generator' for an async function or bound method, otherwise ''.

    Prefixed with 'instance:' when the member is an attribute of the object itself rather than of its
    class: another object of the class may hold something else under that name.
    """
    if inspect.iscoroutinefunction(member):
        kind = "coroutine"
    elif inspect.isasyncgenfunction(member):
        kind = "async_generator"
    else:
        kind = ""
    try:
        if name in vars(owner):
            return "instance:" + kind
    except TypeError:
        pass
    return kind


def __micronaut_is_plain_bean_instance(obj, qualname):
    """Whether obj is an instance of the bean class itself, not an introduction or a scoped proxy."""
    cls = type(obj)
    if cls.__qualname__ != qualname:
        return False
    return not cls.__dict__.get("__micronaut_introduction__", False) and not inspect.isabstract(cls)


def __micronaut_transferable_member_names(obj):
    try:
        return [name for name in vars(obj).keys() if not name.startswith("__micronaut_")]
    except TypeError:
        return []


# the None a proxy member answers for a Python None, and a Java null becomes when it is assigned to an
# attribute, so Python reads None rather than ForeignNone
__micronaut_none = None


def __micronaut_enum_member_key(value):
    """The module, qualified class name and member name of an Enum member, or None for any other value."""
    if isinstance(value, enum.Enum):
        cls = type(value)
        return [cls.__module__, cls.__qualname__, value._name_]
    return None


def __micronaut_enum_member(module, qualname, name):
    """The member of the Enum class module.qualname named name, as this context imports it."""
    target = importlib.import_module(module)
    for part in qualname.split("."):
        target = getattr(target, part)
    return target[name]


def __micronaut_utc_offset(value):
    return value.utcoffset(None)


def __micronaut_invoke_method(receiver, name, arguments):
    member = getattr(receiver, name, None)
    if callable(member):
        return member(*arguments)
    cls = getattr(receiver, "__class__", None)
    if cls is not None:
        for base in getattr(cls, "__mro__", (cls,)):
            namespace = getattr(base, "__dict__", {})
            if name in namespace:
                raw_member = namespace[name]
                getter = getattr(raw_member, "__get__", None)
                if getter is not None:
                    raw_member = getter(receiver, cls)
                if callable(raw_member):
                    return raw_member(*arguments)
                break
    if member is None:
        raise AttributeError(name)
    return member(*arguments)


def __micronaut_get_raw_class_member(cls, name):
    for base in getattr(cls, "__mro__", (cls,)):
        namespace = getattr(base, "__dict__", {})
        if name in namespace:
            return namespace[name]
    return None


def __micronaut_prepare_introduction(cls):
    """Make an abstract class or Protocol instantiable for a Micronaut introduction.

    Every abstract method gets a stub that the Java proxy replaces; coroutine
    identity is preserved for later proxies of the same class. The class is marked
    so the work happens once per class and context.
    """
    if cls.__dict__.get("__micronaut_introduction__", False):
        # the marker is not inherited: a subclass that adds abstract methods is prepared on its own
        return cls
    from abc import update_abstractmethods

    async def async_stub(*args, **kwargs):
        return None

    for name in list(getattr(cls, "__abstractmethods__", ())):
        stub = async_stub if inspect.iscoroutinefunction(getattr(cls, name)) else lambda *args, **kwargs: None
        setattr(cls, name, stub)
    update_abstractmethods(cls)
    if getattr(cls, "_is_protocol", False):
        cls._is_protocol = False
    cls.__micronaut_introduction__ = True
    return cls


def __micronaut_install_java_interface_defaults(cls, default_methods):
    """Add the default methods of the implemented Java interfaces that the class does not define.

    Each added method invokes the Java default implementation on the Java view of the instance
    (PythonInterfaceDefaults); a method the class or a Python base defines is left alone.
    """
    for default_method in default_methods:
        name = default_method.name()
        if keyword.iskeyword(name):
            # a Java method named like a Python keyword is called through its keyword-safe alias
            name = name + "_"
        if hasattr(cls, name):
            continue

        def method(self, *args, _default_method=default_method):
            return _default_method.invoke(self, args)

        method.__name__ = name
        method.__qualname__ = cls.__qualname__ + "." + name
        setattr(cls, name, method)


__micronaut_java_base_classes = {}


def __micronaut_java_base_class(java_class_name, method_names):
    """The Python base class standing in for a Java class a Python class extends.

    The generated Java class extends the Java class and is its only instance; this base records
    the arguments of super().__init__(...) for the Java super constructor and forwards every
    inherited Java method to that instance (PythonJavaBases.invoke, which creates the instance for
    an object constructed in Python code). One class per Java class and context.
    """
    cls = __micronaut_java_base_classes.get(java_class_name)
    if cls is not None:
        return cls
    import java
    import keyword
    invoker = java.type("io.micronaut.context.python.PythonJavaBases")

    def __init__(self, *args, **kwargs):
        if kwargs:
            raise TypeError(
                f"super().__init__() of a Python class extending the Java class {java_class_name} "
                "takes positional arguments only"
            )
        object.__setattr__(self, "__micronaut_super_args__", args)

    def base_method(name):
        def method(self, *args):
            return invoker.invoke(self, name, args)
        method.__name__ = name
        method.__qualname__ = java_class_name + "." + name
        return method

    package, _, simple_name = java_class_name.rpartition(".")
    namespace = {
        "__module__": package or "java",
        "__qualname__": simple_name.replace("$", "."),
        "__micronaut_java_base__": java_class_name,
        "__init__": __init__,
    }
    for name in method_names:
        method = base_method(name)
        namespace[name] = method
        if keyword.iskeyword(name):
            namespace[name + "_"] = method
    cls = type(simple_name.rpartition("$")[2], (object,), namespace)
    __micronaut_java_base_classes[java_class_name] = cls
    return cls


def __micronaut_create_raw_instance(cls):
    return cls.__new__(cls)


class _MicronautInterceptedCall:
    """Calls the interceptor chain of a proxied method the way Python calls the method itself.

    The chain is a Java executable taking the arguments of the generated Java method positionally, one
    per parameter after ``self``. Python callers pass keyword arguments and omit defaulted ones, so the
    call is bound through the signature of the class function: keyword arguments take their place and
    omitted ones are filled from the Python defaults, and the interceptors see the full argument list.

    Used for the overrides of the scoped proxy and introduction targets (calls through the proxy) and
    for the instance attributes that route ``self.method(...)`` of a proxied bean through the chain.
    """

    __slots__ = ("_function", "_override", "_parameters")

    def __init__(self, function, override, parameters):
        self._function = function
        self._override = _micronaut_exception_restoring_call(override)
        self._parameters = parameters

    def __call__(self, *args, **kwargs):
        parameters = self._parameters
        if len(args) > len(parameters):
            # counted with self, as the plain Python call reports it
            maximum = len(parameters) + 1
            minimum = 1 + sum(1 for parameter in parameters if parameter.default is parameter.empty)
            expected = str(maximum) if minimum == maximum else f"from {minimum} to {maximum}"
            raise TypeError(f"{self._function.__qualname__}() takes {expected} positional arguments but {len(args) + 1} were given")
        if kwargs or len(args) < len(parameters):
            positional_only = [parameter.name for parameter in parameters if parameter.kind == parameter.POSITIONAL_ONLY and parameter.name in kwargs]
            if positional_only:
                raise TypeError(f"{self._function.__qualname__}() got some positional-only arguments passed as keyword arguments: '{', '.join(positional_only)}'")
            for parameter in parameters[:len(args)]:
                if parameter.name in kwargs:
                    raise TypeError(f"{self._function.__qualname__}() got multiple values for argument '{parameter.name}'")
            values = list(args)
            for parameter in parameters[len(args):]:
                if parameter.name in kwargs:
                    values.append(kwargs.pop(parameter.name))
                elif parameter.default is not parameter.empty:
                    values.append(parameter.default)
                else:
                    raise TypeError(f"{self._function.__qualname__}() missing required argument: '{parameter.name}'")
            if kwargs:
                raise TypeError(f"{self._function.__qualname__}() got an unexpected keyword argument '{next(iter(kwargs))}'")
            args = values
        return self._override(*args)

    def __getattr__(self, name):
        if name in _MicronautInterceptedCall.__slots__:
            raise AttributeError(name)
        return getattr(self._function, name)

    def __repr__(self):
        return repr(self._function)


class _MicronautStageAwaitable:
    """Awaitable over the Java stage an intercepted ``async def`` produced.

    The interceptor chain of an async method sees a CompletionStage, as it does for a Java bean. A Python
    caller awaits this object, which turns the stage into an asyncio future on the loop that awaits it;
    the Java bridge reads the stage back from ``_micronaut_java_stage`` and hands it to a Java caller as
    it is.
    """

    __slots__ = ("_micronaut_java_stage", "_to_awaitable")

    def __init__(self, stage, to_awaitable):
        self._micronaut_java_stage = stage
        self._to_awaitable = to_awaitable

    def __await__(self):
        return self._to_awaitable().__await__()


# the parameter layout of a class function, computed once per function: a bean of a prototype-like scope
# is bound on every instantiation
_micronaut_positional_layouts = {}


def _micronaut_positional_layout(function):
    """The parameters after ``self``, or ``None`` when the layout cannot be mapped onto the Java method.

    A method taking ``*args`` or ``**kwargs`` has no positional layout, and the generated Java method
    has no parameter for a keyword-only one; such methods are called with the arguments as given rather
    than dropping or misplacing arguments. A positional-only parameter is a parameter of the Java method
    like any other, which a caller cannot pass by keyword.
    """
    try:
        return _micronaut_positional_layouts[function]
    except KeyError:
        pass
    except TypeError:
        return None
    parameters = None
    # a static or class method has no self to drop from its signature
    if callable(function) and not isinstance(function, (staticmethod, classmethod)):
        try:
            parameters = tuple(inspect.signature(function).parameters.values())[1:]
            for parameter in parameters:
                if parameter.kind in (parameter.VAR_POSITIONAL, parameter.VAR_KEYWORD, parameter.KEYWORD_ONLY):
                    parameters = None
                    break
        except (TypeError, ValueError):
            parameters = None
    _micronaut_positional_layouts[function] = parameters
    return parameters


def _micronaut_exception_restoring_call(override):
    def call(*args, **kwargs):
        failure = None
        try:
            return override(*args, **kwargs)
        except BaseException as error:
            failure = error
        # Raise outside the handler so the Java wrapper does not become __context__.
        import java
        if java.is_object(failure):
            original = java.type("io.micronaut.context.python.PythonExceptions").original(failure)
            if original is not None:
                raise original
        raise failure
    return call


def _micronaut_intercepted_call(function, override):
    """The override of an intercepted method, callable with the keyword and defaulted arguments of the Python function.

    With no positional layout, arguments reach the override as given. The function is the one the
    class declared: an introduction replaces its abstract methods with stubs, which have no layout.
    """
    parameters = _micronaut_positional_layout(function)
    if parameters is None:
        return _micronaut_exception_restoring_call(override)
    return _MicronautInterceptedCall(function, override, parameters)


def _micronaut_intercepted_member(cls, name, override):
    return _micronaut_intercepted_call(__micronaut_get_raw_class_member(cls, name), override)


# the Java proxy creator's name for it; the scoped proxy class calls the single underscore names, which
# its body does not mangle
__micronaut_intercepted_call = _micronaut_intercepted_call


def __micronaut_is_coroutine_function(function):
    return inspect.iscoroutinefunction(function)


def __micronaut_is_async_generator_function(function):
    return inspect.isasyncgenfunction(function)


def __micronaut_await_stage(stage, to_awaitable):
    return _MicronautStageAwaitable(stage, to_awaitable)


def __micronaut_list_of(items):
    """A list of the elements the Java proxy creator took from an iterator as it boxed them, the objects themselves."""
    return list(items)


def __micronaut_bind_self_invocations(target, names, overrides):
    """Make the intercepted methods of a proxied bean dispatch through the interceptor chain when called on ``self``.

    A Java bean is its own proxy, so ``this.method()`` from inside the bean runs the interceptor chain.
    A Python bean is a plain object behind the scoped proxy; an instance attribute per intercepted method
    gives ``self.method()`` the same semantics while ``self`` stays the bean object. ``overrides`` are the
    chains created for this target, one per name.

    A name the object already holds is left alone: an instance attribute shadows the method of its class
    in plain Python, and it does here too, so a bean holding state under the name of one of its methods
    (``self.books`` next to a ``def books``) reads and writes its own value. The method keeps its
    interception for the callers that reach it as a method.
    """
    try:
        attributes = vars(target)
    except TypeError:
        # an object without __dict__ cannot carry the attributes; its self-invocations stay direct
        return
    cls = type(target)
    for i in range(len(names)):
        name = names[i]
        if name in attributes:
            # an attribute of the object itself: either a chain bound when the same target resolved
            # again, or a value the bean wrote, which shadows the method as it does in plain Python
            continue
        function = __micronaut_get_raw_class_member(cls, name)
        parameters = _micronaut_positional_layout(function)
        if parameters is None:
            continue
        object.__setattr__(target, name, _MicronautInterceptedCall(function, overrides[i], parameters))


_OBJECT_GETATTRIBUTE = object.__getattribute__
_OBJECT_SETATTR = object.__setattr__
_MICRONAUT_SCOPED_PROXY_OWN = frozenset((
    "_micronaut_target_supplier",
    "_micronaut_java_proxy",
    "_micronaut_bind_java_proxy",
    "_micronaut_overrides",
    "_micronaut_setter_overrides",
    "_micronaut_target",
    "_micronaut_put_override",
    "_micronaut_put_setter_override",
    "_micronaut_register_member",
    "_micronaut_sync_target_attributes",
))
# The proxy class of each proxied class, by the id of the proxied class: a weak reference to the proxy class.
# Keyed by identity, as a class with a metaclass that defines equality may equal another class. The proxy class
# is held weakly, so it lives as long as a proxy or a caller holds it; it refers to the proxied class (its base),
# so while the reference is alive the id is that of the proxied class, and the entry goes with the proxy class.
# Threads that miss at once each create an equivalent class, and the last one stored is the one reused.
_MICRONAUT_SCOPED_PROXY_CLASSES = {}


def _micronaut_forget_scoped_proxy_class(key):
    def forget(reference):
        if _MICRONAUT_SCOPED_PROXY_CLASSES.get(key) is reference:
            _MICRONAUT_SCOPED_PROXY_CLASSES.pop(key, None)
    return forget


def _micronaut_scoped_proxy_class(base_cls):
    """The proxy class every scoped proxy of a class shares, made once and cached weakly."""
    proxy_class = _micronaut_cached_scoped_proxy_class(base_cls)
    if proxy_class is None:
        proxy_class = _micronaut_new_scoped_proxy_class(base_cls)
        _micronaut_cache_scoped_proxy_class(base_cls, proxy_class)
    return proxy_class


def _micronaut_cached_scoped_proxy_class(base_cls):
    """The shared proxy class of a class if one is cached, or None."""
    reference = _MICRONAUT_SCOPED_PROXY_CLASSES.get(id(base_cls))
    return None if reference is None else reference()


def _micronaut_cache_scoped_proxy_class(base_cls, proxy_class):
    """Caches the proxy class every scoped proxy of a class then shares."""
    key = id(base_cls)
    try:
        _MICRONAUT_SCOPED_PROXY_CLASSES[key] = weakref.ref(proxy_class, _micronaut_forget_scoped_proxy_class(key))
    except TypeError:
        pass


def _micronaut_new_scoped_proxy_class(base_cls):
    """A new proxy class of a class: the subclass of it every attribute of which the target serves."""
    class _MicronautScopedProxy(base_cls):
        def __init__(self, supplier, java_proxy):
            _OBJECT_SETATTR(self, "_micronaut_target_supplier", supplier)
            _OBJECT_SETATTR(self, "_micronaut_java_proxy", None)
            _OBJECT_SETATTR(self, "_micronaut_overrides", {})
            _OBJECT_SETATTR(self, "_micronaut_setter_overrides", {})
            if java_proxy is not None:
                _OBJECT_GETATTRIBUTE(self, "_micronaut_bind_java_proxy")(java_proxy)

        def _micronaut_bind_java_proxy(self, java_proxy):
            _OBJECT_SETATTR(self, "_micronaut_java_proxy", java_proxy)
            # visible to a plain member lookup as well as through __getattribute__
            _OBJECT_SETATTR(self, "__micronaut_value_coercible_host__", java_proxy)

        def _micronaut_target(self):
            target = _OBJECT_GETATTRIBUTE(self, "_micronaut_target_supplier")()
            _OBJECT_GETATTRIBUTE(self, "_micronaut_sync_target_attributes")(target)
            return target

        def _micronaut_put_override(self, name, value):
            _OBJECT_GETATTRIBUTE(self, "_micronaut_overrides")[name] = _micronaut_intercepted_member(base_cls, name, value)

        def _micronaut_put_setter_override(self, name, value):
            _OBJECT_GETATTRIBUTE(self, "_micronaut_setter_overrides")[name] = value

        def _micronaut_register_member(self, name):
            if isinstance(name, str) and not name.startswith("_"):
                _OBJECT_SETATTR(self, name, None)

        def _micronaut_sync_target_attributes(self, target):
            try:
                attributes = getattr(target, "__dict__", {})
                names = attributes.keys()
            except Exception:
                return
            overrides = _OBJECT_GETATTRIBUTE(self, "_micronaut_overrides")
            register = _OBJECT_GETATTRIBUTE(self, "_micronaut_register_member")
            for name in names:
                if name not in overrides:
                    register(name)

        def __getattribute__(self, name):
            if name in _MICRONAUT_SCOPED_PROXY_OWN:
                return _OBJECT_GETATTRIBUTE(self, name)
            if name == "__micronaut_value_coercible_host__":
                java_proxy = _OBJECT_GETATTRIBUTE(self, "_micronaut_java_proxy")
                if java_proxy is not None:
                    return java_proxy
                # The host object of the proxy is the Java AOP proxy it stands in for, never the
                # wrapper of the bean it currently resolves to. Until the Java side is bound the
                # proxy has no host object: answering the lookup from the target would create the
                # bean while the proxy is being created, which a bean of a custom scope that is not
                # active at that point cannot be.
                raise AttributeError(name)
            overrides = _OBJECT_GETATTRIBUTE(self, "_micronaut_overrides")
            if name in overrides:
                return overrides[name]
            if name.startswith("org.graalvm.python.embedding."):
                # GraalPy probes every argument of a host call for its keyword/positional argument
                # markers: not an attribute of the target, which a lazy target must not be resolved for
                raise AttributeError(name)
            target = _OBJECT_GETATTRIBUTE(self, "_micronaut_target")()
            return getattr(target, name)

        def __setattr__(self, name, value):
            setter_overrides = _OBJECT_GETATTRIBUTE(self, "_micronaut_setter_overrides")
            if name in setter_overrides:
                # Attribute-backed Python beans expose PropertyElement setters, not
                # Python methods. Route assignments through the precomputed setter
                # chain so around advice can mutate parameters before the target write.
                setter_overrides[name](value)
            else:
                target = _OBJECT_GETATTRIBUTE(self, "_micronaut_target")()
                setattr(target, name, value)
            _OBJECT_GETATTRIBUTE(self, "_micronaut_register_member")(name)

        def __repr__(self):
            target = _OBJECT_GETATTRIBUTE(self, "_micronaut_target")()
            return repr(target)

    if getattr(_MicronautScopedProxy, "__abstractmethods__", None):
        _MicronautScopedProxy.__abstractmethods__ = frozenset()
    return _MicronautScopedProxy


def __micronaut_create_scoped_proxy(cls, target_supplier, java_proxy_reference=None):
    """A subclass of cls that forwards every attribute to the bean the supplier returns.

    Method and setter overrides registered by the Java proxy creator run the interceptor chain
    before the target is reached. The proxy of an abstract class (a scoped proxy standing in for an
    implementation of it) is instantiable: every attribute is served by the target. The host object
    reference of the proxy (given here, or bound once the Java side exists) is the Java AOP proxy it
    stands in for, so the proxy, not the bean it currently resolves to, is what Java receives when
    Python returns it, without resolving the target.

    The construction hooks of the bean class are passed over: a metaclass __call__, and a __new__
    defined in Python. The proxy class is shared by every proxy of a class, so a hook that keeps one
    instance per class would otherwise hand every scoped proxy of that class the first one, and run
    its __init__ again with the second target and host reference. The hooks construct the bean the
    proxy forwards to, not the proxy. Only object's allocator is called past a __new__ defined in
    Python, as it gives an instance no value. The allocator of any other built-in base may need, or
    keep, a value only the __new__ of the bean class knows the arguments for: the callable of a
    functools.partial, the 42 of an int. Such a proxy is constructed by that __new__, on a proxy
    class of the proxy's own, so a __new__ keeping one instance per class has none of it to hand out.
    That class is made from the bean class directly, and the shared one is not made: a bean class
    whose __init_subclass__ registers its subclasses by name sees one new subclass per proxy. A
    proxy class object's allocator refuses (a mixin declaring __new__ = object.__new__ ahead of an
    int, ...) is such a class of the proxy's own: it is made once for the attempt and never cached.
    """
    builtin_new = _micronaut_builtin_new(cls)
    if builtin_new is None:
        proxy_class = _micronaut_scoped_proxy_class(cls)
    elif builtin_new is _OBJECT_NEW:
        proxy_class = _micronaut_cached_scoped_proxy_class(cls)
        created = proxy_class is None
        if created:
            proxy_class = _micronaut_new_scoped_proxy_class(cls)
        try:
            proxy = _OBJECT_NEW(proxy_class)
        except TypeError:
            # constructed by the bean's __new__ as below, on the candidate made for this proxy, or
            # on a class of its own if the refused class is the shared one
            if not created:
                proxy_class = _micronaut_new_scoped_proxy_class(cls)
        else:
            if created:
                _micronaut_cache_scoped_proxy_class(cls, proxy_class)
            _micronaut_own(proxy_class)["__init__"](proxy, target_supplier, java_proxy_reference)
            return proxy
    else:
        proxy_class = _micronaut_new_scoped_proxy_class(cls)
    if type(proxy_class).__call__ is not _TYPE_CALL:
        return _TYPE_CALL(proxy_class, target_supplier, java_proxy_reference)
    return proxy_class(target_supplier, java_proxy_reference)


_TYPE_CALL = type.__call__
_OBJECT_NEW = object.__dict__["__new__"]


_MICRONAUT_BUILTIN_FUNCTION_TYPE = type(object.__dict__["__new__"])


def _micronaut_builtin_new(cls):
    """The __new__ that allocates an instance of cls past every __new__ defined in Python, or None if none is.

    Any __new__ in a class dictionary that is not a built-in function is defined in Python: a staticmethod
    from a class body, or a plain function a decorator assigned to the class once it was created. The first
    built-in one in the method resolution order after such a __new__ is the allocator of a built-in base
    (object, dict, ...). The MRO and the class dictionaries are read the way type reads them, so a metaclass
    that declares either name runs no code here.
    """
    defined_in_python = False
    for klass in _micronaut_mro(cls):
        new = _micronaut_own(klass).get("__new__")
        if new is None:
            continue
        if type(new) is not _MICRONAUT_BUILTIN_FUNCTION_TYPE:
            defined_in_python = True
            continue
        return new if defined_in_python else None
    return None


# the Java packages, types and annotations the application imports, served without generated modules
from micronaut_java_imports import _MicronautJavaType, __micronaut_java_annotation, __micronaut_java_imports, \
    __micronaut_java_package_member, __micronaut_java_package_attribute, __micronaut_java_package_initialised, \
    __micronaut_reset_java_imports, __micronaut_install_java_import_finder



def __micronaut_hot_patch(relative_paths):
    """Patches application modules in place (delegating lazily to :mod:`micronaut_hot_patch`)."""
    from micronaut_hot_patch import __micronaut_hot_patch as _hot_patch
    return _hot_patch(relative_paths)


# the modules of the Micronaut runtime, which hold the state of the context: caches, import finders, interop types
_MICRONAUT_RUNTIME_MODULES = frozenset((
    "micronaut_runtime", "micronaut_java_imports", "micronaut_asyncio", "micronaut_hot_patch",
    "micronaut_pyronaut_build",
))


def __micronaut_reload_application_modules():
    """Reloads the application modules of this context, as ``importlib.reload`` does, for a context reused by
    another run of the application.

    An application module is one whose source file lies under a source root of the application: the
    ``src`` directory of the virtual file system, or any other ``sys.path`` directory outside the Python
    installation (the standard library, GraalPy's modules and the installed packages). Built-in modules,
    the standard library, installed packages, the Micronaut runtime modules, the modules the compiler
    generates (``__micronaut_*``) and ``__main__``, which runs once when the context starts, are left as
    they are.

    A module is reloaded once, by the name its spec gives, however many names of sys.modules refer to it, and
    after the application modules its current source names in ``import`` and ``from ... import`` statements, so
    that ``from greeting import MESSAGE`` binds the edited value. The order follows those statements only: a
    module imported another way, such as ``importlib.import_module('greeting')``, may reload after its importer,
    which then keeps what it read from the earlier version. Modules that import each other in a cycle are
    reloaded in an order that breaks it, so one of them reads what the other bound in its earlier version. An
    import a module-level ``if TYPE_CHECKING:`` guards does not order it.

    A module is compiled from its current source and its bytecode cache is removed: a cache written for an
    earlier version of the same size and modification time is read neither by the reload nor by a later import.
    A module that fails to reload is removed from ``sys.modules`` under every name that refers to it: the next
    import executes it again and raises its error where the application imports it, as a new interpreter would.
    Where its cache cannot be removed, the next imports of it compile its source until one executes it. Returns
    the ``(name, traceback)`` of each module that failed.
    """
    import traceback
    importlib.invalidate_caches()
    modules, names = _micronaut_application_modules()
    failures = []
    finder = _MicronautSourceFinder(modules)
    sys.meta_path.insert(0, finder)
    try:
        for name in _micronaut_reload_order(modules, names):
            module = modules[name]
            if sys.modules.get(name) is not module:
                # a module reloaded before it replaced or removed this one
                continue
            try:
                importlib.reload(module)
            except BaseException:
                # SystemExit or KeyboardInterrupt raised by a module body ends its execution, not the reset
                failures.append((name, traceback.format_exc()))
                _micronaut_forget_module(module)
                _micronaut_import_from_source(name)
    finally:
        try:
            sys.meta_path.remove(finder)
        except ValueError:
            pass
    return failures


def _micronaut_normalized_directory(path):
    import os
    return os.path.normcase(os.path.normpath(os.path.abspath(path))).replace("\\", "/").rstrip("/") + "/"


def _micronaut_installation_directories():
    """The directories of the Python installation: its prefixes, the standard library and the installed packages."""
    import site
    import sysconfig
    directories = [sys.prefix, sys.base_prefix, sys.exec_prefix, sys.base_exec_prefix]
    for scheme_vars in (None, {"base": sys.base_prefix, "platbase": sys.base_exec_prefix}):
        try:
            paths = sysconfig.get_paths(vars=scheme_vars)
        except Exception:
            continue
        directories.extend(paths.get(key) for key in ("stdlib", "platstdlib", "purelib", "platlib"))
    try:
        directories.extend(site.getsitepackages())
    except Exception:
        pass
    try:
        directories.append(site.getusersitepackages())
    except Exception:
        pass
    normalized = set()
    for directory in directories:
        if isinstance(directory, str) and directory:
            normalized.add(_micronaut_normalized_directory(directory))
    return [directory for directory in normalized if not _micronaut_is_file_system_root(directory)]


def _micronaut_vfs_source_roots():
    """The directories of the virtual file system the application modules are imported from."""
    roots = []
    for entry in sys.path:
        if isinstance(entry, str) and entry.replace("\\", "/").rstrip("/").endswith("graalpy_vfs/src"):
            if entry not in roots:
                roots.append(entry)
    return roots or ["/graalpy_vfs/src"]


def _micronaut_is_file_system_root(directory):
    """Whether a normalized directory is the root of a file system (``/``, ``C:/``), which contains every module."""
    return directory.count("/") <= 1


def _micronaut_application_source_roots(installation):
    """The source roots of the application: the source directory of the virtual file system, and the other
    entries of sys.path that lie outside the Python installation. A file system root, such as the working
    directory of a container started in ``/``, is none: it would hold every module the installation directories
    do not name."""
    import os
    roots = [_micronaut_normalized_directory(root) for root in _micronaut_vfs_source_roots()]
    for entry in sys.path:
        if not isinstance(entry, str):
            continue
        root = _micronaut_normalized_directory(entry or os.getcwd())
        if _micronaut_is_file_system_root(root):
            continue
        if root not in roots and not any(root.startswith(directory) for directory in installation):
            roots.append(root)
    return roots


def _micronaut_application_modules():
    """The application modules this context has imported, by the name importlib.reload reloads them under, in
    the order of sys.modules, and that name for every name of sys.modules that refers to one of them."""
    installation = _micronaut_installation_directories()
    roots = _micronaut_application_source_roots(installation)
    entries = list(sys.modules.items())
    candidates = {}
    for name, module in entries:
        if not isinstance(name, str) or name == "__main__" or name.startswith("__micronaut") \
                or name in _MICRONAUT_RUNTIME_MODULES or id(module) in candidates:
            continue
        file = getattr(module, "__file__", None)
        if not isinstance(file, str) or not file.endswith((".py", ".pyc")):
            # built-in, frozen, extension and namespace modules
            continue
        path = _micronaut_normalized_directory(file).rstrip("/")
        for root in roots:
            if path.startswith(root):
                # an installation inside a source root, such as a virtual environment in the project directory
                if not any(path.startswith(directory) and directory.startswith(root) for directory in installation):
                    candidates[id(module)] = module
                break
    modules = {}
    names = {}
    for name, module in entries:
        if id(module) not in candidates:
            continue
        spec = getattr(module, "__spec__", None)
        # importlib.reload reloads a module under the name of its spec, which must refer to it
        canonical = getattr(spec, "name", None) if spec is not None else getattr(module, "__name__", None)
        if not isinstance(canonical, str) or sys.modules.get(canonical) is not module or canonical == "__main__" \
                or canonical.startswith("__micronaut") or canonical in _MICRONAUT_RUNTIME_MODULES:
            continue
        modules[canonical] = module
        names[name] = canonical
    return modules, names


def _micronaut_module_imports(module, name):
    """The names of the modules the current source of a module imports: those it imports while it executes,
    outside functions, and those its functions import, which it may call while it executes or long after."""
    import ast
    import importlib.util
    try:
        loader = getattr(getattr(module, "__spec__", None), "loader", None) or getattr(module, "__loader__", None)
        source = loader.get_source(name) if loader is not None and hasattr(loader, "get_source") else None
        tree = ast.parse(source, getattr(module, "__file__", None) or name) if source is not None else None
    except Exception:
        # the reload reports a source it cannot read or parse
        return [], []
    if tree is None:
        return [], []
    package = getattr(module, "__package__", None)
    if package is None:
        package = name if hasattr(module, "__path__") else name.rpartition(".")[0]
    executed = []
    deferred = []
    type_checking_guards = _micronaut_type_checking_guards(tree)

    def add(imported, qualified):
        # importing a.b.c imports a and a.b first
        parts = qualified.split(".")
        imported.extend(".".join(parts[:i]) for i in range(1, len(parts) + 1))

    def visit(node, imported):
        for child in ast.iter_child_nodes(node):
            if isinstance(child, (ast.FunctionDef, ast.AsyncFunctionDef, ast.Lambda)):
                visit(child, deferred)
                continue
            if any(child is guard for guard in type_checking_guards):
                # imports for type checkers only, which never run
                for statement in child.orelse:
                    visit(ast.Module(body=[statement], type_ignores=[]), imported)
                continue
            if isinstance(child, ast.Import):
                for alias in child.names:
                    add(imported, alias.name)
            elif isinstance(child, ast.ImportFrom):
                try:
                    source_module = importlib.util.resolve_name("." * child.level + (child.module or ""), package) \
                        if child.level else child.module
                except (ImportError, ValueError):
                    continue
                if source_module:
                    add(imported, source_module)
                    # from a package import a submodule
                    imported.extend(source_module + "." + alias.name for alias in child.names if alias.name != "*")
            visit(child, imported)
    visit(tree, executed)
    return executed, deferred


def _micronaut_type_checking_guards(tree):
    """The if statements of a module whose imports never run: those at the module level that test a name bound to
    ``TYPE_CHECKING`` by a module-level ``from typing import TYPE_CHECKING [as name]``, or the ``TYPE_CHECKING``
    attribute of a name bound by a module-level ``import typing [as name]``, where nothing else in the module binds
    that name.

    Deliberately narrow: any other condition, a guard in a function or a class, a name the module binds another
    way anywhere or a star import of another module counts the imports under it as dependencies."""
    import ast
    typing_modules = ("typing", "typing_extensions")
    imported = {}
    kinds = {}
    other = set()
    for statement in tree.body:
        if isinstance(statement, ast.ImportFrom) and statement.level == 0 and statement.module in typing_modules:
            for alias in statement.names:
                if alias.name == "TYPE_CHECKING":
                    bound = alias.asname or alias.name
                    imported.setdefault(bound, []).append(statement)
                    kinds.setdefault(bound, set()).add("TYPE_CHECKING")
        elif isinstance(statement, ast.Import):
            for alias in statement.names:
                if alias.name in typing_modules:
                    bound = alias.asname or alias.name
                    imported.setdefault(bound, []).append(statement)
                    kinds.setdefault(bound, set()).add("typing")
    for node in ast.walk(tree):
        if isinstance(node, ast.ImportFrom):
            for alias in node.names:
                if alias.name == "*":
                    if node.module not in typing_modules or node.level:
                        return []
                elif not (node in imported.get(alias.asname or alias.name, ())):
                    other.add(alias.asname or alias.name)
        elif isinstance(node, ast.Import):
            for alias in node.names:
                bound = alias.asname or alias.name.split(".")[0]
                if node not in imported.get(bound, ()):
                    other.add(bound)
        elif isinstance(node, ast.Name) and not isinstance(node.ctx, ast.Load):
            other.add(node.id)
        elif isinstance(node, (ast.FunctionDef, ast.AsyncFunctionDef, ast.ClassDef)):
            other.add(node.name)
        elif isinstance(node, ast.arg):
            other.add(node.arg)
        elif isinstance(node, (ast.Global, ast.Nonlocal)):
            other.update(node.names)
        elif isinstance(node, ast.ExceptHandler) and node.name:
            other.add(node.name)
        elif type(node).__name__ in ("MatchAs", "MatchStar") and getattr(node, "name", None):
            other.add(node.name)
        elif type(node).__name__ == "MatchMapping" and getattr(node, "rest", None):
            other.add(node.rest)
    guards = []
    for statement in tree.body:
        if not isinstance(statement, ast.If):
            continue
        test = statement.test
        if isinstance(test, ast.Name) and kinds.get(test.id) == {"TYPE_CHECKING"}:
            bound = test.id
        elif isinstance(test, ast.Attribute) and test.attr == "TYPE_CHECKING" and isinstance(test.value, ast.Name) \
                and kinds.get(test.value.id) == {"typing"}:
            bound = test.value.id
        else:
            continue
        if bound not in other:
            guards.append(statement)
    return guards


def _micronaut_reload_order(modules, names):
    """The application modules, each after the application modules it imports.

    The imports a module makes while it executes come first. An import in a function, which the module may
    call while it executes, orders the module after the imported one only where that makes no cycle: a
    function that is never called while the module executes must not reverse an import that is. A cycle of
    imports made while executing is broken in the reverse order of sys.modules, which holds a module before
    the modules its first execution imported."""
    def canonical(imported, name):
        return [dependency for dependency in dict.fromkeys(names.get(module) for module in imported)
                if dependency is not None and dependency != name]

    dependencies = {}
    deferred = {}
    for name, module in modules.items():
        executed, in_functions = _micronaut_module_imports(module, name)
        dependencies[name] = canonical(executed, name)
        deferred[name] = canonical(in_functions, name)

    def reaches(start, target):
        seen = {start}
        pending = [start]
        while pending:
            for dependency in dependencies[pending.pop()]:
                if dependency == target:
                    return True
                if dependency not in seen:
                    seen.add(dependency)
                    pending.append(dependency)
        return False

    for name in modules:
        for dependency in deferred[name]:
            if dependency not in dependencies[name] and not reaches(dependency, name):
                dependencies[name].append(dependency)
    order = []
    state = {}
    for start in reversed(list(modules)):
        if start in state:
            continue
        state[start] = False
        stack = [(start, iter(dependencies[start]))]
        while stack:
            name, pending = stack[-1]
            dependency = next(pending, None)
            if dependency is None:
                stack.pop()
                state[name] = True
                order.append(name)
            elif dependency not in state:
                state[dependency] = False
                stack.append((dependency, iter(dependencies[dependency])))
    return order


class _MicronautSourceFinder:
    """Finds the modules of a set of names as the other finders of sys.meta_path do, and has a module found with
    a source file loader compiled from its source.

    A bytecode cache is checked against the modification time and size of the source, both of which an edit
    made within the same second may leave as they were."""

    def __init__(self, names):
        self.names = names

    def find_spec(self, fullname, path=None, target=None):
        if fullname not in self.names:
            return None
        for finder in list(sys.meta_path):
            # the other source finder, which delegates to this one, would hand the name back
            if isinstance(finder, _MicronautSourceFinder) or not hasattr(finder, "find_spec"):
                continue
            spec = finder.find_spec(fullname, path, target)
            if spec is None:
                continue
            loader_type = type(spec.loader)
            if loader_type is importlib.machinery.SourceFileLoader or loader_type is _MicronautSourceRootLoader:
                spec.loader = _MicronautSourceLoader(spec.loader.name, spec.loader.path)
                spec.loader.restored_type = loader_type
            return spec
        return None


class _MicronautSourceLoader(importlib.machinery.SourceFileLoader):
    """A source file loader that compiles the current source and removes the bytecode cache of the module: the
    cache may stand for an earlier version, which a later import would read again. A module it executes gets
    the source file loader the path finder gives it."""

    # the loader the path finder gave the module, which it gets back once executed
    restored_type = importlib.machinery.SourceFileLoader

    def get_code(self, fullname):
        import importlib.util
        import os
        path = self.get_filename(fullname)
        try:
            os.remove(importlib.util.cache_from_source(path))
        except (OSError, NotImplementedError, ValueError):
            # no cache, or one that cannot be removed, such as one in a read-only directory: a module that
            # failed to reload stays on the source-only path until it executes (_micronaut_import_from_source)
            pass
        data = self.get_data(path)
        return self.source_to_code(data, _micronaut_source_file(path, data) or path)

    def exec_module(self, module):
        super().exec_module(module)
        _micronaut_source_only_names.discard(self.name)
        restored = self.restored_type(self.name, self.path)
        spec = getattr(module, "__spec__", None)
        if spec is not None and spec.loader is self:
            spec.loader = restored
        if getattr(module, "__loader__", None) is self:
            module.__loader__ = restored


# the modules that failed to reload, which the next imports compile from their source until one executes them
_micronaut_source_only_names = set()
_micronaut_source_only_finder = _MicronautSourceFinder(_micronaut_source_only_names)

# the source directory of the virtual file system, with a trailing slash, and the directories holding the same
# sources on disk (see _micronaut_install_source_roots); None until installed
_micronaut_source_roots = None


def _micronaut_install_source_roots(vfs_root, *roots):
    """Has the application modules named after their source files on disk.

    The compiler copies the application sources into the virtual file system, under vfs_root, and the modules
    import from there: by default their code is named after the virtual path, which no editor can open, and a
    debugger does not bind a breakpoint set on the source file to it. A module whose source file lies at the same
    relative path under one of the roots, with the same content, is loaded under the path of that file instead:
    its tracebacks name it, and so does the source a debugger sees. The module still reads its source and its
    bytecode from the virtual file system, and its __file__ remains the virtual path the runtime knows
    application modules by. A module without such a file, or whose file differs, such as one edited since it was
    compiled, keeps the virtual path.

    Returns the loader class of the modules of the virtual file system."""
    import os
    global _micronaut_source_roots
    _micronaut_source_roots = (
        _micronaut_slash_path(vfs_root).rstrip("/") + "/",
        tuple(os.path.abspath(root) for root in roots),
    )
    if _micronaut_source_root_hook not in sys.path_hooks:
        sys.path_hooks.insert(0, _micronaut_source_root_hook)
    # the finders the path finder cached for the virtual file system use the source file loader
    for entry in list(sys.path_importer_cache):
        if _micronaut_in_source_root(entry):
            del sys.path_importer_cache[entry]
    return _MicronautSourceRootLoader


def _micronaut_slash_path(path):
    return path.replace("\\", "/")


def _micronaut_in_source_root(path):
    """Whether a path is the source directory of the virtual file system or lies in it."""
    roots = _micronaut_source_roots
    return roots is not None and isinstance(path, str) and (_micronaut_slash_path(path).rstrip("/") + "/").startswith(roots[0])


def _micronaut_source_file(path, data):
    """The file on disk an application module of the virtual file system is named after: the file at the same
    relative path under a source root, when it holds the source the module was compiled from (data), or None."""
    import os
    roots = _micronaut_source_roots
    if roots is None or not isinstance(path, str) or not isinstance(data, (bytes, bytearray)):
        return None
    normalized = _micronaut_slash_path(path)
    if not normalized.startswith(roots[0]):
        return None
    relative = normalized[len(roots[0]):].split("/")
    for root in roots[1]:
        candidate = os.path.join(root, *relative)
        try:
            with open(candidate, "rb") as file:
                # one byte past the module's source tells an edited, longer file apart without reading all of it
                if file.read(len(data) + 1) == data:
                    return candidate
        except OSError:
            continue
    return None


def _micronaut_source_root_hook(path):
    """The path hook of the virtual file system's source directories: a file finder with the loader that names a
    module after its source file on disk."""
    import os
    if not _micronaut_in_source_root(path):
        raise ImportError("not a source directory of the virtual file system", path=path)
    if not os.path.isdir(path):
        # a ZIP archive under the source directory, put on sys.path by the application: zipimport's
        raise ImportError("not a directory", path=path)
    machinery = importlib.machinery
    return machinery.FileFinder(
        path,
        (machinery.ExtensionFileLoader, machinery.EXTENSION_SUFFIXES),
        (_MicronautSourceRootLoader, machinery.SOURCE_SUFFIXES),
        (machinery.SourcelessFileLoader, machinery.BYTECODE_SUFFIXES),
    )


class _MicronautSourceRootLoader(importlib.machinery.SourceFileLoader):
    """The source file loader of a module of the virtual file system, which names the module's code after its source
    file on disk (see _micronaut_install_source_roots)."""

    def get_code(self, fullname):
        import importlib.util
        path = self.get_filename(fullname)
        try:
            data = self.get_data(path)
        except OSError:
            data = None
        source_file = _micronaut_source_file(path, data)
        if source_file is None:
            return super().get_code(fullname)
        try:
            stats = self.path_stats(path)
        except OSError:
            stats = None
        code = _micronaut_load_bytecode(importlib.util.cache_from_source(path), path, source_file, stats)
        if code is None:
            return self.source_to_code(data, source_file)
        return code


def _micronaut_load_bytecode(bytecode_path, path, source_file, stats):
    """The bytecode the compiler wrote for the module of the virtual file system at path, checked against its source
    file on disk (see _micronaut_source_file), or None when it is not valid.

    GraalPy names the code, and the source a debugger binds breakpoints to, after the file it checks the bytecode
    against. The file on disk can be saved after it was compared with the module's source and before GraalPy checks
    it: the bytecode is then checked against the module's source in the virtual file system, and named after it,
    rather than given up for a compilation of the source that would lose the compiler's transformations."""
    import _imp
    import types
    try:
        import __graalpython__
        load_bytecode_file = __graalpython__.load_bytecode_file
    except (ImportError, AttributeError):
        return None
    for source in (source_file, path):
        try:
            code = load_bytecode_file(bytecode_path, source, stats)
        except (ImportError, OSError, NotImplementedError, ValueError, TypeError):
            code = None
        if isinstance(code, types.CodeType):
            _imp._fix_co_filename(code, source)
            return code
    return None


def _micronaut_import_from_source(name):
    """Has the next imports of a module that failed to reload compile its source: its bytecode cache, which may
    stand for the version before the edit, may be one that cannot be removed."""
    _micronaut_source_only_names.add(name)
    if not any(finder is _micronaut_source_only_finder for finder in sys.meta_path):
        sys.meta_path.insert(0, _micronaut_source_only_finder)


def _micronaut_forget_module(module):
    """Removes a module from sys.modules, under every name that refers to it, and from its package, so that the
    next import executes it again."""
    for name, value in list(sys.modules.items()):
        if value is not module:
            continue
        del sys.modules[name]
        parent_name, _, child = name.rpartition(".") if isinstance(name, str) else ("", "", "")
        parent = sys.modules.get(parent_name) if parent_name else None
        if parent is not None and getattr(parent, child, None) is module:
            try:
                delattr(parent, child)
            except AttributeError:
                pass



def _micronaut_pdb_without_sigint(pdb_module):
    """Makes nosigint=True the default of pdb.Pdb, so that pdb continues without the SIGINT handler it installs.

    An embedded context cannot install signal handlers (python.AllowSignalHandlers is off): signal.signal fails
    with PermissionError, which pdb does not catch, so continuing from breakpoint() failed the request. Only the
    default changes: breakpoint(), sys.breakpointhook and PYTHONBREAKPOINT stay Python's own, and a Pdb created
    with nosigint=False still installs the handler.
    """
    # sys.modules["pdb"] = None disables the import: there is then nothing to change
    init = getattr(getattr(pdb_module, "Pdb", None), "__init__", None)
    code = getattr(init, "__code__", None)
    if code is None:
        return
    keyword_only = code.co_varnames[code.co_argcount:code.co_argcount + code.co_kwonlyargcount]
    if "nosigint" in keyword_only:
        init.__kwdefaults__ = dict(init.__kwdefaults__ or {}, nosigint=True)
        return
    names = code.co_varnames[:code.co_argcount]
    defaults = init.__defaults__ or ()
    if "nosigint" not in names:
        return
    index = names.index("nosigint") - (len(names) - len(defaults))
    if index >= 0:
        init.__defaults__ = defaults[:index] + (True,) + defaults[index + 1:]


class _MicronautPdbLoader:
    """Executes pdb with the loader that found it, then changes the default of pdb.Pdb."""

    def __init__(self, loader):
        self.loader = loader

    def create_module(self, spec):
        return self.loader.create_module(spec)

    def exec_module(self, module):
        # the module keeps the loader that found it
        spec = getattr(module, "__spec__", None)
        if spec is not None and spec.loader is self:
            spec.loader = self.loader
        if getattr(module, "__loader__", None) is self:
            module.__loader__ = self.loader
        self.loader.exec_module(module)
        _micronaut_pdb_without_sigint(module)

    def __getattr__(self, name):
        return getattr(self.loader, name)


class _MicronautPdbFinder:
    """Finds pdb as the other finders of sys.meta_path do, and has it loaded by a _MicronautPdbLoader."""

    @classmethod
    def find_spec(cls, fullname, path=None, target=None):
        if fullname != "pdb":
            return None
        for finder in list(sys.meta_path):
            if getattr(finder, "__qualname__", None) == cls.__qualname__ or not hasattr(finder, "find_spec"):
                continue
            spec = finder.find_spec(fullname, path, target)
            if spec is None:
                continue
            if spec.loader is not None:
                spec.loader = _MicronautPdbLoader(spec.loader)
            return spec
        return None


if "pdb" in sys.modules:
    _micronaut_pdb_without_sigint(sys.modules["pdb"])
if not any(getattr(finder, "__qualname__", None) == _MicronautPdbFinder.__qualname__ for finder in sys.meta_path):
    # pdb is imported when breakpoint() first calls it, so the runtime does not import it ahead of time
    sys.meta_path.insert(0, _MicronautPdbFinder)
