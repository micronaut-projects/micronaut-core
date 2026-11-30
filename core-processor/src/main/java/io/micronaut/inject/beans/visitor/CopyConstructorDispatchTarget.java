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
package io.micronaut.inject.beans.visitor;

import io.micronaut.core.annotation.Internal;
import io.micronaut.inject.ast.ClassElement;
import io.micronaut.inject.ast.FieldElement;
import io.micronaut.inject.ast.MethodElement;
import io.micronaut.inject.ast.ParameterElement;
import io.micronaut.inject.ast.TypedElement;
import io.micronaut.inject.beans.visitor.BeanIntrospectionWriter.BeanPropertyData;
import io.micronaut.inject.writer.DispatchWriter;
import io.micronaut.inject.writer.MethodGenUtils;
import io.micronaut.sourcegen.model.ClassTypeDef;
import io.micronaut.sourcegen.model.ExpressionDef;
import io.micronaut.sourcegen.model.StatementDef;
import io.micronaut.sourcegen.model.TypeDef;
import io.micronaut.sourcegen.model.VariableDef;
import org.jspecify.annotations.NullUnmarked;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * The dispatch target of a generated introspection that changes a property by constructing a copy of the bean:
 * the copy constructor "with" method writer. It is used for a property that has neither a setter, a writable
 * field nor a "with" method and is passed to the constructor of the bean.
 *
 * @author graemerocher
 * @author Denis Stepanov
 * @since 5.3.0
 */
@NullUnmarked
@Internal
final class CopyConstructorDispatchTarget implements DispatchWriter.DispatchTarget {

    private final String introspectionName;
    private final ClassTypeDef beanType;
    private final List<BeanPropertyData> beanProperties;
    private final DispatchWriter dispatchWriter;
    private final MethodElement constructor;
    private final Map<String, Integer> propertyNames = new HashMap<>();
    private StatementDef statement;

    /**
     * @param introspectionName The name of the introspection class being written
     * @param beanType          The bean type
     * @param beanProperties    The properties of the bean, as visited so far and from then on
     * @param dispatchWriter    The dispatch writer of the introspection
     * @param constructor       The constructor the copy is created with
     */
    CopyConstructorDispatchTarget(String introspectionName,
                                  ClassTypeDef beanType,
                                  List<BeanPropertyData> beanProperties,
                                  DispatchWriter dispatchWriter,
                                  MethodElement constructor) {
        this.introspectionName = introspectionName;
        this.beanType = beanType;
        this.beanProperties = beanProperties;
        this.dispatchWriter = dispatchWriter;
        this.constructor = constructor;
    }

    /**
     * Adds a property this target changes.
     *
     * @param propertyName  The name of the property
     * @param dispatchIndex The dispatch index the property is changed through
     */
    void addProperty(String propertyName, int dispatchIndex) {
        propertyNames.put(propertyName, dispatchIndex);
    }

    @Override
    public boolean supportsDispatchOne() {
        return true;
    }

    @Override
    public boolean supportsDispatchMulti() {
        return false;
    }

    @Override
    public StatementDef dispatchOne(int caseValue, ExpressionDef caseExpression, ExpressionDef target, ExpressionDef value) {
        if (statement == null) {
            // The unique statement provided for the switch case should produce one case
            List<StatementDef> statements = new ArrayList<>();
            statements.add(createStatement(caseExpression, target, value, statements));
            statement = StatementDef.multi(statements);
        }
        return statement;
    }

