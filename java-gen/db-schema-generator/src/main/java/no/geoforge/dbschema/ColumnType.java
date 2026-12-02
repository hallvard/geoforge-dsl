package no.geoforge.dbschema;

/** What a column holds, independently of the database. */
public enum ColumnType {
  TEXT,
  INTEGER,
  REAL,
  BOOLEAN,
  DATE,
  DATETIME,
  GEOMETRY
}
