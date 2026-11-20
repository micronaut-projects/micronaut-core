import { Class } from "java:java.lang";
import { Field, Method } from "java:java.lang.reflect";
import type { JavaClass } from "micronaut";

// What the tests of the guide ask of a Java type, to see the signatures the build wrote for TypeScript
export interface JavaType {
    getName(): string;
    getMethod(name: string, ...parameterTypes: JavaClass[]): Method;
    getField(name: string): Field;
    getSuperclass(): JavaClass;
    isEnum(): boolean;
    isAssignableFrom(type: JavaClass): boolean;
    isInstance(value: unknown): boolean;
}

export function javaType(name: string): JavaType {
    return Class.forName(name) as unknown as JavaType;
}

export function javaClass(name: string): JavaClass {
    return Class.forName(name);
}
