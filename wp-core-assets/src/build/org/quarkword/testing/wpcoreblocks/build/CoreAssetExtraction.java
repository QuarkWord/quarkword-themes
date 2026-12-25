package org.quarkword.testing.wpcoreblocks.build;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.security.DigestInputStream;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.stream.Stream;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

/**
 * Extracts the WordPress core block data that QuarkWord's tests and the GPL data jar need from the pinned WordPress
 * release archive, and checks the result against a file of expected SHA-256 sums. One self-contained source file that
 * uses the JDK only, so that it also runs as {@code java CoreAssetExtraction.java ...} without a build.
 *
 * <p>The output tree, under {@code org/quarkword/wpcoreassets/<version>/} of the output directory:
 *
 * <ul>
 *   <li>{@code wp-includes/blocks/<name>/block.json}: every core {@code block.json}, unchanged;
 *   <li>{@code wp-includes/images/icon-library/<file>.svg}: every icon of the icon library, unchanged;
 *   <li>{@code data/icons.json}: the icon library manifest as JSON, in manifest order, a translated label given as its
 *       untranslated text;
 *   <li>{@code data/social-services.json}: the social link services ({@code name}, {@code icon}) in source order;
 *   <li>{@code data/playlist-templates.html}: the output of WordPress's playlist templates function for en_US;
 *   <li>{@code data/style-handles.json}: the style handles WordPress registers for the core blocks ({@code blocks}:
 *       {@code handle}, {@code block}, {@code kind} {@code style|editor|theme}, {@code path} or null when WordPress
 *       registers the handle without a stylesheet) and the six shared block style handles ({@code shared}, kind
 *       {@code shared}). WordPress registers the {@code theme} handles only when core block assets load separately at
 *       {@code init}, which a block theme does and a classic theme does not; the active theme's support declarations
 *       play no part. Paths are the minified
 *       stylesheets WordPress registers when scripts are not debugged, relative to the site root;
 *       {@code wp-block-library} is the stylesheet registered when core block assets load separately;
 *   <li>{@code data/block-order.json}: the core block names in the order WordPress registers them: its two widget
 *       blocks, then the blocks that have a {@code blocks/<name>.php}, then the others, each group in byte order of the
 *       folder name;
 *   <li>{@code data/core-patterns.json}: the core block patterns WordPress registers while the theme supports
 *       {@code core-block-patterns}, in its order: {@code name} ({@code core/<file>}) and the fields of the pattern
 *       file's array ({@code title}, {@code blockTypes}, {@code categories}, {@code content}) in English;
 *   <li>{@code data/core-pattern-categories.json}: the core pattern categories in registration order: {@code name},
 *       {@code label}, {@code description}, in English;
 *   <li>{@code wp-includes/theme.json} and {@code wp-includes/theme-i18n.json}: WordPress's core theme.json defaults
 *       and their translatable paths, unchanged;
 *   <li>{@code index.txt}: every other output path, one per line, sorted. It is written last and is not in the sums
 *       file.
 * </ul>
 *
 * <p>The archive's SHA-256 is checked before anything else. Only entries under {@code wordpress/wp-includes/} are
 * read; an absolute or {@code ..} entry name, more than {@value #MAX_ENTRIES} entries or more than 512 MB read fail.
 * The three PHP data sources are read by a fail-closed reader of their literal grammar: from a fixed anchor, only
 * single-quoted strings, {@code array(...)} with {@code =>}, {@code _x('text', 'context')}, comments and white space
 * (for the social services, the array's statement and then exactly the services filter call),
 * and for the playlist templates the inline text between {@code ?>} and {@code <?php} (without the one newline that
 * directly follows {@code ?>}, as PHP drops it) and {@code printf(_x('format', 'context'), 'argument')}. The core
 * patterns come from the body of one function of {@code block-patterns.php}, read in its exact shape (the support
 * check, the literal list of pattern names, the loop that requires each {@code block-patterns/<name>.php}, marks it
 * {@code core} and registers it as {@code core/<name>}, then the category registrations, each with an {@code _x}
 * label and an {@code __} description); the rest of that file is never read. Each listed pattern file is evaluated by
 * {@link #evaluatePattern}, a closed evaluator. Anything else stops the extraction with the file and the offset.
 * The extraction also stops when the archive holds no core {@code theme.json} or {@code theme-i18n.json} directly
 * under {@code wordpress/wp-includes/}. Nothing is written unless every sum matches; the tree is built beside its
 * final place and moved there whole.
 *
 * <p>The release's default theme is converted on its own ({@link #convertDefaultTheme}): its files are copied under
 * {@value #DEFAULT_THEME_ROOT} of the output directory, its pattern files become QuarkWord pattern files
 * ({@link #convertPattern}) and its {@code functions.php}, read as data, its theme declaration
 * ({@link #defaultThemeDeclaration}), checked against a sums file of their own.
 *
 * <p>Command line: {@code [--write-sums] <zip> <sha256> <sums> <outDir>}. With {@code --write-sums} the sums file is
 * written from this run instead of checked (the bootstrap of a new release). {@code --default-theme} in place of
 * {@code --write-sums} converts the default theme instead, and {@code --write-default-theme-sums} converts it and
 * writes its sums file.
 */
public final class CoreAssetExtraction {

    /** The WordPress release this extractor reads. */
    public static final String VERSION = "7.1.3";

    /** The output tree's root, relative to the output directory. */
    public static final String ROOT = "org/quarkword/wpcoreassets/" + VERSION;

    /** The index file, relative to {@link #ROOT}. */
    public static final String INDEX = "index.txt";

    static final String SOURCE = "wordpress/wp-includes/";
    static final int MAX_ENTRIES = 20_000;
    static final long MAX_BYTES = 512L * 1024 * 1024;

    /** The deepest array nesting the PHP reader accepts. */
    static final int MAX_DEPTH = 16;

    static final String MANIFEST = "assets/icon-library-manifest.php";
    static final String SOCIAL = "blocks/social-link.php";
    static final String MEDIA = "media.php";

    static final String SOCIAL_ANCHOR = "function block_core_social_link_services(";
    static final String SOCIAL_ARRAY = "$services_data = array(";
    static final String SOCIAL_FILTER = "block_core_social_link_get_services";
    static final String PLAYLIST_ANCHOR = "function wp_underscore_playlist_templates() {";

    /** The core theme.json files, directly under {@code wp-includes/}, copied unchanged to the same place. */
    static final List<String> CORE_THEME_FILES = List.of("theme.json", "theme-i18n.json");

    static final String PATTERNS = "block-patterns.php";
    static final String PATTERN_FOLDER = "block-patterns/";
    static final String PATTERNS_ANCHOR = "function _register_core_block_patterns_and_categories() {";

    /** What {@code get_template_directory_uri()} becomes in an evaluated pattern: the parent theme's URL, per site. */
    public static final String TEMPLATE_URI = "{theme:templateUri}";

    /** The release's default theme, which {@link #convertDefaultTheme} converts. */
    public static final String DEFAULT_THEME = "twentytwentyfive";

    /** The folder of the converted theme under an output directory. */
    public static final String DEFAULT_THEME_ROOT = "META-INF/quarkword/themes/" + DEFAULT_THEME;

    static final String THEME_SOURCE = "wordpress/wp-content/themes/" + DEFAULT_THEME + "/";

    /** The theme's root files that are copied unchanged. */
    static final Set<String> THEME_FILES = Set.of("style.css", "style.min.css", "theme.json", "screenshot.png");

    /** The theme's root files that are never converted: notices and build files. */
    static final Set<String> THEME_SKIPPED =
            Set.of("readme.txt", "contributing.txt", "package.json", "package-lock.json");

    /** The theme's PHP file that {@link #defaultThemeDeclaration} reads; it is never copied. */
    static final String FUNCTIONS = "functions.php";

    /** The theme declaration the conversion writes from {@value #FUNCTIONS}. */
    public static final String DECLARATION = "quarkword-theme.json";

    /** The binding source QuarkWord provides for the default theme: its callback's body is never read. */
    static final String FORMAT_SOURCE = "twentytwentyfive/format";

    /** The calls each hook of the default theme's functions may hold. */
    static final Map<String, Set<String>> HOOK_CALLS = Map.of(
            "after_setup_theme", Set.of("add_theme_support", "add_editor_style"),
            "wp_enqueue_scripts", Set.of("wp_enqueue_style", "wp_style_add_data"),
            "init",
                    Set.of(
                            "register_block_style",
                            "register_block_pattern_category",
                            "register_block_bindings_source"));

    /** The theme's folders whose files are copied unchanged, at any depth. */
    static final Set<String> THEME_FOLDERS = Set.of("templates", "parts", "styles", "assets");

    static final String THEME_PATTERNS = "patterns";

    /** The furthest byte from a pattern file's start at which its header comment may end. */
    static final int MAX_PATTERN_HEADER = 8192;

    /** The fields a core pattern file's array may hold, each a text or a list of texts. */
    static final Set<String> PATTERN_TEXTS = Set.of("title", "description", "content");

    static final Set<String> PATTERN_LISTS = Set.of("blockTypes", "categories", "keywords");

    /** The per-block style kinds, in output order, and the stylesheet file of each. */
    static final List<String> KINDS = List.of("style", "editor", "theme");

    /** The blocks WordPress registers before the other core blocks (its widget blocks). */
    static final List<String> FIRST_BLOCKS = List.of("legacy-widget", "widget-group");

    /** The shared block style handles and their stylesheets, in output order. */
    static final List<List<String>> SHARED = List.of(
            List.of("wp-block-library", "css/dist/block-library/common.min.css"),
            List.of("wp-block-library-theme", "css/dist/block-library/theme.min.css"),
            List.of("wp-block-editor", "css/dist/block-editor/style.min.css"),
            List.of("wp-block-editor-content", "css/dist/block-editor/content.min.css"),
            List.of("wp-block-directory", "css/dist/block-directory/style.min.css"),
            List.of("wp-block-template-skip-link", "css/wp-block-template-skip-link.min.css"));

    private CoreAssetExtraction() {}

    /**
     * Evaluates a WordPress pattern file with a closed evaluator: the text the file prints, or, for a file that returns
     * an array, the array ({@code Map} or {@code List} of texts and arrays). Translations are English (the text as
     * given); {@code esc_html} and {@code esc_attr} escape as WordPress does ({@code ' } as {@code &#039;}, an entity
     * already there kept); {@code esc_url} takes only an {@code http(s)} URL literal of URL-safe characters, given as
     * it is, or {@code get_template_directory_uri()} with such a literal tail, given as {@value #TEMPLATE_URI} and the
     * tail; {@code wp_kses_post} only text whose tags are a few plain inline ones, given as it is; {@code printf} only
     * {@code %s} and {@code %n$s} over values of these calls. Any variable, condition, other call or other construct
     * fails with the file, the offset and the token, and so does an input WordPress would print otherwise: a numeric
     * entity of a code point WordPress does not keep, {@code <br/>} in {@code wp_kses_post}, an encoded line break in
     * {@code esc_url}.
     */
    public static Object evaluatePattern(String file, String src) throws IOException {
        return Php.evaluatePattern(file, src);
    }

