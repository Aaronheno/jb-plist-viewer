package io.github.aaronheno.plistviewer.core;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import java.io.ByteArrayOutputStream;
import java.math.BigInteger;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.Arrays;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import org.junit.Test;

public class BinaryPlistTest {
  static byte[] fixture(String name) throws Exception {
    return Files.readAllBytes(Path.of("src/test/resources/fixtures", name));
  }

  static byte[] h(String hex) {
    return HexFormat.of().parseHex(hex.replace(" ", ""));
  }

  /** Builds a bplist00 file from object bytes; references inside the objects must use refSize bytes. */
  static byte[] bplist(int top, int refSize, int offSize, byte[]... objects) {
    ByteArrayOutputStream out = new ByteArrayOutputStream();
    out.writeBytes("bplist00".getBytes());
    long[] offsets = new long[objects.length];
    for (int i = 0; i < objects.length; i++) {
      offsets[i] = out.size();
      out.writeBytes(objects[i]);
    }
    long table = out.size();
    for (long o : offsets) out.writeBytes(be(o, offSize));
    out.writeBytes(new byte[6]);
    out.write(offSize);
    out.write(refSize);
    out.writeBytes(be(objects.length, 8));
    out.writeBytes(be(top, 8));
    out.writeBytes(be(table, 8));
    return out.toByteArray();
  }

  static byte[] be(long v, int n) {
    byte[] b = new byte[n];
    for (int i = n - 1; i >= 0; i--, v >>>= 8) b[i] = (byte) v;
    return b;
  }

  static List<?> list(Plist.Result r) {
    return (List<?>) r.root();
  }

  @Test
  public void decodesEveryTypePythonWrites() throws Exception {
    Plist.Result r = BinaryPlist.parse(fixture("sample.plist"));
    assertNull(r.problem());
    Map<?, ?> m = (Map<?, ?>) r.root();
    assertEquals("Demo", m.get("name"));
    assertEquals("héllo 世界 😀", m.get("greeting"));
    assertEquals(7L, m.get("small"));
    assertEquals(255L, m.get("byte"));
    assertEquals(65535L, m.get("short"));
    assertEquals(4294967295L, m.get("int32"));
    assertEquals(1L << 62, m.get("int64"));
    assertEquals(-42L, m.get("negative"));
    assertEquals(BigInteger.TWO.pow(64).subtract(BigInteger.ONE), m.get("uint64"));
    assertEquals(3.25, m.get("pi"));
    assertEquals(true, m.get("yes"));
    assertEquals(false, m.get("no"));
    assertEquals(Instant.parse("2026-01-02T03:04:05Z"), m.get("when"));
    assertArrayEquals(h("0001feff"), (byte[]) m.get("blob"));
    assertEquals(List.of(1L, "two", List.of(3.5)), ((Map<?, ?>) m.get("nested")).get("list"));
    List<?> many = (List<?>) m.get("many"); // over 255 objects, so 2-byte references
    assertEquals(300, many.size());
    assertEquals(1299L, many.get(299));
    assertEquals(new Plist.Uid(5), m.get("ref"));
    assertEquals(List.of("name", "greeting"), m.keySet().stream().limit(2).toList()); // file order kept
  }

