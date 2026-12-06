package com.okfkit.maven;

import com.okfkit.core.Bundle;
import com.okfkit.core.IndexGenerator;
import org.apache.maven.plugin.AbstractMojo;
import org.apache.maven.plugin.MojoExecutionException;
import org.apache.maven.plugin.MojoFailureException;
import org.apache.maven.plugins.annotations.Mojo;
import org.apache.maven.plugins.annotations.Parameter;

import java.io.File;
import java.io.IOException;

/**
 * Kök index.md'nin içindekiler bölümünü konseptlerin frontmatter'ından üretir.
 * Elle yazılan metin ve kök frontmatter korunur.
 *
 * <pre>
 * mvn okf:index                  # index.md'yi güncelle
 * mvn okf:index -Dokf.check      # sadece kontrol et; güncel değilse build'i kır (CI için)
 * </pre>
 */
@Mojo(name = "index", threadSafe = true)
public class IndexMojo extends AbstractMojo {

    @Parameter(property = "okf.directory", defaultValue = "${project.basedir}/okf")
    private File directory;

    /** true ise dosyayı yazmaz, sadece güncel olup olmadığını kontrol eder. */
    @Parameter(property = "okf.check", defaultValue = "false")
    private boolean check;

    @Override
    public void execute() throws MojoExecutionException, MojoFailureException {
        if (!directory.isDirectory()) {
            getLog().info("[OKF] Paket dizini yok, atlanıyor: " + directory);
            return;
        }
        try {
            Bundle bundle = Bundle.load(directory.toPath());
            IndexGenerator generator = new IndexGenerator();
            if (check) {
                if (!generator.isUpToDate(bundle)) {
                    throw new MojoFailureException("[OKF] index.md güncel değil. Çalıştırın: mvn okf:index");
                }
                getLog().info("[OKF] index.md güncel.");
                return;
            }
            boolean changed = generator.write(bundle);
            getLog().info(changed
                    ? "[OKF] index.md güncellendi (" + bundle.concepts().size() + " konsept)."
                    : "[OKF] index.md zaten güncel.");
        } catch (IOException e) {
            throw new MojoExecutionException("index.md yazılamadı", e);
        }
    }
}
