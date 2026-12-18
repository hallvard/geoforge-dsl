package no.geoforge.jdalconfig;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import geoforge.model.ModelIndex;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.NoSuchElementException;
import no.geoforge.dbschema.DbSchemaGenerator;
import no.geoforge.dbschema.DbSchemaGeneratorConfig;
import no.geoforge.jdalconfig.ServiceModel.Collection;
import no.geoforge.jdalconfig.ServiceModel.Link;
import no.geoforge.jdalconfig.ServiceModel.LinkKind;
import no.geoforge.jdalconfig.ServiceModel.Property;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.Test;

/** The rules, on a small model with a type for each of them. */
class JdalConfigGeneratorTest {

  private static final Path MINI =
      Path.of("../db-schema-generator/src/test/resources/mini/mini.geoforge.json");
  private static final ObjectMapper MAPPER = new ObjectMapper();

  private static ServiceModel bind(String options) throws IOException {
    var index = ModelIndex.read(MINI);
    var schema = new DbSchemaGenerator(index, DbSchemaGeneratorConfig.defaults()).generate();
    var config = JdalGeneratorConfig.of(MAPPER.readTree(options));
    return new JdalConfigGenerator(index, schema, config).generate();
  }

  private static Collection collection(ServiceModel m, String id) {
    return m.collections().stream()
        .filter(c -> c.id().equals(id))
        .findFirst()
        .orElseThrow(() -> new AssertionError("no collection " + id + " in " + m.collections()));
  }

  private static Property property(Collection c, String name) {
    return c.properties().stream().filter(p -> p.name().equals(name)).findFirst().orElseThrow();
  }

  private static Link link(Collection c, String name) {
    return c.links().stream().filter(l -> l.name().equals(name)).findFirst().orElseThrow();
  }

  private static List<String> ids(String options) throws IOException {
    return bind(options).collections().stream().map(Collection::id).toList();
  }

  @Test
  void everyConcreteFeatureTypeAndDatatypeWithManyIsACollection() throws Exception {
    // a tag off, on the type or on a namespace, and abstract types, give none
    assertEquals(
        List.of("area", "hole", "note", "probe", "reading", "sample", "sounding"), ids("{}"));
  }

  @Test
  void theScopeChoosesTheTypes() throws Exception {
    // root types limit the collections, and drop what leads to the others; the data table of a
    // served type is served with it
    assertEquals(List.of("area", "reading"), ids("{\"include\": {\"root-types\": \"t.mini.Area\"}}"));
    assertEquals(
        List.of("area", "hole", "reading"),
        ids("{\"include\": {\"root-types\": [\"t.mini.Area\", \"**.Hole\"]}}"));
    // * stays in a package, ** does not
    assertEquals(List.of(), ids("{\"include\": {\"root-types\": \"t.*\"}}"));
    assertEquals(ids("{}"), ids("{\"include\": {\"root-types\": \"t.**\"}}"));
    assertFalse(ids("{\"exclude\": {\"root-types\": \"**.Area\"}}").contains("area"));
    // types out of the scope are not used at all: a link to one is left out, not only the collection
    var without = bind("{\"exclude\": {\"types\": \"**.Area\"}}");
    assertFalse(without.collections().stream().anyMatch(c -> c.id().equals("area")));
    assertTrue(without.collections().stream()
        .flatMap(c -> c.links().stream())
        .noneMatch(l -> l.to().contains("area")));
    // a root type must also be in the types
    assertEquals(
        List.of(), ids("{\"include\": {\"root-types\": \"**.Area\", \"types\": \"**.Hole\"}}"));
    var e = assertThrows(
        IllegalArgumentException.class, () -> bind("{\"include\": {\"root\": \"x\"}}"));
    assertTrue(e.getMessage().contains("unknown member 'root'"), e.getMessage());
    assertThrows(IllegalArgumentException.class, () -> bind("{\"include\": [\"area\"]}"));
  }

  @Test
  void namesAndWordsComeFromTheModel() throws Exception {
    var area = collection(bind("{}"), "area");
    assertEquals("Area", area.title());
    assertEquals("A surveyed area.", area.description(), "the first language, on one line");
    var title = property(area, "title");
    assertEquals("navn", title.column(), "distdb.column");
    assertEquals("What it is called.", title.description());
    assertEquals("kind", property(area, "kind").column());
    assertThrows(NoSuchElementException.class, () -> property(area, "secret"));
  }

  @Test
  void datatypesAreObjects() throws Exception {
    var area = collection(bind("{}"), "area");
    var ident = property(area, "ident");
    assertTrue(ident.isObject());
    assertEquals("Ident", ident.datatype());
    assertEquals(
        List.of("lokalId", "navnerom"), ident.members().stream().map(Property::name).toList());
    assertEquals("lokalid", ident.members().getFirst().column());
    assertEquals("method", property(area, "quality").members().getFirst().column());
    assertEquals("Integer", property(area, "quality").members().get(1).type());
  }

