package com.okfkit.core;

import java.nio.file.Path;
import java.util.List;

/**
 * Doğrulama ayarları.
 *
 * Öncelik sırası: açıkça verilen değer (Maven/CLI parametresi) > kök index.md frontmatter'ı > varsayılan.
 * Kök index.md'de kullanılabilen anahtarlar:
 * <pre>
 * x-okfkit-types: [IntegrationRule, Decision, ApiEndpoint]
 * x-okfkit-required-fields: [title, description]
 * </pre>
 *
 * @param bundleRoot                 OKF paketinin kök dizini
 * @param projectRoot                x-okfkit-code yollarının çözüldüğü dizin (genelde Maven modülünün kökü)
 * @param allowedTypes               null ise index.md'den okunur; boşsa tip kontrolü yapılmaz
 * @param requiredFields             null ise index.md'den, o da yoksa [title, description]
 * @param missingFrontmatterSeverity frontmatter'sız .md dosyaları için seviye (null: kontrol yok)
 * @param driftCheck                 git ile kayma (drift) kontrolü yapılsın mı
 * @param baseRef                    kaymanın hangi dala göre hesaplanacağı, ör. origin/main (Bitbucket: origin/master)
 * @param driftSeverity              kayma bulgularının (D1–D3) seviyesi; ERROR yapılırsa failOn=ERROR ile build kırılır
 */
public record Settings(Path bundleRoot,
                       Path projectRoot,
                       List<String> allowedTypes,
                       List<String> requiredFields,
                       Finding.Severity missingFrontmatterSeverity,
                       boolean driftCheck,
                       String baseRef,
                       Finding.Severity driftSeverity) {

    public static final List<String> DEFAULT_REQUIRED_FIELDS = List.of("title", "description");
    public static final String DEFAULT_BASE_REF = "origin/main";

    public static Settings defaults(Path bundleRoot) {
        Path root = bundleRoot.toAbsolutePath().normalize();
        Path project = root.getParent() != null ? root.getParent() : root;
        return new Settings(root, project, null, null, Finding.Severity.WARNING, true, DEFAULT_BASE_REF,
                Finding.Severity.WARNING);
    }

    public Settings withProjectRoot(Path project) {
        return new Settings(bundleRoot, project.toAbsolutePath().normalize(), allowedTypes, requiredFields,
                missingFrontmatterSeverity, driftCheck, baseRef, driftSeverity);
    }

    public Settings withAllowedTypes(List<String> types) {
        return new Settings(bundleRoot, projectRoot, types, requiredFields, missingFrontmatterSeverity, driftCheck, baseRef, driftSeverity);
    }

    public Settings withRequiredFields(List<String> fields) {
        return new Settings(bundleRoot, projectRoot, allowedTypes, fields, missingFrontmatterSeverity, driftCheck, baseRef, driftSeverity);
    }

    public Settings withMissingFrontmatterSeverity(Finding.Severity severity) {
        return new Settings(bundleRoot, projectRoot, allowedTypes, requiredFields, severity, driftCheck, baseRef, driftSeverity);
    }

    public Settings withDriftCheck(boolean enabled) {
        return new Settings(bundleRoot, projectRoot, allowedTypes, requiredFields, missingFrontmatterSeverity, enabled, baseRef, driftSeverity);
    }

    public Settings withBaseRef(String ref) {
        return new Settings(bundleRoot, projectRoot, allowedTypes, requiredFields, missingFrontmatterSeverity, driftCheck, ref, driftSeverity);
    }

    public Settings withDriftSeverity(Finding.Severity severity) {
        return new Settings(bundleRoot, projectRoot, allowedTypes, requiredFields, missingFrontmatterSeverity,
                driftCheck, baseRef, severity);
    }
}
