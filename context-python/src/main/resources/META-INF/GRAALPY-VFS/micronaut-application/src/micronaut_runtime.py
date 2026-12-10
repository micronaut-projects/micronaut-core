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


def _micronaut_fixed_changed(cls, name):
    watched = _MICRONAUT_FIXED_EPOCHS.get(cls)
    if watched:
        epochs = watched.get(name)
        if epochs:
            for epoch in list(epochs.values()):
                epoch.changed()


def _micronaut_fixed_watched(cls, name):
    watched = _MICRONAUT_FIXED_EPOCHS.get(cls)
    return watched is not None and name in watched


def _micronaut_fixed_setattr(self, name, value):
    """The __setattr__ of a class whose attributes a stub holds in Java fields: object's, reporting a change of an attribute a stub holds that the object has."""
    if not _micronaut_fixed_watched(type(self), name):
        object.__setattr__(self, name, value)
        return
    try:
        present = name in object.__getattribute__(self, "__dict__")
    except AttributeError:
        present = False
    object.__setattr__(self, name, value)
    if present:
        _micronaut_fixed_changed(type(self), name)


def _micronaut_fixed_delattr(self, name):
    """The __delattr__ of a class whose attributes a stub holds in Java fields: object's, reporting a change of an attribute a stub holds."""
    object.__delattr__(self, name)
    _micronaut_fixed_changed(type(self), name)


def __micronaut_fixed_member(instance, name, epoch, epoch_id):
    """
    The attribute of an object a stub keeps in a Java field (PythonFixedAttributes.Slot), as a
    1-tuple: the entry of the object's __dict__, which is what reading the attribute gives while the
    class leaves the attribute protocol to object and declares nothing of the name, nor does any
    class of its MRO. The class's __setattr__ and __delattr__ are made to report every change of the
    attributes slots hold, by name, that an object has from then on (a first assignment cannot change
    a value read before; a write of any other attribute is object's, reporting nothing), so the epoch
    moves on and the stub reads the attribute again. None when the object has no such
    attribute (yet); False when its class serves its attributes itself, so the stub reads the
    attribute every time.
    """
    cls = type(instance)
    if cls.__getattribute__ is not object.__getattribute__:
        return False
    if cls.__setattr__ is not _micronaut_fixed_setattr or cls.__delattr__ is not _micronaut_fixed_delattr:
        if cls.__setattr__ is not object.__setattr__ or cls.__delattr__ is not object.__delattr__:
            return False
        try:
            type.__setattr__(cls, "__setattr__", _micronaut_fixed_setattr)
            type.__setattr__(cls, "__delattr__", _micronaut_fixed_delattr)
        except (TypeError, AttributeError):
            return False
        if cls.__setattr__ is not _micronaut_fixed_setattr or cls.__delattr__ is not _micronaut_fixed_delattr:
            return False
    for klass in cls.__mro__:
        if name in klass.__dict__:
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


def __micronaut_async_member_value(target, adapter, context):
    def adapt(value):
        try:
            if inspect.isawaitable(value) or _micronaut_is_asyncio_future(value):
                return value
        except Exception:
            pass
        adapted = adapter.adaptAwaitable(context, value, _micronaut_reactive_context())
        if adapted is not None:
            return adapted
        return value

    class _MicronautAsyncMember:
        def __init__(self, target, adapter, context):
            self._target = target
            self._adapter = adapter
            self._context = context

        def __getattr__(self, name):
            member = getattr(self._target, name)
            if callable(member):
                def invoke(*args, **kwargs):
                    return adapt(member(*args, **kwargs))
                return invoke
            return adapt(member)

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


