// tag::imports[]
import { InterceptorBean } from "java:io.micronaut.aop";
import type { MethodInterceptor, MethodInvocationContext } from "java:io.micronaut.aop";
import { Prototype } from "java:io.micronaut.context.annotation";
import { OneObject } from "java:io.micronaut.context.typescript";
// end::imports[]
import { Audited } from "./Audited";

// tag::interceptor[]
@Prototype // <1>
@OneObject
@InterceptorBean(Audited)
export class AuditInterceptor implements MethodInterceptor.Required<any, string> {

    private calls = 0; // <2>

    intercept(context: MethodInvocationContext<any, string>): string {
        this.calls++;
        return context.proceed() + " (call " + this.calls + ")";
    }
}
// end::interceptor[]
