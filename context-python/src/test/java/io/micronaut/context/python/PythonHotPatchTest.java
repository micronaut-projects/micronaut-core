package io.micronaut.context.python;

import io.micronaut.context.reload.InPlaceResourceReloader;
import org.graalvm.polyglot.Context;
import org.graalvm.polyglot.Value;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Set;

import static io.micronaut.context.python.PythonContextRuntime.PYTHON;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The merge rules of {@code __micronaut_hot_patch}: an edited module is patched into the objects that
 * already exist, which the generated classes and the runtime's caches hold, and what cannot be patched
 * is refused with the module left as it was.
 */
final class PythonHotPatchTest {

    private static final String HARNESS = """
        import importlib.machinery
        import importlib.util
        import sys
        import types

        _SOURCES = {}

        class _FakeLoader:
            def get_data(self, path):
                try:
                    return _SOURCES[path]
                except KeyError:
                    raise OSError(path)

        def _path(name):
            return '/graalpy_vfs/src/' + name.replace('.', '/') + '.py'

        def define(name, source):
            path = _path(name)
            _SOURCES[path] = source.encode()
            module = types.ModuleType(name)
            module.__file__ = path
            loader = _FakeLoader()
            module.__loader__ = loader
            module.__spec__ = importlib.machinery.ModuleSpec(name, loader, origin=path)
            sys.modules[name] = module
            exec(compile(source, path, 'exec'), module.__dict__)
            return module

        def edit(name, source):
            _SOURCES[_path(name)] = source.encode()

        def bytecode(name, compiled_source, checked_source):
            import marshal
            header = importlib.util.MAGIC_NUMBER + (3).to_bytes(4, 'little') + importlib.util.source_hash(checked_source.encode())
            _SOURCES[importlib.util.cache_from_source(_path(name))] = header + marshal.dumps(compile(compiled_source, _path(name), 'exec'))
        """;

    private Context context;
    private Value patch;

    @BeforeEach
    void setUp() {
        context = Context.newBuilder(PYTHON).allowAllAccess(true).build();
        PythonContextRegistry.registerContext(context);
        context.eval(PYTHON, HARNESS);
        patch = PythonContextRuntime.helper(context, "__micronaut_hot_patch");
    }

    @AfterEach
    void tearDown() {
        PythonContextRegistry.unregisterContext(context);
        context.close();
    }

    private Value hotPatch(String... paths) {
        Value result = patch.execute((Object) paths);
        assertTrue(result.getArrayElement(1).isNull(), () -> "refused: " + result.getArrayElement(1));
        return result.getArrayElement(0);
    }

    private void run(String python) {
        context.eval(PYTHON, python);
    }

    @Test
    void theReloaderOfTheInstalledRuntimePatchesItsContexts() throws Exception {
        run("""
            m = define('hot.reused', '''
            def answer():
                return 1
            ''')
            captured = m.answer
            """);
        run("""
            edit('hot.reused', '''
            def answer():
                return 2
            ''')
            """);
        InPlaceResourceReloader reloader = PythonContextRuntime.inPlaceReloader();
        String module = GraalPyContextFactory.APPLICATION_SRC_PATH + "hot/reused.py";
        assertTrue(reloader.canReload(Set.of(module), Set.of()));
        assertFalse(reloader.canReload(Set.of(GraalPyContextFactory.APPLICATION_SRC_PATH + "hot/__init__.py"), Set.of()));
        assertFalse(reloader.canReload(Set.of(module), Set.of(GraalPyContextFactory.APPLICATION_SRC_PATH + "hot/gone.py")));
        // the runtime installed when it reloads, as a test runner's reused context
        PythonApplicationRuntime runtime = PythonContextRuntime.setContext(context, getClass().getClassLoader());
        try {
            assertEquals(1, reloader.reload(Set.of(module)).count());
        } finally {
            PythonApplicationRuntime.uninstall(runtime);
        }
        run("""
            assert m.answer is captured
            assert captured() == 2, captured()
            """);
    }

