package no.geoforge.jdalconfig;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import geoforge.generator.OptionFiles;
import geoforge.generator.Scope;
import java.nio.file.Path;
import java.util.Set;

/**
 * What the model and its database mapping cannot say about the service, as {@code jdal-options.json}
 * files say it:
 *
 * <ul>
 *   <li>{@code service}: the members of the configuration that are copied, with exactly one source
 *       that says where the database is but not what is in it
 *   <li>{@code include}, {@code exclude}: which types become collections and which may be used at all
 *       (see {@link Scope})
 *   <li>{@code tagPrefix}: whose tags to read ({@code oapif}); {@code <prefix>.collection} false on a
 *       type or a property gives no collection
 *   <li>{@code flatten}: true makes the members of an object properties of their own, named {@code a.b},
 *       as some servers give them, instead of an embedded object (default false)
 *   <li>{@code destinationFile}: where the configuration is written
 * </ul>
 */
public record JdalGeneratorConfig(ObjectNode service, Scope scope, String tagPrefix, boolean flatten, Path destinationFile) {

  public static final String FILE_NAME = "jdal-options.json";

  private static final Set<String> MEMBERS =
      Set.of("$schema", "service", "include", "exclude", "tagPrefix", "flatten", "destinationFile");

  public static JdalGeneratorConfig load(Path modelFile, Path workspaceRoot) {
    return of(OptionFiles.load(FILE_NAME, modelFile, workspaceRoot, "destinationFile").options());
  }

  public static JdalGeneratorConfig of(JsonNode options) {
    options.fieldNames().forEachRemaining(name -> {
      if (!MEMBERS.contains(name)) {
        throw new IllegalArgumentException(FILE_NAME + " has the unknown member '" + name + "'");
      }
    });
    return new JdalGeneratorConfig(
        options.get("service") instanceof ObjectNode service ? service : null,
        Scope.read(options),
        options.hasNonNull("tagPrefix") ? options.get("tagPrefix").asText() : "oapif",
        options.path("flatten").asBoolean(false),
        options.hasNonNull("destinationFile") ? Path.of(options.get("destinationFile").asText()) : null);
  }

  /** The same options for other types. */
  public JdalGeneratorConfig withScope(Scope scope) {
    return new JdalGeneratorConfig(service, scope, tagPrefix, flatten, destinationFile);
  }

  /** The tag that turns a collection off. */
  public String collectionTag() {
    return tagPrefix + ".collection";
  }
}