  @Test
  void theFirstGeometryIsTheOneTheCollectionIsKnownBy() throws Exception {
    var area = collection(bind("{}"), "area");
    assertEquals("outline", area.geometryColumn());
    assertTrue(area.severalGeometries());
    var hole = collection(bind("{}"), "hole");
    assertEquals("position", hole.geometryColumn());
    assertFalse(hole.severalGeometries());
    assertNull(collection(bind("{}"), "note").geometryColumn());
  }

  @Test
  void manyValuesOfADatatypeAreACollection() throws Exception {
    var m = bind("{}");
    var reading = collection(m, "reading");
    assertEquals(ServiceModel.CollectionKind.DATA, reading.kind());
    assertEquals("Reading", reading.title());
    assertEquals("Real", property(reading, "value").type(), "a quantity has its base type");
    var outer = property(reading, "outer");
    assertEquals("inner", outer.members().get(1).name());
    assertTrue(outer.members().get(1).isObject(), "an object inside an object");

    var in = link(collection(m, "area"), "readings");
    assertEquals(LinkKind.INVERSE_FIELD, in.kind());
    assertEquals(List.of("reading"), in.to());
    assertTrue(in.child(), "data is part of what has it");
    assertFalse(link(reading, "area").child());
    assertEquals("area_fk", in.column());
    var back = link(reading, "area");
    assertEquals(LinkKind.FIELD, back.kind());
    assertEquals("area_fk", back.column());
  }

  @Test
  void parentAndChildAreColumnsOrAPairTable() throws Exception {
    var m = bind("{}");
    // both to many: a table of pairs, named after the parent and the child property
    assertEquals(List.of("areas_holes"), m.pairTables());
    var holes = link(collection(m, "area"), "holes");
    assertEquals(LinkKind.THROUGH, holes.kind());
    assertEquals(
        List.of(List.of("hole"), "areas_holes", "areas_fk", "holes_fk"),
        List.of(holes.to(), holes.table(), holes.from(), holes.toColumn()));
    assertEquals("The holes", holes.description());
    var areas = link(collection(m, "hole"), "areas");
    assertEquals(
        List.of(List.of("area"), "areas_holes", "holes_fk", "areas_fk"),
        List.of(areas.to(), areas.table(), areas.from(), areas.toColumn()));

    // one parent: a column in the child's table, which a tag can name
    var notes = link(collection(m, "area"), "notes");
    assertEquals(LinkKind.INVERSE_FIELD, notes.kind());
    assertEquals("area_ref", notes.column());
    var about = link(collection(m, "note"), "about");
    assertEquals(LinkKind.FIELD, about.kind());
    assertEquals("area_ref", about.column());

    // declared on an abstract type: the column of each type that extends it
    assertEquals("hole_fk", link(collection(m, "sounding"), "hole").column());
    assertEquals("hole_fk", link(collection(m, "probe"), "hole").column());
  }

  @Test
  void aRelationToAnAbstractTypeLeadsToAllItsKinds() throws Exception {
    var methods = link(collection(bind("{}"), "hole"), "methods");
    assertEquals(List.of("probe", "sounding"), methods.to().stream().sorted().toList());
    assertEquals(LinkKind.INVERSE_FIELD, methods.kind());
    assertEquals("hole_fk", methods.column());
    assertTrue(methods.child());
    assertFalse(link(collection(bind("{}"), "probe"), "hole").child(), "the way back");
  }

  @Test
  void leavesOutWhatItCannotBindAndSaysSo() throws Exception {
    var m = bind("{}");
    var notes = String.join("\n", m.notes());
    assertTrue(notes.contains("Sample.lab is a relation without child or parent"), notes);
  }

  @Test
  void membersOfObjectsCanBePropertiesOfTheirOwn() throws Exception {
    var service = (ObjectNode) MAPPER.readTree("""
        {"title": "Mini", "sources": [{"location": "PG:dbname=mini"}]}""");
    var config = MAPPER.readTree(JdalConfigWriter.write(bind("{}"), service, List.of(), true));
    var layers = config.get("sources").get(0).get("mapping").get("layers");
    var area = layers.get("area");
    assertFalse(area.has("collect"));
    assertEquals("ident.lokalId", area.get("fields").get("lokalid").asText());
    assertEquals("ident.navnerom", area.get("fields").get("navnerom").asText());
    assertEquals("outer.inner.method", layers.get("reading").get("fields").get("method").asText());
    assertFalse(config.get("sources").get(0).get("mapping").has("datatypes"));
  }