  @Test
  public void handCraftedScalarsAndSets() {
    byte[] arr = h("AF 10 0D 01 02 03 04 05 06 07 08 09 0A 0B 0C 0D");
    Plist.Result r = BinaryPlist.parse(bplist(0, 1, 1, arr,
        h("00"), // 1 null
        h("10 FF"), // 2 one-byte int: unsigned
        h("12 FF FF FF FF"), // 3 four-byte int: unsigned
        h("13 FF FF FF FF FF FF FF FF"), // 4 eight-byte int: signed
        h("14 FF FF FF FF FF FF FF FF FF FF FF FF FF FF FF FE"), // 5 sixteen-byte int, -2
        h("22 40 50 00 00"), // 6 float32 3.25
        h("33 41 C6 92 B2 E0 40 00 00"), // 7 date with a fraction
        h("61 D8 3D"), // 8 UTF-16 lone high surrogate, read leniently
        h("51 41"), // 9 ASCII "A"
        h("C2 02 03"), // 10 set
        h("81 01 00"), // 11 two-byte UID
        h("62 00 41 00 42"), // 12 UTF-16 "AB"
        h("08"))); // 13 false
    assertNull(r.problem());
    List<?> l = list(r);
    assertEquals(Plist.Null.NULL, l.get(0));
    assertEquals(255L, l.get(1));
    assertEquals(4294967295L, l.get(2));
    assertEquals(-1L, l.get(3));
    assertEquals(-2L, l.get(4));
    assertEquals(3.25, l.get(5));
    assertEquals(Instant.parse("2025-01-01T12:00:00.500Z"), l.get(6));
    assertEquals(new Plist.PSet(List.of(255L, 4294967295L)), l.get(9));
    assertEquals(new Plist.Uid(256), l.get(10));
    assertEquals("AB", l.get(11));
    assertEquals(false, l.get(12));
    assertEquals("A", l.get(8));
  }

  @Test
  public void extendedCountString() {
    byte[] s = new byte[3 + 20];
    System.arraycopy(h("5F 10 14"), 0, s, 0, 3);
    Arrays.fill(s, 3, s.length, (byte) 'x');
    Plist.Result r = BinaryPlist.parse(bplist(0, 1, 1, s));
    assertNull(r.problem());
    assertEquals("x".repeat(20), r.root());
  }

  @Test
  public void eightByteOffsetsAndReferences() {
    Plist.Result r = BinaryPlist.parse(bplist(0, 8, 8, h("D1 0000000000000001 0000000000000002"), h("51 6B"), h("10 2A")));
    assertNull(r.problem());
    assertEquals(Map.of("k", 42L), r.root());
  }

  @Test
  public void nonStringAndDuplicateKeysAreKept() {
    Plist.Result r = BinaryPlist.parse(bplist(0, 1, 1, h("D3 01 02 01 03 03 03"), h("51 6B"), h("10 07"), h("09")));
    Map<?, ?> m = (Map<?, ?>) r.root();
    assertEquals(3, m.size());
    assertEquals(true, m.get("k"));
    assertEquals(true, m.get("(integer key: 7)"));
    assertTrue(m.containsKey("k (duplicate #2)"));
  }

  @Test
  public void everyTruncationIsReportedNotThrown() throws Exception {
    byte[] full = fixture("sample.plist");
    for (int n = 0; n < full.length; n++) {
      Plist.Result r = BinaryPlist.parse(Arrays.copyOf(full, n));
      assertNotNull("length " + n, r.problem());
    }
  }

  @Test
  public void corruptBytesNeverThrow() throws Exception {
    byte[] full = fixture("sample.plist");
    for (int i = 8; i < full.length; i++) {
      for (int v : new int[] {0x00, 0x7F, 0xFF, 0x4F, 0xDF}) {
        byte[] b = full.clone();
        b[i] = (byte) v;
        assertNotNull(BinaryPlist.parse(b)); // must return, whatever it decodes
      }
    }
  }

  @Test
  public void objectRunningPastTheEnd() {
    Plist.Result r = BinaryPlist.parse(bplist(0, 1, 1, h("A2 01 02"), h("10 01"), h("5F 10 C8 41 41")));
    List<?> l = list(r);
    assertEquals(1L, l.get(0));
    assertTrue(((Plist.Bad) l.get(1)).message().contains("runs past"));
    assertTrue(r.problem().contains("object #2"));
  }

  @Test
  public void hostileLengthDoesNotAllocate() {
    Plist.Result r = BinaryPlist.parse(bplist(0, 1, 1, h("4F 13 7FFFFFFFFFFFFFFF")));
    assertTrue(r.root() instanceof Plist.Bad);
    r = BinaryPlist.parse(bplist(0, 1, 1, h("AF 13 FFFFFFFFFFFFFFFF")));
    assertTrue(r.root() instanceof Plist.Bad);
  }

