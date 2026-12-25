# QuarkWord Themes

The GPL-licensed artifacts of [QuarkWord](https://github.com/QuarkWord/quarkword): the WordPress data its
applications use at run time, and later its themes. QuarkWord's own modules are Apache-2.0 and never carry WordPress
files; whatever WordPress ships that an application needs comes from here.

Licensed under the GNU General Public License, version 2 or later (`LICENSE`), because the artifacts redistribute
WordPress files. See `NOTICE` for what each artifact carries, where its corresponding source is and the one
Apache-2.0 file of this repository.

Status: experimental.

## quarkword-wp-core-assets

A jar of WordPress 7.1.3's core block data, extracted at build time from the SHA-256 pinned release archive. Under
`org/quarkword/wpcoreassets/7.1.3/` it holds:

- `wp-includes/blocks/<name>/block.json`: the `block.json` of every core block (115), unchanged;
- `wp-includes/images/icon-library/<file>.svg`: every icon of WordPress's icon library (88), unchanged;
- `data/icons.json`: the icon library manifest as JSON (name → label and file), in manifest order;
- `data/social-services.json`: the social link services (name and SVG icon), in WordPress's order;
- `data/playlist-templates.html`: the playlist templates WordPress prints, for en_US;
- `data/style-handles.json`: the style handles WordPress registers for the core blocks, with their stylesheet paths;
- `data/block-order.json`: the core block names in the order WordPress registers them;
- `data/core-patterns.json`: the core block patterns WordPress registers while the theme supports
  `core-block-patterns` (eleven), in its order: name, title, block types, categories and markup, in English;
- `data/core-pattern-categories.json`: the core pattern categories (21), in WordPress's order, with their labels and
  descriptions, in English;
- `wp-includes/theme.json` and `wp-includes/theme-i18n.json`: WordPress's core theme.json defaults and their
  translatable paths, unchanged;
- `index.txt`: every other file of the tree, one path per line, sorted.

The files under `wp-includes/` sit at the paths WordPress gives them, so the tree can later serve `/wp-includes/**`
as it is. The jar holds WordPress's core `theme.json` and `theme-i18n.json`; later releases add the core blocks' CSS
and their script modules.

### Using it

QuarkWord's core blocks extension reads the tree from the class path: with this jar, the application registers
WordPress's core block types; without it, the application still starts and core blocks render as WordPress renders a
block whose type is not registered. Add the jar beside the QuarkWord modules:

```xml
<dependency>
  <groupId>org.quarkword</groupId>
  <artifactId>quarkword-wp-core-assets</artifactId>
  <version>0.1.0-SNAPSHOT</version>
</dependency>
```

The jar holds data only, no classes. It is not on Maven Central yet: install it from this repository with
`mvn install` (see `CONTRIBUTING.md`). An application that ships it is distributing GPL files and must meet the GPL's
terms for them; `META-INF/LICENSE` and `META-INF/NOTICE` travel in the jar.

### How it is built

No WordPress file is committed here. The build downloads `wordpress-7.1.3.zip` and checks its SHA-256 (the parent
POM's `wordpress.sha256`). Then `CoreAssetExtraction.java` (under `wp-core-assets/src/build/`), a single source file
that uses the JDK only, reads the archive, checks its SHA-256 again and writes the tree. The extractor's readers of
WordPress's three PHP data files accept only their literal grammar and stop the build on anything else. The core
patterns come from the one function of `wp-includes/block-patterns.php` that registers them, read in its exact shape,
and each listed pattern file is evaluated by a closed evaluator (string literals, concatenation, arrays, and
WordPress's translation and escaping calls in English); any other statement, call or construct stops the build. The
rest of that file, which loads patterns from wordpress.org, is never read. The extractor writes nothing unless the
SHA-256 of every file it produced equals the line of `wp-core-assets/wp-core-assets-7.1.3.sha256`, and the tests check
the class path and the packaged jar against the same file.

The extractor and the sums file are byte-identical copies of those of the QuarkWord repository's
`testing/wp-core-blocks` module, whose tests compare the converted data with what WordPress itself returns. Change
them there first and copy them here unchanged. The extractor keeps that repository's package line, and so the
folders of its package, and its Apache-2.0 licence (see `NOTICE`).

### The default theme conversion

The same build also converts the release's default block theme, `wp-content/themes/twentytwentyfive/`, with the
extractor's `--default-theme` mode: its style sheets, `theme.json`, screenshot, templates, template parts, style
variations and assets are copied unchanged, and each pattern file becomes a markup file (its header comment kept as a
comment, then the markup it prints, evaluated by the closed pattern evaluator, with the theme's URL as the token
`{theme:templateUri}`). Its `functions.php` is read as data, never run, into the theme declaration
`quarkword-theme.json` (post formats, editor style sheet, the theme's style sheet, block style, pattern categories and
the post format binding source); the theme's notices and build files are left out, and any file or construct outside
that shape stops the build. The conversion writes nothing unless every converted file's SHA-256 equals its
line of `wp-core-assets/wp-default-theme-7.1.3.sha256`, a byte-identical copy of the QuarkWord repository's
`testing/wp-default-theme` sums. Its output stays under `wp-core-assets/target/default-theme/` and is not packaged;
QuarkWord's tests use the same conversion, built there into a test-only jar.

## Building

JDK 21 or newer and Maven 3.9 or newer:

```bash
mvn install
```

The first build downloads the pinned WordPress zip into `~/.m2/repository/.cache/quarkword-themes`.

## Licence

GNU General Public License, version 2 or later. See [`LICENSE`](LICENSE) and [`NOTICE`](NOTICE).
