package no.geoforge.dtogen;

import java.nio.file.Path;

/**
 * Command line entry point: {@code GeoForgeDtoGeneratorMain <model.json> [--workspace <dir>]}.
 *
 * <p>Generates Java for the model and for every file reachable from it. Options come from the
 * {@code java-options.json} files in the model's folder and its parent folders, up to the workspace
 * directory if one is given (see {@link JavaOptionsLoader}).
 */
public class GeoForgeDtoGeneratorMain {

  public static void main(String[] args) {
    Path modelFile = null;
    Path workspace = null;
    for (int i = 0; i < args.length; i++) {
      if ("--workspace".equals(args[i]) && i + 1 < args.length) {
        workspace = Path.of(args[++i]);
      } else if (modelFile == null) {
        modelFile = Path.of(args[i]);
      } else {
        modelFile = null;
        break;
      }
    }
    if (modelFile == null) {
      System.err.println("Usage: GeoForgeDtoGeneratorMain <model.json> [--workspace <dir>]");
      System.exit(1);
    }

    var options = JavaOptionsLoader.load(modelFile, workspace);
    var generator = new GeoForgeDtoGenerator(options.packagePrefix(), options.supportPackage(), options.builtinTypeMappings());
    var result = generator.writeFromJson(modelFile, options.destinationFolder());

    System.out.println("Generated " + result.typeCount() + " types from " + result.files().size() + " model files into "
        + options.destinationFolder());
    System.out.println("Package prefix: " + (options.packagePrefix().isEmpty() ? "(none)" : options.packagePrefix()));
    System.out.println("Options: " + (options.files().isEmpty() ? "(none found, using defaults)" : options.files()));
  }
}
