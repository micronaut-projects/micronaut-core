// tag::imports[]
import { InterceptorBean } from "java:io.micronaut.aop";
import type { MethodInterceptor, MethodInvocationContext } from "java:io.micronaut.aop";
import { Singleton } from "java:jakarta.inject";
import { Stub } from "./Stub";
// end::imports[]

// tag::class[]
@Singleton
@InterceptorBean(Stub) // <1>
export class StubIntroduction implements MethodInterceptor.Required<any, any> { // <2>

    intercept(context: MethodInvocationContext<any, any>): any {
        return context.getValue( // <3>
            Stub,
            context.getReturnType().getType()
        ).orElse(null); // <4>
    }
}
// end::class[]
