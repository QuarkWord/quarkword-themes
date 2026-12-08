# Contributing to QuarkWord Themes

This repository holds the GPL-licensed artifacts of [QuarkWord](https://github.com/QuarkWord/quarkword). It is
licensed under the GNU General Public License, version 2 or later (`LICENSE`), because its artifacts redistribute
WordPress files. QuarkWord's modules live in the Apache-licensed repository
[QuarkWord/quarkword](https://github.com/QuarkWord/quarkword).

## Prerequisites

- JDK 21 or newer
- Maven 3.9 or newer

## Building

```bash
mvn verify    # extract, test the class path, package, test the packaged jar
mvn install   # the same, then install the jars for local QuarkWord applications
```

The first build downloads the pinned WordPress zip into `~/.m2/repository/.cache/quarkword-themes`.

Format with `mvn spotless:apply`; `mvn spotless:check` checks it. The formatter covers `src/main/java` and
`src/test/java` only: `wp-core-assets/src/build/org/quarkword/testing/wpcoreblocks/build/CoreAssetExtraction.java` is
a byte-identical copy of the QuarkWord repository's
`testing/wp-core-blocks/src/main/java/org/quarkword/testing/wpcoreblocks/build/CoreAssetExtraction.java`, formatted
there. Keep it identical, package line included, and change it in the QuarkWord repository first. It sits under the
folders of its package because the source launcher of JDK 22 and newer requires that. In the same way,
`wp-core-assets/wp-core-assets-7.1.3.sha256` is a copy of that module's
`src/main/resources/org/quarkword/testing/wpcoreblocks/wp-core-assets-7.1.3.sha256`.

## Commits

Use [Conventional Commits](https://www.conventionalcommits.org/) with a scope where one fits:
`build(wp-core-assets):`, `test(wp-core-assets):`, `docs:`, `ci:`.

## Source policy

QuarkWord reproduces what WordPress does for its users with an original Java and Quarkus design. It is never a port of
WordPress. The rules of the QuarkWord repository apply here too:

- No translating or copying of WordPress PHP source code.
- No WordPress file is committed, and no file derived from one. The build downloads the pinned WordPress release,
  checks its SHA-256 and extracts what an artifact needs into `target/`; the repository holds only the extractor and
  the SHA-256 sums its output must have.
