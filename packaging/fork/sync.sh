#!/usr/bin/env bash
set -euo pipefail

usage() {
    echo "Usage: $0 [prepare [--upstream <tag|branch|ref>]|validate|publish]"
    echo "prepare builds on upstream's newest stable vX.Y.Z tag unless --upstream names another ref, such as main."
}

command=${1:-prepare}
case "$command" in
    --help|-h) usage; exit 0 ;;
    --push) command=publish ;;
    prepare|validate|publish) ;;
    *) usage >&2; exit 2 ;;
esac
upstream_ref=
if [[ "$command" == prepare && "${2:-}" == --upstream ]]; then
    upstream_ref=${3:-}
    [[ -n "$upstream_ref" ]] || { usage >&2; exit 2; }
    shift 2
fi
if (( $# > 1 )); then usage >&2; exit 2; fi

fail() {
    echo "$*" >&2
    exit 1
}

repo=$(git rev-parse --show-toplevel)
common=$(git rev-parse --path-format=absolute --git-common-dir)
work=${METROLIST_SYNC_WORKTREE:-$(dirname "$repo")/metrolist-fork-build}
[[ "$work" = /* ]] || fail 'METROLIST_SYNC_WORKTREE must be an absolute path.'
exec 9>"$common/fork-sync.lock"
flock -n 9 || fail 'Another fork sync is running.'

if [[ "$command" == prepare ]]; then
    git fetch --quiet --tags upstream
    git fetch --quiet --prune origin
fi

if [[ ! -e "$work" && "$command" == prepare ]]; then
    git worktree add --quiet --detach "$work" origin/base
    touch "$(git -C "$work" rev-parse --absolute-git-dir)/fork-sync-worktree"
fi
[[ -d "$work" ]] || fail "No sync worktree at $work. Run prepare first."
[[ "$(git -C "$work" rev-parse --path-format=absolute --git-common-dir)" == "$common" ]] ||
    fail "The worktree at $work belongs to another repository."
metadata=$(git -C "$work" rev-parse --absolute-git-dir)
[[ -f "$metadata/fork-sync-worktree" ]] || fail "$work is not a fork sync worktree."
state="$metadata/fork-sync-candidate"
validated="$metadata/fork-sync-validated-tree"
cd "$work"

if git symbolic-ref --quiet HEAD >/dev/null || [[ -d "$metadata/rebase-merge" || -d "$metadata/rebase-apply" || -e "$metadata/MERGE_HEAD" ]] ||
    [[ -n "$(git status --porcelain --untracked-files=normal)" ]]; then
    fail "Finish any merge or rebase and leave $work clean and detached before continuing."
fi

if [[ "$command" == prepare ]]; then
    git config rerere.enabled true
    git config rerere.autoUpdate true
    if [[ -z "$upstream_ref" ]]; then
        upstream_ref=$(git tag --list 'v*' | grep -E '^v[0-9]+\.[0-9]+\.[0-9]+$' | sort -V | tail -n 1 || true)
        [[ -n "$upstream_ref" ]] || fail 'No stable upstream release tag found.'
    fi
    upstream=$(git rev-parse --verify --quiet "refs/tags/$upstream_ref^{commit}" ||
        git rev-parse --verify --quiet "refs/remotes/upstream/$upstream_ref^{commit}" ||
        git rev-parse --verify --quiet "$upstream_ref^{commit}") ||
        fail "Cannot resolve upstream ref $upstream_ref."
    declare -A origin
    while read -r branch sha; do
        origin["$branch"]=$sha
    done < <(git for-each-ref --format='%(refname:lstrip=3) %(objectname)' refs/remotes/origin)
    old_base=${origin[base]:?origin/base does not exist}
    old_main=${origin[main]:?origin/main does not exist}
    old_remote=${origin[remote]:?origin/remote does not exist}

    # Reject branches that already contain upstream commits newer than the chosen ref.
    unreleased=$(git rev-list refs/remotes/upstream/main "^$upstream" | sort)
    while read -r branch; do
        [[ -z "$branch" || "$branch" == \#* ]] && continue
        sha=${origin[$branch]:?origin/$branch does not exist}
        ahead=$(comm -12 <(printf '%s\n' "$unreleased") <(git rev-list "$sha" "^$upstream" | sort))
        [[ -z "$ahead" ]] ||
            fail "origin/$branch contains $(wc -l <<< "$ahead") upstream commits that are not in $upstream_ref ($upstream). Rebase it onto $upstream_ref or build from a newer ref with --upstream."
    done < <(printf 'base\n'; git show "$old_base:packaging/fork/branches")

    rm -f "$state"
    git switch --quiet --detach "$old_base"
    if ! git rebase --quiet "$upstream"; then
        until [[ -z "$(git diff --name-only --diff-filter=U)" ]] && GIT_EDITOR=true git rebase --continue; do
            fail "Resolve the rebase in $work, finish it, then run prepare again. Git rerere records your resolution."
        done
    fi
    base=$(git rev-parse HEAD)

    while read -r branch; do
        [[ -z "$branch" || "$branch" == \#* ]] && continue
        sha=${origin[$branch]:?origin/$branch does not exist}
        if ! git merge --quiet --no-ff --no-edit "$sha" -m "Merge $branch into main"; then
            [[ -z "$(git diff --name-only --diff-filter=U)" ]] && git commit --quiet --no-edit ||
                fail "Resolve $branch in $work, commit the merge, then run prepare again. Git rerere records your resolution."
        fi
    done < <(git show "$base:packaging/fork/branches")
    git submodule update --init --recursive
    main=$(git rev-parse HEAD)
    printf '%s %s %s %s %s %s\n' "$base" "$main" "$upstream" "$old_base" "$old_main" "$old_remote" > "$state.new"
    mv "$state.new" "$state"
    printf 'Upstream: %s (%s)\nbase %s\nmain %s\nremote %s\nWorktree: %s\n' "$upstream_ref" "$upstream" "$base" "$main" "$upstream" "$work"
    exit 0
fi

[[ -f "$state" ]] || fail 'No candidate. Run prepare first.'
read -r base main upstream old_base old_main old_remote < "$state"
[[ "$(git rev-parse HEAD)" == "$main" ]] || fail 'The saved candidate is not checked out. Run prepare again.'
tree=$(git rev-parse "$main^{tree}")

if [[ "$command" == validate ]]; then
    if [[ -f "$validated" && "$(<"$validated")" == "$tree" ]]; then
        printf 'Already validated: %s\n' "$tree"
        exit 0
    fi
    ./gradlew --console=plain --no-parallel --max-workers=2 "-Pmetrolist.sourceRevision=$tree" \
        :androidApp:assembleDebug :androidApp:lintDebug :androidApp:testDebugUnitTest \
        :shared:testAndroidHostTest :androidApp:ktlintCheck :desktopApp:build \
        :shared:desktopTest :shared:ktlintCheck :listenTogetherProto:ktlintCheck
    [[ -z "$(git status --porcelain --untracked-files=normal)" ]] || fail 'Validation left changes in the worktree.'
    printf '%s\n' "$tree" > "$validated.new"
    mv "$validated.new" "$validated"
    printf 'Validated: %s\n' "$tree"
    exit 0
fi

[[ -f "$validated" && "$(<"$validated")" == "$tree" ]] || fail 'Validate the saved candidate before publishing.'
git push --atomic \
    --force-with-lease="refs/heads/base:$old_base" \
    --force-with-lease="refs/heads/main:$old_main" \
    --force-with-lease="refs/heads/remote:$old_remote" \
    origin "$base:refs/heads/base" "$main:refs/heads/main" "$upstream:refs/heads/remote"
