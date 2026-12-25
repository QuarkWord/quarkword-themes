package org.quarkword.wpcoreassets;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/** The extracted data, read from the class path as an application reads it. */
class JarContentsTest {

    @Test
    void indexListsExactlyTheFilesOfTheSumsFile() throws IOException {
        Map<String, String> expected = ExpectedSums.read();
        List<String> index = ExpectedSums.indexLines(resource(ExpectedSums.ROOT + ExpectedSums.INDEX));

        assertThat(index).isSorted().doesNotHaveDuplicates();
        assertThat(index).containsExactlyElementsOf(expected.keySet());
    }

    @Test
    void everyIndexedFileHasItsExpectedSum() throws IOException {
        Map<String, String> expected = ExpectedSums.read();
        List<String> index = ExpectedSums.indexLines(resource(ExpectedSums.ROOT + ExpectedSums.INDEX));

        List<String> mismatches = new ArrayList<>();
        for (String path : index) {
            String actual = ExpectedSums.sha256(resource(ExpectedSums.ROOT + path));
            if (!actual.equals(expected.get(path))) {
                mismatches.add(path + " has " + actual + ", expected " + expected.get(path));
            }
        }
        assertThat(mismatches).isEmpty();
    }

    @Test
    void holdsTheCoreBlocksTheIconsAndTheConvertedData() throws IOException {
        List<String> index = ExpectedSums.indexLines(resource(ExpectedSums.ROOT + ExpectedSums.INDEX));

        assertThat(index.stream()
                        .filter(path -> path.startsWith("wp-includes/blocks/") && path.endsWith("/block.json")))
                .hasSize(115)
                .contains("wp-includes/blocks/paragraph/block.json", "wp-includes/blocks/latest-posts/block.json");
        assertThat(index.stream().filter(path -> path.startsWith("wp-includes/images/icon-library/")))
                .hasSize(88)
                .allMatch(path -> path.endsWith(".svg"));
        assertThat(index)
                .contains(
                        "data/icons.json",
                        "data/social-services.json",
                        "data/playlist-templates.html",
                        "data/style-handles.json",
                        "data/block-order.json",
                        "data/core-patterns.json",
                        "data/core-pattern-categories.json");
    }

    @Test
    void holdsTheCoreThemeJsonAndItsTranslatablePaths() throws IOException {
        Map<String, String> expected = ExpectedSums.read();
        List<String> index = ExpectedSums.indexLines(resource(ExpectedSums.ROOT + ExpectedSums.INDEX));

        for (String path : List.of("wp-includes/theme.json", "wp-includes/theme-i18n.json")) {
            assertThat(index).as(path).contains(path);
            assertThat(expected).as(path).containsKey(path);
            assertThat(ExpectedSums.sha256(resource(ExpectedSums.ROOT + path)))
                    .as(path)
                    .isEqualTo(expected.get(path));
        }
    }

    private static byte[] resource(String name) throws IOException {
        try (InputStream in = JarContentsTest.class.getClassLoader().getResourceAsStream(name)) {
            assertThat(in).as("class-path resource %s", name).isNotNull();
            return in.readAllBytes();
        }
    }
}
