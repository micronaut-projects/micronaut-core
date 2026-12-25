import type { int } from "micronaut";
import { CylinderProvider } from "./CylinderProvider";

// tag::class[]
export class V6 implements CylinderProvider {
    getCylinders(): int {
        return 6;
    }
}
// end::class[]
