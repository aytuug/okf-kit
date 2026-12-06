package com.okfkit.core;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

/**
 * Sistemdeki git komutunu çağıran küçük yardımcı. JGit gibi bir bağımlılık eklememek için
 * doğrudan 'git' sürecini çalıştırır.
 */
public final class GitClient {

    /** git bulunamadığında ya da komut başarısız olduğunda fırlatılır. */
    public static final class GitException extends Exception {
        private static final long serialVersionUID = 1L;
        public GitException(String message) { super(message); }
    }

    private final Path workingDirectory;

    public GitClient(Path workingDirectory) {
        this.workingDirectory = workingDirectory;
    }

    /** Deponun kök dizini (git rev-parse --show-toplevel). */
    public Path repositoryRoot() throws GitException {
        try {
            return Path.of(run("rev-parse", "--show-toplevel").strip()).toRealPath();
        } catch (IOException e) {
            throw new GitException("git deposu kökü çözülemedi: " + e.getMessage());
        }
    }

    /** Verilen dal ile HEAD'in ortak atası (git merge-base). Dal yoksa boş döner. */
    public Optional<String> mergeBase(String ref) {
        try {
            return Optional.of(run("merge-base", ref, "HEAD").strip());
        } catch (GitException e) {
            return Optional.empty();
        }
    }

    /**
     * Verilen commit'ten bu yana değişen dosyalar, depo köküne göre yollarla.
     * Commit edilmiş, commit edilmemiş (staged/unstaged) ve henüz git'e eklenmemiş (untracked) dosyaları kapsar.
     */
    public Set<String> changedFilesSince(String commit) throws GitException {
        Set<String> result = new LinkedHashSet<>();
        result.addAll(lines(run("diff", "--name-only", commit)));
        result.addAll(lines(run("ls-files", "--others", "--exclude-standard")));
        return result;
    }

    /** Dosyanın verilen commit'teki içeriği; o commit'te yoksa boş döner. */
    public Optional<List<String>> fileAt(String commit, String repoRelativePath) {
        try {
            return Optional.of(lines(run("show", commit + ":" + repoRelativePath)));
        } catch (GitException e) {
            return Optional.empty();
        }
    }

    private String run(String... args) throws GitException {
        List<String> command = new ArrayList<>();
        command.add("git");
        command.addAll(List.of(args));
        Process process;
        try {
            process = new ProcessBuilder(command).directory(workingDirectory.toFile()).start();
        } catch (IOException e) {
            throw new GitException("git çalıştırılamadı (PATH'te git var mı?): " + e.getMessage());
        }
        try {
            process.getOutputStream().close();
            // stderr ayrı thread'de okunur; aksi halde dolu bir stderr tamponu süreci kilitleyebilir
            Process p = process;
            CompletableFuture<byte[]> errFuture = CompletableFuture.supplyAsync(() -> {
                try {
                    return readAll(p.getErrorStream());
                } catch (IOException e) {
                    return new byte[0];
                }
            });
            byte[] out = readAll(process.getInputStream());
            byte[] err = errFuture.join();
            if (!process.waitFor(30, TimeUnit.SECONDS)) {
                process.destroyForcibly();
                throw new GitException("git zaman aşımı: " + String.join(" ", command));
            }
            if (process.exitValue() != 0) {
                throw new GitException(String.join(" ", command) + " -> " + new String(err, StandardCharsets.UTF_8).strip());
            }
            return new String(out, StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new GitException("git çıktısı okunamadı: " + e.getMessage());
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new GitException("git beklenirken kesildi");
        }
    }

    private static byte[] readAll(InputStream in) throws IOException {
        ByteArrayOutputStream buffer = new ByteArrayOutputStream();
        in.transferTo(buffer);
        return buffer.toByteArray();
    }

    private static List<String> lines(String s) {
        return s.lines().filter(l -> !l.isBlank()).toList();
    }
}
