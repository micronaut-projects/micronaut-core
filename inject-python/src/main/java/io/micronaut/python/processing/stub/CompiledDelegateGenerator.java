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
package io.micronaut.python.processing.stub;

import io.micronaut.core.annotation.Internal;
import io.micronaut.inject.ast.ClassElement;
import io.micronaut.python.processing.PythonStubGenerator;
import io.micronaut.python.processing.element.PythonClassElement;
import io.micronaut.python.processing.staticcompile.Ir;
import io.micronaut.python.processing.staticcompile.StaticBodyGenerator;
import io.micronaut.python.processing.staticcompile.StaticCompilationPlan;
import io.micronaut.python.processing.visitor.PythonVisitorContext;
import io.micronaut.sourcegen.model.ClassDef;
import io.micronaut.sourcegen.model.ClassTypeDef;
import io.micronaut.sourcegen.model.ExpressionDef;
import io.micronaut.sourcegen.model.FieldDef;
import io.micronaut.sourcegen.model.MethodDef;
import io.micronaut.sourcegen.model.ParameterDef;
import io.micronaut.sourcegen.model.StatementDef;
import io.micronaut.sourcegen.model.TypeDef;
import io.micronaut.sourcegen.model.VariableDef;

import javax.lang.model.element.Modifier;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.function.Function;

/**
 * Generates nested {@code PyronautCompiled} delegate classes and emits MRO bindings onto Python objects.
 *
 * @since 5.3.1
 */
@Internal
public final class CompiledDelegateGenerator {

    private static final String INSTANCE_FIELD = "INSTANCE";

    private CompiledDelegateGenerator() {
    }

    /**
     * Whether the stub's own class has statically compiled instance bodies.
     *
     * @param visitorContext The Python visitor context
     * @param classElement The class element
     * @return {@code true} if the class has compiled instance bodies
     */
    public static boolean hasCompiledDelegate(PythonVisitorContext visitorContext, ClassElement classElement) {
        StaticCompilationPlan plan = visitorContext.getProcessingEnvironment().staticCompilationPlan().get();
        return plan != null && !instanceBodiesOf(plan, classElement.getName()).isEmpty();
    }

    /**
     * Returns the compiled bodies of the instance methods of a class.
     *
     * @param plan The static compilation plan
     * @param className The binary class name
     * @return The compiled instance bodies
     */
    private static List<Ir.CompiledBody> instanceBodiesOf(StaticCompilationPlan plan, String className) {
        List<Ir.CompiledBody> bodies = new ArrayList<>();
        for (Ir.CompiledBody body : plan.bodiesOf(className)) {
            if (!body.staticMethod() && !body.moduleLevel()) {
                bodies.add(body);
            }
        }
        return bodies;
    }

    /**
     * Emits statements binding a Python object to the {@code PyronautCompiled.INSTANCE} singletons
     * of every class in its MRO that has compiled instance bodies.
     *
     * @param visitorContext The Python visitor context
     * @param owner The stub class element
     * @param value The polyglot Python object expression
     * @return The binding statement
     */
    public static StatementDef bindWrapper(PythonVisitorContext visitorContext,
                                         ClassElement owner,
                                         ExpressionDef value) {
        StaticCompilationPlan plan = visitorContext.getProcessingEnvironment().staticCompilationPlan().get();
        if (plan == null) {
            return StatementDef.multi();
        }
        List<ClassElement> owners = compiledOwnersOf(plan, owner);
        if (owners.isEmpty()) {
            return StatementDef.multi();
        }
        List<StatementDef> binds = new ArrayList<>(owners.size());
        for (ClassElement candidate : owners) {
            ClassTypeDef delegateType = compiledDelegateType(candidate);
            binds.add(PythonStubGenerator.PYTHON_STATIC.invokeStatic(
                "bindCompiled",
                TypeDef.VOID,
                value,
                ExpressionDef.constant(candidate.getName()),
                delegateType.getStaticField(INSTANCE_FIELD, delegateType)
            ));
        }
        return value.isNonNull().doIf(StatementDef.multi(binds));
    }

    /**
     * Whether the Python object of the stub is bound to compiled bodies.
     *
     * @param visitorContext The Python visitor context
     * @param owner The stub class element
     * @return {@code true} when at least one MRO class has compiled instance bodies
     */
    public static boolean bindsCompiled(PythonVisitorContext visitorContext, ClassElement owner) {
        StaticCompilationPlan plan = visitorContext.getProcessingEnvironment().staticCompilationPlan().get();
        return plan != null && !compiledOwnersOf(plan, owner).isEmpty();
    }

