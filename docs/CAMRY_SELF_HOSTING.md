# 为凯美瑞单应用版配置自己的下载站

车机只装 DiPlay，仍用 `com.gtmc.app.fengyunyx.b819` 替换丰云悦享。原车爱趣听、微信不在安装清单里。已有车机若安装过两个替换件，新清单不会自动恢复原厂应用。保留包名的同时，原地升级也需要沿用原签名。

`UPDATE_API_BASE` 在构建时写入车机应用。OTA 手动检查、后台检查、提示及二维码、签名异常提示和反馈共用这个地址。更换域名需要重新构建并安装客户端。若保持域名不变，只迁移后端，无需重新打包。普通静态网页无法单独提供 OTA，接口还须提供本仓库的版本查询和下载服务。

公开下载页是仓库里的 `site/`，由 **Publish download site** 工作流发布到 GitHub Pages；它只做静态页面，不承载 OTA。OTA 接口使用 Cloudflare Pages Functions 和 Workers KV，元数据、反馈、APK 存在同一命名空间中，大文件分片上传，下载时由服务端拼接。Cloudflare 根路径只跳转到 GitHub Pages，不再部署自己的下载站点。请根据实际用量核对账户额度。

## 1. 发布 GitHub Pages 页面

在 GitHub 仓库的 **Settings → Pages → Build and deployment** 中把 Source 选为 **GitHub Actions**。`site/` 是上游页面的 fork，`scripts/build_site.py` 会按当前仓库生成下载链接和版本号。推送到 `main` 或 `camry/port-0.2.23` 的站点改动会自动发布，也可以在 Actions 里手动运行 **Publish download site** 并选择分支。

页面地址通常是 `https://<owner>.github.io/DiPlay/`，本仓库为 `https://wanghan5.github.io/DiPlay/`。`main` 分支目前仍指向上游作者，确保 Pages 发布的是你的分支。

## 2. 在 Cloudflare 建立 OTA 接口

