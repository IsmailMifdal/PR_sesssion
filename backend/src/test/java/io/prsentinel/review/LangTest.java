package io.prsentinel.review;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;

class LangTest {

    private static final String LITERAL = "\"(?:[^\"\\\\]|\\\\.)*\"";
    private static final Pattern CALL = Pattern.compile("\\.t\\(\\s*(" + LITERAL + "(?:\\s*\\+\\s*" + LITERAL + ")*)");
    private static final Pattern PLACEHOLDER = Pattern.compile("\\{\\d}");

    /** Un texte oublié resterait en français au milieu d'une revue en anglais, sans que rien ne le signale. */
    @Test
    void everyPublishedTextHasAnEnglishVersion() throws IOException {
        TreeSet<String> keys = new TreeSet<>();
        try (Stream<Path> files = Files.walk(Path.of("src/main/java/io/prsentinel/review"))) {
            for (Path p : files.filter(f -> f.toString().endsWith(".java") && !f.endsWith("Lang.java")).toList()) {
                Matcher call = CALL.matcher(Files.readString(p));
                while (call.find()) {
                    StringBuilder key = new StringBuilder();
                    Matcher part = Pattern.compile(LITERAL).matcher(call.group(1));
                    while (part.find()) {
                        key.append(part.group(), 1, part.group().length() - 1);
                    }
                    keys.add(key.toString().translateEscapes());
                }
            }
        }
        assertThat(keys).hasSizeGreaterThan(35); // garde-fou : l'extraction trouve bien les appels
        assertThat(Lang.ENGLISH.keySet()).containsAll(keys);
    }

    @Test
    void translationsUseOnlyKnownArguments() {
        Lang.ENGLISH.forEach((fr, en) -> assertThat(PLACEHOLDER.matcher(fr).results().map(m -> m.group()).toList())
                .as(en).containsAll(PLACEHOLDER.matcher(en).results().map(m -> m.group()).toList()));
    }

    @Test
    void unknownTextStaysInFrench() {
        assertThat(Lang.EN.t("texte sans traduction {0}", 3)).isEqualTo("texte sans traduction 3");
        assertThat(Lang.FR.t("Aucune alerte")).isEqualTo("Aucune alerte");
    }
}
