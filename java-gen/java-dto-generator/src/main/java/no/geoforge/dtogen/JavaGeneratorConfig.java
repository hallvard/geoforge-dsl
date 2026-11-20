package no.geoforge.dtogen;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import java.util.Map;

/**
 * The contents of a {@code java-options.json} file, which configures Java DTO generation. Such files
 * are found in the model's folder and its parent folders (see {@link JavaOptionsLoader}) and merged.
 * Every field is optional. {@code packagePrefix} may be empty, to use the model's own package names;
 * {@code supportPackage} is where the shared support types go (default: the prefix, or
 * "geoforge.dto" if there is none).
 */
@JsonIgnoreProperties(ignoreUnknown = true)
public record JavaGeneratorConfig(
    String destinationFolder,
    String packagePrefix,
    String supportPackage,
    Map<String, String> builtinTypeMappings
) {
}
