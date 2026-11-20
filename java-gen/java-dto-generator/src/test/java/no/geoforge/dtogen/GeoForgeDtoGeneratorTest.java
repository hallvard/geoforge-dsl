package no.geoforge.dtogen;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Path;
import java.util.Map;

import geoforge.model.GeoForge;
import geoforge.model.GeoForge.CodeListItem;
import geoforge.model.GeoForge.CodeListType;
import geoforge.model.GeoForge.CompositeTypeProperty;
import geoforge.model.GeoForge.DataType;
import geoforge.model.GeoForge.LayerType;
import geoforge.model.GeoForge.Model;
import geoforge.model.GeoForge.ModelElementInfo;
import geoforge.model.GeoForge.Multiplicity;
import geoforge.model.GeoForge.TypeRef;
import java.nio.file.Files;
import org.junit.jupiter.api.Test;

class GeoForgeDtoGeneratorTest {

  @Test
  void writesDtosFromGeoForgeModel() throws Exception {
    var model = sampleModel();
    var outputDir = Files.createTempDirectory("geoforge-dto-test");

    var generator = new GeoForgeDtoGenerator("no.ngu.generated");
    generator.writeFromModel(model, outputDir);

    var dataTypeFile = outputDir.resolve("no/ngu/generated/ngu/nadag/Identifikasjon.java");
    var codeListFile = outputDir.resolve("no/ngu/generated/ngu/nadag/HoleType.java");
    var layerTypeFile = outputDir.resolve("no/ngu/generated/ngu/nadag/GB.java");
    var supportFile = outputDir.resolve("no/ngu/generated/CodeListItem.java");

    assertTrue(Files.exists(dataTypeFile), "Expected generated data type");
    assertTrue(Files.exists(codeListFile), "Expected generated code list");
    assertTrue(Files.exists(layerTypeFile), "Expected generated layer type");
    assertTrue(Files.exists(supportFile), "Expected generated support type CodeListItem");
  }

  private static final Map<String, String> PRIMITIVES = Map.of("Real", "double", "Integer", "long");

  /** A quantity builtin (base=Real) maps like its base; an optional property of it is boxed. */
  @Test
  void mapsBuiltinThroughItsBase() throws Exception {
    var model = new GeoForge.Model(new ModelElementInfo("ngu.nadag"));
    model.addType(new GeoForge.BuiltinType("ngu.nadag.Trykk", java.util.List.of(
        new GeoForge.BuiltinParam("base", GeoForge.SimpleValue.of("Real")),
        new GeoForge.BuiltinParam("unit", GeoForge.SimpleValue.of("Pa")))));
    model.addType(new DataType(
        new ModelElementInfo("ngu.nadag.Data"), false, null,
        java.util.List.of(
            property("required", "ngu.nadag.Trykk", Multiplicity.EXACTLY_ONE),
            property("optional", "ngu.nadag.Trykk", new Multiplicity(0, 1)))));

    var outputDir = Files.createTempDirectory("geoforge-dto-base");
    new GeoForgeDtoGenerator("gen", PRIMITIVES).writeFromModel(model, outputDir);

    var source = Files.readString(outputDir.resolve("gen/ngu/nadag/Data.java"));
    assertTrue(source.contains("double required"), source);
    assertTrue(source.contains("Double optional"), source);
  }

