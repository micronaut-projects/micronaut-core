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
package io.micronaut.http.client.jdk;

import io.micronaut.http.client.HttpClientConfiguration;
import org.junit.jupiter.api.Test;

import java.time.Duration;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;

class JdkHttpClientConfigurationCopyTest {

    @Test
    void copiesTheCommonSettingsButNotTheJdkSettings() {
        var original = new DefaultJdkHttpClientConfiguration();
        original.setReadTimeout(Duration.ofSeconds(7));
        original.getJdk().setUseMicronautRedirects(true);

        HttpClientConfiguration copy = original.copy();

        assertEquals(Duration.ofSeconds(7), copy.getReadTimeout().orElseThrow());
        // documented: a JDK client built from the copy uses the default JDK client settings
        assertFalse(copy instanceof JdkHttpClientConfiguration);
    }
}