  @Test
  void aServiceOfPartsHasASourceForEach() throws Exception {
    var model = bind("{}");
    var source = (ObjectNode) MAPPER.readTree("""
        {"location": "PG:dbname=mini", "options": {"ACTIVE_SCHEMA": "a"}}""");
    var service = (ObjectNode) MAPPER.readTree("{\"title\": \"Mini\"}");
    var other = (ObjectNode) source.deepCopy();
    ((ObjectNode) other.get("options")).put("ACTIVE_SCHEMA", "b");
    var one = new ServiceModel(
        model.collections().stream().filter(c -> c.id().equals("area")).toList(), List.of(), List.of());
    var two = new ServiceModel(
        model.collections().stream().filter(c -> c.id().equals("hole")).toList(), List.of(), List.of());
    var config = MAPPER.readTree(JdalConfigWriter.write(
        List.of(new JdalConfigWriter.Part(one, source), new JdalConfigWriter.Part(two, other)), service, false));
    assertEquals("a", config.get("sources").get(0).get("options").get("ACTIVE_SCHEMA").asText());
    assertEquals("b", config.get("sources").get(1).get("options").get("ACTIVE_SCHEMA").asText());
    assertEquals("[\"area\"]", config.get("sources").get(0).get("layers").toString());
    assertEquals("[\"hole\"]", config.get("sources").get(1).get("layers").toString());
    assertEquals("[\"area\",\"hole\"]", ordered(config.get("collections")));

    var twice = assertThrows(IllegalArgumentException.class, () -> JdalConfigWriter.write(
        List.of(new JdalConfigWriter.Part(one, source), new JdalConfigWriter.Part(one, other)), service, false));
    assertTrue(twice.getMessage().contains("area is in more than one part"), twice.getMessage());
  }

  private static String ordered(JsonNode object) {
    var names = new java.util.ArrayList<String>();
    object.fieldNames().forEachRemaining(names::add);
    return MAPPER.valueToTree(names).toString();
  }

  @Test
  void aServiceFileHasPartsAndKnownMembers(@org.junit.jupiter.api.io.TempDir Path dir) throws Exception {
    var file = dir.resolve("x.service.json");
    java.nio.file.Files.writeString(file, "{\"title\": \"X\", \"parts\": [{\"model\": \"m.geoforge.json\", \"schema\": \"s\", \"include\": [\"A\"]}]}");
    var service = ServiceFile.read(file);
    assertEquals(dir.toAbsolutePath().resolve("m.geoforge.json").normalize(), service.parts().getFirst().model());
    assertTrue(service.parts().getFirst().hasScope());
    assertEquals("X", service.service().get("title").asText());
    java.nio.file.Files.writeString(file, "{\"parts\": [{\"model\": \"m\", \"schemas\": \"s\"}]}");
    assertTrue(assertThrows(IllegalArgumentException.class, () -> ServiceFile.read(file)).getMessage().contains("unknown member 'schemas'"));
    java.nio.file.Files.writeString(file, "{\"title\": \"X\"}");
    assertTrue(assertThrows(IllegalArgumentException.class, () -> ServiceFile.read(file)).getMessage().contains("non-empty list of parts"));
  }

  @Test
  void writesTheConfigurationOfTheServer() throws Exception {
    var service = (ObjectNode) MAPPER.readTree("""
        {"title": "Mini", "crs": ["EPSG:25833"],
         "sources": [{"location": "PG:dbname=mini", "options": {"USER": "u"}}]}""");
    var config = MAPPER.readTree(
        JdalConfigWriter.write(bind("{}"), service, List.of("objtype")));
    assertEquals("Mini", config.get("title").asText());
    var source = config.get("sources").get(0);
    assertEquals("PG:dbname=mini", source.get("location").asText());
    assertEquals(
        "[\"area\",\"hole\",\"note\",\"probe\",\"reading\",\"sample\",\"sounding\",\"areas_holes\"]",
        source.get("layers").toString());

    var mapping = source.get("mapping");
    var layers = mapping.get("layers");
    var area = layers.get("area");
    assertEquals("outline", area.get("geometry").asText());
    assertFalse(area.has("drop"));
    assertTrue(area.get("keep").toString().contains("lokalid"), area.toString());
    assertFalse(area.get("keep").toString().contains("objtype"), area.toString());
    assertEquals("{\"navn\":\"title\"}", area.get("fields").toString());
    assertEquals(
        "{\"type\":\"Ident\",\"from\":{\"lokalId\":\"lokalid\",\"navnerom\":\"navnerom\"}}",
        area.get("collect").get("ident").toString());
    assertFalse(layers.get("hole").has("geometry"));
    var datatypes = mapping.get("datatypes");
    assertEquals(
        "[\"label\",{\"name\":\"inner\",\"type\":\"Quality\"}]", datatypes.get("Outer").toString());
    assertTrue(datatypes.get("Quality").toString().contains("\"type\":\"Integer\""));
    assertEquals(
        "{\"type\":\"Outer\",\"from\":{\"label\":\"label\",\"inner.method\":\"method\","
            + "\"inner.accuracy\":\"accuracy\"}}",
        layers.get("reading").get("collect").get("outer").toString());

    JsonNode areaCollection = config.get("collections").get("area");
    assertEquals("Area", areaCollection.get("title").asText());
    assertEquals(
        "{\"to\":\"hole\",\"through\":{\"table\":\"areas_holes\",\"from\":\"areas_fk\","
            + "\"to\":\"holes_fk\"},\"child\":true,\"description\":\"The holes\"}",
        areaCollection.get("links").get("holes").toString());
    assertEquals(
        "{\"to\":\"note\",\"inverseField\":\"area_ref\",\"child\":true}",
        areaCollection.get("links").get("notes").toString());
  }

