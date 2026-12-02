// Bundles the Java generators of java-gen, built with `mvn package`, into resources/java-gen: the jar
// of each generator and of their dependencies, in one folder that is their class path.
import * as fs from 'node:fs';
import * as fsp from 'node:fs/promises';
import * as path from 'node:path';
import { fileURLToPath } from 'node:url';

const modules = ['java-dto-generator', 'db-schema-generator', 'jdal-config-generator'];

const extensionDir = path.resolve(path.dirname(fileURLToPath(import.meta.url)), '..');
const javaGenDir = path.resolve(extensionDir, '..', '..', '..', 'java-gen');
const destinationDir = path.join(extensionDir, 'resources', 'java-gen');

await fsp.rm(destinationDir, { recursive: true, force: true });
await fsp.mkdir(destinationDir, { recursive: true });

const libraries = new Map();
const generators = [];
for (const module of modules) {
  const targetDir = path.join(javaGenDir, module, 'target');
  const jar = jarsIn(targetDir).find((file) => path.basename(file).startsWith(`${module}-`));
  if (!jar) {
    console.log(`[build:prepare] ${module} is not built (mvn package in java-gen); not bundled.`);
    continue;
  }
  generators.push(jar);
  for (const library of jarsIn(path.join(targetDir, 'libs'))) {
    libraries.set(path.basename(library), library);
  }
}
// a generator that another depends on is also its library; the one just built wins
for (const jar of generators) {
  libraries.set(path.basename(jar), jar);
}
for (const [name, file] of libraries) {
  await fsp.copyFile(file, path.join(destinationDir, name));
}
console.log(`[build:prepare] Bundled ${generators.length} Java generators and ${libraries.size} jars in ${path.relative(extensionDir, destinationDir)}`);

function jarsIn(directory) {
  if (!fs.existsSync(directory)) {
    return [];
  }
  return fs.readdirSync(directory)
    .filter((name) => name.endsWith('.jar'))
    .map((name) => path.join(directory, name));
}