def __micronaut_create_scoped_proxy(cls, target_supplier, java_proxy_reference=None):
    """A subclass of cls that forwards every attribute to the bean the supplier returns.

    Method and setter overrides registered by the Java proxy creator run the interceptor chain
    before the target is reached. The proxy of an abstract class (a scoped proxy standing in for an
    implementation of it) is instantiable: every attribute is served by the target. The host object
    reference of the proxy (given here, or bound once the Java side exists) is the Java AOP proxy it
    stands in for, so the proxy, not the bean it currently resolves to, is what Java receives when
    Python returns it, without resolving the target.
    """
    class _MicronautScopedProxy(cls):
        def __init__(self, supplier, java_proxy):
            object.__setattr__(self, "_micronaut_target_supplier", supplier)
            object.__setattr__(self, "_micronaut_java_proxy", None)
            object.__setattr__(self, "_micronaut_overrides", {})
            object.__setattr__(self, "_micronaut_setter_overrides", {})
            if java_proxy is not None:
                object.__getattribute__(self, "_micronaut_bind_java_proxy")(java_proxy)

        def _micronaut_bind_java_proxy(self, java_proxy):
            object.__setattr__(self, "_micronaut_java_proxy", java_proxy)
            # visible to a plain member lookup as well as through __getattribute__
            object.__setattr__(self, "__micronaut_value_coercible_host__", java_proxy)

        def _micronaut_target(self):
            target = object.__getattribute__(self, "_micronaut_target_supplier")()
            object.__getattribute__(self, "_micronaut_sync_target_attributes")(target)
            return target

        def _micronaut_put_override(self, name, value):
            object.__getattribute__(self, "_micronaut_overrides")[name] = _micronaut_intercepted_member(cls, name, value)

        def _micronaut_put_setter_override(self, name, value):
            object.__getattribute__(self, "_micronaut_setter_overrides")[name] = value

        def _micronaut_register_member(self, name):
            if isinstance(name, str) and not name.startswith("_"):
                object.__setattr__(self, name, None)

        def _micronaut_sync_target_attributes(self, target):
            try:
                attributes = getattr(target, "__dict__", {})
                names = attributes.keys()
            except Exception:
                return
            overrides = object.__getattribute__(self, "_micronaut_overrides")
            for name in names:
                if name not in overrides:
                    object.__getattribute__(self, "_micronaut_register_member")(name)

        def __getattribute__(self, name):
            if name in ("_micronaut_target_supplier", "_micronaut_java_proxy", "_micronaut_bind_java_proxy", "_micronaut_overrides", "_micronaut_setter_overrides", "_micronaut_target", "_micronaut_put_override", "_micronaut_put_setter_override", "_micronaut_register_member", "_micronaut_sync_target_attributes"):
                return object.__getattribute__(self, name)
            if name == "__micronaut_value_coercible_host__":
                java_proxy = object.__getattribute__(self, "_micronaut_java_proxy")
                if java_proxy is not None:
                    return java_proxy
                # The host object of the proxy is the Java AOP proxy it stands in for, never the
                # wrapper of the bean it currently resolves to. Until the Java side is bound the
                # proxy has no host object: answering the lookup from the target would create the
                # bean while the proxy is being created, which a bean of a custom scope that is not
                # active at that point cannot be.
                raise AttributeError(name)
            overrides = object.__getattribute__(self, "_micronaut_overrides")
            if name in overrides:
                return overrides[name]
            if name.startswith("org.graalvm.python.embedding."):
                # GraalPy probes every argument of a host call for its keyword/positional argument
                # markers: not an attribute of the target, which a lazy target must not be resolved for
                raise AttributeError(name)
            target = object.__getattribute__(self, "_micronaut_target")()
            return getattr(target, name)

        def __setattr__(self, name, value):
            setter_overrides = object.__getattribute__(self, "_micronaut_setter_overrides")
            if name in setter_overrides:
                # Attribute-backed Python beans expose PropertyElement setters, not
                # Python methods. Route assignments through the precomputed setter
                # chain so around advice can mutate parameters before the target write.
                setter_overrides[name](value)
            else:
                target = object.__getattribute__(self, "_micronaut_target")()
                setattr(target, name, value)
            object.__getattribute__(self, "_micronaut_register_member")(name)

        def __repr__(self):
            target = object.__getattribute__(self, "_micronaut_target")()
            return repr(target)

    if getattr(_MicronautScopedProxy, "__abstractmethods__", None):
        _MicronautScopedProxy.__abstractmethods__ = frozenset()
    return _MicronautScopedProxy(target_supplier, java_proxy_reference)


# the Java packages, types and annotations the application imports, served without generated modules
from micronaut_java_imports import _MicronautJavaType, __micronaut_java_annotation, __micronaut_java_imports, \
    __micronaut_java_package_member, __micronaut_java_package_attribute, __micronaut_java_package_initialised, \
    __micronaut_reset_java_imports, __micronaut_install_java_import_finder


# ---------------------------------------------------------------------------------------------------------
# Patching application modules in place (development mode)
#
# A body-only edit of a Python module leaves the generated Java classes byte for byte the same: the
# development runtime then patches the module into every running context instead of starting a new
# generation. The generated classes, the class and module caches of the runtime and the AOP proxies hold
# the module, class and function objects of the running code, so those objects are kept and what they run
# is changed: a function gets the new code, a class gets the new members, and the module's other globals
# are rebound. What cannot be followed that way is refused, before anything is changed where possible, and
# the runtime restarts instead.
# ---------------------------------------------------------------------------------------------------------

class MicronautHotPatchRefused(Exception):
    """A change that cannot be patched in place: the development runtime restarts the application instead."""


# the flags that make a function a generator or a coroutine: callers handle the two kinds differently
_MICRONAUT_CODE_KIND_FLAGS = inspect.CO_GENERATOR | inspect.CO_COROUTINE | inspect.CO_ASYNC_GENERATOR | \
    inspect.CO_ITERABLE_COROUTINE

