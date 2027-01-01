# App Updates

Generic app update manifest service for Cloudflare Pages Functions + Workers KV, located at `update-service/` in the DiPlay repository. One deployment serves every app; each app only owns its own keys under `apps/{appId}/{platform}/{channel}/`. The bundled Astro download site is rebuilt and deployed by the release workflow after each publish.

## Layout

```
functions/api/v1/apps/[appId]/[platform]/[channel]/latest.ts   read-only manifest API
functions/api/v1/apps/[appId]/feedback.ts                      unauthenticated feedback upload
functions/apps/[[path]].ts                                     KV-backed APK/checksum download route
site/                                                          Astro download site
public/404.html                                                static 404 override
dist/                                                          generated Pages output
schema/                                                        v1 manifest, response and feedback contracts
scripts/build-site.mjs                                         build site and assemble dist
scripts/publish-update.mjs                                     generic publisher
scripts/derived.mjs                                            rebuild releases-index/latest-all/latest-any read models
scripts/kv-rest.mjs                                            Cloudflare KV REST client with 20 MiB chunking for large APKs
scripts/kv-cli.mjs                                             CI helper to put/get/list KV keys
scripts/backup-github.mjs                                      copy release history from KV to GitHub Releases
scripts/prune-kv.mjs                                           delete oldest GitHub-backed releases from KV under a byte budget
scripts/apply-edge-security.mjs                                WAF rate limiting + cache rules (dry-run by default)
scripts/restore-release-snapshot.mjs                           restore a history snapshot from an existing artifact
SECURITY.md                                                    threat model, edge/app controls, rotation runbook
test/                                                          Function tests
scripts/configure-pages.mjs                                    generate ignored wrangler.json from deployment settings
```

## API

```
GET /api/v1/apps/{appId}/{platform}/{channel}/latest
GET /api/v1/apps/{appId}/{platform}/{channel}/latest?arch=arm64-v8a
GET /api/v1/apps/{appId}/{platform}/{channel}/public-latest
GET /api/v1/apps/{appId}/{platform}/{channel}/releases
GET /api/v1/install-kits/{kitId}/{channel}/latest
POST /api/v1/apps/{appId}/feedback                                 (unauthenticated)
```

The `install-kits` endpoint serves the payload for the DiPlay 装车助手 (installer) app. Its static parts — the device profile and the uninstall notice — are authored in `functions/_shared/install-kits.ts`. It is a single-app kit: DiPlay is the only app listed, and the 爱趣听 and 微信 replacement packages are no longer part of an install. The DiPlay entry is resolved at request time from the published stable release, so the installer always gets the current DiPlay build without republishing the kit. If no DiPlay release is available it returns `503 {"error":"diplay_release_unavailable"}`; an unknown `kitId` returns `404`. Public kit responses are cached for 60 seconds.

`DELETE` removes a release snapshot together with its APK and `SHA256SUMS.txt`. Deleting the current release repoints the channel at the newest remaining published release and marks it as delivered (enabled + published), so clients switch to it immediately instead of falling past it to an older release; when nothing is left, the pointer is removed and clients see no update.

A stable `latest` request without `id` is treated as the historical DiPlay versionCode 1000 client. Only a full release counts here: a release held to a whitelist (or a legacy percentage below 100%) is never offered to a client that sends no `id`. A disabled release is skipped; if no release can serve, the endpoint still returns 200 with `{"schemaVersion":1,"appId":…,"platform":…,"channel":"stable","updateAvailable":false}` so the legacy client shows its up-to-date message instead of a failed check. New clients must always send `id`. DiPlay generates a random 10-character installation ID and persists it in Android no-backup storage, independently of `ANDROID_ID` (which some head-unit ROMs duplicate). It stays stable across restarts and in-place upgrades, changes after uninstall/data clearing, and is excluded from settings exports and system backups. Existing clients switch once from the legacy Android-ID-derived or fallback ID; ID-based delivery whitelists must use the new value shown in About. If the ID cannot be persisted, the app fails the update check instead of sending an anonymous request.

A client that is not served the current release — because it misses the whitelist, falls outside a legacy percentage pool, or because that release is no longer the current version — is not left with nothing: the endpoint serves that channel's newest full release (`mode: all`, or a legacy `percentage: 100`) from `latest-all.json`, which never points at the release being delivered now. Only a channel with no such release returns 404 `update_unavailable`. Releases that were never delivered (candidates with no `published` flag) and releases marked 不下发 are excluded from that pool, while a release demoted by publishing a newer one stays eligible. Clients compare `versionCode` themselves, so an already-updated device reads the fallback as "up to date" rather than downgrading.