1. 在 [Cloudflare 控制台](https://dash.cloudflare.com/) 创建 [Pages Direct Upload 项目](https://developers.cloudflare.com/pages/get-started/direct-upload/)，生产分支使用 `main`。记录项目名和实际生成的 `https://….pages.dev` 地址。再把长期使用的自定义 HTTPS 域名（例如 `updates.example.com`）绑定到这个 Pages 项目并开启代理。
2. 在 **Storage & databases → KV** 创建一个命名空间，记录其 32 位十六进制 ID。接口的三个绑定 `META`、`RELEASE_ASSETS`、`RATE_KV` 都指向这一个命名空间，键前缀互不冲突。
3. 新建一个 Cloudflare API Token，权限至少包含目标账户的 **Pages Edit** 和 **Workers KV Storage Edit**；记录 Account ID。发布 APK 和元数据走 KV REST API，OTA 接口部署走 Pages Direct Upload。这个项目只上传 Functions 和根路径跳转页。
4. 下载域名：可以继续使用同一个更新域名（`ASSET_BASE_URL` 不设置时默认等于 `UPDATE_API_BASE`），也可以再绑定一个指向同一 Pages 项目的自定义域名。不要使用 `*.r2.dev`。

## 3. 在 GitHub 配置 release 环境

打开 [仓库 Environments](https://github.com/wanghan5/DiPlay/settings/environments)，选择或创建 `release`。在 Environment variables 填入下表。地址只填 HTTPS 源，不含末尾斜杠或 API 路径。

| 变量 | 用途 | 示例 |
| --- | --- | --- |
| `PAGES_PROJECT` | Pages 项目名 | `my-camry` |
| `UPDATE_API_BASE` | 网站、安装清单、更新、反馈的统一入口 | `https://updates.example.com` |
| `KV_NAMESPACE_ID` | Workers KV 命名空间 ID | 控制台的 32 位十六进制 ID |
| `ASSET_BASE_URL` | 可选，单独下载域名的 HTTPS 源；不设时同 `UPDATE_API_BASE` | `https://downloads.example.com` |

Environment secrets 按用途配置，已有值直接沿用。GitHub 不会从原仓库自动复制发布凭据。

| 用途 | Secret 名 |
| --- | --- |
| 部署 Pages 与写入 KV | `CLOUDFLARE_API_TOKEN`（Pages Edit + Workers KV Storage Edit） |
| Cloudflare 账户 | `CLOUDFLARE_ACCOUNT_ID`（旧仓库变量名 `R2_ACCOUNT_ID` 仍兼容） |
| 签名 | `SIGNING_KEYSTORE_BASE64`、`SIGNING_KEYSTORE_PASSWORD`、`SIGNING_KEY_ALIAS`、`SIGNING_KEY_PASSWORD` |
| CarPlay 身份 | 仅使用已有授权的 `DIPLAY_IDENTITY_PK8_BASE64`、`DIPLAY_CERTIFICATE_P7B_BASE64`，不回传本机。缺失时工作流会停止。身份素材会进入发布 APK，分发前需确认授权范围。 |

不再需要 `R2_ACCESS_KEY_ID`、`R2_SECRET_ACCESS_KEY`、`R2_META_BUCKET`、`R2_ASSETS_BUCKET`。仅用 KV 时也不设置 `CNB_RELEASE_REPO`、`CNB_RELEASE_TOKEN`、`CNB_MIRROR_REQUIRED`。Android 应用不集成使用统计或自动崩溃上报 SDK。Pages 部署根据环境变量生成本地忽略的 `update-service/wrangler.json`，无需提交账户配置。详见 [Pages 配置](https://developers.cloudflare.com/pages/functions/wrangler-configuration/)。

## 4. 首次发布顺序

把改动推送到自己的仓库后，在 [Actions](https://github.com/wanghan5/DiPlay/actions) 依次执行。

1. 运行 **Publish download site** 发布 GitHub Pages 页面；运行 **Deploy DiPlay OTA API** 部署 Cloudflare 接口。全新 KV 没有可供安装的版本，安装接口返回 503 属于预期。
2. **Publish DiPlay update**。使用高于现有车机版本的版本号。工作流校验包名、签名、站点、禁用的 SDK 包名和两个认证文件；上传并验证后会自动把版本设为 stable 的当前版本，不再需要管理后台。
3. 等待约 60 秒后访问 `/api/v1/install-kits/camry-a/stable/latest`，确认 `apps` 仅有 `diplay`、包名正确且下载可用。
4. 用已配置此域名的车机客户端检查更新，下载并校验签名、版本和安装结果。旧客户端更换域名时需要先安装新构建。

## 5. GitHub Releases 备份与 KV 清理

手动发布任务会向 GitHub Releases 备份以下文件，标签为 `v<版本>`。

- APK 文件（保留 manifest 里的原始文件名）
- `SHA256SUMS.txt`
- `release.json`（KV 里的发布快照，含 versionCode、原始 key 和校验值）

上传完成后会运行 `scripts/prune-kv.mjs`：统计 KV 中所有已发布 APK 的大小，**超过 850 MiB 时从最老的版本开始删**（先删 APK 分片，再删 release 快照），直到回到预算内。删除前会检查对应 GitHub Release 是否已经存在且 APK 大小、`SHA256SUMS.txt`、`release.json` 都齐全；**没备份成功的版本永远不会被删**。当前版本（`latest.json` / `latest-all.json` 指向的版本）也不会被删；每删完一个渠道会重建派生索引。

已有的历史版本可以手动补传：在 Actions 里运行 **Back up release history to GitHub Releases**（可勾选 `dry_run` 只打印计划）。它会遍历 KV 里 `stable` 和 installer 的历史快照，把 GitHub 上还没有的版本补传；如果某个旧 APK 已经不在 KV，会尝试快照里的 CNB 镜像地址。补传后同样会清理 KV。

需要恢复某个旧版本时，从对应 GitHub Release 下载 APK、`SHA256SUMS.txt` 和 `release.json`，按 `release.json` 的 `artifacts[0].key` / `checksumsKey` 用 `scripts/kv-cli.mjs put` 放回 KV，再把快照 JSON 放回 `apps/<app>/<platform>/stable/releases/<releaseKey>.json`，最后用 `scripts/promote-release.mjs --channel stable --release-key <releaseKey>` 把它设为当前版本。GitHub Releases 上的历史副本不会被自动删除。

> KV 免费计划每账号只有 1 GB，且没有生命周期规则；清理预算默认 850 MiB，留出元数据和反馈的空间。可在 `prune-kv.mjs --max-bytes` 或工作流里调整。

## 6. 本地验证

本地构建通过 `-PdiplayUpdateApiBaseUrl=https://你的域名` 或环境变量 `UPDATE_API_BASE` 设置访问地址。未配置时使用保留的无效域名，避免把请求发给第三方。可用下列命令验证调试构建，不需要认证文件。

```sh
./gradlew -PdiplaySourceOnly=true :mobile:assembleDebug
```

这个验证 APK 不含离线 CarPlay 认证资料。方向盘使用先锋系统服务，无需额外提供车机 SDK。实车验收见[方向盘](PIONEER_STEERING_WHEEL.md)和[播放保护](PIONEER_PLAYBACK_PROTECTION.md)。

本地检查更新服务可用：

```sh
cd update-service
npm ci
npm ci --prefix site
npm test
npm run typecheck
npm run build
```

KV 是一致性最终一致的存储，写入后边缘节点最多可能需要约 60 秒才能读到新版本；发布脚本和 CI 已为此加入重试。免费计划写入额度有限，避免在短时间内反复重发同一版本。
