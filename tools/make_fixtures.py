"""Writes invented test fixtures: binary and XML plists, a fake provisioning profile and a tiny fake .ipa.

Everything here is made up: team ids, device ids, names and the self-signed certificate.
Run from the project root:
  uv run --no-project --with cryptography python tools/make_fixtures.py
"""
import datetime
import io
import os
import plistlib
import zipfile

from cryptography import x509
from cryptography.hazmat.primitives import hashes, serialization
from cryptography.hazmat.primitives.asymmetric import ec
from cryptography.x509.oid import NameOID

OUT = os.path.join(os.path.dirname(__file__), "..", "src", "test", "resources", "fixtures")
os.makedirs(OUT, exist_ok=True)
UTC = datetime.timezone.utc
TEAM = "TEST000001"


def write(name, data):
    with open(os.path.join(OUT, name), "wb") as f:
        f.write(data)
    print(name, len(data), "bytes")


# Property list with every type plistlib writes; "many" pushes the object count past 255 so refs are 2 bytes.
common = {
    "name": "Demo",
    "greeting": "héllo 世界 \U0001F600",  # non-ASCII: stored as UTF-16 in the binary form
    "small": 7,
    "byte": 255,
    "short": 65535,
    "int32": 4294967295,
    "int64": 2**62,
    "negative": -42,
    "uint64": 2**64 - 1,  # binary: a 16-byte integer
    "pi": 3.25,
    "yes": True,
    "no": False,
    "when": datetime.datetime(2026, 1, 2, 3, 4, 5),
    "blob": b"\x00\x01\xfe\xff",
    "nested": {"list": [1, "two", [3.5]], "empty": {}},
    "many": list(range(1000, 1300)),
}
write("sample.plist", plistlib.dumps({**common, "ref": plistlib.UID(5)}, fmt=plistlib.FMT_BINARY, sort_keys=False))
write("sample-xml.plist", plistlib.dumps({k: common[k] for k in ("name", "greeting", "negative", "pi", "yes", "when", "blob", "nested")},
                                         fmt=plistlib.FMT_XML, sort_keys=False))

# Self-signed test certificate, standing in for a developer certificate.
key = ec.generate_private_key(ec.SECP256R1())
subject = x509.Name([
    x509.NameAttribute(NameOID.USER_ID, TEAM + "X"),
    x509.NameAttribute(NameOID.COMMON_NAME, "Test Development: Example Person (" + TEAM + ")"),
    x509.NameAttribute(NameOID.ORGANIZATIONAL_UNIT_NAME, TEAM),
    x509.NameAttribute(NameOID.ORGANIZATION_NAME, "Example Org"),
    x509.NameAttribute(NameOID.COUNTRY_NAME, "US"),
])
cert = (x509.CertificateBuilder().subject_name(subject).issuer_name(subject).public_key(key.public_key())
        .serial_number(0x1234567890ABCDEF).not_valid_before(datetime.datetime(2026, 1, 1, tzinfo=UTC))
        .not_valid_after(datetime.datetime(2027, 1, 1, tzinfo=UTC)).sign(key, hashes.SHA256()))
cert_der = cert.public_bytes(serialization.Encoding.DER)
write("test-cert.der", cert_der)

profile = {
    "AppIDName": "Demo App",
    "ApplicationIdentifierPrefix": [TEAM],
    "CreationDate": datetime.datetime(2026, 1, 1, 12, 0, 0),
    "Platform": ["iOS"],
    "IsXcodeManaged": False,
    "DeveloperCertificates": [cert_der],
    "Entitlements": {
        "application-identifier": TEAM + ".com.example.demo",
        "keychain-access-groups": [TEAM + ".*"],
        "get-task-allow": True,
        "com.apple.developer.team-identifier": TEAM,
        "aps-environment": "development",
    },
    "ExpirationDate": datetime.datetime(2027, 1, 1, 12, 0, 0),
    "Name": "Demo Development Profile",
    "ProvisionedDevices": ["00000000-0000000000000001", "00000000-0000000000000002", "0000000000000000000000000000000000000003"],
    "TeamIdentifier": [TEAM],
    "TeamName": "Example Org",
    "TimeToLive": 365,
    "UUID": "00000000-1111-2222-3333-444444444444",
    "Version": 1,
}
xml = plistlib.dumps(profile, fmt=plistlib.FMT_XML)
# Made-up envelope: a DER header with the signedData OID before the plist and filler after it, like a CMS signature.
envelope = (b"\x30\x80\x06\x09\x2a\x86\x48\x86\xf7\x0d\x01\x07\x02\xa0\x80\x30\x80\x02\x01\x01\x31\x0b\x30\x09"
            b"\x06\x05\x2b\x0e\x03\x02\x1a\x05\x00\x30\x80\x06\x09\x2a\x86\x48\x86\xf7\x0d\x01\x07\x01\xa0\x80\x24\x80\x04\x82"
            + len(xml).to_bytes(2, "big"))
profile_bytes = envelope + xml + b"\x00\x00\x00\x00" + b"\xa0\x82" + len(cert_der).to_bytes(2, "big") + cert_der + b"\x00" * 16
write("sample.mobileprovision", profile_bytes)

info = {
    "CFBundleIdentifier": "com.example.demo",
    "CFBundleName": "Demo",
    "CFBundleDisplayName": "Demo App",
    "CFBundleShortVersionString": "1.2.3",
    "CFBundleVersion": "45",
    "CFBundleExecutable": "Demo",
    "MinimumOSVersion": "16.0",
    "UIDeviceFamily": [1, 2],
    "CFBundleSupportedPlatforms": ["iPhoneOS"],
}
buf = io.BytesIO()
with zipfile.ZipFile(buf, "w", zipfile.ZIP_DEFLATED) as z:
    z.writestr("Payload/Demo.app/Info.plist", plistlib.dumps(info, fmt=plistlib.FMT_BINARY))
    z.writestr("Payload/Demo.app/embedded.mobileprovision", profile_bytes)
    z.writestr("Payload/Demo.app/Demo", bytes(range(256)) * 800)
    z.writestr("Payload/Demo.app/Assets.car", b"\x01" * 50_000)
    z.writestr("Payload/Demo.app/Frameworks/Widgets.framework/Widgets", bytes(range(256)) * 400)
    z.writestr("Payload/Demo.app/Frameworks/Widgets.framework/Info.plist", plistlib.dumps({"CFBundleIdentifier": "com.example.widgets"}))
    z.writestr("Payload/Demo.app/Frameworks/libswiftDemo.dylib", bytes(range(256)) * 120)
    z.writestr("Payload/Demo.app/_CodeSignature/CodeResources", plistlib.dumps({"files": {}}))
write("Sample.ipa", buf.getvalue())