# class attributes a merge leaves to the class: its identity, and the state the class machinery keeps
_MICRONAUT_CLASS_KEPT = frozenset((
    "__dict__", "__weakref__", "__module__", "__qualname__", "__orig_bases__", "__parameters__",
    "__abstractmethods__", "_abc_impl", "__slots__", "__firstlineno__", "__static_attributes__",
))


def _micronaut_slot_descriptor_types():
    """The types of the descriptors of slots and of the instance dictionary, bound to the class that created them."""
    class Slotted:
        __slots__ = ("slot",)

    class Plain:
        pass
    return type(Slotted.__dict__["slot"]), type(Plain.__dict__["__dict__"])


_MICRONAUT_SLOT_DESCRIPTORS = _micronaut_slot_descriptor_types()


# the attributes of a function the merge sets itself, which an implementation may keep in the function's __dict__
_MICRONAUT_FUNCTION_KEPT = frozenset((
    "__annotations__", "__doc__", "__name__", "__qualname__", "__module__", "__defaults__", "__kwdefaults__",
    "__code__", "__globals__", "__closure__", "__dict__", "__type_params__", "__builtins__",
))

# module globals the import system owns
_MICRONAUT_MODULE_KEPT = frozenset((
    "__name__", "__file__", "__package__", "__spec__", "__loader__", "__builtins__", "__path__", "__cached__",
))


def _micronaut_vfs_source_roots():
    """The directories of the virtual file system the application modules are imported from."""
    roots = []
    for entry in sys.path:
        if isinstance(entry, str) and entry.replace("\\", "/").rstrip("/").endswith("graalpy_vfs/src"):
            if entry not in roots:
                roots.append(entry)
    return roots or ["/graalpy_vfs/src"]


def _micronaut_is_injected_global(annotations, name):
    """Whether a module global is declared Annotated, which marks the globals the Java side injects or binds.

    Their values were set from Java after the module ran (``Annotated[Repository, Inject]``); executing the
    module again would rebind them to their declared default, so they keep their current value.
    """
    annotation = annotations.get(name) if isinstance(annotations, dict) else None
    if annotation is None:
        return False
    if isinstance(annotation, str):
        return annotation.lstrip().split("[", 1)[0].rsplit(".", 1)[-1] == "Annotated"
    return getattr(annotation, "__metadata__", None) is not None


def _micronaut_same_class(a, b, mapping):
    """Whether class a, created by executing the module again, stands for class b."""
    if a is b or mapping.get(id(a)) is b:
        return True
    return isinstance(a, type) and isinstance(b, type) and a.__module__ == b.__module__ \
        and a.__qualname__ == b.__qualname__


def _micronaut_new_cell(value):
    import types
    return types.CellType(value)


# values whose identity no program can rely on: an equal one stands for the other
_MICRONAUT_SCALAR_TYPES = (bool, int, float, complex, str, bytes, type(None))


def _micronaut_equal_values(old, new):
    """Whether a scalar the module computed again equals the one it replaces, so that the importers' value stands."""
    if type(old) is not type(new) or not isinstance(old, _MICRONAUT_SCALAR_TYPES):
        return False
    try:
        return (old == new) is True
    except Exception:
        return False


# the imports by value of the application modules, by path: the source in effect and what it imports
_micronaut_import_cache = {}


def _micronaut_application_source(module):
    """The path and the current source of an application module, or None."""
    import os
    path = getattr(module, "__file__", None)
    if not isinstance(path, str) or not path.endswith(".py"):
        return None
    normalized = os.path.normpath(path).replace("\\", "/")
    if not any(normalized.startswith(root.replace("\\", "/").rstrip("/") + "/") for root in _micronaut_vfs_source_roots()):
        return None
    spec = getattr(module, "__spec__", None)
    loader = getattr(spec, "loader", None) or getattr(module, "__loader__", None)
    if loader is None or not hasattr(loader, "get_data"):
        return None
    try:
        return path, loader.get_data(path)
    except (OSError, NotImplementedError, ValueError):
        return None


def _micronaut_parse_imports(module, path, source):
    import ast
    try:
        tree = ast.parse(source, path)
    except (SyntaxError, ValueError):
        return None
    package = getattr(module, "__package__", None)
    if package is None:
        package = module.__name__ if hasattr(module, "__path__") else module.__name__.rpartition(".")[0]
    imports = []

    def visit(node, scope):
        for child in ast.iter_child_nodes(node):
            if isinstance(child, (ast.FunctionDef, ast.AsyncFunctionDef, ast.Lambda)):
                continue
            if isinstance(child, ast.ClassDef):
                # the class body binds into the class
                visit(child, scope + (child.name,))
                continue
            if isinstance(child, ast.ImportFrom):
                source_module = child.module or ""
                if child.level:
                    base = package.split(".") if package else []
                    if child.level > 1:
                        base = base[:len(base) - (child.level - 1)]
                    source_module = ".".join(part for part in base + ([child.module] if child.module else []) if part)
                for alias in child.names:
                    imports.append((source_module, alias.name, alias.asname or alias.name, scope))
            visit(child, scope)
    visit(tree, ())
    return tuple(imports)


