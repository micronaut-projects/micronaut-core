"""
Python-side helpers of the Micronaut GraalPy runtime.

Loaded once per context by PythonContextRuntime and looked up by name; each function is a small piece of
Python semantics that host interop does not provide (object.__new__ without __init__, descriptor binding,
datetime construction, async member adaptation).
"""
import asyncio
import datetime
import enum
import importlib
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


def __micronaut_async_member_value(target, adapter, context):
    def adapt(value):
        try:
            if inspect.isawaitable(value) or asyncio.isfuture(value):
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
