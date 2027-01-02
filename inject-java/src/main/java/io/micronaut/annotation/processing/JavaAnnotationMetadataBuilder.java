/*
 * Copyright 2017-2020 original authors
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
package io.micronaut.annotation.processing;

import io.micronaut.annotation.processing.visitor.JavaVisitorContext;
import io.micronaut.core.annotation.AnnotationClassValue;
import io.micronaut.core.annotation.AnnotationMetadata;
import io.micronaut.core.annotation.AnnotationUtil;
import io.micronaut.core.annotation.Internal;
import org.jspecify.annotations.Nullable;
import io.micronaut.core.convert.ConversionService;
import io.micronaut.core.reflect.ClassUtils;
import io.micronaut.core.reflect.ReflectionUtils;
import io.micronaut.core.util.CollectionUtils;
import io.micronaut.core.util.StringUtils;
import io.micronaut.inject.annotation.AbstractAnnotationMetadataBuilder;
import io.micronaut.inject.processing.JavaModelUtils;
import io.micronaut.inject.visitor.VisitorContext;

import javax.annotation.processing.Messager;
import javax.lang.model.element.AnnotationMirror;
import javax.lang.model.element.AnnotationValue;
import javax.lang.model.element.Element;
import javax.lang.model.element.ElementKind;
import javax.lang.model.element.ExecutableElement;
import javax.lang.model.element.RecordComponentElement;
import javax.lang.model.element.TypeElement;
import javax.lang.model.element.VariableElement;
import javax.lang.model.type.ArrayType;
import javax.lang.model.type.DeclaredType;
import javax.lang.model.type.NullType;
import javax.lang.model.type.PrimitiveType;
import javax.lang.model.type.TypeKind;
import javax.lang.model.type.TypeMirror;
import javax.lang.model.util.AbstractAnnotationValueVisitor8;
import javax.lang.model.util.Elements;
import javax.lang.model.util.Types;
import javax.tools.Diagnostic;
import javax.tools.JavaFileObject;
import java.lang.annotation.Annotation;
import java.lang.annotation.Repeatable;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.reflect.Array;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;

/**
 * A {@link io.micronaut.core.annotation.AnnotationMetadata} for builder for Java to be used at compile time.
 *
 * @author Graeme Rocher
 * @since 1.0
 */
public class JavaAnnotationMetadataBuilder extends AbstractAnnotationMetadataBuilder<Element, AnnotationMirror> {

    private static final String NO_REPEATABLE = "";

    private final Elements elementUtils;
    private final Messager messager;
    private final ModelUtils modelUtils;
    private final JavaNativeElementsHelper nativeElementsHelper;
    private final JavaVisitorContext visitorContext;
    private final Map<Element, Map<Element, AnnotationValue>> defaultValuesCache = new HashMap<>();
    private final Map<Element, Map<Element, AnnotationValue>> defaultValuesIncludingEmptyCache = new HashMap<>();
    private final Map<Element, RetentionPolicy> retentionPolicyCache = new HashMap<>();
    private final Map<Element, String> repeatableContainerCache = new HashMap<>();
    private final Map<Element, Boolean> validationRequiredCache = new HashMap<>();
    private final Map<String, Optional<Element>> annotationMirrorCache = new HashMap<>();

    /**
     * Default constructor.
     *
     * @param elements The elementUtils
     * @param messager The messager
     * @param annotationUtils The annotation utils
     * @param modelUtils The model utils
     * @deprecated Not needed
     */
    @Deprecated(forRemoval = true, since = "4.3.0")
    public JavaAnnotationMetadataBuilder(
        Elements elements,
        Messager messager,
        AnnotationUtils annotationUtils,
        ModelUtils modelUtils) {
        this(elements, messager, modelUtils, new JavaNativeElementsHelper(elements, modelUtils.getTypeUtils()), annotationUtils.newVisitorContext());
    }

    /**
     * Default constructor.
     *
     * @param elements The elementUtils
     * @param messager The messager
     * @param modelUtils The model utils
     * @param nativeElementsHelper The native elements helper
     * @param visitorContext The visitor context
     */
    public JavaAnnotationMetadataBuilder(
        Elements elements,
        Messager messager,
        ModelUtils modelUtils,
        JavaNativeElementsHelper nativeElementsHelper,
        JavaVisitorContext visitorContext) {
        this.elementUtils = elements;
        this.messager = messager;
        this.modelUtils = modelUtils;
        this.nativeElementsHelper = nativeElementsHelper;
        this.visitorContext = visitorContext;
    }

    @Override
    protected void addError(Element originatingElement, String error) {
        messager.printMessage(Diagnostic.Kind.ERROR, error, originatingElement);
    }

    @Override
    protected void addWarning(Element originatingElement, String warning) {
        messager.printMessage(Diagnostic.Kind.WARNING, warning, originatingElement);
    }

    @Override
    protected String getAnnotationMemberName(Element member) {
        return member.getSimpleName().toString();
    }

    @Nullable
    @Override
    protected String getRepeatableName(AnnotationMirror annotationMirror) {
        final Element typeElement = annotationMirror.getAnnotationType().asElement();
        return getRepeatableContainerNameForType(typeElement);
    }

    /**
     * Clears per-round lookup caches.
     *
     * @since 5.3.0
     */
    @Internal
    public void newRound() {
        defaultValuesCache.clear();
        defaultValuesIncludingEmptyCache.clear();
        retentionPolicyCache.clear();
        repeatableContainerCache.clear();
        validationRequiredCache.clear();
        annotationMirrorCache.clear();
    }