    private StatementDef createStatement(ExpressionDef caseExpression, ExpressionDef target, ExpressionDef value, List<StatementDef> statements) {
        // In this case we have to do the copy constructor approach
        Set<BeanPropertyData> constructorProps = new LinkedHashSet<>();

        boolean isMutable = true;
        String nonMutableMessage = null;
        ParameterElement[] parameters = constructor.getParameters();
        Object[] constructorArguments = new Object[parameters.length];
        boolean[] newValueArguments = new boolean[parameters.length];

        for (int i = 0; i < parameters.length; i++) {
            ParameterElement parameter = parameters[i];
            String parameterName = parameter.getName();
            String propertyName = resolvePropertyNameForConstructorArgument(parameterName);

            BeanPropertyData prop = beanProperties.stream()
                .filter(bp -> bp.name().equals(propertyName))
                .findAny().orElse(null);

            Integer propertyIndex = propertyNames.get(propertyName);
            if (propertyIndex != null && propertyNames.size() == 1) {
                newValueArguments[i] = true;
                if (prop != null) {
                    constructorProps.add(prop);
                }
                continue;
            }

            int readDispatchIndex = prop == null ? -1 : prop.getDispatchIndex();
            if (readDispatchIndex != -1) {
                Object member;
                ClassElement propertyType;
                DispatchWriter.DispatchTarget dispatchTarget = dispatchWriter.getDispatchTargets().get(readDispatchIndex);
                if (dispatchTarget instanceof DispatchWriter.MethodDispatchTarget methodDispatchTarget) {
                    MethodElement methodElement = methodDispatchTarget.getMethodElement();
                    propertyType = methodElement.getGenericReturnType();
                    member = methodElement;
                } else if (dispatchTarget instanceof DispatchWriter.FieldGetDispatchTarget fieldGetDispatchTarget) {
                    FieldElement field = fieldGetDispatchTarget.getField();
                    propertyType = field.getGenericType();
                    member = field;
                } else if (dispatchTarget instanceof DispatchWriter.FieldGetReflectionDispatchTarget fieldGetDispatchTarget) {
                    FieldElement field = fieldGetDispatchTarget.getField();
                    propertyType = field.getGenericType();
                    member = field;
                } else {
                    throw new IllegalStateException();
                }
                if (propertyType.isAssignable(parameter.getGenericType())) {
                    constructorArguments[i] = member;
                    constructorProps.add(prop);
                } else {
                    isMutable = false;
                    nonMutableMessage = "Cannot create copy of type [" + beanType.getName() + "]. Property of type [" + propertyType.getName() + "] is not assignable to constructor argument [" + parameterName + "]";
                }
            } else {
                isMutable = false;
                nonMutableMessage = "Cannot create copy of type [" + beanType.getName() + "]. Constructor contains argument [" + parameterName + "] that is not a readable property";
                break;
            }
        }

        if (isMutable) {
            return target.cast(beanType).newLocal("prevBean", prevBeanVar -> {
                List<ExpressionDef> values = new ArrayList<>(constructorArguments.length);
                for (int i = 0; i < parameters.length; i++) {
                    ParameterElement parameter = parameters[i];
                    Object constructorArgument = constructorArguments[i];

                    Integer propertyIndex = propertyNames.get(resolvePropertyNameForConstructorArgument(parameter.getName()));
                    ExpressionDef paramExp;
                    if (newValueArguments[i]) {
                        paramExp = value.cast(TypeDef.erasure(parameter.getType()));
                    } else if (propertyIndex != null) {
                        ExpressionDef oldValueExp;
                        if (constructorArgument instanceof MethodElement readMethod) {
                            oldValueExp = prevBeanVar.invoke(readMethod);
                        } else {
                            oldValueExp = prevBeanVar.field((FieldElement) constructorArgument);
                        }
                        ExpressionDef.Cast newPropertyValue = value.cast(TypeDef.erasure(parameter.getType()));
                        paramExp = caseExpression.equalsStructurally(ExpressionDef.constant((int) propertyIndex)).doIfElse(
                            newPropertyValue,
                            oldValueExp
                        );
                    } else {
                        ExpressionDef oldValueExp;
                        if (constructorArgument instanceof MethodElement readMethod) {
                            oldValueExp = prevBeanVar.invoke(readMethod);
                        } else {
                            oldValueExp = prevBeanVar.field((FieldElement) constructorArgument);
                        }
                        paramExp = oldValueExp;
                    }
                    values.add(paramExp);
                }

                // NOTE: It doesn't make sense to check defaults for the copy constructor
                ExpressionDef newInstance = MethodGenUtils.invokeBeanConstructor(
                    ClassElement.of(introspectionName),
                    constructor,
                    false,
                    values,
                    statements
                );
                return withSetSettersAndFields(newInstance, prevBeanVar, constructorProps);
            });
        } else {
            // In this case the bean cannot be mutated via either copy constructor or setter so simply throw an exception
            return ClassTypeDef.of(UnsupportedOperationException.class).instantiate(ExpressionDef.constant(nonMutableMessage)).doThrow();
        }
    }