def _micronaut_imports_by_value(module):
    """The ``(module, name, bound name, class path)`` imports by value an application module runs when it is
    executed: at module level, and in class bodies, whose class path names the class bound to; not in functions,
    which import the current value when they run. A name of ``*`` stands for a star import. The imports of the
    source the running module was executed from count, as well as those of its current source, when an edit not yet
    in effect changed them. None for a module whose source is not an application source, or cannot be read.
    """
    found = _micronaut_application_source(module)
    if found is None:
        return None
    path, source = found
    entry = _micronaut_import_cache.get(path)
    if entry is not None and entry[0] == source:
        return entry[1]
    current = _micronaut_parse_imports(module, path, source)
    if current is None:
        return None if entry is None else entry[1]
    if entry is None:
        # first seen: the source it was executed from, as far as anything tells
        _micronaut_import_cache[path] = (source, current)
        return current
    return entry[1] + tuple(item for item in current if item not in entry[1])


def _micronaut_imports_took_effect(module):
    """The module runs its current source now: its imports are those of that source."""
    found = _micronaut_application_source(module)
    if found is not None:
        _micronaut_import_cache.pop(found[0], None)
        _micronaut_imports_by_value(module)


class _MicronautModulePatch:
    """The patch of one module in one context: planned first, the module's own objects are changed after.

    The new code is executed into the module's own namespace, so that the functions it defines see the
    module's globals, as the old ones do; the names it rebinds are put back to the old objects as soon as the
    plan is made, so that a module patched after this one, which imports from it, sees the old objects too.
    """

    def __init__(self, module, path):
        self.module = module
        self.path = path
        self.saved = None
        self.actions = []
        self.classes = {}
        self.functions = set()

    def refuse(self, reason):
        raise MicronautHotPatchRefused(f"{self.module.__name__}: {reason}")

    def load_code(self):
        import importlib.util
        import marshal
        spec = getattr(self.module, "__spec__", None)
        loader = getattr(spec, "loader", None) or getattr(self.module, "__loader__", None)
        if loader is None or not hasattr(loader, "get_data"):
            self.refuse("the module has no loader that reads files")
        source = loader.get_data(self.path)
        data = None
        try:
            data = loader.get_data(importlib.util.cache_from_source(self.path))
        except (OSError, NotImplementedError, ValueError):
            data = None
        if data is not None and len(data) >= 16 and data[:4] == importlib.util.MAGIC_NUMBER:
            flags = int.from_bytes(data[4:8], "little")
            if flags & 0x1:
                # the checked-hash bytecode the compiler wrote for a module the runtime transformer rewrites:
                # its code is the transformed one, which compiling the source would not reproduce
                if (flags & 0x2) and data[8:16] != importlib.util.source_hash(source):
                    self.refuse("its bytecode was compiled from another version of the source")
                return marshal.loads(data[16:])
        return compile(source, self.path, "exec", dont_inherit=True)

    def prepare(self):
        code = self.load_code()
        namespace = self.module.__dict__
        self.saved = dict(namespace)
        try:
            exec(code, namespace)
            self.plan(code)
        except BaseException:
            self.rollback()
            raise

    def rollback(self):
        if self.saved is not None:
            namespace = self.module.__dict__
            namespace.clear()
            namespace.update(self.saved)

    def plan(self, code):
        namespace = self.module.__dict__
        saved = self.saved
        annotations = saved.get("__annotations__")
        # the classes first: a global holding an instance of a class the module defines is moved to the old class
        for name, new in list(namespace.items()):
            old = saved.get(name, namespace)
            if old is not namespace and isinstance(old, type) and isinstance(new, type) and old is not new:
                self.classes.setdefault(id(new), old)
        for name, new in list(namespace.items()):
            if name not in saved:
                continue
            old = saved[name]
            if old is new:
                continue
            if name in _MICRONAUT_MODULE_KEPT or name.startswith("__micronaut") \
                    or _micronaut_is_injected_global(annotations, name):
                namespace[name] = old
                continue
            bound_value = self.plan_value(old, new, f"global '{name}'")
            namespace[name] = bound_value
            if bound_value is new and _micronaut_member_kind(new) is None:
                importer = self.importer_of(name, old)
                if importer is None:
                    continue
                if _micronaut_equal_values(old, new):
                    # the importers hold the module's value still: the module keeps the object they share
                    namespace[name] = old
                else:
                    self.refuse(f"the module {importer} imported '{name}', whose value changed")
        module_annotations = namespace.get("__annotations__")
        if isinstance(module_annotations, dict):
            # executing the module again filled its annotations, the same dictionary, with the new classes
            self.actions.append(lambda: module_annotations.update(self.remap_annotations(module_annotations)))
        bound = set(code.co_names)
        module_name = self.module.__name__
        for name, old in self.saved.items():
            if name in namespace and name not in bound and namespace[name] is old \
                    and _micronaut_member_kind(old) in ("function", "class") and getattr(old, "__module__", None) == module_name \
                    and getattr(old, "__qualname__", None) == name:
                # a function or class the module defined that the new code no longer does: gone, as after a restart.
                # A value the module computed cannot be told from one set on the module from outside, and stays
                del namespace[name]

    def plan_value(self, old, new, what):
        """Plans the merge of a new value into an old one; returns the value the name is bound to."""
        old_kind = _micronaut_member_kind(old)
        new_kind = _micronaut_member_kind(new)
        if old_kind != new_kind and (old_kind is not None or new_kind is not None):
            self.refuse(f"{what} changed from {old_kind or 'a value'} to {new_kind or 'a value'}")
        if new_kind == "function":
            self.plan_function(old, new, what)
            return old
        if new_kind == "class":
            self.plan_class(old, new, what)
            return old
        if new_kind in ("staticmethod", "classmethod"):
            if _micronaut_member_kind(old.__func__) == "function" and _micronaut_member_kind(new.__func__) == "function":
                self.plan_function(old.__func__, new.__func__, what)
                return old
            return new
        if new_kind == "property":
            return self.plan_property(old, new, what)
        moved = self.classes.get(id(type(new)))
        if moved is not None:
            self.actions.append(lambda: _micronaut_set_class(new, moved))
        return new

    def plan_property(self, old, new, what):
        parts = []
        replaced = False
        for accessor in ("fget", "fset", "fdel"):
            old_part = getattr(old, accessor)
            new_part = getattr(new, accessor)
            if old_part is not None and new_part is not None and _micronaut_member_kind(old_part) == "function" \
                    and _micronaut_member_kind(new_part) == "function":
                self.plan_function(old_part, new_part, f"{what}.{accessor}")
                parts.append(old_part)
            else:
                replaced = replaced or old_part is not new_part
                parts.append(new_part)
        if not replaced and old.__doc__ == new.__doc__:
            return old
        return property(parts[0], parts[1], parts[2], new.__doc__)

    def plan_function(self, old, new, what):
        if old is new or id(new) in self.functions:
            return
        self.functions.add(id(new))
        old_code = old.__code__
        new_code = new.__code__
        if old_code.co_freevars != new_code.co_freevars:
            self.refuse(f"the variables {what} closes over changed")
        if (old_code.co_flags ^ new_code.co_flags) & _MICRONAUT_CODE_KIND_FLAGS:
            self.refuse(f"{what} changed between a function, a generator and a coroutine")
        for index, variable in enumerate(old_code.co_freevars):
            old_cell = old.__closure__[index]
            new_cell = new.__closure__[index]
            try:
                old_value = old_cell.cell_contents
            except ValueError:
                old_value = old_cell
            try:
                new_value = new_cell.cell_contents
            except ValueError:
                new_value = new_cell
            if variable == "__class__":
                if not _micronaut_same_class(new_value, old_value, self.classes):
                    self.refuse(f"{what} is a method of another class")
                continue
            if old_value is new_value or old_value is old_cell or new_value is new_cell:
                continue
            kind = _micronaut_member_kind(new_value)
            if kind == _micronaut_member_kind(old_value) and kind in ("function", "class"):
                # a decorator's wrapper closes over the function it wraps
                self.plan_value(old_value, new_value, f"{what} (closure '{variable}')")
            else:
                self.actions.append(lambda cell=old_cell, value=new_value: setattr(cell, "cell_contents", value))
        attributes = {}
        for key, value in new.__dict__.items():
            old_value = old.__dict__.get(key)
            if key == "__wrapped__" and old_value is not None and _micronaut_member_kind(old_value) == "function" \
                    and _micronaut_member_kind(value) == "function":
                self.plan_function(old_value, value, f"{what}.__wrapped__")
                continue
            if key.startswith("__micronaut") or key in _MICRONAUT_FUNCTION_KEPT:
                # set from the new function below, or owned by the function; GraalPy keeps some of them in __dict__
                continue
            attributes[key] = value
        defaults = new.__defaults__
        kwdefaults = new.__kwdefaults__
        doc = new.__doc__
        annotations = new.__annotations__

        def apply():
            old.__code__ = new_code
            old.__defaults__ = None if defaults is None else tuple(self.adopt_value(value) for value in defaults)
            old.__kwdefaults__ = None if kwdefaults is None else {key: self.adopt_value(value) for key, value in kwdefaults.items()}
            old.__doc__ = doc
            old.__annotations__ = self.remap_annotations(annotations)
            for key in [key for key in old.__dict__ if key not in attributes and not key.startswith("__micronaut")
                        and key not in _MICRONAUT_FUNCTION_KEPT and key != "__wrapped__"]:
                # set by a decorator the edit removed
                del old.__dict__[key]
            old.__dict__.update(attributes)
        self.actions.append(apply)

    def plan_class(self, old, new, what):
        mapped = self.classes.get(id(new))
        if mapped is not None and mapped is not old:
            self.refuse(f"{what} stands for two classes")
        if id(new) in self.functions:
            return
        self.functions.add(id(new))
        self.classes[id(new)] = old
        if not _micronaut_same_class(type(new), type(old), self.classes):
            self.refuse(f"the metaclass of {what} changed")
        if len(old.__bases__) != len(new.__bases__) or not all(
                _micronaut_same_class(new_base, old_base, self.classes)
                for old_base, new_base in zip(old.__bases__, new.__bases__)):
            self.refuse(f"the bases of {what} changed")
        if old.__dict__.get("__slots__") != new.__dict__.get("__slots__"):
            self.refuse(f"the slots of {what} changed")
        old_members = old.__dict__
        new_members = new.__dict__
        enum_members = set()
        import enum
        is_enum = isinstance(old, enum.EnumMeta)
        if is_enum:
            old_values = [(member.name, member.value) for member in old]
            new_values = [(member.name, member.value) for member in new]
            if old_values != new_values:
                self.refuse(f"the members of the enum {what} changed")
            enum_members = set(old.__members__)
        introduction = old_members.get("__micronaut_introduction__", False)
        for name, new_value in new_members.items():
            if name in _MICRONAUT_CLASS_KEPT or name.startswith("__micronaut") or name in enum_members:
                continue
            if isinstance(new_value, _MICRONAUT_SLOT_DESCRIPTORS):
                # the descriptor of a slot belongs to the class that declared it: the old class keeps its own
                continue
            if is_enum and _micronaut_member_kind(new_value) not in ("function", "staticmethod", "classmethod", "property"):
                # the enum machinery's own state, created again with the class: the old class keeps its own
                continue
            if introduction and (name == "_is_protocol" or getattr(new_value, "__isabstractmethod__", False)):
                # the runtime made the introduction instantiable once: its stubs and flags stay
                continue
            if name == "__annotations__" and isinstance(new_value, dict):
                self.actions.append(lambda v=new_value: setattr(old, "__annotations__", self.remap_annotations(v)))
                continue
            member = f"{what}.{name}"
            if name in old_members:
                old_value = old_members[name]
                if old_value is new_value:
                    continue
                bound = self.plan_value(old_value, new_value, member)
                if bound is not old_value:
                    self.actions.append(lambda n=name, v=bound: setattr(old, n, self.adopt(v, old)))
            else:
                self.actions.append(lambda n=name, v=new_value: setattr(old, n, self.adopt(v, old)))
        for name, old_value in list(old_members.items()):
            if name in new_members or name in _MICRONAUT_CLASS_KEPT or name in enum_members:
                continue
            if isinstance(old_value, _MICRONAUT_SLOT_DESCRIPTORS):
                continue
            if is_enum and _micronaut_member_kind(old_value) not in ("function", "staticmethod", "classmethod", "property"):
                continue
            if name.startswith("__micronaut") or name.startswith("_micronaut"):
                continue
            if getattr(old_value, "__module__", old.__module__) != old.__module__:
                # added by the runtime, such as the default methods of the Java interfaces the class implements
                continue
            self.actions.append(lambda n=name: delattr(old, n))

    def importer_of(self, name, old):
        """The name of a module that imported the global by value and holds it still, or None.

        ``from module import name as alias`` binds the value in the importing module, where an in-place patch
        cannot reach it: a restart would give the importer the new value. An application module's imports are read
        from its source, so that an alias, and a value such as True or a small int that another module may hold
        without importing it, are told apart; a module without a source read keeps the old rule, the same name
        bound to the same object.
        """
        module_name = self.module.__name__
        exported = self.saved.get("__all__")
        for other_name, other in list(sys.modules.items()):
            if other is self.module:
                continue
            namespace = getattr(other, "__dict__", None)
            if not isinstance(namespace, dict):
                continue
            # the old rule holds for every module: the same name bound to the same object, which a value the module
            # imported may still be when its source was edited before its imports were first read
            if old is not None and not isinstance(old, bool) and namespace.get(name, namespace) is old:
                return other_name
            imports = _micronaut_imports_by_value(other)
            if imports is None:
                continue
            for source, imported, bound, scope in imports:
                if source != module_name:
                    continue
                if imported == "*":
                    if (name in exported) if isinstance(exported, (list, tuple)) else not name.startswith("_"):
                        bound = name
                    else:
                        continue
                elif imported != name:
                    continue
                holder = namespace
                for class_name in scope:
                    # the module's dictionary, then the mapping proxy of each enclosing class
                    owner = holder.get(class_name) if holder is not None else None
                    holder = owner.__dict__ if isinstance(owner, type) else None
                if holder is not None and holder.get(bound, holder) is old:
                    return other_name if not scope else other_name + "." + ".".join(scope)
        return None

    def remap_annotations(self, annotations):
        """Annotations naming a class of the module name its old class, which the module keeps."""
        if not isinstance(annotations, dict):
            return annotations
        return {key: self.remap_annotation(value) for key, value in annotations.items()}

    def remap_annotation(self, annotation):
        """An annotation with the classes of the module it names, at any depth (list[Point], Point | None), mapped."""
        if isinstance(annotation, type) and not hasattr(annotation, "__origin__"):
            return self.classes.get(id(annotation), annotation)
        args = getattr(annotation, "__args__", None)
        if not isinstance(args, tuple) or not args:
            return annotation
        mapped = tuple(self.remap_annotation(arg) for arg in args)
        metadata = getattr(annotation, "__metadata__", None)
        if metadata is None and all(new is old for new, old in zip(mapped, args)):
            return annotation
        try:
            import types
            import typing
            if metadata is not None:
                return typing.Annotated[(self.remap_annotation(annotation.__origin__),) + tuple(metadata)]
            if isinstance(annotation, types.UnionType):
                import functools
                import operator
                return functools.reduce(operator.or_, mapped)
            if isinstance(annotation, types.GenericAlias):
                return types.GenericAlias(annotation.__origin__, mapped)
            copy_with = getattr(annotation, "copy_with", None)
            if copy_with is not None:
                return copy_with(mapped)
        except Exception:
            pass
        return annotation

    def adopt_value(self, value):
        """A value the new code created, such as a default argument: a class of the module stands for its old
        class, and an instance of one is moved to the old class."""
        if isinstance(value, type):
            return self.classes.get(id(value), value)
        moved = self.classes.get(id(type(value)))
        if moved is not None:
            _micronaut_set_class(value, moved)
        return value

    def adopt(self, value, owner):
        """A member the edit added to a class, whose methods calling super() would name the discarded class."""
        kind = _micronaut_member_kind(value)
        if kind == "function":
            return self.adopt_function(value, owner)
        if kind == "staticmethod":
            return staticmethod(self.adopt_function(value.__func__, owner)) \
                if _micronaut_member_kind(value.__func__) == "function" else value
        if kind == "classmethod":
            return classmethod(self.adopt_function(value.__func__, owner)) \
                if _micronaut_member_kind(value.__func__) == "function" else value
        if kind == "property":
            parts = [self.adopt_function(part, owner) if part is not None and _micronaut_member_kind(part) == "function"
                     else part for part in (value.fget, value.fset, value.fdel)]
            return property(parts[0], parts[1], parts[2], value.__doc__)
        return value

    def adopt_function(self, function, owner):
        import types
        code = function.__code__
        if "__class__" not in code.co_freevars:
            return function
        index = code.co_freevars.index("__class__")
        closure = list(function.__closure__)
        try:
            if closure[index].cell_contents is owner:
                return function
        except ValueError:
            pass
        closure[index] = _micronaut_new_cell(owner)
        adopted = types.FunctionType(code, function.__globals__, function.__name__, function.__defaults__, tuple(closure))
        adopted.__kwdefaults__ = function.__kwdefaults__
        adopted.__qualname__ = function.__qualname__
        adopted.__doc__ = function.__doc__
        adopted.__annotations__ = function.__annotations__
        adopted.__dict__.update(function.__dict__)
        return adopted

    def apply(self):
        for action in self.actions:
            action()


