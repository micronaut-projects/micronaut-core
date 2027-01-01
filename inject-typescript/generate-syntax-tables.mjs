// Generates the syntax tables the Java AST decoder needs from the compiler's own generated TypeScript sources.
//
// Usage, with a checkout of microsoft/TypeScript at the tag of the compiler release, whose enum of syntax kinds is
// packages/typescript/enums/syntaxKind.d.ts from 7.1-rc on and packages/typescript/src/enums/syntaxKind.enum.ts before:
//   node generate-syntax-tables.mjs \
//     <TypeScript>/packages/typescript/enums/syntaxKind.d.ts \
//     <TypeScript>/packages/typescript/src/api/node/protocol.generated.ts \
//     src/main/resources/io/micronaut/typescript/compiler/api/tsc-<version> <tag>
import { existsSync, readFileSync, writeFileSync } from "node:fs";

// a run that is not given what it reads from fails here, rather than writing tables that are empty
function fail(message) {
    console.error(message);
    console.error("Usage: node generate-syntax-tables.mjs <syntaxKind.d.ts> <protocol.generated.ts> <output directory> <tag>");
    process.exit(2);
}

const [enumFile, protoFile, outDir, version] = process.argv.slice(2);
if (!enumFile || !protoFile || !outDir || !version) {
    fail("Expected four arguments");
}
for (const file of [enumFile, protoFile]) {
    if (!existsSync(file)) {
        fail(`No such file: ${file}`);
    }
}
if (!existsSync(outDir)) {
    fail(`No such directory: ${outDir}`);
}
const kinds = [...readFileSync(enumFile, "utf8").matchAll(/^\s+(\w+) = (\d+),/gm)].map(m => [m[1], Number(m[2])]);
if (kinds.length === 0) {
    fail(`No syntax kinds in ${enumFile}`);
}
const header = `# Generated from microsoft/TypeScript ${version}. Do not edit.\n`;
// the file as it is named in the repository of TypeScript, for the comment of the table written from it
const named = file => file.replaceAll("\\", "/").replace(/^.*?(?=packages\/typescript\/)/, "");
const proto = readFileSync(protoFile, "utf8");
const start = proto.indexOf("childProperties");
const end = proto.indexOf("singleChildNodePropertyNames");
if (start < 0 || end < start) {
    fail(`No table of child properties in ${protoFile}: the generated protocol of this release is written otherwise`);
}
const table = proto.slice(start, end);
const rows = [...table.matchAll(/\[SyntaxKind\.(\w+)\]: \[([^\]]*)\]/g)].map(m => `${m[1]}=${m[2].split(",").map(s => s.trim()).filter(s => s.length).map(s => s === "undefined" ? "" : s.replaceAll('"', "")).join(",")}`);
if (rows.length === 0) {
    fail(`No child properties in the table of ${protoFile}`);
}
writeFileSync(`${outDir}/syntax-kinds.properties`, header + `# ${named(enumFile)}\n` + kinds.map(([n, v]) => `${n}=${v}`).join("\n") + "\n");
writeFileSync(`${outDir}/child-properties.properties`, header + `# ${named(protoFile)}\n` + rows.join("\n") + "\n");
console.log(kinds.length, "kinds,", rows.length, "child property rows");
