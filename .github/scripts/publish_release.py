#!/usr/bin/env python3
"""Publish a verified draft without making an older TUInk version Latest.

The workflow's shared publication concurrency group must cover the entire job:
the release listing and edits form one transaction relative to other publishers.
"""

import argparse
import json
import re
import subprocess


STABLE_TAG = re.compile(r"v(0|[1-9][0-9]*)\.(0|[1-9][0-9]*)\.(0|[1-9][0-9]*)\Z")


def stable_version(tag):
    match = STABLE_TAG.fullmatch(tag)
    return tuple(map(int, match.groups())) if match else None


def publish_release(repo, tag):
    if stable_version(tag) is None:
        raise ValueError("Expected a stable TUInk tag vMAJOR.MINOR.PATCH")
    response = subprocess.run(
        ["gh", "api", "--paginate", "--slurp", f"repos/{repo}/releases?per_page=100"],
        check=True, text=True, capture_output=True,
    )
    pages = json.loads(response.stdout)
    if not isinstance(pages, list) or not all(isinstance(page, list) for page in pages):
        raise ValueError("Expected paginated GitHub release arrays")
    releases = [release for page in pages for release in page]
    for release in releases:
        if (not isinstance(release, dict)
                or not isinstance(release.get("tag_name"), str)
                or type(release.get("draft")) is not bool
                or type(release.get("prerelease")) is not bool):
            raise ValueError("Incomplete GitHub release metadata")
    # A draft's pending tag can resolve through gh's direct lookup before the
    # REST collection exposes that tag_name. Use the collection for ordering
    # published releases, not as proof that the verified draft exists.
    if sum(release["tag_name"] == tag for release in releases) > 1:
        raise ValueError("Multiple release records for " + tag)
    response = subprocess.run(
        ["gh", "release", "view", tag, "--repo", repo,
         "--json", "tagName,isDraft,isPrerelease"],
        check=True, text=True, capture_output=True,
    )
    current = json.loads(response.stdout)
    if (not isinstance(current, dict) or current.get("tagName") != tag
            or type(current.get("isDraft")) is not bool
            or type(current.get("isPrerelease")) is not bool
            or not current["isDraft"] or current["isPrerelease"]):
        raise ValueError("Expected exactly one verified stable draft for " + tag)

    candidates = [tag] + [
        release["tag_name"] for release in releases
        if not release["draft"] and not release["prerelease"]
        and stable_version(release["tag_name"]) is not None
    ]
    latest = max(candidates, key=stable_version)
    subprocess.run(
        ["gh", "release", "edit", tag, "--repo", repo,
         "--tag", tag, "--verify-tag", "--prerelease=false", "--draft=false",
         "--latest=" + str(latest == tag).lower()],
        check=True,
    )
    response = subprocess.run(
        ["gh", "api", f"repos/{repo}/releases/tags/{tag}"],
        check=True, text=True, capture_output=True,
    )
    published = json.loads(response.stdout)
    if (not isinstance(published, dict) or published.get("tag_name") != tag
            or published.get("draft") is not False
            or published.get("prerelease") is not False
            or published.get("html_url") != f"https://github.com/{repo}/releases/tag/{tag}"):
        raise ValueError("Published release does not match the canonical stable tag: " + tag)
    if latest != tag:
        # Also repair an earlier accidental Latest selection when backfilling.
        subprocess.run(
            ["gh", "release", "edit", latest, "--repo", repo, "--latest=true"],
            check=True,
        )
    return latest


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--repo", required=True)
    parser.add_argument("--tag", required=True)
    arguments = parser.parse_args()
    latest = publish_release(arguments.repo, arguments.tag)
    print(f"Published {arguments.tag}; Latest is {latest}")


if __name__ == "__main__":
    main()