  /** A builtin declared in another file (found via the Ref's sourceFile) is a Java type, not a generated class. */
  @Test
  void mapsBuiltinDeclaredInAnotherFile() throws Exception {
    var dir = Files.createTempDirectory("geoforge-dto-xfile");
    Files.writeString(dir.resolve("enheter.geoforge.json"), """
        {"elementType":"package","name":["ngu","enheter"],"tags":[],"types":[
          {"elementType":"builtinType","name":["ngu","enheter","Lengde"],"tags":[],
           "params":[{"name":"base","value":"Real"},{"name":"unit","value":"m"}]},
          {"elementType":"builtinType","name":["ngu","enheter","Antall"],"tags":[],
           "params":[{"name":"base","value":"Integer"}]}]}
        """);
    Files.writeString(dir.resolve("modell.geoforge.json"), """
        {"elementType":"model","name":["ngu","modell"],"tags":[],"types":[
          {"elementType":"dataType","name":["ngu","modell","Data"],"tags":[],"abstract":false,"properties":[
            {"elementType":"compositeTypeProperty","name":["lengde"],"tags":[],"kind":"containment",
             "type":{"qName":["ngu","enheter","Lengde"],"sourceFile":"enheter.geoforge"},
             "multiplicity":{"lower":1,"upper":1}},
            {"elementType":"compositeTypeProperty","name":["antall"],"tags":[],
             "type":{"qName":["ngu","enheter","Antall"],"sourceFile":"enheter.geoforge"},
             "multiplicity":{"lower":0,"upper":1}}]}]}
        """);

    var outputDir = Files.createTempDirectory("geoforge-dto-xfile-out");
    new GeoForgeDtoGenerator("gen", PRIMITIVES).writeFromJson(dir.resolve("modell.geoforge.json"), outputDir);

    var source = Files.readString(outputDir.resolve("gen/ngu/modell/Data.java"));
    assertTrue(source.contains("double lengde"), source);
    assertTrue(source.contains("Long antall"), source);
    assertTrue(!Files.exists(outputDir.resolve("gen/ngu/enheter/Lengde.java")), "builtin must not be generated as a class");
  }

  /** The effective unit (the type's, with the property's own $scale) is written behind the field; the prefix may be empty. */
  @Test
  void writesUnitCommentsAndSupportsEmptyPackagePrefix() throws Exception {
    var dir = Files.createTempDirectory("geoforge-dto-unit");
    Files.writeString(dir.resolve("enheter.geoforge.json"), """
        {"elementType":"package","name":["ngu","enheter"],"tags":[],"types":[
          {"elementType":"builtinType","name":["ngu","enheter","Trykk"],"tags":[],
           "params":[{"name":"base","value":"Real"},{"name":"unit","value":"Pa"},{"name":"scale","value":"k"}]}]}
        """);
    Files.writeString(dir.resolve("modell.geoforge.json"), """
        {"elementType":"model","name":["ngu","modell"],"tags":[],"types":[
          {"elementType":"layerType","name":["ngu","modell","Sondering"],"tags":[],"abstract":false,"properties":[
            {"elementType":"compositeTypeProperty","name":["poretrykk"],"tags":[],
             "type":{"qName":["ngu","enheter","Trykk"],"sourceFile":"enheter.geoforge"},
             "multiplicity":{"lower":1,"upper":1}},
            {"elementType":"compositeTypeProperty","name":["spiss"],"tags":[{"name":"scale","value":"M"}],
             "type":{"qName":["ngu","enheter","Trykk"],"sourceFile":"enheter.geoforge"},
             "multiplicity":{"lower":0,"upper":1}}]}]}
        """);

    var outputDir = Files.createTempDirectory("geoforge-dto-unit-out");
    new GeoForgeDtoGenerator("", PRIMITIVES).writeFromJson(dir.resolve("modell.geoforge.json"), outputDir);

    var source = Files.readString(outputDir.resolve("ngu/modell/Sondering.java"));
    assertTrue(source.contains("private double poretrykk; // unit: kPa"), source);
    assertTrue(source.contains("private Double spiss; // unit: MPa"), source);
    assertTrue(Files.exists(outputDir.resolve("geoforge/dto/CodeListItem.java")), "support types need a named package");
  }

  @Test
  void addsUnitCommentToRecordComponentsOnTheirOwnLine() {
    var source = """
        public record Data(
            @Schema(name = "a") Double a,
            @Schema(name = "b") double b,
            @Schema(name = "c", description = "first line\\r\\n"
                + "last line") Double c) {
        }
        """;
    var commented = GeoForgeDtoGenerator.withUnitComments(source, Map.of("a", "kPa", "b", "m", "c", "s"));
    assertTrue(commented.contains("Double a, // unit: kPa"), commented);
    assertTrue(commented.contains("double b, // unit: m"), commented);
    assertTrue(commented.contains("Double c) { // unit: s"), commented);
    var oneLine = "public record Data(@Schema(name = \"a\") Double a) {\n}\n";
    assertTrue(GeoForgeDtoGenerator.withUnitComments(oneLine, Map.of("a", "kPa")).equals(oneLine));
  }

