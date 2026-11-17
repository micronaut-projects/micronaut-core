import { Singleton } from "java:jakarta.inject";
import { ComposedZip } from "./ComposedZip";

@ComposedZip({ max: 20 })
@Singleton
export class CustomZipCodeValidator {
}
