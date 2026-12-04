# Metrolist for Arch

A personal fork of [Metrolist](https://github.com/MetrolistGroup/Metrolist) that removes the Omarchy startup check, builds a desktop package for Arch Linux and combines features that are still in development or under review upstream.

## Branches

- `base` is the latest stable upstream release plus this fork's own changes: the Omarchy fix, Arch packaging and the files in `packaging/fork/`.
- Each feature lives on its own `feat/*` branch based on upstream, so it can become an upstream pull request.
- `main` is the default branch and is generated: `base` with every branch from [`packaging/fork/branches`](packaging/fork/branches) merged in order. Do not commit to it directly.
- `remote` mirrors the upstream commit used to build the fork.

To add or drop a feature, edit `packaging/fork/branches` on `base`. Run these commands in the Lab with the JDK and Android SDK from [Development](docs/development.md):

```sh
packaging/fork/sync.sh prepare
packaging/fork/sync.sh validate
packaging/fork/sync.sh publish
```

`prepare` fetches upstream and builds on its newest stable release: the highest tag that is exactly `vX.Y.Z`, ignoring suffixed tags such as `-beta`. It prints the upstream ref and commit it used. To build from something else, pass `--upstream`, for example `prepare --upstream main` or `prepare --upstream v14.0.1`. It fails if `base` or a listed feature branch contains upstream commits that are not in the chosen commit, such as a branch rebased onto newer upstream `main` for a pull request. Rebase that branch onto the release, or build from a newer ref. `prepare` then rebases `base` onto the chosen upstream commit and merges the fetched features in order. It keeps the resulting commit in a dedicated `metrolist-fork-build` worktree next to the checkout. Set `METROLIST_SYNC_WORKTREE` to use another absolute path, and use the same path for all three commands. Resolve any fresh Git conflicts in that worktree, finish the merge or rebase, and run `prepare` again so Git rerere can reuse the resolution.

`validate` runs the Android and desktop checks there, keeping the Gradle outputs between runs. It uses the candidate tree as the build revision for these checks and reuses the last passing result when the tree is identical. `publish` updates `base`, `main` and `remote` in one push using the saved commits. If any of those remote branches moved since preparation, prepare and validate again.

## Install or update the desktop package

Run this on x86_64 Arch Linux to install the latest release, or to update to it:

```sh
curl -LsSf https://raw.githubusercontent.com/xonha/metrolist/base/packaging/fork/install.sh | sh
```

The script downloads the package and `SHA256SUMS` from the latest GitHub release and checks the package against its checksum, which verifies download integrity. It then runs `sudo pacman -U` and does nothing if that version is already installed. Arguments after `sh -s --` go to pacman, for example `| sh -s -- --noconfirm`.

Alternatively, download the `.pkg.tar.zst` file from this fork's [GitHub Releases](https://github.com/xonha/metrolist/releases), then install it with pacman.

```sh
sudo pacman -U ./metrolist-omarchy-bin-14.0.1-2-x86_64.pkg.tar.zst
```

Use the downloaded filename when installing a newer version. If `metrolist-desktop-bin` or `metrolist-git` is installed, pacman asks to replace it.

## Publish a release

Tag a `main` commit as `arch-<version>-<pkgrel>`, where `<version>` is `appVersion` from `gradle.properties`, and push the tag. Increase `<pkgrel>` for each new build of the same version. [Release fork packages](https://github.com/xonha/metrolist/actions/workflows/arch-release.yml) builds the Arch package and the Android APK and publishes both as a GitHub release. It also replaces the APK on the `nightly` release, which the Android updater follows.

The APK is signed with the key from the `KEYSTORE_PATH` (base64 keystore), `KEYSTORE_PASSWORD`, `KEY_ALIAS` and `KEY_PASSWORD` secrets. Last.fm uses the `LASTFM_API_KEY` and `LASTFM_SECRET` secrets.

## Android build

Install `Metrolist.apk` from a release. Its version carries the commit as build metadata, such as `14.0.1+abc1234`, so the in-app updater follows this fork's `nightly` release and offers each new build.

`packaging/fork/android-release.sh` builds the same kind of APK locally, signed with the build machine's Android debug key, which is also the release key. It installs over the personal build without losing data. Copy the APK to the phone or install it with `adb install -r`.

## Build from source

Install JDK 25 (Temurin) and see the [desktop build documentation](docs/desktop.md) for platform dependencies. Run these commands from the repository root:

```sh
git submodule update --init --recursive
./gradlew :desktopApp:createReleaseDistributable
```

The desktop build is written to `desktopApp/build/compose/binaries/main-release/app/Metrolist`.

## Upstream and license

Metrolist was developed by the [Metrolist team and contributors](https://github.com/MetrolistGroup/Metrolist/graphs/contributors). The Omarchy change follows [TripleU613's compatibility patch](https://github.com/omacom/omarchy-pkgs/pull/3371/files). The project is licensed under the [GNU GPL 3.0](LICENSE).

See the [upstream project](https://github.com/MetrolistGroup/Metrolist) for other platforms, feature documentation, community links, and notices about using the client with YouTube Music.