def _micronaut_member_kind(value):
    import types
    if isinstance(value, types.FunctionType):
        return "function"
    if isinstance(value, type):
        return "class"
    if isinstance(value, staticmethod):
        return "staticmethod"
    if isinstance(value, classmethod):
        return "classmethod"
    if isinstance(value, property):
        return "property"
    return None


def _micronaut_set_class(instance, cls):
    try:
        instance.__class__ = cls
    except TypeError as e:
        raise MicronautHotPatchRefused(f"an instance of {cls.__qualname__} cannot be moved to the patched class: {e}")


def __micronaut_hot_patch(relative_paths):
    """Patches the application modules of the given files in place, in this context.

    The paths are relative to the source root of the virtual file system: ``app/hello.py``, or the bytecode
    the compiler wrote for it, ``app/__pycache__/hello.graalpy253-313.pyc``. A module this context has not
    imported is left alone; it imports the new version when it is first needed. Every module is planned
    before any is changed: a refusal (``MicronautHotPatchRefused``) or any other error raised while planning
    leaves the modules as they were.
    Returns ``(names, None)`` with the names of the modules patched, or ``(None, reason)`` when the change was
    refused or failed: the failure is a value rather than an exception, so that the host reports it without
    walking the guest frames of the merge.
    """
    try:
        return (_micronaut_hot_patch(relative_paths), None)
    except MicronautHotPatchRefused as e:
        return (None, str(e))
    except BaseException as e:
        import traceback
        return (None, f"{type(e).__name__}: {e}\n{traceback.format_exc()}")


