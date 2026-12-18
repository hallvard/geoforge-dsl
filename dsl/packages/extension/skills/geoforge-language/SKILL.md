---
name: geoforge-language
description: Read and write .geoforge files -- GeoForge's DSL for describing feature/data models (packages, models, types, properties, codelists, tags, reuse with `use`). Use when the user asks to author, edit, or explain a .geoforge file, wants to reuse types or properties from another model, or asks what some GeoForge syntax means.
---

# The GeoForge DSL

GeoForge is a small Langium-based DSL for describing geospatial/feature-catalogue-style data
models: packages of types (features, datatypes, codelists, builtins) with typed properties,
inheritance, multiplicity, tags and documentation strings. A `.geoforge` file compiles to a JSON
model, from which other artifacts (PlantUML diagrams, ISO 19110 feature catalogues, Java DTOs,
and any custom target -- see the `geoforge-generator-targets` skill) are generated.

## File structure

Every file declares exactly one namespace, either a `model` (a root, importable by name) or a
`package` (a component of a larger model, also importable by name):

```geoforge
model no.ngu.nadag

import geoforge.lib
import no.ngu.nadag.datatyper

feature GeotekniskUnders {
  ...
}
```

```geoforge
package no.ngu.nadag.datatyper

datatype Id {
  ...
}
```

- The namespace name is a dotted qualified name (`no.ngu.nadag.datatyper`), unrelated to the
  filename -- files that reference each other conventionally live in the same directory (or the
  same project subtree; see the workspace/CLI note below).
- `import <qualified.name>` makes that namespace's types resolvable by their simple name (not just
  fully qualified) within this file. A type can also always be referenced by its full qualified
  name even without an import.
- A namespace, package, or type can carry a documentation string directly before it: a plain
  string literal in double quotes (`"..."`), on its own line.

## Names

A name is an identifier (letters, digits, `_`), or any text in single quotes: `'Rustfritt stål'`,
`'Drensledning/-grøft'`. Quote a name that has spaces or other special characters, starts with a
digit, or is a keyword (`'feature'`). This goes for codes, types and properties alike, both where
they are declared and where they are referred to; `\'` is a quote inside one. The name of a type or
property cannot have a dot.

**Single quotes are for names, double quotes for strings** (descriptions and values). A
double-quoted string before a code is its description, never its name.

## Types

Three kinds of top-level type declaration:

```geoforge
builtin CharacterString
builtin Real(precision=2)          // optional parenthesized parameters

codelist StatusKode {
  Active = "A"
  Inactive = "I"
}

datatype Coordinates {
  x: Real
  y: Real
}

feature Building extends Structure {
  identity id: Id
  geometry footprint: Polygon
  name?: CharacterString
}
```

- `datatype` and `feature` are both "composite types" (properties, optional inheritance);
  `feature` is the one that becomes a top-level class in generated feature catalogues -- a
  `datatype` is inlined wherever it's used as a property type instead.
- `abstract` may prefix `datatype`/`feature` to mark it non-instantiable.
- `extends <TypeName>` -- a feature can only extend a feature, a datatype only a datatype
  (enforced by validation).
- A composite type can nest another composite type declaration directly as a property's type
  (an anonymous/local type used only there).

### Codelists

A codelist enumerates named values, or defers to an external register:

```geoforge
codelist Kommunenummer
  import "https://register.geonorge.no/sosi-kodelister/.../kommunenummer"
  as-dictionary
{
}
```

- `import "<url>"` and `as-dictionary` are both optional and independent. Without them, list the
  values directly, each a name with an optional value: `Name`, `Name = "value"`,
  `'quoted name' = 82`. The value is only needed when it differs from the name. `as-dictionary`
  marks the codelist as an open, register-backed vocabulary rather than a fixed enumeration
  ShapeChange/consumers should validate against.

## Properties

```geoforge
"documentation string, directly before the property"
  identity id: Id
  geometry position: Point
  parent owner?: Parcel
  child rooms*: Room
  count: Integer = 0
  keywords[0..5]: CharacterString $SOSI_navn="KEYWORDS"
```

- Optional `kind` keyword before the name: `identity` (the type's ID field), `geometry` (its
  spatial extent), `parent` (a back-reference in a containment relationship), `child` (the
  containment reference itself). Omit it for a plain attribute or association.
- Multiplicity comes right after the name (no keyword needed): `?` (0..1), `*` (0..*), `+` (1..*),
  or `[lower..upper]` / `[lower..]` for anything else. No suffix means exactly 1.
- `= <value>` after the type sets a default value (string, number, date, UUID, or a bare name).
- A property's type is either a named type reference (`Id`, `no.ngu.nadag.datatyper.Id`) or a
  nested inline type declaration.

### Provided properties

