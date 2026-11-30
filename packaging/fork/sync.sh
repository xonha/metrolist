#!/usr/bin/env bash
# Rebuilds main: rebases fork/base onto upstream/main, then merges every branch
# listed in packaging/fork/branches. Pass --push to publish fork/base and main
# and to mirror upstream/main to remote/main.
set -euo pipefail

push=false
[[ ${1:-} == --push ]] && push=true

repo=$(git rev-parse --show-toplevel)
git -C "$repo" config rerere.enabled true
git -C "$repo" config rerere.autoUpdate true
git -C "$repo" fetch --quiet upstream main
git -C "$repo" fetch --quiet --prune origin

old_base=$(git -C "$repo" rev-parse origin/fork/base)
old_main=$(git -C "$repo" rev-parse --verify --quiet origin/main || true)
old_remote=$(git -C "$repo" rev-parse --verify --quiet origin/remote/main || true)
upstream=$(git -C "$repo" rev-parse upstream/main)

work=$(mktemp -d "${TMPDIR:-/tmp}/metrolist-fork-sync.XXXXXX")
git -C "$repo" worktree add --quiet --detach "$work" origin/fork/base

stop() {
    echo "Stopped: $1" >&2
    echo "Resolve it in $work, commit, and run this script again; git rerere replays the resolution." >&2
    exit 1
}

# Conflicts that rerere already knows are staged automatically; anything left needs a human.
finish_merge() {
    [[ -z $(git -C "$work" diff --name-only --diff-filter=U) ]] || return 1
    git -C "$work" commit --quiet --no-edit
}

if ! git -C "$work" rebase --quiet upstream/main; then
    until [[ -z $(git -C "$work" diff --name-only --diff-filter=U) ]] &&
        GIT_EDITOR=true git -C "$work" rebase --continue; do
        stop "rebasing fork/base onto upstream/main"
    done
fi
base=$(git -C "$work" rev-parse HEAD)

while read -r branch; do
    [[ -z $branch || $branch == \#* ]] && continue
    git -C "$repo" rev-parse --verify --quiet "origin/$branch" >/dev/null || stop "origin/$branch does not exist"
    if ! git -C "$work" merge --quiet --no-ff --no-edit "origin/$branch" -m "Merge $branch into main"; then
        finish_merge || stop "merging $branch"
    fi
    echo "merged $branch"
done <"$work/packaging/fork/branches"
main=$(git -C "$work" rev-parse HEAD)

rm -rf "$work"
git -C "$repo" worktree prune

echo "fork/base $base"
echo "main $main"
echo "remote/main $upstream"
if $push; then
    git -C "$repo" push --force-with-lease="refs/heads/fork/base:$old_base" origin "$base:refs/heads/fork/base"
    git -C "$repo" push --force-with-lease="refs/heads/main:$old_main" origin "$main:refs/heads/main"
    git -C "$repo" push --force-with-lease="refs/heads/remote/main:$old_remote" origin "$upstream:refs/heads/remote/main"
else
    echo "Dry run; pass --push to publish."
fi
