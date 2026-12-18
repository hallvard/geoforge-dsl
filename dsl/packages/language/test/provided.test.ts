import { beforeAll, describe, expect, test } from "vitest";
import { EmptyFileSystem, type LangiumDocument } from "langium";
import { parseHelper } from "langium/test";
import type { Model } from "geoforge-language";
import { creategeoforgeServices, isCompositeType, isPropertyDef } from "geoforge-language";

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

describe('provided properties', () => {
  test('provided comes before the kind and is kept', async () => {
    const doc = await parse(`
      model a.p1
      builtin CharacterString
      feature F {
        provided identity id: CharacterString
        provided 'rapport-HTML'?: CharacterString $provide.template="x{id}"
        plain?: CharacterString
      }
    `);
    expect(problems(doc)).toEqual([]);
    const feature = doc.parseResult.value.types[1];
    if (!isCompositeType(feature)) throw new Error('feature expected');
    const [id, link, plain] = feature.properties.filter(isPropertyDef);
    expect([id.provided, id.kind]).toEqual([true, 'identity']);
    expect(link.provided).toBe(true);
    expect(plain.provided).toBe(false);
  });

  test('a provider needs provided', async () => {
    const doc = await parse(`
      model a.p2
      builtin CharacterString
      feature F {
        link?: CharacterString $provide.template="x"
      }
    `);
    expect(problems(doc).join('\n')).toContain('only a provided property can have');
  });

  test('a use of a provided property can add a provider; a use of another cannot', async () => {
    const doc = await parse(`
      model a.p3
      builtin CharacterString
      feature Base {
        provided link?: CharacterString
        plain?: CharacterString
      }
      feature F {
        use Base.link as link2 $provide.template="x"
        use Base.plain as plain2 $provide.template="x"
      }
    `);
    const errors = problems(doc);
    expect(errors.length).toBe(1);
    expect(errors[0]).toContain('only a provided property can have');
  });
});
