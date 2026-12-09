package io.micronaut.context.python;

import org.graalvm.polyglot.Context;
import org.graalvm.polyglot.Value;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.LockSupport;

import static io.micronaut.context.python.PythonContextRuntime.PYTHON;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The Python helpers live in one module, {@code micronaut_runtime}, loaded once per context.
 */
final class PythonRuntimeModuleTest {

    private static final List<String> HELPERS = List.of(
        "__micronaut_new_uninitialized_instance", "__micronaut_set_instance_property", "__micronaut_set_instance_properties",
        "__micronaut_find_class_in_package_modules", "__micronaut_inspect_isclass", "__micronaut_import_module",
        "__micronaut_put_member", "__micronaut_to_python_standard_type", "__micronaut_async_member_value",
        "__micronaut_transferable_member_names", "__micronaut_utc_offset", "__micronaut_invoke_method",
        "__micronaut_get_raw_class_member", "__micronaut_prepare_introduction",
        "__micronaut_create_raw_instance", "__micronaut_create_scoped_proxy"
    );

    @Test
    void loadingTheModuleLeavesAsyncioAndHotPatchUnimported() {
        try (Context context = Context.newBuilder(PYTHON).allowAllAccess(true).build()) {
            PythonContextRuntime.helper(context, "__micronaut_import_module");
            assertTrue(context.eval(PYTHON, "import sys; 'micronaut_runtime' in sys.modules").asBoolean());
            assertFalse(context.eval(PYTHON, "import sys; 'asyncio' in sys.modules").asBoolean());
            assertFalse(context.eval(PYTHON, "import sys; 'micronaut_hot_patch' in sys.modules").asBoolean());
        }
    }

    @Test
    void scopedProxyReusesGeneratedProxyClassPerTargetClass() {
        try (Context context = Context.newBuilder(PYTHON).allowAllAccess(true).build()) {
            Value targetClass = context.eval(PYTHON, """
                class Service:
                    def value(self):
                        return 42
                Service
                """);
            Value createProxy = PythonContextRuntime.helper(context, "__micronaut_create_scoped_proxy");
            Value supplier = context.eval(PYTHON, "lambda: None");
            Value first = createProxy.execute(targetClass, supplier);
            Value second = createProxy.execute(targetClass, supplier);
            assertTrue(context.eval(PYTHON, "lambda a, b: type(a) is type(b)").execute(first, second).asBoolean());
        }
    }

    /**
     * Distinct classes that compare equal and hash alike (through their metaclass) each get a proxy class derived
     * from themselves: the cache goes by identity, not by equality.
     */
    @Test
    void scopedProxyClassesAreCachedByClassIdentity() {
        try (Context context = Context.newBuilder(PYTHON).allowAllAccess(true).build()) {
            Value check = context.eval(PYTHON, """
                class AllEqual(type):
                    def __eq__(cls, other):
                        return True
                    def __hash__(cls):
                        return 1
                class First(metaclass=AllEqual):
                    def name(self):
                        return "first"
                class Second(metaclass=AllEqual):
                    def name(self):
                        return "second"
                def check(create):
                    first = create(First, lambda: First())
                    second = create(Second, lambda: Second())
                    return (type(first).__bases__[0] is First and isinstance(first, First)
                        and type(second).__bases__[0] is Second and isinstance(second, Second)
                        and not isinstance(second, First) and second.name() == "second"
                        and type(create(First, lambda: First())) is type(first))
                check
                """);
            assertTrue(check.execute(PythonContextRuntime.helper(context, "__micronaut_create_scoped_proxy")).asBoolean());
        }
    }