    @Override
    public void clearProcessedAnnotationTypes() {
        super.clearProcessedAnnotationTypes();
        newRound();
    }

    @Nullable
    @Override
    public String getRepeatableContainerNameForType(Element annotationType) {
        String cached = repeatableContainerCache.get(annotationType);
        if (cached != null) {
            return cached.isEmpty() ? null : cached;
        }
        String resolved = null;
        List<? extends AnnotationMirror> mirrors = annotationType.getAnnotationMirrors();
        for (AnnotationMirror mirror : mirrors) {
            String name = mirror.getAnnotationType().toString();
            if (Repeatable.class.getName().equals(name)) {
                Map<? extends ExecutableElement, ? extends javax.lang.model.element.AnnotationValue> elementValues = mirror.getElementValues();
                for (Map.Entry<? extends ExecutableElement, ? extends javax.lang.model.element.AnnotationValue> entry : elementValues.entrySet()) {
                    if (entry.getKey().getSimpleName().toString().equals("value")) {
                        javax.lang.model.element.AnnotationValue av = entry.getValue();
                        Object value = av.getValue();
                        if (value instanceof DeclaredType type) {
                            Element element = type.asElement();
                            resolved = JavaModelUtils.getClassName((TypeElement) element);
                            break;
                        }
                    }
                }
                if (resolved != null) {
                    break;
                }
            }
        }
        repeatableContainerCache.put(annotationType, resolved != null ? resolved : NO_REPEATABLE);
        return resolved;
    }

    @Override
    protected Optional<Element> getAnnotationMirror(String annotationName) {
        if (annotationMirrorCache.containsKey(annotationName)) {
            return annotationMirrorCache.get(annotationName);
        }
        TypeElement typeElement = elementUtils.getTypeElement(annotationName);
        if (typeElement == null && annotationName.indexOf('$') >= 0) {
            // maybe inner class?
            typeElement = elementUtils.getTypeElement(annotationName.replace('$', '.'));
        }
        Optional<Element> result = Optional.ofNullable(typeElement);
        annotationMirrorCache.put(annotationName, result);
        return result;
    }

    @Override
    protected VisitorContext getVisitorContext() {
        return visitorContext;
    }

    @Override
    public RetentionPolicy getRetentionPolicy(Element annotation) {
        RetentionPolicy cached = retentionPolicyCache.get(annotation);
        if (cached != null) {
            return cached;
        }
        RetentionPolicy policy = RetentionPolicy.RUNTIME;
        final List<? extends AnnotationMirror> annotationMirrors = annotation.getAnnotationMirrors();
        for (AnnotationMirror annotationMirror : annotationMirrors) {
            final String annotationTypeName = getAnnotationTypeName(annotationMirror);
            if (Retention.class.getName().equals(annotationTypeName)) {

                final Iterator<? extends AnnotationValue> i = annotationMirror
                    .getElementValues().values().iterator();
                if (i.hasNext()) {
                    final AnnotationValue av = i.next();
                    final String v = av.getValue().toString();
                    policy = RetentionPolicy.valueOf(v);
                }
                break;
            }

        }
        retentionPolicyCache.put(annotation, policy);
        return policy;
    }

    @Override
    protected Element getTypeForAnnotation(AnnotationMirror annotationMirror) {
        return annotationMirror.getAnnotationType().asElement();
    }

    /**
     * Lookup or build the metadata of the type annotations written on the given type mirror, such as those on
     * a primitive type use, keyed by the mirror instance. javac compares array types by their component
     * type, ignoring the annotations of the dimension, so every {@code String[]} use would otherwise share one
     * entry: the annotations of the first use, and any mutation of a use, such as the non-null inferred for a
     * {@code @NullMarked} declaration, would leak to every other.
     *
     * @param typeMirror The type mirror
     * @return The metadata
     * @since 5.3.0
     */
    public CachedAnnotationMetadata lookupOrBuildForTypeMirror(TypeMirror typeMirror) {
        return lookupOrBuild(new TypeMirrorKey(typeMirror), new AnnotationsElement(typeMirror));
    }

    @Override
    protected List<? extends AnnotationMirror> getAnnotationsForType(Element element) {
        List<? extends AnnotationMirror> annotationMirrors = element.getAnnotationMirrors();
        if (annotationMirrors.isEmpty()) {
            return Collections.emptyList();
        }
        ArrayList<AnnotationMirror> expanded = null;
        for (int i = 0, len = annotationMirrors.size(); i < len; i++) {
            AnnotationMirror annotation = annotationMirrors.get(i);
            boolean repeatable = false;
            boolean hasOtherMembers = false;
            Map<? extends ExecutableElement, ? extends AnnotationValue> elementValues = annotation.getElementValues();
            if (!elementValues.isEmpty()) {
                for (Map.Entry<? extends ExecutableElement, ? extends AnnotationValue> entry : elementValues.entrySet()) {
                    if (entry.getKey().getSimpleName().toString().equals("value")) {
                        Object value = entry.getValue().getValue();
                        if (value instanceof List<?> list && !list.isEmpty()) {
                            String parentAnnotationName = getAnnotationTypeName(annotation);
                            for (Object val : list) {
                                if (val instanceof AnnotationMirror mirror) {
                                    String name = getRepeatableName(mirror);
                                    if (name != null && name.equals(parentAnnotationName)) {
                                        if (expanded == null) {
                                            expanded = new ArrayList<>(len + list.size());
                                            for (int j = 0; j < i; j++) {
                                                expanded.add(annotationMirrors.get(j));
                                            }
                                        }
                                        repeatable = true;
                                        expanded.add(mirror);
                                    }
                                }
                            }
                        }
                    } else {
                        hasOtherMembers = true;
                    }
                }
            }
            if (expanded != null && (!repeatable || hasOtherMembers)) {
                expanded.add(annotation);
            }
        }
        return expanded != null ? expanded : annotationMirrors;
    }

