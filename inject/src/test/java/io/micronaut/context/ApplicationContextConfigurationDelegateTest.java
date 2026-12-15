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
package io.micronaut.context;

import org.junit.jupiter.api.Test;

import java.lang.reflect.Array;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ApplicationContextConfigurationDelegateTest {

    @Test
    void disabledPackageDeductionIsHonouredWhenTheContextSuppliesTheConversionService() {
        try (ApplicationContext context = ApplicationContext.builder().deducePackage(false).start()) {
            assertTrue(context.getEnvironment().getPackages().isEmpty(),
                () -> "Unexpected packages: " + context.getEnvironment().getPackages());
        }
    }

    @Test
    void forwardsEveryConfigurationMethodToTheDelegate() throws Exception {
        List<String> forwarded = new ArrayList<>();
        List<Object[]> forwardedArguments = new ArrayList<>();
        ApplicationContextConfiguration target = (ApplicationContextConfiguration) Proxy.newProxyInstance(
            getClass().getClassLoader(),
            new Class<?>[]{ApplicationContextConfiguration.class},
            (proxy, method, args) -> {
                forwarded.add(signature(method));
                forwardedArguments.add(args == null ? new Object[0] : args);
                return defaultValue(method.getReturnType());
            });
        ApplicationContextConfiguration delegate = new ApplicationContextConfigurationDelegate(target);

        List<Method> methods = new ArrayList<>();
        for (Method method : ApplicationContextConfiguration.class.getMethods()) {
            if (!Modifier.isStatic(method.getModifiers())) {
                methods.add(method);
            }
        }
        assertFalse(methods.isEmpty());
        for (Method method : methods) {
            Method override = ApplicationContextConfigurationDelegate.class.getDeclaredMethod(method.getName(), method.getParameterTypes());
            assertEquals(ApplicationContextConfigurationDelegate.class, override.getDeclaringClass(), method::toString);
            Object[] arguments = arguments(method);
            forwarded.clear();
            forwardedArguments.clear();
            try {
                method.invoke(delegate, arguments);
            } catch (InvocationTargetException e) {
                throw new AssertionError("Invoking " + method + " failed", e.getCause());
            }
            assertEquals(List.of(signature(method)), forwarded, () -> method + " is not forwarded to the delegate");
            Object[] received = forwardedArguments.get(0);
            assertEquals(arguments.length, received.length, () -> method + " forwards the wrong number of arguments");
            for (int i = 0; i < arguments.length; i++) {
                assertSame(arguments[i], received[i], method + " does not forward argument " + i);
            }
        }
    }

    /**
     * Builds the arguments a configuration method is invoked with: a distinct instance for each interface parameter,
     * so that forwarding can be checked by identity, and the default value for any other type.
     */
    private Object[] arguments(Method method) {
        Class<?>[] types = method.getParameterTypes();
        Object[] arguments = new Object[types.length];
        for (int i = 0; i < types.length; i++) {
            Class<?> type = types[i];
            if (type.isInterface()) {
                arguments[i] = Proxy.newProxyInstance(
                    getClass().getClassLoader(),
                    new Class<?>[]{type},
                    (proxy, m, args) -> switch (m.getName()) {
                        case "equals" -> proxy == args[0];
                        case "hashCode" -> System.identityHashCode(proxy);
                        case "toString" -> "argument of type " + type.getName();
                        default -> defaultValue(m.getReturnType());
                    });
            } else {
                arguments[i] = defaultValue(type);
            }
        }
        return arguments;
    }

    private static String signature(Method method) {
        return method.getName() + Arrays.toString(method.getParameterTypes());
    }

    private static Object defaultValue(Class<?> type) {
        if (!type.isPrimitive() || type == void.class) {
            return null;
        }
        return Array.get(Array.newInstance(type, 1), 0);
    }
}
