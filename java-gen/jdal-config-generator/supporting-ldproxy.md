# Supporting ldproxy

Notes from a feasibility look (2026-12-04), for when we want an ldproxy configuration generated from
the same GeoForge model as jdal's, which this module generates. Nothing here is built. The companion
note is [supporting-pygeoapi.md](supporting-pygeoapi.md).

Source: the repositories `ldproxy/ldproxy` (master and tag v4.8.3, released 2026-11-22),
`ldproxy/xtraplatform-spatial` and `ldproxy/xtraplatform` (master), mostly the documentation that is
written in their Java sources. No ldproxy has been run, so the YAML below is untested. Unless a point
says v4.8.3, it was read on master and may be newer than the release.

## Why

ldproxy covers far more of what our model says than pygeoapi does: nested objects, labels and
descriptions of properties, links between collections, and links to several types. It is a certified
OGC reference implementation for Features Part 1 and 2, written in Java, under MPL 2.0. It is also a
larger thing to configure, and runs as a server of its own (container image `iide/ldproxy`), not as a
library in another application.

## The configuration

A directory with a global `cfg.yml` and two YAML files per API:

    cfg.yml
    entities/providers/nadag.yml     # the database and how types are stored in it
    entities/services/nadag.yml      # the API: collections and what is switched on

(The vineyards demo in the repository keeps `entities` under `store/`.)

`${db.host}` and `${db.host:-localhost}` are replaced by the environment variable `DB_HOST`, or by a
value under `substitutions` in `cfg.yml`. NADAG's `.env` cannot be used as it is: ldproxy wants host
and database separately, not a JDBC URL, and **the password base64 encoded**.

### Provider

One file holds all types. A sketch with names from `nadag.json`:

```yaml
id: nadag
entityStorageVersion: 2
providerType: FEATURE
providerSubType: SQL
connectionInfo:
  host: ${nadag.db.host}
  database: ${nadag.db.name}
  user: ${nadag.db.user}
  password: ${nadag.db.password.base64}
  schemas: [grunnundersokelser]
nativeCrs: {code: 25833, forceAxisOrder: NONE}
sourcePathDefaults: {primaryKey: lokalid, sortKey: lokalid}
types:
  geotekniskborehullunders:
    label: GeotekniskBorehullUnders
    sourcePath: /geotekniskborehullunders
    type: OBJECT
    properties:
      lokalid: {sourcePath: lokalid, type: STRING, role: ID}
      posisjon: {sourcePath: posisjon, type: GEOMETRY, role: PRIMARY_GEOMETRY}
      borehullforlop: {sourcePath: borehullforlop, type: GEOMETRY}
      # a link by a column here
      undersPkt:
        sourcePath: underspkt_fk
        type: FEATURE_REF
        refType: geotekniskborehull
      # a link by a column there
      harDokument:
        sourcePath: "[lokalid=tilhorergbu_fk]geotekniskdokument{primaryKey=objid}{sortKey=objid}/objid"
        type: FEATURE_REF_ARRAY
        valueType: INTEGER
        refType: geotekniskdokument
      # a link to several types: one entry for each of the 25 method tables
      metode:
        type: FEATURE_REF_ARRAY
        concat:
          - sourcePath: "[lokalid=geotekniskborehullunders_fk]kombinasjonsondering/lokalid"
            refType: kombinasjonsondering
          - sourcePath: "[lokalid=geotekniskborehullunders_fk]statisksondering/lokalid"
            refType: statisksondering
```

A link through a table of pairs is two joins:

```yaml
      undersOmr:
        sourcePath: "[lokalid=underspkt_fk]undersomr_underspkt/[undersomr_fk=lokalid]geotekniskunders/lokalid"
        type: FEATURE_REF_ARRAY
        refType: geotekniskunders
```

A table keyed by `objid` needs `{primaryKey=objid}{sortKey=objid}` after its name in `sourcePath`.

### Service

```yaml
id: nadag
serviceType: OGC_API
label: NADAG
api:
  - buildingBlock: FEATURES_CORE
    defaultPageSize: 50
    maximumPageSize: 10000
  - buildingBlock: CRS
    additionalCrs: [{code: 25833, forceAxisOrder: NONE}]
  - buildingBlock: FILTER
    enabled: true
  - buildingBlock: QUERYABLES
    enabled: true
collections:
  geotekniskborehull: {id: geotekniskborehull, label: GeotekniskBorehull, enabled: true}
```

