package org.quarkword.wpcoreassets;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.jar.JarEntry;
import java.util.jar.JarFile;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

/** The packaged jar, as it is installed and distributed: its data files and its licence files. */
class PackagedJarIT {

    private static Path jar;

    @BeforeAll
    static void locateJar() {
        String property = System.getProperty("wpcoreassets.jar");
        assertThat(property)
                .as("the build passes the packaged jar as wpcoreassets.jar")
                .isNotBlank();
        jar = Path.of(property);
        assertThat(jar).isRegularFile();
    }

    @Test
    void dataFilesAreExactlyTheSumsFileAndTheIndexWithTheirExpectedBytes() throws IOException {
        Map<String, String> expected = ExpectedSums.read();
        Map<String, byte[]> data = new TreeMap<>();
        try (JarFile file = new JarFile(jar.toFile())) {
            for (JarEntry entry : file.stream().toList()) {
                if (!entry.isDirectory() && entry.getName().startsWith(ExpectedSums.ROOT)) {
                    try (InputStream in = file.getInputStream(entry)) {
                        data.put(entry.getName().substring(ExpectedSums.ROOT.length()), in.readAllBytes());
                    }
                }
            }
        }

        byte[] index = data.remove(ExpectedSums.INDEX);
        assertThat(index).as("index.txt").isNotNull();
        assertThat(ExpectedSums.indexLines(index)).containsExactlyElementsOf(expected.keySet());
        assertThat(data.keySet()).containsExactlyElementsOf(expected.keySet());
        List<String> mismatches = new ArrayList<>();
        data.forEach((path, bytes) -> {
            String actual = ExpectedSums.sha256(bytes);
            if (!actual.equals(expected.get(path))) {
                mismatches.add(path + " has " + actual + ", expected " + expected.get(path));
            }
        });
        assertThat(mismatches).isEmpty();
    }

    @Test
    void carriesTheLicenceAndTheNotice() throws IOException {
        Path repository = ExpectedSums.file().toAbsolutePath().getParent().getParent();
        try (JarFile file = new JarFile(jar.toFile())) {
            assertThat(entry(file, "META-INF/LICENSE")).isEqualTo(Files.readAllBytes(repository.resolve("LICENSE")));
            assertThat(entry(file, "META-INF/NOTICE")).isEqualTo(Files.readAllBytes(repository.resolve("NOTICE")));
        }
    }

    @Test
    void holdsNoClasses() throws IOException {
        try (JarFile file = new JarFile(jar.toFile())) {
            assertThat(file.stream().map(JarEntry::getName)).noneMatch(name -> name.endsWith(".class"));
        }
    }

    @Test
    void everyFileIsUnderTheDataRootOrMetaInf() throws IOException {
        try (JarFile file = new JarFile(jar.toFile())) {
            assertThat(file.stream().filter(entry -> !entry.isDirectory()).map(JarEntry::getName))
                    .allMatch(name -> name.startsWith(ExpectedSums.ROOT) || name.startsWith("META-INF/"));
        }
    }

    private static byte[] entry(JarFile file, String name) throws IOException {
        JarEntry entry = file.getJarEntry(name);
        assertThat(entry).as(name).isNotNull();
        try (InputStream in = file.getInputStream(entry)) {
            return in.readAllBytes();
        }
    }
}
