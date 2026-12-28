/*
 * Copyright 2017-2020 original authors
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
package io.micronaut.context.env;

import org.jspecify.annotations.Nullable;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Loads properties from environment variables via {@link System#getenv()}.
 *
 * @author Graeme Rocher
 * @since 1.0
 */
public class EnvironmentPropertySource extends MapPropertySource {

    /**
     * The position of the loader.
     */
    public static final int POSITION = SystemPropertiesPropertySource.POSITION - 100;

    /**
     * Constant for Environment property source.
     */
    public static final String NAME = "env";
    public static final Origin ORIGIN = Origin.of("System.env");

    /**
     * Default constructor.
     */
    public EnvironmentPropertySource() {
        super(NAME, getEnv(null, null));
    }

    /**
     * Allows for control over which environment variables are included.
     *
     * @param includes The environment variables to include in configuration
     * @param excludes The environment variables to exclude from configuration
     */
    public EnvironmentPropertySource(@Nullable List<String> includes, @Nullable List<String> excludes) {
        super(NAME, getEnv(includes, excludes));
    }

    @Override
    public int getOrder() {
        return POSITION;
    }

    @Override
    public Origin getOrigin() {
        return ORIGIN;
    }

    @Override
    public PropertyConvention getConvention() {
        return PropertyConvention.ENVIRONMENT_VARIABLE;
    }

    static Map<String, String> getEnv(@Nullable List<String> includes, @Nullable List<String> excludes) {
        return getEnv(CachedEnvironment.getenv(), includes, excludes);
    }

    static Map getEnv(Map<String, String> env, @Nullable List<String> includes, @Nullable List<String> excludes) {
        Map<String, String> result = LinkedHashMap.newLinkedHashMap(env.size());
        for (Map.Entry<String, String> entry : env.entrySet()) {
            String envVar = entry.getKey();
            if (excludes != null && excludes.contains(envVar)) {
                continue;
            }
            if (includes != null && !includes.contains(envVar)) {
                continue;
            }

            result.put(convertListIndexes(envVar), entry.getValue());
        }

        return result;
    }

    /**
     * Equivalent to {@code Pattern.compile("_([0-9]{1,2})(?:_|$)").matcher(envVar).replaceAll("[$1]")}
     * without allocating a {@link java.util.regex.Matcher} when no list index pattern is present.
     */
    private static String convertListIndexes(String envVar) {
        int len = envVar.length();
        int idx = envVar.indexOf('_');
        if (idx < 0 || idx + 1 >= len) {
            return envVar;
        }
        StringBuilder sb = null;
        int lastCopied = 0;
        int i = idx;
        while (i < len) {
            if (envVar.charAt(i) == '_' && i + 1 < len) {
                char c1 = envVar.charAt(i + 1);
                if (c1 >= '0' && c1 <= '9') {
                    int digitEnd = i + 2;
                    if (digitEnd < len) {
                        char c2 = envVar.charAt(digitEnd);
                        if (c2 >= '0' && c2 <= '9') {
                            digitEnd++;
                        }
                    }
                    if (digitEnd == len || envVar.charAt(digitEnd) == '_') {
                        if (sb == null) {
                            sb = new StringBuilder(len + 4);
                        }
                        sb.append(envVar, lastCopied, i);
                        sb.append('[');
                        sb.append(envVar, i + 1, digitEnd);
                        sb.append(']');
                        int matchEnd = digitEnd < len ? digitEnd + 1 : digitEnd;
                        lastCopied = matchEnd;
                        i = matchEnd;
                        continue;
                    }
                }
            }
            i++;
        }
        if (sb == null) {
            return envVar;
        }
        if (lastCopied < len) {
            sb.append(envVar, lastCopied, len);
        }
        return sb.toString();
    }
}
