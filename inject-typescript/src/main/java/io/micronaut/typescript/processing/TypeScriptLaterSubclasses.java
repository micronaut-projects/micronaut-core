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
package io.micronaut.typescript.processing;

import io.micronaut.core.annotation.Internal;
import io.micronaut.polyglot.processing.JavaTypeNames;
import io.micronaut.sourcegen.model.ClassDef;
import io.micronaut.sourcegen.model.ClassTypeDef;
import io.micronaut.sourcegen.model.ExpressionDef;
import io.micronaut.sourcegen.model.MethodDef;
import io.micronaut.sourcegen.model.StatementDef;
import io.micronaut.sourcegen.model.TypeDef;
import io.micronaut.typescript.compiler.TypeScriptModel.Type;
import io.micronaut.typescript.compiler.TypeScriptModel.TypeReference;

import javax.lang.model.element.Modifier;
import java.util.ArrayList;
import java.util.List;

/**
 * A class that extends a class of sources compiled before it, as a class of the tests extends one of the
 * application. The Java type of the class that is extended converts an object of a class that extends it as that
 * class, and was written without knowing this one. So it asks the run time, and the mapping of this class says
 * which classes it extends that could not know it.
 */
@Internal
final class TypeScriptLaterSubclasses {

    private static final ClassTypeDef JS_CONVERSIONS = ClassTypeDef.of("io.micronaut.context.typescript.JsConversions");
    private static final ClassTypeDef CLASS = ClassTypeDef.of(Class.class);

    private TypeScriptLaterSubclasses() {
    }

    /**
     * @param value A value of JavaScript
     * @param thisType The Java type of a class
     * @return Returns the Java type of a class that extends this one and was compiled after it, if the value is an
     *     object of such a class
     */
    static StatementDef asked(ExpressionDef value, ClassTypeDef thisType) {
        return JS_CONVERSIONS.invokeStatic("laterSubclass", TypeDef.OBJECT, value, new ExpressionDef.Constant(CLASS, thisType))
            .newLocal("later", later -> later.isNonNull().doIf(later.cast(thisType).returning()));
    }

    /**
     * Has the mapping of a class name the classes it extends that were compiled before it.
     *
     * @param mapping The mapping, which tells the run time the objects of the class
     * @param type The class
     * @param environment The types of the compilation
     */
    static void declare(ClassDef.ClassDefBuilder mapping, Type type, TypeScriptProcessingEnvironment environment) {
        List<ExpressionDef> before = new ArrayList<>();
        Type current = type;
        for (int depth = 0; depth < 64; depth++) {
            TypeReference superclass = current.superclass();
            current = superclass == null ? null : environment.types().get(superclass.name());
            if (current == null) {
                break;
            }
            if (environment.isOfEarlierCompilation(current) && environment.hasJavaType(current)) {
                before.add(new ExpressionDef.Constant(CLASS, JavaTypeNames.of(current.qualifiedName())));
            }
        }
        if (!before.isEmpty()) {
            mapping.addMethod(MethodDef.builder("extendedBefore").addModifiers(Modifier.PUBLIC).overrides().returns(CLASS.array())
                .build((aThis, parameters) -> CLASS.array().instantiate(before).returning()));
        }
    }
}
