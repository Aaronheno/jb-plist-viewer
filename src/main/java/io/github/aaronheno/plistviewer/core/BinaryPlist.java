package io.github.aaronheno.plistviewer.core;

import java.math.BigInteger;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Reads the bplist00 format: a header, objects, an offset table and a 32-byte trailer. Bounds-checks every read. */
public final class BinaryPlist {
  public static final String FORMAT = "binary property list (bplist00)";
  /** Seconds from 1970-01-01 to 2001-01-01, the epoch binary plist dates count from. */
  private static final long APPLE_EPOCH = 978_307_200L;

  private final byte[] b;
  private final int limit; // first trailer byte: objects and the offset table lie before it
  private int offsetSize;
  private int refSize;
  private long numObjects;
  private long offsetTable;
  private boolean[] onStack;
  private Object[] leaves; // decoded strings, data and numbers, shared when referenced again
  private int values;
  private String problem;

  private BinaryPlist(byte[] b) {
    this.b = b;
    this.limit = b.length - 32;
  }

  public static boolean isBinary(byte[] b) {
    return b.length >= 8 && "bplist00".equals(new String(b, 0, 8, StandardCharsets.ISO_8859_1));
  }

  public static Plist.Result parse(byte[] bytes) {
    if (!isBinary(bytes)) return new Plist.Result(null, FORMAT, 0, "missing bplist00 header");
    if (bytes.length < 8 + 32) return new Plist.Result(null, FORMAT, 0, "only " + bytes.length + " bytes: too short for the 32-byte trailer (truncated file?)");
    return new BinaryPlist(bytes).run();
  }

  private Plist.Result run() {
    int t = limit;
    offsetSize = b[t + 6] & 0xff;
    refSize = b[t + 7] & 0xff;
    numObjects = uint(t + 8, 8);
    long top = uint(t + 16, 8);
    offsetTable = uint(t + 24, 8);
    // shortcut: a truncated file loses its trailer, so nothing is shown, scan for objects from the header if users need partial reads
    String bad = null;
    if (offsetSize < 1 || offsetSize > 8 || refSize < 1 || refSize > 8) bad = "offset size " + offsetSize + " and reference size " + refSize + " must be 1 to 8";
    else if (numObjects < 1 || offsetTable < 8 || offsetTable >= t || numObjects > (t - offsetTable) / offsetSize) {
      bad = String.format("offset table at 0x%X with %d entries does not fit in the file", offsetTable, numObjects);
    } else if (top < 0 || top >= numObjects) bad = "top object #" + top + " does not exist";
    if (bad != null) return new Plist.Result(null, FORMAT, 0, "bad trailer (truncated or not a binary plist): " + bad);
    onStack = new boolean[(int) numObjects];
    leaves = new Object[(int) numObjects];
    Object root = object(top, 0);
    return new Plist.Result(root, FORMAT, values, problem);
  }

  private static final class Fail extends RuntimeException {
    Fail(String message) {
      super(message, null, false, false);
    }
  }

  private Plist.Bad bad(String message) {
    if (problem == null) problem = message;
    return new Plist.Bad(message);
  }

  private Object object(long ref, int depth) {
    if (ref < 0 || ref >= numObjects) return bad("reference to object #" + ref + ", but the file has " + numObjects + " objects");
    if (depth > Plist.MAX_DEPTH) return bad("nesting deeper than " + Plist.MAX_DEPTH + " levels");
    if (++values > Plist.MAX_VALUES) return bad(String.format("more than %,d values; the rest is not decoded", Plist.MAX_VALUES));
    int i = (int) ref;
    if (leaves[i] != null) return leaves[i];
    if (onStack[i]) return bad("object #" + ref + " contains itself");
    long off = uint(offsetTable + ref * offsetSize, offsetSize);
    if (off < 8 || off >= limit) return bad(String.format("object #%d has offset 0x%X, outside the object area", ref, off));
    onStack[i] = true;
    try {
      Object v = decode((int) off, depth);
      if (!Plist.isContainer(v)) leaves[i] = v;
      return v;
    } catch (Fail e) {
      return bad(String.format("object #%d at byte 0x%X: %s", ref, off, e.getMessage()));
    } finally {
      onStack[i] = false;
    }
  }