    @Test
    void aFunctionKeepsItsIdentityAndRunsTheNewBody() {
        run("""
            m = define('hot.funcs', '''
            def greet(name='world'):
                return 'hello ' + name
            ''')
            captured = m.greet
            """);
        run("""
            edit('hot.funcs', '''
            def greet(name='there'):
                \"\"\"Greets.\"\"\"
                return 'hi ' + name
            ''')
            """);
        Value patched = hotPatch("hot/funcs.py");
        assertEquals(List.of("hot.funcs"), patched.as(List.class));
        run("""
            assert m.greet is captured
            assert captured() == 'hi there', captured()
            assert captured.__doc__ == 'Greets.'
            """);
    }

    @Test
    void aPatchedFunctionIsNamedAfterTheSourceFileOfTheModule(@TempDir Path sources) throws IOException {
        String source = """
            def greet():
                return 'hi'
            """;
        Path file = sources.resolve("hot").resolve("named.py");
        Files.createDirectories(file.getParent());
        Files.writeString(file, source);
        PythonContextRuntime.helper(context, "_micronaut_install_source_roots").execute("/graalpy_vfs/src", sources.toString());
        run("""
            m = define('hot.named', '''
            def greet():
                return 'hello'
            ''')
            captured = m.greet
            edit('hot.named', '''%s''')
            """.formatted(source));

        hotPatch("hot/named.py");
        assertEquals(file.toString(), context.eval(PYTHON, "captured.__code__.co_filename").asString());
        assertEquals("hi", context.eval(PYTHON, "captured()").asString());
    }

    @Test
    void aClassKeepsItsIdentityAndItsInstancesAndMembersSeeTheNewCode() {
        run("""
            m = define('hot.classes', '''
            class Base:
                def kind(self):
                    return 'base'

            class Book(Base):
                shelf = 'a'

                def __init__(self, title):
                    self.title = title

                def describe(self):
                    return 'book ' + self.title

                @staticmethod
                def tag():
                    return 'old'

                @classmethod
                def make(cls):
                    return cls('made')

                @property
                def upper(self):
                    return self.title.upper()

                def removed(self):
                    return 'gone'

                def __len__(self):
                    return 1

                class Nested:
                    def value(self):
                        return 1

            def gone():
                return 1

            default_book = Book('default')
            ''')
            Book = m.Book
            book = Book('dune')
            describe = Book.describe
            Book.__micronaut_introduction__ = True
            def java_default(self):
                return 'java'
            java_default.__module__ = 'micronaut_runtime'
            Book.from_java = java_default
            """);
        run("""
            edit('hot.classes', '''
            class Base:
                def kind(self):
                    return 'base!'

            class Book(Base):
                shelf = 'b'

                def __init__(self, title):
                    self.title = title

                def describe(self):
                    return 'BOOK ' + self.title + ' ' + self.added()

                def added(self):
                    return 'added ' + super().kind()

                @staticmethod
                def tag():
                    return 'new'

                @classmethod
                def make(cls):
                    return cls('made again')

                @property
                def upper(self):
                    return self.title.upper() + '!'

                class Nested:
                    def value(self):
                        return 2

            default_book = Book('other default')
            ''')
            """);
        hotPatch("hot/classes.py");
        run("""
            assert m.Book is Book
            assert Book.describe is describe
            assert book.describe() == 'BOOK dune added base!', book.describe()
            assert Book.tag() == 'new'
            assert Book.make().title == 'made again'
            assert book.upper == 'DUNE!'
            assert Book.shelf == 'b'
            assert not hasattr(Book, 'removed')
            assert not hasattr(Book, '__len__')
            assert not hasattr(m, 'gone')
            assert Book.Nested().value() == 2
            assert Book.__micronaut_introduction__
            assert book.from_java() == 'java'
            assert type(m.default_book) is Book and m.default_book.title == 'other default'
            """);
    }

    @Test
    void injectedGlobalsKeepTheirValuesAndOtherGlobalsAreRebound() {
        run("""
            m = define('hot.globals', '''
            from typing import Annotated
            service: Annotated[object, 'Inject'] = None
            limit = 1

            def use():
                return (service, limit)
            ''')
            m.service = 'injected'
            """);
        run("""
            edit('hot.globals', '''
            from typing import Annotated
            service: Annotated[object, 'Inject'] = None
            limit = 2

            def use():
                return (service, limit, 'new')
            ''')
            """);
        hotPatch("hot/globals.py");
        run("assert m.use() == ('injected', 2, 'new'), m.use()");
    }

