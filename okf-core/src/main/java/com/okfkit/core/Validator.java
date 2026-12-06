package com.okfkit.core;

import com.okfkit.core.Finding.Severity;

import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * OKF paketini doğrular. İş bilgisi içermez; her pakette aynı çalışır.
 *
 * <pre>
 * OKF-S1 ERROR    Frontmatter ayrıştırılabilir bir YAML eşlemesi olmalı
 * OKF-S2 ERROR    Frontmatter'da boş olmayan 'type' alanı olmalı
 * OKF-S3 ERROR    index.md / log.md kendi yapısına uymalı
 * OKF-T0 (ayar)   Ayrılmış olmayan .md dosyasında frontmatter yok (konsept sayılmaz)
 * OKF-T1 ERROR    type, izinli tip sözlüğünde olmalı
 * OKF-T2 WARNING  Zorunlu alanlar (varsayılan: title, description) dolu olmalı
 * OKF-T3 WARNING  Her konsept bir index.md'den link almalı
 * OKF-T4 WARNING  Paket içi linkler var olan dosyalara gitmeli
 * OKF-T5 WARNING  timestamp ISO 8601 olmalı, saat varsa UTC ofseti içermeli
 * OKF-T6 WARNING  stale_after tarihi geçmemiş olmalı
 * OKF-T7 ERROR    x-okfkit-code alanındaki kod dosyaları var olmalı
 * OKF-D1..D3      Kayma (drift) kontrolleri, bkz. {@link DriftDetector}
 * </pre>
 */
public final class Validator {

    public static final String TYPES_KEY = "x-okfkit-types";
    public static final String REQUIRED_FIELDS_KEY = "x-okfkit-required-fields";
    public static final String CODE_KEY = "x-okfkit-code";

    private static final Pattern LINK = Pattern.compile("\\[[^\\]]*\\]\\(([^)\\s]+)(?:\\s+\"[^\"]*\")?\\)");
    private static final Pattern INLINE_CODE = Pattern.compile("`[^`]*`");
    private static final Pattern H2 = Pattern.compile("^##\\s+(.+?)\\s*$");
    private static final Pattern ISO_DATE = Pattern.compile("^\\d{4}-\\d{2}-\\d{2}$");
    private static final Pattern ISO_DATETIME_WITH_OFFSET =
            Pattern.compile("^\\d{4}-\\d{2}-\\d{2}T\\d{2}:\\d{2}(:\\d{2}(\\.\\d+)?)?(Z|[+-]\\d{2}:\\d{2})$");

    private final Clock clock;
    private final DriftDetector driftDetector;

    public Validator() { this(Clock.systemDefaultZone(), new DriftDetector()); }

    public Validator(Clock clock, DriftDetector driftDetector) {
        this.clock = clock;
        this.driftDetector = driftDetector;
    }

    public Result validate(Settings settings) {
        Bundle bundle = Bundle.load(settings.bundleRoot());
        List<Finding> findings = new ArrayList<>();
        List<String> notes = new ArrayList<>();

        Bundle.Document rootIndex = bundle.rootIndex();
        List<String> types = settings.allowedTypes() != null ? settings.allowedTypes()
                : rootIndex != null ? rootIndex.frontmatter().list(TYPES_KEY) : List.of();
        List<String> requiredFields = settings.requiredFields() != null ? settings.requiredFields()
                : rootIndex != null && !rootIndex.frontmatter().list(REQUIRED_FIELDS_KEY).isEmpty()
                    ? rootIndex.frontmatter().list(REQUIRED_FIELDS_KEY)
                    : Settings.DEFAULT_REQUIRED_FIELDS;

        if (rootIndex == null) {
            findings.add(new Finding(Severity.WARNING, "OKF-T3", "/index.md",
                    "kök index.md yok; ajanlar paketin haritasını bulamaz"));
        }

        Map<Path, Set<Path>> indexLinks = new HashMap<>();
        for (Bundle.Document d : bundle.documents()) {
            if (d.name().equals(Bundle.INDEX)) {
                checkIndex(d, d == rootIndex, findings);
                indexLinks.put(d.path().getParent(), new HashSet<>(links(bundle, d).values()));
            } else if (d.name().equals(Bundle.LOG)) {
                checkLog(d, findings);
            } else {
                checkConcept(d, types, requiredFields, settings, findings);
            }
            checkBrokenLinks(bundle, d, findings);
        }
        checkIndexCoverage(bundle, indexLinks, findings);

        if (settings.driftCheck()) {
            DriftDetector.Report drift = driftDetector.detect(bundle, settings);
            findings.addAll(drift.findings());
            notes.addAll(drift.notes());
        }
        return new Result(bundle, findings, notes);
    }

