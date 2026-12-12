import { annotation } from "micronaut";
import type { int } from "micronaut";

class SizeMembers {
    min?: int = 0;
    max?: int = 100;
}
export const Size = annotation(SizeMembers);