    /** Runs the command line; prints the failure and exits with 1 when the extraction fails. */
    public static void main(String[] args) {
        try {
            run(args);
        } catch (IOException | IllegalArgumentException e) {
            System.err.println("CoreAssetExtraction: " + e.getMessage());
            System.exit(1);
        }
    }

    static void run(String[] args) throws IOException {
        String mode = args.length > 0 && args[0].startsWith("--") ? args[0] : "";
        int first = mode.isEmpty() ? 0 : 1;
        if (args.length - first != 4
                || !List.of("", "--write-sums", "--default-theme", "--write-default-theme-sums")
                        .contains(mode)) {
            throw new IllegalArgumentException("usage: [--write-sums | --default-theme | --write-default-theme-sums]"
                    + " <zip> <sha256> <sums> <outDir>");
        }
        Path zip = Path.of(args[first]);
        String sha256 = args[first + 1];
        Path sums = Path.of(args[first + 2]);
        Path outDir = Path.of(args[first + 3]);
        switch (mode) {
            case "--write-sums" -> writeSums(zip, sha256, sums, outDir);
            case "--default-theme" -> convertDefaultTheme(zip, sha256, sums, outDir);
            case "--write-default-theme-sums" -> writeDefaultThemeSums(zip, sha256, sums, outDir);
            default -> extract(zip, sha256, sums, outDir);
        }
    }

    /**
     * Extracts the data of {@code zip}, whose SHA-256 must be {@code sha256}, into {@code outDir} when the sums of the
     * output equal {@code expectedSums}; otherwise writes nothing and fails.
     */
    public static void extract(Path zip, String sha256, Path expectedSums, Path outDir) throws IOException {
        Map<String, String> expected = parseSums(expectedSums);
        Map<String, byte[]> outputs = build(zip, sha256);
        Map<String, String> actual = sums(outputs);
        if (!actual.equals(expected)) {
            throw new IOException(difference(expected, actual, expectedSums));
        }
        write(outputs, outDir, ROOT, true);
    }

    /** Extracts as {@link #extract} does, but writes {@code sumsFile} from this run instead of checking it. */
    public static void writeSums(Path zip, String sha256, Path sumsFile, Path outDir) throws IOException {
        Map<String, byte[]> outputs = build(zip, sha256);
        write(outputs, outDir, ROOT, true);
        writeSumsFile(
                sumsFile,
                "# SHA-256 of every file CoreAssetExtraction writes for WordPress " + VERSION + ", except " + INDEX,
                outputs);
    }

    private static void writeSumsFile(Path sumsFile, String header, Map<String, byte[]> outputs) throws IOException {
        StringBuilder text = new StringBuilder(header).append('\n');
        sums(outputs)
                .forEach((path, sum) ->
                        text.append(sum).append("  ").append(path).append('\n'));
        Files.writeString(sumsFile, text, StandardCharsets.US_ASCII);
    }

    // ---- the default theme ----------------------------------------------------------------------------------------

    /**
     * Converts the archive's {@code wp-content/themes/twentytwentyfive/} into {@code outDir/}{@value
     * #DEFAULT_THEME_ROOT}{@code /} and writes nothing unless the archive's SHA-256 is {@code sha256} and every
     * output's SHA-256 equals its line of {@code expectedSums}. Copies {@code style.css}, {@code style.min.css},
     * {@code theme.json}, {@code screenshot.png} and every file under {@code templates/}, {@code parts/},
     * {@code styles/} and {@code assets/} unchanged; converts each {@code patterns/*.php} ({@link #convertPattern});
     * reads {@code functions.php} into {@value #DECLARATION} ({@link #defaultThemeDeclaration}), its style and editor
     * style files being files of the converted theme; skips {@code readme.txt}, {@code contributing.txt},
     * {@code package.json} and {@code package-lock.json}; a theme without {@code style.css} or {@code functions.php},
     * any other root file or folder, or any other file in {@code patterns/}, stops the run.
     */
    public static void convertDefaultTheme(Path zip, String sha256, Path expectedSums, Path outDir) throws IOException {
        Map<String, String> expected = parseSums(expectedSums);
        Map<String, byte[]> outputs = buildDefaultTheme(zip, sha256);
        Map<String, String> actual = sums(outputs);
        if (!actual.equals(expected)) {
            throw new IOException(difference(expected, actual, expectedSums));
        }
        write(outputs, outDir, DEFAULT_THEME_ROOT, false);
    }

    /**
     * Converts as {@link #convertDefaultTheme} does, but writes {@code sumsFile} from this run instead of checking it.
     */
    public static void writeDefaultThemeSums(Path zip, String sha256, Path sumsFile, Path outDir) throws IOException {
        Map<String, byte[]> outputs = buildDefaultTheme(zip, sha256);
        write(outputs, outDir, DEFAULT_THEME_ROOT, false);
        writeSumsFile(
                sumsFile,
                "# SHA-256 of every file CoreAssetExtraction writes for the default theme of WordPress " + VERSION
                        + ", relative to " + DEFAULT_THEME_ROOT,
                outputs);
    }

    /** One converted pattern: its file name in {@code patterns/} and its text. */
    public record ConvertedPattern(String fileName, String text) {}

    /**
     * Converts a theme's pattern file: {@code patterns/<stem>.php} becomes {@code <stem>.html}, or
     * {@code <stem>.qute.html} when the evaluated body holds {@value #TEMPLATE_URI}. The file is the leading header
     * comment, a line feed, then {@link #evaluatePattern}'s text. The header comment is the text between the file's
     * first {@code /**} (right after {@code <?php} and white space) and the {@code *}{@code /} that ends it, unchanged,
     * wrapped as an HTML comment ({@code .html}) or a Qute comment ({@code .qute.html}). Stops (an {@code IOException}
     * naming the file and the token) on: a file not opening with that comment; a header text holding {@code -->},
     * {@code --!>}, <code>&#123;!</code> or <code>!&#125;</code>, or opening with {@code >} or {@code ->}; a header
     * comment ending past {@value #MAX_PATTERN_HEADER} bytes from the file start; a {@code .qute.html} body holding an
     * opening brace not followed by a double quote or a closing brace, other than at the start of
     * {@value #TEMPLATE_URI}; a file that returns a value instead of printing; anything {@link #evaluatePattern}
     * refuses.
     */
    public static ConvertedPattern convertPattern(String file, String src) throws IOException {
        String name = file.substring(file.lastIndexOf('/') + 1);
        if (!name.endsWith(".php")) {
            throw new IOException(file + ": a pattern file name must end with .php");
        }
        String stem = name.substring(0, name.length() - ".php".length());
        int open = 5;
        if (!src.startsWith("<?php")) {
            throw new IOException(file + ": the file does not open with <?php");
        }
        while (open < src.length() && Php.space(src.charAt(open))) {
            open++;
        }
        if (open == 5 || !src.startsWith("/**", open)) {
            throw new IOException(file + ": the file does not open with <?php and a /** header comment");
        }
        int start = open + 3;
        int end = src.indexOf("*/", start);
        if (end < 0 || utf8(src.substring(0, end + 2)).length > MAX_PATTERN_HEADER) {
            throw new IOException(
                    file + ": the header comment does not end within the first " + MAX_PATTERN_HEADER + " bytes");
        }
        String header = src.substring(start, end);
        if (header.startsWith(">") || header.startsWith("->")) {
            throw new IOException(file + ": the header comment opens with '" + (header.startsWith("->") ? "->" : ">")
                    + "', which would end an HTML comment at offset " + start);
        }
        for (String token : List.of("-->", "--!>", "{!", "!}")) {
            if (header.contains(token)) {
                throw new IOException(file + ": the header comment holds '" + token + "' at offset "
                        + (start + header.indexOf(token)));
            }
        }
        Object evaluated = Php.evaluatePattern(file, src);
        if (!(evaluated instanceof String body)) {
            throw new IOException(file + ": the pattern file returns a value instead of printing its markup");
        }
        if (!body.contains(TEMPLATE_URI)) {
            return new ConvertedPattern(stem + ".html", "<!--" + header + "-->\n" + body);
        }
        for (int at = body.indexOf('{'); at >= 0; at = body.indexOf('{', at + 1)) {
            boolean plain = at + 1 < body.length() && (body.charAt(at + 1) == '"' || body.charAt(at + 1) == '}');
            if (!plain && !body.startsWith(TEMPLATE_URI, at)) {
                int close = body.indexOf('}', at);
                String token = body.substring(at, close < 0 ? body.length() : close + 1);
                throw new IOException(file + ": the evaluated markup holds the Qute expression " + Php.quote(token)
                        + ", which a pattern holding the theme URL token cannot print as text");
            }
        }
        return new ConvertedPattern(stem + ".qute.html", "{!" + header + "!}\n" + body);
    }

    /**
     * The {@value #DECLARATION} of the default theme, from its {@code functions.php} read as data in its recorded
     * shape, never run: {@code <?php}, comments, then statements of the form
     * {@code if ( ! function_exists( 'N' ) ) : function N() { BODY } endif;}, each followed by
     * {@code add_action( '<hook>', 'N' );} except the functions a binding source names as its
     * {@code get_value_callback}, whose body is not read; no closing {@code ?>}. A hooked body holds only the calls of
     * its hook, with literal arguments (single-quoted texts, {@code array(...)} of them, {@code __} and {@code _x} in
     * English):
     *
     * <ul>
     *   <li>{@code after_setup_theme}: {@code add_theme_support( 'post-formats', array( <texts> ) )} gives a
     *       {@code supports} call; {@code add_editor_style( '<file>' )} an {@code editorStyles} entry;
     *   <li>{@code wp_enqueue_scripts}: {@code $suffix = SCRIPT_DEBUG ? '<a>' : '<b>';} ({@code SCRIPT_DEBUG} false, so
     *       {@code <b>}), {@code $src = <texts and $suffix joined by .>;},
     *       {@code wp_enqueue_style( '<handle>', get_parent_theme_file_uri( <file> ), array(), wp_get_theme()->get(
     *       'Version' ) )} gives a {@code styles} entry without {@code ver} (the active theme's version) and
     *       {@code wp_style_add_data( '<handle>', 'path', get_parent_theme_file_path( <the same file> ) )} its
     *       {@code path};
     *   <li>{@code init}: {@code register_block_style( '<block>', array( 'name', 'label'[, 'inline_style'] ) )} a
     *       {@code blockStyles} entry, {@code register_block_pattern_category( '<name>', array( 'label'[,
     *       'description'] ) )} a {@code patternCategories} entry, and {@code register_block_bindings_source(
     *       '<name>', array( 'label', 'get_value_callback' ) )}, for a source QuarkWord provides
     *       ({@value #FORMAT_SOURCE}), a {@code bindingSources} entry.
     * </ul>
     *
     * <p>A file named by a style or an editor style is a relative path of the theme without {@code ..}, not a PHP file.
     * Anything else (another statement, call, hook, variable or argument, a function never hooked that no binding
     * source names) stops, naming the file and the token. The keys are written in this order: {@code version},
     * {@code supports}, {@code editorStyles}, {@code styles}, {@code blockStyles}, {@code patternCategories},
     * {@code bindingSources}, each list in call order, as JSON with one line feed at the end.
     */
    public static String defaultThemeDeclaration(String functionsPhp) throws IOException {
        return Php.declaration(THEME_SOURCE + FUNCTIONS, functionsPhp, null);
    }