  private Object decode(int off, int depth) {
    int marker = b[off] & 0xff;
    int lo = marker & 0xf;
    switch (marker >> 4) {
      case 0x0 -> {
        return switch (lo) {
          case 0x0 -> Plist.Null.NULL;
          case 0x8 -> Boolean.FALSE;
          case 0x9 -> Boolean.TRUE;
          default -> throw new Fail(String.format("unknown marker 0x%02X", marker));
        };
      }
      case 0x1 -> {
        if (lo > 4) throw new Fail("integer of 2^" + lo + " bytes");
        int n = 1 << lo;
        need(off + 1, n);
        if (n < 8) return uint(off + 1, n); // 1, 2 and 4-byte integers are unsigned
        if (n == 8) return uint(off + 1, 8); // signed 64-bit
        BigInteger v = new BigInteger(Arrays.copyOfRange(b, off + 1, off + 17)); // signed 128-bit
        return v.bitLength() < 64 ? (Object) v.longValue() : v;
      }
      case 0x2 -> {
        if (lo == 2) {
          need(off + 1, 4);
          return (double) Float.intBitsToFloat((int) uint(off + 1, 4));
        }
        if (lo == 3) {
          need(off + 1, 8);
          return Double.longBitsToDouble(uint(off + 1, 8));
        }
        throw new Fail("real of 2^" + lo + " bytes");
      }
      case 0x3 -> {
        if (lo != 3) throw new Fail(String.format("unknown marker 0x%02X", marker));
        need(off + 1, 8);
        double s = Double.longBitsToDouble(uint(off + 1, 8));
        if (!Double.isFinite(s) || Math.abs(s) > 1e14) throw new Fail("date out of range (" + s + " s)");
        double whole = Math.floor(s);
        return Instant.ofEpochSecond(APPLE_EPOCH + (long) whole, Math.round((s - whole) * 1e9));
      }
      case 0x4 -> {
        int[] c = count(lo, off, 1);
        return Arrays.copyOfRange(b, c[1], c[1] + c[0]);
      }
      case 0x5 -> {
        int[] c = count(lo, off, 1);
        return new String(b, c[1], c[0], StandardCharsets.US_ASCII);
      }
      case 0x6 -> {
        int[] c = count(lo, off, 2);
        return new String(b, c[1], c[0] * 2, StandardCharsets.UTF_16BE);
      }
      case 0x8 -> {
        int n = lo + 1;
        if (n > 8) throw new Fail("UID of " + n + " bytes");
        need(off + 1, n);
        return new Plist.Uid(uint(off + 1, n));
      }
      case 0xA, 0xB, 0xC -> {
        int[] c = count(lo, off, refSize);
        List<Object> items = new ArrayList<>(); // not sized from the count: nested arrays can each claim millions of items at once
        for (int k = 0; k < c[0] && values <= Plist.MAX_VALUES; k++) items.add(object(uint(c[1] + k * refSize, refSize), depth + 1));
        return marker >> 4 == 0xA ? items : new Plist.PSet(items);
      }
      case 0xD -> {
        int[] c = count(lo, off, 2 * refSize);
        Map<String, Object> map = new LinkedHashMap<>();
        for (int k = 0; k < c[0] && values <= Plist.MAX_VALUES; k++) {
          Object key = object(uint(c[1] + k * refSize, refSize), depth + 1);
          Object value = object(uint(c[1] + (c[0] + k) * refSize, refSize), depth + 1);
          String name = key instanceof String s ? s : "(" + Plist.typeName(key) + " key: " + Plist.display(key) + ")";
          if (map.containsKey(name)) name += " (duplicate #" + k + ")";
          map.put(name, value);
        }
        return map;
      }
      default -> throw new Fail(String.format("unknown marker 0x%02X", marker));
    }
  }

  /** Item count and first content byte of a sized object; counts of 15 or more follow the marker as an integer. */
  private int[] count(int lo, int off, int unit) {
    long n = lo;
    int start = off + 1;
    if (lo == 0xF) {
      need(start, 1);
      int m = b[start] & 0xff;
      if (m >> 4 != 0x1 || (m & 0xf) > 3) throw new Fail(String.format("bad count marker 0x%02X", m));
      int len = 1 << (m & 0xf);
      need(start + 1, len);
      n = uint(start + 1, len);
      start += 1 + len;
    }
    if (n < 0 || n > (limit - start) / unit) throw new Fail("length " + n + " runs past the end of the object area");
    return new int[] {(int) n, start};
  }

  private void need(int pos, int len) {
    if (pos + len > limit) throw new Fail("truncated: needs " + len + " bytes, " + Math.max(0, limit - pos) + " left");
  }

  /** Big-endian unsigned read of 1 to 8 bytes; positions are checked against the file length. */
  private long uint(long pos, int len) {
    if (pos < 0 || pos + len > b.length) throw new Fail(String.format("read past the end of the file at 0x%X", pos));
    long v = 0;
    for (int k = 0; k < len; k++) v = (v << 8) | (b[(int) pos + k] & 0xff);
    return v;
  }
}