    /**
     * A metaclass whose {@code __call__} keeps one instance per class does not make two scoped proxies of the same
     * class one: each proxy keeps its own target and host reference, as when every proxy had a class of its own.
     */
    @Test
    void aMetaclassThatCachesInstancesDoesNotShareScopedProxies() {
        try (Context context = Context.newBuilder(PYTHON).allowAllAccess(true).build()) {
            Value check = context.eval(PYTHON, """
                class OnePerClass(type):
                    _instances = {}
                    def __call__(cls, *args, **kwargs):
                        if cls not in OnePerClass._instances:
                            OnePerClass._instances[cls] = super().__call__(*args, **kwargs)
                        return OnePerClass._instances[cls]
                class Service(metaclass=OnePerClass):
                    def __init__(self, name="default"):
                        self.name = name
                def check(create):
                    first_target, second_target = Service.__new__(Service), Service.__new__(Service)
                    first_target.name, second_target.name = "first", "second"
                    first_host, second_host = object(), object()
                    first = create(Service, lambda: first_target, first_host)
                    second = create(Service, lambda: second_target, second_host)
                    return (first is not second and type(first) is type(second)
                        and first.name == "first" and second.name == "second"
                        and object.__getattribute__(first, "__micronaut_value_coercible_host__") is first_host
                        and object.__getattribute__(second, "__micronaut_value_coercible_host__") is second_host)
                check
                """);
            assertTrue(check.execute(PythonContextRuntime.helper(context, "__micronaut_create_scoped_proxy")).asBoolean(),
                "two scoped proxies of a class with an instance-caching metaclass were one");
        }
    }

    /**
     * A {@code __new__} that keeps one instance per class does not make two scoped proxies of the same class one
     * either, and the second proxy does not rebind the first: both keep their own target and host reference.
     */
    @Test
    void aNewThatCachesInstancesDoesNotShareScopedProxies() {
        try (Context context = Context.newBuilder(PYTHON).allowAllAccess(true).build()) {
            Value check = context.eval(PYTHON, """
                class Service:
                    _instance = None
                    def __new__(cls, *args, **kwargs):
                        if cls._instance is None:
                            cls._instance = super().__new__(cls)
                        return cls._instance
                    def __init__(self, name="default"):
                        self.name = name
                def check(create):
                    first_target, second_target = object.__new__(Service), object.__new__(Service)
                    first_target.name, second_target.name = "first", "second"
                    first_host, second_host = object(), object()
                    first = create(Service, lambda: first_target, first_host)
                    second = create(Service, lambda: second_target, second_host)
                    return (first is not second and type(first) is type(second)
                        and first.name == "first" and second.name == "second"
                        and object.__getattribute__(first, "__micronaut_value_coercible_host__") is first_host
                        and object.__getattribute__(second, "__micronaut_value_coercible_host__") is second_host)
                check
                """);
            assertTrue(check.execute(PythonContextRuntime.helper(context, "__micronaut_create_scoped_proxy")).asBoolean(),
                "two scoped proxies of a class with an instance-caching __new__ were one");
        }
    }

    /**
     * A {@code __new__} a class decorator assigns once the class is created is a plain function, not a staticmethod:
     * one that keeps one instance per class does not make two scoped proxies one, nor rebind the first.
     */
    @Test
    void aDecoratorAssignedNewThatCachesInstancesDoesNotShareScopedProxies() {
        try (Context context = Context.newBuilder(PYTHON).allowAllAccess(true).build()) {
            Value check = context.eval(PYTHON, """
                def one_per_class(cls):
                    instances = {}
                    def __new__(klass, *args, **kwargs):
                        if klass not in instances:
                            instances[klass] = object.__new__(klass)
                        return instances[klass]
                    cls.__new__ = __new__
                    return cls
                @one_per_class
                class Service:
                    def __init__(self, name="default"):
                        self.name = name
                def check(create):
                    first_target, second_target = object.__new__(Service), object.__new__(Service)
                    first_target.name, second_target.name = "first", "second"
                    first_host, second_host = object(), object()
                    first = create(Service, lambda: first_target, first_host)
                    second = create(Service, lambda: second_target, second_host)
                    return (Service() is Service() and first is not second and type(first) is type(second)
                        and first.name == "first" and second.name == "second"
                        and object.__getattribute__(first, "__micronaut_value_coercible_host__") is first_host
                        and object.__getattribute__(second, "__micronaut_value_coercible_host__") is second_host)
                check
                """);
            assertTrue(check.execute(PythonContextRuntime.helper(context, "__micronaut_create_scoped_proxy")).asBoolean(),
                "two scoped proxies of a class with a decorator-assigned instance-caching __new__ were one");
        }
    }

