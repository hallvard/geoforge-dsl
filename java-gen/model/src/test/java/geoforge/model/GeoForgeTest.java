package geoforge.model;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import geoforge.model.GeoForge.BuiltinType;
import geoforge.model.GeoForge.CodeListItem;
import geoforge.model.GeoForge.CodeListType;
import geoforge.model.GeoForge.CompositeTypeProperty;
import geoforge.model.GeoForge.DataType;
import geoforge.model.GeoForge.GeoForgeType;
import geoforge.model.GeoForge.LayerType;
import geoforge.model.GeoForge.Model;
import geoforge.model.GeoForge.ModelElementInfo;
import geoforge.model.GeoForge.Multiplicity;
import geoforge.model.GeoForge.Namespace;
import geoforge.model.GeoForge.Tag;
import geoforge.model.GeoForge.TypeRef;
import java.io.IOException;
import java.net.URI;
import java.net.URL;
import java.util.List;
import org.junit.jupiter.api.Test;

public class GeoForgeTest {
  
  private ObjectMapper objectMapper = new ObjectMapper();

  private BuiltinType stringType = new BuiltinType(new ModelElementInfo("string"));

  private BuiltinType intType = new BuiltinType(new ModelElementInfo("integer"));

  private CodeListType enumType = new CodeListType(
      new ModelElementInfo("TestEnum"),
      List.of(
          new CodeListItem(new ModelElementInfo("LITERAL1"), "LITERAL1"),
          new CodeListItem(new ModelElementInfo("LITERAL2"), "LITERAL2")
      )
  );

  private Model createSampleModel() {
    var dataType = new DataType(
        "DataType1",
        false,
        null,
        List.of(new CompositeTypeProperty(
            "name",
            null,
            new TypeRef<GeoForge.GeoForgeType>(stringType.nameString()),
            GeoForge.Multiplicity.EXACTLY_ONE,
            null
          ),
          new CompositeTypeProperty(
            "age",
            null,
            new TypeRef<GeoForgeType>(intType.nameString()),
            Multiplicity.ZERO_OR_ONE,
            null
          )
        )
    );
    var layerType = new LayerType(
        "LayerType1",
        false,
        null,
        List.of(new CompositeTypeProperty(
            "id",
            CompositeTypeProperty.Kind.ID,
            new TypeRef<GeoForge.GeoForgeType>(stringType.nameString()),
            GeoForge.Multiplicity.EXACTLY_ONE,
            null
          ), new CompositeTypeProperty(
            "data",
            null,
            new TypeRef<GeoForge.GeoForgeType>(dataType.nameString()),
            GeoForge.Multiplicity.ZERO_OR_ONE,
            null
          )
        )
    );

    var model = new Model(new ModelElementInfo("test.Model"));
    model.addType(stringType);
    model.addType(intType);
    model.addType(enumType);
    model.addType(dataType);
    model.addType(layerType);
    model.tags().add(Tag.of("tag", "value"));
    return model;
  }

  @Test
  public void testGetType() throws JsonProcessingException {
    var model = createSampleModel();
    assertSame(enumType, model.getType(enumType.nameString()));
    assertSame(enumType, model.getType(enumType.info().name()));
  }

  @Test
  public void testJsonSerialization() throws JsonProcessingException {
    var json = objectMapper
        .writerWithDefaultPrettyPrinter()
        .writeValueAsString(createSampleModel());
    assertNotNull(json);
  }
  
  @Test
  public void testJsonDeserialization() throws JsonProcessingException {
    var json = objectMapper
        .writerWithDefaultPrettyPrinter()
        .writeValueAsString(createSampleModel());
    assertNotNull(json);
    var model = objectMapper.readValue(json, Namespace.class);
    assertNotNull(model);
  }
  
  private Namespace loadJson(String source) throws IOException,JsonProcessingException {
    URL url = (source.indexOf(":") > 3) ? URI.create(source).toURL() : getClass().getResource(source);
    try (var inputStream = url.openStream()) {
      return objectMapper.readValue(inputStream, Namespace.class);
    }
  }

  @Test
  public void testJsonDeserializationFromFile() throws IOException, JsonProcessingException {
    var model = loadJson("/samples/test.geoforge.json");
    assertNotNull(model);
  }

  @Test
  public void testProvidedProperty() throws JsonProcessingException {
    var json = """
        {"elementType": "model", "name": ["a", "b"], "tags": [], "types": [
          {"elementType": "dataType", "name": ["a", "b", "D"], "tags": [], "properties": [
            {"elementType": "compositeTypeProperty", "name": ["link"], "tags": [], "provided": true,
             "type": {"qName": ["a", "b", "T"]}, "multiplicity": {"lower": 0, "upper": 1}},
            {"elementType": "compositeTypeProperty", "name": ["plain"], "tags": [],
             "type": {"qName": ["a", "b", "T"]}, "multiplicity": {"lower": 1, "upper": 1}}]}]}
        """;
    var model = objectMapper.readValue(json, Namespace.class);
    var properties = ((DataType) model.types().getFirst()).properties();
    assertTrue(properties.get(0).provided());
    assertFalse(properties.get(1).provided());
    // what is not provided is not written, so that models stay as they were
    var written = objectMapper.writeValueAsString(model);
    assertTrue(written.contains("\"provided\":true"));
    assertEquals(1, written.split("\"provided\"", -1).length - 1);
  }
}
