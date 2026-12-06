package com.okfkit.core;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Format ve ekip kuralları testleri (kayma kontrolü kapalı; o DriftDetectorTest'te). */
class ValidatorTest {

    @TempDir
    Path tmp;

    private final Validator validator =
            new Validator(Clock.fixed(Instant.parse("2026-12-06T10:00:00Z"), ZoneOffset.UTC), new DriftDetector());

    private void write(String path, String content) throws IOException {
        Path p = tmp.resolve("okf").resolve(path);
        Files.createDirectories(p.getParent());
        Files.writeString(p, content, StandardCharsets.UTF_8);
    }

    private Validator.Result validate() {
        return validator.validate(Settings.defaults(tmp.resolve("okf")).withDriftCheck(false));
    }

    private List<String> rules(Validator.Result result) {
        return result.findings().stream().map(Finding::rule).toList();
    }

    @Test
    void validBundleHasNoFindings() throws IOException {
        write("index.md", "# Paket\n* [A](/a.md) - aciklama\n");
        write("a.md", "---\ntype: Decision\ntitle: A\ndescription: aciklama\ntimestamp: 2026-12-06T12:00:00+03:00\n---\nGovde\n");
        Validator.Result result = validate();
        assertTrue(result.findings().isEmpty(), result.findings().toString());
        assertEquals(1, result.bundle().concepts().size());
        assertFalse(result.failed("ERROR"));
    }

    @Test
    void missingTypeIsS2() throws IOException {
        write("index.md", "# P\n* [A](/a.md)\n");
        write("a.md", "---\ntitle: A\ndescription: d\n---\n");
        Validator.Result result = validate();
        assertTrue(rules(result).contains("OKF-S2"));
        assertTrue(result.failed("ERROR"));
        assertFalse(result.failed("NONE"));
    }

    @Test
    void brokenYamlIsS1() throws IOException {
        write("index.md", "# P\n");
        write("a.md", "---\ntype: Decision\nthis line is not yaml\n---\n");
        assertTrue(rules(validate()).contains("OKF-S1"));
    }

    @Test
    void typeVocabularyIsReadFromIndexFrontmatter() throws IOException {
        write("index.md", "---\nx-okfkit-types: [Decision]\n---\n# P\n* [A](/a.md)\n");
        write("a.md", "---\ntype: BusinessRule\ntitle: A\ndescription: d\n---\n");
        assertTrue(rules(validate()).contains("OKF-T1"));
    }

    @Test
    void conceptNotLinkedFromIndexIsT3() throws IOException {
        write("index.md", "# P\n");
        write("a.md", "---\ntype: Decision\ntitle: A\ndescription: d\n---\n");
        assertTrue(rules(validate()).contains("OKF-T3"));
    }

    @Test
    void linksInsideCodeAreIgnored() throws IOException {
        write("index.md", "# P\n* [A](/a.md)\n");
        write("a.md", "---\ntype: Decision\ntitle: A\ndescription: d\n---\n```\n[x](/missing.md)\n```\n`[y](/missing2.md)`\n[z](/missing3.md)\n");
        List<Finding> t4 = validate().findings().stream().filter(f -> f.rule().equals("OKF-T4")).toList();
        assertEquals(1, t4.size(), t4.toString());
        assertTrue(t4.getFirst().message().contains("/missing3.md"));
    }

    @Test
    void logOrderAndFormatIsS3() throws IOException {
        write("index.md", "# P\n");
        write("log.md", "# Log\n## 2026-11-01\n* a\n## 2026-12-01\n* b\n");
        assertTrue(rules(validate()).contains("OKF-S3"));
    }

    @Test
    void staleAndOffsetlessTimestampWarn() throws IOException {
        write("index.md", "# P\n* [A](/a.md)\n");
        write("a.md", "---\ntype: Decision\ntitle: A\ndescription: d\ntimestamp: 2026-12-06T12:00:00\nstale_after: 2026-01-01\n---\n");
        List<String> rules = rules(validate());
        assertTrue(rules.contains("OKF-T5"));
        assertTrue(rules.contains("OKF-T6"));
    }

    @Test
    void missingLinkedCodeFileIsT7() throws IOException {
        write("index.md", "# P\n* [A](/a.md)\n");
        write("a.md", "---\ntype: Decision\ntitle: A\ndescription: d\nx-okfkit-code: [src/Missing.java]\n---\n");
        assertTrue(rules(validate()).contains("OKF-T7"));
    }

    @Test
    void indexGenerationKeepsHandWrittenTextAndIsIdempotent() throws IOException {
        write("index.md", "---\ntitle: P\n---\n# Paket\n\nElle yazilmis giris.\n");
        write("a.md", "---\ntype: Decision\ntitle: A\ndescription: aciklama\n---\n");
        IndexGenerator generator = new IndexGenerator();

        assertTrue(generator.write(Bundle.load(tmp.resolve("okf"))));
        String content = Files.readString(tmp.resolve("okf/index.md"));
        assertTrue(content.startsWith("---\ntitle: P\n---"));
        assertTrue(content.contains("Elle yazilmis giris."));
        assertTrue(content.contains("* [A](/a.md) - aciklama"));

        assertFalse(generator.write(Bundle.load(tmp.resolve("okf"))));
        assertTrue(generator.isUpToDate(Bundle.load(tmp.resolve("okf"))));
        assertTrue(validate().findings().isEmpty());
    }
}