    @Test
    void slotsAndDefaultsKeepPointingAtTheOldClasses() {
        run("""
            m = define('hot.slots', '''
            class Point:
                __slots__ = ('x',)

                def __init__(self, x):
                    self.x = x

                def show(self):
                    return 'p' + str(self.x)

            class Line:
                start: Point

            first: Point = Point(5)

            def origin(point: Point = Point(0), kind=Point):
                return (point, kind)
            ''')
            point = m.Point(1)
            """);
        run("""
            edit('hot.slots', '''
            class Point:
                __slots__ = ('x',)

                def __init__(self, x):
                    self.x = x

                def show(self):
                    return 'P' + str(self.x)

            class Line:
                start: Point

            first: Point = Point(5)

            def origin(point: Point = Point(0), kind=Point):
                return (point, kind)
            ''')
            """);
        hotPatch("hot/slots.py");
        run("""
            assert point.x == 1 and point.show() == 'P1', point.show()
            default, kind = m.origin()
            assert kind is m.Point and type(default) is m.Point and default.x == 0
            assert m.origin.__annotations__['point'] is m.Point
            assert m.Line.__annotations__['start'] is m.Point
            assert m.__annotations__['first'] is m.Point and type(m.first) is m.Point
            """);
    }

    @Test
    void decoratorAttributesNestedAnnotationsAndImportedValuesFollowTheEdit() {
        run("""
            m = define('hot.meta', '''
            def tagged(function):
                function.tag = 'old'
                return function

            class Item:
                pass

            LIMIT = [1]

            @tagged
            def handle(items: list[Item]) -> Item | None:
                return None
            ''')
            Item = m.Item
            other = define('hot.importer', '''
            from hot.meta import LIMIT
            ''')
            """);
        run("""
            edit('hot.meta', '''
            def tagged(function):
                function.tag = 'old'
                return function

            class Item:
                pass

            LIMIT = [2]

            def handle(items: list[Item]) -> Item | None:
                return items
            ''')
            """);
        // the value another module imported changed: only a restart gives it the new one
        assertRefused("hot/meta.py", "imported 'LIMIT'");
        run("""
            del other.LIMIT
            """);
        hotPatch("hot/meta.py");
        run("""
            assert not hasattr(m.handle, 'tag')
            annotations = m.handle.__annotations__
            assert annotations['items'].__args__[0] is Item, annotations
            assert Item in annotations['return'].__args__, annotations
            """);
    }

    @Test
    void aValueImportedUnderAnyNameRefusesAChangeOfItAndAnUnchangedScalarStands() {
        run("""
            flags = define('hot.flags', '''
            ENABLED = True
            LIMIT = 1000
            NAMES = ['a']

            def describe():
                return 'old'
            ''')
            consumer = define('hot.consumer', '''
            from hot.flags import ENABLED
            from hot.flags import LIMIT as limit

            class Settings:
                class Nested:
                    from hot.flags import NAMES

            def current_limit():
                from hot.flags import LIMIT
                return LIMIT
            ''')
            unrelated = define('hot.unrelated', '''
            DEBUG = True
            ''')
            debug = define('hot.debug', '''
            DEBUG = True
            ''')
            """);
        // a bool and an aliased int, imported by value, cannot follow the edit: the patch is refused for a restart
        run("""
            edit('hot.flags', '''
            ENABLED = False
            LIMIT = 1000
            NAMES = ['a']

            def describe():
                return 'old'
            ''')
            """);
        assertRefused("hot/flags.py", "imported 'ENABLED'");
        run("""
            edit('hot.flags', '''
            ENABLED = True
            LIMIT = 2000
            NAMES = ['a']

            def describe():
                return 'old'
            ''')
            """);
        assertRefused("hot/flags.py", "imported 'LIMIT'");
        // a list a class body imported, computed again: the class would keep the old one
        run("""
            edit('hot.flags', '''
            ENABLED = True
            LIMIT = 1000
            NAMES = ['b']

            def describe():
                return 'old'
            ''')
            """);
        assertRefused("hot/flags.py", "hot.consumer.Settings.Nested imported 'NAMES'");
        run("""
            del consumer.Settings.Nested.NAMES
            assert flags.ENABLED is True and flags.LIMIT == 1000
            edit('hot.flags', '''
            ENABLED = True
            LIMIT = 1000
            NAMES = ['a']

            def describe():
                return 'new'
            ''')
            """);
        // a body edit with the imported scalars unchanged: what the importers hold stands
        hotPatch("hot/flags.py");
        run("""
            assert flags.describe() == 'new'
            assert flags.LIMIT is consumer.limit
            assert consumer.limit == 1000 and consumer.current_limit() == 1000
            """);
        // a value another application module holds under the same name without importing it does not refuse
        run("""
            edit('hot.debug', '''
            DEBUG = False
            ''')
            """);
        hotPatch("hot/debug.py");
        run("""
            assert debug.DEBUG is False and unrelated.DEBUG is True
            """);
    }

