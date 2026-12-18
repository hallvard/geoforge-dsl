package no.geoforge.dbschema;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import geoforge.model.GeoForge.LayerType;
import geoforge.model.ModelIndex;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import no.geoforge.dbschema.DbSchema.Column;
import no.geoforge.dbschema.DbSchema.ForeignKey;
import no.geoforge.dbschema.DbSchema.Relation;
import no.geoforge.dbschema.DbSchema.RelationKind;
import no.geoforge.dbschema.DbSchema.Table;
import no.geoforge.dbschema.DbSchema.TableKind;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** The rules, on a small model with a type for each of them. */
class DbSchemaGeneratorTest {

  private static final Path MINI = Path.of("src/test/resources/mini/mini.geoforge.json");

  private static DbSchema schema(String options) throws IOException {
    var config = DbSchemaGeneratorConfig.of(new ObjectMapper().readTree(options));
    return new DbSchemaGenerator(ModelIndex.read(MINI), config).generate();
  }

  private static Table table(DbSchema schema, String name) {
    return schema.table(name).orElseThrow(() -> new AssertionError("no table " + name));
  }

  private static Column column(Table table, String name) {
    return table.column(name)
        .orElseThrow(() -> new AssertionError("no column " + name + " in " + table.columns()));
  }

  private static List<String> columns(Table table) {
    return table.columns().stream().map(Column::name).sorted().toList();
  }

  @Test
  void concreteFeatureTypesAndDatatypesWithManyAreTables() throws Exception {
    var schema = schema("{}");
    assertEquals(
        List.of("area", "areas_holes", "hidden", "hole", "labtest", "note", "probe", "reading",
            "sample", "sounding"),
        schema.tables().stream().map(Table::name).sorted().toList());
    assertEquals(TableKind.DATA, table(schema, "reading").kind());
    assertEquals(TableKind.PAIR, table(schema, "areas_holes").kind());
  }

  /** Whoever writes a model need not know whether a type is a datatype. */
  @Test
  void childOnWhatIsNoFeatureTypeChangesNothing(@TempDir Path dir) throws Exception {
    var json = new ObjectMapper().readTree(MINI.toFile());
    var index = ModelIndex.read(MINI);
    var marked = 0;
    for (var property : json.findParents("multiplicity")) {
      var type = property.path("type").path("qName");
      var name = new StringBuilder();
      type.forEach(part -> name.append(name.isEmpty() ? "" : ".").append(part.asText()));
      var target = index.type(name.toString()).orElse(null);
      if (!property.has("kind") && target != null && !(target instanceof LayerType)) {
        ((ObjectNode) property).put("kind", "containment");
        marked++;
      }
    }
    assertTrue(marked > 5, "properties marked: " + marked);
    Files.copy(MINI.resolveSibling("lab.geoforge.json"), dir.resolve("lab.geoforge.json"));
    var file = dir.resolve("marked.geoforge.json");
    new ObjectMapper().writeValue(file.toFile(), json);
    var config = DbSchemaGeneratorConfig.of(new ObjectMapper().readTree("{}"));
    var with = new DbSchemaGenerator(ModelIndex.read(file), config).generate();
    var without = schema("{}");
    assertEquals(shape(without), shape(with));
    assertEquals(without.notes(), with.notes());
  }

  private static List<String> shape(DbSchema schema) {
    return schema.tables().stream()
        .map(t -> t.name() + " " + t.kind() + " " + t.columns() + " " + t.primaryKey() + " "
            + t.foreignKeys() + " " + t.relations().stream().map(Relation::kind).toList())
        .sorted()
        .toList();
  }

  @Test
  void columnsAreTheValuesAndTheMembersOfObjects() throws Exception {
    var area = table(schema("{}"), "area");
    assertEquals(
        List.of("accuracy", "centre", "kind", "lokalid", "method", "navn", "navnerom", "objtype",
            "outline"),
        columns(area), "navn is tagged, secret has no column");
    assertEquals(List.of("lokalid"), area.primaryKey(), "the identity of the identity");
    assertEquals(ColumnType.GEOMETRY, column(area, "outline").type());
    assertEquals(ColumnType.INTEGER, column(area, "accuracy").type());
    assertTrue(column(area, "navnerom").required());
    assertTrue(!column(area, "method").required(), "required inside what is not");
    var reading = table(schema("{}"), "reading");
    assertEquals(ColumnType.REAL, column(reading, "value").type(), "a quantity has its base type");
    assertEquals(List.of("objid"), reading.primaryKey());
  }

