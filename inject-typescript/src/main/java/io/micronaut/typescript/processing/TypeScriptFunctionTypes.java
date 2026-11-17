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
import io.micronaut.sourcegen.model.ClassDef;
import io.micronaut.sourcegen.model.ClassTypeDef;
import io.micronaut.sourcegen.model.ExpressionDef;
import io.micronaut.sourcegen.model.MethodDef;
import io.micronaut.sourcegen.model.ObjectDef;
import io.micronaut.sourcegen.model.StatementDef;
import io.micronaut.sourcegen.model.TypeDef;
import io.micronaut.typescript.typings.JavaApiTypings.FunctionType;

import javax.lang.model.element.Modifier;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;

/**
 * Writes the list of the functional interfaces of Java that the TypeScript of a compilation may hand a function to:
 * those the declarations of the Java types offer a function for. The run time hands each of them a function as an
 * object that calls it on the event loop it was created on, and cannot find them by itself.
 *
 * <p>The class is a bean, as the mappings of the data classes are. It is named by what it lists, so the application
 * and its tests, which are compiled apart, write one class where they list the same and two where they differ.</p>
 */
@Internal
final class TypeScriptFunctionTypes {

    private static final String PACKAGE = "io.micronaut.typescript.functions";
    private static final ClassTypeDef FUNCTION_TYPES = ClassTypeDef.of("io.micronaut.context.typescript.JsFunctionTypes");
    private static final ClassTypeDef LISTED = ClassTypeDef.of("io.micronaut.context.typescript.JsFunctionTypes.Listed");
    private static final ClassTypeDef SINGLETON = ClassTypeDef.of("jakarta.inject.Singleton");
    private static final ClassTypeDef CLASS = ClassTypeDef.of(Class.class);

    private TypeScriptFunctionTypes() {
    }

    /**
     * @param functions The interfaces by binary name
     * @param viewed The binary names of the Java types TypeScript is given a view of, with what they extend and
     *     implement: a view handed to a Java method that declares one of them is the Java object again
     * @return The class that lists them
     */
    static ObjectDef generate(Map<String, FunctionType> functions, Set<String> viewed) {
        Map<String, FunctionType> ordered = new TreeMap<>(functions);
        Set<String> views = new TreeSet<>(viewed);
        MethodDef list = MethodDef.builder("list").addModifiers(Modifier.PUBLIC).overrides().addParameter("to", LISTED).returns(TypeDef.VOID)
            .build((aThis, parameters) -> {
                List<StatementDef> statements = new ArrayList<>();
                ordered.forEach((type, function) -> statements.add(
                    // the class path of the application may lack what that of the build had: the next one is still listed
                    parameters.get(0).invoke("add", TypeDef.VOID, new ExpressionDef.Constant(CLASS, ClassTypeDef.of(type.replace('$', '.'))),
                            ExpressionDef.constant(function.parameters()), ExpressionDef.constant(function.returns()))
                        .doTry().doCatch(LinkageError.class, missing -> StatementDef.multi())));
                views.forEach(type -> statements.add(
                    parameters.get(0).invoke("view", TypeDef.VOID, new ExpressionDef.Constant(CLASS, ClassTypeDef.of(type.replace('$', '.'))))
                        .doTry().doCatch(LinkageError.class, missing -> StatementDef.multi())));
                return StatementDef.multi(statements);
            });
        return ClassDef.builder(PACKAGE + ".$JsFunctionTypes$" + hash(ordered, views)).addModifiers(Modifier.PUBLIC, Modifier.FINAL)
            .addAnnotation(SINGLETON).addSuperinterface(FUNCTION_TYPES).addMethod(list).build();
    }

    private static String hash(Map<String, FunctionType> functions, Set<String> views) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            functions.forEach((type, function) -> digest.update((type + " " + function.parameters() + " " + function.returns() + "\n").getBytes(StandardCharsets.UTF_8)));
            views.forEach(type -> digest.update(("view " + type + "\n").getBytes(StandardCharsets.UTF_8)));
            return HexFormat.of().formatHex(digest.digest(), 0, 8);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }
}
