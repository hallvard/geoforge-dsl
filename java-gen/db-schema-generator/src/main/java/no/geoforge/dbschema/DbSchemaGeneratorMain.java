package no.geoforge.dbschema;

import geoforge.model.ModelIndex;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

/**
 * Command line entry point:
 * {@code DbSchemaGeneratorMain <model.json> [--workspace <dir>] [--schema <name>] [--output <file>]}.
 * {@code --schema} is the schema of another use of the model than that of the options. Writes the
 * PostGIS DDL of the database that the model is mapped to, with the options of the
 * {@code db-options.json} files (see {@link DbSchemaGeneratorConfig}).
 */
public class DbSchemaGeneratorMain {

  public static void main(String[] args) throws IOException {
    Path modelFile = null;
    Path workspace = null;
    Path output = null;
    String schemaName = null;
    for (int i = 0; i < args.length; i++) {
      if ("--schema".equals(args[i]) && i + 1 < args.length) {
        schemaName = args[++i];
      } else if ("--workspace".equals(args[i]) && i + 1 < args.length) {
        workspace = Path.of(args[++i]);
      } else if ("--output".equals(args[i]) && i + 1 < args.length) {
        output = Path.of(args[++i]);
      } else if (modelFile == null && !args[i].startsWith("--")) {
        modelFile = Path.of(args[i]);
      } else {
        modelFile = null;
        break;
      }
    }
    if (modelFile == null) {
      System.err.println("Usage: DbSchemaGeneratorMain <model.json> [--workspace <dir>] [--schema <name>] [--output <file>]");
      System.exit(1);
    }

    var config = DbSchemaGeneratorConfig.load(modelFile, workspace);
    if (schemaName != null) {
      config = config.withSchema(schemaName);
    }
    var schema = new DbSchemaGenerator(ModelIndex.read(modelFile), config).generate();
    if (output == null) {
      output = config.destinationFile() != null
          ? config.destinationFile()
          : modelFile.toAbsolutePath().resolveSibling(
              modelFile.getFileName().toString().replaceFirst("(\\.geoforge)?\\.json$", "") + ".sql");
    }
    Files.createDirectories(output.toAbsolutePath().getParent());
    Files.writeString(output, PostgisDdlWriter.write(schema));
    schema.notes().forEach(note -> System.err.println("NOTE: " + note));
    System.out.println("Wrote " + schema.tables().size() + " tables to " + output);
  }
}