    @Override
    protected boolean isExcludedAnnotation(Element element, String annotationName) {
        if (annotationName.startsWith("java.lang.annotation") && element.getKind() == ElementKind.ANNOTATION_TYPE) {
            return false;
        } else {
            return super.isExcludedAnnotation(element, annotationName);
        }
    }

    /**
     * Build the record component annotation metadata.
     * @param recordComponentElement The element
     * @return The annotation metadata
     * @since 4.10
     */
    public final AnnotationMetadata build(RecordComponentElement recordComponentElement) {
        return buildInternal(recordComponentElement);
    }

    @Override
    protected List<Element> buildHierarchy(Element element, boolean inheritTypeAnnotations, boolean declaredOnly) {
        if (declaredOnly) {
            var onlyDeclared = new ArrayList<Element>(1);
            onlyDeclared.add(element);
            return onlyDeclared;
        }

        if (element instanceof TypeElement typeElement) {
            var hierarchy = new ArrayList<TypeElement>();
            if (element.getKind() == ElementKind.ANNOTATION_TYPE) {
                hierarchy.add(typeElement);
            } else {
                nativeElementsHelper.populateTypeHierarchy(typeElement, hierarchy);
            }
            return (List) hierarchy;
        } else if (element instanceof ExecutableElement executableElement) {
            // we have a method
            // for methods we merge the data from any overridden interface or abstract methods
            // with type level data
            // the starting hierarchy is the type and super types of this method
            List<Element> hierarchy;
            if (inheritTypeAnnotations) {
                hierarchy = buildHierarchy(executableElement.getEnclosingElement(), false, declaredOnly);
            } else {
                hierarchy = new ArrayList<>();
            }
            hierarchy.addAll(nativeElementsHelper.findOverriddenMethods(executableElement));
            hierarchy.add(element);
            return hierarchy;
        } else if (element instanceof VariableElement variable) {
            var hierarchy = new ArrayList<Element>();
            Element enclosingElement = variable.getEnclosingElement();
            if (enclosingElement instanceof ExecutableElement executableElement) {
                int variableIdx = executableElement.getParameters().indexOf(variable);
                for (ExecutableElement overridden : nativeElementsHelper.findOverriddenMethods(executableElement)) {
                    hierarchy.add(overridden.getParameters().get(variableIdx));
                }
            }
            hierarchy.add(variable);
            return hierarchy;
        } else {
            var single = new ArrayList<Element>(1);
            single.add(element);
            return single;
        }
    }

    @Override
    protected Map<? extends Element, ?> readAnnotationRawValues(AnnotationMirror annotationMirror) {
        return annotationMirror.getElementValues();
    }

    @Nullable
    @Override
    protected Element getAnnotationMember(Element annotationElement, CharSequence member) {
        if (annotationElement instanceof TypeElement) {
            List<? extends Element> enclosedElements = annotationElement.getEnclosedElements();
            for (Element enclosedElement : enclosedElements) {
                if (enclosedElement instanceof ExecutableElement && enclosedElement.getSimpleName().toString().equals(member.toString())) {
                    return enclosedElement;
                }
            }
        }
        return null;
    }

    @Override
    protected String getOriginatingClassName(Element orginatingElement) {
        TypeElement typeElement = getOriginatingTypeElement(orginatingElement);
        if (typeElement != null) {
            return JavaModelUtils.getClassName(typeElement);
        }
        return null;
    }

    private TypeElement getOriginatingTypeElement(Element element) {
        if (element == null) {
            return null;
        }
        if (element instanceof TypeElement typeElement) {
            return typeElement;
        }

        return getOriginatingTypeElement(element.getEnclosingElement());
    }

    @Override
    protected Object getCompilation() {
        return elementUtils;
    }

    @Override
    protected String getExpressionElementName(Element originatingElement) {
        return switch (originatingElement.getKind()) {
            case CLASS, INTERFACE, ENUM, RECORD, ANNOTATION_TYPE -> "type";
            case FIELD, ENUM_CONSTANT -> "field$" + originatingElement.getSimpleName();
            case RECORD_COMPONENT -> "component$" + originatingElement.getSimpleName();
            case METHOD, CONSTRUCTOR -> getExpressionExecutableName((ExecutableElement) originatingElement);
            case PARAMETER -> {
                if (originatingElement.getEnclosingElement() instanceof ExecutableElement executable) {
                    int index = executable.getParameters().indexOf(originatingElement);
                    yield getExpressionExecutableName(executable)
                        + (index > -1 ? "$param" + index : "$param$" + originatingElement.getSimpleName());
                }
                yield null;
            }
            default -> null;
        };
    }