    /**
     * A built-in allocator that needs arguments, as {@code functools.partial} does, is left to the {@code __new__} of
     * the bean class that supplies them: the scoped proxy of such a class is still created.
     */
    @Test
    void aScopedProxyOfAPartialWhoseNewSuppliesTheCallableIsCreated() {
        try (Context context = Context.newBuilder(PYTHON).allowAllAccess(true).build()) {
            Value check = context.eval(PYTHON, """
                import functools
                def greet():
                    return "hello"
                class Service(functools.partial):
                    def __new__(cls, *args, **kwargs):
                        return super().__new__(cls, greet)
                def check(create):
                    first_target, second_target = Service(), Service()
                    first_target.name, second_target.name = "first", "second"
                    first_host, second_host = object(), object()
                    first = create(Service, lambda: first_target, first_host)
                    second = create(Service, lambda: second_target, second_host)
                    return (first is not second and isinstance(first, Service) and isinstance(second, Service)
                        and first.name == "first" and second.name == "second" and first.func is greet
                        and object.__getattribute__(first, "__micronaut_value_coercible_host__") is first_host
                        and object.__getattribute__(second, "__micronaut_value_coercible_host__") is second_host)
                check
                """);
            assertTrue(check.execute(PythonContextRuntime.helper(context, "__micronaut_create_scoped_proxy")).asBoolean(),
                "the scoped proxy of a functools.partial subclass was not created as the class's __new__ allows");
        }
    }

    /**
     * A {@code functools.partial} subclass whose {@code __new__} keeps one instance per class: each scoped proxy is
     * constructed by it on a class of its own, so the second proxy does not take over the first.
     */
    @Test
    void aPartialWhoseNewCachesOneInstancePerClassDoesNotShareScopedProxies() {
        try (Context context = Context.newBuilder(PYTHON).allowAllAccess(true).build()) {
            Value check = context.eval(PYTHON, """
                import functools
                import types
                def greet():
                    return "hello"
                class Service(functools.partial):
                    _instances = {}
                    def __new__(cls, *args, **kwargs):
                        if cls not in Service._instances:
                            Service._instances[cls] = super().__new__(cls, greet)
                        return Service._instances[cls]
                def check(create):
                    # Service() is one instance: the targets are beans of their own
                    first_target = types.SimpleNamespace(name="first")
                    second_target = types.SimpleNamespace(name="second")
                    first_host, second_host = object(), object()
                    first = create(Service, lambda: first_target, first_host)
                    second = create(Service, lambda: second_target, second_host)
                    return (first is not second and isinstance(first, Service) and isinstance(second, Service)
                        and first.name == "first" and second.name == "second"
                        and object.__getattribute__(first, "__micronaut_value_coercible_host__") is first_host
                        and object.__getattribute__(second, "__micronaut_value_coercible_host__") is second_host)
                check
                """);
            assertTrue(check.execute(PythonContextRuntime.helper(context, "__micronaut_create_scoped_proxy")).asBoolean(),
                "the second scoped proxy of a partial subclass caching per class took over the first");
        }
    }