def _micronaut_hot_patch(relative_paths):
    import importlib.util
    import os
    importlib.invalidate_caches()
    files = set()
    for relative in relative_paths:
        relative = str(relative)
        for root in _micronaut_vfs_source_roots():
            path = os.path.join(root, *relative.split("/"))
            if path.endswith(".pyc"):
                try:
                    path = importlib.util.source_from_cache(path)
                except ValueError:
                    # bytecode of another implementation, which this one never reads
                    continue
            files.add(os.path.normpath(path))
    patches = []
    seen = set()
    for name, module in list(sys.modules.items()):
        file = getattr(module, "__file__", None)
        if not isinstance(file, str) or id(module) in seen:
            continue
        path = os.path.normpath(file)
        if path in files:
            seen.add(id(module))
            patches.append(_MicronautModulePatch(module, file))
    prepared = []
    try:
        for patch in patches:
            patch.prepare()
            prepared.append(patch)
    except BaseException:
        for patch in reversed(prepared):
            patch.rollback()
        raise
    for patch in patches:
        patch.apply()
    for patch in patches:
        _micronaut_imports_took_effect(patch.module)
    # parameter layouts are cached by function, and a patched function may lay out its defaults differently
    _micronaut_positional_layouts.clear()
    return [patch.module.__name__ for patch in patches]


