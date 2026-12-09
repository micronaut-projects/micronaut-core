/*
 * Copyright 2017-2026 original authors
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 * https://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
package io.micronaut.python.processing;

import io.micronaut.inject.ast.ElementQuery;
import io.micronaut.inject.ast.MethodElement;
import io.micronaut.python.compiler.PyronautCompiler;
import io.micronaut.python.processing.model.ClassDef;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Tests for {@code StrEnum}, {@code IntEnum}, {@code Flag}, annotated enum members,
 * {@code typing.Final}, and {@code collections.abc} type resolution.
 */
final class PythonEnumAndCollectionTypesTest {

    @Test
    void parsesStrEnumIntEnumAndAnnotatedEnumMembers() {
        PythonAstParser parser = new PythonAstParser();
        try (PythonEnvironment environment = parser.parse("""
            import enum
            import enum as e
            from enum import StrEnum, IntEnum as PyIntEnum

            class Color(StrEnum):
                RED: str = "red"
                BLUE = "blue"

            class Code(PyIntEnum):
                OK: int = 200
                FAIL = 500

            class Level(e.IntEnum):
                LOW = 1

            class Kind(enum.Enum):
                A = "a"
            """)) {
            ClassDef color = environment.classes().get("Color");
            ClassDef code = environment.classes().get("Code");

            assertNotNull(color);
            assertTrue(color.isEnum());
            assertEquals(List.of("RED", "BLUE"), color.values());

            assertNotNull(code);
            assertTrue(code.isEnum());
            assertEquals(List.of("OK", "FAIL"), code.values());

            assertTrue(environment.classes().get("Level").isEnum());
            assertTrue(environment.classes().get("Kind").isEnum());
        } finally {
            parser.close();
        }
    }

    @Test
    void flagsAreNotMappedToJavaEnums() {
        // Mode.READ | Mode.WRITE is a Flag member that no constant of a Java enum stands for
        PythonAstParser parser = new PythonAstParser();
        try (PythonEnvironment environment = parser.parse("""
            import enum
            from enum import Flag as PyFlag

            class Mode(PyFlag):
                READ = 1
                WRITE = 2

            class Plain(enum.IntFlag):
                NONE = 0
                ALL = 1
            """)) {
            assertFalse(environment.classes().get("Mode").isEnum());
            assertFalse(environment.classes().get("Plain").isEnum());
        } finally {
            parser.close();
        }
    }

    @Test
    void applicationClassesNamedLikeEnumBasesAreNotEnums() {
        PythonAstParser parser = new PythonAstParser();
        try (PythonEnvironment environment = parser.parse("""
            from mylib import IntEnum

            class Flag:
                pass

            class Enum:
                pass

            class Feature(Flag):
                ENABLED = 1

            class Setting(Enum):
                ON = 1

            class Imported(IntEnum):
                ONE = 1
            """)) {
            assertFalse(environment.classes().get("Feature").isEnum());
            assertFalse(environment.classes().get("Setting").isEnum());
            assertFalse(environment.classes().get("Imported").isEnum());
        } finally {
            parser.close();
        }
    }

    @Test
    void namesTheModuleBindsOtherThanByAnEnumImportAreNotEnumBases() {
        PythonAstParser parser = new PythonAstParser();
        try (PythonEnvironment environment = parser.parse("""
            from enum import Enum

            IntEnum = int

            def StrEnum():
                return str

            if False:
                from mylib import Enum

            class Status(IntEnum):
                OK = 200

            class Named(StrEnum()):
                A = "a"

            class Shadowed(Enum):
                ONE = 1
            """)) {
            assertFalse(environment.classes().get("Status").isEnum());
            assertFalse(environment.classes().get("Named").isEnum());
            assertFalse(environment.classes().get("Shadowed").isEnum());
        } finally {
            parser.close();
        }
    }

