import { ApplicationContext } from "java:io.micronaut.context";
import { MicronautTest } from "java:io.micronaut.test.extensions.junit5.annotation";
import { List } from "java:java.util";
import { Assertions, Test } from "java:org.junit.jupiter.api";
import { PaymentAuditInterceptor } from "./PaymentAuditInterceptor";
import { PaymentService } from "./PaymentService";

@MicronautTest
export class AuditBindingSpec {

    // tag::test[]
    @Test
    testEveryOccurrenceMustMatch(): void {
        const applicationContext = ApplicationContext.run();
        try {
            const paymentService = applicationContext.getBean(PaymentService);
            paymentService.pay();
            paymentService.refund();

            const interceptor = applicationContext.getBean(PaymentAuditInterceptor);
            Assertions.assertEquals(List.of("pay"), interceptor.getAudited());
        } finally {
            applicationContext.close();
        }
    }
    // end::test[]
}