## What maps from the model

| Model | ldproxy |
|---|---|
| Collections (scope rules, `oapif.collection`) | A type in the provider and a collection in the service |
| Collection title, description | `label`, `description` |
| Property names | The keys under `properties`, independent of the column (`sourcePath`) |
| Property descriptions | `label`, `description` on each property |
| Values of datatypes in the same table | An `OBJECT` with properties (see below) |
| Datatype with its own table | An `OBJECT_ARRAY` with a join, so nested in its owner, or a type of its own |
| Several geometry properties | All can be served; one has `role: PRIMARY_GEOMETRY` |
| Relation by column, either way | `FEATURE_REF` or `FEATURE_REF_ARRAY` with `refType` |
| Many-to-many through a pair table | Two joins in `sourcePath` |
| Relation to an abstract type (`metode`) | `concat`, one entry per concrete type |
| `child` relations | No direct equivalent; could choose which relations get `embed: ALWAYS` |
| Primary key | `role: ID`, with `primaryKey` and `sortKey` |
| Required, code lists | `constraints`; code lists also as `codelist` transformations (not studied) |

Compared with pygeoapi, what was missing there (nesting, renaming, property descriptions, links) can
all be said here.

## Downloading an area

jdal's `/download` has no single counterpart:

| jdal | ldproxy |
|---|---|
| `bbox`, `area` | `bbox`, or a CQL2 filter with `S_INTERSECTS` and a polygon |
| Several collections in one request | A query expression with several `queries` (building block *Search*, a **draft**; in v4.8.3) |
| `expand` | In the same query expression: a query declares a result set, a later one selects what is `inResultSet`. Or `embed: ALWAYS`, fixed in the configuration |
| Any size | With `supportPaging: false` there is no limit unless one is configured |
| `area-name=kommune:5001` | **Not found.** Result sets carry ids, not geometries, so the client would send the polygon |
| GeoPackage | **Not found.** Formats include GeoJSON, JSON-FG, GML, CSV and FlatGeobuf |
| Background jobs | Not in v4.8.3 (there are async and processes modules on master) |

A stored query with parameters could package an `expand` for clients. It returns flat features from
several collections, not nested structures. Whether it holds up for NADAG's sizes has to be tried.

## What to check before building

- **Nested objects over one table.** `eksternIdentifikasjon.eksternId` as an `OBJECT` whose
  properties are columns of the main table: not found in what was read.
- **Names with æ, ø and å** as property keys and in queryables. The NADAG column names themselves are
  plain lowercase, as ldproxy requires of identifiers.
- **Geometry columns** are declared as generic `geometry` in NADAG; whether `geometryType` is needed.
- **`concat` with 25 tables**: how it performs. Concatenated properties cannot be queryables.
- **Text primary keys** as `sortKey` (31 tables are keyed by `lokalid text`).
- **Spatial indexes**: the NADAG database has none (see `indexes.sql` in jdal's sample), which will
  affect ldproxy as it does jdal.

## What the generator would need

- A writer of its own next to `JdalConfigWriter`, from the same `ServiceModel`. It already has names,
  descriptions, columns, nesting, the three kinds of links, several targets and `child`.
- Added to `ServiceModel`: the primary key of each collection (as for pygeoapi), the other geometry
  columns (it only records that there are some), geometry types, and which properties are required.
- Options of its own (`ldproxy-options.json`): ids, page sizes, CRS, building blocks, the names of
  the database settings, and which relations to embed.
- Writing the YAML: either a YAML emitter, or the repository's `ldproxy-cfg` module, which has Java
  builders for the same structures. The builders would catch mistakes at compile time but bring in
  much of ldproxy as a dependency; a plain writer is the place to start.

ShapeChange has an ldproxy target (`Ldproxy2Target`), but the generator in `java-gen/shapechange`
goes from ShapeChange to GeoForge, not the other way, so it is no shortcut from our model. Its test
results are useful examples, though its file layout is older than the one above.

## A first step

Write the YAML for three collections by hand (`geotekniskborehull`, `geotekniskborehullunders`, one
method table), run it in the container against the database, and settle the points under *What to
check*. That is cheap and decides how the writer should look.

## Comparing afterwards

As for pygeoapi: the same database and model, comparing collections, items (names, nesting, links),
schema and queryables, paging and limits, speed on the large tables, and an area with related data
against jdal's `/download`.