    @Override
    public StatementDef dispatch(ExpressionDef target, ExpressionDef valuesArray) {
        throw new IllegalStateException("Not supported");
    }

    private StatementDef withSetSettersAndFields(ExpressionDef newInstance,
                                                 VariableDef prevBeanVar,
                                                 Set<BeanPropertyData> constructorProps) {
        List<BeanPropertyData> readWriteProps = beanProperties.stream()
                .filter(bp -> bp.setDispatchIndex() != -1 && bp.getDispatchIndex() != -1 && !constructorProps.contains(bp)).toList();

        if (readWriteProps.isEmpty()) {
            return newInstance.returning();
        }
        return newInstance
                .newLocal("newBean", newBeanVar -> {
                    List<StatementDef> statements = new ArrayList<>();
                    for (BeanPropertyData readWriteProp : readWriteProps) {
                        DispatchWriter.DispatchTarget readDispatch = dispatchWriter.getDispatchTargets().get(readWriteProp.getDispatchIndex());
                        ExpressionDef oldValueExp;
                        if (readDispatch instanceof DispatchWriter.MethodDispatchTarget methodDispatchTarget) {
                            MethodElement readMethod = methodDispatchTarget.getMethodElement();
                            oldValueExp = prevBeanVar.invoke(readMethod);
                        } else if (readDispatch instanceof DispatchWriter.FieldGetDispatchTarget fieldGetDispatchTarget) {
                            FieldElement fieldElement = fieldGetDispatchTarget.getField();
                            oldValueExp = prevBeanVar.field(fieldElement);
                        } else if (readDispatch instanceof DispatchWriter.FieldGetReflectionDispatchTarget fieldGetDispatchTarget) {
                            FieldElement fieldElement = fieldGetDispatchTarget.getField();
                            oldValueExp = prevBeanVar.field(fieldElement);
                        } else {
                            throw new IllegalStateException();
                        }

                        DispatchWriter.DispatchTarget writeDispatch = dispatchWriter.getDispatchTargets().get(readWriteProp.setDispatchIndex());
                        if (writeDispatch instanceof DispatchWriter.MethodDispatchTarget methodDispatchTarget) {
                            MethodElement writeMethod = methodDispatchTarget.getMethodElement();
                            statements.add(
                                    newBeanVar.invoke(
                                            writeMethod,
                                            oldValueExp
                                    )
                            );
                        } else if (writeDispatch instanceof DispatchWriter.FieldSetDispatchTarget fieldSetDispatchTarget) {
                            FieldElement fieldElement = fieldSetDispatchTarget.getField();
                            statements.add(
                                    newBeanVar.field(fieldElement).assign(oldValueExp)
                            );
                        } else if (writeDispatch instanceof DispatchWriter.FieldSetReflectionDispatchTarget fieldSetDispatchTarget) {
                            FieldElement fieldElement = fieldSetDispatchTarget.getField();
                            statements.add(
                                    newBeanVar.field(fieldElement).assign(oldValueExp)
                            );
                        } else {
                            throw new IllegalStateException();
                        }

                    }
                    statements.add(newBeanVar.returning());
                    return StatementDef.multi(statements);
                });
    }

    @Override
    public MethodElement getMethodElement() {
        return null;
    }

    @Override
    public TypedElement getDeclaringType() {
        return constructor.getDeclaringType();
    }

    private String resolvePropertyNameForConstructorArgument(String parameterName) {
        if (hasBeanProperty(parameterName)) {
            return parameterName;
        }
        if (parameterName.length() > 1 && parameterName.charAt(0) == '$') {
            String accessorPropertyName = "$" + Character.toUpperCase(parameterName.charAt(1)) + parameterName.substring(2);
            if (hasBeanProperty(accessorPropertyName)) {
                return accessorPropertyName;
            }
        }
        return parameterName;
    }

    private boolean hasBeanProperty(String propertyName) {
        return propertyNames.containsKey(propertyName) ||
            beanProperties.stream().anyMatch(bp -> bp.name().equals(propertyName));
    }

}
