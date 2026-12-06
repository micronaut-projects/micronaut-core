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
package io.micronaut.inject.beans;

import io.micronaut.core.annotation.AnnotationMetadata;
import io.micronaut.core.beans.BeanMethod;
import io.micronaut.core.beans.BeanProperty;
import io.micronaut.core.beans.BeanReadProperty;
import io.micronaut.core.beans.BeanWriteProperty;
import io.micronaut.core.beans.UnsafeBeanReadProperty;
import io.micronaut.core.beans.UnsafeBeanWriteProperty;
import io.micronaut.core.type.Argument;
import io.micronaut.core.type.ReturnType;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Method;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

@SuppressWarnings({"unchecked", "rawtypes"})
class AbstractInitializableBeanIntrospectionTest {

    @Test
    void readOnlyBeanPropertyUsesNullForNoArgumentDispatch() {
        TestBean bean = new TestBean();
        TestBeanIntrospection introspection = new TestBeanIntrospection();
        BeanReadProperty<TestBean, Object> property = introspection.getBeanReadProperties().iterator().next();

        assertSame(bean, property.get(bean));
        assertNull(introspection.lastDispatchArgument);

        assertSame(bean, ((UnsafeBeanReadProperty<TestBean, Object>) property).getUnsafe(bean));
        assertNull(introspection.lastDispatchArgument);
    }

    @Test
    void primitiveBeanWritePropertyUsesVoidDispatch() {
        PrimitiveTestBean bean = new PrimitiveTestBean();
        PrimitiveTestBeanIntrospection introspection = new PrimitiveTestBeanIntrospection();
        UnsafeBeanWriteProperty<PrimitiveTestBean, Object> writeProperty = (UnsafeBeanWriteProperty<PrimitiveTestBean, Object>) introspection.getWriteProperty("value").orElseThrow();
        UnsafeBeanReadProperty<PrimitiveTestBean, Object> readProperty = (UnsafeBeanReadProperty<PrimitiveTestBean, Object>) introspection.getReadProperty("value").orElseThrow();

        writeProperty.setIntUnsafe(bean, 42);

        assertEquals(42, bean.value);
        assertTrue(introspection.voidSetterUsed);
        assertFalse(introspection.objectSetterUsed);
        assertEquals(42, readProperty.getIntUnsafe(bean));
    }

    @Test
    void primitiveBeanWritePropertyFallsBackToBoxedDispatch() {
        PrimitiveTestBean bean = new PrimitiveTestBean();
        BoxedPrimitiveFallbackIntrospection introspection = new BoxedPrimitiveFallbackIntrospection();
        UnsafeBeanWriteProperty<PrimitiveTestBean, Object> writeProperty = (UnsafeBeanWriteProperty<PrimitiveTestBean, Object>) introspection.getWriteProperty("value").orElseThrow();

        writeProperty.setIntUnsafe(bean, 99);

        assertEquals(99, bean.value);
        assertTrue(introspection.voidSetterUsed);
        assertFalse(introspection.objectSetterUsed);
        assertEquals(Integer.valueOf(99), introspection.lastValue);

        assertNull(introspection.dispatchSetInt(1, bean, 100));
        assertEquals(100, bean.value);
        assertTrue(introspection.objectSetterUsed);
        assertEquals(Integer.valueOf(100), introspection.lastValue);
    }

    @Test
    void primitiveBeanReadPropertyFallsBackToBoxedDispatch() {
        PrimitiveTestBean bean = new PrimitiveTestBean();
        bean.value = 123;
        BoxedPrimitiveFallbackIntrospection introspection = new BoxedPrimitiveFallbackIntrospection();
        UnsafeBeanReadProperty<PrimitiveTestBean, Object> readProperty = (UnsafeBeanReadProperty<PrimitiveTestBean, Object>) introspection.getReadProperty("value").orElseThrow();

        assertEquals(123, readProperty.getIntUnsafe(bean));
        assertTrue(introspection.objectGetterUsed);
        assertFalse(introspection.objectSetterUsed);
    }

