# Supporting pygeoapi

Notes from a feasibility look (2026-12-02), for when we want a pygeoapi configuration generated from
the same GeoForge model as jdal's, which this module generates. Nothing here is built. Source: the configuration JSON schema
(`pygeoapi/resources/schemas/config/pygeoapi-config-0.x.yml`) and `pygeoapi/provider/sql.py` of
pygeoapi 0.24.0, read from the wheel (`pip download pygeoapi --no-deps`; unzip, do not install). The
online page on feature providers returned 404, so the YAML below is from the code and has not been
run against a pygeoapi.

## Why

pygeoapi is more widely used than jdal's server and is a relevant alternative, though harder to
integrate into a Java server. Generating its configuration from the model, next to jdal's, lets us
compare what each does with the same model and the same database.

## The configuration

One YAML file with `server`, `logging`, `metadata` and `resources`. The key in `resources` is the
collection id. `${VAR}` and `${VAR:-default}` are substituted from the environment, so the database
settings can be variables, as in `jdal-options.json` (whether dotted names such as
`nadag.distribution.db.host` work there has not been tried). `pygeoapi config validate -c FILE` checks a file.

A collection is a resource of `type: collection`. The schema requires `title`, `description`,
`keywords`, `extents.spatial.bbox` and at least one provider. The PostgreSQL provider:

```yaml
resources:
  geotekniskborehull:
    type: collection
    title: GeotekniskBorehull
    description: ...
    keywords: [...]
    extents:
      spatial: {bbox: [3, 57, 32, 72], crs: http://www.opengis.net/def/crs/OGC/1.3/CRS84}
    providers:
      - type: feature
        name: PostgreSQL
        data:
          host: ${nadag.distribution.db.host}
          port: 5432
          dbname: ...
          user: ...
          password: ...
          search_path: [grunnundersokelser]
        table: geotekniskborehull
        id_field: lokalid
        geom_field: posisjon          # read by the provider, not in the schema
        properties: [borenr, ...]     # optional: the columns to serve, in order
        crs: [...]
        storage_crs: http://www.opengis.net/def/crs/EPSG/0/25833
```

The provider reflects the table, so the column names are the property names.

## What maps from the model

| Model | pygeoapi |
|---|---|
| Collections (scope rules, `oapif.collection`) | One resource each; `visibility: hidden` could stand in for the tag |
| Collection title, description | `title`, `description` |
| Table, schema | `table`, `search_path` |
| First geometry property | `geom_field`; the other geometries are not used |
| Properties with a column (not `distdb.column="false"`, no `objtype`) | `properties` |
| Primary key (the identity property, or `objid`) | `id_field` |
| Datatype with its own table | A collection of its own, like any other |

## What pygeoapi cannot express

- **Nested objects**: values are the table's columns, flat, by column name (`eksternid`, `borenr`),
  not the model's names (`eksternIdentifikasjon.eksternId`, `boreNr`). No renaming.
- **Titles and descriptions of properties**: none. `title_field` only chooses the label on HTML pages.
  `linked-data.context` is JSON-LD aliasing, not a description.
- **Links between collections** in item responses: none. A collection can have static `links`
  (`type`, `rel`, `href`, `title`), which could at most announce a related collection. A client can
  still follow a relation by filtering on the foreign key column, e.g.
  `?geotekniskborehullunders_fk=...`. A many-to-many pair table has no equivalent.
- **Limits**: the defaults are 50 per page and at most 1000 (`server.limits`, per resource too),
  while NADAG's `downloadLimit` is 20000; the generator would set them.

## What the generator would need

- A writer of its own next to `JdalConfigWriter`, from the same `ServiceModel`.
- The `ServiceModel` has no id column. The database schema knows the primary key
  (`DbSchema.Table.primaryKey`); add it to `ServiceModel.Collection`.
- Options of its own, e.g. `pygeoapi-options.json`: server url, bind, metadata, contact, the database
  connection, and the spatial extent, which is required and which the model cannot know.
- A YAML writer: a small emitter is enough for this flat structure, or `jackson-dataformat-yaml`.
- Static collection links can wait: they add little.

## Comparing afterwards

Run both against the same database and compare the collections served, the items (names, nesting,
links), the schema/queryables, paging and limits, and speed on the large tables
(`geotekniskundersokelsegrense`, 297,812 rows; `kombinasjonsonderingdata` was jdal's slowest at 3.7 s).
pygeoapi reflects tables with SQLAlchemy at start-up; check how long that takes for 53 collections.
