---
name: release
description: Make a Watch Bridge release - decide what goes in, set the version, write the changelog, publish on GitHub, check the finished APKs and the update over the last version. Use when asked to release, to prepare or check a release, or what is unreleased. For the maintainer; publishing needs the user's explicit OK.
---

# Making a release

The steps are in docs/DEVELOPMENT.md, "Making a release". This adds the checks around them. Only the
maintainer can publish: the signing key is in the repository's `release` environment. A contributor
can prepare the version pull request.

## 1. Is it ready?

```sh
git fetch --tags && git log --oneline "$(git describe --tags --abbrev=0 origin/main)"..origin/main
gh run list --branch main --limit 3        # CI on main
gh issue list; gh pr list
```

Tell the user what is new, what of it has been tried on a real watch, and what hasn't. An untried
change can go out if a failure would be harmless and the notes say so. A change to connecting,
pairing or stored data should be tried on a real watch first (`real-device-checks` skill).

## 2. Version pull request

- `app/version.properties`: `versionCode` = major × 1000000 + minor × 1000 + patch (0.2.1 is 2001). Patch for
  fixes, minor for new features.
- `fastlane/metadata/android/en-US/changelogs/<versionCode>.txt`: at most 500 characters (check with `wc -m`).
  Write what the user notices, not what changed in the code: "Fixed: after moving tiles, the old
  order could come back."
- `docs/FEATURES.md` agrees with what has been tried.
- If the build itself changed (SDK, NDK, JDK, a build step): the F-Droid recipe too.

A small fix can carry the version change in its own pull request.

## 3. Publish

Only when the user has said yes to publishing, the version pull request is merged and CI on it passed:

```sh
gh release create v<version> --target <full commit hash on main> --title "<version>" --notes-file <notes>
gh run list --workflow release.yml --limit 1        # then: gh run watch <id> --exit-status
```

The notes are the changelog, plus thanks to people who reported or tested something. A published release can't be
taken back from those who installed it: if something is wrong, publish a new version, and never move a
tag or replace a file.

## 4. Check what people will download

In a new, empty folder:

```sh
gh release download v<version>        # two APKs, each with a .sha256
sha256sum -c *.sha256
apksigner verify --print-certs <apk>  # the same signing certificate as the release before
aapt2 dump badging <apk> | head -1    # version name and code
```

- The signing certificate must match, or nobody can update. Compare it with the previous release's APK.
- `https://github.com/nicosp/watch-bridge/releases/latest` must lead to the new version. People have it
  as a QR code.
- Then, if the user agrees, install it over the old version on their phone: `adb -s <serial> install -r`. Check
  the version, no crash, the settings kept, and the watch reconnected.

## 5. Afterwards

Answer the issues it fixes (drafts first, for the user to approve). Tell the user what is still untried.
