// tag::imports[]
import { InterceptorBean } from "java:io.micronaut.aop";
import type { MethodInterceptor, MethodInvocationContext } from "java:io.micronaut.aop";
import { Singleton } from "java:jakarta.inject";
import { IllegalArgumentException } from "java:java.lang";
import { NotNull } from "./NotNull";
// end::imports[]

// tag::interceptor[]
@Singleton
@InterceptorBean(NotNull) // <1>
export class NotNullInterceptor implements MethodInterceptor.Required<any, any> { // <2>
    intercept(context: MethodInvocationContext<any, any>): any {
        const parameters = context.getParameters();
        const nullParam = [...parameters.keySet()]
            .find(name => parameters.get(name)?.getValue() === null); // <3>
        if (nullParam !== undefined) {
            throw new IllegalArgumentException(`Null parameter [${nullParam}] not allowed`); // <4>
        }
        return context.proceed(); // <5>
    }
}
// end::interceptor[]
