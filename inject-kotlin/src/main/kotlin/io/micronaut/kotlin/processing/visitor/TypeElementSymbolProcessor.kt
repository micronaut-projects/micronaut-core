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
package io.micronaut.kotlin.processing.visitor

import com.google.devtools.ksp.isConstructor
import com.google.devtools.ksp.isInternal
import com.google.devtools.ksp.processing.Resolver
import com.google.devtools.ksp.processing.SymbolProcessor
import com.google.devtools.ksp.processing.SymbolProcessorEnvironment
import com.google.devtools.ksp.symbol.ClassKind
import com.google.devtools.ksp.symbol.KSAnnotated
import com.google.devtools.ksp.symbol.KSClassDeclaration
import com.google.devtools.ksp.symbol.KSFile
import com.google.devtools.ksp.symbol.KSFunctionDeclaration
import com.google.devtools.ksp.symbol.KSNode
import com.google.devtools.ksp.visitor.KSTopDownVisitor
import io.micronaut.context.annotation.Requires
import io.micronaut.context.annotation.Requires.Sdk
import io.micronaut.core.order.OrderUtil
import io.micronaut.core.util.StringUtils
import io.micronaut.core.version.VersionUtils
import io.micronaut.inject.ast.ClassElement
import io.micronaut.inject.ast.ElementModifier
import io.micronaut.inject.ast.ElementQuery
import io.micronaut.inject.ast.FieldElement
import io.micronaut.inject.ast.MethodElement
import io.micronaut.inject.ast.PropertyElement
import io.micronaut.inject.processing.ProcessingException
import io.micronaut.inject.processing.definition.DefaultElementBeanDefinitionBuilderFactory
import io.micronaut.inject.processing.definition.OutputObjectDef
import io.micronaut.inject.visitor.TypeElementQuery
import io.micronaut.inject.visitor.TypeElementVisitor
import io.micronaut.inject.visitor.VisitorContext
import io.micronaut.inject.visitor.util.ProcessorOptionsSystemProperties
import io.micronaut.inject.writer.AbstractBeanDefinitionBuilder
import io.micronaut.kotlin.processing.beans.BeanDefinitionProcessor
import io.micronaut.kotlin.processing.isCompiledFromSource
import io.micronaut.kotlin.processing.isVisited

