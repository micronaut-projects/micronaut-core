// tag::imports[]
import { InterceptorBean } from "java:io.micronaut.aop";
import type { MethodInterceptor, MethodInvocationContext } from "java:io.micronaut.aop";
import { InterceptionTarget } from "java:io.micronaut.context";
import { Prototype } from "java:io.micronaut.context.annotation";
import { Named } from "java:io.micronaut.core.naming";
// end::imports[]
import { Labelled } from "./Labelled";

// tag::interceptor[]
@Prototype
@InterceptorBean(Labelled)
export class LabelInterceptor implements MethodInterceptor.Required<any, string> {

    private readonly label: string;

    constructor(target: InterceptionTarget) { // <1>
        const qualifier = target.definition().getDeclaredQualifier();
        this.label = qualifier instanceof Named
            ? qualifier.getName() : target.definition().getBeanType().getSimpleName(); // <2>
    }

    intercept(context: MethodInvocationContext<any, string>): string {
        return "[" + this.label + "] " + context.proceed();
    }
}
// end::interceptor[]
