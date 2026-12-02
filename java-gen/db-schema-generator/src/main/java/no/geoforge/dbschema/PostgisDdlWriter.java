package no.geoforge.dbschema;

import java.util.stream.Collectors;
import no.geoforge.dbschema.DbSchema.Table;

/**
 * Writes a {@link DbSchema} as PostgreSQL statements with PostGIS geometries: the schema, the tables
 * with their primary keys, then the foreign keys, and a spatial index for each geometry. Code lists
 * have no tables of their own.
 */
public final class PostgisDdlWriter {

  private PostgisDdlWriter() {
  }

  public static String write(DbSchema schema) {
    var config = schema.config();
    var out = new StringBuilder("-- Generated from a GeoForge model. Do not edit.\n");
    if (config.schema() != null) {
      out.append("\nCREATE SCHEMA IF NOT EXISTS ").append(quote(config.schema())).append(";\n");
    }
    for (var table : schema.tables()) {
      out.append("\nCREATE TABLE ").append(qualified(config, table.name())).append(" (\n");
      for (var column : table.columns()) {
        var sql = config.sqlTypes().get(column.type());
        if (column.type() == ColumnType.GEOMETRY && config.srid() != null) {
          sql += "(geometry, " + config.srid() + ")";
        }
        out.append("  ").append(quote(column.name())).append(' ').append(sql);
        if (column.required()) {
          out.append(" NOT NULL");
        }
        if (column.name().equals(config.typeColumn()) && table.type() != null) {
          out.append(" DEFAULT '").append(table.type().simpleName().replace("'", "''")).append('\'');
        }
        out.append(",\n");
      }
      out.append("  PRIMARY KEY (").append(
          table.primaryKey().stream().map(PostgisDdlWriter::quote).collect(Collectors.joining(", ")));
      out.append(")\n);\n");
    }
    for (var table : schema.tables()) {
      for (var key : table.foreignKeys()) {
        out.append("\nALTER TABLE ").append(qualified(config, table.name()))
            .append("\n  ADD FOREIGN KEY (").append(quote(key.column()))
            .append(") REFERENCES ").append(qualified(config, key.table()))
            .append(" (").append(quote(key.referencedColumn())).append(");\n");
      }
    }
    for (var table : schema.tables()) {
      indexes(config, table, out);
    }
    return out.toString();
  }

  private static void indexes(DbSchemaGeneratorConfig config, Table table, StringBuilder out) {
    for (var column : table.columns()) {
      if (column.type() == ColumnType.GEOMETRY) {
        out.append("\nCREATE INDEX ON ").append(qualified(config, table.name()))
            .append(" USING gist (").append(quote(column.name())).append(");\n");
      }
    }
  }

  private static String qualified(DbSchemaGeneratorConfig config, String table) {
    return (config.schema() == null ? "" : quote(config.schema()) + ".") + quote(table);
  }

  /** The name as an identifier: quoted only if it must be. */
  private static String quote(String name) {
    return name.matches("[a-z_][a-z0-9_]*") && !RESERVED.contains(name)
        ? name
        : '"' + name.replace("\"", "\"\"") + '"';
  }

  private static final java.util.Set<String> RESERVED = java.util.Set.of(
      "all", "and", "any", "array", "as", "asc", "both", "case", "cast", "check", "collate",
      "column", "constraint", "create", "default", "desc", "distinct", "do", "else", "end",
      "except", "false", "for", "foreign", "from", "grant", "group", "having", "in", "initially",
      "intersect", "into", "leading", "limit", "not", "null", "offset", "on", "only", "or", "order",
      "placing", "primary", "references", "returning", "select", "some", "table", "then", "to",
      "trailing", "true", "union", "unique", "user", "using", "when", "where", "window", "with");
}