# the modules of the Micronaut runtime, which hold the state of the context: caches, import finders, interop types
_MICRONAUT_RUNTIME_MODULES = frozenset((
    "micronaut_runtime", "micronaut_java_imports", "micronaut_asyncio", "micronaut_pyronaut_build",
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
    after the application modules its current source imports, so that ``from greeting import MESSAGE`` binds
    the edited value; an import for type checkers only (``if TYPE_CHECKING:``) does not order it. It is compiled
    from its current source and its bytecode cache is removed: a cache written for an earlier version of the same
    size and modification time is read neither by the reload nor by a later import. Where the cache cannot be
    removed, the next imports of a module that failed to reload compile its source until one executes it. A module that fails to reload is removed from ``sys.modules`` under every name that refers to it:
    the next import executes it again and raises its error where the application imports it, as a new
    interpreter would. Returns the ``(name, traceback)`` of each module that failed.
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

    def add(imported, qualified):
        # importing a.b.c imports a and a.b first
        parts = qualified.split(".")
        imported.extend(".".join(parts[:i]) for i in range(1, len(parts) + 1))

    def visit(node, imported):
        for child in ast.iter_child_nodes(node):
            if isinstance(child, (ast.FunctionDef, ast.AsyncFunctionDef, ast.Lambda)):
                visit(child, deferred)
                continue
            if isinstance(child, ast.If) and _micronaut_is_type_checking(child.test):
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


def _micronaut_is_type_checking(test):
    """Whether the condition of an if statement is ``TYPE_CHECKING`` or ``typing.TYPE_CHECKING``, false at run time."""
    import ast
    return (isinstance(test, ast.Name) and test.id == "TYPE_CHECKING") \
        or (isinstance(test, ast.Attribute) and test.attr == "TYPE_CHECKING")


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
            if finder is self or not hasattr(finder, "find_spec"):
                continue
            spec = finder.find_spec(fullname, path, target)
            if spec is None:
                continue
            if type(spec.loader) is importlib.machinery.SourceFileLoader:
                spec.loader = _MicronautSourceLoader(spec.loader.name, spec.loader.path)
            return spec
        return None


class _MicronautSourceLoader(importlib.machinery.SourceFileLoader):
    """A source file loader that compiles the current source and removes the bytecode cache of the module: the
    cache may stand for an earlier version, which a later import would read again. A module it executes gets
    the source file loader the path finder gives it."""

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
        return self.source_to_code(self.get_data(path), path)

    def exec_module(self, module):
        super().exec_module(module)
        _micronaut_source_only_names.discard(self.name)
        restored = importlib.machinery.SourceFileLoader(self.name, self.path)
        spec = getattr(module, "__spec__", None)
        if spec is not None and spec.loader is self:
            spec.loader = restored
        if getattr(module, "__loader__", None) is self:
            module.__loader__ = restored


# the modules that failed to reload, which the next imports compile from their source until one executes them
_micronaut_source_only_names = set()
_micronaut_source_only_finder = _MicronautSourceFinder(_micronaut_source_only_names)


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
