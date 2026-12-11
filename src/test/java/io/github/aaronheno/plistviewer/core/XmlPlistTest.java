package io.github.aaronheno.plistviewer.core;

import static io.github.aaronheno.plistviewer.core.BinaryPlistTest.fixture;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import org.junit.Test;

public class XmlPlistTest {
  private static Plist.Result xml(String s) {
    return Plist.parse(s.getBytes(StandardCharsets.UTF_8));
  }

  private static String plist(String body) {
    return "<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n<plist version=\"1.0\">" + body + "</plist>";
  }

  @Test
  public void readsPythonFixtureWithoutFetchingTheDtd() throws Exception {
    Plist.Result r = Plist.parse(fixture("sample-xml.plist")); // has Apple's DOCTYPE with a URL; nothing is fetched
    assertNull(r.problem());
    assertEquals(XmlPlist.FORMAT, r.format());
    Map<?, ?> m = (Map<?, ?>) r.root();
    assertEquals("héllo 世界 😀", m.get("greeting"));
    assertEquals(-42L, m.get("negative"));
    assertEquals(3.25, m.get("pi"));
    assertEquals(Instant.parse("2026-01-02T03:04:05Z"), m.get("when"));
    assertEquals(4, ((byte[]) m.get("blob")).length);
    assertEquals(List.of(1L, "two", List.of(3.5)), ((Map<?, ?>) m.get("nested")).get("list"));
  }

  @Test
  public void externalEntitiesAreNotRead() throws Exception {
    Path secret = Files.createTempFile("plist-secret", ".txt");
    Files.writeString(secret, "TOP-SECRET-CONTENT");
    try {
      String doc = "<?xml version=\"1.0\"?><!DOCTYPE plist [<!ENTITY x SYSTEM \"" + secret.toUri() + "\">]>"
          + "<plist><string>&x;</string></plist>";
      Plist.Result r = xml(doc);
      assertFalse(String.valueOf(r.root()).contains("TOP-SECRET"));
      assertFalse(String.valueOf(r.problem()).contains("TOP-SECRET"));
      String param = "<?xml version=\"1.0\"?><!DOCTYPE plist [<!ENTITY % p SYSTEM \"" + secret.toUri() + "\"> %p;]><plist><true/></plist>";
      assertFalse(String.valueOf(xml(param).root()).contains("TOP-SECRET"));
    } finally {
      Files.delete(secret);
    }
  }

  @Test
  public void entityExpansionIsCapped() {
    StringBuilder dtd = new StringBuilder("<!DOCTYPE plist [<!ENTITY a0 \"lollollollollol\">");
    for (int i = 1; i < 10; i++) dtd.append("<!ENTITY a").append(i).append(" \"").append(("&a" + (i - 1) + ";").repeat(10)).append("\">");
    dtd.append("]>");
    Plist.Result r = xml("<?xml version=\"1.0\"?>" + dtd + "<plist><string>&a9;</string></plist>");
    assertNotNull(r.problem());
    assertNull(r.root());
  }

  @Test
  public void deepNestingIsAnErrorNotACrash() {
    Plist.Result r = xml(plist("<array>".repeat(5000) + "</array>".repeat(5000)));
    assertNotNull(r.problem());
  }

  @Test
  public void badValuesAreMarkedInPlace() {
    Plist.Result r = xml(plist("<dict><key>n</key><integer>abc</integer><key>ok</key><true/><key>dangling</key></dict>"));
    Map<?, ?> m = (Map<?, ?>) r.root();
    assertTrue(m.get("n") instanceof Plist.Bad);
    assertEquals(true, m.get("ok"));
    assertTrue(m.get("dangling") instanceof Plist.Bad);
    assertTrue(r.problem().contains("<integer>"));
    assertTrue(xml(plist("<dict><string>x</string><true/></dict>")).problem().contains("where a <key> belongs"));
    assertTrue(xml("<?xml version=\"1.0\"?><nope/>").problem().contains("not <plist>"));
    assertTrue(xml(plist("<array><string>unclosed</array>")).problem().startsWith("XML error at line"));
    assertEquals(new java.math.BigInteger("18446744073709551615"), xml(plist("<integer>18446744073709551615</integer>")).root());
    assertEquals(255L, xml(plist("<integer>0xff</integer>")).root());
  }

  @Test
  @SuppressWarnings("unchecked")
  public void writtenXmlReadsBackTheSame() throws Exception {
    Map<String, Object> bin = new java.util.LinkedHashMap<>((Map<String, Object>) Plist.parse(fixture("sample.plist")).root());
    assertTrue(XmlPlist.write(bin, 1_000_000).contains("<dict><key>CF$UID</key><integer>5</integer></dict>"));
    bin.remove("ref"); // a UID comes back as a CF$UID dict, so leave it out of the round trip
    String once = XmlPlist.write(bin, 1_000_000);
    assertTrue(once.contains("<integer>18446744073709551615</integer>"));
    assertTrue(once.contains("<date>2026-01-02T03:04:05Z</date>"));
    Plist.Result back = Plist.parse(once.getBytes(StandardCharsets.UTF_8));
    assertNull(back.problem());
    assertEquals(once, XmlPlist.write(back.root(), 1_000_000));
  }

  @Test
  public void writingStopsAtTheLimit() {
    String s = XmlPlist.write(List.of("a".repeat(500), "b".repeat(500)), 300);
    assertTrue(s.endsWith("<!-- cut at 300 characters -->\n"));
    assertTrue(s.length() < 400);
    assertEquals("<string>&lt;&amp;&gt;</string>", XmlPlist.write("<&>", 1000).lines().toList().get(3));
    String last = XmlPlist.write(List.of("a", "x".repeat(5000)), 300); // the oversized value is the last one
    assertTrue(last.endsWith("<!-- cut at 300 characters -->\n"));
    assertTrue(last.length() < 400);
  }

  @Test
  public void carriageReturnsSurviveTheXmlText() {
    // an editor document refuses a raw \r, and an XML parser would turn one into \n
    String s = XmlPlist.write(Map.of("k\r", "a\r\nb"), 1000);
    assertFalse(s.contains("\r"));
    assertEquals(Map.of("k\r", "a\r\nb"), Plist.parse(s.getBytes(StandardCharsets.UTF_8)).root());
    Object dangling = xml(plist("<dict><key>a&#13;b</key></dict>")).root();
    assertFalse(XmlPlist.write(dangling, 1000).contains("\r"));
  }

  @Test
  public void nanAndInfinitySpelledTheWaysPlistWritersUse() {
    assertTrue(Double.isNaN((Double) xml(plist("<real>nan</real>")).root()));
    assertEquals(Double.POSITIVE_INFINITY, xml(plist("<real>inf</real>")).root());
    assertEquals(Double.NEGATIVE_INFINITY, xml(plist("<real>-inf</real>")).root());
    assertEquals(Double.POSITIVE_INFINITY, xml(plist("<real>+infinity</real>")).root());
    assertEquals(Double.NEGATIVE_INFINITY, xml(plist("<real>-Infinity</real>")).root());
  }
}