    private String getExpressionExecutableName(ExecutableElement executable) {
        var name = new StringBuilder();
        if (executable.getKind() == ElementKind.CONSTRUCTOR) {
            name.append("constructor");
        } else {
            name.append("method$").append(executable.getSimpleName());
        }
        name.append('(');
        List<? extends VariableElement> parameters = executable.getParameters();
        for (int i = 0; i < parameters.size(); i++) {
            if (i > 0) {
                name.append(',');
            }
            appendErasedName(name, parameters.get(i).asType());
        }
        return name.append(')').toString();
    }

    /**
     * Appends the name of the erasure of a type, without the type annotations a source holds and a class file may not.
     *
     * @param name The name to append to
     * @param type The type
     */
    private void appendErasedName(StringBuilder name, TypeMirror type) {
        TypeMirror erased = modelUtils.getTypeUtils().erasure(type);
        if (erased instanceof ArrayType arrayType) {
            appendErasedName(name, arrayType.getComponentType());
            name.append("[]");
        } else if (erased instanceof DeclaredType declaredType && declaredType.asElement() instanceof TypeElement typeElement) {
            name.append(typeElement.getQualifiedName());
        } else {
            name.append(erased.getKind().name().toLowerCase(Locale.ROOT));
        }
    }

    @Override
    protected boolean isReadFromClassFile(Element originatingElement) {
        TypeElement typeElement = getOriginatingTypeElement(originatingElement);
        if (typeElement == null) {
            return false;
        }
        try {
            JavaFileObject file = elementUtils.getFileObjectOf(typeElement);
            return file != null && file.getKind() == JavaFileObject.Kind.CLASS;
        } catch (UnsupportedOperationException e) {
            // a compiler that does not tell: the expression classes are written as for a source
            return false;
        }
    }

    @Override
    protected <K extends Annotation> Optional<io.micronaut.core.annotation.AnnotationValue<K>> getAnnotationValues(Element originatingElement, Element member, Class<K> annotationType) {
        List<? extends AnnotationMirror> annotationMirrors = member.getAnnotationMirrors();
        String annotationName = annotationType.getName();
        for (AnnotationMirror annotationMirror : annotationMirrors) {
            if (annotationMirror.getAnnotationType().toString().endsWith(annotationName)) {
                Map<? extends Element, ?> values = readAnnotationRawValues(annotationMirror);
                var converted = new LinkedHashMap<CharSequence, Object>();
                for (Map.Entry<? extends Element, ?> entry : values.entrySet()) {
                    Element key = entry.getKey();
                    Object value = entry.getValue();
                    readAnnotationRawValues(originatingElement, annotationName, key, key.getSimpleName().toString(), value, converted);
                }
                return Optional.of(io.micronaut.core.annotation.AnnotationValue.builder(annotationType).members(converted).build());
            }
        }
        return Optional.empty();
    }

    @Override
    protected void readAnnotationRawValues(
        Element originatingElement,
        String annotationName,
        Element member,
        String memberName,
        Object annotationValue,
        Map<CharSequence, Object> annotationValues) {
        readAnnotationRawValues(originatingElement, annotationName, member, memberName, annotationValue, annotationValues, new HashMap<>());
    }

    @Override
    protected void readAnnotationRawValues(
        Element originatingElement,
        String annotationName,
        Element member,
        String memberName,
        Object annotationValue,
        Map<CharSequence, Object> annotationValues,
        Map<String, Map<CharSequence, Object>> resolvedDefaults) {
        if (memberName != null && annotationValue instanceof javax.lang.model.element.AnnotationValue value && !annotationValues.containsKey(memberName)) {
            final MetadataAnnotationValueVisitor resolver = new MetadataAnnotationValueVisitor(originatingElement, (ExecutableElement) member, resolvedDefaults);
            value.accept(resolver, this);
            Object resolvedValue = resolver.resolvedValue;

            if (resolvedValue != null) {
                if ("<error>".equals(resolvedValue)) {
                    if (Class.class.getName().equals(this.modelUtils.resolveTypeName(((ExecutableElement) member).getReturnType()))) {
                        resolvedValue = new AnnotationClassValue<>(
                            new AnnotationClassValue.UnresolvedClass(new PostponeToNextRoundException(
                                originatingElement,
                                originatingElement.getSimpleName().toString() + "@" + annotationName + "(" + memberName + ")"
                            ))
                        );
                        annotationValues.put(memberName, resolvedValue);
                    } else {
                        throw new PostponeToNextRoundException(originatingElement,  memberName);
                    }
                } else {
                    if (isEvaluatedExpression(resolvedValue)) {
                        resolvedValue = buildEvaluatedExpressionReference(originatingElement, annotationName, memberName, resolvedValue);
                    }
                    validateAnnotationValue(originatingElement, annotationName, member, memberName, resolvedValue);
                    annotationValues.put(memberName, resolvedValue);
                }
            }
        }
    }

    @Override
    protected boolean isValidationRequired(Element member) {
        Boolean cached = validationRequiredCache.get(member);
        if (cached != null) {
            return cached;
        }
        final List<? extends AnnotationMirror> annotationMirrors = member.getAnnotationMirrors();
        boolean required = !annotationMirrors.isEmpty() && isValidationRequired(annotationMirrors, null);
        validationRequiredCache.put(member, required);
        return required;
    }