    /**
     * The proxy class a proxy constructed by the bean's {@code __new__} gets of its own is made by a class statement
     * alone: a metaclass whose {@code __setattr__} refuses every assignment does not prevent the proxy.
     */
    @Test
    void aPartialWithAReadOnlyMetaclassIsProxied() {
        try (Context context = Context.newBuilder(PYTHON).allowAllAccess(true).build()) {
            Value check = context.eval(PYTHON, """
                import functools
                import types
                def greet():
                    return "hello"
                class ReadOnly(type):
                    def __setattr__(cls, name, value):
                        raise TypeError(f"{cls.__name__} is read-only")
                class Service(functools.partial, metaclass=ReadOnly):
                    def __new__(cls, *args, **kwargs):
                        return super().__new__(cls, greet)
                def check(create):
                    first_target = types.SimpleNamespace(name="first")
                    second_target = types.SimpleNamespace(name="second")
                    first_host, second_host = object(), object()
                    first = create(Service, lambda: first_target, first_host)
                    second = create(Service, lambda: second_target, second_host)
                    return (first is not second and isinstance(first, Service) and isinstance(second, Service)
                        and first() == "hello" and first.name == "first" and second.name == "second"
                        and object.__getattribute__(first, "__micronaut_value_coercible_host__") is first_host
                        and object.__getattribute__(second, "__micronaut_value_coercible_host__") is second_host)
                check
                """);
            assertTrue(check.execute(PythonContextRuntime.helper(context, "__micronaut_create_scoped_proxy")).asBoolean(),
                "no scoped proxy was created for a partial subclass whose metaclass is read-only");
        }
    }

    /**
     * The value an immutable built-in base takes in {@code __new__} is the one the bean's {@code __new__} supplies: a
     * scoped proxy of an {@code int} subclass whose {@code __new__} supplies 42 computes with 42, not with the zero
     * {@code int.__new__} gives without arguments, and each proxy keeps its own target and host reference.
     */
    @Test
    void aScopedProxyOfAnIntSubclassKeepsTheValueItsNewSupplies() {
        try (Context context = Context.newBuilder(PYTHON).allowAllAccess(true).build()) {
            Value check = context.eval(PYTHON, """
                class Answer(int):
                    def __new__(cls, *args, **kwargs):
                        return super().__new__(cls, 42)
                    def __init__(self, name="default"):
                        self.name = name
                def check(create):
                    first_target, second_target = Answer("first"), Answer("second")
                    first_host, second_host = object(), object()
                    first = create(Answer, lambda: first_target, first_host)
                    second = create(Answer, lambda: second_target, second_host)
                    return (first is not second and isinstance(first, Answer) and isinstance(second, Answer)
                        and first + 1 == 43 and second + 1 == 43
                        and first.name == "first" and second.name == "second"
                        and object.__getattribute__(first, "__micronaut_value_coercible_host__") is first_host
                        and object.__getattribute__(second, "__micronaut_value_coercible_host__") is second_host)
                check
                """);
            assertTrue(check.execute(PythonContextRuntime.helper(context, "__micronaut_create_scoped_proxy")).asBoolean(),
                "the scoped proxy of an int subclass lost the value its __new__ supplies, or two proxies were one");
        }
    }

    /**
     * A mixin declaring {@code __new__ = object.__new__} ahead of a built-in base makes object's allocator refuse the
     * proxy class: the proxy is then constructed by the bean's {@code __new__} on a proxy class of its own, so a
     * {@code __new__} keeping one instance per class does not hand the second proxy the first, nor rebind it.
     */
    @Test
    void anIntWithAnObjectNewMixinWhoseNewCachesPerClassDoesNotShareScopedProxies() {
        try (Context context = Context.newBuilder(PYTHON).allowAllAccess(true).build()) {
            Value check = context.eval(PYTHON, """
                import types
                class PlainNew:
                    __new__ = object.__new__
                class Answer(PlainNew, int):
                    _instances = {}
                    def __new__(cls, *args, **kwargs):
                        if cls not in Answer._instances:
                            Answer._instances[cls] = int.__new__(cls, 42)
                        return Answer._instances[cls]
                def check(create):
                    # Answer() is one instance: the targets are beans of their own
                    first_target = types.SimpleNamespace(name="first")
                    second_target = types.SimpleNamespace(name="second")
                    first_host, second_host = object(), object()
                    first = create(Answer, lambda: first_target, first_host)
                    second = create(Answer, lambda: second_target, second_host)
                    return (first is not second and isinstance(first, Answer) and isinstance(second, Answer)
                        and first + 1 == 43 and first.name == "first" and second.name == "second"
                        and object.__getattribute__(first, "__micronaut_value_coercible_host__") is first_host
                        and object.__getattribute__(second, "__micronaut_value_coercible_host__") is second_host)
                check
                """);
            assertTrue(check.execute(PythonContextRuntime.helper(context, "__micronaut_create_scoped_proxy")).asBoolean(),
                "the second scoped proxy of an int with an object.__new__ mixin took over the first");
        }
    }

