package com.okfkit.core;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.Stream;

/** Diskteki bir OKF paketinin (bundle) okunmuş hali. */
public final class Bundle {

    public static final String INDEX = "index.md";
    public static final String LOG = "log.md";

    /** Paketteki bir markdown dosyası. */
    public record Document(Path path, String relativePath, List<String> lines, Frontmatter frontmatter) {

        public String name() { return path.getFileName().toString(); }

        /** index.md ve log.md ayrılmış dosyalardır; konsept olamazlar. */
        public boolean reserved() { return name().equals(INDEX) || name().equals(LOG); }

        /** Konsept kimliği: yolun .md'siz hali, ör. integrations/inventory-api */
        public String id() {
            String r = relativePath.startsWith("/") ? relativePath.substring(1) : relativePath;
            return r.endsWith(".md") ? r.substring(0, r.length() - 3) : r;
        }

        /** OKF'ye göre konsept: ayrılmış değil, frontmatter'ı geçerli ve type alanı dolu. */
        public boolean isConcept() {
            if (reserved() || !frontmatter.valid()) return false;
            String type = frontmatter.string("type");
            return type != null && !type.isBlank();
        }

        public String title() {
            String t = frontmatter.string("title");
            if (t != null && !t.isBlank()) return t;
            String n = name().replace(".md", "").replace('-', ' ');
            return n.isEmpty() ? n : Character.toUpperCase(n.charAt(0)) + n.substring(1);
        }
    }

    private final Path root;
    private final List<Document> documents;

    private Bundle(Path root, List<Document> documents) {
        this.root = root;
        this.documents = documents;
    }

    public static Bundle load(Path directory) {
        Path dir = directory.toAbsolutePath().normalize();
        if (!Files.isDirectory(dir)) {
            throw new IllegalArgumentException("OKF paket dizini bulunamadı: " + dir);
        }
        try {
            // Gerçek yol: git'in döndürdüğü yollarla karşılaştırabilmek için (sembolik linkler)
            Path real = dir.toRealPath();
            List<Document> list = new ArrayList<>();
            try (Stream<Path> s = Files.walk(real)) {
                for (Path p : s.filter(Files::isRegularFile).filter(p -> p.toString().endsWith(".md")).sorted().toList()) {
                    List<String> lines = Files.readAllLines(p, StandardCharsets.UTF_8);
                    String relative = "/" + real.relativize(p).toString().replace('\\', '/');
                    list.add(new Document(p, relative, lines, Frontmatter.parse(lines)));
                }
            }
            return new Bundle(real, list);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    public Path root() { return root; }

    public List<Document> documents() { return documents; }

    public List<Document> concepts() {
        return documents.stream().filter(Document::isConcept).toList();
    }

    public Document rootIndex() {
        return documents.stream().filter(d -> d.relativePath().equals("/" + INDEX)).findFirst().orElse(null);
    }

    public Document log() {
        return documents.stream().filter(d -> d.relativePath().equals("/" + LOG)).findFirst().orElse(null);
    }
}
