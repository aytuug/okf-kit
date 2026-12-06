package com.okfkit.core;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Markdown dosyasının başındaki YAML frontmatter'ı okur.
 *
 * Bilinçli olarak bağımlılıksızdır ve OKF frontmatter'ında kullanılan YAML alt kümesini destekler:
 * <ul>
 *   <li>üst seviye {@code anahtar: değer} satırları,</li>
 *   <li>akış listeleri {@code [a, b]} ve blok listeleri ({@code - a}),</li>
 *   <li>tırnaklı değerler, {@code |} / {@code >} çok satırlı metinler,</li>
 *   <li>girintili iç içe yapılar (ör. {@code verified}) — içerikleri yorumlanmaz, {@link #BLOCK} olarak tutulur.</li>
 * </ul>
 * Anchor, alias gibi ileri YAML özellikleri desteklenmez ve hata olarak raporlanır.
 */
public final class Frontmatter {

    /** İçeriği yorumlanmayan iç içe blok değerleri için işaret. */
    public static final Object BLOCK = new Object() {
        @Override public String toString() { return "<block>"; }
    };

    private static final Pattern KEY_LINE = Pattern.compile("^([A-Za-z_][A-Za-z0-9_.-]*)\\s*:(?:\\s+(.*)|\\s*)$");

    private final boolean present;
    private final boolean closed;
    private final Map<String, Object> data;
    private final List<String> errors;
    private final int bodyStart;

    private Frontmatter(boolean present, boolean closed, Map<String, Object> data, List<String> errors, int bodyStart) {
        this.present = present;
        this.closed = closed;
        this.data = Collections.unmodifiableMap(data);
        this.errors = List.copyOf(errors);
        this.bodyStart = bodyStart;
    }

    /** Dosyanın ilk satırı '---' mi? */
    public boolean present() { return present; }

    /** Açılan frontmatter '---' ile kapatılmış mı? */
    public boolean closed() { return closed; }

    /** Ayrıştırılan üst seviye anahtarlar (sırası korunur). */
    public Map<String, Object> data() { return data; }

    /** Ayrıştırma hataları; boşsa frontmatter geçerli bir eşlemedir. */
    public List<String> errors() { return errors; }

    /** Frontmatter var, kapalı ve hatasız mı? */
    public boolean valid() { return present && closed && errors.isEmpty(); }

    /** Gövdenin başladığı satır indeksi (0 tabanlı). */
    public int bodyStart() { return bodyStart; }

    public String string(String key) {
        Object v = data.get(key);
        return (v instanceof String s) ? s : null;
    }

    public List<String> list(String key) {
        Object v = data.get(key);
        if (v instanceof List<?> l) {
            List<String> result = new ArrayList<>();
            for (Object o : l) result.add(String.valueOf(o));
            return result;
        }
        if (v instanceof String s && !s.isBlank()) return List.of(s);
        return List.of();
    }

    public static Frontmatter parse(List<String> lines) {
        if (lines.isEmpty() || !lines.getFirst().strip().equals("---")) {
            return new Frontmatter(false, false, new LinkedHashMap<>(), List.of(), 0);
        }
        int closing = -1;
        for (int i = 1; i < lines.size(); i++) {
            if (lines.get(i).strip().equals("---")) { closing = i; break; }
        }
        if (closing < 0) {
            return new Frontmatter(true, false, new LinkedHashMap<>(),
                    List.of("frontmatter '---' ile kapatılmamış"), 0);
        }

        Map<String, Object> data = new LinkedHashMap<>();
        List<String> errors = new ArrayList<>();
        List<String> block = lines.subList(1, closing);

        int i = 0;
        while (i < block.size()) {
            String line = block.get(i);
            int lineNo = i + 2; // dosyadaki satır numarası (1 tabanlı)

            if (line.isBlank() || line.stripLeading().startsWith("#")) { i++; continue; }
            if (line.contains("\t")) {
                errors.add("satır " + lineNo + ": YAML'da girinti için tab kullanılamaz");
                i++; continue;
            }
            if (Character.isWhitespace(line.charAt(0))) {
                errors.add("satır " + lineNo + ": beklenmeyen girinti -> '" + line.strip() + "'");
                i++; continue;
            }
            Matcher m = KEY_LINE.matcher(line);
            if (!m.matches()) {
                errors.add("satır " + lineNo + ": 'anahtar: değer' biçiminde değil -> '" + line.strip() + "'");
                i++; continue;
            }
            String key = m.group(1);
            String value = m.group(2) == null ? "" : stripComment(m.group(2)).strip();
            if (data.containsKey(key)) {
                errors.add("satır " + lineNo + ": '" + key + "' anahtarı iki kez tanımlanmış");
            }

            // Girintili devam satırlarını topla
            int j = i + 1;
            List<String> continuation = new ArrayList<>();
            while (j < block.size() && (block.get(j).isBlank() || Character.isWhitespace(block.get(j).charAt(0)))) {
                if (!block.get(j).isBlank()) continuation.add(block.get(j));
                j++;
            }

            Object parsed;
            if (value.isEmpty()) {
                parsed = continuation.isEmpty() ? "" : parseBlock(continuation, lineNo, errors);
            } else if (value.startsWith("|") || value.startsWith(">")) {
                StringBuilder sb = new StringBuilder();
                for (String c : continuation) sb.append(c.strip()).append(value.startsWith(">") ? " " : "\n");
                parsed = sb.toString().strip();
            } else {
                if (!continuation.isEmpty()) {
                    errors.add("satır " + lineNo + ": '" + key + "' değerinden sonra beklenmeyen girintili satır");
                }
                parsed = parseValue(value, lineNo, errors);
            }
            data.put(key, parsed);
            i = j;
        }
        return new Frontmatter(true, true, data, errors, closing + 1);
    }

    private static Object parseBlock(List<String> continuation, int lineNo, List<String> errors) {
        boolean allItems = continuation.stream().allMatch(s -> s.strip().startsWith("- ") || s.strip().equals("-"));
        if (!allItems) return BLOCK;
        List<Object> list = new ArrayList<>();
        for (String s : continuation) {
            String item = s.strip().substring(1).strip();
            // "- by: x" gibi harita öğeleri: listenin iç yapısını yorumlamıyoruz
            if (KEY_LINE.matcher(item).matches() && !item.startsWith("\"") && !item.startsWith("'")) return BLOCK;
            list.add(parseValue(item, lineNo, errors));
        }
        return list;
    }

    private static Object parseValue(String value, int lineNo, List<String> errors) {
        if (value.startsWith("&") || value.startsWith("*")) {
            errors.add("satır " + lineNo + ": YAML anchor/alias desteklenmiyor");
            return value;
        }
        if (value.startsWith("[")) {
            if (!value.endsWith("]")) {
                errors.add("satır " + lineNo + ": liste ']' ile kapanmamış");
                return value;
            }
            String inner = value.substring(1, value.length() - 1).strip();
            List<Object> list = new ArrayList<>();
            if (!inner.isEmpty()) {
                for (String p : inner.split(",")) list.add(unquote(p.strip()));
            }
            return list;
        }
        if (value.startsWith("{")) {
            // { a: 1, b: 2 } gibi akış haritaları: yorumlamadan blok olarak kabul ediyoruz
            if (!value.endsWith("}")) errors.add("satır " + lineNo + ": harita '}' ile kapanmamış");
            return BLOCK;
        }
        boolean openDouble = value.startsWith("\"") && (value.length() == 1 || !value.endsWith("\""));
        boolean openSingle = value.startsWith("'") && (value.length() == 1 || !value.endsWith("'"));
        if (openDouble || openSingle) {
            errors.add("satır " + lineNo + ": tırnak kapanmamış");
        }
        return unquote(value);
    }

    private static String stripComment(String value) {
        // Tırnak dışındaki " #" sonrası yorumdur
        boolean single = false, dbl = false;
        for (int k = 0; k < value.length(); k++) {
            char c = value.charAt(k);
            if (c == '\'' && !dbl) single = !single;
            else if (c == '"' && !single) dbl = !dbl;
            else if (c == '#' && !single && !dbl && k > 0 && Character.isWhitespace(value.charAt(k - 1))) {
                return value.substring(0, k);
            }
        }
        return value;
    }

    private static String unquote(String s) {
        if (s.length() >= 2 && ((s.startsWith("\"") && s.endsWith("\"")) || (s.startsWith("'") && s.endsWith("'")))) {
            return s.substring(1, s.length() - 1);
        }
        return s;
    }
}