    /**
     * Creating a scoped proxy that object's allocator refuses makes one proxy class, not a shared one and then one of
     * its own: a bean class whose {@code __init_subclass__} rejects a second subclass of the same name is proxied, and
     * the refused class is not cached as the shared proxy class.
     */
    @Test
    void anIntWithAnObjectNewMixinRegisteringSubclassesByNameSeesOneProxyClass() {
        try (Context context = Context.newBuilder(PYTHON).allowAllAccess(true).build()) {
            Value check = context.eval(PYTHON, """
                import types
                class PlainNew:
                    __new__ = object.__new__
                class Answer(PlainNew, int):
                    registered = []
                    def __init_subclass__(cls, **kwargs):
                        super().__init_subclass__(**kwargs)
                        if cls.__name__ in Answer.registered:
                            raise TypeError(f"a subclass named {cls.__name__} is registered already")
                        Answer.registered.append(cls.__name__)
                    def __new__(cls, *args, **kwargs):
                        return int.__new__(cls, 42)
                def check(create):
                    target = types.SimpleNamespace(name="first")
                    host = object()
                    proxy = create(Answer, lambda: target, host)
                    return (len(Answer.registered) == 1 and isinstance(proxy, Answer) and proxy + 1 == 43
                        and proxy.name == "first"
                        and object.__getattribute__(proxy, "__micronaut_value_coercible_host__") is host)
                check
                """);
            assertTrue(check.execute(PythonContextRuntime.helper(context, "__micronaut_create_scoped_proxy")).asBoolean(),
                "the scoped proxy of an int with an object.__new__ mixin registered other than one subclass");
        }
    }

    /**
     * The proxy of a bean constructed by its own {@code __new__} is of one new subclass of the bean class: a bean class
     * whose {@code __init_subclass__} registers its subclasses by name, refusing a name it has, sees that one subclass.
     */
    @Test
    void aScopedProxyOfABeanRegisteringItsSubclassesByNameDefinesOneSubclass() {
        try (Context context = Context.newBuilder(PYTHON).allowAllAccess(true).build()) {
            Value check = context.eval(PYTHON, """
                registered = []
                class Answer(int):
                    def __init_subclass__(cls, **kwargs):
                        super().__init_subclass__(**kwargs)
                        if cls.__name__ in registered:
                            raise TypeError("a subclass named " + cls.__name__ + " is registered already")
                        registered.append(cls.__name__)
                    def __new__(cls, *args, **kwargs):
                        return super().__new__(cls, 42)
                    def __init__(self, name="default"):
                        self.name = name
                def check(create):
                    target, host = Answer("first"), object()
                    proxy = create(Answer, lambda: target, host)
                    return (len(registered) == 1 and isinstance(proxy, Answer) and proxy + 1 == 43
                        and proxy.name == "first"
                        and object.__getattribute__(proxy, "__micronaut_value_coercible_host__") is host)
                check
                """);
            assertTrue(check.execute(PythonContextRuntime.helper(context, "__micronaut_create_scoped_proxy")).asBoolean(),
                "the scoped proxy of a bean registering its subclasses by name defined more than one subclass");
        }
    }