Public `latest`, `public-latest`, `releases` (with `?limit=`, default 100, max 500) and `install-kits` responses carry `Cache-Control: public, max-age=60, s-maxage=60` plus a weak `ETag`; per-client manifests stay `no-store`. `releases` serves the derived `releases-index.json`, and `latest` serves `latest-any.json` (which mirrors each channel's `latest-all.json` full-release pointer), so a normal request costs one bucket read; a client outside a gray pool adds one read of `latest-all.json`. All three are rebuilt by the publisher and by `promote-release.mjs`. See `SECURITY.md` for edge rate limiting, caching and deployment setup.

The app update endpoint applies the current release's scope (all, whitelist or withdrawn; legacy percentage data is still honoured) and accepts the stable client identifier as `?id=...`. This repository publishes only the stable channel, and the Android client always requests it. `public-latest`, `install-kits` and the public `releases` history all point at the newest full release, so a grey build never appears on the download page or in the installer. `releases` returns the permanent public history for that channel.

The Function reads this private metadata object:

```
apps/{appId}/{platform}/{channel}/latest.json
```

and expands stored object keys into public asset URLs. Responses use `Cache-Control: no-store`.

`versionCode` is required in every manifest and is the authoritative update value. Clients must compare the manifest `versionCode` with the installed Android `(long)versionCode`; `version` is only a display/tag value.

Download files live in the public assets bucket:

```
apps/{appId}/{platform}/{channel}/{versionName}/{file}
```

Release snapshots are kept for rollback and audit:

```
apps/{appId}/{platform}/{channel}/releases/{versionName}.json
```

Both use the manifest `versionName` (falling back to `version` when no display name is supplied), so builds that share an app version but differ in display name keep separate assets and history entries.

## User feedback

DiPlay can upload a diagnostic bundle without signing in from Settings → Diagnostics → 一键反馈 (and from the CarPlay connection-failure panel). The client builds a trimmed, redacted zip and posts multipart form-data:

```
POST /api/v1/apps/diplay/feedback
Content-Type: multipart/form-data

meta    JSON, schemaVersion=1, 32-hex feedback id, category, required description,
        optional 10-character clientId, entry, app/device/session, bundleBytes, bundleSha256
bundle  application/zip, ≤5MB
```

The server validates the request before writing anything:

| Check | Limit | Response |
| --- | --- | --- |
| request body | 6MB | `413 request_too_large` |
| bundle size | 5MB | `413 bundle_too_large` |
| description | 1–2000 non-whitespace characters when `clientId` is present; legacy clients without it may send empty descriptions | `422 invalid_meta` / `422 description_too_long` |
| client ID | optional `^[A-Za-z0-9_-]{10}$` | `422 invalid_meta` |
| feedback id | `^[0-9a-f]{32}$` | `422 invalid_meta` |
| category | `connection display audio navigation vehicle other` | `422 invalid_meta` |
| bundle SHA-256 / bytes | must match `meta` | `422 bundle_sha256_mismatch` / `bundle_size_mismatch` |
| zip entries | ≤64 entries, ≤20MB expanded, no `.`/`..`/absolute/backslash paths | `422` |
| required entries | `feedback.json`, `report.txt` (UTF-8 text), `manifest.json` | `422 missing_*` |
| `feedback.json` identity | id, category and app version agree with `meta` | `422 bundle_meta_mismatch` |
| per-IP rate limit | 5 per hour, 20 per day | `429 rate_limited` + `Retry-After` |

Only `feedback.json`, `report.txt` and `manifest.json` are decompressed; logs are never expanded on the server. A valid upload returns `201 {"ok":true,"id":"…","receivedAt":…}`. Re-posting the same feedback id returns `200` with `duplicate: true` and never overwrites the archived bundle.

Feedback requires no account or contact details. Current DiPlay clients include their stable 10-character installation ID in the bundle and index so reports from the same installation can be correlated. Older clients omit this field. Phone names and IP addresses are not included in feedback metadata. The client address is only used as a hashed, short-TTL counter key in `RATE_KV`. Feedback data is private and stays in the KV namespace under the `feedback/` prefix; there is no web management page. The contract lives in `schema/feedback-v1.schema.json`.

### Storage and retention

Archives share the private `META` bucket, scoped per app:

```
feedback/{appId}/objects/{id}/bundle.zip          uploaded zip
feedback/{appId}/index/{descendingTs}-{id}.json   index + report.txt preview (≤64KB)
feedback/{appId}/by-id/{id}.json                  pointer from id to index/bundle
```

The index key embeds a descending millisecond timestamp (`9999999999999 - receivedAt`, zero-padded), so an ascending KV listing is newest first. Index objects include the received time, category, full description, app/device/session summary, bundle size and SHA-256, and the preview plus `previewTruncated`.

Retention is 90 days: Workers KV has no lifecycle rules, so remove the `feedback/` prefix with a scheduled script if you need that limit. Removing a report means deleting its zip, index and pointer keys with the KV tooling.

## Initial setup

See [自建站点配置与首次发布](../docs/CAMRY_SELF_HOSTING.md). Use Node.js 22.22+ (24 recommended). Set `PAGES_PROJECT`, `UPDATE_API_BASE`, `ASSET_BASE_URL` (optional, defaults to `UPDATE_API_BASE`) and `KV_NAMESPACE_ID` for the target account. The generated `wrangler.json` binds the single KV namespace as `META`, `RELEASE_ASSETS` and `RATE_KV`; large APKs are split into 20 MiB KV chunks and streamed back as one response.

```sh
npm ci
npm run configure:pages
npm run deploy
```

The generated `wrangler.json` contains only public configuration and resource bindings. No admin credentials are needed.

The download site is served at `/`; the manifest API stays under `/api/v1/...` on the same origin.

Use custom domains such as `upd.example.com` and `dl.example.com`. Do not use `*.pages.dev` for clients in mainland China. The APK download route is `/apps/...` on `ASSET_BASE_URL`.

The site fetches the public stable manifest at build time and bakes the version data into the HTML, so the first paint has no loading state. After hydration it refreshes it silently; a failed refresh leaves the baked data in place. A build therefore needs network access to the update API. The public homepage, download panel and history list only stable releases.

Publishing a release uploads the APK, checksums and release snapshot, then the release workflow promotes it to the stable current version. Function or site code changes also require a deployment; `npm run deploy` is the manual path.

## Publish a release

```sh
export CLOUDFLARE_ACCOUNT_ID=...
export CLOUDFLARE_API_TOKEN=...        # Pages Edit + Workers KV Storage Edit
export KV_NAMESPACE_ID=...

node scripts/publish-update.mjs \
  --app diplay \
  --platform android \
  --channel stable \
  --version 0.3.0 \
  --version-name 0.3.0_凯美瑞A导航适配版_0.1.0 \
  --version-code 99 \
  --artifact ./0.3.0_凯美瑞A导航适配版_0.1.0.apk \
  --arch universal \
  --verify-url https://upd.example.com/api/v1/apps/diplay/android/stable/latest
```

`versionName` is the full display version returned by the API and shown by download pages; it is also the object-key segment for assets and release snapshots. When omitted, `version` is used for keys and display. Non-ASCII artifact names and version names are supported and are percent-encoded in public URLs.

### GitHub Releases backup and KV pruning

Every release workflow uploads the APK, `SHA256SUMS.txt` and `release.json` (the stored snapshot) to a GitHub Release as a permanent backup: tag `v<version>` for DiPlay and `installer-v<version>` for the installer. After the upload, `scripts/prune-kv.mjs` checks the total APK bytes in KV; above 850 MiB it deletes the oldest releases below the budget. A release is deleted only after its GitHub Release has been verified (all artifact names, APK sizes, checksums file and `release.json`), and releases referenced by `latest.json` / `latest-all.json` are never deleted. Derived objects are rebuilt for every affected channel.

Run the **Back up release history to GitHub Releases** workflow to backfill older snapshots already in KV (it tries the CNB mirror URLs recorded in the snapshot when the APK is no longer in KV). `scripts/backup-github.mjs --dry-run` prints the plan. The 1 GB KV free tier is shared by all apps and has no lifecycle rules; the default 850 MiB budget leaves room for metadata and feedback.

The publisher computes SHA-256 and size, uploads the artifact and `SHA256SUMS.txt`, writes a version snapshot, then updates `latest.json` last. It does not read the previous manifest.

The client has no channel selection: every build requests the stable update endpoint.

Use `--dry-run` to print the plan without writing KV.

### CNB Release mirror (mainland China downloads)

When configured, the release workflows upload the APK to the chosen CNB repository as a Release attachment
(`tag = v{APP_VERSION}`, assets `diplay-camry-a-{APP_VERSION}.apk` and `SHA256SUMS.txt`), then
record the verified URLs in the snapshot manifest:

```json
"artifacts": [{
  "...": "...",
  "mirrors": [{
    "type": "cnb-release",
    "repo": "sziit-coding/mgulu/diplay-releases",
    "tag": "v0.7.0",
    "assetName": "diplay-camry-a-0.7.0.apk",
    "url": "https://cnb.cool/sziit-coding/mgulu/diplay-releases/-/releases/download/v0.7.0/diplay-camry-a-0.7.0.apk",
    "checksumsUrl": "https://cnb.cool/sziit-coding/mgulu/diplay-releases/-/releases/download/v0.7.0/SHA256SUMS.txt"
  }]
}]
```

`latest`, `public-latest`, `releases` and `install-kits` serve a valid mirror URL as `url` /
`checksumsUrl` and add `fallbackUrl` / `fallbackChecksumsUrl` pointing at the KV origin. Mirror
URLs are only accepted when they are plain `https://cnb.cool/.../-/releases/download/...` URLs
for the recorded repository; invalid entries are ignored and the KV origin is served instead.
Older clients keep reading `url`, so they move to the mirror without an app update.

- `ASSET_MIRROR_MODE` in `scripts/configure-pages.mjs` `vars`: `cnb-first` (default) or `origin-only`. Set
  `origin-only` and redeploy the Pages project to revert every channel to the KV origin without
  republishing manifests.
- `CNB_MIRROR_REQUIRED` repository variable: `false` (default) lets a release continue with the
  KV origin when the CNB upload fails; `true` fails the workflow before the manifest is written.
- The CNB repository must exist with a `main` branch (Release `target_commitish`).
- Each attachment upload retries up to 3 times with a 30-minute PUT timeout (`CNB_UPLOAD_ATTEMPTS` / `CNB_UPLOAD_MAX_TIME` override); after the last failure the mirror step fails and, with `CNB_MIRROR_REQUIRED=true`, the whole publish stops.
- KV deletion only removes KV keys (including every chunk of a split APK); CNB Release attachments stay until removed manually.

### Restore a release snapshot

If a snapshot was overwritten, restore it from an artifact that still exists in KV. The script copies the artifact into the versionName directory, writes `SHA256SUMS.txt`, and writes `releases/{versionName}.json`; it does not change `latest.json`:

```sh
set -a; . ./.env.deploy; set +a

node scripts/restore-release-snapshot.mjs \
  --channel stable \
  --version 0.2.21 \
  --version-name 0.2.21_凯美瑞A导航适配版_0.1.0 \
  --version-code 1000 \
  --dry-run
```

Remove `--dry-run` to write. `publishedAt` defaults to the source object's Last-Modified time; release notes can be edited in the release snapshot and promoted again.

## GitHub Actions

The DiPlay repository uses `.github/workflows/release.yml`:

- A tag push builds and verifies the signed APK, then stores it only as a short-lived GitHub Actions artifact. It does not write to KV or deploy the public site.
- Only manually running the workflow (`workflow_dispatch`) uploads the APK and updates the release platform, always for the stable channel.
- The workflow builds `:mobile:assembleRelease`, verifies the APK version matches the tag, rejects a `versionCode` that is not greater than the currently published one, uploads to KV and checks the public endpoint.
- It then installs `update-service` dependencies, rebuilds the Astro site with the newly published manifests baked in, and deploys the Pages project. A site deploy failure fails the workflow after the KV release is already live.

After uploading and verifying the snapshot, the workflow runs `scripts/promote-release.mjs` to make it the stable current version. There is no management page and no candidate approval step. To roll back, run the same script with an older release key.

### Deploy only the site

Run the **Deploy DiPlay update site** workflow (`.github/workflows/deploy-update-site.yml`) from the Actions tab to rebuild and deploy the Cloudflare Pages project without building or publishing an APK. It runs the update-service tests and typecheck, then `npm --prefix update-service run deploy`, which uploads the static site and its Functions. It uses the `release` environment and requires `CLOUDFLARE_API_TOKEN`, `CLOUDFLARE_ACCOUNT_ID` (or legacy `R2_ACCOUNT_ID`) and `KV_NAMESPACE_ID`.

Do not use **Publish DiPlay update** for a site-only deploy: it builds and publishes a signed APK first. The legacy **Publish download site (diplay)** workflow deploys the separate GitHub Pages site and does not update this Pages project. The new workflow only appears in the Actions UI for the default branch, so merge it there before running it.

### Release management setup

The Pages Function uses the Workers KV namespace for release snapshots, delivery settings, feedback and APK chunks. There is no management page or admin API; releases are promoted by the release workflow or `scripts/promote-release.mjs`, and no admin secrets are configured.

The public `/history/` page lists every delivered release that has rolled out to everyone; a grey release joins it once its mode becomes 全量. It reads a public history API and does not depend on automatic delivery being enabled. The homepage reads `public-latest`; the app update endpoint `latest` applies the release delivery policy and accepts the client's `id` query parameter.

Repository secrets:

| Name | Purpose |
| --- | --- |
| `SIGNING_KEYSTORE_BASE64` | Shared signing keystore |
| `SIGNING_KEYSTORE_PASSWORD` | Signing keystore password |
| `SIGNING_KEY_ALIAS` | Signing key alias |
| `SIGNING_KEY_PASSWORD` | Signing key password |
| `DIPLAY_IDENTITY_PK8_BASE64` | Runtime CarPlay identity |
| `DIPLAY_CERTIFICATE_P7B_BASE64` | Runtime CarPlay certificate |
| `CLOUDFLARE_ACCOUNT_ID` | Cloudflare account (legacy `R2_ACCOUNT_ID` still accepted) |
| `CLOUDFLARE_API_TOKEN` | Cloudflare Pages deployment + KV writes (Pages Edit, Workers KV Storage Edit) |
| `BAIDU_PUSH_TOKEN` | Optional; Baidu 普通收录 API token for automatic URL push |
| `CNB_RELEASE_TOKEN` | Optional CNB access token with `repo-release:rw` for the release mirror repository |

Repository variables:

| Name | Example |
| --- | --- |
| `UPDATE_API_BASE` | `https://upd.example.com` |
| `PAGES_PROJECT` | `my-camry` |
| `KV_NAMESPACE_ID` | 32-character KV namespace ID |
| `ASSET_BASE_URL` | optional; defaults to `UPDATE_API_BASE` |
| `CNB_RELEASE_REPO` | optional mirror owner/repository |
| `CNB_MIRROR_REQUIRED` | `false` (set `true` to fail a release when the CNB upload fails) |

`UPDATE_API_BASE` is the public origin used by the verification step; the workflow appends the `/api/v1/...` path itself.

The workflow uses the `release` GitHub Environment, so secrets can be scoped there and protected with required reviewers.

### Version rule

`versionCode` is the authoritative update value. Every release for an app/channel must have a higher `versionCode` than the currently published manifest; the workflow refuses to publish otherwise.

`version` and `versionName` both use the upstream release and Camry revision, such as `0.2.23-camry-v1`. The same name identifies the APK, release snapshot and Git tag (prefixed with `v`). Use a new sequence for each release. Gradle computes the increasing Android `versionCode` as described in [Camry versioning](../docs/CAMRY.md).

Release notes can be edited in the release snapshot and promoted again.

## Adding another app

1. Choose a stable `appId` and a channel, for example `usbcheck` / `stable`.
2. Publish with the same tool or workflow under its own `appId`.
3. Point the app's update client at the same API path.

No Function changes or Pages deployment are needed. Keys are isolated by `appId/platform/channel`, so concurrent releases from different apps are safe. Serialize publishes of the same app and channel with a CI concurrency group.

### The installer app (DiPlay 装车助手)

The installer app self-updates through the same generic endpoint. It is published under `--app installer --platform android --channel stable` (universal APK):

```sh
node scripts/publish-update.mjs \
  --app installer \
  --platform android \
  --channel stable \
  --version 0.1.1 \
  --version-code 2 \
  --artifact ./installer-0.1.1.apk \
  --arch universal
```

The client checks `GET /api/v1/apps/installer/android/stable/latest?id=<ANDROID_ID>` on every home screen visit, compares the manifest `versionCode` with its own `longVersionCode`, and offers to download and install the APK. `latest` (not `public-latest`) is used so the release rollout setting applies. Promote the release with `scripts/promote-release.mjs` after uploading, same as DiPlay releases.

## Notes

- Assets and checksums are immutable per version; `latest.json` is `no-store`.
- Rollback the pointer to an older snapshot only prevents new clients from seeing the bad release. Clients that already installed a bad version need a higher version with the fix.
- The current publisher uses a single artifact per release. The manifest supports multiple artifacts; add an `arch` value per artifact when per-ABI releases are needed.
