import { Singleton } from "java:jakarta.inject";
import { ComposedZip } from "./ComposedZip";

@ComposedZip
@Singleton
export class ZipCodeValidator {
}
