package io.github.aaronheno.plistviewer.core;

import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.cert.CertificateFactory;
import java.security.cert.X509Certificate;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import javax.security.auth.x500.X500Principal;

/**
 * A provisioning profile: an XML plist inside a CMS (PKCS #7) signature. The plist is sliced out of the envelope;
 * the signature is not checked.
 */
public record Profile(
    Plist.Result plist,
    String name,
    String appIdName,
    String appId,
    String teamName,
    String teamId,
    String type,
    String typeReason,
    String platform,
    String uuid,
    Instant created,
    Instant expires,
    Object entitlements,
    List<String> devices,
    List<Cert> certs,
    String problem) {

  public record Cert(String subject, String commonName, Instant notBefore, Instant notAfter, String sha1, String sha256, String problem) {}

  // shortcut: the CMS signature and its signer chain are not verified or shown, parse the SignedData if users ask for it
  public static Profile read(byte[] bytes) {
    int start = indexOf(bytes, "<?xml", 0);
    if (start < 0) start = indexOf(bytes, "<plist", 0);
    if (start < 0) return failed(null, "no XML property list found inside the file (not a provisioning profile, or damaged)");
    int end = indexOf(bytes, "</plist>", start);
    if (end < 0) return failed(null, String.format("the embedded property list starts at byte %,d but never ends (truncated file?)", start));
    byte[] xml = java.util.Arrays.copyOfRange(bytes, start, end + "</plist>".length());
    Plist.Result r = XmlPlist.parse(xml);
    if (!(r.root() instanceof Map<?, ?> d)) {
      return failed(r, "the embedded property list at byte " + start + " is not a dictionary" + (r.problem() != null ? ": " + r.problem() : ""));
    }
    Object ent = d.get("Entitlements");
    Map<?, ?> e = ent instanceof Map<?, ?> m ? m : Map.of();
    String platform = joined(d.get("Platform"));
    List<String> devices = d.get("ProvisionedDevices") instanceof List<?> l ? l.stream().map(String::valueOf).toList() : null;
    String[] type = type(d, e, platform);
    List<Cert> certs = new ArrayList<>();
    if (d.get("DeveloperCertificates") instanceof List<?> l) for (Object o : l) certs.add(cert(o));
    String appId = str(e.get("application-identifier"));
    if (appId == null) appId = str(e.get("com.apple.application-identifier"));
    return new Profile(r, str(d.get("Name")), str(d.get("AppIDName")), appId, str(d.get("TeamName")), joined(d.get("TeamIdentifier")),
        type[0], type[1], platform, str(d.get("UUID")), d.get("CreationDate") instanceof Instant t ? t : null,
        d.get("ExpirationDate") instanceof Instant t ? t : null, ent, devices, certs, r.problem());
  }

  private static Profile failed(Plist.Result r, String problem) {
    return new Profile(r, null, null, null, null, null, null, null, null, null, null, null, null, null, List.of(), problem);
  }

  /** Profile type from the keys Xcode and the developer portal write; the second element says which keys decided it. */
  static String[] type(Map<?, ?> d, Map<?, ?> ent, String platform) {
    boolean mac = platform != null && platform.contains("OSX");
    if (Boolean.TRUE.equals(d.get("ProvisionsAllDevices"))) {
      return mac ? new String[] {"Developer ID", "ProvisionsAllDevices is true on macOS"}
          : new String[] {"Enterprise (in-house)", "ProvisionsAllDevices is true"};
    }
    if (d.get("ProvisionedDevices") instanceof List<?>) {
      boolean debug = Boolean.TRUE.equals(ent.get("get-task-allow")) || Boolean.TRUE.equals(ent.get("com.apple.security.get-task-allow"));
      return debug ? new String[] {"Development", "lists devices and get-task-allow is true"}
          : new String[] {mac ? "Distribution with devices" : "Ad Hoc", "lists devices and get-task-allow is false or missing"};
    }
    return new String[] {mac ? "Mac App Store" : "App Store", "no device list and ProvisionsAllDevices is not set"};
  }

  static Cert cert(Object o) {
    if (!(o instanceof byte[] der)) return new Cert(null, null, null, null, null, null, "not a data value (" + Plist.typeName(o) + ")");
    String sha1 = hash("SHA-1", der);
    String sha256 = hash("SHA-256", der);
    try {
      X509Certificate c = (X509Certificate) CertificateFactory.getInstance("X.509").generateCertificate(new ByteArrayInputStream(der));
      String subject = c.getSubjectX500Principal().getName(X500Principal.RFC2253);
      return new Cert(subject, commonName(subject), c.getNotBefore().toInstant(), c.getNotAfter().toInstant(), sha1, sha256, null);
    } catch (Exception e) {
      return new Cert(null, null, null, null, sha1, sha256, "cannot read the certificate: " + e.getMessage());
    }
  }

  private static String commonName(String rfc2253) {
    for (String part : rfc2253.split(",(?=[A-Za-z0-9.]+=)")) if (part.startsWith("CN=")) return part.substring(3).replace("\\", "");
    return rfc2253;
  }

  private static String hash(String algorithm, byte[] b) {
    try {
      return HexFormat.of().withUpperCase().formatHex(MessageDigest.getInstance(algorithm).digest(b));
    } catch (Exception e) {
      return "?";
    }
  }

  /** Whole days from now until the instant; negative once it has passed. */
  public static long daysLeft(Instant when, Instant now) {
    return Math.floorDiv(Duration.between(now, when).toSeconds(), 86_400);
  }

  /** 2 = expired, 1 = under 30 days left, 0 = fine. */
  public static int expiryLevel(Instant when, Instant now) {
    return !when.isAfter(now) ? 2 : daysLeft(when, now) < 30 ? 1 : 0;
  }

  /** "Expired 3 days ago", "Expires in 12 days" (under 30) or "Valid for 200 more days". */
  public static String expiryText(Instant when, Instant now) {
    long days = daysLeft(when, now);
    long ago = Duration.between(when, now).toDays();
    return switch (expiryLevel(when, now)) {
      case 2 -> ago == 0 ? "Expired today" : "Expired " + ago + (ago == 1 ? " day ago" : " days ago");
      case 1 -> days == 0 ? "Expires today" : "Expires in " + days + (days == 1 ? " day" : " days");
      default -> "Valid for " + days + " more days";
    };
  }

  private static String str(Object o) {
    return o instanceof String s ? s : o == null ? null : Plist.display(o);
  }

  private static String joined(Object o) {
    if (o instanceof List<?> l) return String.join(", ", l.stream().map(Objects::toString).toList());
    return str(o);
  }

  private static int indexOf(byte[] b, String needle, int from) {
    byte[] n = needle.getBytes(StandardCharsets.US_ASCII);
    outer:
    for (int i = Math.max(0, from); i <= b.length - n.length; i++) {
      for (int k = 0; k < n.length; k++) if (b[i + k] != n[k]) continue outer;
      return i;
    }
    return -1;
  }
}