    private boolean isValidationRequired(List<? extends AnnotationMirror> annotationMirrors, @Nullable String skipAnnotationName) {
        for (AnnotationMirror annotationMirror : annotationMirrors) {
            final String annotationName = getAnnotationTypeName(annotationMirror);
            if (annotationName.equals(skipAnnotationName)) {
                continue;
            }
            if (annotationName.startsWith("jakarta.validation")) {
                return true;
            } else if (!AnnotationUtil.INTERNAL_ANNOTATION_NAMES.contains(annotationName)) {
                final Element element = getAnnotationMirror(annotationName).orElse(null);
                if (element != null) {
                    Boolean cached = validationRequiredCache.get(element);
                    if (cached != null) {
                        if (cached) {
                            return true;
                        }
                        continue;
                    }
                    final List<? extends AnnotationMirror> childMirrors = element.getAnnotationMirrors();
                    if (!childMirrors.isEmpty() && isValidationRequired(childMirrors, annotationName)) {
                        return true;
                    }
                }
            }
        }
        return false;
    }

    @Override
    protected Object readAnnotationValue(Element originatingElement, Element member, String annotationName, String memberName, Object annotationValue) {
        if (memberName != null && annotationValue instanceof javax.lang.model.element.AnnotationValue value) {
            final MetadataAnnotationValueVisitor visitor = new MetadataAnnotationValueVisitor(originatingElement, (ExecutableElement) member, new HashMap<>());
            value.accept(visitor, this);
            return visitor.resolvedValue;
        } else if (memberName != null && annotationValue != null && ClassUtils.isJavaLangType(annotationValue.getClass())) {
            // only allow basic types
            if (isEvaluatedExpression(annotationValue)) {
                annotationValue = buildEvaluatedExpressionReference(originatingElement, annotationName, memberName, annotationValue);
            }
            return annotationValue;
        }
        return null;
    }

    @Override
    protected Map<? extends Element, ?> readAnnotationDefaultValues(String annotationTypeName, Element element) {
        return readAnnotationDefaultValues(annotationTypeName, element, false);
    }

    @Override
    protected Map<? extends Element, ?> readAnnotationDefaultValues(String annotationTypeName, Element element, boolean includeEmptyValues) {
        Map<Element, Map<Element, AnnotationValue>> cache = includeEmptyValues ? defaultValuesIncludingEmptyCache : defaultValuesCache;
        Map<Element, AnnotationValue> cached = cache.get(element);
        if (cached != null) {
            return cached;
        }
        Map<Element, AnnotationValue> defaultValues = null;
        if (element instanceof TypeElement annotationElement) {
            for (Element member : annotationElement.getEnclosedElements()) {
                if (member instanceof ExecutableElement executableElement) {
                    AnnotationValue defaultValue = executableElement.getDefaultValue();
                    if (isValidDefaultValue(defaultValue, includeEmptyValues)) {
                        if (defaultValues == null) {
                            defaultValues = new LinkedHashMap<>(4);
                        }
                        defaultValues.put(executableElement, defaultValue);
                    }
                }
            }
        }
        Map<Element, AnnotationValue> result = defaultValues == null ? Collections.emptyMap() : defaultValues;
        cache.put(element, result);
        return result;
    }

    /**
     * Whether the default value declared by the given annotation member should be recorded.
     *
     * <p>An empty string default is only recorded when {@code includeEmptyValues} is set. The distinction is
     * deliberate and exists because the two callers want different things:</p>
     *
     * <ul>
     *     <li>The annotation metadata written into bean definitions omits empty string defaults. An empty string is
     *     by far the most common default of a {@code String} member, and omitting it keeps the generated metadata
     *     smaller. Consumers of the written metadata read a member through
     *     {@link io.micronaut.core.annotation.AnnotationValue#stringValue(String)}, which already answers
     *     {@code Optional.empty()} for an absent value, so nothing observable is lost.</li>
     *     <li>{@link io.micronaut.inject.visitor.VisitorContext#getAnnotationDefaultValues(String)} passes
     *     {@code true}, so a compile-time consumer that has to tell "no default" apart from "the default is the
     *     empty string" — for instance when comparing two annotations member by member — gets the complete set of
     *     declared defaults, including empty strings and empty arrays.</li>
     * </ul>
     *
     * <p>Only the empty <i>string</i> is treated as absent; an empty array default is always recorded. The Kotlin
     * and Groovy builders apply the same rule, so all three languages report the same defaults for the same
     * annotation.</p>
     *
     * @param defaultValue       The annotation member's default value
     * @param includeEmptyValues Whether empty values should be included
     * @return Whether the default should be recorded
     */
    private boolean isValidDefaultValue(@Nullable AnnotationValue defaultValue, boolean includeEmptyValues) {
        if (defaultValue != null) {
            Object v;
            try {
                v = defaultValue.getValue();
            } catch (UnsupportedOperationException e) {
                // if this is Attribute it can throw UnsupportedOperationException
                return false;
            }
            if (v != null) {
                if (v instanceof String string) {
                    return includeEmptyValues || StringUtils.isNotEmpty(string);
                } else {
                    return true;
                }
            }
        }
        return false;
    }

    @Override
    protected String getAnnotationTypeName(AnnotationMirror annotationMirror) {
        return JavaModelUtils.getClassName((TypeElement) annotationMirror.getAnnotationType().asElement());
    }

    @Override
    protected String getElementName(Element element) {
        if (element instanceof TypeElement typeElement) {
            return elementUtils.getBinaryName(typeElement).toString();
        }
        return element.getSimpleName().toString();
    }