    /**
     * Creating a scoped proxy reads the MRO and the class dictionaries the way type does: a metaclass that declares
     * {@code __mro__} or {@code __dict__} and raises on either does not prevent a proxy of a bean allocated as usual.
     */
    @Test
    void aMetaclassWithARaisingMroDoesNotPreventAScopedProxy() {
        try (Context context = Context.newBuilder(PYTHON).allowAllAccess(true).build()) {
            Value check = context.eval(PYTHON, """
                class Opaque(type):
                    @property
                    def __mro__(cls):
                        raise RuntimeError("no MRO")
                    @property
                    def __dict__(cls):
                        raise RuntimeError("no class dictionary")
                class Service(metaclass=Opaque):
                    def __init__(self, name="default"):
                        self.name = name
                def check(create):
                    first_target, second_target = Service("first"), Service("second")
                    first_host, second_host = object(), object()
                    first = create(Service, lambda: first_target, first_host)
                    second = create(Service, lambda: second_target, second_host)
                    return (first is not second and type(first) is type(second) and isinstance(first, Service)
                        and first.name == "first" and second.name == "second"
                        and object.__getattribute__(first, "__micronaut_value_coercible_host__") is first_host
                        and object.__getattribute__(second, "__micronaut_value_coercible_host__") is second_host)
                check
                """);
            assertTrue(check.execute(PythonContextRuntime.helper(context, "__micronaut_create_scoped_proxy")).asBoolean(),
                "no scoped proxy was created for a class whose metaclass raises on __mro__ and __dict__");
        }
    }

    /**
     * The proxy class of a bean class lives as long as something holds it, a proxy for one: once the last proxy is
     * released, the bean class it was derived from can be collected. The proxies are only created, not used: a member
     * lookup leaves the class it saw in GraalPy's inline caches for a while, which a plain Python call does too.
     */
    @Test
    void aBeanClassIsCollectedOnceItsLastScopedProxyIsReleased() {
        try (Context context = Context.newBuilder(PYTHON).allowAllAccess(true).build()) {
            Value check = context.eval(PYTHON, """
                import gc
                import weakref
                def proxied(create):
                    class Temporary:
                        def value(self):
                            return 42
                    proxy = create(Temporary, lambda: Temporary())
                    assert type(create(Temporary, lambda: Temporary())) is type(proxy)
                    assert type(proxy).__bases__[0] is Temporary
                    return weakref.ref(Temporary), weakref.ref(type(proxy))
                def check(create):
                    temporary, proxy_class = proxied(create)
                    for _ in range(20):
                        if temporary() is None and proxy_class() is None:
                            return True
                        gc.collect()
                    return False
                check
                """);
            assertTrue(check.execute(PythonContextRuntime.helper(context, "__micronaut_create_scoped_proxy")).asBoolean(),
                "the bean class and its proxy class were kept after the last proxy was released");
        }
    }

    /**
     * The async member wrapper forwards every member of its target: a target's members named like the wrapper's
     * own state or adapter ({@code _adapt}, {@code _target}, ...) are the target's.
     */
    @Test
    void anAsyncMemberForwardsTargetMembersNamedLikeItsOwn() {
        try (Context context = Context.newBuilder(PYTHON).allowAllAccess(true).build()) {
            Value target = context.eval(PYTHON, """
                class Target:
                    _target = "target"
                    _adapter = "adapter"
                    _context = "context"
                    def _adapt(self, value):
                        return f"bean {value}"
                Target()
                """);
            Value member = PythonContextRuntime.helper(context, "__micronaut_async_member_value")
                .execute(target, new EchoAdapter(), "context");
            assertEquals("adapted(bean 5)", member.invokeMember("_adapt", 5).asString());
            assertEquals("adapted(target)", member.getMember("_target").asString());
            assertEquals("adapted(adapter)", member.getMember("_adapter").asString());
            assertEquals("adapted(context)", member.getMember("_context").asString());
        }
    }