    /**
     * Generates the nested {@code PyronautCompiled} delegate class with a singleton {@code INSTANCE}.
     *
     * @param owner The stub class element
     * @param plan The static compilation plan
     * @param selfAccessFactory Factory producing self property/invocation accessors for a method parameter
     * @return The generated delegate class definition
     */
    public static ClassDef compiledDelegate(ClassElement owner,
                                            StaticCompilationPlan plan,
                                            Function<VariableDef.MethodParameter, StaticBodyGenerator.SelfAccess> selfAccessFactory) {
        String pkg = owner.getPackageName();
        String delegateName = pkg.isEmpty()
            ? PythonStubGenerator.COMPILED_DELEGATE
            : pkg + "." + PythonStubGenerator.COMPILED_DELEGATE;
        ClassTypeDef selfDelegateType = compiledDelegateType(owner);
        ClassDef.ClassDefBuilder delegate = ClassDef.builder(delegateName)
            .addModifiers(Modifier.PUBLIC, Modifier.STATIC, Modifier.FINAL);
        delegate.addField(FieldDef.builder(INSTANCE_FIELD)
            .ofType(selfDelegateType)
            .addModifiers(Modifier.PUBLIC, Modifier.STATIC, Modifier.FINAL)
            .initializer(selfDelegateType.instantiate())
            .build());
        delegate.addMethod(MethodDef.constructor().addModifiers(Modifier.PUBLIC).build((aThis, parameters) -> StatementDef.multi()));
        for (Ir.CompiledBody body : instanceBodiesOf(plan, owner.getName())) {
            TypeDef returnType = Ir.VOID.equals(body.returnType()) ? TypeDef.VOID : StaticBodyGenerator.type(body.returnType());
            MethodDef.MethodDefBuilder method = MethodDef.builder(body.methodName()).addModifiers(Modifier.PUBLIC).returns(returnType);
            // the Python object, under a name none of the Python parameters and locals has
            Set<String> bodyNames = StaticBodyGenerator.namesOf(body);
            String selfName = PythonStubGenerator.COMPILED_SELF;
            while (bodyNames.contains(selfName)) {
                selfName = "_".concat(selfName);
            }
            method.addParameter(ParameterDef.of(selfName, PythonStubGenerator.POLYGLOT_VALUE));
            for (int i = 0; i < body.parameterNames().size(); i++) {
                method.addParameter(ParameterDef.of(body.parameterNames().get(i), StaticBodyGenerator.type(body.parameterTypes().get(i))));
            }
            if (body.span() != null) {
                method.addJavadoc(PythonStubGenerator.COMPILED_FROM + body.span().location());
            }
            delegate.addMethod(method.build((aThis, parameters) -> {
                VariableDef.MethodParameter self = parameters.get(0);
                StatementDef statements = StaticBodyGenerator.generate(
                    body,
                    parameters.subList(1, parameters.size()),
                    selfAccessFactory.apply(self),
                    plan.trace()
                );
                return new StatementDef.Try(statements).doCatch(RuntimeException.class, exception ->
                    PythonStubGenerator.PYTHON_STATIC.invokeStatic(
                        "forPython",
                        List.of(PythonStubGenerator.POLYGLOT_VALUE, ClassTypeDef.of(RuntimeException.class)),
                        ClassTypeDef.of(RuntimeException.class),
                        self,
                        exception
                    ).doThrow());
            }));
        }
        return delegate.build();
    }

    private static ClassTypeDef compiledDelegateType(ClassElement owner) {
        return ClassTypeDef.of(owner.getName().replace('$', '.') + "." + PythonStubGenerator.COMPILED_DELEGATE);
    }

    private static List<ClassElement> compiledOwnersOf(StaticCompilationPlan plan, ClassElement owner) {
        List<ClassElement> chain = new ArrayList<>();
        chain.add(owner);
        if (owner instanceof PythonClassElement pythonClass) {
            // every Python base, in the order Python resolves a method (a class with several bases included)
            chain.addAll(pythonClass.pythonMro());
        }
        List<ClassElement> owners = new ArrayList<>();
        Set<String> seen = new HashSet<>();
        for (ClassElement current : chain) {
            if (seen.add(current.getName()) && !instanceBodiesOf(plan, current.getName()).isEmpty()) {
                owners.add(current);
            }
        }
        return owners;
    }
}
