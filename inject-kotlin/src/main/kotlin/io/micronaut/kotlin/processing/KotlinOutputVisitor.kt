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
import io.micronaut.inject.ast.Element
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
        // Aggregating outputs are often written in finish(), when KSP2 may have already
        // invalidated PSI. Avoid ALL_FILES / originating KSFiles here — empty sources +
        // aggregating is enough (anyChangesWildcard). See #12677.
        if (context.aggregating) {
            return Dependencies(aggregating = true, sources = emptyArray())
        }
        val sources: Array<KSFile> = if (originatingElements.isNotEmpty()) {
            val originatingFiles: MutableList<KSFile> = ArrayList(originatingElements.size)
            for (originatingElement in originatingElements) {
                if (originatingElement is AbstractKotlinElement<*>) {
                    val nativeType = originatingElement.nativeType.element.containingFile
                    if (nativeType is KSFile) {
                        originatingFiles.add(nativeType)
                    }
                }
            }
            originatingFiles.toTypedArray()
        } else {
            context.warn(
                "File $fileName is generated from a non-aggregating visitor and without any originating elements",
                null as Element?
            )
            emptyArray()
        }
        // what is written once every round is over follows from every class of the compilation: KSP regenerates an
        // aggregating output, with its originating files, whenever a source changes, is added or is removed
        return Dependencies(aggregating = context.finishingCompilation, sources = sources)
    }
}