    private void checkConcept(Bundle.Document d, List<String> types, List<String> requiredFields,
                              Settings settings, List<Finding> findings) {
        Frontmatter fm = d.frontmatter();
        if (!fm.present()) {
            if (settings.missingFrontmatterSeverity() != null) {
                findings.add(new Finding(settings.missingFrontmatterSeverity(), "OKF-T0", d.relativePath(),
                        "frontmatter yok; OKF'ye göre bu dosya konsept sayılmaz"));
            }
            return;
        }
        if (!fm.valid()) {
            for (String e : fm.errors()) {
                findings.add(new Finding(Severity.ERROR, "OKF-S1", d.relativePath(), "frontmatter geçersiz: " + e));
            }
            return;
        }
        String type = fm.string("type");
        if (type == null || type.isBlank()) {
            findings.add(new Finding(Severity.ERROR, "OKF-S2", d.relativePath(), "'type' alanı yok ya da boş"));
        } else if (!types.isEmpty() && !types.contains(type)) {
            findings.add(new Finding(Severity.ERROR, "OKF-T1", d.relativePath(),
                    "'" + type + "' izinli tip sözlüğünde yok " + types));
        }

        for (String field : requiredFields) {
            Object v = fm.data().get(field);
            if (v == null || (v instanceof String s && s.isBlank())) {
                findings.add(new Finding(Severity.WARNING, "OKF-T2", d.relativePath(), "'" + field + "' alanı boş"));
            }
        }

        String ts = fm.string("timestamp");
        if (ts != null && !ts.isBlank() && !ISO_DATE.matcher(ts).matches() && !ISO_DATETIME_WITH_OFFSET.matcher(ts).matches()) {
            findings.add(new Finding(Severity.WARNING, "OKF-T5", d.relativePath(),
                    "timestamp ISO 8601 değil ya da UTC ofseti yok: '" + ts + "' (ör. 2026-12-06T12:00:00+03:00)"));
        }

        String staleAfter = fm.string("stale_after");
        if (staleAfter != null && !staleAfter.isBlank()) {
            LocalDate date = parseDate(staleAfter);
            if (date != null && date.isBefore(LocalDate.now(clock))) {
                findings.add(new Finding(Severity.WARNING, "OKF-T6", d.relativePath(),
                        "stale_after (" + staleAfter + ") geçmiş; içerik gözden geçirilmeli"));
            }
        }

        for (String code : fm.list(CODE_KEY)) {
            if (!Files.exists(settings.projectRoot().resolve(code).normalize())) {
                findings.add(new Finding(Severity.ERROR, "OKF-T7", d.relativePath(),
                        CODE_KEY + " içindeki '" + code + "' dosyası yok (kod taşındı ya da silindi mi?)"));
            }
        }
    }

    private void checkIndex(Bundle.Document d, boolean isRoot, List<Finding> findings) {
        Frontmatter fm = d.frontmatter();
        if (fm.present() && !isRoot) {
            findings.add(new Finding(Severity.ERROR, "OKF-S3", d.relativePath(),
                    "alt dizindeki index.md frontmatter içeremez (yalnızca kök index.md içerebilir)"));
        }
        if (fm.present() && isRoot && !fm.valid()) {
            for (String e : fm.errors()) {
                findings.add(new Finding(Severity.ERROR, "OKF-S1", d.relativePath(), "frontmatter geçersiz: " + e));
            }
        }
    }

    private void checkLog(Bundle.Document d, List<Finding> findings) {
        if (d.frontmatter().present()) {
            findings.add(new Finding(Severity.ERROR, "OKF-S3", d.relativePath(), "log.md frontmatter içeremez"));
        }
        LocalDate previous = null;
        boolean inCodeBlock = false;
        for (String line : d.lines()) {
            if (line.stripLeading().startsWith("```")) { inCodeBlock = !inCodeBlock; continue; }
            if (inCodeBlock || !line.startsWith("## ")) continue;
            Matcher m = H2.matcher(line);
            String heading = m.matches() ? m.group(1) : line;
            LocalDate date = ISO_DATE.matcher(heading).matches() ? parseDate(heading) : null;
            if (date == null) {
                findings.add(new Finding(Severity.ERROR, "OKF-S3", d.relativePath(),
                        "tarih başlığı '## YYYY-MM-DD' biçiminde olmalı -> '" + line.strip() + "'"));
                continue;
            }
            if (previous != null && date.isAfter(previous)) {
                findings.add(new Finding(Severity.ERROR, "OKF-S3", d.relativePath(),
                        "tarihler en yeni en üstte olmalı: " + date + " başlığı " + previous + " başlığının altında"));
            }
            previous = date;
        }
    }

    private void checkBrokenLinks(Bundle bundle, Bundle.Document d, List<Finding> findings) {
        for (Map.Entry<String, Path> e : links(bundle, d).entrySet()) {
            if (!Files.exists(e.getValue())) {
                findings.add(new Finding(Severity.WARNING, "OKF-T4", d.relativePath(), "kırık link -> " + e.getKey()));
            }
        }
    }

