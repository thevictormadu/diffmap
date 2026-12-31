# Publishing DiffMap

Checked against JetBrains' [approval guidelines](https://plugins.jetbrains.com/docs/marketplace/jetbrains-marketplace-approval-guidelines.html) 1.3 and [listing advice](https://plugins.jetbrains.com/docs/marketplace/best-practices-for-listing.html) on 28 December 2026.

DiffMap is [plugin 37860](https://plugins.jetbrains.com/plugin/37860-diffmap). Version 1.0.0 was uploaded by hand. Later versions can go through GitHub.

## Publishing a version

Pushing a version tag builds, tests and verifies the plugin on GitHub, then sends that same ZIP to Marketplace, where JetBrains reviews it. Pushing to `main` only builds and tests.

**Once, by the owner:**

1. In the repository's settings, create the environment `jetbrains-marketplace`, and let only tags named `v*` use it.
2. On Marketplace, open your profile, then **My Tokens**, and create a token.
3. Save it in that environment. This asks for the token, so it does not end up in the shell history:

```bash
gh secret set JETBRAINS_MARKETPLACE_TOKEN --env jetbrains-marketplace --repo thevictormadu/diffmap
```

**For each version:**

1. Raise `pluginVersion` in `gradle.properties`, add its change notes to `plugin.xml`, and push that to `main`.
2. Rehearse it. This does everything except the upload: `gh workflow run release.yml -f tag=v1.2.0`
3. Push the tag: `git tag v1.2.0`, then `git push origin v1.2.0`

It stops before the upload if the tag and version differ, the commit is not on `main`, a test fails, the change notes are missing, or the C# part is not in the ZIP.

**Rider:** the C# part is compiled against the Rider named in `.github/workflows/build.yml`. When `riderVersion` changes, change the version and checksum there too. The first build downloads 2.8 GB. Later ones use a cache.

**Signing:** ZIPs sent this way are not signed with a key of our own.

## Ready

- [x] Name, ID (`dev.diffmap`), vendor, version 1.2.0, description and change notes, all in `plugin.xml`
- [x] MIT licence, and a notice for elkjs, both also inside the plugin
- [x] [Privacy text](../../PRIVACY.md)
- [x] Logo: SVG, 40 by 40
- [x] Pictures, 2880 by 1800: [changes](1-changes.png), [one request](2-one-request.png), [from a method](3-from-a-method.png)
- [x] [Recording](diffmap.gif), 1280 by 800 and 28 seconds. The [video](diffmap.mp4) is the same, for YouTube
- [x] Shortcuts, Ctrl+Alt+Shift+5 and 6, that no built-in keymap uses in IntelliJ IDEA 2025.3.1 and 2026.3.2 or Rider 2026.3.1
- [x] Signing reads its key from outside this repository

## Only the owner can do

1. [ ] **Look through the repository before making it public.** The whole history becomes visible, with `PLAN.md`, the notes and about 80 pictures. The author's name and email are on every commit.
2. [x] **Create the public repository** `https://github.com/thevictormadu/diffmap` and push the `main` branch. The listing links to it, and JetBrains rejects links that do not work. If the address differs, change it in `plugin.xml`, then build again.
3. [ ] **Check the name** for trademarks. Only Marketplace was searched.
4. [ ] **Sign** (optional, but without it the IDE may warn). See below.
5. [x] **Upload** the first version at [plugins.jetbrains.com](https://plugins.jetbrains.com): sign in, accept the developer agreement, create the vendor profile, and say whether you are a trader under EU law.
6. [ ] **After the upload,** add the pictures and the recording under Media, and paste the text below.

JetBrains reviews each plugin by hand, and suggests writing to them after 3 to 4 working days without news.

## What to enter

- **Licence:** MIT, `https://github.com/thevictormadu/diffmap/blob/main/LICENSE`
- **Source code:** `https://github.com/thevictormadu/diffmap`
- **Issue tracker:** `https://github.com/thevictormadu/diffmap/issues`
- **Tags:** choose the closest to code review, version control and visualisation from the list in the form
- **Getting started:**
  1. Open a project that has uncommitted changes.
  2. Press Ctrl+Alt+Shift+5 (Cmd+Option+Shift+5 on a Mac), or click DiffMap on the right side of the IDE.
  3. Choose a request under All flows, or double-click a method to open its code.
  4. To start from any method, right-click it in the editor and choose Map from This Method.

## Signing

Run these in a folder outside the repository. Keep the key and its password safe, because later versions should use the same key.

```bash
openssl genpkey -aes-256-cbc -algorithm RSA -out private_encrypted.pem -pkeyopt rsa_keygen_bits:4096
```

```bash
openssl rsa -in private_encrypted.pem -out private.pem
```

```bash
openssl req -key private.pem -new -x509 -days 365 -out chain.crt
```

`private.pem` may no longer be protected by a password, so keep it as carefully as a password. Then set `DIFFMAP_KEY_FILE` to the full path of `private.pem`, `DIFFMAP_CERTIFICATE_FILE` to that of `chain.crt` and `DIFFMAP_KEY_PASSWORD` to the password, and run `./gradlew signPlugin`. The signed ZIP is in `build/distributions`. This has not been tried with a real key.