    @Test
    void aBaseResolvesToTheBindingInEffectWhereTheClassIsDefined() {
        PythonAstParser parser = new PythonAstParser();
        try (PythonEnvironment environment = parser.parse("""
            from enum import Enum as Base

            class Status(Base):
                OK = 1

            from enum import Flag as Base

            class Mode(Base):
                READ = 1
                WRITE = 2

            IntEnum = int

            class Number(IntEnum):
                ONE = 1

            from enum import IntEnum

            class Code(IntEnum):
                OK = 200

            from enum import *

            class Permission(Base):
                READ = 1
            """)) {
            assertTrue(environment.classes().get("Status").isEnum());
            assertFalse(environment.classes().get("Mode").isEnum());
            assertFalse(environment.classes().get("Number").isEnum());
            assertTrue(environment.classes().get("Code").isEnum());
            assertFalse(environment.classes().get("Permission").isEnum());
        } finally {
            parser.close();
        }
    }

    @Test
    void aNestedClassResolvesItsBasesInTheEnclosingClassBodyThenTheModule() {
        PythonAstParser parser = new PythonAstParser();
        try (PythonEnvironment environment = parser.parse("""
            from enum import Enum, StrEnum

            def rebind():
                global StrEnum
                StrEnum = str

            class Outer:
                class Before(Enum):
                    A = 1

                Enum = int

                class After(Enum):
                    B = 2

                class Unknown(StrEnum):
                    C = "c"
            """)) {
            assertTrue(environment.classes().get("Outer$Before").isEnum());
            assertFalse(environment.classes().get("Outer$After").isEnum());
            assertFalse(environment.classes().get("Outer$Unknown").isEnum());
        } finally {
            parser.close();
        }
    }

    @Test
    void aFunctionThatRebindsAGlobalNameRebindsItOnlyForTheClassesAfterItsDefinition() {
        PythonAstParser parser = new PythonAstParser();
        try (PythonEnvironment environment = parser.parse("""
            from enum import Enum

            class Status(Enum):
                OK = 1

            def rebind():
                global Enum
                Enum = int

            class Later(Enum):
                LATE = 1

            from enum import Enum

            class Reimported(Enum):
                AGAIN = 1
            """)) {
            assertTrue(environment.classes().get("Status").isEnum());
            // rebind() may have run before either class statement after it
            assertFalse(environment.classes().get("Later").isEnum());
            assertFalse(environment.classes().get("Reimported").isEnum());
        } finally {
            parser.close();
        }
    }

    @Test
    void aBaseEveryPathBindsToASupportedEnumBaseIsAnEnumBase() {
        PythonAstParser parser = new PythonAstParser();
        try (PythonEnvironment environment = parser.parse("""
            import sys

            try:
                from enum import StrEnum as Base
            except ImportError:
                from enum import Enum as Base

            class Status(Base):
                OK = "ok"

            if sys.version_info >= (3, 11):
                from enum import StrEnum as Text
            else:
                from enum import Enum as Text

            class Color(Text):
                RED = "red"

            if sys.version_info >= (3, 11):
                from enum import IntEnum as Number
            else:
                Number = int

            class Code(Number):
                OK = 200

            try:
                from enum import Enum as Kind
            except ImportError:
                from enum import Flag as Kind

            class Mode(Kind):
                READ = 1
            """)) {
            assertTrue(environment.classes().get("Status").isEnum());
            assertEquals(List.of("OK"), environment.classes().get("Status").values());
            assertTrue(environment.classes().get("Color").isEnum());
            assertFalse(environment.classes().get("Code").isEnum());
            assertFalse(environment.classes().get("Mode").isEnum());
        } finally {
            parser.close();
        }
    }

