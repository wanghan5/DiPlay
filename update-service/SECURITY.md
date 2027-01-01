# Update-service security playbook

Scope: the Cloudflare Pages Functions + Workers KV service in this directory (`gtmc-app-updates`).
This service exposes one stable update feed for DiPlay. It has no admin console,
login endpoint or channel-selection UI; releases are published and promoted by
CI or by the KV scripts with Cloudflare credentials.

## Threat model

| Goal | Vector | Primary controls |
| --- | --- | --- |
| Overwrite a published update | writes to Workers KV | Cloudflare account controls, CI `release` environment secrets, version validation in the publish workflow |
| Cost amplification | high-frequency public API calls | `s-maxage` caching on public endpoints + edge rate limits + derived one-read models |
| Availability | L7 flood | Cloudflare DDoS protection + WAF rate limits |
| Rollout bypass | forged `?id=` probes | accepted by design (binaries are public); see “Known residual risks” |
| Asset abuse | hotlinking APKs | immutable cache headers + edge rate limiting on the asset host |
| Enumeration | walk appId/channel | low sensitivity; use unguessable appIds if needed |

## Layer 1 — Edge (one-time, needs a Cloudflare token)

```sh
# Dry run first: prints the rules that will be written.
node scripts/apply-edge-security.mjs --with-cache-rules

# Apply (rules created by the script are tagged "[update-service]"; other rules are kept).
CF_ZONE_ID=<zone_id> CLOUDFLARE_API_TOKEN=<token> \
  node scripts/apply-edge-security.mjs --apply --with-cache-rules
```

Plan notes (current zone is on the Free plan):

- Free allows **one** rate limiting rule and a **10-second** mitigation timeout, so the
  default rule set is the public-API rule (120 requests / 60s per IP+colo). Pass
  `--full-rate-rules` after upgrading to get the heavy-endpoint rule too.
- Rate limiting counts per `(ip.src, cf.colo.id)` — Cloudflare requires the colo
  characteristic, so counters are per data centre.
- Cache rules are not affected by these limits.

Token permissions: Zone → WAF → Edit and Zone → Cache Settings → Edit (permission
groups are named "WAF" and "Cache Settings"; there is no separate "Cache Rules"
entry in the token editor), plus Zone → Zone → Read. The token must be scoped to
`diplay.haomai.cc`.

Manual console steps that cannot be scripted:

1. **Bot Fight Mode** (Security → Bots): enable.
2. **WAF managed rules** (Security → WAF): enable the free managed ruleset.
3. **Alerts** (Notifications): alert on 4xx/5xx spikes for `/api/*`, on KV
   read/write anomalies, and on Workers/Functions invocation anomalies; set a
   billing threshold alert.

## Layer 2 — Application

- Public endpoint responses carry `Cache-Control: public, max-age=60, s-maxage=60`
  (public-latest, releases, install-kits) and a weak `ETag`; per-client manifests
  stay `no-store`.
- `/api/v1/apps/.../latest` validates `id` (≤64 chars, `[A-Za-z0-9_-]`) and `arch`
  (`[a-z0-9_-]{1,32}`); malformed values return 400 before any storage read.
- There are no `/admin`, `/api/v1/admin/*` or login routes. Only the public update,
  download, release-history, installer and anonymous feedback upload endpoints are deployed.

## Layer 3 — Derived read models

`releases-index.json`, `latest-all.json` and `latest-any.json` are written by:

- `scripts/publish-update.mjs` after each publish (`scripts/derived.mjs`), and
- `scripts/promote-release.mjs` when a release becomes current; the KV cleanup
  scripts rebuild the affected channels as well.

Readers use them when present and fall back to the legacy multi-read paths when
they are missing or invalid. If a derived object is ever stale, delete it; the
fallback serves correct data until the next publish or promotion rebuilds it.

## Secrets and rotation

| Secret | Where | Rotation |
| --- | --- | --- |
| `CLOUDFLARE_ACCOUNT_ID` | CI `release` environment | rotate only on account ownership change |
| `CLOUDFLARE_API_TOKEN` | CI `release` environment | yearly; Pages Edit + Workers KV Storage Edit |
| `SIGNING_KEYSTORE_*` | CI `release` environment | on compromise only (changes the APK signature) |

No admin password or session secret is needed. `.dev.vars` and `.env.deploy` stay
git-ignored.

## Verification checklist

```sh
# Public caching headers.
curl -sI https://diplay.haomai.cc/api/v1/apps/diplay/android/stable/public-latest | grep -iE 'cache-control|etag'
curl -sI https://diplay.haomai.cc/api/v1/install-kits/camry-a/stable/latest | grep -i cache-control

# Input validation.
curl -s 'https://diplay.haomai.cc/api/v1/apps/diplay/android/stable/latest?id=bad%20id'   # invalid_client_id
curl -s 'https://diplay.haomai.cc/api/v1/apps/diplay/android/stable/latest?arch=arm64,x86' # invalid_arch

# There is no management surface.
curl -s -o /dev/null -w "%{http_code}\n" https://diplay.haomai.cc/admin/          # 404
curl -s -o /dev/null -w "%{http_code}\n" https://diplay.haomai.cc/api/v1/admin/   # 404

# Derived objects live in KV; check them via a publish or promotion.

```

## Known residual risks

- **Rollout gating is not secrecy.** `whitelist` (and legacy `percentage`) rely on a
  self-reported `?id=`; an attacker who knows a pool id can ask for the grey
  build. Severity is limited because grey builds are not published anywhere
  else: the legacy no-id `latest` path only sees full releases, a client outside
  a pool is served the channel's newest full release, and `public-latest`,
  `install-kits` and the public history all point at the newest full release.
  Accepted because APKs are public artifacts. This deployment publishes only the
  stable channel and promotes every release as a full rollout.
- **Asset bandwidth** is not rate limited by these rules unless you add a rule
  for the asset host; prefer Cloudflare edge caching (already `immutable`).
- **No WAF managed rules by default** — enable them manually (Layer 1 step 2).
- **Derived objects are eventually consistent** with the latest pointer during a
  publish; both are written in the same script run and readers fall back safely.

## Incident runbook

1. **Suspected publishing compromise**: rotate `CLOUDFLARE_API_TOKEN`, review KV
   writes and released versions, then promote the known-good release with
   `scripts/promote-release.mjs`.
2. **Quota spike**: enable/raise edge rate limits, verify public endpoints serve
   cache hits, check KV read/write metrics for the offending key prefix.
3. **Rollback of a bad release**: run
   `scripts/promote-release.mjs --channel stable --release-key <previous>`.
   If the snapshot is missing, run `scripts/restore-release-snapshot.mjs` first,
   then promote it; derived objects are rebuilt by the promotion.