    @Test
    void sharedPropertyListsAndIndexedLookupsForStandardReadWriteBean() {
        PrimitiveTestBeanIntrospection introspection = new PrimitiveTestBeanIntrospection();

        assertSame(introspection.getBeanProperties(), introspection.getBeanReadProperties());
        assertNotSame(introspection.getBeanProperties(), introspection.getBeanWriteProperties());
        assertSame(introspection.getProperty("value").orElseThrow(), introspection.getReadProperty("value").orElseThrow());
        assertNotSame(introspection.getProperty("value").orElseThrow(), introspection.getWriteProperty("value").orElseThrow());
        assertTrue(introspection.getReadProperty((String) null).isEmpty());
        assertTrue(introspection.getWriteProperty((String) null).isEmpty());
        assertTrue(introspection.getReadProperty("missing").isEmpty());
        assertTrue(introspection.getWriteProperty("missing").isEmpty());
        assertArrayEquals(new String[]{"value"}, introspection.getPropertyNames());
        assertArrayEquals(new String[]{"value"}, introspection.getReadPropertyNames());
    }

    @Test
    void readOnlyIntrospectionSharesReadListAndHasEmptyWriteList() {
        TestBeanIntrospection introspection = new TestBeanIntrospection();

        assertSame(introspection.getBeanProperties(), introspection.getBeanReadProperties());
        assertTrue(introspection.getBeanWriteProperties().isEmpty());
        assertTrue(introspection.getWriteProperty("anything").isEmpty());
        assertTrue(introspection.getReadProperty((String) null).isEmpty());
        assertArrayEquals(new String[]{"object"}, introspection.getReadPropertyNames());
    }

    @Test
    void mixedPropertiesWithDistinctArgumentsAndWriteOnlyAndCachedMethodReturnType() {
        MixedBeanIntrospection introspection = new MixedBeanIntrospection();

        assertNotSame(introspection.getBeanProperties(), introspection.getBeanReadProperties());
        assertNotSame(introspection.getBeanProperties(), introspection.getBeanWriteProperties());
        assertArrayEquals(new String[]{"distinct", "writeOnly", "readOnly"}, introspection.getPropertyNames());
        assertArrayEquals(new String[]{"distinct", "readOnly"}, introspection.getReadPropertyNames());

        BeanReadProperty<PrimitiveTestBean, Object> distinctRead = introspection.getReadProperty("distinct").orElseThrow();
        BeanWriteProperty<PrimitiveTestBean, Object> distinctWrite = introspection.getWriteProperty("distinct").orElseThrow();
        assertEquals(CharSequence.class, distinctRead.getType());
        assertEquals(Object.class, distinctWrite.getType());

        assertTrue(introspection.getReadProperty("writeOnly").isEmpty());
        BeanWriteProperty<PrimitiveTestBean, Object> writeOnlyWrite = introspection.getWriteProperty("writeOnly").orElseThrow();
        BeanProperty<PrimitiveTestBean, Object> writeOnlyProp = introspection.getProperty("writeOnly").orElseThrow();
        assertTrue(writeOnlyProp.isWriteOnly());
        PrimitiveTestBean bean = new PrimitiveTestBean();
        assertSame(bean, writeOnlyProp.withValue(bean, 77));
        assertEquals(77, bean.value);
        assertSame(bean, writeOnlyWrite.withValue(bean, 88));
        assertEquals(88, bean.value);

        assertTrue(introspection.getWriteProperty("readOnly").isEmpty());
        assertTrue(introspection.getReadProperty("readOnly").isPresent());

        BeanMethod<PrimitiveTestBean, Object> method = introspection.getBeanMethods().iterator().next();
        ReturnType<Object> rt1 = method.getReturnType();
        ReturnType<Object> rt2 = method.getReturnType();
        assertSame(rt1, rt2);
        assertEquals(String.class, rt1.getType());
    }

