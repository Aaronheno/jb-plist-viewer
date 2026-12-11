package io.github.aaronheno.plistviewer.core;

import static io.github.aaronheno.plistviewer.core.BinaryPlistTest.fixture;
import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import java.security.MessageDigest;
import java.time.Instant;
import java.util.Arrays;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import org.junit.Test;

public class ProfileTest {
  @Test
  public void readsTheFakeProfile() throws Exception {
    Profile p = Profile.read(fixture("sample.mobileprovision"));
    assertNull(p.problem());
    assertEquals("Demo Development Profile", p.name());
    assertEquals("Demo App", p.appIdName());
    assertEquals("TEST000001.com.example.demo", p.appId());
    assertEquals("Example Org", p.teamName());
    assertEquals("TEST000001", p.teamId());
    assertEquals("Development", p.type());
    assertEquals("iOS", p.platform());
    assertEquals(Instant.parse("2026-01-01T12:00:00Z"), p.created());
    assertEquals(Instant.parse("2027-01-01T12:00:00Z"), p.expires());
    assertEquals(3, p.devices().size());
    assertEquals(true, ((Map<?, ?>) p.entitlements()).get("get-task-allow"));
    assertEquals(1, p.certs().size());
    Profile.Cert c = p.certs().get(0);
    assertNull(c.problem());
    assertEquals("Test Development: Example Person (TEST000001)", c.commonName());
    assertTrue(c.subject(), c.subject().contains("O=Example Org"));
    assertEquals(Instant.parse("2027-01-01T00:00:00Z"), c.notAfter());
    byte[] der = fixture("test-cert.der");
    assertEquals(HexFormat.of().withUpperCase().formatHex(MessageDigest.getInstance("SHA-1").digest(der)), c.sha1());
    assertEquals(64, c.sha256().length());
    assertArrayEquals(der, (byte[]) ((List<?>) ((Map<?, ?>) p.plist().root()).get("DeveloperCertificates")).get(0));
  }

  @Test
  public void typeComesFromTheKeys() {
    Map<String, Object> dev = Map.of("ProvisionedDevices", List.of("x"));
    assertEquals("Development", Profile.type(dev, Map.of("get-task-allow", true), "iOS")[0]);
    assertEquals("Ad Hoc", Profile.type(dev, Map.of("get-task-allow", false), "iOS")[0]);
    assertEquals("Ad Hoc", Profile.type(dev, Map.of(), "iOS")[0]);
    assertEquals("Development", Profile.type(dev, Map.of("com.apple.security.get-task-allow", true), "OSX")[0]);
    assertEquals("Enterprise (in-house)", Profile.type(Map.of("ProvisionsAllDevices", true), Map.of(), "iOS")[0]);
    assertEquals("Developer ID", Profile.type(Map.of("ProvisionsAllDevices", true), Map.of(), "OSX")[0]);
    assertEquals("App Store", Profile.type(Map.of(), Map.of(), "iOS")[0]);
    assertEquals("Mac App Store", Profile.type(Map.of(), Map.of(), "OSX")[0]);
  }

  @Test
  public void expiryWarnings() {
    Instant exp = Instant.parse("2027-01-01T12:00:00Z");
    assertEquals(0, Profile.expiryLevel(exp, Instant.parse("2026-06-01T00:00:00Z")));
    assertEquals("Valid for 214 more days", Profile.expiryText(exp, Instant.parse("2026-06-01T00:00:00Z")));
    assertEquals(1, Profile.expiryLevel(exp, Instant.parse("2026-12-11T18:00:00Z")));
    assertEquals("Expires in 20 days", Profile.expiryText(exp, Instant.parse("2026-12-11T18:00:00Z")));
    assertEquals("Expires today", Profile.expiryText(exp, Instant.parse("2027-01-01T11:00:00Z")));
    assertEquals(2, Profile.expiryLevel(exp, exp));
    assertEquals("Expired today", Profile.expiryText(exp, Instant.parse("2027-01-01T13:00:00Z")));
    assertEquals("Expired 1 day ago", Profile.expiryText(exp, Instant.parse("2027-01-02T13:00:00Z")));
    assertEquals("Expired 31 days ago", Profile.expiryText(exp, Instant.parse("2027-02-01T12:00:00Z")));
  }

  @Test
  public void truncatedOrForeignInputIsReported() throws Exception {
    byte[] full = fixture("sample.mobileprovision");
    for (int n = 0; n < full.length; n += 7) assertNotNull(Profile.read(Arrays.copyOf(full, n)));
    int xmlStart = new String(full, java.nio.charset.StandardCharsets.ISO_8859_1).indexOf("<?xml");
    assertTrue(Profile.read(Arrays.copyOf(full, xmlStart + 500)).problem().contains("never ends"));
    assertTrue(Profile.read("just some text".getBytes()).problem().contains("no XML property list"));
    assertTrue(Profile.read("<?xml version=\"1.0\"?><plist><array/></plist>".getBytes()).problem().contains("not a dictionary"));
  }

  @Test
  public void badCertificateKeepsItsHashes() {
    Profile.Cert c = Profile.cert(new byte[] {1, 2, 3});
    assertNotNull(c.problem());
    assertEquals(40, c.sha1().length());
    assertNotNull(Profile.cert("text").problem());
  }
}
