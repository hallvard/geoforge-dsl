package no.geoforge.dbschema;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import geoforge.model.GeoForge.CodeListType;
import geoforge.model.GeoForge.GeoForgeType;
import java.util.HashMap;
import java.util.Map;
import no.geoforge.dbschema.DbSchema.Member;
import no.geoforge.dbschema.DbSchema.Table;
import no.geoforge.dbschema.DbSchema.TableKind;

/**
 * Writes a {@link DbSchema} as the schema file of {@code jdal create}: the tables with typed
 * columns, which are required, codelists, descriptions and the geometry. jdal makes the database
 * (a GeoPackage with its spatial index and metadata) from it, which the PostGIS DDL does not do for
 * other products, and then {@code jdal convert --append} loads it.
 *
 * <p>Not in the file: foreign keys, composite keys and the references between tables, and a second
 * geometry in a table. A single integer key is the layer's key column; any other key stays a
 * required, unique column next to the key that GeoPackage makes.
 */
public final class JdalSchemaWriter {

  private static final ObjectMapper MAPPER = new ObjectMapper();

  private JdalSchemaWriter() {
  }

  /** What the model says of a column. */
  private record Info(String description, GeoForgeType type, String geometry) {
  }

  public static String write(DbSchema schema) {
    var root = MAPPER.createObjectNode();
    var codelists = MAPPER.createObjectNode();
    var layers = root.putObject("layers");
    for (var table : schema.tables()) {
      layers.set(table.name(), layer(schema, table, codelists));
    }
    if (!codelists.isEmpty()) {
      // the codelists come first, as the file reads
      var ordered = MAPPER.createObjectNode();
      ordered.set("codelists", codelists);
      ordered.set("layers", layers);
      root = ordered;
    }
    try {
      return MAPPER.writerWithDefaultPrettyPrinter().writeValueAsString(root) + "\n";
    } catch (com.fasterxml.jackson.core.JsonProcessingException e) {
      throw new IllegalStateException(e);
    }
  }

  private static ObjectNode layer(DbSchema schema, Table table, ObjectNode codelists) {
    var out = MAPPER.createObjectNode();
    var info = new HashMap<String, Info>();
    infos(table.members(), info);
    if (table.type() != null && clean(table.type().description()) != null) {
      out.put("description", clean(table.type().description()));
    }
    String key = table.primaryKey().size() == 1
        && table.column(table.primaryKey().getFirst()).map(c -> c.type() == ColumnType.INTEGER).orElse(false)
        ? table.primaryKey().getFirst() : null;
    if (key != null) {
      out.put("id", key);
    }
    var fields = MAPPER.createObjectNode();
    boolean geometry = false;
    for (var column : table.columns()) {
      var about = info.get(column.name());
      if (column.type() == ColumnType.GEOMETRY) {
        if (!geometry) {
          geometry = true;
          var g = out.putObject("geometry");
          g.put("name", column.name());
          if (about != null && about.geometry() != null) {
            g.put("type", about.geometry());
          }
          if (schema.config().srid() != null) {
            g.put("crs", "EPSG:" + schema.config().srid());
          }
        }
        continue;
      }
      if (column.name().equals(key)) {
        continue;
      }
      var field = MAPPER.createObjectNode();
      switch (column.type()) {
        case TEXT -> field.put("type", "String");
        case INTEGER -> field.put("type", "Integer");
        case REAL -> field.put("type", "Real");
        case BOOLEAN -> {
          field.put("type", "Integer");
          field.put("subtype", "Boolean");
        }
        case DATE -> field.put("type", "Date");
        case DATETIME -> field.put("type", "DateTime");
        default -> throw new IllegalStateException(column.type().toString());
      }
      if (column.required()) {
        field.put("required", true);
      }
      if (table.primaryKey().size() == 1 && table.primaryKey().getFirst().equals(column.name())) {
        field.put("required", true);
        field.put("unique", true);
      }
      if (about != null) {
        if (clean(about.description()) != null) {
          field.put("description", clean(about.description()));
        }
        if (about.type() instanceof CodeListType list && !list.items().isEmpty()) {
          field.put("codelist", list.simpleName());
          if (!codelists.has(list.simpleName())) {
            var codes = codelists.putObject(list.simpleName());
            for (var item : list.items()) {
              var code = item.value() != null ? item.value() : item.simpleName();
              if (clean(item.description()) == null) {
                codes.putNull(code);
              } else {
                codes.put(code, clean(item.description()));
              }
            }
          }
        }
      }
      fields.set(column.name(), field);
    }
    out.set("fields", fields);
    return out;
  }

  private static void infos(java.util.List<Member> members, Map<String, Info> out) {
    for (var member : members) {
      var description = member.property().description();
      switch (member) {
        case Member.Value value -> out.put(value.column(), new Info(description, value.type(), null));
        case Member.Geometry geometry -> out.put(geometry.column(), new Info(description, null,
            geometryType(member.property().type().qName().getLast())));
        case Member.Provided provided -> {
          if (provided.column() != null) {
            out.put(provided.column(), new Info(description, null, null));
          }
        }
        case Member.Composite composite -> infos(composite.members(), out);
      }
    }
  }

  /** A description on one line, without the English text that follows {@code <engelsk>}. */
  static String clean(String description) {
    if (description == null) {
      return null;
    }
    int english = description.indexOf("<engelsk>");
    var text = english < 0 ? description : description.substring(0, english);
    text = text.replaceAll("\\s+", " ").trim();
    return text.isEmpty() ? null : text;
  }

  /** The geometry type of a model type such as {@code GM_MultiSurface}; null if not known. */
  static String geometryType(String name) {
    var n = name.replaceFirst("^GM_", "").toLowerCase(java.util.Locale.ROOT);
    return switch (n) {
      case "point", "punkt" -> "Point";
      case "multipoint" -> "MultiPoint";
      case "curve", "linestring", "kurve" -> "LineString";
      case "multicurve", "multilinestring" -> "MultiLineString";
      case "surface", "polygon", "flate" -> "Polygon";
      case "multisurface", "multipolygon" -> "MultiPolygon";
      default -> null;
    };
  }
}
