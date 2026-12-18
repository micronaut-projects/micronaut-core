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
package io.micronaut.build.internal.docs

import groovy.transform.CompileStatic
import org.gradle.api.DefaultTask
import org.gradle.api.GradleException
import org.gradle.api.file.ConfigurableFileCollection
import org.gradle.api.file.DirectoryProperty
import org.gradle.api.file.RegularFileProperty
import org.gradle.api.tasks.CacheableTask
import org.gradle.api.tasks.InputDirectory
import org.gradle.api.tasks.InputFile
import org.gradle.api.tasks.InputFiles
import org.gradle.api.tasks.Internal
import org.gradle.api.tasks.OutputFile
import org.gradle.api.tasks.PathSensitive
import org.gradle.api.tasks.PathSensitivity
import org.gradle.api.tasks.TaskAction

import java.nio.file.Files
import java.util.regex.Matcher
import java.util.regex.Pattern

/**
 * Checks that every example of the guide a TypeScript tab would show has a TypeScript source, or a reason in the file
 * of examples without one. The references are read as the {@code snippet::} macro of micronaut-build reads them: the
 * classes the macro names, its {@code language}, {@code languages}, {@code source}, {@code source-typescript},
 * {@code project} and {@code project-base} attributes, and a test file {@code Foo.test.ts} or {@code Foo.spec.ts} where
 * there is no {@code Foo.ts}.
 *
 * <p>The task fails for a reference that has neither, and for an entry of the file that no longer applies: a class
 * with a source now, or one the guide does not name.</p>
 */
@CompileStatic
@CacheableTask
abstract class CheckTypeScriptSnippets extends DefaultTask {