    static Map<String, byte[]> buildDefaultTheme(Path zip, String sha256) throws IOException {
        checkArchive(zip, sha256);
        Map<String, byte[]> outputs = new TreeMap<>();
        int entries = 0;
        long bytes = 0;
        byte[] buffer = new byte[64 * 1024];
        Set<String> seen = new HashSet<>();
        String functions = null;
        try (ZipInputStream in = new ZipInputStream(Files.newInputStream(zip))) {
            for (ZipEntry entry = in.getNextEntry(); entry != null; entry = in.getNextEntry()) {
                if (++entries > MAX_ENTRIES) {
                    throw new IOException("the archive " + zip + " holds more than " + MAX_ENTRIES + " entries");
                }
                String name = entry.getName();
                checkName(zip, name);
                if (!name.startsWith(THEME_SOURCE)) {
                    continue;
                }
                String relative = name.substring(THEME_SOURCE.length());
                if (relative.isEmpty()) {
                    continue;
                }
                if (!seen.add(relative)) {
                    throw new IOException("the archive " + zip + " holds " + name + " twice");
                }
                String kind = themeEntryKind(relative, entry.isDirectory());
                if (kind.equals("folder") || kind.equals("skipped")) {
                    continue;
                }
                ByteArrayOutputStream content = new ByteArrayOutputStream();
                for (int n = in.read(buffer); n >= 0; n = in.read(buffer)) {
                    bytes += n;
                    if (bytes > MAX_BYTES) {
                        throw new IOException("the archive " + zip + " holds more than " + MAX_BYTES + " bytes under "
                                + THEME_SOURCE);
                    }
                    content.write(buffer, 0, n);
                }
                if (kind.equals("copied")) {
                    outputs.put(relative, content.toByteArray());
                } else if (kind.equals("functions")) {
                    functions = decode(name, content.toByteArray());
                } else {
                    // pattern names are plain and unique, so no two files convert to one name
                    ConvertedPattern pattern = convertPattern(name, decode(name, content.toByteArray()));
                    outputs.put(THEME_PATTERNS + "/" + pattern.fileName(), utf8(pattern.text()));
                }
            }
        }
        if (!outputs.containsKey("style.css")) {
            throw new IOException("the archive " + zip + " holds no " + THEME_SOURCE + "style.css");
        }
        if (functions == null) {
            throw new IOException("the archive " + zip + " holds no " + THEME_SOURCE + FUNCTIONS);
        }
        outputs.put(DECLARATION, utf8(Php.declaration(THEME_SOURCE + FUNCTIONS, functions, outputs.keySet())));
        return outputs;
    }

    /**
     * What becomes of a theme entry: {@code copied}, {@code pattern}, {@code functions}, {@code skipped} or
     * {@code folder} (a folder entry the run accepts); anything else stops the run, naming the entry.
     */
    private static String themeEntryKind(String relative, boolean directory) throws IOException {
        String path = directory && relative.endsWith("/") ? relative.substring(0, relative.length() - 1) : relative;
        int slash = path.indexOf('/');
        String root = slash < 0 ? path : path.substring(0, slash);
        if (directory) {
            if (THEME_FOLDERS.contains(root) || (root.equals(THEME_PATTERNS) && slash < 0)) {
                return "folder";
            }
        } else if (slash < 0) {
            if (THEME_FILES.contains(path)) {
                return "copied";
            }
            if (THEME_SKIPPED.contains(path)) {
                return "skipped";
            }
            if (path.equals(FUNCTIONS)) {
                return "functions";
            }
        } else if (THEME_FOLDERS.contains(root)) {
            return "copied";
        } else if (root.equals(THEME_PATTERNS) && path.indexOf('/', slash + 1) < 0 && plainPatternName(path)) {
            return "pattern";
        }
        throw new IOException("the default theme holds " + THEME_SOURCE + relative
                + ", which is not a file or folder the conversion knows");
    }

    /** Whether {@code patterns/<name>.php} has a name of lower-case letters, digits and dashes. */
    private static boolean plainPatternName(String path) {
        String file = path.substring(THEME_PATTERNS.length() + 1);
        if (!file.endsWith(".php") || file.length() == ".php".length()) {
            return false;
        }
        for (int i = 0; i < file.length() - ".php".length(); i++) {
            char c = file.charAt(i);
            if (!((c >= 'a' && c <= 'z') || (c >= '0' && c <= '9') || c == '-')) {
                return false;
            }
        }
        return true;
    }

    // ---- reading the archive --------------------------------------------------------------------------------------

    static Map<String, byte[]> build(Path zip, String sha256) throws IOException {
        checkArchive(zip, sha256);
        Map<String, byte[]> sources = new TreeMap<>();
        Set<String> present = new HashSet<>();
        read(zip, sources, present);
        return outputs(sources, present);
    }

    private static void checkArchive(Path zip, String sha256) throws IOException {
        if (sha256 == null || sha256.length() != 64 || !lowerHex(sha256)) {
            throw new IOException("the expected SHA-256 must be 64 lower-case hex digits");
        }
        String actual = sha256(zip);
        if (!actual.equals(sha256)) {
            throw new IOException("SHA-256 mismatch for " + zip + ": expected " + sha256 + ", got " + actual);
        }
    }

    private static void read(Path zip, Map<String, byte[]> sources, Set<String> present) throws IOException {
        int entries = 0;
        long bytes = 0;
        byte[] buffer = new byte[64 * 1024];
        try (ZipInputStream in = new ZipInputStream(Files.newInputStream(zip))) {
            for (ZipEntry entry = in.getNextEntry(); entry != null; entry = in.getNextEntry()) {
                if (++entries > MAX_ENTRIES) {
                    throw new IOException("the archive " + zip + " holds more than " + MAX_ENTRIES + " entries");
                }
                String name = entry.getName();
                checkName(zip, name);
                if (!name.startsWith(SOURCE) || entry.isDirectory()) {
                    continue;
                }
                String relative = name.substring(SOURCE.length());
                if (!present.add(relative)) {
                    throw new IOException("the archive " + zip + " holds " + name + " twice");
                }
                boolean wanted = wanted(relative);
                ByteArrayOutputStream content = wanted ? new ByteArrayOutputStream() : null;
                for (int n = in.read(buffer); n >= 0; n = in.read(buffer)) {
                    bytes += n;
                    if (bytes > MAX_BYTES) {
                        throw new IOException(
                                "the archive " + zip + " holds more than " + MAX_BYTES + " bytes under " + SOURCE);
                    }
                    if (content != null) {
                        content.write(buffer, 0, n);
                    }
                }
                if (content != null) {
                    sources.put(relative, content.toByteArray());
                }
            }
        }
    }

    private static void checkName(Path zip, String name) throws IOException {
        boolean bad = name.isEmpty()
                || name.startsWith("/")
                || name.indexOf('\\') >= 0
                || name.indexOf('\0') >= 0
                || (name.length() > 1 && name.charAt(1) == ':');
        for (String segment : name.split("/", -1)) {
            if (segment.equals("..") || segment.equals(".")) {
                bad = true;
            }
        }
        if (bad) {
            throw new IOException("the archive " + zip + " holds the unsafe entry name " + name);
        }
    }

    private static boolean wanted(String relative) {
        return blockDir(relative) != null
                || iconFile(relative) != null
                || relative.equals(MANIFEST)
                || relative.equals(SOCIAL)
                || relative.equals(MEDIA)
                || relative.equals(PATTERNS)
                || CORE_THEME_FILES.contains(relative)
                || patternFile(relative);
    }

    /** Whether {@code relative} is a file directly in {@code block-patterns/}. */
    private static boolean patternFile(String relative) {
        return relative.startsWith(PATTERN_FOLDER)
                && relative.endsWith(".php")
                && relative.indexOf('/', PATTERN_FOLDER.length()) < 0;
    }

    /** The block directory of {@code blocks/<name>/block.json}, else null. */
    private static String blockDir(String relative) {
        String prefix = "blocks/";
        String suffix = "/block.json";
        if (!relative.startsWith(prefix) || !relative.endsWith(suffix)) {
            return null;
        }
        String dir = relative.substring(prefix.length(), relative.length() - suffix.length());
        return dir.isEmpty() || dir.indexOf('/') >= 0 ? null : dir;
    }

    /** The file name of {@code images/icon-library/<file>.svg}, else null. */
    private static String iconFile(String relative) {
        String prefix = "images/icon-library/";
        if (!relative.startsWith(prefix) || !relative.endsWith(".svg")) {
            return null;
        }
        String file = relative.substring(prefix.length());
        return file.indexOf('/') >= 0 ? null : file;
    }

    // ---- building the outputs -------------------------------------------------------------------------------------

    private static Map<String, byte[]> outputs(Map<String, byte[]> sources, Set<String> present) throws IOException {
        Map<String, byte[]> outputs = new TreeMap<>();
        List<String> blocks = new ArrayList<>();
        for (Map.Entry<String, byte[]> source : sources.entrySet()) {
            String relative = source.getKey();
            String dir = blockDir(relative);
            String icon = iconFile(relative);
            if (dir != null) {
                requirePlainName(relative, dir);
                blocks.add(dir);
            } else if (icon != null) {
                requirePlainName(relative, icon.substring(0, icon.length() - ".svg".length()));
            } else {
                continue;
            }
            outputs.put("wp-includes/" + relative, source.getValue());
        }
        if (blocks.isEmpty()) {
            throw new IOException("the archive holds no " + SOURCE + "blocks/<name>/block.json");
        }
        for (String file : CORE_THEME_FILES) {
            byte[] bytes = sources.get(file);
            if (bytes == null) {
                throw new IOException("the archive holds no " + SOURCE + file);
            }
            outputs.put("wp-includes/" + file, bytes);
        }
        outputs.put("data/icons.json", utf8(Json.write(Php.iconManifest(SOURCE + MANIFEST, text(sources, MANIFEST)))));
        outputs.put(
                "data/social-services.json",
                utf8(Json.write(Php.socialServices(SOURCE + SOCIAL, text(sources, SOCIAL)))));
        outputs.put("data/playlist-templates.html", utf8(Php.playlistTemplates(SOURCE + MEDIA, text(sources, MEDIA))));
        outputs.put("data/style-handles.json", utf8(Json.write(styleHandles(blocks, present))));
        outputs.put("data/block-order.json", utf8(Json.write(blockOrder(blocks, present))));
        Php.Registration registration = Php.registration(SOURCE + PATTERNS, text(sources, PATTERNS));
        outputs.put("data/core-patterns.json", utf8(Json.write(corePatterns(registration.patterns(), sources))));
        outputs.put("data/core-pattern-categories.json", utf8(Json.write(registration.categories())));
        return outputs;
    }

