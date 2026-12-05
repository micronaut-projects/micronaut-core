// tag::imports[]
import type { MethodInterceptor, MethodInvocationContext } from "java:io.micronaut.aop";
import { OneObject } from "java:io.micronaut.context.typescript";
import { Singleton } from "java:jakarta.inject";
import { Audit } from "./Audit";
// end::imports[]

// tag::interceptor[]
@Singleton
@OneObject
@Audit("security") // <1>
@Audit("billing")
export class PaymentAuditInterceptor implements MethodInterceptor.Required<any, any> {

    private readonly audited: string[] = [];

    intercept(context: MethodInvocationContext<any, any>): any {
        this.audited.push(context.getMethodName());
        return context.proceed();
    }

    getAudited(): string[] {
        return this.audited;
    }
}
// end::interceptor[]