    @Test
    void fullPropertySkipsMutableSetterForSameReferenceWhileWritePropertyAlwaysInvokesIt() {
        SideEffectBean bean = new SideEffectBean();
        String sameValue = "unchanged";
        bean.name = sameValue;
        SideEffectBeanIntrospection introspection = new SideEffectBeanIntrospection();
        BeanProperty<SideEffectBean, Object> fullProp = introspection.getProperty("name").orElseThrow();
        BeanWriteProperty<SideEffectBean, Object> writeProp = introspection.getWriteProperty("name").orElseThrow();

        assertSame(bean, fullProp.withValue(bean, sameValue));
        assertEquals(0, introspection.setterCalls);
        assertEquals(1, introspection.getterCalls);

        assertSame(bean, writeProp.withValue(bean, sameValue));
        assertEquals(1, introspection.setterCalls);
        assertEquals(1, introspection.getterCalls);
    }

    private static final class TestBean {
    }

    private static final class PrimitiveTestBean {
        private int value;
    }

    private static final class TestBeanIntrospection extends AbstractInitializableBeanIntrospection<TestBean> {
        private Object lastDispatchArgument = new Object();

        private TestBeanIntrospection() {
            super(
                TestBean.class,
                null,
                null,
                null,
                new BeanPropertyRef[] {
                    new BeanPropertyRef<>(
                        Argument.OBJECT_ARGUMENT,
                        Argument.OBJECT_ARGUMENT,
                        null,
                        0,
                        -1,
                        -1,
                        true,
                        false
                    )
                },
                null
            );
        }

        @Override
        @SuppressWarnings({"unchecked", "TypeParameterUnusedInFormals"})
        protected <V> V dispatchOne(int index, Object target, Object arg) {
            lastDispatchArgument = arg;
            return (V) target;
        }

        @Override
        protected Method getTargetMethodByIndex(int index) {
            throw new UnsupportedOperationException();
        }
    }

    private static final class PrimitiveTestBeanIntrospection extends AbstractInitializableBeanIntrospection<PrimitiveTestBean> {
        private boolean voidSetterUsed;
        private boolean objectSetterUsed;

        private PrimitiveTestBeanIntrospection() {
            super(
                PrimitiveTestBean.class,
                null,
                null,
                null,
                primitiveProperties(),
                null
            );
        }

        @Override
        protected int dispatchGetInt(int index, Object target) {
            if (index != 0) {
                throw unknownDispatchAtIndexException(index);
            }
            return ((PrimitiveTestBean) target).value;
        }

        @Override
        protected Object dispatchSetInt(int index, Object target, int value) {
            objectSetterUsed = true;
            if (index != 1) {
                throw unknownDispatchAtIndexException(index);
            }
            ((PrimitiveTestBean) target).value = value;
            return null;
        }

        @Override
        protected void dispatchSetIntVoid(int index, Object target, int value) {
            voidSetterUsed = true;
            if (index != 1) {
                throw unknownDispatchAtIndexException(index);
            }
            ((PrimitiveTestBean) target).value = value;
        }

        @Override
        protected Method getTargetMethodByIndex(int index) {
            throw new UnsupportedOperationException();
        }

        private static BeanPropertyRef[] primitiveProperties() {
            Argument<Integer> argument = Argument.of(int.class, "value");
            return new BeanPropertyRef[] {
                new BeanPropertyRef<>(
                    argument,
                    argument,
                    argument,
                    0,
                    1,
                    -1,
                    false,
                    true
                )
            };
        }
    }

    private static final class BoxedPrimitiveFallbackIntrospection extends AbstractInitializableBeanIntrospection<PrimitiveTestBean> {
        private boolean objectGetterUsed;
        private boolean voidSetterUsed;
        private boolean objectSetterUsed;
        private Object lastValue;

        private BoxedPrimitiveFallbackIntrospection() {
            super(
                PrimitiveTestBean.class,
                null,
                null,
                null,
                PrimitiveTestBeanIntrospection.primitiveProperties(),
                null
            );
        }

