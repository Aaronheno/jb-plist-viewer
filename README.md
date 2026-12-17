# Plist, Provisioning Profile & IPA Viewer

A plugin for JetBrains IDEs that opens the property lists, provisioning profiles and app archives produced by Apple's build tools as read-only views. It works in any JetBrains IDE.

- Binary property lists (`bplist00` in `.plist`, `.strings`, `.stringsdict`, `.entitlements` or `.xcprivacy` files): a tree of keys, values and types, with an XML tab showing the same data as XML plist text. Every binary type is read: dictionaries, arrays, sets, strings (ASCII and UTF-16), integers up to 128 bits, reals, dates, data, booleans and UIDs.
- XML property lists (`.plist`): the normal text editor stays as it is, and a second **Plist Tree** tab shows the parsed tree. Other plugins that handle `.plist` files keep working.
- Provisioning profiles (`.mobileprovision`, `.provisionprofile`): name, app ID, team, profile type (development, ad hoc, App Store, enterprise or Developer ID), platform, creation and expiry dates with a warning when expired or under 30 days left, entitlements, the device list with a count, and each developer certificate with its subject, expiry, SHA-1 and SHA-256 fingerprints.
- App archives (`.ipa`): bundle ID, version, build, minimum OS and device families from the app's Info.plist, the embedded provisioning profile in the same view, the frameworks with their sizes and the largest files. The archive is read from its zip directory; nothing is unpacked to disk.
- Damaged files show what could be read and where reading stopped; a truncated binary plist or archive shows why it could not be read.

## What it does not do

- It does not edit or save files.
- It does not verify the profile's signature. The profile is shown as stored, not checked.
- It does not read entitlements from an app's code signature, parse old-style text (OpenStep) property lists, or compare two files.
- Property lists larger than 32 MB and profiles larger than 16 MB are not opened. XML text is cut at 2,000,000 characters, and `.ipa` listings stop at 200,000 entries.

## Install

In the IDE: **Settings | Plugins | Marketplace**, search for "Plist, Provisioning Profile & IPA Viewer" and press Install. The plugin's page is on the [JetBrains Marketplace](https://plugins.jetbrains.com/plugin/37275-plist-provisioning-profile--ipa-viewer). To use your own build instead, build the zip (below) and use **Settings | Plugins | gear icon | Install Plugin from Disk** with the file from `build/distributions`.

## Build

Needs JDK 21.

```
./gradlew buildPlugin
```

The test fixtures are invented and are made by `tools/make_fixtures.py`. None comes from a real app or developer account.

## Licence

MIT. See [LICENSE](LICENSE).

This plugin is not made or endorsed by Apple.
