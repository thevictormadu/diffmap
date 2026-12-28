# Publishing DiffMap

Checked against JetBrains' [approval guidelines](https://plugins.jetbrains.com/docs/marketplace/jetbrains-marketplace-approval-guidelines.html) 1.3 and [listing advice](https://plugins.jetbrains.com/docs/marketplace/best-practices-for-listing.html) on 28 December 2026.

## Ready

- [x] Name, ID (`dev.diffmap`), vendor, version 1.0.0, description and change notes, all in `plugin.xml`
- [x] MIT licence, and a notice for elkjs, both also inside the plugin
- [x] [Privacy text](../../PRIVACY.md)
- [x] Logo: SVG, 40 by 40
- [x] Pictures, 2880 by 1800: [changes](1-changes.png), [one request](2-one-request.png), [from a method](3-from-a-method.png)
- [x] [Recording](diffmap.gif), 1280 by 800 and 28 seconds. The [video](diffmap.mp4) is the same, for YouTube
- [x] Signing reads its key from outside this repository

## Only the owner can do

1. [ ] **Look through the repository before making it public.** The whole history becomes visible, with `PLAN.md`, the notes and about 80 pictures. The author's name and email are on every commit.
2. [ ] **Create the public repository** `https://github.com/thevictormadu/diffmap` and push the `main` branch. The listing links to it, and JetBrains rejects links that do not work. If the address differs, change it in `plugin.xml`, then build again.
3. [ ] **Check the name** for trademarks. Only Marketplace was searched.
4. [ ] **Decide on the shortcuts.** See below.
5. [ ] **Sign** (optional, but without it the IDE may warn). See below.
6. [ ] **Upload** at [plugins.jetbrains.com](https://plugins.jetbrains.com): sign in, accept the developer agreement, create the vendor profile, and say whether you are a trader under EU law.
7. [ ] **After the upload,** add the pictures and the recording under Media, and paste the text below.

JetBrains reviews each plugin by hand, and suggests writing to them after 3 to 4 working days without news.

## What to enter

- **Licence:** MIT, `https://github.com/thevictormadu/diffmap/blob/main/LICENSE`
- **Source code:** `https://github.com/thevictormadu/diffmap`
- **Issue tracker:** `https://github.com/thevictormadu/diffmap/issues`
- **Tags:** choose the closest to code review, version control and visualisation from the list in the form
- **Getting started:**
  1. Open a project that has uncommitted changes.
  2. Press Ctrl+Alt+Shift+G, or click DiffMap on the right side of the IDE.
  3. Choose a request under All flows, or click a method to open its code.
  4. To start from any method, right-click it in the editor and choose Map from This Method.

## Shortcuts that clash

| Ours | Also used by |
| --- | --- |
| Map from This Method, Ctrl+Alt+Shift+M | Kotlin's Extract Function to Scope, and maximising a cell in database results |
| Map Changes, Ctrl+Alt+Shift+G | Copy DDL in the database view, and Go to Related in Rider's ReSharper keymaps |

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
