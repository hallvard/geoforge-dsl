# Provided properties

Status: **draft**; built so far: `provided` in the language (step 1) and the `template` provider in
jdal's mappings (step 2), see section 8. Spans this repository (language, generators) and jdal (serving).
Update this document as things are decided or built.

## 1. What and why

Some values are not for the user of a model to supply: a link to a report that is made from the
well number, the text that goes with a code, a modification date set by the database. Two things
follow:

- When the model is used to **input data**, such a property is read-only.
- Somebody has to **provide** it, at some point between the source of the data and the consumer.

The word is `provided` rather than `derived`, because it says that you do not supply the value
without saying how it comes about.

This document covers the two first providers, **template** and **label**.

## 2. The model

### 2.1 `provided`

A modifier on a property, before the kind:

```geoforge
provided identity lokalId: CharacterString
provided 'rapport-HTML'?: Lenke
```

It is not one of the kinds (`identity`, `geometry`, ...), since a property can be both. With no
further annotation it means only that something else fills in the value; tools downstream read it as
an ordinary value.

It does *not* mean "must be provided". The language documentation has to say so.

### 2.2 Providers

An annotation `$provide.<key>` says how. The key picks the provider, the value is its main argument,
and longer names add parameters:

```
$provide.<key>="argument"
$provide.<key>.<parameter>="value"
```

The DSL passes these through without understanding them. The prefix keeps them apart from tags that
name a target, such as `$distdb.column`.

- A property has at most one provider. Only a `provided` property can have one.
- An unknown key, or a reference to a property that does not exist, stops generation and server
  startup. It never gives empty values.

## 3. Template

Makes a text from other properties of the same object. `{name}` is the value of property `name`;
`{{` and `}}` are braces. A modifier after a colon changes the value: `{name:lower}`, `{name:url}`;
more than one are applied in order (`{name:lower:url}`). See 3.2.

```geoforge
provided navn?: CharacterString $provide.template="{kommune} {nummer}"
```

**First version: text properties only** (decided 2026-12-09; links as objects with a title and an
address are artificial). What follows for datatypes is a later idea, and not built in jdal:

```geoforge
datatype Lenke {
  title: CharacterString
  href: CharacterString
}

abstract feature Brønn extends Grunnvannspunkt {
  identity brønnNr: Integer

  provided 'rapport-HTML'?: Lenke
    $provide.template.title="rapport-HTML"
    $provide.template.href="https://geo.ngu.no/api/faktaark/granada2/visBronn.php?nummer={brønnNr}"
}
```

Rules:

- If a referenced value is missing, the whole property is missing.
- References are to properties of the type, inherited ones included.
- In jdal: `"provide": {"rapport": {"template": "…{brønnNr}"}}` in a layer of a mapping; the field is
  text and comes last in the layer; the provider is the only member of the entry, its value the
  argument. Referenced source fields need not be kept by the view.

### 3.1 The cases in grunnvann