    /*
     * javac keeps the symbol of a class across the rounds of a compilation, but enters the members of the class anew
     * every round, and the cache keys of the element annotation metadata factory hold the member symbols, so a member
     * looked up again in a later round misses what a visitor annotated in an earlier one. A mutation is also recorded
     * under the symbol of the class declaring the member, which is the same in every round of the compilation and in
     * no other compilation, and the kind, name and erased parameter types of the member. The cache key of a class
     * alone already identifies it in every round. A key holding a use of a type (a type argument, a placeholder, a
     * wildcard) has no such identity: what a visitor annotated on one use belongs to that use.
     */
    @Override
    @Nullable
    protected Object getMutationKey(Object cacheKey) {
        if (cacheKey instanceof TypeElement) {
            return null;
        }
        if (cacheKey instanceof Element element) {
            Object declaration = declarationPath(element);
            return declaration == null ? null : new MutationKey(Element.class, List.of(declaration));
        }
        if (cacheKey instanceof Iterable<?> components) {
            // the keys of the members: the type the entry belongs to, followed by the member and its parameter
            List<Object> path = new ArrayList<>(3);
            for (Object component : components) {
                Object declaration = component instanceof Element element ? declarationPath(element) : null;
                if (declaration == null) {
                    return null;
                }
                path.add(declaration);
            }
            return path.isEmpty() ? null : new MutationKey(cacheKey.getClass(), path);
        }
        return null;
    }

    @Nullable
    private Object declarationPath(Element element) {
        if (element instanceof AnnotationsElement) {
            return null;
        }
        if (element instanceof TypeElement) {
            return element;
        }
        return switch (element.getKind()) {
            case METHOD, CONSTRUCTOR -> memberPath(element, signature((ExecutableElement) element));
            case FIELD, ENUM_CONSTANT, RECORD_COMPONENT -> memberPath(element, element.getSimpleName().toString());
            case PARAMETER -> parameterPath(element);
            default -> null;
        };
    }

    @Nullable
    private static MemberPath memberPath(Element member, String signature) {
        if (member.getEnclosingElement() instanceof TypeElement declaringType) {
            return new MemberPath(declaringType, member.getKind(), signature);
        }
        return null;
    }

    @Nullable
    private ParameterPath parameterPath(Element parameter) {
        if (parameter.getEnclosingElement() instanceof ExecutableElement method) {
            int index = method.getParameters().indexOf(parameter);
            MemberPath methodPath = memberPath(method, signature(method));
            if (index >= 0 && methodPath != null) {
                return new ParameterPath(methodPath, index);
            }
        }
        return null;
    }

    /*
     * The name and the erased parameter types of a method, which tell the overloads of a name apart.
     */
    private String signature(ExecutableElement method) {
        List<? extends VariableElement> parameters = method.getParameters();
        StringBuilder signature = new StringBuilder(method.getSimpleName().length() + 2 + parameters.size() * 24)
            .append(method.getSimpleName())
            .append('(');
        Types typeUtils = modelUtils.getTypeUtils();
        for (VariableElement parameter : parameters) {
            appendDescriptor(signature, typeUtils.erasure(parameter.asType()));
        }
        return signature.append(')').toString();
    }

    private static void appendDescriptor(StringBuilder descriptor, TypeMirror erasedType) {
        TypeKind kind = erasedType.getKind();
        if (kind.isPrimitive()) {
            descriptor.append(primitiveDescriptor(kind));
        } else if (erasedType instanceof ArrayType arrayType) {
            descriptor.append('[');
            appendDescriptor(descriptor, arrayType.getComponentType());
        } else if (kind == TypeKind.DECLARED && erasedType instanceof DeclaredType declaredType
            && declaredType.asElement() instanceof TypeElement typeElement) {
            descriptor.append('L').append(JavaModelUtils.getClassName(typeElement).replace('.', '/')).append(';');
        } else {
            // a type the compiler could not resolve (yet)
            descriptor.append(erasedType).append(';');
        }
    }

    /**
     * Checks if a method has an annotation.
     *
     * @param element The method
     * @param ann The annotation to look for
     * @return Whether if the method has the annotation
     */
    @Override
    public boolean hasAnnotation(Element element, Class<? extends Annotation> ann) {
        return hasAnnotation(element, ann.getName());
    }

    /**
     * Checks if a method has an annotation.
     *
     * @param element The method
     * @param ann The annotation to look for
     * @return Whether if the method has the annotation
     */
    @Override
    public boolean hasAnnotation(Element element, String ann) {
        List<? extends AnnotationMirror> annotationMirrors = element.getAnnotationMirrors();
        if (CollectionUtils.isNotEmpty(annotationMirrors)) {
            for (AnnotationMirror annotationMirror : annotationMirrors) {
                final DeclaredType annotationType = annotationMirror.getAnnotationType();
                if (annotationType.toString().equals(ann)) {
                    return true;
                }
            }
        }
        return false;
    }

    @Override
    protected boolean hasAnnotations(Element element) {
        return CollectionUtils.isNotEmpty(element.getAnnotationMirrors());
    }

    /**
     * Clears any caches from the last compilation round.
     */
    public static void clearCaches() {
        AbstractAnnotationMetadataBuilder.clearCaches();
    }

    /**
     * Checks if a method has an annotation.
     *
     * @param method The method
     * @param ann The annotation to look for
     * @return Whether if the method has the annotation
     */
    public static boolean hasAnnotation(ExecutableElement method, Class<? extends Annotation> ann) {
        List<? extends AnnotationMirror> annotationMirrors = method.getAnnotationMirrors();
        for (AnnotationMirror annotationMirror : annotationMirrors) {
            if (annotationMirror.getAnnotationType().toString().equals(ann.getName())) {
                return true;
            }
        }
        return false;
    }