        @Override
        @SuppressWarnings({"unchecked", "TypeParameterUnusedInFormals"})
        protected <V> V dispatchOne(int index, Object target, Object arg) {
            if (index == 0) {
                objectGetterUsed = true;
                return (V) Integer.valueOf(((PrimitiveTestBean) target).value);
            }
            objectSetterUsed = true;
            setValue(index, target, arg);
            return null;
        }

        @Override
        protected void dispatchOneVoid(int index, Object target, Object arg) {
            voidSetterUsed = true;
            setValue(index, target, arg);
        }

        @Override
        protected Method getTargetMethodByIndex(int index) {
            throw new UnsupportedOperationException();
        }

        private void setValue(int index, Object target, Object arg) {
            if (index != 1) {
                throw unknownDispatchAtIndexException(index);
            }
            lastValue = arg;
            ((PrimitiveTestBean) target).value = (Integer) arg;
        }
    }

    private static final class MixedBeanIntrospection extends AbstractInitializableBeanIntrospection<PrimitiveTestBean> {
        private MixedBeanIntrospection() {
            super(
                PrimitiveTestBean.class,
                AnnotationMetadata.EMPTY_METADATA,
                AnnotationMetadata.EMPTY_METADATA,
                Argument.ZERO_ARGUMENTS,
                new BeanPropertyRef[]{
                    new BeanPropertyRef(
                        Argument.of(String.class, "distinct"),
                        Argument.of(CharSequence.class, "distinct"),
                        Argument.of(Object.class, "distinct"),
                        0,
                        1,
                        -1,
                        false,
                        true
                    ),
                    new BeanPropertyRef<>(
                        Argument.of(int.class, "writeOnly"),
                        null,
                        null,
                        -1,
                        2,
                        -1,
                        false,
                        true
                    ),
                    new BeanPropertyRef<>(
                        Argument.of(int.class, "readOnly"),
                        null,
                        null,
                        3,
                        -1,
                        -1,
                        true,
                        false
                    )
                },
                new BeanMethodRef[]{
                    new BeanMethodRef<>(
                        Argument.of(String.class),
                        "compute",
                        AnnotationMetadata.EMPTY_METADATA,
                        Argument.ZERO_ARGUMENTS,
                        4
                    )
                }
            );
        }

        @Override
        protected void dispatchOneVoid(int index, Object target, Object value) {
            if (index == 2) {
                ((PrimitiveTestBean) target).value = (Integer) value;
            }
        }

        @Override
        protected Method getTargetMethodByIndex(int index) {
            throw new UnsupportedOperationException();
        }
    }

    private static final class SideEffectBean {
        private String name;
    }

    private static final class SideEffectBeanIntrospection extends AbstractInitializableBeanIntrospection<SideEffectBean> {
        private int getterCalls;
        private int setterCalls;

        private SideEffectBeanIntrospection() {
            super(
                SideEffectBean.class,
                AnnotationMetadata.EMPTY_METADATA,
                AnnotationMetadata.EMPTY_METADATA,
                Argument.ZERO_ARGUMENTS,
                new BeanPropertyRef[]{
                    new BeanPropertyRef<>(Argument.of(String.class, "name"), 0, 1, -1, false, true)
                },
                null
            );
        }

        @Override
        @SuppressWarnings({"unchecked", "TypeParameterUnusedInFormals"})
        protected <V> V dispatchOne(int index, Object target, Object value) {
            if (index == 0) {
                getterCalls++;
                return (V) ((SideEffectBean) target).name;
            }
            throw unknownDispatchAtIndexException(index);
        }

        @Override
        protected void dispatchOneVoid(int index, Object target, Object value) {
            if (index == 1) {
                setterCalls++;
                ((SideEffectBean) target).name = (String) value;
                return;
            }
            throw unknownDispatchAtIndexException(index);
        }

        @Override
        protected Method getTargetMethodByIndex(int index) {
            throw new UnsupportedOperationException();
        }
    }
}