| Declared on | Address (after `…/faktaark/granada2/`) |
|---|---|
| `Brønn` | `visBronn.php?nummer={brønnNr}` |
| `BrønnPark` | `visBronnpark.php?nummer={brønnParkNr}` |
| `Oppkomme` | `visOppkomme.php?pktid={oppkomNr}` (to check: NGU's `pktid` equals the feature id) |

`rapport-JSON` is the same address with `&format=json`. Each group of types has its own supertype and
number, so no subtype has to replace an inherited template. NGU gives energy wells only
`rapport-HTML`; declared on `Brønn`, they would get both.

### 3.2 Modifiers

A modifier is a small plugin that is found by its name: a class that registers `lower` makes
`{name:lower}` work. A modifier takes a text and gives a text, so it has no knowledge of the
property. Built in from the start: `lower`, `upper`, `url` (percent-encoding). An unknown modifier is
an error, as an unknown provider is.

In jdal: interface `no.ngu.jdal.mapping.TemplateModifier` (`name()`, `apply(String)`), registered in
`META-INF/services/no.ngu.jdal.mapping.TemplateModifier`. Providers likewise: `ValueProvider` (`key()`,
`create(argument, sourceType)` giving a `Provided` with `reads()` and `value(feature)`). The
generators will need the names of the modifiers to check templates; how they get them is open.

A modifier can also tell which values give a result: `invert(result)` returns the values that
`apply` turns into it (a superset is fine) or says it does not know. `unbrace` (takes one pair of
`{}` off a text that has them) and `url` can; `lower` and `upper` cannot. See 3.3.

### 3.3 Replacing a stored value

Some stored values are not what the service should show: an identifier stored as `{7bf4…}`. The
model then has a **provided** property whose template reads the property itself:

```
provided lokalId?: CharacterString $distdb.column="lokal_id"
  $provide.template="{lokalId:unbrace}"
```

- A template that reads its own property means that a value is stored: the db-schema generator makes
  the column (text, optional) and jdal reads it. Without it the property has no column (3.1).
- In jdal a provided field with the name of a field of the view **replaces** it: same position,
  text. Its template reads the stored value by the source's name; the generator renames the column to
  the property and writes the `provide` entry under the property's name.
- `"convert": {"lokalId": "unbrace"}` is the short form for hand-written mappings (`"unbrace:lower"`
  chains modifiers). The field must be text; a field that is not there is an error.
- jdal's views are read-only, so there is no writing back. `provided` keeps the model honest: users
  of an input form do not supply the value.
- **Optimisation.** A template of one field and modifiers only is a one-to-one conversion. A filter
  or lookup on it (`?lokalId=abc`) asks the source for the stored values that can give it
  (`abc` and `{abc}`) and checks the features it gets, if every modifier can invert. Otherwise jdal
  evaluates the filter itself. A filter in an attribute query (`where`) is evaluated by jdal in both
  cases; turning it into the stored values (or an SQL expression of the modifier) is later.

## 4. Label

The text that goes with a code is not a value of its own but another way of showing the code. It is
therefore asked for on the property that holds the code, not declared as a property:

```geoforge
løsmassetype: Løsmassetype
  $label="løsmassetypeNavn"
  $label.description="løsmassetypeBesk"
```

- The result is a read-only text property with the given name, with the multiplicity of the code
  property. It has no description of its own; the code list has them.
- `$label` gives the **name** of the code in the code list, `$label.description` its description.
- A code that is not in the list gets no label. (Løsmasse data have a code `0` that is not listed.)
- A code list that only points to an external register has no names in the model: the label must then
  come from the database.

There is no shorthand for a provided property that is served by the `label` provider
(`provided x?: CharacterString $provide.label="løsmassetype"`): `$label` is the way to ask for a label.

### 4.1 Checked against NGU

Løsmasse, detaljert, a sample of features (2026-12-07):

| Code list | Codes seen | Names and descriptions equal NGU's |
|---|---|---|
| `Løsmassetype` | 43 | all, except the unlisted `0` |
| `InfiltrasjonPotensial` | 5 | all |
| `GrunnvannPotensial` | 4 | all |
| `Medium` | 1 | no |

`Medium` is written with the code as name (`påTerrenget`) and the readable text as description, so its
label would be the code. The list should be rewritten (`'På terrenget/på bakkenivå' = påTerrenget`);
NGU's own text for that code ends in ". default".

### 4.2 When the database has the label

The distribution databases often have the label as a column (`radonaktsomhetgradnavn`). A target tag
says so, and then nothing is looked up:

```geoforge
radonAktsomhetGrad: RadonAktsomhetGrad
  $label="radonAktsomhetGradNavn"
  $distdb.label="radonaktsomhetgradnavn"
```

## 5. Who does the work

| | When generating | When serving |
|---|---|---|
| `template` | writes a jdal mapping entry | fills in the template |
| `label` | writes the code list and a mapping entry | looks up the code |

Built so far: `template` in both columns above (jdal 2026-12-09, the generators the same day).
| either, with a database column | writes the column | nothing, jdal reads it |

### 5.1 GeoForge

| Part | Change |
|---|---|
| Grammar | `provided` before the property kind; a property named `provided` then needs quotes |
| `use` | a used property keeps `provided` and its tags |
| Compiled model | a `provided` flag on properties; the Java model reads it |
| Validator | references in templates and in `$provide.label` exist; `$label` only on code list properties |
| db-schema-generator | no column for a provided property with a provider, or for a label without `$distdb.label` |
| jdal-config-generator | code lists, `provide` entries, template references rewritten to column names |
| Feature catalogue | mark provided properties as read-only |

### 5.2 jdal

jdal knows nothing about GeoForge, only the mapping, so both providers also work in hand-written
configurations. Proposed form, with names as the source has them, like the rest of a mapping:

```json
{"codelists": {"RadonAktsomhetGrad": {"1": "…", "2": "…"}},
 "layers": {"energibronn": {
   "codelists": {"grad": "RadonAktsomhetGrad"},
   "provide": {
     "rapport-HTML": {"template": {"title": "rapport-HTML", "href": "…?nummer={bronnnr}"}},
     "gradNavn": {"label": "grad"}
   }
 }}}
```

- A template can read a source field that `keep` leaves out.
- Code lists exist in jdal mappings already (code to text, also shown in the collection's schema).
  The generator does not write them today. A code has **one** text there, so
  `$label.description` needs an extension.
- Providers sit behind a small interface: its arguments, the feature, and later the request (base
  URL, language) give a value; it declares which fields it reads. Plugins by `ServiceLoader` come
  when a third provider shows that the interface holds.

**Filtering.** A filter on a provided property is evaluated by jdal on the values it has made, which
is correct but reads every candidate row. Turning a filter on a label into one on the code, so that
the database can use an index, is a later improvement. Templates stay as they are.

## 6. Open questions

1. **Modifiers with arguments** (`{name:pad(5)}`): not in the first version.
2. **Deployment settings.** The host of the report links belongs to the deployment. Can a template
   use a `${setting}` as the sources of a configuration do? To be checked in jdal.
3. **Labels inside datatypes** (`kvalitet.målemetode`): the mapping needs a way to name the member.
4. **Replacing a provider** for one deployment: in the options file, but its form is not designed.
5. **`use`** can add tags to a used property but not `provided`. Is that needed?
6. **Related objects** (`{referansepunkt.lgnNummer}`): not in the first version.
7. **Leaving model elements out for a target** (the DTOs, input forms): later, with tags that say
   which elements a target ignores. Provided properties are not left out until then.

## 7. Later providers

| Key | Value | Note |
|---|---|---|
| `sql` | expression in the database | generated column or view |
| `area` | name of the area a feature is in | jdal has named areas for downloads; needs configuration of its own, a good test of the interface |
| `type-name` | the name of the type, NGU's `objtype` | inherited, differs per subtype |

## 8. Steps

| Step | State |
|---|---|
| `provided` and the compiled flag (grammar, compiler, Java model, DSL writer, validator, skill) | done 2026-12-09 |
| jdal: `provide` with `template` (text fields only), providers and modifiers by `ServiceLoader` | done 2026-12-09, not committed |
| Generators: `$provide.template` (no column; `provide` entry in the jdal mapping, property names replaced by columns); unknown provider or property stops generation | done 2026-12-09, not committed. Not tried on real data: NGU's report links are link objects, not text properties |
| jdal: a provided field replaces a stored one; `convert`; modifiers can invert, so lookups on converted fields go to the source (`unbrace`) | done 2026-12-18, not committed |
| Generators: a template that reads its own property gets a column and a rename in the jdal mapping | done 2026-12-18, not committed |
| jdal: `label` | not started |
| Generator: code lists and `$label`; løsmasse compared with NGU | not started |
| Rewrite the `Medium` code list | not started |

## 9. Decisions

| Date | Decision |
|---|---|
| 2026-12-07 | `provided`, not `derived` |
| 2026-12-07 | Providers are pluggable and chosen by key; template and label first |
| 2026-12-09 | No shorthand for a provided label property: `$label` is the way |
| 2026-12-09 | Template modifiers (`{name:lower}`) are pluggable too |
| 2026-12-09 | Which elements a target leaves out (DTOs, input) is for later, with tags |
