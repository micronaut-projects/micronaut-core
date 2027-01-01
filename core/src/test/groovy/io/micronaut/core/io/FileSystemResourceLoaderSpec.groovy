/*
 * Copyright 2017-2019 original authors
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 * http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
package io.micronaut.core.io

import io.micronaut.core.io.file.DefaultFileSystemResourceLoader
import spock.lang.Specification
import spock.lang.TempDir
import spock.lang.Unroll

import java.nio.file.Files
import java.nio.file.Path

class FileSystemResourceLoaderSpec extends Specification {

    @TempDir
    Path tempDir

    @Unroll
    void "test resolving a resource for #base and #resource"() {
        given:
        DefaultFileSystemResourceLoader loader = new DefaultFileSystemResourceLoader(base)

        expect:
        loader.getResource(resource).isPresent() == presentViaResolver
        new File(loader.normalize(base), loader.normalize(resource)).exists() == presentOnDisk

        where:
        base                      | resource                    | presentViaResolver | presentOnDisk
        "."                       | "src"                       | false              | true
        "."                       | "file:src/main"             | false              | true
        "src"                     | "main"                      | false              | true
        "file:src"                | "main"                      | false              | true
        "file:src"                | "file:main"                 | false              | true
        "file:src"                | "file:/main"                | false              | true
        "src/test/resources"      | "foo/bar.txt"               | true               | true
        "file:src/test/resources" | "../resources/foo/bar.txt"  | true               | true
        "file:src/test/resources" | "../../../build.gradle.kts" | false              | true
    }

    void "test a base directory created after a lookup missed it is used"() {
        given:
        Path base = tempDir.resolve("created-later")
        DefaultFileSystemResourceLoader loader = new DefaultFileSystemResourceLoader(base)

        expect:
        loader.getResource("foo.txt").isEmpty()
        loader.getResourceAsStream("foo.txt").isEmpty()

        when:
        Files.createDirectory(base)
        Files.writeString(base.resolve("foo.txt"), "foo")

        then:
        loader.getResource("foo.txt").get() == base.toRealPath().resolve("foo.txt").toUri().toURL()
        loader.getResourceAsStream("foo.txt").get().withCloseable { it.text } == "foo"
    }

    void "test a name the file system does not allow resolves to no resource with base #base"() {
        given:
        DefaultFileSystemResourceLoader loader = base == null ? new DefaultFileSystemResourceLoader() : new DefaultFileSystemResourceLoader(base)
        // no file system allows a NUL character
        String resource = "foo/bar\0.txt"

        expect:
        loader.getResource(resource).isEmpty()
        loader.getResourceAsStream(resource).isEmpty()
        loader.getResources(resource).findAny().isEmpty()

        where:
        base << [null, "src/test/resources", "does/not/exist"]
    }
}
