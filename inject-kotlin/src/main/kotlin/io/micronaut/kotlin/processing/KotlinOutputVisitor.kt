/*
 * Copyright 2017-2022 original authors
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
package io.micronaut.kotlin.processing

import com.google.devtools.ksp.containingFile
import com.google.devtools.ksp.processing.Dependencies
import com.google.devtools.ksp.processing.SymbolProcessorEnvironment
import com.google.devtools.ksp.symbol.KSFile
import io.micronaut.inject.ast.ClassElement
import io.micronaut.inject.ast.Element
import io.micronaut.inject.ast.MemberElement
import io.micronaut.inject.writer.AbstractClassWriterOutputVisitor
import io.micronaut.inject.writer.GeneratedFile
import io.micronaut.kotlin.processing.visitor.AbstractKotlinElement
import io.micronaut.kotlin.processing.visitor.KotlinVisitorContext
import java.io.File
import java.io.OutputStream
import java.util.*

internal class KotlinOutputVisitor(private val environment: SymbolProcessorEnvironment, private val context: KotlinVisitorContext): AbstractClassWriterOutputVisitor(false) {

    private val generatedFiles: MutableMap<Pair<String, String>, GeneratedFile> = HashMap()

    override fun visitClass(classname: String, vararg originatingElements: Element): OutputStream {
        return environment.codeGenerator.createNewFile(
            getNativeElements(classname, originatingElements),
            classname.substringBeforeLast('.'),
            classname.substringAfterLast('.'),
            "class")
    }

    override fun visitServiceDescriptor(type: String, classname: String, originatingElement: Element) {
        visitServiceEntry(type, classname, arrayOf(originatingElement))
    }

    /**
     * Writes the service entry of a generated class with its first originating element, or with every one of them
     * once the compilation is finishing, like the class itself.
     */
    fun visitServiceEntry(type: String, classname: String, originatingElements: Array<out Element>) {
        val fileName = "${type}${File.separator}${classname}"
        val packageName = "META-INF.micronaut"
        environment.codeGenerator.createNewFile(
            getNativeElements(
                "$packageName.$fileName",
                if (context.finishingCompilation) originatingElements else originatingElements.copyOfRange(0, minOf(1, originatingElements.size))
            ),
            packageName,
            fileName,
            "").use {
            it.bufferedWriter().write("")
        }
    }

    override fun visitMetaInfFile(path: String, vararg originatingElements: Element): Optional<GeneratedFile> {
        val elements = normalizePath("META-INF/$path")
        return visitFile(elements, getNativeElements(path, originatingElements))
    }

    override fun visitGeneratedFile(path: String): Optional<GeneratedFile> {
        val elements = normalizePath(path)
        context.outputCount++
        return visitFile(elements, Dependencies(aggregating = true, sources = emptyArray()))
    }

    override fun visitGeneratedFile(path: String, vararg originatingElements: Element): Optional<GeneratedFile> {
        val elements = normalizePath(path)
        return visitFile(elements, getNativeElements(path, originatingElements))
    }

    override fun visitGeneratedSourceFile(packageName: String, fileNameWithoutExtension: String, vararg originatingElements: Element): Optional<GeneratedFile> {
        val elements = packageName.split('.').toMutableList()
        val fileName = "${fileNameWithoutExtension}.kt"
        elements.add(fileName)
        return visitFile(elements, getNativeElements("$packageName.$fileName", originatingElements))
    }

    // KSP creates a file only once per run, by the package and name it is given, so a repeat visit returns the first
    // file and adds its originating files to it. KSP makes a file aggregating only when it creates it.
    private fun visitFile(elements: MutableList<String>, dependencies: Dependencies): Optional<GeneratedFile> {
        val fileName = elements.last()
        val packageName = elements.dropLast(1).joinToString(".")
        val key = packageName to fileName
        val generatedFile = generatedFiles[key]
        if (generatedFile != null) {
            environment.codeGenerator.associate(
                dependencies.originatingFiles,
                packageName,
                fileName.substringBeforeLast('.'),
                fileName.substringAfterLast('.', "")
            )
            return Optional.of(generatedFile)
        }
        val newFile = KotlinVisitorContext.KspGeneratedFile(environment, elements, dependencies)
        generatedFiles[key] = newFile
        return Optional.of(newFile)
    }

    private fun normalizePath(path: String) = path.replace("\\\\", "/").split("/").toMutableList()

    private fun getNativeElements(fileName: String, originatingElements: Array<out Element>): Dependencies {
        context.outputCount++
        val sources = originatingFiles(originatingElements)
        if (context.aggregating) {
            // An incremental KSP compilation deletes an aggregating output after any change, of a source or of the
            // classpath alone, and processes again only the changed files and the files associated with the output:
            // name the originating files, so that the visitor sees their classes again and writes the output anew.
            // Never Dependencies.ALL_FILES, which reads every file, some of them invalid by then (#12677).
            return Dependencies(aggregating = true, sources = sources)
        }
        if (originatingElements.isEmpty()) {
            context.warn(
                "File $fileName is generated from a non-aggregating visitor and without any originating elements",
                null as Element?
            )
        }
        // what is written once every round is over follows from every class of the compilation: KSP regenerates an
        // aggregating output, with its originating files, whenever a source changes, is added or is removed
        return Dependencies(aggregating = context.finishingCompilation, sources = sources)
    }

    /**
     * The source files of the originating elements, each once. An element of the classpath has none.
     */
    private fun originatingFiles(originatingElements: Array<out Element>): Array<KSFile> {
        val files = LinkedHashMap<String, KSFile>()
        for (originatingElement in originatingElements) {
            val importingFiles = importingFiles(originatingElement)
            for (file in importingFiles.ifEmpty { listOfNotNull(sourceFile(originatingElement)) }) {
                files.putIfAbsent(file.filePath, file)
            }
        }
        context.visitingImportedClass?.let { importedClass ->
            context.getImportingFiles(importedClass).forEach { files.putIfAbsent(it.filePath, it) }
        }
        return files.values.toTypedArray()
    }

    /**
     * The source file of an element: the file a round recorded for its class or, for a member, for its declaring
     * type or else its owning type, or else the file containing its declaration, read now.
     *
     * An element may come from an earlier round than the one writing the output, or the output may be written once
     * every round is over: KSP2 then refuses to read the symbols of that round (KaInvalidLifetimeOwnerAccessException),
     * so each step is tried on its own. The declaring type of a member is resolved lazily from those symbols, while its
     * owning type is the class it was read from, whose name was computed while the round was valid: the owning type
     * keeps a member's file stable, so the output stays associated with the file the visitor read the member from.
     */
    private fun sourceFile(element: Element): KSFile? {
        return when (element) {
            is ClassElement -> recordedSourceFile { element }
            is MemberElement -> recordedSourceFile { element.declaringType } ?: recordedSourceFile { element.owningType }
            else -> null
        } ?: readOrNull {
            (element as? AbstractKotlinElement<*>)?.nativeType?.element?.containingFile?.also { it.filePath }
        }
    }

    /**
     * The source files importing the class of the element, or the owning type of a member, if it is an imported class.
     */
    private fun importingFiles(element: Element): Collection<KSFile> = readOrNull {
        when (element) {
            is ClassElement -> context.getImportingFiles(element.name)
            is MemberElement -> context.getImportingFiles(element.owningType.name)
            else -> null
        }
    } ?: emptySet()

    private fun recordedSourceFile(type: () -> ClassElement): KSFile? =
        readOrNull { context.getSourceFile(type().name) }

    private fun <T> readOrNull(read: () -> T?): T? {
        return try {
            read()
        } catch (e: RuntimeException) {
            // the symbols the value is read from are invalid: the element names no file through them
            null
        }
    }
}
