import { afterEach, beforeAll, describe, expect, test } from "vitest";
import { EmptyFileSystem, type LangiumDocument } from "langium";
import { clearDocuments, parseHelper } from "langium/test";
import type { Model } from "geoforge-language";
import { creategeoforgeServices, isCompositeType, isPropertyDef, isPropertyUse, isTypeRef, isTypeUse } from "geoforge-language";

let services: ReturnType<typeof creategeoforgeServices>;
let parse: ReturnType<typeof parseHelper<Model>>;
let documents: LangiumDocument[] = [];

beforeAll(() => {
  services = creategeoforgeServices(EmptyFileSystem);
  const doParse = parseHelper<Model>(services.geoforge);
  parse = async (input: string) => {
    const doc = await doParse(input, { validation: true });
    documents.push(doc);
    return doc;
  };
});

afterEach(() => {
  clearDocuments(services.shared, documents);
  documents = [];
});

const generic = `
  model no.ngu.generell
  builtin String
  builtin Date
  datatype Identifikasjon {
    lokalId: String
  }
  feature Basis {
    "unik identifikasjon"
    identity identifikasjon: Identifikasjon
    opprettetDato: Date
  }
`;

function problems(doc: LangiumDocument): string[] {
  return [
    ...doc.parseResult.parserErrors.map(e => e.message),
    ...(doc.diagnostics ?? []).filter(d => d.severity === 1).map(d => d.message),
    ...doc.references.filter(r => !(r as { ref?: unknown }).ref).map(r => `unresolved ${r.$refText}`)
  ];
}

describe('use', () => {
  test('types and properties of another model, with and without a name of their own', async () => {
    const base = await parse(generic);
    const doc = await parse(`
      model no.ngu.nadag
      import no.ngu.generell
      use datatype Identifikasjon
      use datatype Identifikasjon as Ident $distdb.table="ident" +a
      feature Area {
        use Basis.opprettetDato
        use Basis.identifikasjon as id
        navn: Identifikasjon
      }
    `);
    expect(problems(base)).toEqual([]);
    expect(problems(doc)).toEqual([]);
    const model = doc.parseResult.value;
    expect(model.types.map(t => t.$type)).toEqual(['CompositeTypeUse', 'CompositeTypeUse', 'CompositeType']);
    const area = model.types[2];
    expect(model.types.map(t => t.name ?? 'Identifikasjon')).toEqual(['Identifikasjon', 'Ident', 'Area']);
    if (!isCompositeType(area)) throw new Error('feature expected');
    const [date, id, navn] = area.properties;
    expect(isPropertyUse(date) && date.propertyRef.ref?.name).toBe('opprettetDato');
    expect(isPropertyUse(id) && id.name).toBe('id');
    // a property of the model's own type refers to the use, as if it was defined here
    expect(isPropertyDef(navn) && isTypeRef(navn.type) && navn.type.typeRef.ref).toBe(model.types[0]);
  });

  test('a property of a type in the same model', async () => {
    const doc = await parse(`
      model a.b
      builtin Date
      feature A { opprettet: Date }
      feature B { use A.opprettet as oppdatert ? }
    `);
    expect(problems(doc)).toEqual([]);
  });

  test('a use of a use, and extending a used type', async () => {
    await parse(generic);
    const middle = await parse(`
      package a.felles
      import no.ngu.generell
      use datatype Identifikasjon
      use feature Basis
    `);
    const doc = await parse(`
      model a.d
      import a.felles
      use datatype Identifikasjon
      use feature Basis
      feature F extends Basis { id: Identifikasjon }
    `);
    expect(problems(middle)).toEqual([]);
    expect(problems(doc)).toEqual([]);
    const [id, basis, f] = doc.parseResult.value.types;
    const [middleId] = middle.parseResult.value.types;
    // a use leads to the use in the imported package, not to itself
    expect(isTypeUse(id) && id.typeRef.ref).toBe(middleId);
    expect(isCompositeType(f) && f.extends?.ref).toBe(basis);
  });

  test('a use of a used property, and a use that has the name of what it uses', async () => {
    await parse(generic);
    const middle = await parse(`
      package b.felles
      import no.ngu.generell
      feature Basis { use Basis.opprettetDato as opprettet ? }
    `);
    const doc = await parse(`
      model b.m
      import b.felles
      feature F { use Basis.opprettet }
    `);
    expect(problems(middle)).toEqual([]);
    expect(problems(doc)).toEqual([]);
  });

  test('property uses that go in a circle', async () => {
    const doc = await parse(`
      model b.e
      feature A { use B.x as x }
      feature B { use A.x as x }
    `);
    expect(problems(doc).join('\n')).toContain('the uses go in a circle');
  });

  test('uses that go in a circle', async () => {
    const doc = await parse(`
      model a.e
      use datatype a.e.B as A
      use datatype a.e.A as B
    `);
    expect(problems(doc).join('\n')).toContain('the uses go in a circle');
  });

  test('errors: kind, duplicate name, unknown property', async () => {
    await parse(generic);
    const doc = await parse(`
      model a.c
      import no.ngu.generell
      use feature Identifikasjon
      use datatype Identifikasjon as Basis
      use datatype Basis
      use codelist Identifikasjon as Kode
      feature F {
        use Basis.opprettetDato
        use Basis.opprettetDato
        use Basis.finnesIkke
      }
    `);
    const messages = problems(doc).join('\n');
    expect(messages).toContain('is a datatype, not a feature');
    expect(messages).toContain('is a feature, not a datatype');
    expect(messages).toContain('The type Basis is already');
    expect(messages).toContain('The property opprettetDato is already in F');
    expect(messages).toContain('unresolved Basis.finnesIkke');
    expect(messages).toContain("Could not resolve reference to AnyEnumType named 'Identifikasjon'");
  });
});
