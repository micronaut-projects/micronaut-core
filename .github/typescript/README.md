# The tools of the TypeScript tests

`package.json` pins the npm packages that the TypeScript tests need, and `package-lock.json` pins each of them, and
everything they depend on, by checksum:

| Package | What it is for |
| --- | --- |
| `@typescript/typescript-<os>-<cpu>` | The TypeScript 7 compiler, a native executable, one package for each platform |
| `vitest` | The test files written against Vitest, which run in GraalJS |
| `effect`, `zod` | The libraries whose examples the guide shows, tested in `test-suite-typescript-libraries` |
| `react`, `react-dom`, `web-streams-polyfill` | The bundle of the tests that render a React page |
| `@esbuild/<os>-<cpu>` | esbuild, a native executable, which writes that bundle |

The build installs them with `-Pmicronaut.typescript.provision`: `provisionTypeScriptTools` downloads the tarballs the
lock names for the platform it runs on, refuses one whose checksum is not the lock's, and unpacks it. Neither Node.js nor
npm runs, and no install script of a package runs. The TypeScript workflow, `.github/workflows/typescript.yml`, runs
`./gradlew typescriptCheck -Pmicronaut.typescript.provision`.

The version of the compiler pinned here is the one the build is written for: `TscApiClient.COMPILER_VERSION` and the
guide take it from `package.json`.

## Updates

Renovate updates both files, with the rules for `.github/typescript/**` in the shared configuration of
micronaut-project-template (`.github/renovate-global.json`):

* every package is updated in one pull request, `renovate/typescript-test-tools`;
* every version is exact, and a release is a week old before it is proposed;
* no pull request merges itself;
* the nightly `-dev` builds of the compiler are left out;
* new major versions wait for approval on the dependency dashboard, and then come together in a second pull request,
  `renovate/major-typescript-test-tools`, apart from the minor and patch updates.

A pull request that updates the compiler fails to build until it has the syntax tables of the new release: in
`inject-typescript`, with a checkout of microsoft/TypeScript at the tag of the release, run

```
mkdir -p src/main/resources/io/micronaut/typescript/compiler/api/tsc-<version>
node generate-syntax-tables.mjs <TypeScript>/packages/typescript/enums/syntaxKind.d.ts \
  <TypeScript>/packages/typescript/src/api/node/protocol.generated.ts \
  src/main/resources/io/micronaut/typescript/compiler/api/tsc-<version> <tag>
```

and push the tables to the branch of the pull request.

To change a version by hand, edit `package.json` and run `npm install --package-lock-only --ignore-scripts` in this
directory. A test of `buildSrc` (`./gradlew -p buildSrc test`) fails where the two files disagree.

## Platforms

A platform of the workflow needs its compiler and its esbuild here, as optional dependencies, and an entry in the matrix
of the workflow. Linux on x64 and ARM, macOS on ARM and Windows on x64 are pinned.

## React

React's server renderer writes a `ReadableStream` of the type `"bytes"`, which the run time does not support yet, so the
bundle carries the stream of `web-streams-polyfill` in place of the global one (`test-suite-typescript/src/test/react`).
The `MessageChannel` that React 19's scheduler needs comes from Micronaut Views, which installs it before the bundle.
