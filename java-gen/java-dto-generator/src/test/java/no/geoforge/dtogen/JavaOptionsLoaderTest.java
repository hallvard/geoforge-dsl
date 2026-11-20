package no.geoforge.dtogen;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;

class JavaOptionsLoaderTest {

  @Test
  void mergesOptionsFromParentFoldersWithNearerFilesWinning() throws Exception {
    var root = Files.createTempDirectory("geoforge-options");
    var sub = Files.createDirectories(root.resolve("models/nadag"));
    Files.writeString(root.resolve("java-options.json"), """
        {"destinationFolder": "out", "packagePrefix": "no.ngu",
         "builtinTypeMappings": {"Real": "double", "Integer": "long"}}
        """);
    Files.writeString(sub.resolve("java-options.json"), """
        {"$schema": "x.json", "packagePrefix": "",
         "builtinTypeMappings": {"Integer": "int"}}
        """);
    var model = sub.resolve("nadag.geoforge.json");

    var options = JavaOptionsLoader.load(model, root);

    assertEquals("", options.packagePrefix(), "an explicitly empty prefix overrides");
    assertEquals("int", options.builtinTypeMappings().get("Integer"));
    assertEquals("double", options.builtinTypeMappings().get("Real"), "mappings are merged key by key");
    assertEquals(root.toAbsolutePath().normalize().resolve("out"), options.destinationFolder(),
        "a relative destination is resolved against the file that sets it");
    assertEquals(2, options.files().size());
  }

  @Test
  void onlySearchesTheModelFolderWithoutWorkspace() throws Exception {
    var root = Files.createTempDirectory("geoforge-options-nows");
    var sub = Files.createDirectories(root.resolve("sub"));
    Files.writeString(root.resolve("java-options.json"), "{\"packagePrefix\": \"parent\"}");

    var options = JavaOptionsLoader.load(sub.resolve("m.geoforge.json"), null);

    assertEquals(JavaOptionsLoader.DEFAULT_PACKAGE_PREFIX, options.packagePrefix());
    assertTrue(options.files().isEmpty());
    assertEquals(sub.toAbsolutePath().normalize().resolve(JavaOptionsLoader.DEFAULT_DESTINATION), options.destinationFolder());
  }
}
