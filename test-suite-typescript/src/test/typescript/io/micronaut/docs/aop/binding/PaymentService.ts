import { Singleton } from "java:jakarta.inject";
import { Audit } from "./Audit";

// tag::example[]
@Singleton
@Audit({ value: "security", reason: "card data" }) // <1>
@Audit("billing")
export class PaymentService {

    pay(): void { // <2>
        // charge the payment
    }

    @Audit("billing") // <3>
    refund(): void {
        // return the payment
    }
}
// end::example[]