    /**
     * The listed core patterns, each named {@code core/<name>} with the fields of its file's array in the file's
     * order. A name listed twice keeps its first place, as {@code register_block_pattern} replaces in place.
     */
    private static List<Object> corePatterns(List<String> names, Map<String, byte[]> sources) throws IOException {
        Map<String, Object> patterns = new LinkedHashMap<>();
        for (String name : names) {
            String relative = PATTERN_FOLDER + name + ".php";
            requirePlainName(relative, name);
            Object value = Php.evaluatePattern(SOURCE + relative, text(sources, relative));
            if (!(value instanceof Map<?, ?> fields)) {
                throw new IOException(SOURCE + relative + ": the core pattern file does not return an array");
            }
            Map<String, Object> pattern = new LinkedHashMap<>();
            pattern.put("name", "core/" + name);
            for (Map.Entry<?, ?> field : fields.entrySet()) {
                String key = (String) field.getKey();
                Object item = field.getValue();
                boolean text = PATTERN_TEXTS.contains(key) && item instanceof String;
                boolean list = PATTERN_LISTS.contains(key)
                        && item instanceof List<?> values
                        && values.stream().allMatch(String.class::isInstance);
                if (!text && !list) {
                    throw new IOException(SOURCE + relative + ": the core pattern field " + key
                            + " is not one the extractor knows, or not of its kind");
                }
                pattern.put(key, item);
            }
            if (!(pattern.get("title") instanceof String) || !(pattern.get("content") instanceof String)) {
                throw new IOException(SOURCE + relative + ": the core pattern has no title or no content");
            }
            patterns.put(name, pattern);
        }
        return new ArrayList<>(patterns.values());
    }

    /**
     * The core block names in the order WordPress registers them at {@code init}: {@link #FIRST_BLOCKS} first, then the
     * blocks that have a {@code blocks/<name>.php} (rendered on the server), then the others, each group in byte order
     * of the folder name.
     */
    private static List<String> blockOrder(List<String> blocks, Set<String> present) throws IOException {
        List<String> dirs = new ArrayList<>(blocks);
        dirs.sort(null);
        List<String> first = new ArrayList<>();
        List<String> server = new ArrayList<>();
        List<String> others = new ArrayList<>();
        for (String dir : dirs) {
            if (FIRST_BLOCKS.contains(dir)) {
                continue;
            }
            (present.contains("blocks/" + dir + ".php") ? server : others).add("core/" + dir);
        }
        for (String dir : FIRST_BLOCKS) {
            if (!dirs.contains(dir)) {
                throw new IOException("the archive holds no " + SOURCE + "blocks/" + dir + "/block.json");
            }
            first.add("core/" + dir);
        }
        List<String> order = new ArrayList<>(first);
        order.addAll(server);
        order.addAll(others);
        return order;
    }

    private static void requirePlainName(String relative, String name) throws IOException {
        boolean plain = !name.isEmpty();
        for (int i = 0; i < name.length(); i++) {
            char c = name.charAt(i);
            if (!((c >= 'a' && c <= 'z') || (c >= '0' && c <= '9') || c == '-')) {
                plain = false;
            }
        }
        if (!plain) {
            throw new IOException("unexpected file name " + SOURCE + relative);
        }
    }

    private static Map<String, Object> styleHandles(List<String> blocks, Set<String> present) throws IOException {
        List<Object> perBlock = new ArrayList<>();
        for (String dir : blocks) {
            for (String kind : KINDS) {
                String file = "blocks/" + dir + "/" + kind + ".min.css";
                Map<String, Object> handle = new LinkedHashMap<>();
                handle.put("handle", "wp-block-" + dir + (kind.equals("style") ? "" : "-" + kind));
                handle.put("block", "core/" + dir);
                handle.put("kind", kind);
                handle.put("path", present.contains(file) ? "wp-includes/" + file : null);
                perBlock.add(handle);
            }
        }
        List<Object> shared = new ArrayList<>();
        for (List<String> row : SHARED) {
            if (!present.contains(row.get(1))) {
                throw new IOException("the archive holds no " + SOURCE + row.get(1) + " for " + row.get(0));
            }
            Map<String, Object> handle = new LinkedHashMap<>();
            handle.put("handle", row.get(0));
            handle.put("block", null);
            handle.put("kind", "shared");
            handle.put("path", "wp-includes/" + row.get(1));
            shared.add(handle);
        }
        Map<String, Object> all = new LinkedHashMap<>();
        all.put("blocks", perBlock);
        all.put("shared", shared);
        return all;
    }

    private static String text(Map<String, byte[]> sources, String relative) throws IOException {
        byte[] bytes = sources.get(relative);
        if (bytes == null) {
            throw new IOException("the archive holds no " + SOURCE + relative);
        }
        return decode(SOURCE + relative, bytes);
    }

    private static String decode(String name, byte[] bytes) throws IOException {
        try {
            return StandardCharsets.UTF_8
                    .newDecoder()
                    .onMalformedInput(CodingErrorAction.REPORT)
                    .onUnmappableCharacter(CodingErrorAction.REPORT)
                    .decode(ByteBuffer.wrap(bytes))
                    .toString();
        } catch (CharacterCodingException e) {
            throw new IOException(name + " is not UTF-8", e);
        }
    }

    private static byte[] utf8(String text) {
        return text.getBytes(StandardCharsets.UTF_8);
    }

    // ---- sums and writing -----------------------------------------------------------------------------------------

    static Map<String, String> sums(Map<String, byte[]> outputs) {
        Map<String, String> sums = new TreeMap<>();
        outputs.forEach((path, bytes) -> sums.put(path, HexFormat.of().formatHex(digest().digest(bytes))));
        return sums;
    }

    static Map<String, String> parseSums(Path file) throws IOException {
        if (!Files.isRegularFile(file)) {
            throw new IOException("no expected sums file " + file + "; a new release starts with --write-sums");
        }
        Map<String, String> sums = new TreeMap<>();
        for (String raw : Files.readAllLines(file, StandardCharsets.US_ASCII)) {
            String line = raw.strip();
            if (line.isEmpty() || line.startsWith("#")) {
                continue;
            }
            int space = line.indexOf("  ");
            String sum = space == 64 ? line.substring(0, 64) : "";
            String path = space == 64 ? line.substring(66) : "";
            if (!lowerHex(sum) || sum.isEmpty() || path.isEmpty() || sums.put(path, sum) != null) {
                throw new IOException(file + ": a line must be '<sha256>  <path>', each path once: " + line);
            }
        }
        return sums;
    }

    private static String difference(Map<String, String> expected, Map<String, String> actual, Path file) {
        List<String> lines = new ArrayList<>();
        for (String path : expected.keySet()) {
            if (!actual.containsKey(path)) {
                lines.add("missing " + path);
            } else if (!actual.get(path).equals(expected.get(path))) {
                lines.add("changed " + path);
            }
        }
        for (String path : actual.keySet()) {
            if (!expected.containsKey(path)) {
                lines.add("unexpected " + path);
            }
        }
        int shown = Math.min(lines.size(), 10);
        return "the extracted files differ from " + file + " (" + lines.size() + " paths): "
                + String.join(", ", lines.subList(0, shown)) + (shown < lines.size() ? ", ..." : "");
    }

    /**
     * Writes {@code outputs} under {@code root} of {@code outDir}, with {@link #INDEX} when {@code index} is set: the
     * tree is built beside its final place and moved there whole.
     */
    private static void write(Map<String, byte[]> outputs, Path outDir, String root, boolean index) throws IOException {
        Path base = outDir.toAbsolutePath().normalize();
        Path target = base;
        for (String segment : root.split("/")) {
            target = target.resolve(segment);
        }
        Path staging = target.resolveSibling(target.getFileName() + ".partial");
        deleteTree(staging);
        StringBuilder list = new StringBuilder();
        for (Map.Entry<String, byte[]> output : outputs.entrySet()) {
            Path file = staging.resolve(output.getKey()).normalize();
            if (!file.startsWith(staging)) {
                throw new IOException("the output path " + output.getKey() + " lies outside " + staging);
            }
            Files.createDirectories(file.getParent());
            Files.write(file, output.getValue());
            list.append(output.getKey()).append('\n');
        }
        if (index) {
            Files.writeString(staging.resolve(INDEX), list, StandardCharsets.UTF_8);
        }
        deleteTree(target);
        try {
            Files.move(staging, target, StandardCopyOption.ATOMIC_MOVE);
        } catch (AtomicMoveNotSupportedException e) {
            Files.move(staging, target);
        }
    }

    private static void deleteTree(Path tree) throws IOException {
        if (!Files.exists(tree)) {
            return;
        }
        List<Path> paths;
        try (Stream<Path> walk = Files.walk(tree)) {
            paths = walk.sorted(Comparator.reverseOrder()).toList();
        }
        for (Path path : paths) {
            Files.delete(path);
        }
    }

    static String sha256(Path file) throws IOException {
        MessageDigest digest = digest();
        try (InputStream in = new DigestInputStream(Files.newInputStream(file), digest)) {
            in.transferTo(OutputStream.nullOutputStream());
        }
        return HexFormat.of().formatHex(digest.digest());
    }

