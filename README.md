# Metrolist for Arch

A personal fork of [Metrolist](https://github.com/MetrolistGroup/Metrolist) that removes the Omarchy startup check, builds a desktop package for Arch Linux and combines features that are still in development or under review upstream.

## Branches

- `fork/base` is upstream `main` plus this fork's own changes: the Omarchy fix, Arch packaging and the files in `packaging/fork/`.
- Each feature lives on its own `feat/*` branch based on upstream `main`, so it can become an upstream pull request.
- `main` is the default branch and is generated: `fork/base` with every branch from [`packaging/fork/branches`](packaging/fork/branches) merged in order. Do not commit to it directly.
- `remote/main` mirrors upstream `main`. Pull requests within this fork target it so they show only their own changes.

To add or drop a feature, edit `packaging/fork/branches` on `fork/base`. To pick up upstream changes or new commits on feature branches, run:

```sh
packaging/fork/sync.sh          # dry run
packaging/fork/sync.sh --push   # publish fork/base and main, mirror remote/main
```

The script rebases `fork/base` onto upstream `main` and rebuilds `main`. It also points `remote/main` at upstream `main`. It stops at a conflict git cannot resolve; resolve it in the reported worktree, commit and run the script again. Git rerere records each resolution and replays it on later runs.

## Install or update the desktop package

Download the `.pkg.tar.zst` file from this fork's [GitHub Releases](https://github.com/xonha/metrolist/releases), then install it with pacman.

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
