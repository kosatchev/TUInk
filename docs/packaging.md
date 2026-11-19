# Packaging TUInk

## Complete release

Build the tested JVM ZIP, glibc archive, Debian package, and checksum manifest.
The task runs module tests and a short native PTY render benchmark as part of
assembling the artifacts:

```bash
./gradlew clean :app:release
```

The five application variants are the JVM ZIP, native glibc, native musl,
native glibc PGO, and native musl PGO. After preparing both PGO profiles, package
all five without tests, benchmarks, or a Debian package:

```bash
./gradlew :app:distributionArchives -Ptarget=all -Ppgo
```

Use `./gradlew clean :app:release -Ptarget=all -Ppgo` for all five plus
the glibc PGO Debian package, release verification, smoke benchmarks of all four
native variants, and checksums. The default release keeps PGO disabled.
The Linux UI regression and native ACL smoke gates run separately:
`./gradlew :app:uiRegressionTest :app:nativeAclCheck -Ptarget=all`.
A musl-only release (`-Pmusl`) omits the Debian package.
PGO specifically requires
**Oracle GraalVM 25.0.4+7.1 Native Image**; Oracle JDK alone and GraalVM Community
cannot build these PGO variants. See [PGO training and profile validation](building.md#pgo).

Outputs are written to:

```text
build/releases/
├── tuink-<version>.zip
├── tuink-<version>-linux-<arch>.tar.gz
├── tuink_<version>_<deb-arch>.deb
└── SHA256SUMS
```

`:app:releaseChecksums` assembles and hashes only the selected archives, without
tests, benchmarks or a Debian package, and writes `ARCHIVE_SHA256SUMS`.
`:app:release` writes a separate `SHA256SUMS` that also includes its Debian
package when glibc is selected. Only selected outputs enter each manifest,
even if other files remain from an earlier build.

Release archives use reproducible file order and normalized timestamps.
For a local Git checkout, set Debian package timestamps from the source commit,
as the GitHub release workflow does:

```bash
export SOURCE_DATE_EPOCH="$(git show -s --format=%ct HEAD)"
```

Without this variable, Debian archive and file timestamps default to
2000-01-01 UTC. The Debian changelog entry and manual-page month use the same
epoch in UTC, so their dates change together with the package timestamp.
Benchmark results are written separately below `build/performance/render/`;
they are diagnostic build output and are not included in release archives.

The JVM directory (`:app:dist`, an alias of `installDist`), JVM ZIP
(`:app:distZip`), native archives and Debian package include `README.md`,
`LICENSE`, `THIRD_PARTY_NOTICES.md`, `SECURITY.md`, the two demo GIFs in
`docs/assets/`, and samples (`samples/`, or `examples/` in Debian packages).
Build instructions, architecture documents, release history, benchmarks,
contribution guides and verification probes remain in the source repository.
Links from packaged documents to source-only material and notice bundles
absent from that variant use the package's source revision online. Bundled
documents, images and notices retain relative links for offline use.

Local links and images in every bundled Markdown document are checked when
building the JVM directory, archives and Debian staging tree. Targets are
resolved relative to each document inside the package, including links to
directories. Remote content and anchor names are outside this check.

Run `./gradlew :app:verifyDistributionDocumentation` to stage and check the
JVM, glibc and musl documentation sets without compiling a native binary. This
gate is also part of `check`; `:app:documentationLinksTest` exercises the
production rendering and link validation against fixtures.

Runtime notice bundles are selected from the checked-in `licenses/` directory
without reading the build machine's SDK at packaging time. TUInk's own source
code remains Apache-2.0. Native executables contain Oracle GraalVM 25.0.4
runtime components under GFTC (including the Early Adopter license) and
separately licensed components. GFTC redistribution is subject to its
conditions, including its restriction on fees associated with distribution or
use. Exact licenses, notices, SDK module texts, checksums, and scope are in
[the versioned notice bundle](../licenses/oracle-graalvm-25.0.4/README.md).
The complete Oracle bundle is included in every native archive and Debian
package. The JVM directory and ZIP contain no Java runtime or native-runtime
notice directories.

The static musl archive additionally embeds musl 1.2.6 and zlib 1.3.2; their
exact source notices and provenance are in
[licenses/musl-1.2.6/](../licenses/musl-1.2.6/README.md) and
[licenses/zlib-1.3.2/](../licenses/zlib-1.3.2/README.md).
Only static musl archives include the musl and zlib notice directories. The
glibc archive and Debian package use host libraries for libc and zlib and omit
those two bundles. PGO does not change the notice selection.

All Linux distributions preserve access ACLs through libc calls without
requiring the `acl` package or a separate `libacl` library. JVM runs use Java
25's Foreign Function and Memory API; native binaries link the calls at build
time, including in the fully static musl executable. An ACL read, write, or
verification failure rejects the save before the original file is replaced.

All Linux variants use JLine's `exec` terminal provider to avoid the JNI
provider resetting terminal baud rates. Interactive startup requires the external
`tty` and `stty` commands in `PATH` (provided by `coreutils` on Debian/Ubuntu).
This includes the JVM ZIP, glibc binaries and fully static musl binaries.
Check the commands on minimal systems or when using a restricted `PATH`:

```bash
command -v tty stty
```

If the terminal commands are missing, startup can report
`Interactive terminal is not available (dumb terminal)` and suggest a real TTY
even when it already runs in one. Restore the commands in `PATH` and launch the
editor from an interactive terminal.

## Publishing on GitHub

Tagged snapshots that include `.github/workflows/release.yml` can publish the
complete release through GitHub Actions. The workflow first appears in
`v0.13.1`; earlier tags have no automated publisher. Each tag must match
`version` in `gradle.properties` and include `docs/releases/<version>.md`.
Pushing such a tag starts its own release workflow.

To publish an existing tag that has no GitHub release yet, select that tag as
the workflow ref:

```bash
gh workflow run release.yml --ref v0.13.1
```

The equivalent REST request through GitHub CLI is:

```bash
gh api --method POST repos/kosatchev/tuink/actions/workflows/release.yml/dispatches \
  -f ref=v0.13.1
```

Both commands run the workflow stored at the release tag. There is no separate
`tag` input. Running from `main` or another branch is rejected before checkout;
a tag moved after the run started is rejected before building. This keeps each
release's build steps and verification gates together with its source version.
GitHub also requires the workflow to be present on the repository's default
branch before it accepts manual dispatches. See the
[GitHub CLI ref option](https://cli.github.com/manual/gh_workflow_run) and
[workflow dispatch API](https://docs.github.com/en/rest/actions/workflows#create-a-workflow-dispatch-event).

Publication refuses to replace an existing release, including a draft. It
verifies every uploaded artifact before making the draft public; the highest
published stable TUInk version remains Latest when older tags are published.
The current workflow trains separate glibc and musl PGO profiles, then publishes
all five application archives, one glibc PGO Debian package and `SHA256SUMS`.
Older tags retain the artifact set defined by their own workflow.

Release-note links and image URLs are rendered against the exact release
commit before publication. The versioned Markdown keeps relative links for
repository browsing; GitHub Release bodies use absolute source links and raw
image URLs. The 0.28.0 notes also include an overview for users updating from
the last public version, 0.20.0.

## Repackage previously verified binaries

For documentation, notices or packaging-metadata changes, an existing complete
release can be packaged again without compiling the application or repeating
its full test matrix:

```bash
python3 -B apps/tuink/packaging/repackage_release.py \
  --audit-dir .local/repackage-0.28.0
```

Use a new audit directory. The helper requires all six previous packages,
`SHA256SUMS`, the four native compiler receipts and their original classpath
inputs, plus the Git compilation commit. It rejects application, version,
dependency and compiler-configuration changes before excluding compilation
tasks. `--dry-run` validates these requirements and records the task graph.

The helper runs the ordinary Gradle archive, Debian and manifest tasks. It then
verifies that all native executables, JVM JARs and compiler receipts retain
their original bytes. Documentation and Debian dates are regenerated from the
current source commit; the audit records both the packaging commit and the
actual compilation commit. It does not claim that the binaries or the full
tests were rerun. Application or compiler-input changes require a new build.

## Native archives

For a bare local executable, use `:app:nativeDist`. It writes only `tuink` to
`build/native-dist/<variant>/`, where the variant is `glibc`, `musl`,
`glibc-pgo` or `musl-pgo`. For a complete distributable package, use
`:app:nativeDistTarGz` instead. Both commands accept the same flags:

```bash
./gradlew :app:nativeDistTarGz
./gradlew :app:nativeDistTarGz -Pmusl
./gradlew :app:nativeDistTarGz -Ppgo
./gradlew :app:nativeDistTarGz -Pmusl -Ppgo
```

Without flags, the archive uses an ordinary glibc Oracle `-O3` binary.
`-Pmusl` selects static musl; `-Ppgo` selects the optimized binary instead of
the ordinary one. PGO requires verified existing profiles and never starts
training automatically. Train explicitly with
`./gradlew :app:nativeProfileTrain -Ppgo` (add `-Pmusl` for musl).

The PGO archive names are `tuink-<version>-linux-<arch>-pgo.tar.gz` and
`tuink-<version>-linux-<arch>-musl-pgo.tar.gz`. The legacy
`-Ptarget=glibc|musl|all` and `-PenablePgo` options and explicit per-variant
archive tasks remain available. `distributionArchives -Ptarget=all -Ppgo`
includes both ordinary and PGO archives plus the JVM ZIP. Instrumented binaries,
profiles, receipts, and training measurements are not packaged.

Each archive is assembled from a staging directory under
`apps/tuink/launcher/build/staging/`. It contains:

```text
tuink-<version>-linux-<arch>/
├── tuink
├── install.sh
├── uninstall.sh
├── README.md
├── LICENSE
├── THIRD_PARTY_NOTICES.md
├── SECURITY.md
├── docs/assets/
├── licenses/
└── samples/
```

Install an extracted archive:

```bash
tar -xzf tuink-<version>-linux-<arch>.tar.gz
cd tuink-<version>-linux-<arch>
./install.sh
```

The archive installer uses `/opt/tuink` and creates
`/usr/local/bin/tuink`.

The extracted archive's README provides the user reference and bundled demo
images offline. The system installer copies the executable, scripts, README,
license, third-party notices, and all notice bundles selected for that native
variant. It leaves images, samples and `SECURITY.md` in the extracted archive;
its README links to images, the security policy and developer documentation on
the archive's source commit online, embedded during packaging. Builds from a
source archive without Git metadata require
`-PdocumentationRef=<full-commit-or-version-tag>` matching those sources. Use a
full commit for a development snapshot, or the release tag for an archive of
that exact release. The project version alone cannot identify the source
revision, so packaging never chooses a tag automatically.

The installer marks `/opt/tuink` as an archive-managed installation. It
refuses to replace an existing non-TUInk file or symlink at
`/usr/local/bin/tuink`, and it refuses to adopt an unmarked `/opt/tuink`
directory. Only the current marker format is supported; markerless and unknown
installations are left unchanged.

The installer records the copied license filenames in
`/opt/tuink/.tuink-license-files`. License source files and destination paths
must be regular contained paths; symlinked license files or parent directories
are refused before installation changes. The manifest supports only the
current format.

The uninstaller removes only the managed symlink and the known files installed
by the archive. It refuses to continue if the installation marker is missing,
the symlink points elsewhere, or `/opt/tuink` contains unexpected entries.
Under `licenses/`, it removes only the files recorded by the installer and
empty parent directories belonging to those paths. Foreign files and empty
foreign directories remain, together with their containing
directories; the managed executable, launcher, and installation marker are
still removed. Such remaining directories are unmarked and are not adopted
by a later install.
Executable and script destinations are treated as files: directories,
including symlinks to foreign directories, are rejected before replacement.

Test archive installation, replacement, link containment, refusal, and cleanup
using temporary directories and a sandboxed `sudo` substitute:

```bash
python3 -B apps/tuink/packaging/archive/test_archive_install.py
```

## Debian package

Build the package from the glibc native binary:

```bash
./gradlew :app:nativeDeb
./gradlew :app:nativeDeb -Ppgo
```

`-Ppgo` selects the optimized glibc binary and requires an existing verified
profile. Both modes produce `tuink_<version>_<arch>.deb` with the same package
identity and version; rebuilding replaces the output, and the packages cannot
be installed side by side. Do not use `-Pmusl` or `-Ptarget=musl` for this task.

To retain both packages, copy each output into a separate `glibc/` or
`glibc-pgo/` directory outside `build/` before rebuilding or running `clean`.
Generate a separate checksum manifest using those relative paths. The release
workflow expects a single Debian package in `build/releases/`.

`nativeDeb` does not update an existing `SHA256SUMS`. After replacing its
output, run `:app:release` with the intended target and PGO flags to regenerate
the release manifest.

The package installs:

```text
/usr/bin/tuink
/usr/share/doc/tuink/
/usr/share/doc/tuink/examples/
/usr/share/doc/tuink/licenses/oracle-graalvm-25.0.4/
```

It does not execute the archive `install.sh`, use `/opt`, or invoke `sudo`
during package assembly. The current native binary requires glibc 2.34 or
newer and zlib 1.2.2 or newer; those minimums are declared in the package
metadata. Before assembly, `nativeDeb` uses Python 3.10+, `readelf` and `dpkg` to
check the staged binary's required library versions against `Depends`. A build
that needs newer versions or additional shared libraries fails instead of
producing a package with incomplete dependencies. The fully static musl archive
does not use these host libraries or Debian dependencies.

Test the dependency checker without building a native image:

```bash
python3 -B apps/tuink/packaging/debian/test_native_dependencies.py
```

Inspect and validate the result:

```bash
dpkg-deb --info build/releases/tuink_<version>_<arch>.deb
dpkg-deb --contents build/releases/tuink_<version>_<arch>.deb
lintian build/releases/tuink_<version>_<arch>.deb
```

Install locally:

```bash
sudo apt install ./build/releases/tuink_<version>_<arch>.deb
```
