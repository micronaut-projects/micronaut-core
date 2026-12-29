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

import com.google.devtools.ksp.KspExperimental
import com.google.devtools.ksp.getClassDeclarationByName
import com.google.devtools.ksp.getJavaClassByName
import com.google.devtools.ksp.processing.Dependencies
import com.google.devtools.ksp.processing.JvmPlatformInfo
import com.google.devtools.ksp.processing.Resolver
import com.google.devtools.ksp.processing.SymbolProcessorEnvironment
import com.google.devtools.ksp.symbol.KSAnnotated
import com.google.devtools.ksp.symbol.KSAnnotation
import com.google.devtools.ksp.symbol.KSClassDeclaration
import com.google.devtools.ksp.symbol.KSDeclaration
import com.google.devtools.ksp.symbol.KSFile
import com.google.devtools.ksp.symbol.KSFunctionDeclaration
import com.google.devtools.ksp.symbol.KSNode
import com.google.devtools.ksp.symbol.KSPropertyAccessor
import com.google.devtools.ksp.symbol.KSPropertyDeclaration
import com.google.devtools.ksp.symbol.KSType
import com.google.devtools.ksp.symbol.KSTypeAlias
import com.google.devtools.ksp.symbol.KSTypeArgument
import com.google.devtools.ksp.symbol.KSTypeParameter
import com.google.devtools.ksp.symbol.KSTypeReference
import com.google.devtools.ksp.symbol.KSValueParameter
import com.google.devtools.ksp.symbol.Origin
import com.google.devtools.ksp.symbol.Variance
import io.micronaut.context.annotation.ClassImport
import io.micronaut.context.visitor.VisitorUtils
import io.micronaut.core.convert.ArgumentConversionContext
import io.micronaut.core.convert.value.MutableConvertibleValues
import io.micronaut.core.convert.value.MutableConvertibleValuesMap
import io.micronaut.core.util.StringUtils
import io.micronaut.expressions.context.DefaultExpressionCompilationContextFactory
import io.micronaut.expressions.context.ExpressionCompilationContextFactory
import io.micronaut.inject.annotation.AbstractAnnotationMetadataBuilder
import io.micronaut.inject.annotation.AnnotationBuilderRegistrations
import io.micronaut.inject.ast.ClassElement
import io.micronaut.inject.ast.Element
import io.micronaut.inject.ast.annotation.AbstractAnnotationElement
import io.micronaut.inject.ast.annotation.ElementAnnotationMetadataFactory
import io.micronaut.inject.ast.beans.BeanElementBuilder
import io.micronaut.inject.visitor.VisitorContext
import io.micronaut.inject.writer.AbstractBeanDefinitionBuilder
import io.micronaut.inject.writer.GeneratedFile
import io.micronaut.kotlin.processing.KotlinNativeElementsHelper
import io.micronaut.kotlin.processing.KotlinOutputVisitor
import io.micronaut.kotlin.processing.annotation.KotlinAnnotationMetadataBuilder
import io.micronaut.kotlin.processing.annotation.KotlinElementAnnotationMetadataFactory
import io.micronaut.kotlin.processing.isCompiledFromSource
import io.micronaut.kotlin.processing.isVisited
import io.micronaut.kotlin.processing.withNestedClasses
import org.objectweb.asm.Type
import java.io.*
import java.lang.annotation.Repeatable
import java.net.URI
import java.nio.file.Files
import java.util.*
import java.util.function.BiConsumer