    @Test
    void aWrappedFunctionIsPatchedThroughItsDecorator() {
        run("""
            m = define('hot.wrapped', '''
            import functools

            def logged(function):
                @functools.wraps(function)
                def wrapper(*args):
                    return 'logged ' + function(*args)
                return wrapper

            @logged
            def work():
                return 'old'
            ''')
            wrapper = m.work
            inner = m.work.__wrapped__
            """);
        run("""
            edit('hot.wrapped', '''
            import functools

            def logged(function):
                @functools.wraps(function)
                def wrapper(*args):
                    return 'logged ' + function(*args)
                return wrapper

            @logged
            def work():
                return 'new'
            ''')
            """);
        hotPatch("hot/wrapped.py");
        run("""
            assert m.work is wrapper and m.work.__wrapped__ is inner
            assert wrapper() == 'logged new', wrapper()
            """);
    }

    @Test
    void theCheckedBytecodeOfAModuleIsPreferredToItsSource() {
        run("""
            m = define('hot.transformed', '''
            def value():
                return 'source'
            ''')
            source = '''
            def value():
                return 'source again'
            '''
            edit('hot.transformed', source)
            bytecode('hot.transformed', '''
            def value():
                return 'transformed'
            ''', source)
            """);
        hotPatch("hot/__pycache__/transformed." + implementationTag() + ".pyc");
        run("assert m.value() == 'transformed', m.value()");
    }

    @Test
    void bytecodeOfAnotherVersionOfTheSourceIsRefused() {
        run("""
            m = define('hot.stale', '''
            def value():
                return 'old'
            ''')
            edit('hot.stale', '''
            def value():
                return 'new'
            ''')
            bytecode('hot.stale', 'def value():\\n    return 1\\n', 'something else')
            """);
        assertRefused("hot/stale.py", "another version of the source");
        run("assert m.value() == 'old'");
    }

    @Test
    void structuralChangesAreRefusedAndTheModuleIsLeftAsItWas() {
        run("""
            m = define('hot.refused', '''
            class A:
                pass

            class B:
                pass

            class Thing(A):
                def run(self):
                    return 'old'

            def helper():
                return 'old'

            def items():
                return [1]
            ''')
            Thing = m.Thing
            """);
        // the bases changed
        run("""
            edit('hot.refused', '''
            class A:
                pass

            class B:
                pass

            class Thing(B):
                def run(self):
                    return 'new'

            def helper():
                return 'new'

            def items():
                return [1]
            ''')
            """);
        assertRefused("hot/refused.py", "bases");
        run("assert m.Thing is Thing and Thing().run() == 'old' and m.helper() == 'old'");
        // a function became a class
        run("""
            edit('hot.refused', '''
            class A:
                pass

            class B:
                pass

            class Thing(A):
                def run(self):
                    return 'new'

            class helper:
                pass

            def items():
                return [1]
            ''')
            """);
        assertRefused("hot/refused.py", "changed from function to class");
        run("assert Thing().run() == 'old' and m.helper() == 'old'");
        // a function became a generator
        run("""
            edit('hot.refused', '''
            class A:
                pass

            class B:
                pass

            class Thing(A):
                def run(self):
                    return 'new'

            def helper():
                return 'new'

            def items():
                yield 1
            ''')
            """);
        assertRefused("hot/refused.py", "generator");
        run("assert Thing().run() == 'old' and m.items() == [1]");
    }