    /**
     * A member's value is adapted unless it is awaitable already or an asyncio future, which is what asyncio.isfuture
     * says of it whether or not asyncio is loaded: a value advertising the marker with no {@code __await__} shows that.
     */
    @Test
    void anAsyncioFutureIsLeftAloneWithOrWithoutAsyncioLoaded() {
        try (Context context = Context.newBuilder(PYTHON).allowAllAccess(true).build()) {
            Value target = context.eval(PYTHON, """
                class FutureLike:
                    _asyncio_future_blocking = False
                class NotAFuture:
                    _asyncio_future_blocking = None
                class Target:
                    def future(self):
                        return FutureLike()
                    def not_a_future(self):
                        return NotAFuture()
                    def plain(self):
                        return 1
                Target()
                """);
            Value member = PythonContextRuntime.helper(context, "__micronaut_async_member_value")
                .execute(target, new MarkingAdapter(), "context");
            for (int i = 0; i < 2; i++) {
                assertEquals("adapted", member.invokeMember("plain").asString());
                assertEquals("adapted", member.invokeMember("not_a_future").asString());
                assertEquals("FutureLike", member.invokeMember("future").getMetaObject().getMetaSimpleName());
                context.eval(PYTHON, "import asyncio");
            }
        }
    }

    @Test
    void preparedIntroductionsPreserveCoroutineIdentityAcrossContexts() {
        for (int i = 0; i < 2; i++) {
            try (Context context = Context.newBuilder(PYTHON).allowAllAccess(true).build()) {
                Value classes = context.eval(PYTHON, """
                    from abc import ABC, abstractmethod
                    import inspect
                    class Base(ABC):
                        @abstractmethod
                        async def one(self): ...
                        @abstractmethod
                        def synchronous(self): ...
                    class Sub(Base):
                        @abstractmethod
                        async def two(self): ...
                    (Base, Sub, inspect.iscoroutinefunction)
                    """);
                Value prepare = PythonContextRuntime.helper(context, "__micronaut_prepare_introduction");
                Value isCoroutine = classes.getArrayElement(2);
                for (int j = 0; j < 2; j++) {
                    Value type = classes.getArrayElement(j);
                    prepare.execute(type);
                    assertTrue(type.canInstantiate());
                    assertTrue(isCoroutine.execute(type.getMember("one")).asBoolean());
                    assertFalse(isCoroutine.execute(type.getMember("synchronous")).asBoolean());
                    if (j == 1) {
                        assertTrue(isCoroutine.execute(type.getMember("two")).asBoolean());
                    }
                    Value one = type.getMember("one");
                    prepare.execute(type);
                    assertEquals(one, type.getMember("one"), "repeated preparation replaces no methods");
                }
            }
        }
    }

    @Test
    void anAbstractSubclassOfAPreparedIntroductionIsPreparedOnItsOwn() {
        try (Context context = Context.newBuilder(PYTHON).allowAllAccess(true).build()) {
            Value classes = context.eval(PYTHON, """
                from abc import ABC, abstractmethod
                class Base(ABC):
                    @abstractmethod
                    def one(self): ...
                class Sub(Base):
                    @abstractmethod
                    def two(self): ...
                (Base, Sub)
                """);
            Value prepare = PythonContextRuntime.helper(context, "__micronaut_prepare_introduction");
            prepare.execute(classes.getArrayElement(0));
            // the marker set on Base must not make Sub, which adds an abstract method, look prepared
            Value sub = prepare.execute(classes.getArrayElement(1));
            assertTrue(sub.canInstantiate(), "the subclass stayed abstract");
            assertEquals(0, sub.getMember("__abstractmethods__").invokeMember("__len__").asInt());
        }
    }