    @Test
    void aBindingBeforeABranchRemainsOnlyWhereAPathLeavesItInPlace() {
        PythonAstParser parser = new PythonAstParser();
        try (PythonEnvironment environment = parser.parse("""
            import sys

            Base = int

            if sys.version_info >= (3, 11):
                from enum import StrEnum as Base
            else:
                from enum import Enum as Base

            class Status(Base):
                OK = "ok"

            Level = int

            if sys.version_info >= (3, 11):
                from enum import IntEnum as Level
            elif sys.platform == "win32":
                from enum import Enum as Level
            else:
                from enum import StrEnum as Level

            class Priority(Level):
                HIGH = 1

            Text = str

            if sys.version_info >= (3, 11):
                from enum import StrEnum as Text

            class Color(Text):
                RED = "red"

            Number = int

            if sys.version_info >= (3, 11):
                from enum import IntEnum as Number
            elif sys.platform == "win32":
                from enum import Enum as Number
            else:
                pass

            class Code(Number):
                OK = 200

            Kind = int

            try:
                from enum import StrEnum as Kind
            except ImportError:
                from enum import Enum as Kind

            class Mode(Kind):
                READ = "r"

            Other = int

            try:
                from enum import StrEnum as Other
            except ImportError:
                pass

            class Fallback(Other):
                A = "a"

            Shape = int

            match sys.platform:
                case "win32":
                    from enum import Enum as Shape
                case _:
                    from enum import IntEnum as Shape

            class Form(Shape):
                ROUND = 1

            Corner = int

            match sys.platform:
                case "win32":
                    from enum import Enum as Corner

            class Edge(Corner):
                SHARP = 1
            """)) {
            assertTrue(environment.classes().get("Status").isEnum());
            assertEquals(List.of("OK"), environment.classes().get("Status").values());
            assertTrue(environment.classes().get("Priority").isEnum());
            assertEquals(List.of("HIGH"), environment.classes().get("Priority").values());
            // no else, an arm that does not rebind the name: the binding before the branch remains possible
            assertFalse(environment.classes().get("Color").isEnum());
            assertFalse(environment.classes().get("Code").isEnum());
            assertTrue(environment.classes().get("Mode").isEnum());
            assertEquals(List.of("READ"), environment.classes().get("Mode").values());
            assertFalse(environment.classes().get("Fallback").isEnum());
            assertTrue(environment.classes().get("Form").isEnum());
            assertFalse(environment.classes().get("Edge").isEnum());
        } finally {
            parser.close();
        }
    }

    @Test
    void aFunctionThatRebindsAGlobalNameLeavesTheBindingOfAClassBodyInPlace() {
        PythonAstParser parser = new PythonAstParser();
        try (PythonEnvironment environment = parser.parse("""
            from enum import StrEnum as Base

            class Outer:
                from enum import Enum as Base

                def rebind():
                    global Base
                    Base = int

                class Status(Base):
                    OK = 1

            class Other:
                class Inherited(Base):
                    A = "a"

            class Module(Base):
                B = "b"
            """)) {
            // the class body binds Base itself: the function rebinds only the module's Base
            assertTrue(environment.classes().get("Outer$Status").isEnum());
            assertEquals(List.of("OK"), environment.classes().get("Outer$Status").values());
            // these read the module's Base, which rebind() may have rebound
            assertFalse(environment.classes().get("Other$Inherited").isEnum());
            assertFalse(environment.classes().get("Module").isEnum());
        } finally {
            parser.close();
        }
    }

    @Test
    void aClassBodyThatBindsANameOnSomePathsReadsTheModulesBindingOnTheOthers() {
        PythonAstParser parser = new PythonAstParser();
        try (PythonEnvironment environment = parser.parse("""
            import sys
            from enum import Enum as Base

            class Kept:
                if sys.version_info >= (3, 11):
                    from enum import StrEnum as Base

                class Status(Base):
                    OK = "ok"

            class Outer:
                if sys.version_info >= (3, 11):
                    from enum import Enum as Base

                def rebind():
                    global Base
                    Base = int

                rebind()

                class Status(Base):
                    OK = 1
            """)) {
            // the class's StrEnum on one path, the module's Enum on the other
            assertTrue(environment.classes().get("Kept$Status").isEnum());
            assertEquals(List.of("OK"), environment.classes().get("Kept$Status").values());
            // where the import is skipped, Base is the module's, which rebind() has made int
            assertFalse(environment.classes().get("Outer$Status").isEnum());
        } finally {
            parser.close();
        }
    }

