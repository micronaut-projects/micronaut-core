# TypeScript native-image tests

An application written in TypeScript (`src/main/typescript`), with a bean written in Java that it calls
(`src/main/java`), and tests written in Java that start the server and call it over HTTP. The tests run on the
JVM and in a native image.

A native image of GraalJS takes minutes and several gigabytes of memory to build, so the native tests are
opt-in. Without the `typescriptNativeTests` Gradle property this module has no `nativeTest` task, so the
GraalVM workflows, which run every `nativeTest` task of the build, do not run it. It is not among the projects
of `typescriptCheck` either. The `native` job of the TypeScript CI workflow, `.github/workflows/typescript.yml`,
runs the native tests with the property.

Both need the TypeScript compiler, as the other TypeScript modules do: `-Pmicronaut.typescript.tsc=<tsc>`.
Without it the sources are not compiled and the tests are skipped.

| Command | What it runs |
|---|---|
| `./gradlew :test-suite-typescript-graalvm:test -Pmicronaut.typescript.tsc=<tsc>` | The tests on the JVM. |
| `./gradlew :test-suite-typescript-graalvm:nativeTest -PtypescriptNativeTests=true -Pmicronaut.typescript.tsc=<tsc>` | The tests in a native image. |
| `./gradlew :test-suite-typescript-graalvm:nativeCompile -PtypescriptNativeTests=true -Pmicronaut.typescript.tsc=<tsc>` | The image of the application alone, in `build/native/nativeCompile`. |

Setting the `ORG_GRADLE_PROJECT_typescriptNativeTests=true` environment variable is the same as passing
`-PtypescriptNativeTests=true`. `GRAALVM_QUICK_BUILD=true` builds the image faster and the code in it slower.

The build passes `native-image` nothing for TypeScript, and the module has no native-image configuration of its
own: the image has what `micronaut-context-typescript` carries and what the compilation of the TypeScript
sources writes to `META-INF/native-image`. A test that fails only in the image shows a gap in one of the two.

Last verified with Oracle GraalVM 25.0.4 on macOS arm64: 15 tests pass on the JVM and in the image.
