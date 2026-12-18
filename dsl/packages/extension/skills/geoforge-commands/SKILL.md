---
name: geoforge-commands
description: Generate output (PlantUML, feature catalogue, Java DTOs, database schema, jdal configuration, or a custom target) from a .geoforge file, or use the underlying geoforge CLI. Use when the user wants to run a generator, asks what commands are available, or wants to script generation from a terminal.
---

# GeoForge commands

## From the editor

Everything starts from the **geoforge: Generate...** command (command palette or a keybinding).
It shows a quick-pick of targets:

- **PlantUML** -- a `.puml` class diagram of the model.
- **Feature Catalogue** -- an ISO 19110-shaped feature catalogue JSON.
- **Java DTOs** -- generates Java data-transfer-object classes via a bundled generator jar. It
  starts at the selected model and also generates every file reachable from it. Options come from
  `java-options.json` files (`destinationFolder`, `packagePrefix`, `supportPackage`,
  `builtinTypeMappings`) found in the model's folder and its parent folders up to the workspace
  root; a file closer to the model overrides the others.
- **Database schema (PostGIS)** -- the DDL of the database that the model is mapped to: tables,
  keys, foreign keys and spatial indexes. The mapping is varied by `db-options.json` files
  (`schema`, `srid`, `tagPrefix`, `letters`, `keyColumn`, `typeColumn` (default `objtype`, `""` for
  none), `typeMappings`, `include`/`exclude`, `destinationFile`, ...), merged like
  `java-options.json`. In the model, the tags `$distdb.table` (on a type) and `$distdb.column` (on a
  property) give another name than the default; `distdb` is the `tagPrefix`. Code lists have no
  tables yet. A `provided` text property with `$provide.template="…{brønnNr}…"` has no column: the
  service makes its values from the other properties (`{name:lower:url}` applies jdal's modifiers;
  `lower`, `upper`, `url`, `unbrace`), and the jdal configuration gets a `provide` entry with column names.
  A template that reads its own property has a column and replaces the stored value.
  An unknown provider or property in a template stops the generation.
- **jdal configuration** -- the configuration of jdal's OGC API - Features server
  (`jdal serve --config`) over that database. It uses the same `db-options.json` mapping, and
  `jdal-options.json` for the rest: `service` (title, CRS and the one source with the database
  settings), `include`/`exclude`, `tagPrefix`, `flatten` (members of a datatype become properties
  named `object.member` instead of a nested object) and `destinationFile`. The service shows what
  the model has: other columns of the database are left out. What the model asks for but the
  service leaves out is listed in the GeoForge output channel.
- **jdal schema** (not a target of the extension yet) -- `no.geoforge.dbschema.DbSchemaGeneratorMain
  <model.json> --format jdal-schema` writes the tables as the schema file of `jdal create`: typed
  columns, required and unique keys, code lists, descriptions, geometry type and CRS. `jdal create
  schema.json data.gpkg` makes the empty GeoPackage (with its spatial index and the schema
  extension), and `jdal convert --append` loads a delivery into it. Foreign keys are not carried.
- Any custom target discovered under a `.geoforge/generators/` folder -- see the
  `geoforge-generator-targets` skill for how those are defined and added.

For every target except plain PlantUML-on-JSON, the model JSON (`<name>.geoforge.json`) the
target actually reads is **generated transparently first** -- you never need to run a separate
"compile" step, and you never pick a `.json` file by hand unless one's already open. This also
regenerates every other `.geoforge` file the entry file actually references (not just files in
the same folder -- the whole opened workspace folder is searched for anything genuinely linked
to), so cross-file references always resolve. Files whose source hasn't changed since their JSON
was last written are left alone (an unrelated shared package doesn't get rewritten every run).

**geoforge: Model To DSL** is the reverse direction: pick (or have open) a model `.geoforge.json`
and get back readable `.geoforge` source -- useful for a model produced by something other than
hand-written DSL (e.g. the ShapeChange import pipeline) that you want to inspect or start editing.

## One service from several models, or one model in several schemas

A `*.service.json` file composes a jdal service from parts, each the use of a compiled model in a
database schema. It is configuration only; the models do not change.

```json
{
  "title": "Mulig marin leire",
  "parts": [
    { "model": "mulig-marin-leire.geoforge.json", "schema": "muligmarinleire" },
    { "model": "../marin-grense/marin-grense.geoforge.json", "schema": "maringrense" }
  ],
  "destinationFile": "generated-sources/muligmarinleire.jdal.json"
}
```

- A part may also have `include`, `exclude` and `source`. Without `source`, the part takes the
  source of its model's `jdal-options.json`, with `ACTIVE_SCHEMA` set to the part's `schema`.
- `flatten` and `destinationFile` are as in `jdal-options.json`; other members (`title`, `crs`, ...)
  go into the service. A collection name that two parts have is an error: `exclude` it from one.
- It is not a target of **Generate...**; run the generator with
  `no.geoforge.jdalconfig.JdalConfigGeneratorMain --service <file> [--workspace <dir>] [--output <file>]`.
  The models must be compiled first (`dsl-to-model`).
- The same model in several schemas is one service file per schema. The DDL of such a schema comes
  from `no.geoforge.dbschema.DbSchemaGeneratorMain <model.json> --schema <name>`.
- The classpath of both is the module's `target/*` and `target/libs/*` in `java-gen`, after
  `mvn package`.

## From a terminal (the `geoforge` CLI)

```sh
geoforge dsl-to-model <file.geoforge> [-d <dir>] [-w <workspaceDir>]
geoforge plantuml <file.geoforge|file.geoforge.json> [-d <dir>] [-w <workspaceDir>]
geoforge model2dsl <file.geoforge.json> [-d <dir>]
geoforge model2fc <file.geoforge.json> [-d <dir>]
```

- `-d, --destination <dir>` -- where to write the requested output; defaults to alongside the
  source file.
- `-w, --workspace <dir>` -- for `dsl-to-model`/`plantuml` only: search this directory
  *recursively* for other `.geoforge` files the entry file references, instead of just its own
  directory (the default). Needed when the files a model spans live in different directories --
  without it, a reference to a file outside the entry's own folder won't resolve. This is what the
  editor commands set automatically to the real workspace root; from a bare terminal you have to
  pass it yourself if your project spans more than one directory.
- Both `dsl-to-model` and `plantuml` also generate every other file the entry actually references
  (not just the entry itself), skipping ones whose JSON is already newer than their source --
  same behavior as the editor commands, since it's the same underlying mechanism.
