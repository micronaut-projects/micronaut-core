/*
 * Copyright 2017-2026 original authors
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 * https://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
package example.questions;

import jakarta.inject.Singleton;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

/**
 * A blocking client of Java, as those a test uses are: it has the question answered on another thread, and the
 * thread that asked waits.
 */
@Singleton
public class Questions {

    private final Answers answers;

    Questions(Answers answers) {
        this.answers = answers;
    }

    /**
     * @param question The question
     * @return The question, which is not asked yet
     */
    public Asked ask(String question) {
        return new Asked(answers, question);
    }

    /**
     * A question that can be asked.
     */
    public static final class Asked {
        private final Answers answers;
        private final String question;

        private Asked(Answers answers, String question) {
            this.answers = answers;
            this.question = question;
        }

        /**
         * Asks until every event loop has had the question, since they are given calls in turn.
         *
         * @return The answers
         * @throws InterruptedException If the thread that waits is interrupted
         * @throws ExecutionException If an answer fails
         * @throws TimeoutException If there is no answer in time
         */
        public List<String> answers() throws InterruptedException, ExecutionException, TimeoutException {
            List<String> given = new ArrayList<>();
            for (int i = 0; i < 2 * Runtime.getRuntime().availableProcessors(); i++) {
                given.add(CompletableFuture.supplyAsync(() -> answers.answer(question)).get(10, TimeUnit.SECONDS));
            }
            return given;
        }
    }
}