`provided` before a property says that its users do not supply the value: something else does
(a database default, a template, a label). Models used for input leave it out.

```geoforge
provided identity lokalId: CharacterString
provided 'rapport-HTML'?: Lenke $provide.template.href="https://…/visBronn.php?nummer={brønnNr}"
```

It comes before the kind and does not say how the value comes about; that is what `$provide.<key>`
tags are for, which only a provided property can have. A used property (`use T.p`) stays provided.
`provided` is a keyword, so a property of that name needs quotes. See `docs/PROVIDED-DESIGN.md`:
`template` is built, `label` is not. A template that reads its own property
(`$provide.template="{lokalId:unbrace}"`, with `$distdb.column`) means that a value is stored, and
the service changes it.

## Tags

Attach arbitrary key/value metadata to a namespace, type, or property, before or after its body:

```geoforge
feature Foo $alias="F" $SOSI_navn="FOO" {
  bar: CharacterString +required
}
```

`$name=value` sets a value (any literal); `+name` and `-name` set a flag to true or false. Tags come
right after the name of a namespace, type or codelist item (before `{`); on a property they may
come before the `:` or after the type and default.

## Reusing types and properties: `use`

`use` takes a type or a property that is defined elsewhere into this namespace or type, **as if it
was defined here**. Use it for what several models share (identification, quality, standard
dates), instead of copying the definition.

```geoforge
package no.ngu.generell

datatype Identifikasjon {
  lokalId: CharacterString
}

feature Basis {
  "dato for opprettelse"
  opprettetDato?: Date
}
```

```geoforge
model no.ngu.example

import no.ngu.generell

use datatype Identifikasjon
use datatype Identifikasjon as Ident $distdb.table="ident"

feature Area {
  identity id: Identifikasjon                      // the Identifikasjon used above
  use Basis.opprettetDato
  use Basis.opprettetDato as opprettet [1..1] $distdb.column="opprettet"
}
```

(The package would also declare or import the builtins `CharacterString` and `Date`.)

**Types** -- at the top level of a `package` or `model`:

```
use datatype|feature|codelist <Type> [as <Name>] [tags]
```

- The result is a type of this namespace, with the original's description, properties or values,
  and tags. Tags on the use are added, and replace the original's tags of the same name.
- The keyword must match what is used. Builtins cannot be used; `import` them.
- References in the copy are bound to this namespace's own uses: if `Kvalitet` has a property of
  type `Metode` and this namespace has both `use datatype Kvalitet` and `use codelist Metode`, the
  copied property has this namespace's `Metode`. What is not used stays a reference to the original.

**Properties** -- inside the body of a `datatype` or `feature`:

```
use <Type>.<property> [as <name> [multiplicity] [= default]] [tags]
```

- Name, description, kind (`identity`, `geometry`, ...), type, multiplicity, default and tags come
  from the original.
- Only `as` can change multiplicity or default. To change them and keep the name, repeat it:
  `use Basis.opprettetDato as opprettetDato [1..1]`.
- Tags may follow with or without `as`.

**Rules for both:**

- **A use has no description of its own.** If the original's description does not fit, do not use
  it; declare your own type or property.
- A use cannot add properties to a type. To add some, `extends` a used feature or datatype, or
  declare a new type with `use` lines for the properties it shares.
- A use can be of a use (a package may collect what a group of models shares), and `extends` may
  name a used type.
- Two types of a namespace, or two properties of a type, cannot have the same name: use `as`.
- A property can only be used from the type that declares it (or uses it). `use Sub.x` does not
  find an `x` that `Sub` inherits, and `use Kvalitet.metode` does not resolve through a
  `use datatype Kvalitet`: import the namespace that defines `Kvalitet`.
- `use` is resolved when the file is compiled: the `.geoforge.json` holds ordinary types and
  properties, so generators need nothing special.

## Literal values

String (`"..."`), integer, decimal, date (`2024-01-15`), time (`14:30`/`14:30:00.5`),
datetime (date immediately followed by time), UUID, and bare name/identifier values are all valid
wherever a `LiteralValue` is expected (property defaults, tag values, codelist item values).

## Practical notes

- The VS Code extension's language server resolves cross-references across the *entire* opened
  workspace folder (recursively) -- open the folder containing all the files a model spans, and
  go-to-definition/hover/diagnostics work across files automatically.
- The CLI (`dsl-to-model`, `plantuml`, etc.) is more limited by default -- it only looks in the
  entry file's own directory unless told otherwise. See the `geoforge-commands` skill for how
  that's handled from the editor (it's automatic there).
- Every reference resolves either through the current file's own declared types, an `import`ed
  namespace's types by simple name, or any type's fully qualified name -- there's no notion of a
  "default"/unqualified global scope beyond that.
