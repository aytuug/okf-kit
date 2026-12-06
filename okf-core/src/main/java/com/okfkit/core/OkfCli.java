package com.okfkit.core;

import java.io.IOException;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Komut satırı arayüzü. Maven plugin'i kullanamayan projeler için (ör. exec-maven-plugin ile).
 *
 * <pre>
 * java -jar okf-core.jar validate okf [--fail-on=ERROR|WARNING|NONE] [--project-root=.]
 *                                     [--types=A,B] [--required-fields=title,description]
 *                                     [--missing-frontmatter=WARNING|ERROR|NONE]
 *                                     [--base-ref=origin/main] [--drift-severity=WARNING|ERROR] [--no-drift]
 *                                     [--report=target/okf-report.md]
 * java -jar okf-core.jar index okf [--check]
 * </pre>
 * Çıkış kodu: 0 başarılı, 1 doğrulama başarısız / index güncel değil, 2 kullanım hatası.
 */
public final class OkfCli {

    private OkfCli() {}

    public static void main(String[] args) {
        System.exit(run(args, System.out, System.err));
    }

    public static int run(String[] args, PrintStream out, PrintStream err) {
        if (args.length < 2) {
            err.println("Kullanım: validate|index <paket-dizini> [seçenekler]");
            return 2;
        }
        String command = args[0];
        Path bundleDir = Path.of(args[1]);
        try {
            Map<String, String> options = parseOptions(Arrays.copyOfRange(args, 2, args.length));
            return switch (command) {
                case "validate" -> validate(bundleDir, options, out, err);
                case "index" -> index(bundleDir, options, out, err);
                default -> {
                    err.println("Bilinmeyen komut: " + command);
                    yield 2;
                }
            };
        } catch (IllegalArgumentException | IOException e) {
            err.println("[OKF] " + e.getMessage());
            return 2;
        }
    }

    static int validate(Path bundleDir, Map<String, String> options, PrintStream out, PrintStream err) throws IOException {
        Settings settings = Settings.defaults(bundleDir);
        if (options.containsKey("project-root")) settings = settings.withProjectRoot(Path.of(options.get("project-root")));
        if (options.containsKey("types")) settings = settings.withAllowedTypes(splitList(options.get("types")));
        if (options.containsKey("required-fields")) settings = settings.withRequiredFields(splitList(options.get("required-fields")));
        if (options.containsKey("missing-frontmatter")) {
            String v = options.get("missing-frontmatter").toUpperCase();
            settings = settings.withMissingFrontmatterSeverity(v.equals("NONE") ? null : Finding.Severity.valueOf(v));
        }
        if (options.containsKey("base-ref")) settings = settings.withBaseRef(options.get("base-ref"));
        if (options.containsKey("no-drift")) settings = settings.withDriftCheck(false);
        if (options.containsKey("drift-severity")) {
            settings = settings.withDriftSeverity(Finding.Severity.valueOf(options.get("drift-severity").toUpperCase()));
        }
        String failOn = options.getOrDefault("fail-on", "ERROR").toUpperCase();

        Validator.Result result = new Validator().validate(settings);
        for (String note : result.notes()) out.println("[OKF] Not: " + note);
        for (Finding f : result.findings()) {
            (f.severity() == Finding.Severity.ERROR ? err : out).println(f);
        }
        boolean failed = result.failed(failOn);
        out.printf("[OKF] Özet: %d konsept, %d hata, %d uyarı (failOn=%s) -> %s%n",
                result.bundle().concepts().size(), result.errorCount(), result.warningCount(), failOn,
                failed ? "BAŞARISIZ" : "BAŞARILI");

        if (options.containsKey("report")) {
            Path report = Path.of(options.get("report"));
            if (report.getParent() != null) Files.createDirectories(report.getParent());
            Files.writeString(report, result.markdownReport(failOn), StandardCharsets.UTF_8);
            out.println("[OKF] Rapor: " + report);
        }
        return failed ? 1 : 0;
    }

    static int index(Path bundleDir, Map<String, String> options, PrintStream out, PrintStream err) throws IOException {
        Bundle bundle = Bundle.load(bundleDir);
        IndexGenerator generator = new IndexGenerator();
        if (options.containsKey("check")) {
            if (generator.isUpToDate(bundle)) {
                out.println("[OKF] index.md güncel.");
                return 0;
            }
            err.println("[OKF] index.md güncel değil. Çalıştırın: mvn okf:index");
            return 1;
        }
        boolean changed = generator.write(bundle);
        out.println(changed ? "[OKF] index.md güncellendi (" + bundle.concepts().size() + " konsept)."
                            : "[OKF] index.md zaten güncel.");
        return 0;
    }

    private static Map<String, String> parseOptions(String[] args) {
        Map<String, String> m = new HashMap<>();
        for (String a : args) {
            if (!a.startsWith("--")) throw new IllegalArgumentException("Beklenmeyen argüman: " + a);
            String[] kv = a.substring(2).split("=", 2);
            m.put(kv[0], kv.length > 1 ? kv[1] : "true");
        }
        return m;
    }

    private static List<String> splitList(String s) {
        return s.isBlank() ? List.of() : Arrays.stream(s.split(",")).map(String::strip).filter(x -> !x.isEmpty()).toList();
    }
}