    private static MessageDigest digest() {
        try {
            return MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    private static boolean lowerHex(String text) {
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if (!((c >= '0' && c <= '9') || (c >= 'a' && c <= 'f'))) {
                return false;
            }
        }
        return true;
    }

    // ---- the PHP literal reader -----------------------------------------------------------------------------------

    /**
     * A fail-closed reader of the literal PHP the three data sources are written in, of the core patterns'
     * registration function, and a closed evaluator of pattern files. Arrays become
     * {@code LinkedHashMap<String, Object>} (keyed) or {@code List<Object>} (a list, or empty), strings stay strings.
     */
    static final class Php {

        private final String file;
        private final String src;
        private int pos;

        private Php(String file, String src) {
            this.file = file;
            this.src = src;
        }

        /** The manifest: {@code <?php}, comments, the direct-access guard, {@code return array(...);}, the end. */
        static Object iconManifest(String file, String src) throws IOException {
            Php php = new Php(file, src);
            if (!src.startsWith("<?php") || src.length() == 5 || !space(src.charAt(5))) {
                throw php.fail("the file does not open with <?php");
            }
            php.pos = 5;
            php.word("if");
            php.token("(");
            php.token("!");
            php.word("defined");
            php.token("(");
            php.string("ABSPATH");
            php.token(")");
            php.token(")");
            php.token("{");
            php.word("die");
            php.token("(");
            php.quoted();
            php.token(")");
            php.token(";");
            php.token("}");
            php.word("return");
            Object manifest = php.array(0);
            php.token(";");
            php.trivia();
            if (php.pos != src.length()) {
                throw php.fail("unexpected PHP after the array");
            }
            return manifest;
        }

        /** The social services: the {@code $services_data} array of the services function. */
        static Object socialServices(String file, String src) throws IOException {
            Php php = new Php(file, src);
            int function = php.unique(SOCIAL_ANCHOR);
            int start = src.indexOf(SOCIAL_ARRAY, function);
            if (start < 0) {
                php.pos = function;
                throw php.fail("no " + SOCIAL_ARRAY + " after " + SOCIAL_ANCHOR);
            }
            php.pos = start + "$services_data".length();
            php.token("=");
            Object services = php.array(0);
            php.token(";");
            // the one statement that may follow: the filter call, which leaves the array as it is without a callback
            php.variable("$services_data");
            php.token("=");
            php.word("apply_filters");
            php.token("(");
            php.string(SOCIAL_FILTER);
            php.token(",");
            php.variable("$services_data");
            php.token(")");
            php.token(";");
            return services;
        }

        /** The playlist templates: the output of the function's inline text and its {@code printf} calls. */
        static String playlistTemplates(String file, String src) throws IOException {
            Php php = new Php(file, src);
            php.pos = php.unique(PLAYLIST_ANCHOR) + PLAYLIST_ANCHOR.length();
            php.token("?>");
            StringBuilder out = new StringBuilder();
            while (true) {
                php.newlineAfterClose();
                int open = src.indexOf("<?", php.pos);
                if (open < 0) {
                    throw php.fail("no <?php closes the inline text");
                }
                out.append(src, php.pos, open);
                php.pos = open;
                if (!src.startsWith("<?php", open) || open + 5 >= src.length() || !space(src.charAt(open + 5))) {
                    throw php.fail("an open tag other than <?php");
                }
                php.pos = open + 5;
                php.trivia();
                if (php.at("}")) {
                    return out.toString();
                }
                php.word("printf");
                php.token("(");
                php.word("_x");
                php.token("(");
                String format = php.quoted();
                php.token(",");
                php.quoted();
                php.token(")");
                php.token(",");
                String argument = php.quoted();
                php.token(")");
                php.trivia();
                if (php.at(";")) {
                    php.pos++;
                }
                php.token("?>");
                out.append(php.printf(format, argument));
            }
        }

        /** The core pattern names, in the list's order, and the core categories, in registration order. */
        record Registration(List<String> patterns, List<Object> categories) {}

        /**
         * The body of the core patterns' registration function, in its exact shape: the support check, the literal
         * list of names, the loop that requires, marks and registers each file, then the category registrations. Any
         * other statement, or another name for a variable the shape uses twice, stops the extraction.
         */
        static Registration registration(String file, String src) throws IOException {
            Php php = new Php(file, src);
            php.pos = php.unique(PATTERNS_ANCHOR) + PATTERNS_ANCHOR.length();
            String support = php.anyVariable();
            php.token("=");
            php.word("get_theme_support");
            php.token("(");
            php.string("core-block-patterns");
            php.token(")");
            php.token(";");
            php.word("if");
            php.token("(");
            php.variable(support);
            php.token(")");
            php.token("{");
            String list = php.anyVariable();
            php.token("=");
            php.trivia();
            int at = php.pos;
            Object names = php.array(0);
            if (!(names instanceof List<?> items)
                    || items.isEmpty()
                    || !items.stream().allMatch(String.class::isInstance)) {
                php.pos = at;
                throw php.fail("the pattern names are not a list of texts");
            }
            php.token(";");
            php.word("foreach");
            php.token("(");
            php.variable(list);
            php.word("as");
            String each = php.anyVariable();
            php.token(")");
            php.token("{");
            String pattern = php.anyVariable();
            php.token("=");
            php.word("require");
            php.word("__DIR__");
            php.token(".");
            php.string("/" + PATTERN_FOLDER);
            php.token(".");
            php.variable(each);
            php.token(".");
            php.string(".php");
            php.token(";");
            php.variable(pattern);
            php.token("[");
            php.string("source");
            php.token("]");
            php.token("=");
            php.string("core");
            php.token(";");
            php.word("register_block_pattern");
            php.token("(");
            php.string("core/");
            php.token(".");
            php.variable(each);
            php.token(",");
            php.variable(pattern);
            php.token(")");
            php.token(";");
            php.token("}");
            php.token("}");
            Map<String, Object> categories = new LinkedHashMap<>();
            while (true) {
                php.trivia();
                if (php.at("}")) {
                    break;
                }
                php.word("register_block_pattern_category");
                php.token("(");
                php.trivia();
                int start = php.pos;
                String name = php.quoted();
                if (name.isEmpty()) {
                    php.pos = start;
                    throw php.fail("an empty category name");
                }
                php.token(",");
                php.word("array");
                php.token("(");
                php.string("label");
                php.token("=>");
                php.word("_x");
                php.token("(");
                String label = php.quoted();
                php.token(",");
                php.quoted();
                php.token(")");
                php.token(",");
                php.string("description");
                php.token("=>");
                php.word("__");
                php.token("(");
                String description = php.quoted();
                php.token(")");
                php.trivia();
                if (php.at(",")) {
                    php.pos++;
                }
                php.token(")");
                php.token(")");
                php.token(";");
                Map<String, Object> category = new LinkedHashMap<>();
                category.put("name", name);
                category.put("label", label);
                category.put("description", description);
                categories.put(name, category);
            }
            if (categories.isEmpty()) {
                throw php.fail("no category is registered");
            }
            List<String> patterns = new ArrayList<>();
            for (Object name : (List<?>) names) {
                patterns.add((String) name);
            }
            return new Registration(List.copyOf(patterns), new ArrayList<>(categories.values()));
        }

        /**
         * See {@link CoreAssetExtraction#defaultThemeDeclaration}; {@code themeFiles}, when given, are the converted
         * theme's files, which a style or editor style must name.
         */
        static String declaration(String file, String src, Set<String> themeFiles) throws IOException {
            Php php = new Php(file, src);
            if (!src.startsWith("<?php") || src.length() == 5 || !space(src.charAt(5))) {
                throw php.fail("the file does not open with <?php");
            }
            php.pos = 5;
            Declaration declaration = new Declaration(themeFiles);
            Set<String> defined = new HashSet<>();
            Set<String> unhooked = new LinkedHashSet<>();
            while (true) {
                php.trivia();
                if (php.pos == src.length()) {
                    break;
                }
                if (!php.atWord("if")) {
                    throw php.fail("unsupported PHP " + quote(php.peek()));
                }
                php.word("if");
                php.token("(");
                php.token("!");
                php.word("function_exists");
                php.token("(");
                php.trivia();
                int guard = php.pos;
                String name = php.quoted();
                php.token(")");
                php.token(")");
                php.token(":");
                if (!defined.add(name)) {
                    php.pos = guard;
                    throw php.fail("the function " + quote(name) + " is guarded twice");
                }
                php.word("function");
                php.trivia();
                int at = php.pos;
                String function = php.identifier();
                if (!function.equals(name)) {
                    php.pos = at;
                    throw php.fail("the guard names " + quote(name) + " but the function is " + quote(function));
                }
                php.token("(");
                php.token(")");
                php.token("{");
                int body = php.pos;
                int close = php.skipBody();
                php.word("endif");
                php.token(";");
                php.trivia();
                if (!php.atWord("add_action")) {
                    unhooked.add(name);
                    continue;
                }
                php.word("add_action");
                php.token("(");
                php.trivia();
                int hookAt = php.pos;
                String hook = php.quoted();
                php.token(",");
                php.trivia();
                int callbackAt = php.pos;
                String hooked = php.quoted();
                php.token(")");
                php.token(";");
                int after = php.pos;
                if (!HOOK_CALLS.containsKey(hook)) {
                    php.pos = hookAt;
                    throw php.fail("a hook outside the recorded shape " + quote(hook));
                }
                if (!hooked.equals(name)) {
                    php.pos = callbackAt;
                    throw php.fail("add_action names " + quote(hooked) + " after the function " + quote(name));
                }
                php.pos = body;
                php.body(hook, close, declaration);
                php.pos = after;
            }
            for (Map.Entry<String, String> source : declaration.callbacks.entrySet()) {
                if (!unhooked.remove(source.getValue())) {
                    throw new IOException(file + ": the binding source " + quote(source.getKey())
                            + " names the callback " + quote(source.getValue())
                            + ", which is not a guarded function of the file without a hook");
                }
            }
            if (!unhooked.isEmpty()) {
                throw new IOException(file + ": the guarded function "
                        + quote(unhooked.iterator().next()) + " is never hooked and no binding source names it");
            }
            return Json.write(declaration.json());
        }

        /** What the hooked functions register, in call order. */
        private static final class Declaration {

            final Set<String> themeFiles;
            final List<Object> supports = new ArrayList<>();
            final List<Object> editorStyles = new ArrayList<>();
            final Map<String, Map<String, Object>> styles = new LinkedHashMap<>();
            final List<Object> blockStyles = new ArrayList<>();
            final List<Object> categories = new ArrayList<>();
            final Map<String, String> callbacks = new LinkedHashMap<>();

            Declaration(Set<String> themeFiles) {
                this.themeFiles = themeFiles;
            }

            Map<String, Object> json() {
                Map<String, Object> json = new LinkedHashMap<>();
                json.put("version", 1);
                json.put("supports", supports);
                json.put("editorStyles", editorStyles);
                json.put("styles", new ArrayList<>(styles.values()));
                json.put("blockStyles", blockStyles);
                json.put("patternCategories", categories);
                json.put("bindingSources", new ArrayList<>(callbacks.keySet()));
                return json;
            }
        }

        /**
         * The end of a function body that starts at the position (after its opening brace): the offset of its
         * closing brace; the position is left after it. Texts and comments are passed over; a heredoc, a closing tag,
         * a backtick or an attribute stops.
         */
        private int skipBody() throws IOException {
            int depth = 1;
            while (pos < src.length()) {
                char c = src.charAt(pos);
                if (c == '\'' || c == '"') {
                    int start = pos;
                    pos++;
                    while (pos < src.length() && src.charAt(pos) != c) {
                        pos += src.charAt(pos) == '\\' ? 2 : 1;
                    }
                    if (pos >= src.length()) {
                        pos = start;
                        throw fail("an unterminated string");
                    }
                    pos++;
                } else if (src.startsWith("//", pos) || (c == '#' && !src.startsWith("#[", pos))) {
                    while (pos < src.length() && src.charAt(pos) != '\n' && src.charAt(pos) != '\r') {
                        if (src.startsWith("?>", pos)) {
                            throw fail("a closing tag inside a line comment");
                        }
                        pos++;
                    }
                } else if (src.startsWith("/*", pos)) {
                    int end = src.indexOf("*/", pos + 2);
                    if (end < 0) {
                        throw fail("an unterminated comment");
                    }
                    pos = end + 2;
                } else if (src.startsWith("<<<", pos) || src.startsWith("?>", pos) || c == '`' || c == '#') {
                    throw fail("unsupported PHP " + quote(peek()));
                } else {
                    if (c == '{') {
                        depth++;
                    } else if (c == '}' && --depth == 0) {
                        pos++;
                        return pos - 1;
                    }
                    pos++;
                }
            }
            throw fail("a function body that does not end");
        }

        /** The statements of a hooked function's body, from the position to its closing brace at {@code close}. */
        private void body(String hook, int close, Declaration declaration) throws IOException {
            Map<String, String> variables = new HashMap<>();
            int statements = 0;
            while (true) {
                trivia();
                if (pos == close) {
                    break;
                }
                int start = pos;
                String name = identifier();
                if (name.startsWith("$")) {
                    if (!hook.equals("wp_enqueue_scripts")
                            || !(name.equals("$suffix") || name.equals("$src"))
                            || variables.containsKey(name)) {
                        pos = start;
                        throw fail("a variable outside the recorded shape " + quote(peek()));
                    }
                    token("=");
                    variables.put(name, name.equals("$suffix") ? debugSuffix() : path(variables));
                } else if (!HOOK_CALLS.get(hook).contains(name)) {
                    pos = start;
                    throw fail("a call outside the recorded shape of the " + hook + " hook " + quote(name));
                } else {
                    token("(");
                    call(name, variables, declaration);
                    token(")");
                }
                token(";");
                statements++;
                if (pos > close) {
                    pos = start;
                    throw fail("a statement past the end of the function");
                }
            }
            if (statements == 0) {
                throw fail("a hooked function that registers nothing");
            }
        }

        /** The arguments of one call of the recorded shape, up to its closing parenthesis. */
        private void call(String name, Map<String, String> variables, Declaration declaration) throws IOException {
            switch (name) {
                case "add_theme_support" -> {
                    trivia();
                    int at = pos;
                    String feature = quoted();
                    if (!feature.equals("post-formats")) {
                        pos = at;
                        throw fail("a theme support outside the recorded shape " + quote(feature));
                    }
                    token(",");
                    trivia();
                    if (!atWord("array")) {
                        throw fail("unsupported PHP " + quote(peek()));
                    }
                    at = pos;
                    Object formats = array(0);
                    if (!(formats instanceof List<?> list) || !list.stream().allMatch(String.class::isInstance)) {
                        pos = at;
                        throw fail("post formats that are not a list of texts " + quote(peek()));
                    }
                    declaration.supports.add(List.of(feature, formats));
                }
                case "add_editor_style" -> declaration.editorStyles.add(themeFile(quoted(), declaration));
                case "wp_enqueue_style" -> {
                    trivia();
                    int at = pos;
                    String handle = quoted();
                    if (declaration.styles.containsKey(handle)) {
                        pos = at;
                        throw fail("the style " + quote(handle) + " is enqueued twice");
                    }
                    token(",");
                    word("get_parent_theme_file_uri");
                    token("(");
                    String file = path(variables);
                    token(")");
                    token(",");
                    word("array");
                    token("(");
                    trivia();
                    if (!at(")")) {
                        throw fail("style dependencies outside the recorded shape " + quote(peek()));
                    }
                    token(")");
                    token(",");
                    trivia();
                    if (!atWord("wp_get_theme")) {
                        throw fail("a style version other than the active theme's " + quote(peek()));
                    }
                    word("wp_get_theme");
                    token("(");
                    token(")");
                    token("->");
                    word("get");
                    token("(");
                    string("Version");
                    token(")");
                    Map<String, Object> style = new LinkedHashMap<>();
                    style.put("handle", handle);
                    style.put("src", themeFile(file, declaration));
                    declaration.styles.put(handle, style);
                }
                case "wp_style_add_data" -> {
                    trivia();
                    int at = pos;
                    String handle = quoted();
                    Map<String, Object> style = declaration.styles.get(handle);
                    if (style == null) {
                        pos = at;
                        throw fail("style data of a handle never enqueued " + quote(handle));
                    }
                    token(",");
                    trivia();
                    at = pos;
                    String key = quoted();
                    if (!key.equals("path")) {
                        pos = at;
                        throw fail("a style data key other than 'path' " + quote(key));
                    }
                    token(",");
                    word("get_parent_theme_file_path");
                    token("(");
                    trivia();
                    at = pos;
                    String file = path(variables);
                    token(")");
                    if (!file.equals(style.get("src"))) {
                        pos = at;
                        throw fail("a file to inline other than the style's own " + quote(file));
                    }
                    style.put("path", true);
                }
                case "register_block_style" -> {
                    String block = quoted();
                    token(",");
                    Map<String, Object> options = options(Set.of("name", "label"), Set.of("inline_style"));
                    Map<String, Object> style = new LinkedHashMap<>();
                    style.put("block", block);
                    style.put("name", options.get("name"));
                    style.put("label", options.get("label"));
                    if (options.containsKey("inline_style")) {
                        style.put("inlineStyle", options.get("inline_style"));
                    }
                    declaration.blockStyles.add(style);
                }
                case "register_block_pattern_category" -> {
                    String category = quoted();
                    token(",");
                    Map<String, Object> options = options(Set.of("label"), Set.of("description"));
                    Map<String, Object> entry = new LinkedHashMap<>();
                    entry.put("name", category);
                    entry.put("label", options.get("label"));
                    if (options.containsKey("description")) {
                        entry.put("description", options.get("description"));
                    }
                    declaration.categories.add(entry);
                }
                case "register_block_bindings_source" -> {
                    trivia();
                    int at = pos;
                    String source = quoted();
                    if (!source.equals(FORMAT_SOURCE) || declaration.callbacks.containsKey(source)) {
                        pos = at;
                        throw fail("a binding source QuarkWord does not provide, or registered twice " + quote(source));
                    }
                    token(",");
                    Map<String, Object> options = options(Set.of("label", "get_value_callback"), Set.of());
                    declaration.callbacks.put(source, (String) options.get("get_value_callback"));
                }
                default -> throw new IllegalStateException(name);
            }
            trivia();
            if (at(",")) {
                pos++;
            }
        }

        /** {@code SCRIPT_DEBUG ? '<a>' : '<b>'}: {@code <b>}, as {@code SCRIPT_DEBUG} is false. */
        private String debugSuffix() throws IOException {
            trivia();
            if (!atWord("SCRIPT_DEBUG")) {
                throw fail("a suffix other than SCRIPT_DEBUG's " + quote(peek()));
            }
            word("SCRIPT_DEBUG");
            token("?");
            quoted();
            token(":");
            return quoted();
        }

        /** Single-quoted texts and the variables assigned so far, joined by {@code .}. */
        private String path(Map<String, String> variables) throws IOException {
            StringBuilder value = new StringBuilder();
            while (true) {
                trivia();
                if (at("'")) {
                    value.append(quoted());
                } else if (at("$")) {
                    int start = pos;
                    String variable = identifier();
                    if (!variables.containsKey(variable)) {
                        pos = start;
                        throw fail("a variable outside the recorded shape " + quote(peek()));
                    }
                    value.append(variables.get(variable));
                } else {
                    throw fail("unsupported PHP " + quote(peek()));
                }
                trivia();
                if (!at(".")) {
                    return value.toString();
                }
                pos++;
            }
        }

        /** A file of the theme a style names: a plain relative path, not PHP, among the converted files if known. */
        private String themeFile(String file, Declaration declaration) throws IOException {
            boolean plain = !file.isEmpty() && !file.endsWith(".php") && !file.startsWith("qute/");
            for (String segment : file.split("/", -1)) {
                plain &= !segment.isEmpty() && !segment.equals(".") && !segment.equals("..");
            }
            for (int i = 0; i < file.length(); i++) {
                char c = file.charAt(i);
                plain &= (c >= 'a' && c <= 'z')
                        || (c >= 'A' && c <= 'Z')
                        || (c >= '0' && c <= '9')
                        || "-._/".indexOf(c) >= 0;
            }
            if (!plain || (declaration.themeFiles != null && !declaration.themeFiles.contains(file))) {
                throw fail("a style file that is not a file of the converted theme " + quote(file));
            }
            return file;
        }

        /**
         * {@code array( 'key' => <text>, ... )} with every key of {@code required} and others only from
         * {@code optional}, each once.
         */
        private Map<String, Object> options(Set<String> required, Set<String> optional) throws IOException {
            word("array");
            token("(");
            Map<String, Object> options = new LinkedHashMap<>();
            while (true) {
                trivia();
                if (at(")")) {
                    pos++;
                    break;
                }
                int at = pos;
                String key = quoted();
                if (!(required.contains(key) || optional.contains(key)) || options.containsKey(key)) {
                    pos = at;
                    throw fail("an option outside the recorded shape, or given twice " + quote(key));
                }
                token("=>");
                options.put(key, text());
                trivia();
                if (at(",")) {
                    pos++;
                } else if (!at(")")) {
                    throw fail("unsupported PHP " + quote(peek()));
                }
            }
            for (String key : required) {
                if (!options.containsKey(key)) {
                    throw fail("an option of the recorded shape is missing: " + quote(key));
                }
            }
            return options;
        }

        /** A single-quoted text, or {@code __} or {@code _x} of literals (English). */
        private String text() throws IOException {
            trivia();
            if (at("'")) {
                return quoted();
            }
            if (atWord("__") || atWord("_x")) {
                boolean context = atWord("_x");
                word(context ? "_x" : "__");
                token("(");
                String text = translated(context);
                token(")");
                return text;
            }
            throw fail("unsupported PHP " + quote(peek()));
        }

        /** See {@link CoreAssetExtraction#evaluatePattern}. */
        static Object evaluatePattern(String file, String src) throws IOException {
            Php php = new Php(file, src);
            if (!src.startsWith("<?php") || src.length() == 5 || !space(src.charAt(5))) {
                throw php.fail("the file does not open with <?php");
            }
            php.pos = 5;
            StringBuilder out = new StringBuilder();
            Object returned = null;
            while (true) {
                php.trivia();
                if (php.pos == src.length()) {
                    break;
                }
                if (returned != null) {
                    throw php.fail("PHP after the return");
                }
                if (php.at("?>")) {
                    php.pos += 2;
                    php.newlineAfterClose();
                    int open = src.indexOf("<?", php.pos);
                    if (open < 0) {
                        out.append(src, php.pos, src.length());
                        php.pos = src.length();
                        break;
                    }
                    out.append(src, php.pos, open);
                    php.pos = open;
                    if (!src.startsWith("<?php", open) || open + 5 >= src.length() || !space(src.charAt(open + 5))) {
                        throw php.fail("an open tag other than <?php");
                    }
                    php.pos = open + 5;
                } else if (php.atWord("return")) {
                    if (!out.isEmpty()) {
                        throw php.fail("a file that prints text and returns a value");
                    }
                    php.word("return");
                    php.trivia();
                    if (!php.atWord("array")) {
                        throw php.fail("a return of something other than an array");
                    }
                    returned = php.evalArray(0);
                    php.token(";");
                } else {
                    php.statement(out);
                }
            }
            return returned != null ? returned : out.toString();
        }

        /** One statement that prints: {@code echo}, {@code esc_html_e}, {@code esc_attr_e} or {@code printf}. */
        private void statement(StringBuilder out) throws IOException {
            int start = pos;
            String name = identifier();
            switch (name) {
                case "echo" -> out.append(expression());
                case "esc_html_e", "esc_attr_e" -> {
                    token("(");
                    String text = translated(false);
                    token(")");
                    out.append(escape(text));
                }
                case "printf" -> {
                    token("(");
                    String format = expression();
                    List<String> arguments = new ArrayList<>();
                    trivia();
                    while (at(",")) {
                        pos++;
                        arguments.add(expression());
                        trivia();
                    }
                    token(")");
                    out.append(format(format, arguments));
                }
                default -> {
                    pos = start;
                    throw fail("unsupported PHP " + quote(name));
                }
            }
            trivia();
            if (at(";")) {
                pos++;
            } else if (!at("?>")) {
                throw fail("unsupported PHP after a statement");
            }
        }

        /** A concatenation of texts and of values of the closed call set. */
        private String expression() throws IOException {
            StringBuilder value = new StringBuilder(term());
            trivia();
            while (at(".") && !at("..")) {
                pos++;
                value.append(term());
                trivia();
            }
            return value.toString();
        }

        private String term() throws IOException {
            trivia();
            if (at("'")) {
                return quoted();
            }
            int start = pos;
            String name = identifier();
            switch (name) {
                case "__", "_x" -> {
                    token("(");
                    String text = translated(name.equals("_x"));
                    token(")");
                    return text;
                }
                case "esc_html__", "esc_attr__", "esc_html_x", "esc_attr_x" -> {
                    token("(");
                    String text = translated(name.endsWith("_x"));
                    token(")");
                    return escape(text);
                }
                case "esc_html", "esc_attr" -> {
                    token("(");
                    String text = expression();
                    token(")");
                    return escape(text);
                }
                case "esc_url" -> {
                    token("(");
                    String url = url();
                    token(")");
                    return url;
                }
                case "wp_kses_post" -> {
                    token("(");
                    trivia();
                    int at = pos;
                    String text = expression();
                    token(")");
                    return ksesPost(text, at);
                }
                default -> {
                    pos = start;
                    throw fail("unsupported PHP " + quote(name));
                }
            }
        }

        /**
         * The argument of {@code esc_url}: {@code get_template_directory_uri()} with an optional literal tail, or a
         * text that is an {@code http(s)} URL of URL-safe characters, neither holding an encoded line break
         * ({@code %0a}, {@code %0d}, which {@code esc_url} strips); both stay as they are, the call becoming
         * {@value CoreAssetExtraction#TEMPLATE_URI}.
         */
        private String url() throws IOException {
            trivia();
            int start = pos;
            if (atWord("get_template_directory_uri")) {
                word("get_template_directory_uri");
                token("(");
                token(")");
                trivia();
                String tail = "";
                if (at(".")) {
                    pos++;
                    trivia();
                    int at = pos;
                    tail = quoted();
                    if (!tail.startsWith("/") || !urlSafe(tail) || lineBreak(tail)) {
                        pos = at;
                        throw fail("a template URL tail that is not a URL-safe path");
                    }
                }
                return TEMPLATE_URI + tail;
            }
            String url = expression();
            if (!(url.startsWith("https://") || url.startsWith("http://")) || !urlSafe(url) || lineBreak(url)) {
                pos = start;
                throw fail("esc_url over something other than an http(s) URL of URL-safe characters");
            }
            return url;
        }

        /** Whether a URL holds an encoded line break, which {@code esc_url} strips. */
        private static boolean lineBreak(String url) {
            String lower = url.toLowerCase(Locale.ROOT);
            return lower.contains("%0a") || lower.contains("%0d");
        }

        private static boolean urlSafe(String url) {
            for (int i = 0; i < url.length(); i++) {
                char c = url.charAt(i);
                boolean safe = (c >= 'a' && c <= 'z')
                        || (c >= 'A' && c <= 'Z')
                        || (c >= '0' && c <= '9')
                        || "-._~:/?#@!$()*+,;=%".indexOf(c) >= 0;
                if (!safe) {
                    return false;
                }
            }
            return true;
        }

        /** The text of a translation call's literal arguments: the text, a context for {@code _x}, a text domain. */
        private String translated(boolean context) throws IOException {
            String text = quoted();
            if (context) {
                token(",");
                quoted();
            }
            trivia();
            if (at(",")) {
                pos++;
                quoted();
            }
            return text;
        }

        /** WordPress's {@code esc_html} and {@code esc_attr} of a valid UTF-8 text. */
        private String escape(String text) throws IOException {
            StringBuilder out = new StringBuilder(text.length());
            for (int i = 0; i < text.length(); i++) {
                char c = text.charAt(i);
                switch (c) {
                    case '<' -> out.append("&lt;");
                    case '>' -> out.append("&gt;");
                    case '"' -> out.append("&quot;");
                    case '\'' -> out.append("&#039;");
                    case '&' -> {
                        int end = entityEnd(text, i);
                        if (end < 0) {
                            out.append("&amp;");
                        } else {
                            out.append(text, i, end);
                            i = end - 1;
                        }
                    }
                    default -> out.append(c);
                }
            }
            return out.toString();
        }

        /** Named entities WordPress keeps as they are when it escapes. */
        private static final Set<String> ENTITIES = Set.of(
                "amp", "lt", "gt", "quot", "nbsp", "hellip", "mdash", "ndash", "lsquo", "rsquo", "ldquo", "rdquo",
                "copy", "reg", "trade", "middot", "bull", "times");

        /**
         * The end of the entity at {@code at}, or -1 when the {@code &} starts none; an entity WordPress might
         * rewrite (another name, a number written with leading zeros, or a code point WordPress does not keep) stops
         * the extraction.
         */
        private int entityEnd(String text, int at) throws IOException {
            int semicolon = text.indexOf(';', at);
            if (semicolon < 0 || semicolon - at > 12) {
                return -1;
            }
            String body = text.substring(at + 1, semicolon);
            if (ENTITIES.contains(body)) {
                return semicolon + 1;
            }
            boolean name = !body.isEmpty();
            for (int i = 0; i < body.length(); i++) {
                char c = body.charAt(i);
                if (!((c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z') || (c >= '0' && c <= '9') || c == '#')) {
                    name = false;
                }
            }
            if (!name) {
                return -1;
            }
            if (body.matches("#[1-9][0-9]{0,6}") && validUnicode(Integer.parseInt(body.substring(1)))) {
                return semicolon + 1;
            }
            throw fail("an entity the evaluator does not know: &" + body + ";");
        }

        /** The code points WordPress keeps as numeric entities; it rewrites the others as text. */
        private static boolean validUnicode(int code) {
            return code == 0x9
                    || code == 0xA
                    || code == 0xD
                    || (code >= 0x20 && code <= 0xD7FF)
                    || (code >= 0xE000 && code <= 0xFFFD)
                    || (code >= 0x10000 && code <= 0x10FFFF);
        }

        /**
         * {@code wp_kses_post} of a text whose tags are only {@code strong}, {@code em}, {@code sub}, {@code sup},
         * {@code cite}, {@code br} written {@code <br>} or {@code <br />} ({@code <br/>} WordPress rewrites),
         * {@code span} with a {@code lang} of two or three letters, and links whose {@code href} is {@code #} or an
         * {@code http(s)} URL, with an optional {@code rel="nofollow"}: such a text stays as it is; anything else stops
         * the extraction.
         */
        private String ksesPost(String text, int at) throws IOException {
            int i = 0;
            while (i < text.length()) {
                char c = text.charAt(i);
                if (c == '>') {
                    pos = at;
                    throw fail("wp_kses_post over a stray >");
                }
                if (c == '&' && entityEnd(text, i) < 0) {
                    pos = at;
                    throw fail("wp_kses_post over a bare &");
                }
                if (c != '<') {
                    i++;
                    continue;
                }
                int end = text.indexOf('>', i);
                String tag = end < 0 ? "" : text.substring(i, end + 1);
                if (!plainTag(tag)) {
                    pos = at;
                    throw fail("wp_kses_post over a tag the evaluator does not know: " + quote(tag));
                }
                i = end + 1;
            }
            return text;
        }

        private static boolean plainTag(String tag) {
            if (tag.matches("</?(strong|em|sub|sup|cite)>|<br>|<br />|</a>|</span>|<span lang=\"[a-z]{2,3}\">")) {
                return true;
            }
            String open = "<a href=\"";
            if (!tag.startsWith(open)) {
                return false;
            }
            int close = tag.indexOf('"', open.length());
            if (close < 0) {
                return false;
            }
            String href = tag.substring(open.length(), close);
            String rest = tag.substring(close + 1);
            return (href.equals("#") || href.startsWith("https://") || href.startsWith("http://"))
                    && urlSafe(href)
                    && (rest.equals(">") || rest.equals(" rel=\"nofollow\">"));
        }

        /** PHP's {@code printf} formats {@code %s}, {@code %n$s} and {@code %%}; every argument is used. */
        private String format(String format, List<String> arguments) throws IOException {
            StringBuilder out = new StringBuilder();
            Set<Integer> used = new HashSet<>();
            int next = 0;
            for (int i = 0; i < format.length(); i++) {
                char c = format.charAt(i);
                if (c != '%') {
                    out.append(c);
                    continue;
                }
                if (format.startsWith("%%", i)) {
                    out.append('%');
                    i++;
                    continue;
                }
                int index;
                int end;
                if (format.startsWith("%s", i)) {
                    index = next++;
                    end = i + 2;
                } else {
                    int dollar = format.indexOf("$s", i);
                    String digits = dollar < 0 ? "" : format.substring(i + 1, dollar);
                    if (!digits.matches("[1-9][0-9]?")) {
                        throw fail("a printf format other than %s and %n$s");
                    }
                    index = Integer.parseInt(digits) - 1;
                    end = dollar + 2;
                }
                if (index >= arguments.size()) {
                    throw fail("a printf format that uses an argument it is not given");
                }
                out.append(arguments.get(index));
                used.add(index);
                i = end - 1;
            }
            if (used.size() != arguments.size()) {
                throw fail("a printf argument the format does not use");
            }
            return out.toString();
        }

        /** An {@code array(...)} whose values are evaluated expressions or arrays; keys as {@link #array}. */
        private Object evalArray(int depth) throws IOException {
            if (depth >= MAX_DEPTH) {
                throw fail("arrays nested deeper than " + MAX_DEPTH);
            }
            word("array");
            token("(");
            Map<String, Object> keyed = new LinkedHashMap<>();
            List<Object> list = new ArrayList<>();
            while (true) {
                trivia();
                if (at(")")) {
                    pos++;
                    break;
                }
                int start = pos;
                Object item = atWord("array") ? evalArray(depth + 1) : expression();
                trivia();
                if (at("=>")) {
                    if (!(item instanceof String key) || src.charAt(start) != '\'' || !list.isEmpty()) {
                        pos = start;
                        throw fail("an array key that is not a single-quoted string, or a mixed array");
                    }
                    if (integerLike(key) || keyed.containsKey(key)) {
                        pos = start;
                        throw fail("an integer-like or repeated array key");
                    }
                    pos += 2;
                    trivia();
                    keyed.put(key, atWord("array") ? evalArray(depth + 1) : expression());
                } else if (!keyed.isEmpty()) {
                    pos = start;
                    throw fail("a mixed array");
                } else {
                    list.add(item);
                }
                trivia();
                if (at(",")) {
                    pos++;
                } else if (!at(")")) {
                    throw fail("unsupported PHP " + quote(peek()));
                }
            }
            return keyed.isEmpty() ? list : keyed;
        }

        /** Any variable name, {@code $} included. */
        private String anyVariable() throws IOException {
            trivia();
            int start = pos;
            if (!at("$")) {
                throw fail("expected a variable");
            }
            pos++;
            while (pos < src.length() && identifier(src.charAt(pos))) {
                pos++;
            }
            if (pos == start + 1) {
                pos = start;
                throw fail("expected a variable");
            }
            return src.substring(start, pos);
        }

        /** The word (identifier or variable) at the position, consumed; empty when none. */
        private String identifier() throws IOException {
            trivia();
            int start = pos;
            if (at("$")) {
                pos++;
            }
            while (pos < src.length() && identifier(src.charAt(pos))) {
                pos++;
            }
            if (pos == start) {
                throw fail("unsupported PHP " + quote(peek()));
            }
            return src.substring(start, pos);
        }

        /** A few characters at the position, to name an unexpected token. */
        private String peek() {
            return src.substring(pos, Math.min(src.length(), pos + 12));
        }

        private static String quote(String token) {
            return "'" + (token.length() > 40 ? token.substring(0, 40) + "..." : token) + "'";
        }

        private int unique(String anchor) throws IOException {
            int at = src.indexOf(anchor);
            if (at < 0 || src.indexOf(anchor, at + 1) >= 0) {
                pos = Math.max(at, 0);
                throw fail("the anchor " + anchor + (at < 0 ? " is missing" : " occurs more than once"));
            }
            return at;
        }

        /** PHP drops one newline ({@code \n}, {@code \r\n} or {@code \r}) directly after {@code ?>}. */
        private void newlineAfterClose() {
            if (src.startsWith("\r\n", pos)) {
                pos += 2;
            } else if (pos < src.length() && (src.charAt(pos) == '\n' || src.charAt(pos) == '\r')) {
                pos++;
            }
        }

        private String printf(String format, String argument) throws IOException {
            StringBuilder out = new StringBuilder();
            int uses = 0;
            for (int i = 0; i < format.length(); i++) {
                char c = format.charAt(i);
                if (c != '%') {
                    out.append(c);
                } else if (format.startsWith("%%", i)) {
                    out.append('%');
                    i++;
                } else if (format.startsWith("%s", i)) {
                    out.append(argument);
                    uses++;
                    i++;
                } else {
                    throw fail("a printf format other than %s");
                }
            }
            if (uses != 1) {
                throw fail("a printf format that does not use its one argument once");
            }
            return out.toString();
        }

        private Object value(int depth) throws IOException {
            trivia();
            if (at("'")) {
                return quoted();
            }
            if (atWord("array")) {
                return array(depth);
            }
            if (atWord("_x")) {
                word("_x");
                token("(");
                String text = quoted();
                token(",");
                quoted();
                token(")");
                return text;
            }
            throw fail("unsupported PHP");
        }

        private Object array(int depth) throws IOException {
            if (depth >= MAX_DEPTH) {
                throw fail("arrays nested deeper than " + MAX_DEPTH);
            }
            word("array");
            token("(");
            Map<String, Object> keyed = new LinkedHashMap<>();
            List<Object> list = new ArrayList<>();
            while (true) {
                trivia();
                if (at(")")) {
                    pos++;
                    break;
                }
                int start = pos;
                Object item = value(depth + 1);
                trivia();
                if (at("=>")) {
                    if (!(item instanceof String key) || src.charAt(start) != '\'' || !list.isEmpty()) {
                        pos = start;
                        throw fail("an array key that is not a single-quoted string, or a mixed array");
                    }
                    if (integerLike(key) || keyed.containsKey(key)) {
                        pos = start;
                        throw fail("an integer-like or repeated array key");
                    }
                    pos += 2;
                    keyed.put(key, value(depth + 1));
                } else if (!keyed.isEmpty()) {
                    pos = start;
                    throw fail("a mixed array");
                } else {
                    list.add(item);
                }
                trivia();
                if (at(",")) {
                    pos++;
                } else if (!at(")")) {
                    throw fail("unsupported PHP");
                }
            }
            return keyed.isEmpty() ? list : keyed;
        }

        private static boolean integerLike(String key) {
            String digits = key.startsWith("-") ? key.substring(1) : key;
            if (digits.isEmpty() || digits.length() > 19) {
                return false;
            }
            for (int i = 0; i < digits.length(); i++) {
                if (digits.charAt(i) < '0' || digits.charAt(i) > '9') {
                    return false;
                }
            }
            return digits.equals("0") ? !key.startsWith("-") : digits.charAt(0) != '0';
        }

        /** A single-quoted string: {@code \\} and {@code \'} are escapes, every other character is itself. */
        private String quoted() throws IOException {
            trivia();
            if (!at("'")) {
                throw fail("expected a single-quoted string");
            }
            int start = pos;
            pos++;
            StringBuilder text = new StringBuilder();
            while (pos < src.length()) {
                char c = src.charAt(pos);
                if (c == '\\'
                        && pos + 1 < src.length()
                        && (src.charAt(pos + 1) == '\\' || src.charAt(pos + 1) == '\'')) {
                    text.append(src.charAt(pos + 1));
                    pos += 2;
                } else if (c == '\'') {
                    pos++;
                    return text.toString();
                } else {
                    text.append(c);
                    pos++;
                }
            }
            pos = start;
            throw fail("an unterminated string");
        }

        private void string(String expected) throws IOException {
            int start = pos;
            if (!quoted().equals(expected)) {
                pos = start;
                throw fail("expected '" + expected + "'");
            }
        }

        /** Skips white space, {@code //} comments (which must not hold {@code ?>}) and block comments. */
        private void trivia() throws IOException {
            while (pos < src.length()) {
                char c = src.charAt(pos);
                if (space(c)) {
                    pos++;
                } else if (src.startsWith("//", pos)) {
                    while (pos < src.length() && src.charAt(pos) != '\n' && src.charAt(pos) != '\r') {
                        if (src.startsWith("?>", pos)) {
                            throw fail("a closing tag inside a line comment");
                        }
                        pos++;
                    }
                } else if (src.startsWith("/*", pos)) {
                    int end = src.indexOf("*/", pos + 2);
                    if (end < 0) {
                        throw fail("an unterminated comment");
                    }
                    pos = end + 2;
                } else {
                    return;
                }
            }
        }

        private boolean at(String token) {
            return src.startsWith(token, pos);
        }

        private boolean atWord(String word) {
            return at(word) && (pos + word.length() >= src.length() || !identifier(src.charAt(pos + word.length())));
        }

        private void token(String token) throws IOException {
            trivia();
            if (!at(token)) {
                throw fail("expected " + token);
            }
            pos += token.length();
        }

        private void variable(String name) throws IOException {
            trivia();
            if (!atWord(name)) {
                throw fail("expected " + name);
            }
            pos += name.length();
        }

        private void word(String word) throws IOException {
            trivia();
            if (!atWord(word)) {
                throw fail("expected " + word);
            }
            pos += word.length();
        }

        private static boolean space(char c) {
            return c == ' ' || c == '\t' || c == '\n' || c == '\r';
        }

        private static boolean identifier(char c) {
            return c == '_' || (c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z') || (c >= '0' && c <= '9') || c > 0x7f;
        }

        private IOException fail(String what) {
            return new IOException(file + ": " + what + " at offset " + pos);
        }
    }

    // ---- JSON -----------------------------------------------------------------------------------------------------

    /** Writes maps, lists, strings, integers, booleans and null as JSON, two spaces per level, with a final newline. */
    static final class Json {

        private Json() {}

        static String write(Object value) {
            StringBuilder out = new StringBuilder();
            write(out, value, 0);
            return out.append('\n').toString();
        }

        private static void write(StringBuilder out, Object value, int level) {
            if (value == null) {
                out.append("null");
            } else if (value instanceof String text) {
                string(out, text);
            } else if (value instanceof Integer || value instanceof Boolean) {
                out.append(value);
            } else if (value instanceof Map<?, ?> map) {
                if (map.isEmpty()) {
                    out.append("{}");
                    return;
                }
                out.append('{');
                String separator = "\n";
                for (Map.Entry<?, ?> entry : map.entrySet()) {
                    out.append(separator);
                    indent(out, level + 1);
                    string(out, (String) entry.getKey());
                    out.append(": ");
                    write(out, entry.getValue(), level + 1);
                    separator = ",\n";
                }
                out.append('\n');
                indent(out, level);
                out.append('}');
            } else if (value instanceof List<?> list) {
                if (list.isEmpty()) {
                    out.append("[]");
                    return;
                }
                out.append('[');
                String separator = "\n";
                for (Object item : list) {
                    out.append(separator);
                    indent(out, level + 1);
                    write(out, item, level + 1);
                    separator = ",\n";
                }
                out.append('\n');
                indent(out, level);
                out.append(']');
            } else {
                throw new IllegalArgumentException("not a JSON value: " + value.getClass());
            }
        }

        private static void indent(StringBuilder out, int level) {
            out.append("  ".repeat(level));
        }

        private static void string(StringBuilder out, String text) {
            out.append('"');
            for (int i = 0; i < text.length(); i++) {
                char c = text.charAt(i);
                switch (c) {
                    case '"' -> out.append("\\\"");
                    case '\\' -> out.append("\\\\");
                    case '\n' -> out.append("\\n");
                    case '\r' -> out.append("\\r");
                    case '\t' -> out.append("\\t");
                    default -> {
                        if (c < 0x20 || c == '\u2028' || c == '\u2029') {
                            out.append(String.format("\\u%04x", (int) c));
                        } else {
                            out.append(c);
                        }
                    }
                }
            }
            out.append('"');
        }
    }
}