  @Test
  public void hugeDeclaredCountsAreNotAllocatedUpFront() {
    // 50 nested arrays, each claiming 600,000 references that overlap the bytes after it; all are open at once
    int depth = 50, n = 600_000;
    byte[][] objs = new byte[depth + 2][];
    for (int i = 0; i < depth; i++) objs[i] = new byte[] {(byte) 0xAF, 0x12, (byte) (n >> 24), (byte) (n >> 16), (byte) (n >> 8), (byte) n, (byte) (i + 1)};
    objs[depth] = h("09");
    objs[depth + 1] = new byte[n + 400];
    Arrays.fill(objs[depth + 1], (byte) depth); // every further reference is to the boolean
    byte[] file = bplist(0, 1, 4, objs);
    com.sun.management.ThreadMXBean mx = (com.sun.management.ThreadMXBean) java.lang.management.ManagementFactory.getThreadMXBean();
    long before = mx.getCurrentThreadAllocatedBytes();
    Plist.Result r = BinaryPlist.parse(file);
    long used = mx.getCurrentThreadAllocatedBytes() - before;
    assertTrue(r.values() > Plist.MAX_VALUES); // decoding ran down all 50 levels and up to the value cap
    assertTrue(used / 1_000_000 + " MB allocated", used < 40_000_000);
  }

  @Test
  public void cycleIsCaught() {
    Plist.Result r = BinaryPlist.parse(bplist(0, 1, 1, h("A1 00")));
    assertTrue(((Plist.Bad) list(r).get(0)).message().contains("contains itself"));
  }

  @Test
  public void sharedObjectsCannotExplode() {
    // object i is [i+1, i+1]: 2^40 paths through 41 objects
    byte[][] objs = new byte[41][];
    for (int i = 0; i < 40; i++) objs[i] = new byte[] {(byte) 0xA2, (byte) (i + 1), (byte) (i + 1)};
    objs[40] = h("10 01");
    long t = System.nanoTime();
    Plist.Result r = BinaryPlist.parse(bplist(0, 1, 1, objs));
    assertTrue(r.problem(), r.problem().contains("more than"));
    assertTrue((System.nanoTime() - t) / 1_000_000 < 5_000);
  }

  @Test
  public void deepNestingStops() {
    int n = Plist.MAX_DEPTH + 20;
    byte[][] objs = new byte[n + 1][];
    for (int i = 0; i < n; i++) objs[i] = new byte[] {(byte) 0xA1, (byte) (i + 1 >> 8), (byte) (i + 1)};
    objs[n] = h("09");
    Plist.Result r = BinaryPlist.parse(bplist(0, 2, 2, objs));
    assertTrue(r.problem(), r.problem().contains("nesting deeper"));
  }

  @Test
  public void badReferencesAndTrailers() {
    assertTrue(BinaryPlist.parse(bplist(0, 1, 1, h("A1 09"))).problem().contains("reference to object #9"));
    byte[] b = bplist(0, 1, 1, h("09"));
    b[b.length - 26] = 0; // offset size 0
    assertTrue(BinaryPlist.parse(b).problem().startsWith("bad trailer"));
    b = bplist(5, 1, 1, h("09"));
    assertTrue(BinaryPlist.parse(b).problem().contains("top object #5"));
    b = bplist(0, 1, 1, h("09"));
    System.arraycopy(be(Long.MAX_VALUE, 8), 0, b, b.length - 24, 8); // object count
    assertNull(BinaryPlist.parse(b).root());
    b = bplist(0, 1, 1, h("09"));
    b[8 + 1] = (byte) 0xF0; // the offset table points past the objects
    assertTrue(BinaryPlist.parse(b).problem().contains("outside the object area"));
    assertNotNull(BinaryPlist.parse("bplist00".getBytes()).problem());
    assertNotNull(Plist.parse("hello".getBytes()).problem());
  }
}
