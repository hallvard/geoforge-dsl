import * as fs from 'node:fs';
import * as path from 'node:path';

/** The Java generators of java-gen, which take a model JSON file and an optional `--workspace`. */
export interface JavaGenerator {
    label: string;
    /** The Maven module in java-gen. */
    module: string;
    mainClass: string;
}

export const JAVA_GENERATORS: JavaGenerator[] = [
    { label: 'Java DTOs', module: 'java-dto-generator', mainClass: 'no.geoforge.dtogen.GeoForgeDtoGeneratorMain' },
    { label: 'Database schema (PostGIS)', module: 'db-schema-generator', mainClass: 'no.geoforge.dbschema.DbSchemaGeneratorMain' },
    { label: 'jdal configuration', module: 'jdal-config-generator', mainClass: 'no.geoforge.jdalconfig.JdalConfigGeneratorMain' }
];

/**
 * The class path of a generator: the jars bundled with the extension, or else those that Maven built
 * in the java-gen folder of the workspace (or next to it).
 */
export function javaClasspath(
    generator: JavaGenerator,
    extensionPath: string,
    workspaceRoot: string | undefined
): { classpath?: string; attemptedPaths: string[] } {
    const attemptedPaths: string[] = [];

    const bundled = path.resolve(extensionPath, 'resources', 'java-gen');
    if (hasJarOf(bundled, generator.module)) {
        return { classpath: path.join(bundled, '*'), attemptedPaths };
    }
    attemptedPaths.push(bundled);

    if (workspaceRoot) {
        for (const javaGen of [path.resolve(workspaceRoot, 'java-gen'), path.resolve(workspaceRoot, '..', 'java-gen')]) {
            const target = path.join(javaGen, generator.module, 'target');
            if (hasJarOf(target, generator.module)) {
                // the generator's own jar first, then its dependencies
                return { classpath: [path.join(target, '*'), path.join(target, 'libs', '*')].join(path.delimiter), attemptedPaths };
            }
            attemptedPaths.push(target);
        }
    }

    return { attemptedPaths };
}

function hasJarOf(directory: string, module: string): boolean {
    return fs.existsSync(directory)
        && fs.readdirSync(directory).some(name => name.startsWith(`${module}-`) && name.endsWith('.jar'));
}
