package io.github.aaronheno.plistviewer.core;

import java.math.BigInteger;
import java.time.Instant;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;

/**
 * Property-list values as plain Java objects: dict = Map&lt;String,Object&gt; (insertion order), array = List, string =
 * String, integer = Long or BigInteger, real = Double, boolean = Boolean, date = Instant, data = byte[], plus the
 * records below for UID, set, null and values that could not be read.
 */
public final class Plist {
  private Plist() {}

  /** Deepest container nesting accepted in any format. */
  public static final int MAX_DEPTH = 512;
  /** Most values decoded from one file; binary plists can share objects, so a small file can expand a lot. */
  public static final int MAX_VALUES = 500_000;

  public record Uid(long value) {}

  public record PSet(List<Object> items) {}

  /** A value that could not be read; the message says why and where. */
  public record Bad(String message) {}

  public enum Null { NULL }

  /** Parse outcome: root may be partial (holding Bad values) or null; problem is the first failure, or null. */
  public record Result(Object root, String format, int values, String problem) {}

  /** Detects binary or XML from the bytes. */
  public static Result parse(byte[] bytes) {
    if (BinaryPlist.isBinary(bytes)) return BinaryPlist.parse(bytes);
    if (looksLikeXml(bytes)) return XmlPlist.parse(bytes);
    // shortcut: OpenStep/ASCII plists (old .strings files) are not parsed, add a parser if users open them here
    return new Result(null, "unknown", 0, "not a binary (bplist00) or XML property list");
  }

  static boolean looksLikeXml(byte[] b) {
    int i = 0;
    if (b.length >= 3 && (b[0] & 0xff) == 0xEF && (b[1] & 0xff) == 0xBB && (b[2] & 0xff) == 0xBF) i = 3;
    while (i < b.length && Character.isWhitespace(b[i])) i++;
    return i < b.length && b[i] == '<';
  }

  public static String typeName(Object v) {
    if (v instanceof Map<?, ?>) return "dict";
    if (v instanceof List<?>) return "array";
    if (v instanceof PSet) return "set";
    if (v instanceof String) return "string";
    if (v instanceof Long || v instanceof BigInteger) return "integer";
    if (v instanceof Double) return "real";
    if (v instanceof Boolean) return "boolean";
    if (v instanceof Instant) return "date";
    if (v instanceof byte[]) return "data";
    if (v instanceof Uid) return "UID";
    if (v instanceof Null) return "null";
    if (v instanceof Bad) return "error";
    return "?";
  }

  /** Children of a container as (key, value) pairs; keys are null inside arrays and sets. */
  public static List<Map.Entry<String, Object>> children(Object v) {
    if (v instanceof Map<?, ?> m) {
      return m.entrySet().stream().map(e -> Map.entry(String.valueOf(e.getKey()), e.getValue())).toList();
    }
    List<?> items = v instanceof List<?> l ? l : v instanceof PSet s ? s.items() : List.of();
    return items.stream().map(o -> (Map.Entry<String, Object>) new java.util.AbstractMap.SimpleImmutableEntry<String, Object>(null, o)).toList();
  }

  public static boolean isContainer(Object v) {
    return v instanceof Map<?, ?> || v instanceof List<?> || v instanceof PSet;
  }

  /** One-line value text for a tree row. */
  public static String display(Object v) {
    if (v instanceof Map<?, ?> m) return "{" + m.size() + (m.size() == 1 ? " key}" : " keys}");
    if (v instanceof List<?> l) return "[" + l.size() + (l.size() == 1 ? " item]" : " items]");
    if (v instanceof PSet s) return "(" + s.items().size() + " items)";
    if (v instanceof byte[] b) return dataText(b);
    if (v instanceof Uid u) return "UID " + u.value();
    if (v instanceof Bad b) return b.message();
    if (v instanceof Null) return "null";
    return String.valueOf(v);
  }

  /** Data as its size and the first 32 bytes in hex. */
  public static String dataText(byte[] b) {
    String hex = HexFormat.ofDelimiter(" ").formatHex(b, 0, Math.min(b.length, 32)) + (b.length > 32 ? " \u2026" : "");
    return b.length + " bytes" + (b.length > 0 ? ": " + hex : "");
  }

  /** Keys and strings on one line: control characters escaped, long text clipped. */
  public static String oneLine(String s) {
    if (s.length() > 300) s = s.substring(0, 300) + "\u2026";
    return s.replace("\n", "\\n").replace("\r", "\\r").replace("\t", "\\t");
  }
}
