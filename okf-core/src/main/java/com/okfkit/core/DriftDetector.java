package com.okfkit.core;

import com.okfkit.core.Finding.Severity;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * Kayma (drift) dedektörü: kod değiştiği halde OKF'nin güncellenmediği durumları bulur.
 *
 * Nasıl çalışır:
 * <ol>
 *   <li>git'e "bu dal, ana daldan (baseRef) ayrıldığından beri hangi dosyalar değişti?" diye sorar
 *       (commit edilmemiş ve yeni eklenmiş dosyalar dahil).</li>
 *   <li>Her konseptin {@code x-okfkit-code} alanındaki kod dosyalarına bakar.</li>
 *   <li>Değişen dosya listesiyle karşılaştırıp aşağıdaki kuralları uygular.</li>
 * </ol>
 *
 * <pre>
 * OKF-D0  Kayma kontrolü yapılamadı ya da eksik yapıldı (git yok, depo değil, ana dal bulunamadı)
 * OKF-D1  Bağlı kod dosyası değişti ama konsept değişmedi
 * OKF-D2  Konsept değişti ama timestamp alanı güncellenmedi
 * OKF-D3  Konsept değişti/eklendi ama log.md'ye satır eklenmedi
 * Seviye varsayılan olarak WARNING'dir; Settings.driftSeverity ile ERROR yapılabilir.
 * </pre>
 *
 * Önemli sınır: Bu kontrol dokümanın DOĞRU olduğunu değil, kod değiştiğinde dokümana
 * DOKUNULDUĞUNU kontrol eder. İçeriğin doğruluğu PR incelemesine kalır.
 */
public final class DriftDetector {

    /** Kayma kontrolünün sonucu: bulgular ve kullanıcıya gösterilecek bilgi notları. */
    public record Report(List<Finding> findings, List<String> notes) {}

    public Report detect(Bundle bundle, Settings settings) {
        List<Finding> findings = new ArrayList<>();
        List<String> notes = new ArrayList<>();

        Severity severity = settings.driftSeverity() == null ? Severity.WARNING : settings.driftSeverity();
        GitClient git = new GitClient(bundle.root());
        Path repoRoot;
        try {
            repoRoot = git.repositoryRoot();
        } catch (GitClient.GitException e) {
            // Sessizce geçmek yerine bulgu üret: kullanıcı kontrolün çalışmadığını görmeli
            findings.add(new Finding(severity, "OKF-D0", "/",
                    "kayma kontrolü YAPILAMADI: proje bir git deposu değil ya da git bulunamadı (" + e.getMessage() + ")"));
            return new Report(findings, notes);
        }

        // 1) Karşılaştırma noktası: ana dal ile ortak ata.
        //    Önce baseRef (ör. origin/main), yoksa aynı adlı yerel dal (main) denenir.
        //    İkisi de yoksa sadece commit edilmemiş değişikliklere bakılır.
        String base = null;
        String usedRef = null;
        for (String candidate : candidateRefs(settings.baseRef())) {
            Optional<String> mb = git.mergeBase(candidate);
            if (mb.isPresent()) { base = mb.get(); usedRef = candidate; break; }
        }
        if (base == null) {
            base = "HEAD";
            findings.add(new Finding(severity, "OKF-D0", "/",
                    "'" + settings.baseRef() + "' ve yerel karşılığı bulunamadı; sadece commit edilmemiş değişikliklere bakıldı. "
                    + "CI'da ana dalı çekin (ör. git fetch origin master) ya da baseRef ayarını düzeltin."));
        }

        // 2) Değişen dosyalar (mutlak yol olarak)
        Set<Path> changed;
        try {
            changed = git.changedFilesSince(base).stream()
                    .map(p -> repoRoot.resolve(p).normalize())
                    .collect(Collectors.toSet());
        } catch (GitClient.GitException e) {
            notes.add("Kayma kontrolü atlandı: " + e.getMessage());
            return new Report(findings, notes);
        }

        String shortBase = base.equals("HEAD") ? "HEAD" : base.substring(0, Math.min(8, base.length()));
        notes.add("Kayma kontrolü: " + (usedRef == null ? "commit edilmemiş değişiklikler" : usedRef + " (" + shortBase + ")")
                + " ile karşılaştırıldı; " + changed.size() + " dosya değişmiş.");

        Path projectRoot = realPath(settings.projectRoot());
        Bundle.Document log = bundle.log();
        boolean logChanged = log != null && changed.contains(log.path());
        List<String> conceptsNeedingLog = new ArrayList<>();

        for (Bundle.Document concept : bundle.concepts()) {
            boolean conceptChanged = changed.contains(concept.path());

            // OKF-D1: bağlı kod değişti, konsept değişmedi
            List<String> changedCode = concept.frontmatter().list(Validator.CODE_KEY).stream()
                    .filter(code -> changed.contains(projectRoot.resolve(code).normalize()))
                    .toList();
            if (!changedCode.isEmpty() && !conceptChanged) {
                findings.add(new Finding(severity, "OKF-D1", concept.relativePath(),
                        "bağlı kod değişti " + changedCode + " ama konsept güncellenmedi; doküman hâlâ doğru mu?"));
            }

            if (!conceptChanged) continue;
            conceptsNeedingLog.add(concept.relativePath());

            // OKF-D2: konsept değişti, timestamp aynı kaldı (yeni eklenen konseptlerde atlanır)
            String repoRelative = repoRoot.relativize(concept.path()).toString().replace('\\', '/');
            Optional<List<String>> previous = git.fileAt(base, repoRelative);
            if (previous.isPresent()) {
                String oldTimestamp = Frontmatter.parse(previous.get()).string("timestamp");
                String newTimestamp = concept.frontmatter().string("timestamp");
                if (newTimestamp != null && Objects.equals(oldTimestamp, newTimestamp)) {
                    findings.add(new Finding(severity, "OKF-D2", concept.relativePath(),
                            "konsept değişti ama timestamp (" + newTimestamp + ") güncellenmedi"));
                }
            }
        }

        // OKF-D3: konsept değişti ama log.md'ye dokunulmadı
        if (log != null && !logChanged && !conceptsNeedingLog.isEmpty()) {
            findings.add(new Finding(severity, "OKF-D3", log.relativePath(),
                    "şu konseptler değişti ama log.md'ye satır eklenmedi: " + conceptsNeedingLog));
        }
        return new Report(findings, notes);
    }

    /** origin/main -> [origin/main, main]; main -> [main]. */
    static List<String> candidateRefs(String baseRef) {
        List<String> refs = new ArrayList<>();
        refs.add(baseRef);
        int slash = baseRef.indexOf('/');
        if (slash > 0 && slash < baseRef.length() - 1) refs.add(baseRef.substring(slash + 1));
        return refs;
    }

    private static Path realPath(Path p) {
        try {
            return p.toRealPath();
        } catch (java.io.IOException e) {
            return p.toAbsolutePath().normalize();
        }
    }
}