    private static final Pattern SNIPPET = Pattern.compile(/^\s*snippet::([^\[]+)\[([^\]]*)\]/)
    private static final Pattern ATTRIBUTE = Pattern.compile(/([\w-]+)\s*=\s*("[^"]*"|'[^']*'|[^,]*)/)
    private static final String LANGUAGE = "typescript"
    private static final String PAGE = "page:"
    private static final String REASON = "reason."

    /**
     * @return The directory of the guide's pages
     */
    @InputDirectory
    @PathSensitive(PathSensitivity.RELATIVE)
    abstract DirectoryProperty getGuide()

    /**
     * @return The root of the build, where the projects of the test suites are. What the task reads below it is
     * {@link #getProjectSources()}.
     */
    @Internal
    abstract DirectoryProperty getRoot()

    /**
     * @return The sources of TypeScript of every project a reference may name with {@code project} or
     * {@code project-base}, tracked so that the check runs again when one is added or removed
     */
    @InputFiles
    @PathSensitive(PathSensitivity.RELATIVE)
    abstract ConfigurableFileCollection getProjectSources()

    /**
     * @return The sources of TypeScript of the test suite, tracked so that the check runs again when one is added
     */
    @InputDirectory
    @PathSensitive(PathSensitivity.RELATIVE)
    abstract DirectoryProperty getSources()

    /**
     * @return The file of the examples without a TypeScript source, with their reasons
     */
    @InputFile
    @PathSensitive(PathSensitivity.RELATIVE)
    abstract RegularFileProperty getReasons()

    /**
     * @return A file the task writes what it found to
     */
    @OutputFile
    abstract RegularFileProperty getReport()

    @TaskAction
    void check() {
        Map<String, String> reasons = [:]
        Map<String, String> entries = [:]
        readReasons(reasons, entries)

        File guideDir = guide.get().asFile
        File rootDir = root.get().asFile
        List<String> unexplained = []
        Set<String> used = new HashSet<>()
        Set<String> named = new HashSet<>()
        int references = 0
        int found = 0
        List<File> pages = []
        guideDir.eachFileRecurse { File f -> if (f.name.endsWith(".adoc")) { pages << f } }
        pages.sort { it.path }
        for (File file : pages) {
            String page = guideDir.toPath().relativize(file.toPath()).toString().replace(File.separatorChar, '/' as char)
            file.readLines("UTF-8").eachWithIndex { String line, int index ->
                Matcher snippet = SNIPPET.matcher(line)
                if (!snippet.find()) {
                    return
                }
                Map<String, String> attributes = attributes(snippet.group(2))
                if (!shown(attributes)) {
                    return
                }
                for (String target : snippet.group(1).split(',')) {
                    String className = target.trim()
                    if (className.isEmpty()) {
                        continue
                    }
                    references++
                    named << className
                    if (hasSource(rootDir, className, attributes)) {
                        found++
                        continue
                    }
                    String entry = entries.containsKey(className) ? className : entries.keySet().find { it.startsWith(PAGE) && page.startsWith(it.substring(PAGE.length())) }
                    if (entry != null) {
                        used << entry
                    } else {
                        unexplained << "${page}:${index + 1}: ${className}".toString()
                    }
                }
            }
        }
        List<String> stale = []
        entries.each { String entry, String reason ->
            if (!used.contains(entry)) {
                stale << (named.contains(entry) ? "${entry} has a TypeScript source now".toString() : "${entry} is not named by the guide, or needs no reason".toString())
            }
        }
        String summary = "TypeScript sources for ${found} of ${references} references of the guide, ${references - found} with a reason in ${reasons.size()} reasons"
        report.get().asFile.setText(summary + "\n" + (unexplained + stale).join("\n") + "\n", "UTF-8")
        if (!unexplained.isEmpty() || !stale.isEmpty()) {
            File file = this.reasons.get().asFile
            throw new GradleException(
                (unexplained.isEmpty() ? "" : "Examples of the guide without a TypeScript source, and without a reason in ${file}:\n  " + unexplained.join("\n  ") + "\n")
                    + (stale.isEmpty() ? "" : "Entries of ${file} that no longer apply:\n  " + stale.join("\n  ") + "\n")
                    + "Write the TypeScript source, or add the example to the file with the reason it has none.")
        }
        logger.lifecycle(summary)
    }

    private void readReasons(Map<String, String> reasons, Map<String, String> entries) {
        File file = this.reasons.get().asFile
        Map<String, String> pending = [:]
        file.readLines("UTF-8").eachWithIndex { String raw, int index ->
            String line = raw.trim()
            if (line.isEmpty() || line.startsWith("#")) {
                return
            }
            int separator = line.indexOf(" = ")
            if (separator < 0) {
                throw new GradleException("${file}:${index + 1}: expected `<class> = <reason>`, `page:<path> = <reason>` or `reason.<name> = <text>`")
            }
            String key = line.substring(0, separator).trim()
            String value = line.substring(separator + 3).trim()
            if (key.startsWith(REASON)) {
                reasons[key.substring(REASON.length())] = value
            } else {
                pending[key] = "${index + 1}:${value}".toString()
            }
        }
        pending.each { String key, String lineAndReason ->
            int colon = lineAndReason.indexOf(':')
            String reason = lineAndReason.substring(colon + 1)
            if (!reasons.containsKey(reason)) {
                throw new GradleException("${file}:${lineAndReason.substring(0, colon)}: the reason `${reason}` is not declared as reason.${reason}")
            }
            entries[key] = reason
        }
    }

    private static Map<String, String> attributes(String text) {
        Map<String, String> attributes = [:]
        Matcher matcher = ATTRIBUTE.matcher(text)
        while (matcher.find()) {
            String value = matcher.group(2).trim()
            if (value.length() >= 2 && (value.startsWith('"') || value.startsWith("'"))) {
                value = value.substring(1, value.length() - 1)
            }
            attributes[matcher.group(1)] = value
        }
        return attributes
    }

    // whether the macro renders a TypeScript tab for the reference
    private static boolean shown(Map<String, String> attributes) {
        if (attributes.containsKey("language")) {
            return attributes["language"].toLowerCase() == LANGUAGE
        }
        if (attributes.containsKey("languages")) {
            return attributes["languages"].split(',').collect { it.trim().toLowerCase() }.contains(LANGUAGE)
        }
        return true
    }

    private static boolean hasSource(File root, String className, Map<String, String> attributes) {
        String projectBase = attributes["project-base"]
        String project = attributes["project"]
        String dir = projectBase ? "${projectBase}-${LANGUAGE}" : project ?: "test-suite-${LANGUAGE}"
        String source = attributes["source-${LANGUAGE}".toString()] ?: attributes["source"] ?: "test"
        File base = new File(root, "${dir}/src/${source}/${LANGUAGE}/${className.replace('.', '/')}")
        return ["", ".test", ".spec"].any { String suffix -> Files.exists(new File(base.path + suffix + ".ts").toPath()) }
    }
}