    @Test
    void aClosureThatChangedIsRefused() {
        run("""
            m2 = define('hot.closure2', '''
            def deco(f):
                def wrapper():
                    return f()
                return wrapper

            @deco
            def work():
                return 1
            ''')
            edit('hot.closure2', '''
            def deco(f):
                extra = 1
                def wrapper():
                    return f() + extra
                return wrapper

            @deco
            def work():
                return 1
            ''')
            """);
        assertRefused("hot/closure2.py", "closes over changed");
        run("assert m2.work() == 1");
    }

    @Test
    void aSetattrAddedByAPatchToAClassWithAFixedAttributeDoesNotHideALaterWrite() {
        run("""
            m = define('hot.fixed', '''
            class Service:
                def __init__(self, rate):
                    self.rate = rate

            class Other:
                def __init__(self, rate):
                    self.rate = rate
            ''')
            service = m.Service(1)
            other = m.Other(1)
            """);
        Value service = context.getBindings(PYTHON).getMember("service");
        Value other = context.getBindings(PYTHON).getMember("other");
        PythonFixedAttributes attributes = new PythonFixedAttributes();
        PythonFixedAttributes.Slot slot = new PythonFixedAttributes.Slot();
        PythonFixedAttributes.Slot otherSlot = new PythonFixedAttributes.Slot();
        PolyglotValueConverter<Object> converter = value -> value == null ? null : value.asLong();
        assertEquals(1L, slot.read(service, "rate", attributes, converter, false));
        assertEquals(1L, otherSlot.read(other, "rate", attributes, converter, false));
        run("""
            edit('hot.fixed', '''
            class Service:
                def __init__(self, rate):
                    self.rate = rate

                def __setattr__(self, name, value):
                    object.__setattr__(self, name, value * 10)

            class Other:
                def __init__(self, rate):
                    self.rate = rate
            ''')
            """);
        hotPatch("hot/fixed.py");

        // read straight after the patch, then written and read again: the class now writes its attributes
        // itself, past the hook that reported the writes to the slots
        assertEquals(1L, slot.read(service, "rate", attributes, converter, false));
        run("service.rate = 2");
        assertEquals(20L, slot.read(service, "rate", attributes, converter, false), "the write after the patch is read");
        run("service.rate = 3");
        assertEquals(30L, slot.read(service, "rate", attributes, converter, false), "a second write after the patch is read");
        // the hook the runtime installs on every class it watches is not the patched class's to change
        run("other.rate = 2");
        assertEquals(2L, otherSlot.read(other, "rate", attributes, converter, false), "another class still writes its own way");
        run("other.rate = 3");
        assertEquals(3L, otherSlot.read(other, "rate", attributes, converter, false), "another class still reports its writes");
    }

    @Test
    void aSetattrAddedByAPatchToABaseClassIsNotShadowedInAWatchedSubclass() {
        run("""
            m = define('hot.fixedbase', '''
            class Base:
                pass

            class Service(Base):
                def __init__(self, rate):
                    self.rate = rate
            ''')
            service = m.Service(1)
            """);
        Value service = context.getBindings(PYTHON).getMember("service");
        PythonFixedAttributes attributes = new PythonFixedAttributes();
        PythonFixedAttributes.Slot slot = new PythonFixedAttributes.Slot();
        PolyglotValueConverter<Object> converter = value -> value == null ? null : value.asLong();
        assertEquals(1L, slot.read(service, "rate", attributes, converter, false));
        run("""
            edit('hot.fixedbase', '''
            class Base:
                def __setattr__(self, name, value):
                    object.__setattr__(self, name, value * 10)

            class Service(Base):
                def __init__(self, rate):
                    self.rate = rate
            ''')
            """);
        hotPatch("hot/fixedbase.py");

        assertEquals(1L, slot.read(service, "rate", attributes, converter, false));
        run("service.rate = 2");
        run("assert service.rate == 20, service.rate");
        assertEquals(20L, slot.read(service, "rate", attributes, converter, false), "the base class's setter ran");
        run("service.rate = 3");
        assertEquals(30L, slot.read(service, "rate", attributes, converter, false), "a second write is read");
    }

