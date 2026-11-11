// Generates the syntax tables the Java AST decoder needs from the compiler's own generated TypeScript sources.
//
// Usage, with a checkout of microsoft/TypeScript at the tag of the compiler release:
//   node generate-syntax-tables.mjs \
//     <TypeScript>/packages/typescript/src/enums/syntaxKind.enum.ts \
//     <TypeScript>/packages/typescript/src/api/node/protocol.generated.ts \
//     src/main/resources/io/micronaut/typescript/compiler/api/tsc-<version> <tag>
import { readFileSync, writeFileSync } from "node:fs";
const [enumFile, protoFile, outDir, version] = process.argv.slice(2);
const kinds = [...readFileSync(enumFile, "utf8").matchAll(/^\s+(\w+) = (\d+),/gm)].map(m => [m[1], Number(m[2])]);
const header = `# Generated from microsoft/TypeScript ${version}. Do not edit.\n`;
writeFileSync(`${outDir}/syntax-kinds.properties`, header + "# packages/typescript/src/enums/syntaxKind.enum.ts\n" + kinds.map(([n, v]) => `${n}=${v}`).join("\n") + "\n");
const proto = readFileSync(protoFile, "utf8");
const table = proto.slice(proto.indexOf("childProperties"), proto.indexOf("singleChildNodePropertyNames"));
const rows = [...table.matchAll(/\[SyntaxKind\.(\w+)\]: \[([^\]]*)\]/g)].map(m => `${m[1]}=${m[2].split(",").map(s => s.trim()).filter(s => s.length).map(s => s === "undefined" ? "" : s.replaceAll('"', "")).join(",")}`);
writeFileSync(`${outDir}/child-properties.properties`, header + "# packages/typescript/src/api/node/protocol.generated.ts\n" + rows.join("\n") + "\n");
console.log(kinds.length, "kinds,", rows.length, "child property rows");
