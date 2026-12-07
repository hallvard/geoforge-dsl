package no.geoforge.dbschema;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import geoforge.generator.OptionFiles;
import geoforge.generator.Scope;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * The variations of the mapping from a model to a database, as {@code db-options.json} files say
 * them. Every member is optional:
 *
 * <ul>
 *   <li>{@code schema}: the database schema of the tables
 *   <li>{@code srid}: the reference system of the geometries
 *   <li>{@code tagPrefix}: whose tags to read ({@code distdb}), so that one model can say how it is
 *       stored in several databases
 *   <li>{@code letters}: letters that names do not have, and what they become
 *   <li>{@code foreignKeySuffix} ({@code _fk}), {@code keyColumn} ({@code objid}, the key of a
 *       table whose type has no identity), {@code typeColumn} ({@code objtype}; empty for none)
 *   <li>{@code typeMappings}: a {@link ColumnType} for a builtin, by its name or the name of its base
 *   <li>{@code sqlTypes}: the SQL type of a {@link ColumnType}
 *   <li>{@code include}, {@code exclude}: see {@link Scope}
 *   <li>{@code destinationFile}: where the DDL is written
 * </ul>
 */
public record DbSchemaGeneratorConfig(
    String schema,
    Integer srid,
    String tagPrefix,
    DbNaming naming,
    String keyColumn,
    String typeColumn,
    Map<String, ColumnType> typeMappings,
    Map<ColumnType, String> sqlTypes,
    Scope scope,
    Path destinationFile) {

  public static final String FILE_NAME = "db-options.json";

  private static final Set<String> MEMBERS = Set.of(
      "$schema", "schema", "srid", "tagPrefix", "letters", "foreignKeySuffix", "keyColumn",
      "typeColumn", "typeMappings", "sqlTypes", "include", "exclude", "destinationFile");

  public static DbSchemaGeneratorConfig defaults() {
    return of(new ObjectMapper().createObjectNode());
  }

  /** The options of the model: see {@link OptionFiles}. */
  public static DbSchemaGeneratorConfig load(Path modelFile, Path workspaceRoot) {
    return of(OptionFiles.load(FILE_NAME, modelFile, workspaceRoot, "destinationFile").options());
  }

  public static DbSchemaGeneratorConfig of(JsonNode options) {
    options.fieldNames().forEachRemaining(name -> {
      if (!MEMBERS.contains(name)) {
        throw new IllegalArgumentException(FILE_NAME + " has the unknown member '" + name + "'");
      }
    });
    var letters = options.has("letters")
        ? strings(options.get("letters"))
        : Map.of("æ", "e", "ø", "o", "å", "a");
    var typeMappings = new LinkedHashMap<String, ColumnType>(Map.of(
        "Boolean", ColumnType.BOOLEAN,
        "Integer", ColumnType.INTEGER,
        "Real", ColumnType.REAL,
        "Date", ColumnType.DATE,
        "DateTime", ColumnType.DATETIME));
    strings(options.get("typeMappings"))
        .forEach((name, type) -> typeMappings.put(name, ColumnType.valueOf(type)));
    var sqlTypes = new LinkedHashMap<ColumnType, String>(Map.of(
        ColumnType.TEXT, "text",
        ColumnType.INTEGER, "int4",
        ColumnType.REAL, "float8",
        ColumnType.BOOLEAN, "bool",
        ColumnType.DATE, "date",
        ColumnType.DATETIME, "timestamptz",
        ColumnType.GEOMETRY, "geometry"));
    strings(options.get("sqlTypes"))
        .forEach((type, sql) -> sqlTypes.put(ColumnType.valueOf(type), sql));
    return new DbSchemaGeneratorConfig(
        text(options, "schema", null),
        options.hasNonNull("srid") ? options.get("srid").asInt() : null,
        text(options, "tagPrefix", "distdb"),
        new DbNaming(letters, text(options, "foreignKeySuffix", "_fk")),
        text(options, "keyColumn", "objid"),
        text(options, "typeColumn", "objtype"),
        Map.copyOf(typeMappings),
        Map.copyOf(sqlTypes),
        Scope.read(options),
        options.hasNonNull("destinationFile") ? Path.of(options.get("destinationFile").asText()) : null);
  }

  /** The same options for another schema of the database. */
  public DbSchemaGeneratorConfig withSchema(String schema) {
    return new DbSchemaGeneratorConfig(schema, srid, tagPrefix, naming, keyColumn, typeColumn,
        typeMappings, sqlTypes, scope, destinationFile);
  }

  /** The same options for other types. */
  public DbSchemaGeneratorConfig withScope(Scope scope) {
    return new DbSchemaGeneratorConfig(schema, srid, tagPrefix, naming, keyColumn, typeColumn,
        typeMappings, sqlTypes, scope, destinationFile);
  }

  /** The tag that names the column of a property, or says there is none. */
  public String columnTag() {
    return tagPrefix + ".column";
  }

  /** The tag that names the table of a type. */
  public String tableTag() {
    return tagPrefix + ".table";
  }

  /** The columns that the schema adds and that are not part of the model. */
  public List<String> addedColumns() {
    return typeColumn.isEmpty() ? List.of() : List.of(typeColumn);
  }

  private static String text(JsonNode options, String name, String otherwise) {
    return options.hasNonNull(name) ? options.get(name).asText() : otherwise;
  }

  private static Map<String, String> strings(JsonNode object) {
    var out = new LinkedHashMap<String, String>();
    if (object != null) {
      object.fields().forEachRemaining(e -> out.put(e.getKey(), e.getValue().asText()));
    }
    return out;
  }
}