    @Test
    void aSetattrAddedByAPatchToABaseClassIsNotShadowedByAnyWatchedSubclassInTheChain() {
        run("""
            m = define('hot.fixedchain', '''
            class Base:
                def __init__(self, rate):
                    self.rate = rate

            class Middle(Base):
                pass

            class Leaf(Middle):
                pass
            ''')
            leaf = m.Leaf(1)
            middle = m.Middle(1)
            base = m.Base(1)
            """);
        Value leaf = context.getBindings(PYTHON).getMember("leaf");
        Value middle = context.getBindings(PYTHON).getMember("middle");
        Value base = context.getBindings(PYTHON).getMember("base");
        PythonFixedAttributes attributes = new PythonFixedAttributes();
        PythonFixedAttributes.Slot leafSlot = new PythonFixedAttributes.Slot();
        PythonFixedAttributes.Slot middleSlot = new PythonFixedAttributes.Slot();
        PythonFixedAttributes.Slot baseSlot = new PythonFixedAttributes.Slot();
        PolyglotValueConverter<Object> converter = value -> value == null ? null : value.asLong();
        // Leaf primed first, so that each class of the chain is given hooks of its own
        assertEquals(1L, leafSlot.read(leaf, "rate", attributes, converter, false));
        assertEquals(1L, middleSlot.read(middle, "rate", attributes, converter, false));
        assertEquals(1L, baseSlot.read(base, "rate", attributes, converter, false));
        // the classes are reconciled leaf first, the order in which stopping at Middle's own hooks kept
        // Leaf's: the weak set of hooked classes would otherwise pick an order of its own
        context.getBindings(PYTHON).putMember("hot_patch", patch);
        run("""
            assert '__setattr__' in m.Leaf.__dict__ and '__setattr__' in m.Middle.__dict__
            runtime = hot_patch.__globals__

            class LeafFirst:
                def __init__(self, classes):
                    self.classes = sorted(classes, key=lambda cls: -len(cls.__mro__))

                def __iter__(self):
                    return iter(list(self.classes))

                def add(self, cls):
                    if cls not in self.classes:
                        self.classes.append(cls)

                def discard(self, cls):
                    if cls in self.classes:
                        self.classes.remove(cls)

            hooked = LeafFirst(runtime['_MICRONAUT_FIXED_HOOKED'])
            assert hooked.classes.index(m.Leaf) < hooked.classes.index(m.Middle), hooked.classes
            runtime['_MICRONAUT_FIXED_HOOKED'] = hooked
            edit('hot.fixedchain', '''
            class Base:
                def __init__(self, rate):
                    self.rate = rate

                def __setattr__(self, name, value):
                    object.__setattr__(self, name, value * 10)

            class Middle(Base):
                pass

            class Leaf(Middle):
                pass
            ''')
            """);
        hotPatch("hot/fixedchain.py");

        // Leaf must not keep its own hooks over the new setter
        assertEquals(1L, leafSlot.read(leaf, "rate", attributes, converter, false));
        run("leaf.rate = 2");
        run("assert leaf.rate == 20, leaf.rate");
        assertEquals(20L, leafSlot.read(leaf, "rate", attributes, converter, false), "the base class's setter ran for leaf");
        run("middle.rate = 2");
        assertEquals(20L, middleSlot.read(middle, "rate", attributes, converter, false), "the base class's setter ran for middle");
        run("base.rate = 3");
        assertEquals(30L, baseSlot.read(base, "rate", attributes, converter, false), "the base class's setter ran for base");
    }

