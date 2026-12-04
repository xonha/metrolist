#!/bin/sh
# Install or update the Metrolist desktop package on Arch Linux.
#
#   curl -LsSf https://raw.githubusercontent.com/xonha/metrolist/base/packaging/fork/install.sh | sh
#
# Arguments after `sh -s --` are passed to pacman, for example `--noconfirm`.
set -eu

repo=xonha/metrolist
pkg=metrolist-omarchy-bin
base="https://github.com/$repo/releases/latest/download"
tmp=

die() {
  echo "error: $*" >&2
  exit 1
}

cleanup() {
  [ -z "$tmp" ] || rm -rf "$tmp"
}

fetch() {
  curl -fL --proto '=https' --tlsv1.2 --retry 3 --retry-connrefused -sS -o "$2" "$1"
}

# Everything runs from main, called on the last line, so a truncated download
# of this script piped into sh executes nothing.
main() {
  [ "$(uname -m)" = x86_64 ] || die "only x86_64 is supported"
  for tool in pacman curl sha256sum; do
    command -v "$tool" >/dev/null 2>&1 || die "$tool is required"
  done

  tmp=$(mktemp -d)
  trap cleanup EXIT
  trap 'exit 129' HUP
  trap 'exit 130' INT
  trap 'exit 143' TERM

  echo "Finding the latest Metrolist release..."
  fetch "$base/SHA256SUMS" "$tmp/SHA256SUMS"

  line=$(grep -E " \*?$pkg-[^ /]+-x86_64\.pkg\.tar\.zst\$" "$tmp/SHA256SUMS" || true)
  [ -n "$line" ] || die "no $pkg package found in the latest release"
  [ "$(printf '%s\n' "$line" | wc -l)" -eq 1 ] || die "several $pkg packages found in the latest release"

  file=${line##* }
  file=${file#\*}
  version=${file#"$pkg-"}
  version=${version%-x86_64.pkg.tar.zst}

  installed=$(pacman -Q "$pkg" 2>/dev/null | { read -r _ v _ && echo "$v"; } || true)
  if [ "$installed" = "$version" ]; then
    echo "Metrolist $version is already installed and up to date."
    exit 0
  fi

  echo "Downloading Metrolist $version..."
  fetch "$base/$file" "$tmp/$file"

  echo "Verifying checksum..."
  printf '%s\n' "$line" > "$tmp/check"
  (cd "$tmp" && sha256sum -c check >/dev/null) || die "checksum verification failed for $file"

  # stdin is the curl pipe, so pacman must read its prompts from the terminal.
  if ! (: </dev/tty) 2>/dev/null; then
    die "no terminal available for pacman prompts. Download $base/$file and run: sudo pacman -U $file"
  fi

  echo "Installing Metrolist $version..."
  if [ "$(id -u)" -eq 0 ]; then
    pacman -U "$@" "$tmp/$file" </dev/tty
  else
    command -v sudo >/dev/null 2>&1 || die "sudo is required when not running as root"
    sudo pacman -U "$@" "$tmp/$file" </dev/tty
  fi
}

main "$@"