  /** One run covers the start model and every file reached from it, including cycles and subtypes in other files. */
  @Test
  void generatesEveryFileReachedFromTheModel() throws Exception {
    var dir = Files.createTempDirectory("geoforge-dto-closure");
    Files.writeString(dir.resolve("a.geoforge.json"), """
        {"elementType":"model","name":["ngu","a"],"tags":[],"types":[
          {"elementType":"layerType","name":["ngu","a","Hoved"],"tags":[],"abstract":false,
           "superType":{"qName":["ngu","b","Basis"],"sourceFile":"b.geoforge"},"properties":[]}]}
        """);
    Files.writeString(dir.resolve("b.geoforge.json"), """
        {"elementType":"package","name":["ngu","b"],"tags":[],"types":[
          {"elementType":"layerType","name":["ngu","b","Basis"],"tags":[],"abstract":true,"properties":[
            {"elementType":"compositeTypeProperty","name":["kode"],"tags":[],"kind":"containment",
             "type":{"qName":["ngu","c","Kode"],"sourceFile":"c.geoforge"},"multiplicity":{"lower":1,"upper":1}},
            {"elementType":"compositeTypeProperty","name":["tilbake"],"tags":[],"kind":"containment",
             "type":{"qName":["ngu","a","Hoved"],"sourceFile":"a.geoforge"},"multiplicity":{"lower":0,"upper":1}}]}]}
        """);
    Files.writeString(dir.resolve("c.geoforge.json"), """
        {"elementType":"package","name":["ngu","c"],"tags":[],"types":[
          {"elementType":"codeListType","name":["ngu","c","Kode"],"tags":[],"items":[]},
          {"elementType":"dataType","name":["ngu","c","Ubrukt"],"tags":[],"abstract":false,"properties":[]}]}
        """);

    var outputDir = Files.createTempDirectory("geoforge-dto-closure-out");
    var result = new GeoForgeDtoGenerator("", PRIMITIVES).writeFromJson(dir.resolve("a.geoforge.json"), outputDir);

    assertEquals(3, result.files().size());
    assertEquals(4, result.typeCount());
    assertTrue(Files.exists(outputDir.resolve("ngu/a/Hoved.java")));
    assertTrue(Files.exists(outputDir.resolve("ngu/b/Basis.java")));
    assertTrue(Files.exists(outputDir.resolve("ngu/c/Kode.java")));
    assertTrue(Files.exists(outputDir.resolve("ngu/c/Ubrukt.java")), "all types of a reached file are generated");
    var basis = Files.readString(outputDir.resolve("ngu/b/Basis.java"));
    assertTrue(basis.contains("Hoved"), "the abstract base knows its subtype in another file: " + basis);
  }

  private static CompositeTypeProperty property(String name, String type, Multiplicity multiplicity) {
    return new CompositeTypeProperty(new ModelElementInfo(name), CompositeTypeProperty.Kind.CONTAINMENT, new TypeRef<>(type), multiplicity, null);
  }

  private static Model sampleModel() {
    var model = new GeoForge.Model(new ModelElementInfo("ngu.nadag"));

    var idType = new DataType(
        new ModelElementInfo("ngu.nadag.Identifikasjon"),
        false,
        null,
        java.util.List.of(
            new CompositeTypeProperty(
                new ModelElementInfo("id"),
                CompositeTypeProperty.Kind.CONTAINMENT,
                new TypeRef<>("geoforge.lib.String"),
                Multiplicity.EXACTLY_ONE,
                null)));

    var holeType = new CodeListType(
        new ModelElementInfo("ngu.nadag.HoleType"),
        java.util.List.of(
            new CodeListItem(new ModelElementInfo("UNKNOWN"), "0"),
            new CodeListItem(new ModelElementInfo("DRILLED"), "1")));

    var gb = new LayerType(
        new ModelElementInfo("ngu.nadag.GB"),
        false,
        null,
        java.util.List.of(
            new CompositeTypeProperty(
                new ModelElementInfo("identifikasjon"),
                CompositeTypeProperty.Kind.ID,
                new TypeRef<>("ngu.nadag.Identifikasjon"),
                Multiplicity.EXACTLY_ONE,
                null),
            new CompositeTypeProperty(
                new ModelElementInfo("holeType"),
                CompositeTypeProperty.Kind.CONTAINMENT,
                new TypeRef<>("ngu.nadag.HoleType"),
                Multiplicity.EXACTLY_ONE,
                null)));

    model.addType(idType);
    model.addType(holeType);
    model.addType(gb);
    return model;
  }
}