    @Test
    void aSetattrAddedByAPatchToASiblingBaseIsNotBypassedByTheHooksOfAnotherBase() {
        run("""
            m = define('hot.fixedsibling', '''
            class Left:
                pass

            class Right:
                pass

            class Leaf(Left, Right):
                def __init__(self, rate):
                    self.rate = rate
            ''')
            left = m.Left()
            left.rate = 1
            leaf = m.Leaf(1)
            """);
        Value left = context.getBindings(PYTHON).getMember("left");
        Value leaf = context.getBindings(PYTHON).getMember("leaf");
        PythonFixedAttributes attributes = new PythonFixedAttributes();
        PythonFixedAttributes.Slot leftSlot = new PythonFixedAttributes.Slot();
        PythonFixedAttributes.Slot leafSlot = new PythonFixedAttributes.Slot();
        PolyglotValueConverter<Object> converter = value -> value == null ? null : value.asLong();
        // Left primed first: Leaf inherits Left's hooks rather than being given its own
        assertEquals(1L, leftSlot.read(left, "rate", attributes, converter, false));
        assertEquals(1L, leafSlot.read(leaf, "rate", attributes, converter, false));
        run("""
            assert '__setattr__' in m.Left.__dict__ and '__setattr__' not in m.Leaf.__dict__
            edit('hot.fixedsibling', '''
            class Left:
                pass

            class Right:
                def __setattr__(self, name, value):
                    object.__setattr__(self, name, value * 10)

            class Leaf(Left, Right):
                def __init__(self, rate):
                    self.rate = rate
            ''')
            """);
        hotPatch("hot/fixedsibling.py");

        // the hooks Leaf finds first in its MRO are Left's, whose own MRO never reaches Right
        assertEquals(1L, leafSlot.read(leaf, "rate", attributes, converter, false));
        run("leaf.rate = 2");
        run("assert leaf.rate == 20, leaf.rate");
        assertEquals(20L, leafSlot.read(leaf, "rate", attributes, converter, false), "the sibling base's setter ran");
        run("leaf.rate = 3");
        assertEquals(30L, leafSlot.read(leaf, "rate", attributes, converter, false), "a second write is read");
        run("left.rate = 4");
        run("assert left.rate == 4, left.rate");
        assertEquals(4L, leftSlot.read(left, "rate", attributes, converter, false), "Left still writes its own way");
    }

    @Test
    void anExplicitObjectSetattrOfASubclassSurvivesAnUnrelatedPatch() {
        run("""
            m = define('hot.fixedexplicit', '''
            class Parent:
                def __setattr__(self, name, value):
                    object.__setattr__(self, name, value * 10)

                def __delattr__(self, name):
                    object.__setattr__(self, name, 0)

            class Child(Parent):
                __setattr__ = object.__setattr__
                __delattr__ = object.__delattr__

                def __init__(self, rate):
                    self.rate = rate
            ''')
            u = define('hot.unrelated', '''
            def answer():
                return 1
            ''')
            child = m.Child(1)
            """);
        Value child = context.getBindings(PYTHON).getMember("child");
        PythonFixedAttributes attributes = new PythonFixedAttributes();
        PythonFixedAttributes.Slot slot = new PythonFixedAttributes.Slot();
        PolyglotValueConverter<Object> converter = value -> value == null ? null : value.asLong();
        assertEquals(1L, slot.read(child, "rate", attributes, converter, false));
        run("""
            child.rate = 2
            assert child.rate == 2, child.rate
            edit('hot.unrelated', '''
            def answer():
                return 2
            ''')
            """);
        hotPatch("hot/unrelated.py");

        run("assert u.answer() == 2");
        run("assert m.Child.__dict__['__setattr__'] is object.__setattr__, m.Child.__dict__.get('__setattr__')");
        run("assert m.Child.__dict__['__delattr__'] is object.__delattr__, m.Child.__dict__.get('__delattr__')");
        run("child.rate = 3");
        run("assert child.rate == 3, child.rate");
        assertEquals(3L, slot.read(child, "rate", attributes, converter, false), "the subclass still writes as object does");
        run("del child.rate");
        run("assert not hasattr(child, 'rate'), child.rate");
        assertNull(slot.read(child, "rate", attributes, converter, false), "the subclass still deletes as object does");
    }