  @Test
  void relationsAreColumnsOrAPairTable() throws Exception {
    var schema = schema("{}");
    var pairs = table(schema, "areas_holes");
    assertEquals(List.of("areas_fk", "holes_fk"), columns(pairs));
    assertEquals(2, pairs.primaryKey().size());
    assertTrue(table(schema, "note").foreignKeys()
        .contains(new ForeignKey("area_ref", "area", "lokalid")));
    assertTrue(table(schema, "reading").foreignKeys()
        .contains(new ForeignKey("area_fk", "area", "lokalid")));
    // declared on an abstract type: the column of each type that extends it
    column(table(schema, "sounding"), "hole_fk");
    column(table(schema, "probe"), "hole_fk");
    var methods = table(schema, "hole").relations().stream()
        .filter(r -> r.property() != null && r.property().simpleName().equals("methods"))
        .findFirst().orElseThrow();
    assertEquals(RelationKind.INVERSE_FIELD, methods.kind());
    assertEquals(List.of("probe", "sounding"), methods.targets().stream().sorted().toList());
    var notes = String.join("\n", schema.notes());
    assertTrue(notes.contains("Sample.lab is a relation without child or parent"), notes);
  }

  @Test
  void theOptionsVaryTheMapping() throws Exception {
    var schema = schema("""
        {"tagPrefix": "other", "foreignKeySuffix": "_id", "keyColumn": "id", "typeColumn": "",
         "exclude": {"types": "t.lab.**"}}""");
    var area = table(schema, "area");
    column(area, "title"); // the distdb tags are of another database
    column(area, "secret");
    assertTrue(area.column("objtype").isEmpty());
    assertEquals(List.of("id"), table(schema, "reading").primaryKey());
    column(table(schema, "reading"), "area_id");
    assertTrue(schema.table("labtest").isEmpty());
    var e = assertThrows(IllegalArgumentException.class, () -> schema("{\"srd\": 1}"));
    assertTrue(e.getMessage().contains("unknown member 'srd'"), e.getMessage());
  }

  @Test
  void writesPostgis() throws Exception {
    var ddl = PostgisDdlWriter.write(schema("{\"schema\": \"s\", \"srid\": 25833}"));
    assertTrue(ddl.contains("CREATE SCHEMA IF NOT EXISTS s;"), ddl);
    assertTrue(ddl.contains("outline geometry(geometry, 25833) NOT NULL,"), ddl);
    assertTrue(ddl.contains("objtype text DEFAULT 'Area',"), ddl);
    assertTrue(ddl.contains("ADD FOREIGN KEY (area_ref) REFERENCES s.area (lokalid);"), ddl);
    assertTrue(ddl.contains("CREATE INDEX ON s.area USING gist (outline);"), ddl);
  }

  @Test
  void writesTheSchemaFileOfJdalCreate() throws Exception {
    var json = new ObjectMapper().readTree(JdalSchemaWriter.write(schema("{\"srid\": 25833}")));
    var area = json.at("/layers/area");
    assertEquals("EPSG:25833", area.at("/geometry/crs").asText());
    assertEquals("outline", area.at("/geometry/name").asText());
    assertEquals("Polygon", area.at("/geometry/type").asText());
    // descriptions are the text without the English one
    assertEquals("A surveyed area.", area.at("/description").asText());
    assertEquals("What it is called.", area.at("/fields/navn/description").asText());
    assertEquals("Kind", area.at("/fields/kind/codelist").asText());
    assertTrue(json.at("/codelists/Kind").has("A"));
    // a text key is a required, unique column; the type of each column is jdal's
    assertEquals("String", area.at("/fields/lokalid/type").asText());
    assertTrue(area.at("/fields/lokalid/required").asBoolean());
    assertTrue(area.at("/fields/lokalid/unique").asBoolean());
    assertTrue(json.at("/layers").size() > 1);
  }

  /**
   * The tables of the NADAG model against a dump of the distribution database, which is in the jdal
   * repository next to this one; skipped without it. The dump also has tables of code lists.
   */
  @Test
  void nadagHasTheTablesOfTheDistributionDatabase() throws IOException {
    var model = Path.of("../../dsl/examples/nadag/nadag.geoforge.json");
    var dump = Path.of("../../../jdal/jdal-nadag-sample/nadag-distribusjonsdb.sql");
    Assumptions.assumeTrue(Files.exists(dump), "no dump of the database");
    var schema = new DbSchemaGenerator(
        ModelIndex.read(model), DbSchemaGeneratorConfig.load(model, null)).generate();

    var actual = new LinkedHashMap<String, Map<String, String>>();
    var create = Pattern.compile("CREATE TABLE grunnundersokelser\\.(\\w+) \\((.*?)\\n\\);", Pattern.DOTALL)
        .matcher(Files.readString(dump));
    while (create.find()) {
      actual.put(create.group(1), create.group(2).lines()
          .map(String::strip)
          .filter(line -> !line.isEmpty() && !line.startsWith("CONSTRAINT"))
          .map(line -> line.replace("public.", "").split("[ (]"))
          .collect(Collectors.toMap(words -> words[0], words -> words[1].replace(",", ""))));
    }
    assertEquals(55, schema.tables().size());
    for (var table : schema.tables()) {
      assertEquals(
          actual.get(table.name()),
          table.columns().stream().collect(Collectors.toMap(
              Column::name, c -> schema.config().sqlTypes().get(c.type()))),
          table.name());
    }
  }
}
