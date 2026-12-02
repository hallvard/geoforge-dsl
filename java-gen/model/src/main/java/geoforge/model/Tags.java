package geoforge.model;

import geoforge.model.GeoForge.Tag;
import java.util.List;
import java.util.Optional;

/** Looks up tagged values. */
public final class Tags {

  private Tags() {}

  /** The text of a tag; empty if there is no tag or it has no value. */
  public static Optional<String> text(List<Tag> tags, String name) {
    return tags.stream()
        .filter(tag -> tag.name().equals(name))
        .findFirst()
        .map(Tag::value);
  }

  /** Whether a tag is {@code false}: {@code -name} or {@code $name="false"}. */
  public static boolean isFalse(List<Tag> tags, String name) {
    return text(tags, name).map(value -> value.equalsIgnoreCase("false")).orElse(false);
  }
}