    @Test
    void aSetterWrappingTheHookOfItsBaseIsNotTakenForTheHook() {
        run("""
            m = define('hot.fixedwrapsbase', '''
            class Base:
                def __init__(self, rate):
                    self.rate = rate
            ''')
            base = m.Base(1)
            """);
        Value base = context.getBindings(PYTHON).getMember("base");
        PythonFixedAttributes attributes = new PythonFixedAttributes();
        PolyglotValueConverter<Object> converter = value -> value == null ? null : value.asLong();
        // Base is given the hooks before the subclass is defined
        assertEquals(1L, new PythonFixedAttributes.Slot().read(base, "rate", attributes, converter, false));
        run("""
            c = define('hot.fixedwraps', '''
            import functools
            from hot.fixedwrapsbase import Base

            class Child(Base):
                @functools.wraps(Base.__setattr__)
                def __setattr__(self, name, value):
                    object.__setattr__(self, name, value * 10)
            ''')
            u = define('hot.fixedwrapsunrelated', '''
            def answer():
                return 1
            ''')
            child = c.Child(1)
            assert child.rate == 10, child.rate
            """);
        Value child = context.getBindings(PYTHON).getMember("child");
        PythonFixedAttributes.Slot slot = new PythonFixedAttributes.Slot();
        assertEquals(10L, slot.read(child, "rate", attributes, converter, false));
        run("""
            edit('hot.fixedwrapsunrelated', '''
            def answer():
                return 2
            ''')
            """);
        hotPatch("hot/fixedwrapsunrelated.py");

        assertEquals(10L, slot.read(child, "rate", attributes, converter, false));
        run("child.rate = 2");
        run("assert child.rate == 20, child.rate");
        assertEquals(20L, slot.read(child, "rate", attributes, converter, false), "the subclass's own setter wrote past the hooks");
    }

    @Test
    void aPatchIsReportedAsAppliedWhenAWatchedClassCannotBeInspectedAfterwards() {
        run("""
            m = define('hot.opaque', '''
            class Opaque(type):
                armed = False

                @property
                def __mro__(cls):
                    if Opaque.armed:
                        raise RuntimeError("opaque MRO")
                    return type.__dict__["__mro__"].__get__(cls, type)

            class Service(metaclass=Opaque):
                def __init__(self, rate):
                    self.rate = rate
            ''')
            u = define('hot.opaqueunrelated', '''
            def answer():
                return 1
            ''')
            service = m.Service(1)
            """);
        Value service = context.getBindings(PYTHON).getMember("service");
        PythonFixedAttributes attributes = new PythonFixedAttributes();
        PythonFixedAttributes.Slot slot = new PythonFixedAttributes.Slot();
        PolyglotValueConverter<Object> converter = value -> value == null ? null : value.asLong();
        assertEquals(1L, slot.read(service, "rate", attributes, converter, false));
        run("""
            m.Opaque.armed = True
            edit('hot.opaqueunrelated', '''
            def answer():
                return 2
            ''')
            """);
        Value result = patch.execute((Object) new String[] {"hot/opaqueunrelated.py"});
        boolean answeredNew = context.eval(PYTHON, "u.answer() == 2").asBoolean();
        run("m.Opaque.armed = False");

        assertTrue(answeredNew, "the edit is live");
        assertTrue(result.getArrayElement(1).isNull(), () -> "an applied edit was reported as failed: " + result.getArrayElement(1));
        assertEquals(List.of("hot.opaqueunrelated"), result.getArrayElement(0).as(List.class));
        run("service.rate = 2");
        assertEquals(2L, slot.read(service, "rate", attributes, converter, false), "the class still reports its writes");
    }

    @Test
    void aModuleTheContextNeverImportedIsLeftToItsFirstImport() {
        Value patched = hotPatch("hot/never.py");
        assertEquals(0, patched.getArraySize());
    }

    private void assertRefused(String path, String reason) {
        Value result = patch.execute((Object) new String[] {path});
        assertTrue(result.getArrayElement(0).isNull(), "patched although refused");
        String message = result.getArrayElement(1).asString();
        assertTrue(message.contains(reason), message);
    }

    private String implementationTag() {
        return context.eval(PYTHON, "import sys; sys.implementation.cache_tag").asString();
    }
}