  @Test
  void refusesAServiceWithoutOneSource() throws Exception {
    var service = (ObjectNode) MAPPER.readTree("{\"sources\": []}");
    var e = assertThrows(
        IllegalArgumentException.class, () -> JdalConfigWriter.write(bind("{}"), service, List.of()));
    assertTrue(e.getMessage().contains("exactly one source"), e.getMessage());
  }

  /**
   * The configuration of the NADAG sample in the jdal repository next to this one is what the model
   * gives; skipped without it.
   */
  @Test
  void theNadagSampleHasWhatTheModelGives() throws IOException {
    var model = Path.of("../../dsl/examples/nadag/nadag.geoforge.json");
    var sample = Path.of("../../../jdal/jdal-nadag-sample/nadag.json");
    Assumptions.assumeTrue(Files.exists(sample), "no NADAG sample");
    var result = JdalConfigGeneratorMain.generate(
        model, DbSchemaGeneratorConfig.load(model, null), JdalGeneratorConfig.load(model, null));
    assertEquals(
        Files.readString(sample), result.config(),
        "run JdalConfigGeneratorMain on the NADAG model with --output the sample's nadag.json");
  }

  // ---- provided properties

  private static final Path PROVIDED =
      Path.of("src/test/resources/provided/provided.geoforge.json");

  private static String mapping(Path model) throws IOException {
    var index = ModelIndex.read(model);
    var schema = new DbSchemaGenerator(index, DbSchemaGeneratorConfig.defaults()).generate();
    var service = new JdalConfigGenerator(index, schema, JdalGeneratorConfig.of(MAPPER.readTree("{}")))
        .generate();
    return JdalConfigWriter.write(service, (ObjectNode) MAPPER.readTree("{\"sources\": [{}]}"), List.of(), false);
  }

  @Test
  void aTemplateIsProvidedByTheServiceAndNotStored() throws Exception {
    var index = ModelIndex.read(PROVIDED);
    var schema = new DbSchemaGenerator(index, DbSchemaGeneratorConfig.defaults()).generate();
    var columns = schema.tables().getFirst().columns().stream().map(c -> c.name()).toList();
    // the type column is the schema's own; there is none for the report, but one for the identifier
    // whose template reads the property itself
    assertEquals(List.of("bronnnr", "navn", "lokal_id", "objtype"), columns);

    var json = MAPPER.readTree(mapping(PROVIDED));
    var layer = json.at("/sources/0/mapping/layers").elements().next();
    var provide = layer.get("provide");
    assertEquals(
        "https://x.org/visBronn.php?nummer={bronnnr}&navn={navn:lower:url} {{ok}}",
        provide.get("rapport").get("template").asText());
    // the value is not a column to keep
    assertEquals(
        List.of("bronnnr", "navn", "lokal_id"), MAPPER.convertValue(layer.get("keep"), List.class));
    // a stored value that the template changes: its column is renamed, and the template reads it
    assertEquals("lokalId", layer.at("/fields/lokal_id").asText());
    assertEquals("{lokal_id:unbrace}", provide.get("lokalId").get("template").asText());
  }

  @Test
  void aWrongProviderOrTemplateStopsTheGeneration(@org.junit.jupiter.api.io.TempDir Path dir)
      throws Exception {
    var text = Files.readString(PROVIDED);
    var unknown = dir.resolve("unknown.geoforge.json");
    Files.writeString(unknown, text.replace("provide.template", "provide.nope"));
    assertTrue(assertThrows(IllegalArgumentException.class, () -> mapping(unknown))
        .getMessage().contains("unknown provider 'nope'"));
    var missing = dir.resolve("missing.geoforge.json");
    Files.writeString(missing, text.replace("{navn:lower:url}", "{nope}"));
    assertTrue(assertThrows(IllegalArgumentException.class, () -> mapping(missing))
        .getMessage().contains("names 'nope'"));
  }
}