internal open class TypeElementSymbolProcessor(private val environment: SymbolProcessorEnvironment) :
    SymbolProcessor {

    private lateinit var loadedVisitors: MutableList<LoadedVisitor>
    private var typeElementVisitors: Collection<TypeElementVisitor<*, *>>? = null
    private lateinit var visitorContext: KotlinVisitorContext
    private val processed: MutableSet<String> = mutableSetOf()

    /**
     * The imported classes visited so far, by name.
     */
    private val importVisits: MutableMap<String, ImportVisit> = HashMap()
    /**
     * The highest number of bean definitions written for each name in a round.
     */
    private val beanNameCounts: MutableMap<String, Int> = HashMap()

    companion object {
        private val SERVICE_LOADER =
            io.micronaut.core.io.service.SoftServiceLoader.load(TypeElementVisitor::class.java)
    }

    open fun newClassElement(
        visitorContext: KotlinVisitorContext,
        classDeclaration: KSClassDeclaration
    ) = visitorContext.elementFactory.newClassElement(
        classDeclaration,
        visitorContext.elementAnnotationMetadataFactory
    )

    override fun process(resolver: Resolver): List<KSAnnotated> {
        // set supported options as system properties to keep compatibility
        // in particular for micronaut-openapi, they are restored once the processing is over
        ProcessorOptionsSystemProperties.apply(environment, environment.options)
        ProcessorOptionsSystemProperties.acquire(environment, this)

        if (typeElementVisitors == null) {
            typeElementVisitors = findTypeElementVisitors()
            loadedVisitors = ArrayList(typeElementVisitors!!.size)
            visitorContext = KotlinVisitorContext(environment, resolver)
            start()
        } else {
            visitorContext.updateResolver(resolver)
        }

        if (loadedVisitors.isNotEmpty()) {

            val classDeclarations = linkedSetOf<KSClassDeclaration>()
            resolver.getAllFiles()
                .flatMap { file: KSFile -> file.declarations }
                .filterIsInstance<KSClassDeclaration>()
                .forEach { collectClassDeclarations(it, classDeclarations) }

            val elements = classDeclarations
                .asSequence()
                .filter { declaration: KSClassDeclaration ->
                    declaration.isVisited()
                }
                .filter {
                    val className = it.qualifiedName?.asString()
                    return@filter if (className == null) {
                        false
                    } else {
                        processed.add(className)
                    }
                }
                .toList()

            if (elements.isNotEmpty()) {
                val importedClasses = collectImportedClasses(elements)
                val classElementsCache: MutableMap<KotlinClassNativeElement, ClassElement> = HashMap()

                // The visitor X with a higher priority should process elements of A before
                // the visitor Y which is processing elements of B but also using elements A

                // Micronaut Data use-case: EntityMapper with a higher priority needs to process entities first
                // before RepositoryMapper is going to process repositories and read entities

                for (loadedVisitor in loadedVisitors) {
                    visitorContext.aggregating = loadedVisitor.visitor.visitorKind == TypeElementVisitor.VisitorKind.AGGREGATING
                    val visitedClassNames: MutableSet<String> = HashSet()
                    for (typeElement in elements) {
                        if (!loadedVisitor.matches(typeElement)) {
                            continue
                        }
                        handlingVisitErrors(loadedVisitor, typeElement) {
                            typeElement.accept(
                                ElementVisitor(
                                    loadedVisitor,
                                    typeElement,
                                    classElementsCache,
                                    visitedClassNames
                                ),
                                "ignore"
                            )
                        }
                    }
                    for (importedClass in importedClasses) {
                        handlingVisitErrors(loadedVisitor, importedClass.declaration) {
                            ElementVisitor(
                                loadedVisitor,
                                importedClass.declaration,
                                classElementsCache,
                                visitedClassNames
                            ).visitImportedClass(importedClass)
                        }
                    }
                }
            }

            for (loadedVisitor in loadedVisitors) {
                visitorContext.aggregating = loadedVisitor.visitor.visitorKind == TypeElementVisitor.VisitorKind.AGGREGATING
                try {
                    loadedVisitor.visitor.finishRound(visitorContext)
                } catch (e: ProcessingException) {
                    BeanDefinitionProcessor.handleProcessingException(environment, e)
                } catch (e: Exception) {
                    environment.logger.error("Error finishing the round of type visitor [${loadedVisitor.visitor}]: ${e.message}")
                    environment.logger.exception(e)
                }
            }
            writeBeanElementBuilders()
        }
        return emptyList()
    }

    /**
     * What the visits of an imported class have covered in the rounds so far.
     */
    private class ImportVisit {
        val annotationNames: MutableSet<String> = HashSet()
        val doneVisitors: MutableSet<LoadedVisitor> = HashSet()
    }

    private inline fun handlingVisitErrors(loadedVisitor: LoadedVisitor, declaration: KSClassDeclaration, visit: () -> Unit) {
        try {
            visit()
        } catch (e: ProcessingException) {
            BeanDefinitionProcessor.handleProcessingException(environment, e)
        } catch (e: Exception) {
            environment.logger.error("Error processing type visitor [${loadedVisitor.visitor}]: ${e.message}", declaration)
            environment.logger.exception(e)
        }
    }

    /**
     * The classes imported by the given classes that are left to visit: a source class no round has visited, or a
     * compiled class no round has visited with the annotations its imports add now.
     */
    private fun collectImportedClasses(elements: List<KSClassDeclaration>): List<KotlinClassElement> =
        try {
            visitorContext.collectImportedClasses(elements)
                .filter { importedClass ->
                    if (importedClass.declaration.isCompiledFromSource()) {
                        val className = importedClass.declaration.qualifiedName?.asString()
                        className != null && processed.add(className)
                    } else {
                        importVisits.getOrPut(importedClass.name) { ImportVisit() }
                            .annotationNames.addAll(importedClass.annotationNames)
                    }
                }
        } catch (e: ProcessingException) {
            BeanDefinitionProcessor.handleProcessingException(environment, e)
            emptyList()
        }

    /**
     * Writes the beans the visitors added with [ClassElement.addAssociatedBean] or [VisitorContext.registerBean].
     */
    private fun writeBeanElementBuilders() {
        val beanDefinitionBuilders = visitorContext.takeBeanElementBuilders()
        if (beanDefinitionBuilders.isEmpty()) {
            return
        }
        // only isolating visitors add beans, and their definitions are written as such, with their originating files
        visitorContext.aggregating = false
        try {
            val beanDefinitionBuilderFactory = DefaultElementBeanDefinitionBuilderFactory(visitorContext)
            // the beans of a round are numbered in the round, and the beans of the compilation after every round
            val outputObjectDefs: List<OutputObjectDef> = if (visitorContext.finishingCompilation) {
                AbstractBeanDefinitionBuilder.build(beanDefinitionBuilders, beanDefinitionBuilderFactory, beanNameCounts)
            } else {
                AbstractBeanDefinitionBuilder.buildRound(beanDefinitionBuilders, beanDefinitionBuilderFactory, beanNameCounts)
            }
            for (outputObjectDef in outputObjectDefs) {
                BeanDefinitionProcessor.write(outputObjectDef, visitorContext, environment)
            }
        } catch (e: ProcessingException) {
            BeanDefinitionProcessor.handleProcessingException(environment, e)
        } catch (e: Exception) {
            environment.logger.error("Unexpected error writing bean definitions: ${e.message ?: e.javaClass.simpleName}")
            environment.logger.exception(e)
        }
    }

    private fun collectClassDeclarations(
        declaration: KSClassDeclaration,
        declarations: MutableSet<KSClassDeclaration>
    ) {
        if (declarations.add(declaration)) {
            // the round's symbols are valid here: record the file, for outputs written in a later round
            declaration.containingFile?.let { visitorContext.recordSourceFile(declaration, it) }
            declaration.declarations
                .filterIsInstance<KSClassDeclaration>()
                .forEach { collectClassDeclarations(it, declarations) }
        }
    }

    override fun finish() {
        try {
            if (!::visitorContext.isInitialized) {
                // no round was processed
                return
            }
            // every round is over, but the classes can still be looked up by name, anew: the beans registered now are
            // written before the visitors finish, as aggregating outputs of their originating files
            visitorContext.clearSymbolCaches()
            visitorContext.finishingCompilation = true
            for (loadedVisitor in loadedVisitors) {
                visitorContext.aggregating = loadedVisitor.visitor.visitorKind == TypeElementVisitor.VisitorKind.AGGREGATING
                try {
                    loadedVisitor.visitor.finishCompilation(visitorContext)
                } catch (e: ProcessingException) {
                    BeanDefinitionProcessor.handleProcessingException(environment, e)
                } catch (e: Exception) {
                    environment.logger.error("Error finishing the compilation of type visitor [${loadedVisitor.visitor}]: ${e.message}")
                    environment.logger.exception(e)
                }
            }
            writeBeanElementBuilders()
            visitorContext.finishingCompilation = false
            visitorContext.finishing = true
            for (loadedVisitor in loadedVisitors) {
                visitorContext.aggregating = loadedVisitor.visitor.visitorKind == TypeElementVisitor.VisitorKind.AGGREGATING
                try {
                    loadedVisitor.visitor.finish(visitorContext)
                } catch (e: ProcessingException) {
                    BeanDefinitionProcessor.handleProcessingException(environment, e)
                } catch (e: Throwable) {
                    environment.logger.error("Error finalizing type visitor  [${loadedVisitor.visitor}]: ${e.message}")
                    environment.logger.exception(e)
                }
            }
            processed.clear()
            visitorContext.finish()
        } finally {
            ProcessorOptionsSystemProperties.release(this)
        }
    }

    override fun onError() {
        ProcessorOptionsSystemProperties.release(this)
    }

    private fun start() {
        for (visitor in typeElementVisitors!!) {
            try {
                loadedVisitors.add(
                    LoadedVisitor(
                        visitor,
                        visitorContext
                    )
                )
            } catch (e: TypeNotPresentException) {
                // ignored, means annotations referenced are not on the classpath
            } catch (e: NoClassDefFoundError) {
            }

        }

        OrderUtil.reverseSort(loadedVisitors)

        for (loadedVisitor in loadedVisitors) {
            try {
                loadedVisitor.visitor.start(visitorContext)
            } catch (e: Throwable) {
                environment.logger.error("Error initializing type visitor [${loadedVisitor.visitor}]: ${e.message}")
            }
        }
    }

    protected open fun findTypeElementVisitors(): Collection<TypeElementVisitor<*, *>> {
        val typeElementVisitors: MutableMap<String, TypeElementVisitor<*, *>> = HashMap(10)
        for (definition in SERVICE_LOADER) {
            if (definition.isPresent) {
                val visitor: TypeElementVisitor<*, *>? = try {
                    definition.load()
                } catch (e: Throwable) {
                    environment.logger.warn("TypeElementVisitor [" + definition.name + "] will be ignored due to loading error: " + e.message)
                    continue
                }
                if (visitor == null || !visitor.isEnabled) {
                    continue
                }
                val requires = visitor.javaClass.getAnnotation(Requires::class.java)
                if (requires != null) {
                    val sdk: Sdk = requires.sdk
                    if (sdk == Sdk.MICRONAUT) {
                        val version: String = requires.version
                        if (StringUtils.isNotEmpty(version) && !VersionUtils.isAtLeastMicronautVersion(
                                version
                            )
                        ) {
                            try {
                                environment.logger.warn("TypeElementVisitor [" + definition.name + "] will be ignored because Micronaut version [" + VersionUtils.MICRONAUT_VERSION + "] must be at least " + version)
                                continue
                            } catch (e: IllegalArgumentException) {
                                // shouldn't happen, thrown when invalid version encountered
                            }
                        }
                    }
                }
                typeElementVisitors[definition.name] = visitor
            }
        }
        return typeElementVisitors.values
    }

    // the no-argument KSTopDownVisitor constructor is deprecated in favor of one taking the processor's API
    // features, which change what KSP reports (backing fields, context parameters): moving to it is a change of its own
    @Suppress("DEPRECATION")
    private inner class ElementVisitor(
        private val loadedVisitor: LoadedVisitor,
        private val classDeclaration: KSClassDeclaration,
        private val classElementsCache: MutableMap<KotlinClassNativeElement, ClassElement>,
        private val visitedClassNames: MutableSet<String>
    ) : KSTopDownVisitor<Any, Any>() {

        override fun visitClassDeclaration(classDeclaration: KSClassDeclaration, data: Any): Any {
            if (classDeclaration.qualifiedName!!.asString() == "kotlin.Any") {
                return data
            }
            if (classDeclaration.classKind == ClassKind.ENUM_ENTRY) {
                return data
            }
            if (classDeclaration == this.classDeclaration) {
                val visitorContext = loadedVisitor.visitorContext
                if (loadedVisitor.matches(classDeclaration)) {
                    val classElement = classElementsCache.computeIfAbsent(KotlinClassNativeElement(classDeclaration)) { _ ->
                        newClassElement(
                            visitorContext,
                            classDeclaration
                        )
                    }
                    visitClass(classElement as KotlinClassElement, loadedVisitor.visitor.query())
                    visitInnerClasses(classElement)
                }
            }
            return data
        }

        /**
         * Visits a class imported with [io.micronaut.context.annotation.ClassImport]. Its nested classes are visited
         * only if they are imported too.
         */
        fun visitImportedClass(classElement: KotlinClassElement) {
            val doneVisitors = importVisits.getOrPut(classElement.name) { ImportVisit() }.doneVisitors
            if (!doneVisitors.contains(loadedVisitor) && loadedVisitor.matchesImported(classElement)) {
                visitorContext.visitingImportedClass = classElement.name
                val outputCount = visitorContext.outputCount
                try {
                    visitClass(classElement, loadedVisitor.visitor.query())
                } finally {
                    visitorContext.visitingImportedClass = null
                    // A visitor of every class that produced nothing can still act on the annotations of a later
                    // import. Any other is done: KSP fails on a file written twice.
                    if (!loadedVisitor.visitsEveryClass() || visitorContext.outputCount != outputCount) {
                        doneVisitors.add(loadedVisitor)
                    }
                }
            }
        }

        private fun visitInnerClasses(classElement: ClassElement, processed: MutableSet<String> = HashSet()) {
            val innerClassQuery = ElementQuery.ALL_INNER_CLASSES.modifiers { it.contains(ElementModifier.PUBLIC) }
            classElement.getEnclosedElements(innerClassQuery).forEach {
                val visitor = loadedVisitor.visitor
                val kspClassElement: KotlinClassElement = it as KotlinClassElement
                val declaration = kspClassElement.declaration
                if (processed.add(it.name) && declaration.isVisited()) {
                    if (loadedVisitor.matches(declaration)) {
                        visitClass(it, visitor.query())
                    }
                    visitInnerClasses(it, processed)
                }
            }
        }

        private fun visitClass(classElement: KotlinClassElement, query: TypeElementQuery) {
            if (!visitedClassNames.add(classElement.name)) {
                return
            }
            try {
                loadedVisitor.visitor.visitClass(classElement, visitorContext)
            } catch (e: Exception) {
                throw ProcessingException(classElement, e.message, e)
            }
            if (query.includesConstructors()) {
                classElement.declaration.getAllFunctions()
                    .filter { it.isConstructor() && !it.isInternal() }
                    .forEach {
                        visitConstructor(classElement, it)
                    }
            }
            val visitedFields = HashSet<String>()
            if (query.includesFields() || query.includesMethods()) {
                val properties = classElement.syntheticBeanProperties
                for (property in properties) {
                    try {
                        visitNativeProperty(property, visitedFields)
                    } catch (e: Exception) {
                        throw ProcessingException(property, e.message, e)
                    }
                }
            }
            val includesFields = query.includesFields() || query.includesEnumConstants()
            val includesMethods: Boolean = query.includesMethods()
            val elements = if (includesMethods && includesFields) {
                classElement.getEnclosedElements(ElementQuery.ALL_FIELD_AND_METHODS)
            } else if (includesMethods) {
                classElement.getEnclosedElements(ElementQuery.ALL_METHODS)
            } else if (includesFields) {
                classElement.getEnclosedElements(ElementQuery.ALL_FIELDS)
            } else {
                listOf()
            }
            for (memberElement in elements) {
                when (memberElement) {
                    is FieldElement -> {
                        if (query.includesFields() && !visitedFields.contains(memberElement.name)) {
                            visitField(memberElement)
                        }
                    }

                    is MethodElement -> {
                        if (query.includesMethods()) {
                            visitMethod(memberElement)
                        }
                    }
                }
            }
        }

        private fun visitMethod(memberElement: MethodElement) {
            val visitor = loadedVisitor.visitor
            val visitorContext = loadedVisitor.visitorContext
            if (loadedVisitor.matches(memberElement)) {
                try {
                    visitor.visitMethod(memberElement, visitorContext)
                } catch (e: Exception) {
                    throw ProcessingException(memberElement, e.message, e)
                }
            }
        }

        private fun visitField(memberElement: FieldElement) {
            val visitor = loadedVisitor.visitor
            val visitorContext = loadedVisitor.visitorContext
            if (loadedVisitor.matches(memberElement)) {
                try {
                    visitor.visitField(memberElement, visitorContext)
                } catch (e: Exception) {
                    throw ProcessingException(memberElement, e.message, e)
                }
            }
        }

        private fun visitConstructor(classElement: ClassElement, ctor: KSFunctionDeclaration) {
            val visitor = loadedVisitor.visitor
            val visitorContext = loadedVisitor.visitorContext
            val ctorElement = visitorContext.elementFactory.newConstructorElement(
                classElement,
                ctor,
                visitorContext.elementAnnotationMetadataFactory
            )
            if (loadedVisitor.matches(ctorElement)) {
                try {
                    visitor.visitConstructor(ctorElement, visitorContext)
                } catch (e: Exception) {
                    throw ProcessingException(ctorElement, e.message, e)
                }
            }
        }

        fun visitNativeProperty(propertyNode: PropertyElement, visitedFields: MutableSet<String>) {
            val visitor = loadedVisitor.visitor
            val visitorContext = loadedVisitor.visitorContext
            if (loadedVisitor.matches(propertyNode)) {
                propertyNode.field.ifPresent {
                    visitor.visitField(it, visitorContext)
                    visitedFields.add(it.name)
                }
                // visit synthetic getter/setter methods
                propertyNode.writeMethod.ifPresent {
                    visitor.visitMethod(it, visitorContext)
                }
                propertyNode.readMethod.ifPresent {
                    visitor.visitMethod(it, visitorContext)
                }
            }
        }

        override fun defaultHandler(node: KSNode, data: Any): Any {
            return data
        }

    }
}
