import { beforeAll, describe, expect, test } from "vitest";
import { EmptyFileSystem, type LangiumDocument } from "langium";
import { parseHelper } from "langium/test";
import type { Model } from "geoforge-language";
import { creategeoforgeServices, formatName, isCompositeType, isEnumType, isPropertyDef, isTypeRef } from "geoforge-language";

let parse: (input: string) => Promise<LangiumDocument<Model>>;

beforeAll(() => {
  const doParse = parseHelper<Model>(creategeoforgeServices(EmptyFileSystem).geoforge);
  parse = input => doParse(input, { validation: true });
});

function problems(doc: LangiumDocument): string[] {
  return [
    ...doc.parseResult.lexerErrors.map(e => e.message),
    ...doc.parseResult.parserErrors.map(e => e.message),
    ...(doc.diagnostics ?? []).filter(d => d.severity === 1).map(d => d.message)
  ];
}

describe('names in single quotes', () => {
  test('codes, types and properties with spaces and other characters', async () => {
    const doc = await parse(`
      model a.q
      codelist 'Materiale (rør)' {
        "stål som ikke ruster"
        'Rustfritt stål'
        Stål
        'Drensledning/-grøft' = 3
        'Hell\\'s kitchen'
        'm.m.'
        'feature'
      }
      feature 'Brønn i fjell' {
        'borehull nr': 'Materiale (rør)'
      }
    `);
    expect(problems(doc)).toEqual([]);
    const [list, feature] = doc.parseResult.value.types;
    if (!isEnumType(list) || !isCompositeType(feature)) throw new Error('codelist and feature expected');
    expect(list.properties.map(p => p.name))
      .toEqual(['Rustfritt stål', 'Stål', 'Drensledning/-grøft', "Hell's kitchen", 'm.m.', 'feature']);
    expect(list.properties[0].description).toBe('stål som ikke ruster');
    const [property] = feature.properties;
    expect(isPropertyDef(property) && property.name).toBe('borehull nr');
    expect(isPropertyDef(property) && isTypeRef(property.type) && property.type.typeRef.ref).toBe(list);
  });

  test('a type or property name cannot have a dot', async () => {
    const doc = await parse(`
      model a.r
      codelist 'a.b' { X }
    `);
    expect(problems(doc).join('\n')).toContain('cannot have a dot');
  });

  test('double quotes do not make a name', async () => {
    const doc = await parse(`
      model a.s
      codelist C { "Rustfritt stål" = 1 }
    `);
    expect(problems(doc)).not.toEqual([]);
  });

  test('writing a name', () => {
    expect(['Stål', 'Rustfritt stål', "Hell's", 'feature', '1a'].map(formatName))
      .toEqual(['Stål', "'Rustfritt stål'", "'Hell\\'s'", "'feature'", "'1a'"]);
  });
});