@OptIn(KspExperimental::class)
internal class KotlinVisitorContext(
    private val environment: SymbolProcessorEnvironment,
    var resolver: Resolver
) : VisitorContext {

    private companion object {
        /**
         * The `-jvm-default` modes emitting no `DefaultImpls` class: `no-compatibility` and the
         * `-Xjvm-default=all` it replaced.
         */
        private val MODES_WITHOUT_DEFAULT_IMPLS = setOf("no-compatibility", "all")
    }

    private val visitorAttributes: MutableConvertibleValues<Any> = MutableConvertibleValuesMap()
    private val elementFactory: KotlinElementFactory = KotlinElementFactory(this)
    private val outputVisitor = KotlinOutputVisitor(environment, this)
    val annotationMetadataBuilder = KotlinAnnotationMetadataBuilder(environment, resolver, this)
    private val elementAnnotationMetadataFactory = KotlinElementAnnotationMetadataFactory(false, annotationMetadataBuilder)
    private val expressionCompilationContextFactory = DefaultExpressionCompilationContextFactory(this)
    val nativeElementsHelper = KotlinNativeElementsHelper(resolver)
    var aggregating: Boolean = false

    /**
     * Whether the visitors are finishing: every round is over, the beans added from
     * [io.micronaut.inject.visitor.TypeElementVisitor.finishCompilation] are written, and no bean can be added anymore.
     */
    var finishing: Boolean = false

    /**
     * Whether the compilation is finishing: every round is over, and what is written now, from
     * [io.micronaut.inject.visitor.TypeElementVisitor.finishCompilation], follows from every class of the
     * compilation. It is written as an aggregating output of its originating files, so that KSP regenerates it, with
     * those files, whenever a source of the compilation changes.
     */
    var finishingCompilation: Boolean = false
    private val beanDefinitionBuilders: MutableList<AbstractBeanDefinitionBuilder> = ArrayList()

    /**
     * The source file of each class a round processed, by binary name. It outlives the round: an aggregating
     * visitor often writes its outputs in a later round or once every round is over, when KSP2 may have invalidated
     * the symbols of the round the class came from, and so its containing file can no longer be read from them.
     */
    private val sourceFiles: MutableMap<String, KSFile> = HashMap()

    /**
     * The source files of the classes importing a compiled class with [ClassImport], by the binary name of the
     * imported class. Every one of them is an origin of what is generated for it, so that it is generated again from
     * the others when one is removed. KSP reports the class file of a compiled class as its containing file, which is
     * no source of the compilation.
     */
    private val importingFiles: MutableMap<String, MutableSet<KSFile>> = HashMap()

    /**
     * The binary name of the imported class being visited, if any: what a visitor writes meanwhile follows from it,
     * whichever originating elements it names.
     */
    var visitingImportedClass: String? = null

    /**
     * How many outputs were requested and beans added so far, to tell whether a visit produced anything.
     */
    var outputCount: Int = 0

    /*
     * Memos for the three call sites that between them drive 91% of all KSP type resolutions.
     *
     * Every KSTypeReference.resolve() allocates a fresh KaType, which KSP wraps in a fresh
     * KSTypeImpl and retains for the rest of the round — its memo is keyed on object identity and
     * the Analysis API does not intern types, so it never hits. Measured on a generated 40-element
     * module: 545,280 resolutions, all of them from micronaut frames, against 884 distinct types.
     * The split was getBinaryName 205,184, getTypeForAnnotation 202,368 and
     * getRepeatableContainerNameForType 89,600.
     *
     * All three are pure functions of a declaration or an annotation, so asking once per round is
     * equivalent to asking every time. Keying on the KSP node is sound here, unlike keying on a
     * type: declarations and annotations are memoized on the underlying KaSymbol, which the
     * Analysis API does intern (KSClassDeclarationImpl's cache peaks at 272 entries for this
     * module, against 161,699 for KSTypeImpl). These live on the visitor context because it is
     * rebuilt per round, which is exactly the lifetime of the symbols they hold.
     */
    private val binaryNameCache: MutableMap<KSDeclaration, String> = HashMap()
    private val annotationTypeCache: MutableMap<KSAnnotation, KSClassDeclaration> = HashMap()
    private val repeatableContainerCache: MutableMap<KSAnnotated, String?> = HashMap()

    fun getRepeatableContainerNameForType(annotationType: KSAnnotated): String? =
        repeatableContainerCache.getOrCache(annotationType) {
            computeRepeatableContainerNameForType(annotationType)
        }

    private fun computeRepeatableContainerNameForType(annotationType: KSAnnotated): String? {
        val name = Repeatable::class.java.name
        val repeatable = annotationType.annotations.find {
            // Resolve through getAnnotationTypeName so that Kotlin's @JvmRepeatable,
            // a typealias for java.lang.annotation.Repeatable, is detected as well
            getAnnotationTypeName(it) == name
        }
        if (repeatable != null) {
            val value = repeatable.arguments.find { it.name?.asString() == "value" }?.value
            if (value != null) {
                val declaration = getClassDeclaration((value as KSType).declaration)
                return getBinaryName(declaration)
            }
        }
        return null
    }

    /*
     * The Resolver calls left uncached after the first pass. A CPU profile of :app:kspKotlin showed
     * every remaining hot path bottoming out in KaFirSessionProvider.getAnalysisSession, reached
     * through these two: Resolver.getJvmName (1.8% of the build, via the getBinaryName overloads
     * for functions and property accessors) and Resolver.getClassDeclarationByName (1.26% via
     * KotlinClassElement.isAssignable, 2.2% via getClassElement, plus getAnnotationMirror). Both are
     * pure functions of a declaration or a name.
     */
    private val jvmNameCache: MutableMap<KSAnnotated, String?> = HashMap()
    private val classByNameCache: MutableMap<String, KSClassDeclaration?> = HashMap()

    // The source files read to find context parameters, which KSP does not expose
    private val contextParameters = KotlinContextParameters()

    /**
     * Whether a function or property declares Kotlin context parameters. KSP leaves them out of the
     * parameters it reports, see [KotlinContextParameters].
     *
     * @param declaration The function or property
     * @return `true` if its source declares context parameters
     */
    fun hasContextParameters(declaration: KSDeclaration) = contextParameters.declares(declaration)

    fun getBinaryName(function: KSFunctionDeclaration): String {
        val binaryName = jvmNameCache.getOrCache(function) {
            resolver.getJvmName(function)
        }

        return requireNotNull(binaryName) { "A JVM name for the function [$function] cannot be resolved." }
    }

    fun getBinaryName(property: KSPropertyAccessor): String {
        val binaryName = jvmNameCache.getOrCache(property) {
            resolver.getJvmName(property)
        }

        return requireNotNull(binaryName) { "A JVM name for the property [$property] cannot be resolved." }
    }

    /**
     * Records the source file of a class of the round, so that outputs written later can name it as an originating
     * file.
     *
     * @param declaration a class of the round's sources
     * @param file the file that declares it
     */
    fun recordSourceFile(declaration: KSClassDeclaration, file: KSFile) {
        // KSP reads the path of an originating file when it associates the file with an output: read it while the
        // round's symbols are valid, since KSP2 computes it lazily
        file.filePath
        sourceFiles[getBinaryName(declaration)] = file
    }

    /**
     * @param className the binary name of a class
     * @return the source file of the class, if a round processed it
     */
    fun getSourceFile(className: String): KSFile? = sourceFiles[className]

    /**
     * @param className the binary name of a class
     * @return the source files importing the class, none if it is not an imported compiled class
     */
    fun getImportingFiles(className: String): Set<KSFile> = importingFiles[className] ?: emptySet()

    fun getBinaryName(declaration: KSDeclaration) =
        binaryNameCache.getOrPut(declaration) { computeBinaryName(declaration) }

    private fun computeBinaryName(decl: KSDeclaration): String {
        val declaration = enclosingDeclaration(decl)
        val mappedName = mapQualifiedNameToJava(declaration)
        if (mappedName != null) {
            if (declaration is KSClassDeclaration && declaration.parentDeclaration is KSClassDeclaration) {
                // The mapped name is canonical (for example java.util.Map.Entry), but bytecode needs the binary name.
                return computeClassBinaryName(declaration) ?: mappedName
            }
            return mappedName
        }
        if (declaration.qualifiedName == null) {
            return "java.lang.Object" // Anonymous
        }
        val mappedClassName = mapQualifiedNameToJava(getClassDeclaration(declaration))
        if (mappedClassName != null) {
            return mappedClassName
        }
        if (declaration is KSClassDeclaration) {
            val classBinaryName = computeClassBinaryName(declaration)
            if (classBinaryName != null) {
                return classBinaryName
            }
        }
        if (declaration is KSTypeAlias) {
            return declaration.name.asString()
        }
        return if (declaration.origin != Origin.SYNTHETIC) {
            computeName(declaration)
        } else {
            declaration.simpleName.asString()
        }
    }

    /**
     * A function is named after the class that declares it, so resolve to the parent when there is one.
     */
    private fun enclosingDeclaration(declaration: KSDeclaration): KSDeclaration =
        if (declaration is KSFunctionDeclaration) {
            declaration.parentDeclaration ?: declaration
        } else {
            declaration
        }

    /**
     * The declaration's qualified name mapped to its Java counterpart, or `null` if it has no
     * qualified name or no mapping exists.
     */
    private fun mapQualifiedNameToJava(declaration: KSDeclaration): String? {
        val qualifiedName = declaration.qualifiedName ?: return null
        return resolver.mapKotlinNameToJava(qualifiedName)?.asString()
    }

    /**
     * The binary name derived from a class declaration's JVM signature, or `null` if it has none.
     */
    private fun computeClassBinaryName(declaration: KSClassDeclaration): String? {
        if (declaration.qualifiedName?.asString() == "kotlin.Unit") {
            return "kotlin.Unit"
        }
        val signature = resolver.mapToJvmSignature(declaration) ?: return null
        return Type.getType(signature).className
    }

    private fun computeName(declaration: KSDeclaration): String {
        val className = StringBuilder(declaration.packageName.asString())
        val hierarchy = mutableListOf(declaration)
        var parentDeclaration = declaration.parentDeclaration
        while (parentDeclaration is KSClassDeclaration) {
            hierarchy.add(0, parentDeclaration)
            parentDeclaration = parentDeclaration.parentDeclaration
        }
        hierarchy.joinTo(className, "$", ".")
        return className.toString()
    }

    internal fun getClassDeclaration(annotated: KSAnnotated) : KSClassDeclaration {
        when (annotated) {
            is KSType -> {
                return getClassDeclaration(annotated.declaration)
            }
            is KSClassDeclaration -> {
                return annotated
            }
            is KSTypeReference -> {
                return getClassDeclaration(annotated.resolve().declaration)
            }
            is KSTypeParameter -> {
                return resolveDeclaration(annotated.bounds.firstOrNull()?.resolve()?.declaration)
            }
            is KSTypeArgument -> {
                return resolveDeclaration(annotated.type?.resolve()?.declaration)
            }
            is KSTypeAlias -> {
                val declaration = annotated.type.resolve().declaration
                return getClassDeclaration(declaration)
            }
            is KSValueParameter -> {
                val p = annotated.parent
                if (p is KSDeclaration) {
                    return getClassDeclaration(p)
                } else {
                    return resolver.getJavaClassByName(Object::class.java.name)!!
                }
            }
            is KSFunctionDeclaration -> {
                val parentDeclaration = annotated.parentDeclaration
                if (parentDeclaration != null) {
                    return getClassDeclaration(parentDeclaration)
                }
                return resolver.getJavaClassByName(Object::class.java.name)!!
            }
            is KSPropertyDeclaration -> {
                val parentDeclaration = annotated.parentDeclaration
                if (parentDeclaration != null) {
                    return getClassDeclaration(parentDeclaration)
                }
                return resolver.getJavaClassByName(Object::class.java.name)!!
            }
            else -> {
                return resolver.getJavaClassByName(Object::class.java.name)!!
            }
        }
    }

    /**
     * Expands the use of a type alias to the type the alias stands for. KSP reports the use of an alias as a type
     * declared by the alias, carrying the arguments and the nullability written at the use, so the arguments of an
     * alias of `Array<String>`, the `?` of an alias of `String?` and the order of the arguments of an alias that
     * renames or reorders them are only found in the type the alias expands to. Aliases of aliases are expanded
     * until a type that is not an alias is reached.
     *
     * @param type The type
     * @return The type, or the type its alias expands to
     */
    internal fun expandTypeAlias(type: KSType): KSType {
        var expanded = type
        while (true) {
            val alias = expanded.declaration as? KSTypeAlias ?: return expanded
            var target = alias.type.resolve()
            if (alias.typeParameters.isNotEmpty() && alias.typeParameters.size == expanded.arguments.size) {
                val substitutions = alias.typeParameters.map { it.name.asString() }.zip(expanded.arguments).toMap()
                target = substituteTypeArguments(target, substitutions)
            }
            expanded = if (expanded.isMarkedNullable) target.makeNullable() else target
        }
    }

    private fun substituteTypeArguments(type: KSType, substitutions: Map<String, KSTypeArgument>): KSType {
        val declaration = type.declaration
        if (declaration is KSTypeParameter) {
            val substitution = substitutions[declaration.name.asString()]?.type?.resolve() ?: return type
            return if (type.isMarkedNullable) substitution.makeNullable() else substitution
        }
        if (type.arguments.isEmpty()) {
            return type
        }
        return type.replace(type.arguments.map { substituteTypeArgument(it, substitutions) })
    }

    private fun substituteTypeArgument(argument: KSTypeArgument, substitutions: Map<String, KSTypeArgument>): KSTypeArgument {
        val argumentType = argument.type?.resolve() ?: return argument
        val argumentDeclaration = argumentType.declaration
        val substitution = if (argumentDeclaration is KSTypeParameter) substitutions[argumentDeclaration.name.asString()] else null
        if (substitution != null && (substitution.variance == Variance.STAR || substitution.type == null)) {
            // The alias is used with a star projection: List<*> for an alias of List<T>
            return substitution
        }
        val variance = if (substitution != null && argument.variance == Variance.INVARIANT) substitution.variance else argument.variance
        val substituted = substituteTypeArguments(argumentType, substitutions)
        return if (substituted === argumentType && variance == argument.variance) {
            argument
        } else {
            resolver.getTypeArgument(resolver.createKSTypeReferenceFromKSType(substituted), variance)
        }
    }

    @OptIn(KspExperimental::class)
    private fun resolveDeclaration(declaration: KSDeclaration?): KSClassDeclaration {
        return if (declaration is KSClassDeclaration) {
            declaration
        } else {
            resolver.getJavaClassByName(Object::class.java.name)!!
        }
    }

    /** Memoized [Resolver.getClassDeclarationByName]. */
    fun classDeclarationByName(name: String): KSClassDeclaration? =
        classByNameCache.getOrCache(name) {
            resolver.getClassDeclarationByName(name)
        }

    private inline fun <K, V : Any> MutableMap<K, V?>.getOrCache(key: K, block: () -> V?): V? {
        if (containsKey(key)) {
            return get(key)
        }

        val value = block()
        this[key] = value
        return value
    }

    /**
     * Whether the sources of this compilation emit a `DefaultImpls` class for their interfaces,
     * which is where the synthetic `$default` method of an interface method with default
     * arguments then lives.
     *
     * Only the modes in [MODES_WITHOUT_DEFAULT_IMPLS] drop `DefaultImpls`; every other mode emits
     * it, including `enable`, which emits the `$default` method on the interface as well. A
     * compilation reporting no JVM platform at all is therefore taken to emit it, which is also
     * what KSP's own default mode of `disable` would say.
     */
    val hasDefaultImpls: Boolean by lazy {
        environment.platforms
            .filterIsInstance<JvmPlatformInfo>()
            .none { it.jvmDefaultMode in MODES_WITHOUT_DEFAULT_IMPLS }
    }

    val extraOpenAnnotations: Array<String> by lazy {
        var allOpenAnnotations = environment.options["kotlin.allopen.annotations"]
        if (allOpenAnnotations.isNullOrEmpty()) {
            allOpenAnnotations = System.getProperty("kotlin.allopen.annotations")
        }
        if (allOpenAnnotations == null) {
            allOpenAnnotations = ""
        }
        allOpenAnnotations.split(",", "|").toTypedArray()
    }

    /**
     * Forgets the symbols remembered for the current round, so that they are looked up again: with a new resolver,
     * and once every round is over, before the visitors finish the compilation and look the classes up by name.
     */
    fun clearSymbolCaches() {
        binaryNameCache.clear()
        annotationTypeCache.clear()
        repeatableContainerCache.clear()
        jvmNameCache.clear()
        classByNameCache.clear()
        annotationMetadataBuilder.clearProcessedAnnotationTypes()
        nativeElementsHelper.clearCaches()
    }

    fun updateResolver(resolver: Resolver) {
        // A new resolver means a new round and a new Analysis API session, and this context is
        // reused across that boundary rather than rebuilt. Every memo below holds symbols from the
        // old session, so they must go: reading one afterwards throws
        // KaInvalidLifetimeOwnerAccessException ("PSI has changed since creation"). The
        // node-keyed memos would merely miss, since the nodes are new objects, but classByNameCache
        // and the builder's remembered annotation types are keyed on a String and would hit and hand
        // back a dead declaration.
        clearSymbolCaches()
        this.resolver = resolver
        annotationMetadataBuilder.resolver = resolver
        nativeElementsHelper.resolver = resolver
    }

    override fun getLanguage() = VisitorContext.Language.KOTLIN

    override fun <T : Any> get(
        name: CharSequence,
        conversionContext: ArgumentConversionContext<T>
    ): Optional<T> {
        return visitorAttributes.get(name, conversionContext)
    }

    override fun names(): MutableSet<String> {
        return visitorAttributes.names()
    }

    override fun values(): MutableCollection<Any> {
        return visitorAttributes.values()
    }

    override fun put(key: CharSequence, value: Any?): MutableConvertibleValues<Any> {
        visitorAttributes.put(key, value)
        return this
    }

    override fun remove(key: CharSequence): MutableConvertibleValues<Any> {
        visitorAttributes.remove(key)
        return this
    }

    override fun clear(): MutableConvertibleValues<Any> {
        visitorAttributes.clear()
        return this
    }

    override fun getClassElement(name: String): Optional<ClassElement> {
        var declaration = classDeclarationByName(name)
        if (declaration == null) {
            declaration = classDeclarationByName(
                name.replace(".$", ".")
                    .replace('$', '.')
            )
        }
        return Optional.ofNullable(declaration)
            .map(elementFactory::newClassElement)
    }

    @OptIn(KspExperimental::class)
    override fun getClassElements(
        aPackage: String,
        vararg stereotypes: String
    ): Array<ClassElement> {
        val includeAll = stereotypes.isEmpty() || stereotypes.contentEquals(arrayOf("*"))
        return resolver.getDeclarationsFromPackage(aPackage)
            .filterIsInstance<KSClassDeclaration>()
            .flatMap { it.withNestedClasses() }
            .map { declaration -> elementFactory.newClassElement(declaration) }
            .filter { classElement -> includeAll || stereotypes.any(classElement::hasStereotype) }
            .toList()
            .toTypedArray()
    }

    /**
     * Collects the classes the given classes import with [ClassImport]. A class that is not visited neither imports
     * others nor is imported.
     *
     * @param importers The classes of the round that can import others
     * @return The imported classes, each once
     */
    fun collectImportedClasses(importers: Iterable<KSClassDeclaration>): List<KotlinClassElement> {
        val importedClasses = LinkedHashMap<String, KotlinClassElement>()
        for (importer in importers) {
            for (imported in findImportedClasses(importer)) {
                importedClasses.putIfAbsent(imported.name, imported)
                recordImportingFile(imported, importer)
            }
        }
        return importedClasses.values.toList()
    }

    private fun findImportedClasses(importer: KSClassDeclaration): List<KotlinClassElement> {
        if (!importer.isVisited()) {
            return emptyList()
        }
        val importerElement = elementFactory.newClassElement(importer)
        if (!importerElement.hasAnnotation(ClassImport::class.java) && !importerElement.hasAnnotation(ClassImport.Repeated::class.java)) {
            return emptyList()
        }
        return VisitorUtils.collectImportedElements(importerElement, this)
            .filterIsInstance<KotlinClassElement>()
            .filter { it.declaration.isVisited() }
    }

    private fun recordImportingFile(imported: KotlinClassElement, importer: KSClassDeclaration) {
        val importingFile = importer.containingFile
        if (importingFile != null && !imported.declaration.isCompiledFromSource()) {
            // read while the round's symbols are valid, see recordSourceFile
            importingFile.filePath
            importingFiles.getOrPut(imported.name) { LinkedHashSet() }.add(importingFile)
        }
    }

    fun getTypeForAnnotation(annotationMirror: KSAnnotation): KSClassDeclaration =
        annotationTypeCache.getOrPut(annotationMirror) {
            resolveTypeForAnnotation(annotationMirror)
        }

    private fun resolveTypeForAnnotation(annotationMirror: KSAnnotation): KSClassDeclaration {
        val annotationType = annotationMirror.annotationType.resolve()
        val annotationDeclaration = annotationType.declaration
        return getClassDeclaration(annotationDeclaration)
    }

    fun getAnnotationTypeName(annotationMirror: KSAnnotation): String {
        val type = getTypeForAnnotation(annotationMirror)
        return getBinaryName(type)
    }

    override fun getServiceEntries(): MutableMap<String, MutableSet<String>> {
        return outputVisitor.serviceEntries
    }

    override fun visitClass(classname: String, vararg originatingElements: Element): OutputStream {
        return outputVisitor.visitClass(classname, *originatingElements)
    }

    override fun visitServiceDescriptor(type: String, classname: String) {
        outputVisitor.visitServiceDescriptor(type, classname)
    }

    override fun visitServiceDescriptor(
        type: String,
        classname: String,
        originatingElement: Element
    ) {
        outputVisitor.visitServiceDescriptor(type, classname, originatingElement)
    }

    /**
     * Writes the service entry of a generated class, see [KotlinOutputVisitor.visitServiceEntry].
     */
    fun visitServiceEntry(type: String, classname: String, originatingElements: Array<out Element>) {
        outputVisitor.visitServiceEntry(type, classname, originatingElements)
    }

    override fun visitMetaInfFile(
        path: String,
        vararg originatingElements: Element
    ): Optional<GeneratedFile> {
        return outputVisitor.visitMetaInfFile(path, *originatingElements)
    }

    override fun visitGeneratedFile(path: String): Optional<GeneratedFile> {
        return outputVisitor.visitGeneratedFile(path)
    }

    override fun visitGeneratedFile(path: String, vararg originatingElements: Element): Optional<GeneratedFile> {
        return outputVisitor.visitGeneratedFile(path, *originatingElements)
    }

    override fun visitGeneratedSourceFile(packageName: String, fileNameWithoutExtension: String, vararg originatingElements: Element): Optional<GeneratedFile> {
        return outputVisitor.visitGeneratedSourceFile(packageName, fileNameWithoutExtension, *originatingElements)
    }

    override fun finish() {
        outputVisitor.finish()
    }

    override fun registerBean(beanType: ClassElement, vararg originatingElements: Element): BeanElementBuilder {
        AbstractBeanDefinitionBuilder.requireOriginatingElements(beanType, *originatingElements)
        val builder = addAssociatedBean(originatingElements[0], beanType)
        builder.addOriginatingElements(*originatingElements)
        return builder
    }

    /**
     * Adds a bean of the given type, originating from the given element.
     *
     * @param originatingElement The originating element
     * @param beanType The bean type
     * @return The bean builder
     */
    fun addAssociatedBean(originatingElement: Element, beanType: ClassElement): KotlinBeanDefinitionBuilder =
        KotlinBeanDefinitionBuilder(
            originatingElement,
            beanType,
            if (beanType is AbstractAnnotationElement) beanType.elementAnnotationMetadataFactory else elementAnnotationMetadataFactory,
            this
        )

    internal fun addBeanDefinitionBuilder(builder: KotlinBeanDefinitionBuilder) {
        beanDefinitionBuilders.add(builder)
        outputCount++
    }

    /**
     * @return The bean definition builders added since the last call
     */
    fun takeBeanElementBuilders(): List<AbstractBeanDefinitionBuilder> {
        val current = ArrayList(beanDefinitionBuilders)
        beanDefinitionBuilders.clear()
        return current
    }

    override fun getClassElement(
        name: String,
        annotationMetadataFactory: ElementAnnotationMetadataFactory
    ): Optional<ClassElement> {
        var declaration = resolver.getClassDeclarationByName(name)
        if (declaration == null) {
            declaration = resolver.getClassDeclarationByName(name.replace('$', '.'))
        }
        return Optional.ofNullable(declaration)
            .map { elementFactory.newClassElement(it, annotationMetadataFactory) }
    }

    override fun getElementFactory(): KotlinElementFactory = elementFactory

    override fun getElementAnnotationMetadataFactory(): ElementAnnotationMetadataFactory {
        return elementAnnotationMetadataFactory
    }

    override fun getExpressionCompilationContextFactory(): ExpressionCompilationContextFactory {
        return expressionCompilationContextFactory
    }

    // a context is created per round, the environment is shared by the rounds
    override fun getAnnotationBuilderRegistrations(): AnnotationBuilderRegistrations =
        AnnotationBuilderRegistrations.forCompilation(environment)

    override fun getAnnotationMetadataBuilder(): AbstractAnnotationMetadataBuilder<*, *> {
        return annotationMetadataBuilder
    }

    override fun getOptions(): Map<String, String> {
        return environment.options
    }

    override fun info(message: String, element: Element?) {
        printMessage(message, environment.logger::info, element)
    }

    fun info(message: String, element: KSNode?) {
        printMessage(message, environment.logger::info, element)
    }

    override fun info(message: String) {
        printMessage(message, environment.logger::info, null as KSNode?)
    }

    override fun fail(message: String, element: Element?) {
        printMessage(message, environment.logger::error, element)
    }

    fun fail(message: String, element: KSNode?) {
        printMessage(message, environment.logger::error, element)
    }

    override fun warn(message: String, element: Element?) {
        printMessage(message, environment.logger::warn, element)
    }

    fun warn(message: String, element: KSNode?) {
        printMessage(message, environment.logger::warn, element)
    }

    private fun printMessage(
        message: String,
        logger: BiConsumer<String, KSNode?>,
        element: Element?
    ) {
        if (element is AbstractKotlinElement<*>) {
            val el = element.nativeType.element
            printMessage(message, logger, el)
        } else {
            printMessage(message, logger, null as KSNode?)
        }
    }

    private fun printMessage(
        message: String,
        logger: BiConsumer<String, KSNode?>,
        element: KSNode?
    ) {
        if (StringUtils.isNotEmpty(message)) {
            logger.accept(message, element)
        }
    }

    open class KspGeneratedFile(
        environment: SymbolProcessorEnvironment,
        elements: MutableList<String>,
        dependencies: Dependencies
    ) : GeneratedFile {

        private val file: File

        init {
            val fileName = elements.removeAt(elements.size - 1)
            val prevFiles = ArrayList(environment.codeGenerator.generatedFile)
            environment.codeGenerator.createNewFile(
                dependencies,
                elements.joinToString("."),
                fileName.substringBeforeLast('.'),
                fileName.substringAfterLast('.', "")
            ).close() // Create an empty file first to find the actual file location
            val newFiles = ArrayList(environment.codeGenerator.generatedFile)
            newFiles.removeAll(prevFiles)
            if (newFiles.size != 1) {
                throw IllegalStateException("Expected to find one file!")
            }
            file = newFiles[0]
        }

        override fun toURI(): URI {
            return file.toURI()
        }

        override fun getName(): String {
            return file.name
        }

        override fun openInputStream(): InputStream {
            return Files.newInputStream(file.toPath())
        }

        override fun openOutputStream(): OutputStream {
            return Files.newOutputStream(file.toPath())
        }

        override fun openReader(): Reader {
            return file.reader()
        }

        override fun getTextContent(): CharSequence {
            return file.readText()
        }

        override fun openWriter(): Writer {
            return OutputStreamWriter(openOutputStream())
        }

    }

}