    /**
     * Meta annotation value visitor class.
     */
    /**
     * The name recorded for a class literal member value: the binary name of a class, the keyword of a
     * primitive, and for an array such as {@code String[].class} or {@code int[][].class} the name
     * {@link Class#getName()} gives it.
     *
     * @param type The type of the literal
     * @return The name, or null when the type is not one a class literal can denote
     */
    @Nullable
    private static String classLiteralName(TypeMirror type) {
        if (type instanceof DeclaredType declaredType) {
            if (declaredType.asElement() instanceof TypeElement element) {
                return JavaModelUtils.getClassName(element);
            }
            return null;
        }
        if (type instanceof PrimitiveType primitiveType) {
            return primitiveType.getKind().name().toLowerCase(Locale.ENGLISH);
        }
        if (type instanceof ArrayType arrayType) {
            TypeMirror componentType = arrayType.getComponentType();
            if (componentType instanceof DeclaredType declaredType) {
                if (declaredType.asElement() instanceof TypeElement element) {
                    return JavaModelUtils.getClassArrayName(element);
                }
                return null;
            }
            if (componentType instanceof PrimitiveType primitiveType) {
                return "[" + primitiveDescriptor(primitiveType.getKind());
            }
            String componentName = classLiteralName(componentType);
            return componentName == null ? null : "[" + componentName;
        }
        return null;
    }

    private static String primitiveDescriptor(TypeKind kind) {
        return switch (kind) {
            case BOOLEAN -> "Z";
            case BYTE -> "B";
            case SHORT -> "S";
            case INT -> "I";
            case LONG -> "J";
            case CHAR -> "C";
            case FLOAT -> "F";
            case DOUBLE -> "D";
            default -> throw new IllegalArgumentException("Not a primitive: " + kind);
        };
    }

    private class MetadataAnnotationValueVisitor extends AbstractAnnotationValueVisitor8<Object, Object> {
        private final Element originatingElement;
        private final ExecutableElement member;
        private Object resolvedValue;
        private final Map<String, Map<CharSequence, Object>> resolvedDefaults;

        /**
         * @param originatingElement
         * @param member
         * @param resolvedDefaults
         */
        MetadataAnnotationValueVisitor(Element originatingElement, ExecutableElement member, Map<String, Map<CharSequence, Object>> resolvedDefaults) {
            this.originatingElement = originatingElement;
            this.member = member;
            this.resolvedDefaults = resolvedDefaults;
        }

        @Override
        public Object visitBoolean(boolean b, Object o) {
            resolvedValue = b;
            return null;
        }

        @Override
        public Object visitByte(byte b, Object o) {
            resolvedValue = b;
            return null;
        }

        @Override
        public Object visitChar(char c, Object o) {
            resolvedValue = c;
            return null;
        }

        @Override
        public Object visitDouble(double d, Object o) {
            resolvedValue = d;
            return null;
        }

        @Override
        public Object visitFloat(float f, Object o) {
            resolvedValue = f;
            return null;
        }

        @Override
        public Object visitInt(int i, Object o) {
            resolvedValue = i;
            return null;
        }

        @Override
        public Object visitLong(long i, Object o) {
            resolvedValue = i;
            return null;
        }

        @Override
        public Object visitShort(short s, Object o) {
            resolvedValue = s;
            return null;
        }

        @Override
        public Object visitString(String s, Object o) {
            resolvedValue = s;
            return null;
        }

        @Override
        public Object visitType(TypeMirror t, Object o) {
            String className = classLiteralName(t);
            if (className != null) {
                resolvedValue = new AnnotationClassValue<>(className);
            }
            return null;
        }

        @Override
        public Object visitEnumConstant(VariableElement c, Object o) {
            resolvedValue = c.toString();
            return null;
        }

        @Override
        public Object visitAnnotation(AnnotationMirror a, Object o) {
            // NOTE: don't be tempted to check that the mirror is also an AnnotationValue here.
            // That holds for javac, where Attribute.Compound implements both interfaces, but not
            // for other compilers such as the Eclipse JDT compiler, where it silently discards
            // every nested annotation member.
            resolvedValue = readNestedAnnotationValue(originatingElement, a, resolvedDefaults);
            return null;
        }

        @Override
        public Object visitArray(List<? extends javax.lang.model.element.AnnotationValue> vals, Object o) {
            var arrayValueVisitor = new ArrayValueVisitor(member);
            for (javax.lang.model.element.AnnotationValue val : vals) {
                val.accept(arrayValueVisitor, o);
            }
            resolvedValue = arrayValueVisitor.getValues();
            return null;
        }

        /**
         * Array value visitor class.
         */
        private final class ArrayValueVisitor extends AbstractAnnotationValueVisitor8<Object, Object> {

            private final List<Object> values = new ArrayList<>();
            private final ExecutableElement member;

            private ArrayValueVisitor(ExecutableElement member) {
                this.member = member;
            }

