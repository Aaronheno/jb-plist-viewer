package io.github.aaronheno.plistviewer.core;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.List;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;
import org.junit.After;
import org.junit.Test;

public class IpaTest {
  private Path tmp;

  @After
  public void cleanUp() throws IOException {
    if (tmp != null) Files.deleteIfExists(tmp);
  }

  private Path zip(Object... nameAndBytes) throws IOException {
    tmp = Files.createTempFile("ipa-test", ".ipa");
    try (ZipOutputStream z = new ZipOutputStream(Files.newOutputStream(tmp))) {
      for (int i = 0; i < nameAndBytes.length; i += 2) {
        z.putNextEntry(new ZipEntry((String) nameAndBytes[i]));
        z.write((byte[]) nameAndBytes[i + 1]);
        z.closeEntry();
      }
    }
    return tmp;
  }

  @Test
  public void readsTheFakeApp() {
    Ipa a = Ipa.read(Path.of("src/test/resources/fixtures/Sample.ipa"));
    assertEquals(List.of(), a.problems());
    assertEquals("Payload/Demo.app/", a.appDir());
    assertEquals("com.example.demo", a.bundleId());
    assertEquals("Demo App", a.name());
    assertEquals("1.2.3", a.version());
    assertEquals("45", a.build());
    assertEquals("16.0", a.minOs());
    assertEquals("iPhone, iPad", a.deviceFamilies());
    assertEquals(BinaryPlist.FORMAT, a.info().format());
    assertEquals("Demo Development Profile", a.profile().name());
    assertEquals("Widgets.framework", a.frameworks().get(0).name());
    assertTrue(a.frameworks().get(0).size() > 102_400); // binary plus its Info.plist
    assertEquals(new Ipa.Item("libswiftDemo.dylib", 30_720, -1), a.frameworks().get(1));
    assertEquals("Payload/Demo.app/Demo", a.largest().get(0).name());
    assertEquals(204_800, a.largest().get(0).size());
    assertEquals(8, a.entries());
    assertTrue(a.oddPaths().isEmpty());
  }

  @Test
  public void zipBombMemberIsNotRead() throws Exception {
    Path p = zip("Payload/X.app/Info.plist", new byte[Ipa.MAX_MEMBER_BYTES + 4096]);
    assertTrue(Files.size(p) < 100_000); // highly compressed
    Ipa a = Ipa.read(p);
    assertNull(a.info());
    assertTrue(a.problems().toString(), a.problems().get(0).contains("not read"));
  }

  @Test
  public void oddPathsAreListed() throws Exception {
    byte[] x = {1};
    Ipa a = Ipa.read(zip("../evil.txt", x, "/abs.txt", x, "Payload/a\\b.txt", x, "Payload/C:/d.txt", x, "Payload/ok..txt", x));
    assertEquals(List.of("../evil.txt", "/abs.txt", "Payload/a\\b.txt", "Payload/C:/d.txt"), a.oddPaths());
    assertTrue(a.problems().get(0).contains("not an app archive"));
  }

  @Test
  public void damagedArchivesAreReported() throws Exception {
    tmp = Files.createTempFile("ipa-test", ".ipa");
    Files.writeString(tmp, "not a zip");
    assertTrue(Ipa.read(tmp).problems().get(0).startsWith("cannot read the archive"));
    byte[] full = Files.readAllBytes(Path.of("src/test/resources/fixtures/Sample.ipa"));
    for (int n : new int[] {0, 30, full.length / 2, full.length - 10}) {
      Files.write(tmp, Arrays.copyOf(full, n));
      assertNotNull(Ipa.read(tmp).problems().get(0));
    }
  }

  @Test
  public void brokenInfoPlistIsShownAsAProblem() throws Exception {
    Ipa a = Ipa.read(zip("Payload/X.app/Info.plist", "bplist00 short".getBytes(), "Payload/X.app/X", new byte[10]));
    assertNotNull(a.info());
    assertTrue(a.problems().get(0).startsWith("Info.plist: "));
    assertNull(a.bundleId());
  }
}
