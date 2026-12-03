# QuanToot Android CI

Pushes to `main` and pull requests targeting `main` run shared tests and build a debug APK on `android-verify`. Android CI skips changes limited to the website, `docs/`, `.audit/`, iOS-specific code, or GitHub workflows. Forgejo Actions retains test report artifacts for 14 days. A version tag such as `v0.6.5` on a commit in the history of `main` runs the tests and produces four signed, ABI-specific APKs on `android-release`.

## Runners

Build the runner image on each Linux x86_64 runner host. Run these commands from the repository root using `ci/android` as the build context.

```sh
docker build --platform linux/amd64 --target runner -t quantoot-android-ci:37 ci/android
docker network create quantoot-ci
```

Enable Actions in the Forgejo repository settings and create a repository-level runner. Merge the `server.connections` configuration provided by Forgejo into `runner.example.yml`, then install it as `/opt/quantoot-ci/runner.yml` with ownership `root:quantoot-runner` and mode `0640`. The supplied systemd unit starts `/opt/quantoot-ci/bin/forgejo-runner` under the `quantoot-runner` system account. The runner uses a dedicated Docker network and blocks arbitrary host volume mounts and Docker socket access from job containers.

Use a separate repository registration on each host. The example advertises the shared `android-verify` and `android-release` labels. Apply these host-specific settings:

| Host | `runner.fetch_interval` | `container.options` |
| --- | --- | --- |
| Las | `60s` | `--cpus=2 --memory=3g --memory-swap=4g --pids-limit=512 --cap-drop=NET_RAW --security-opt=no-new-privileges` |
| GCE | `5s` | `--cpus=2 --cpu-shares=512 --memory=5g --memory-swap=5g --oom-score-adj=500 --pids-limit=512 --cap-drop=NET_RAW --security-opt=no-new-privileges` |

On Las, add `android-ci:docker://quantoot-android-ci:37` for website deployments and existing tag workflows. When rebuilding Las for historical tag reruns, restore the signing container using the [v0.6.12 signing service instructions](https://git.qqs.tw/bobmaster/quantoot_next/src/tag/v0.6.12/ci/android/README.md) before enabling that label. Forgejo assigns a pending job to a matching runner as it requests work.

The workflow caches the Gradle Wrapper, downloaded dependencies, and dependency resolution metadata. The cache key changes with the Wrapper, version catalog, and repository configuration. Successful test jobs triggered by pushes to `main` write to the shared cache. Pull request and release tag jobs can read it. Runner v13.2.1 removes entries that have been unused for seven days or were created more than 30 days ago. The cache resides at `/var/lib/quantoot-ci/cache` on the VPS.

Before enabling the cache, set `cache.host` to the gateway of the `quantoot-ci` Docker network. The systemd unit restricts cache access before starting the runner. Build containers reach the cache proxy on port `49231`. The host accesses the internal cache on port `49232` over loopback. Find the gateway with the following command.

```sh
docker network inspect -f '{{range .IPAM.Config}}{{.Gateway}}{{end}}' quantoot-ci
```

Install `nftables`. On GCE, install `gce-runner.conf` at `/etc/systemd/system/quantoot-forgejo-runner.service.d/10-gce.conf` and run `systemctl daemon-reload` before installing or replacing the firewall script. The drop-in uses the runner binary at `/usr/local/bin/forgejo-runner` and enables the GCE firewall profile. That profile allows CI containers to reach the host cache proxy and Google Cloud DNS while blocking new connections to other host services and to the metadata service.

Install `cache-firewall.sh` at `/opt/quantoot-ci/cache-firewall.sh` with ownership `root:root` and mode `0755`, then start the runner.

## Release signing

Set the following repository secrets under **Settings → Actions → Secrets** using the existing QuanToot release keystore.

| Secret | Value |
| --- | --- |
| `ANDROID_KEYSTORE_BASE64` | Base64-encoded release keystore |
| `ANDROID_KEYSTORE_PASSWORD` | Keystore password |
| `ANDROID_KEY_ALIAS` | Release key alias |
| `ANDROID_KEY_PASSWORD` | Release key password |

The tagged release job decodes the keystore into the runner's temporary directory for the Gradle signing step. The step removes the keystore when it exits. The release verification script checks the original signing certificate, APK metadata and 16 KB alignment before preparing assets for upload.

## Releases

Update `versionName` and increment `versionCode` in `androidApp/build.gradle.kts`, then merge the changes. The repository owner pushes a protected version tag that matches `versionName`.

After verification, the workflow uses Forgejo's temporary job token to upload the four APKs and `SHA256SUMS.txt` to the release for that tag. The workflow publishes a new release once all five assets are uploaded. Tags with version suffixes are published as prereleases. Rerunning a tag with the same checksum manifest restores missing assets and preserves the release notes. The job fails and preserves existing assets if it finds an unrecognized asset with the same name or a different checksum manifest. Release assets remain available for download, and the Actions retention period applies to test reports.

The workflow generates release notes from Git commits. The first release uses the repository history. Later stable releases start at the previous stable tag, while prereleases also consider earlier prerelease tags. Existing manually written release notes are preserved.
