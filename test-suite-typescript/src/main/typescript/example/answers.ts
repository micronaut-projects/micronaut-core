import { Answers } from "java:example.questions";
import { Singleton } from "java:jakarta.inject";

@Singleton
export class SamAnswers implements Answers {
    answer(question: string): string {
        return question + "? Sam";
    }
}