    /** OKF-T3: her konsept kendi dizinindeki ya da bir üst dizindeki index.md'den link almalı. */
    private void checkIndexCoverage(Bundle bundle, Map<Path, Set<Path>> indexLinks, List<Finding> findings) {
        for (Bundle.Document concept : bundle.concepts()) {
            boolean linked = false;
            for (Path dir = concept.path().getParent(); dir != null && dir.startsWith(bundle.root()); dir = dir.getParent()) {
                Set<Path> targets = indexLinks.get(dir);
                if (targets != null && targets.contains(concept.path().normalize())) { linked = true; break; }
            }
            if (!linked) {
                findings.add(new Finding(Severity.WARNING, "OKF-T3", concept.relativePath(),
                        "hiçbir index.md bu konsepte link vermiyor (çözüm: mvn okf:index)"));
            }
        }
    }

    /** Dosyadaki paket içi linkler: link metni -> çözülmüş yol. Kod blokları ve dış linkler atlanır. */
    static Map<String, Path> links(Bundle bundle, Bundle.Document d) {
        Map<String, Path> result = new HashMap<>();
        boolean inCodeBlock = false;
        for (int i = d.frontmatter().bodyStart(); i < d.lines().size(); i++) {
            String line = d.lines().get(i);
            if (line.stripLeading().startsWith("```") || line.stripLeading().startsWith("~~~")) {
                inCodeBlock = !inCodeBlock;
                continue;
            }
            if (inCodeBlock || line.startsWith("    ")) continue;
            Matcher m = LINK.matcher(INLINE_CODE.matcher(line).replaceAll(""));
            while (m.find()) {
                String target = m.group(1);
                if (target.matches("^[a-zA-Z][a-zA-Z0-9+.-]*:.*") || target.startsWith("#")) continue; // http:, mailto:, çapa
                String path = target.replaceAll("[#?].*$", "");
                if (path.isEmpty()) continue;
                path = URLDecoder.decode(path.replace("+", "%2B"), StandardCharsets.UTF_8);
                Path resolved = path.startsWith("/")
                        ? bundle.root().resolve(path.substring(1)).normalize()
                        : d.path().getParent().resolve(path).normalize(); // v0.3: göreli linkler dosyanın dizininden
                result.put(target, resolved);
            }
        }
        return result;
    }

    private static LocalDate parseDate(String s) {
        try {
            return OffsetDateTime.parse(s).toLocalDate();
        } catch (DateTimeParseException e1) {
            try {
                return LocalDate.parse(s.length() >= 10 ? s.substring(0, 10) : s);
            } catch (DateTimeParseException e2) {
                return null;
            }
        }
    }

    /** Doğrulama sonucu. */
    public record Result(Bundle bundle, List<Finding> findings, List<String> notes) {

        public long errorCount() { return findings.stream().filter(f -> f.severity() == Severity.ERROR).count(); }

        public long warningCount() { return findings.stream().filter(f -> f.severity() == Severity.WARNING).count(); }

        /** failOn: ERROR (yalnız hatalarda), WARNING (uyarı ve hatalarda), NONE (asla). */
        public boolean failed(String failOn) {
            return switch (failOn == null ? "ERROR" : failOn.toUpperCase()) {
                case "NONE" -> false;
                case "WARNING" -> !findings.isEmpty();
                case "ERROR" -> errorCount() > 0;
                default -> throw new IllegalArgumentException("failOn ERROR, WARNING ya da NONE olmalı: " + failOn);
            };
        }

        /** CI'da artifact olarak saklanacak markdown rapor. */
        public String markdownReport(String failOn) {
            StringBuilder sb = new StringBuilder();
            sb.append("# OKF Doğrulama Raporu\n\n");
            sb.append("- Paket: `").append(bundle.root()).append("`\n");
            sb.append("- Konsept sayısı: ").append(bundle.concepts().size()).append('\n');
            sb.append("- Hata: ").append(errorCount()).append(", Uyarı: ").append(warningCount()).append('\n');
            sb.append("- Sonuç: ").append(failed(failOn) ? "BAŞARISIZ" : "BAŞARILI")
                    .append(" (failOn=").append(failOn).append(")\n");
            for (String n : notes) sb.append("- Not: ").append(n).append('\n');
            sb.append('\n');
            if (!findings.isEmpty()) {
                sb.append("| Seviye | Kural | Dosya | Açıklama |\n|---|---|---|---|\n");
                for (Finding f : findings) {
                    sb.append("| ").append(f.severity()).append(" | ").append(f.rule()).append(" | `")
                            .append(f.file()).append("` | ").append(f.message().replace("|", "\\|")).append(" |\n");
                }
            }
            return sb.toString();
        }
    }
}
