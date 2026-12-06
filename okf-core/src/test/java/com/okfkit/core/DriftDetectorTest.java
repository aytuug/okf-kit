package com.okfkit.core;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Gerçek bir geçici git deposunda kayma senaryoları:
 * main dalında temiz bir paket, ardından bir özellik dalında farklı değişiklikler.
 */
class DriftDetectorTest {

    @TempDir
    Path repo;

    private void git(String... args) throws IOException, InterruptedException {
        List<String> cmd = new ArrayList<>(List.of("git", "-c", "user.email=t@t", "-c", "user.name=t"));
        cmd.addAll(List.of(args));
        Process p = new ProcessBuilder(cmd).directory(repo.toFile()).redirectErrorStream(true).start();
        p.getInputStream().transferTo(java.io.OutputStream.nullOutputStream());
        if (!p.waitFor(30, TimeUnit.SECONDS) || p.exitValue() != 0) {
            throw new IllegalStateException("git başarısız: " + cmd);
        }
    }

    private void write(String path, String content) throws IOException {
        Path p = repo.resolve(path);
        Files.createDirectories(p.getParent());
        Files.writeString(p, content, StandardCharsets.UTF_8);
    }

    private static final String CONCEPT = """
            ---
            type: IntegrationRule
            title: Inventory API İstemci Kuralları
            description: Inventory servisine yapılan çağrılarda uyulması gereken kurallar.
            timestamp: %s
            x-okfkit-code: [src/InventoryClient.java]
            ---
            %s
            """;

    /** main dalında temiz paket; ardından 'feature' dalına geçer. */
    private void setUpMainAndFeatureBranch() throws Exception {
        git("init", "-q", "-b", "main");
        write("okf/index.md", "# P\n* [Inventory](/inventory-api.md)\n");
        write("okf/log.md", "# Log\n\n## 2026-11-20\n\n* **Create**: paket\n");
        write("okf/inventory-api.md", CONCEPT.formatted("2026-11-20T10:00:00+03:00", "timeout: 3000 ms"));
        write("src/InventoryClient.java", "interface InventoryClient { /* timeout 3000 */ }\n");
        git("add", "-A");
        git("commit", "-q", "-m", "ilk");
        git("checkout", "-q", "-b", "feature");
    }

    private List<Finding> detect() {
        Settings settings = Settings.defaults(repo.resolve("okf")).withProjectRoot(repo).withBaseRef("main");
        return new DriftDetector().detect(Bundle.load(repo.resolve("okf")), settings).findings();
    }

    private List<String> rules(List<Finding> findings) {
        return findings.stream().map(Finding::rule).toList();
    }

    @Test
    void notAGitRepositoryIsReportedAsD0() throws Exception {
        write("okf/index.md", "# P\n");
        Settings settings = Settings.defaults(repo.resolve("okf")).withProjectRoot(repo)
                .withDriftSeverity(Finding.Severity.ERROR);
        List<Finding> findings = new DriftDetector().detect(Bundle.load(repo.resolve("okf")), settings).findings();
        assertEquals(List.of("OKF-D0"), rules(findings), findings.toString());
        assertEquals(Finding.Severity.ERROR, findings.getFirst().severity());
    }

    @Test
    void noChangesNoDrift() throws Exception {
        setUpMainAndFeatureBranch();
        assertTrue(detect().isEmpty());
    }

    @Test
    void codeChangedButConceptNotIsD1() throws Exception {
        setUpMainAndFeatureBranch();
        write("src/InventoryClient.java", "interface InventoryClient { /* timeout 5000 */ }\n");
        git("commit", "-q", "-am", "sadece kod");
        List<Finding> findings = detect();
        assertEquals(List.of("OKF-D1"), rules(findings), findings.toString());
    }

    @Test
    void uncommittedCodeChangeIsAlsoDetected() throws Exception {
        setUpMainAndFeatureBranch();
        write("src/InventoryClient.java", "interface InventoryClient { /* commit edilmedi */ }\n");
        assertEquals(List.of("OKF-D1"), rules(detect()));
    }

    @Test
    void conceptChangedWithoutTimestampAndLogIsD2AndD3() throws Exception {
        setUpMainAndFeatureBranch();
        write("src/InventoryClient.java", "interface InventoryClient { /* timeout 5000 */ }\n");
        write("okf/inventory-api.md", CONCEPT.formatted("2026-11-20T10:00:00+03:00", "timeout: 5000 ms"));
        git("commit", "-q", "-am", "kod + konsept ama timestamp/log yok");
        List<String> rules = rules(detect());
        assertTrue(rules.contains("OKF-D2"), rules.toString());
        assertTrue(rules.contains("OKF-D3"), rules.toString());
        assertTrue(!rules.contains("OKF-D1"), rules.toString());
    }

    @Test
    void codeConceptTimestampAndLogUpdatedIsClean() throws Exception {
        setUpMainAndFeatureBranch();
        write("src/InventoryClient.java", "interface InventoryClient { /* timeout 5000 */ }\n");
        write("okf/inventory-api.md", CONCEPT.formatted("2026-12-06T12:00:00+03:00", "timeout: 5000 ms"));
        write("okf/log.md", "# Log\n\n## 2026-12-06\n\n* **Update**: timeout 5000 ms\n\n## 2026-11-20\n\n* **Create**: paket\n");
        git("commit", "-q", "-am", "doğru değişiklik");
        assertTrue(detect().isEmpty(), detect().toString());
    }

    @Test
    void remoteRefFallsBackToLocalBranchAndSeverityIsConfigurable() throws Exception {
        setUpMainAndFeatureBranch();
        write("src/InventoryClient.java", "interface InventoryClient { /* timeout 5000 */ }\n");
        git("commit", "-q", "-am", "sadece kod");
        // Uzak depo yok: origin/main bulunamaz, yerel main kullanılmalı
        Settings settings = Settings.defaults(repo.resolve("okf")).withProjectRoot(repo)
                .withBaseRef("origin/main").withDriftSeverity(Finding.Severity.ERROR);
        DriftDetector.Report report = new DriftDetector().detect(Bundle.load(repo.resolve("okf")), settings);
        assertEquals(1, report.findings().size(), report.findings().toString());
        assertEquals(Finding.Severity.ERROR, report.findings().getFirst().severity());
        assertTrue(report.notes().getFirst().contains("main ("), report.notes().toString());
    }

    @Test
    void missingBaseBranchFallsBackToUncommittedChanges() throws Exception {
        setUpMainAndFeatureBranch();
        write("src/InventoryClient.java", "interface InventoryClient { /* degisti */ }\n");
        Settings settings = Settings.defaults(repo.resolve("okf")).withProjectRoot(repo).withBaseRef("origin/yok");
        DriftDetector.Report report = new DriftDetector().detect(Bundle.load(repo.resolve("okf")), settings);
        assertEquals(List.of("OKF-D0", "OKF-D1"), rules(report.findings()));
        assertTrue(report.findings().getFirst().message().contains("bulunamadı"), report.findings().toString());
    }
}
