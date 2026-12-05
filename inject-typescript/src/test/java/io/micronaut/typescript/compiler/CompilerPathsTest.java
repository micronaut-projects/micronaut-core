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
package io.micronaut.typescript.compiler;

import org.junit.jupiter.api.Test;

import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * The compiler names a file with slashes on every system: a path of a system that separates names with a backslash
 * is given to it, and compared with what it names, with slashes.
 */
class CompilerPathsTest {

    @Test
    void aPathOfWindowsIsGivenToTheCompilerWithSlashes() {
        assertEquals("C:/work/project/src/app/books.ts", TypeScriptCompiler.slashed("C:\\work\\project\\src\\app\\books.ts", '\\'));
        assertEquals("/work/project/src/app/books.ts", TypeScriptCompiler.slashed("/work/project/src/app/books.ts", '/'));
    }

    @Test
    void thePackageOfASourceIsItsDirectoryBelowASourceRootOfWindows() {
        String root = TypeScriptCompiler.slashed("C:\\work\\project\\src", '\\') + "/";

        assertEquals("app.shop", TypeScriptModelExtractor.packageOf("C:/work/project/src/app/shop/books.ts", root));
        assertEquals("app", TypeScriptModelExtractor.packageOf("C:\\work\\project\\src\\app\\books.ts", root));
        assertEquals("app", TypeScriptModelExtractor.packageOf("c:/work/project/src/app/books.ts", root));
        assertEquals("", TypeScriptModelExtractor.packageOf("C:/work/project/src/books.ts", root));
        assertEquals("", TypeScriptModelExtractor.packageOf("D:/elsewhere/app/books.ts", root));
    }

    @Test
    void aFileOutsideTheRootOfTheProjectIsNamedByItsPath() {
        Path project = Path.of("/work/project").toAbsolutePath();

        assertEquals("src/app/books.ts", TypeScriptCompiler.relativeName(project, project.resolve("src/app/books.ts").toString()));
        // a path of another kind, which Path.relativize refuses, as a drive of Windows other than that of the project
        assertEquals("D:/other/books.ts", TypeScriptCompiler.relativeName(project, "D:/other/books.ts"));
        assertEquals("src/app/books.ts", TypeScriptCompiler.relativeName(project, "src/app/books.ts"));
    }

    @Test
    void theLoggerOfAModuleIsNamedFromASourceRootOfWindows() {
        assertEquals("app.books", ModuleConsoles.logger("C:/work/project/src/app/books.ts", "C:\\work\\project\\src"));
    }
}
