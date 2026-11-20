package no.geoforge.dtogen;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Finds and merges the {@code java-options.json} files that apply to a model: the ones in the
 * model's own folder and in its parent folders, up to the workspace root. Without a workspace root
 * only the model's own folder is searched.
 *
 * <p>A file closer to the model overrides one farther away: a value it sets replaces the other's,
 * except {@code builtinTypeMappings}, which are merged key by key. A relative
 * {@code destinationFolder} is resolved against the folder of the file that sets it.
 */
public final class JavaOptionsLoader {

  public static final String FILE_NAME = "java-options.json";
  public static final String DEFAULT_PACKAGE_PREFIX = "no.ngu.generated";
  public static final String DEFAULT_DESTINATION = "generated-sources";

  /** The merged options; the destination is absolute and the package prefix is never null. */
  public record Options(
      Path destinationFolder,
      String packagePrefix,
      String supportPackage,
      Map<String, String> builtinTypeMappings,
      List<Path> files
  ) {
  }

  private static final ObjectMapper OBJECT_MAPPER = new ObjectMapper();

  private JavaOptionsLoader() {
  }

  public static Options load(Path modelFile, Path workspaceRoot) {
    var modelDirectory = modelFile.toAbsolutePath().normalize().getParent();
    Path destination = null;
    String packagePrefix = null;
    String supportPackage = null;
    var mappings = new LinkedHashMap<String, String>();
    var files = new ArrayList<Path>();

    for (var directory : directoryChain(modelDirectory, workspaceRoot)) {
      var file = directory.resolve(FILE_NAME);
      if (!Files.isRegularFile(file)) {
        continue;
      }
      var config = read(file);
      files.add(file);
      if (config.destinationFolder() != null && !config.destinationFolder().isBlank()) {
        destination = directory.resolve(config.destinationFolder().trim()).normalize();
      }
      if (config.packagePrefix() != null) {
        packagePrefix = config.packagePrefix().trim();
      }
      if (config.supportPackage() != null) {
        supportPackage = config.supportPackage().trim();
      }
      if (config.builtinTypeMappings() != null) {
        mappings.putAll(config.builtinTypeMappings());
      }
    }

    return new Options(
        destination != null ? destination : modelDirectory.resolve(DEFAULT_DESTINATION),
        packagePrefix != null ? packagePrefix : DEFAULT_PACKAGE_PREFIX,
        supportPackage,
        Map.copyOf(mappings),
        List.copyOf(files));
  }

  /** The folders from `workspaceRoot` down to `modelDirectory`, outermost first; just `modelDirectory` if it isn't under the root. */
  static List<Path> directoryChain(Path modelDirectory, Path workspaceRoot) {
    if (workspaceRoot != null) {
      var root = workspaceRoot.toAbsolutePath().normalize();
      if (modelDirectory.startsWith(root)) {
        var chain = new ArrayList<Path>();
        for (var directory = modelDirectory; directory != null && directory.startsWith(root); directory = directory.getParent()) {
          chain.add(0, directory);
        }
        return chain;
      }
    }
    return List.of(modelDirectory);
  }

  private static JavaGeneratorConfig read(Path file) {
    try {
      return OBJECT_MAPPER.readValue(file.toFile(), JavaGeneratorConfig.class);
    } catch (IOException e) {
      throw new IllegalStateException("Failed to read Java generator options from " + file, e);
    }
  }
}