    @Test
    void aNameBoundOnlyOnSomePathsReadsTheBuiltinOnTheOthers() {
        PythonAstParser parser = new PythonAstParser();
        try (PythonEnvironment environment = parser.parse("""
            import sys

            if sys.version_info >= (3, 11):
                from enum import IntEnum as int

            class Status(int):
                OK = 1

            if sys.version_info >= (3, 11):
                from enum import IntEnum as Code

            class Number(Code):
                ONE = 1

            class Holder:
                if sys.version_info >= (3, 11):
                    from enum import StrEnum as str

                class Text(str):
                    A = "a"
            """)) {
            // where the import is skipped, int is the builtin
            assertFalse(environment.classes().get("Status").isEnum());
            // where the import is skipped, Code is unbound and the class statement fails
            assertTrue(environment.classes().get("Number").isEnum());
            assertEquals(List.of("ONE"), environment.classes().get("Number").values());
            assertFalse(environment.classes().get("Holder$Text").isEnum());
        } finally {
            parser.close();
        }
    }

    @Test
    void unboundNamesAreNotEnumBasesWithoutAStarImportOfEnum() {
        PythonAstParser parser = new PythonAstParser();
        try (PythonEnvironment environment = parser.parse("""
            class Status(IntEnum):
                OK = 200

            class Kind(enum.Enum):
                A = "a"
            """)) {
            assertFalse(environment.classes().get("Status").isEnum());
            assertFalse(environment.classes().get("Kind").isEnum());
        } finally {
            parser.close();
        }
    }

    @Test
    void aStarImportOfEnumBindsTheEnumBases() {
        PythonAstParser parser = new PythonAstParser();
        try (PythonEnvironment environment = parser.parse("""
            from enum import *

            class Color(StrEnum):
                RED = "red"

            class Code(IntEnum):
                OK = 200

            class Kind(Enum):
                A = "a"
            """)) {
            assertTrue(environment.classes().get("Color").isEnum());
            assertEquals(List.of("RED"), environment.classes().get("Color").values());
            assertTrue(environment.classes().get("Code").isEnum());
            assertTrue(environment.classes().get("Kind").isEnum());
        } finally {
            parser.close();
        }
    }

    @Test
    void resolvesTypingFinalAndCollectionsAbcTypes(@TempDir Path tempDir) throws Exception {
        AtomicBoolean verified = new AtomicBoolean(false);
        Path classesDir = Files.createDirectories(tempDir.resolve("classes"));
        PyronautCompiler.builder()
            .pythonCode("""
                from typing import Final
                from collections.abc import Sequence, Mapping, Iterable, Iterator, Collection, MutableSet

                class Service:
                    def accept(
                        self,
                        seq: Sequence[str],
                        mapping: Mapping[str, int],
                        items: Iterable[int],
                        cursor: Iterator[str],
                        coll: Collection[bool],
                        tags: MutableSet[str],
                        flag: Final[int],
                    ) -> Final[str]:
                        return "ok"
                """)
            .targetDir(classesDir.toFile())
            .classElementCallback(element -> {
                if (!"Service".equals(element.getSimpleName())) {
                    return;
                }
                MethodElement accept = element.getEnclosedElement(ElementQuery.ALL_METHODS.named("accept")).orElse(null);
                assertNotNull(accept);
                assertEquals("java.lang.String", accept.getReturnType().getName());
                assertEquals("java.util.List", accept.getParameters()[0].getType().getName());
                assertEquals("java.lang.String", accept.getParameters()[0].getType().getFirstTypeArgument().orElseThrow().getName());
                assertEquals("java.util.Map", accept.getParameters()[1].getType().getName());
                assertEquals("java.lang.Iterable", accept.getParameters()[2].getType().getName());
                assertEquals("java.util.Iterator", accept.getParameters()[3].getType().getName());
                assertEquals("java.util.Collection", accept.getParameters()[4].getType().getName());
                assertEquals("java.util.Set", accept.getParameters()[5].getType().getName());
                assertEquals("int", accept.getParameters()[6].getType().getName());
                verified.set(true);
            })
            .build()
            .compile();

        assertTrue(verified.get());
    }
}