            Object getValues() {
                final Types typeUtils = modelUtils.getTypeUtils();
                TypeMirror arrayType;
                TypeMirror methodReturnType = member.getReturnType();
                if (methodReturnType instanceof NullType) {
                    return null;
                }
                if (methodReturnType instanceof ArrayType at) {
                    arrayType = at.getComponentType();
                } else {
                    throw new IllegalStateException("Expected an array got: " + methodReturnType + " " + originatingElement + " " + member);
                }
                Class<?> type = ClassUtils.getPrimitiveType(arrayType.toString()).orElse(null);
                if (type == null) {
                    Element element = typeUtils.asElement(arrayType);
                    if (element != null) {
                        if (element.getKind() == ElementKind.ENUM) {
                            type = String.class;
                        } else if (element.getKind() == ElementKind.ANNOTATION_TYPE) {
                            type = io.micronaut.core.annotation.AnnotationValue.class;
                        } else if (Class.class.getName().equals(element.toString())) {
                            type = io.micronaut.core.annotation.AnnotationClassValue.class;
                        } else {
                            // Annotations allow only basic Java classes so this should be fine
                            type = ClassUtils.forName(element.toString(), getClass().getClassLoader()).orElse(null);
                        }
                    }
                }
                if (type == null) {
                    throw new IllegalStateException("Cannot determine the type of: " + methodReturnType);
                }
                type = ReflectionUtils.getPrimitiveType(type);
                if (type.isPrimitive()) {
                    Class<?> wrapperType = ReflectionUtils.getWrapperType(type);
                    Class<?> primitiveArrayType = Array.newInstance(type, 0).getClass();
                    Object[] emptyWrapperArray = (Object[]) Array.newInstance(wrapperType, 0);
                    Object[] wrapperArray = values.toArray(emptyWrapperArray);
                    // Convert to a proper primitive type array
                    return ConversionService.SHARED.convertRequired(wrapperArray, primitiveArrayType);
                }
                return ConversionService.SHARED.convertRequired(values, Array.newInstance(type, 0).getClass());
            }

            @Override
            public Object visitBoolean(boolean b, Object o) {
                values.add(b);
                return null;
            }

            @Override
            public Object visitByte(byte b, Object o) {
                values.add(b);
                return null;
            }

            @Override
            public Object visitChar(char c, Object o) {
                values.add(c);
                return null;
            }

            @Override
            public Object visitDouble(double d, Object o) {
                values.add(d);
                return null;
            }

            @Override
            public Object visitFloat(float f, Object o) {
                values.add(f);
                return null;
            }

            @Override
            public Object visitInt(int i, Object o) {
                values.add(i);
                return null;
            }

            @Override
            public Object visitLong(long i, Object o) {
                values.add(i);
                return null;
            }

            @Override
            public Object visitShort(short s, Object o) {
                values.add(s);
                return null;
            }

            @Override
            public Object visitString(String s, Object o) {
                values.add(s);
                return null;
            }

            @Override
            public Object visitType(TypeMirror t, Object o) {
                String className = classLiteralName(t);
                if (className != null) {
                    values.add(new AnnotationClassValue<>(className));
                }
                return null;
            }

            @Override
            public Object visitEnumConstant(VariableElement c, Object o) {
                values.add(c.getSimpleName().toString());
                return null;
            }

            @Override
            public Object visitAnnotation(AnnotationMirror a, Object o) {
                io.micronaut.core.annotation.AnnotationValue<?> annotationValue = readNestedAnnotationValue(originatingElement, a, resolvedDefaults);
                values.add(annotationValue);
                return null;
            }

            @Override
            public Object visitArray(List<? extends javax.lang.model.element.AnnotationValue> vals, Object o) {
                return null;
            }
        }
    }

    /**
     * A cache key comparing the type mirror by identity.
     *
     * @param typeMirror The type mirror
     */
    record TypeMirrorKey(TypeMirror typeMirror) {

        @Override
        public boolean equals(Object o) {
            return o instanceof TypeMirrorKey that && typeMirror == that.typeMirror;
        }

        @Override
        public int hashCode() {
            return System.identityHashCode(typeMirror);
        }
    }

    /**
     * Identifies a declaration in every round of one compilation.
     *
     * @param kind The kind of cache key
     * @param path The declarations of the cache key: the symbol of a class, a {@link MemberPath} or a
     *             {@link ParameterPath}
     */
    private record MutationKey(Class<?> kind, List<Object> path) implements Iterable<TypeElement> {

        /**
         * The type the entry belongs to, so that clearing the mutations of a type, as a postponed type is before
         * it is visited again, drops what was recorded for its members too.
         *
         * @return The type the entry belongs to
         */
        @Override
        public Iterator<TypeElement> iterator() {
            Object first = path.get(0);
            TypeElement type = first instanceof MemberDeclaration member ? member.declaringType() : (TypeElement) first;
            return List.of(type).iterator();
        }
    }

    /**
     * A member of a class.
     *
     * @param declaringType The symbol of the class declaring the member
     * @param kind          The kind of member
     * @param signature     The name of the member, and the erased parameter types of a method or constructor
     */
    private record MemberPath(TypeElement declaringType, ElementKind kind, String signature) implements MemberDeclaration {
    }

    /**
     * A parameter of a method or constructor.
     *
     * @param method The method or constructor
     * @param index  The index of the parameter
     */
    private record ParameterPath(MemberPath method, int index) implements MemberDeclaration {

        @Override
        public TypeElement declaringType() {
            return method.declaringType();
        }
    }

    /**
     * A declaration within a class: a member or a parameter.
     */
    private sealed interface MemberDeclaration permits MemberPath, ParameterPath {

        /**
         * @return The symbol of the class declaring the member
         */
        TypeElement declaringType();
    }
}
