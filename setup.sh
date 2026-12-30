#!/bin/bash
# Limits how many test JVMs and compilers a CI build runs at a time: by default as many as there are
# processors, 4, each with 2 or 3 GB next to Gradle and its daemons. That does not fit a runner with
# 16 GB, which then goes away in the middle of the build.
if [ "$GITHUB_ACTIONS" = "true" ]; then
    gradle_home="${GRADLE_USER_HOME:-$HOME/.gradle}"
    mkdir -p "$gradle_home"
    printf '\norg.gradle.workers.max=3\n' >> "$gradle_home/gradle.properties"
fi
./gradlew pTML
