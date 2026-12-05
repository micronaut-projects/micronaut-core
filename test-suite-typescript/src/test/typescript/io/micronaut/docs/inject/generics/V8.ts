import type { int } from "micronaut";
import { CylinderProvider } from "./CylinderProvider";

// tag::class[]
export class V8 implements CylinderProvider {
    getCylinders(): int {
        return 8;
    }
}
// end::class[]