    @Test
    void everyHelperIsResolvedFromTheModuleAndCachedPerContext() {
        try (Context context = Context.newBuilder(PYTHON).allowAllAccess(true).build()) {
            PythonContextRegistry.registerContext(context);
            try {
                for (String helper : HELPERS) {
                    Value function = PythonContextRuntime.helper(context, helper);
                    assertTrue(function.canExecute(), helper);
                    assertSame(function, PythonContextRuntime.helper(context, helper), helper + " is cached");
                }
                Value instance = PythonContextRuntime.helper(context, "__micronaut_new_uninitialized_instance")
                    .execute(context.eval(PYTHON, "class Book:\n    def __init__(self):\n        raise AssertionError('init must not run')\nBook"));
                assertEquals("Book", instance.getMetaObject().getMetaSimpleName());
            } finally {
                PythonContextRegistry.unregisterContext(context);
            }
        }
    }

    /**
     * Threads resolve their first helper while another thread is loading the module, in a context
     * whose virtual file system does not carry it (lifecycle callbacks instantiating Python beans on
     * a pool): every one of them waits for the classpath fallback to complete the module, which is
     * loaded once, and none observes it half-built.
     */
    @Test
    void concurrentFirstHelperResolutionsSeeTheCompleteModule() throws Exception {
        int threads = 8;
        try (Context context = Context.newBuilder(PYTHON).allowAllAccess(true).build()) {
            PythonContextRegistry.registerContext(context);
            try {
                assertFalse(context.eval(PYTHON, "import sys; 'micronaut_runtime' in sys.modules").asBoolean());
                List<Future<Value>> resolved = new ArrayList<>();
                try (ExecutorService executor = Executors.newFixedThreadPool(threads)) {
                    for (int i = 0; i < threads; i++) {
                        // the first import of the module and its standard library modules is slow; the threads arrive during it
                        long delay = i * 100L;
                        String helper = i % 2 == 0 ? "__micronaut_import_module" : HELPERS.get(i % HELPERS.size());
                        resolved.add(executor.submit(() -> {
                            LockSupport.parkNanos(TimeUnit.MILLISECONDS.toNanos(delay));
                            return PythonContextRuntime.helper(context, helper);
                        }));
                    }
                    for (Future<Value> future : resolved) {
                        assertTrue(future.get().canExecute());
                    }
                }
                Value module = context.eval(PYTHON, "import micronaut_runtime; micronaut_runtime");
                for (String helper : HELPERS) {
                    assertTrue(module.hasMember(helper), helper);
                    assertSame(PythonContextRuntime.helper(context, helper), PythonContextRuntime.helper(context, helper), helper + " is cached");
                }
                // every helper defined by the module (some alias stdlib functions) belongs to the one
                // module object, not to a copy loaded by a racing thread
                Value moduleCount = context.eval(PYTHON, """
                    lambda *functions: len({id(f.__globals__) for f in functions if f.__globals__.get('__name__') == 'micronaut_runtime'})""");
                List<Value> helpers = new ArrayList<>();
                for (Future<Value> future : resolved) {
                    helpers.add(future.get());
                }
                assertEquals(1, moduleCount.execute(helpers.toArray()).asInt());
            } finally {
                PythonContextRegistry.unregisterContext(context);
            }
        }
    }

    /**
     * Stands for the Java adapter of a bridged member: marks what it was asked to adapt.
     */
    public static final class MarkingAdapter {
        public String adaptAwaitable(Object context, Value value, Object reactiveContext) {
            return "adapted";
        }
    }

    /**
     * Stands for the Java adapter of a bridged member: shows what it was asked to adapt.
     */
    public static final class EchoAdapter {
        public String adaptAwaitable(Object context, Value value, Object reactiveContext) {
            return "adapted(" + (value.isString() ? value.asString() : value.toString()) + ")";
        }
    }
}
