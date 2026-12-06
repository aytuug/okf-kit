package com.okfkit.maven;

import com.okfkit.core.Finding;
import com.okfkit.core.Settings;
import com.okfkit.core.Validator;
import org.apache.maven.plugin.AbstractMojo;
import org.apache.maven.plugin.MojoExecutionException;
import org.apache.maven.plugin.MojoFailureException;
import org.apache.maven.plugins.annotations.LifecyclePhase;
import org.apache.maven.plugins.annotations.Mojo;
import org.apache.maven.plugins.annotations.Parameter;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

/**
 * OKF paketini doğrular ve git ile kayma (drift) kontrolü yapar.
 * Varsayılan olarak validate fazında, derlemeden önce çalışır; -DskipTests bu hedefi atlamaz.
 *
 * <pre>
 * mvn okf:validate
 * mvn okf:validate -Dokf.failOn=NONE        # sadece raporla, build'i kırma
 * mvn okf:validate -Dokf.baseRef=origin/master       # Bitbucket'ta ana dal master ise
 * mvn okf:validate -Dokf.driftSeverity=ERROR         # kod değişip OKF değişmezse build kırılsın
 * </pre>
 */
@Mojo(name = "validate", defaultPhase = LifecyclePhase.VALIDATE, threadSafe = true)
public class ValidateMojo extends AbstractMojo {

    /** OKF paketinin kök dizini. Yoksa hedef sessizce atlanır (paketi olmayan modüller için). */
    @Parameter(property = "okf.directory", defaultValue = "${project.basedir}/okf")
    private File directory;

    /** x-okfkit-code yollarının çözüldüğü dizin. */
    @Parameter(property = "okf.projectRoot", defaultValue = "${project.basedir}")
    private File projectRoot;

    /** ERROR: hatalarda kır (varsayılan). WARNING: uyarılarda da kır. NONE: asla kırma, sadece raporla. */
    @Parameter(property = "okf.failOn", defaultValue = "ERROR")
    private String failOn;

    /** İzinli type değerleri. Boş bırakılırsa kök index.md'deki x-okfkit-types kullanılır. */
    @Parameter
    private List<String> allowedTypes;

    /** Zorunlu frontmatter alanları. Boşsa index.md'deki x-okfkit-required-fields ya da [title, description]. */
    @Parameter
    private List<String> requiredFields;

    /** Frontmatter'sız .md dosyaları için seviye: WARNING (varsayılan), ERROR ya da NONE. */
    @Parameter(property = "okf.missingFrontmatter", defaultValue = "WARNING")
    private String missingFrontmatter;

    /** Git ile kayma kontrolü yapılsın mı. */
    @Parameter(property = "okf.driftCheck", defaultValue = "true")
    private boolean driftCheck;

    /** Kayma bulgularının (OKF-D1..D3) seviyesi: WARNING (varsayılan) ya da ERROR. */
    @Parameter(property = "okf.driftSeverity", defaultValue = "WARNING")
    private String driftSeverity;

    /** Kaymanın hesaplanacağı ana dal. GitHub: origin/main, Bitbucket: origin/master. Uzak dal yoksa yerel dal denenir. */
    @Parameter(property = "okf.baseRef", defaultValue = Settings.DEFAULT_BASE_REF)
    private String baseRef;

    /** Markdown rapor dosyası (CI artifact'ı olarak saklanabilir). */
    @Parameter(property = "okf.report", defaultValue = "${project.build.directory}/okf-report.md")
    private File report;

    @Override
    public void execute() throws MojoExecutionException, MojoFailureException {
        if (!directory.isDirectory()) {
            getLog().info("[OKF] Paket dizini yok, atlanıyor: " + directory);
            return;
        }

        Settings settings = Settings.defaults(directory.toPath())
                .withProjectRoot(projectRoot.toPath())
                .withDriftCheck(driftCheck)
                .withBaseRef(baseRef)
                .withDriftSeverity(Finding.Severity.valueOf(driftSeverity.toUpperCase()));
        if (allowedTypes != null && !allowedTypes.isEmpty()) settings = settings.withAllowedTypes(allowedTypes);
        if (requiredFields != null && !requiredFields.isEmpty()) settings = settings.withRequiredFields(requiredFields);
        String mf = missingFrontmatter == null ? "WARNING" : missingFrontmatter.toUpperCase();
        settings = settings.withMissingFrontmatterSeverity(mf.equals("NONE") ? null : Finding.Severity.valueOf(mf));

        Validator.Result result = new Validator().validate(settings);
        for (String note : result.notes()) getLog().info("[OKF] Not: " + note);
        for (Finding f : result.findings()) {
            if (f.severity() == Finding.Severity.ERROR) getLog().error(f.toString());
            else getLog().warn(f.toString());
        }

        boolean failed = result.failed(failOn);
        getLog().info("[OKF] Özet: %d konsept, %d hata, %d uyarı (failOn=%s) -> %s".formatted(
                result.bundle().concepts().size(), result.errorCount(), result.warningCount(), failOn,
                failed ? "BAŞARISIZ" : "BAŞARILI"));

        try {
            Path r = report.toPath();
            if (r.getParent() != null) Files.createDirectories(r.getParent());
            Files.writeString(r, result.markdownReport(failOn), StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new MojoExecutionException("OKF raporu yazılamadı: " + report, e);
        }

        if (failed) {
            throw new MojoFailureException("OKF doğrulaması başarısız: " + result.errorCount() + " hata, "
                    + result.warningCount() + " uyarı. Ayrıntılar yukarıda ve " + report + " dosyasında.");
        }
    }
}
