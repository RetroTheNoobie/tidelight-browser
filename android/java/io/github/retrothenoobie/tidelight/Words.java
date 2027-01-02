package io.github.retrothenoobie.tidelight;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;

/**
 * The texts of Tidelight in the language of the person. In the code they are English. The files in assets/words hold
 * the others: the same line of each file is the same text, see scripts/words.py.
 */
final class Words {
    /** Code and name of each language that there is a file for. */
    static final String[] LANGUAGES = {"", "As on the phone", "en", "English", "de", "Deutsch", "es", "Español"};

    private static Map<String, String> words;

    private Words() {}

    static String t(String english) {
        if (words == null) words = read();
        String said = words.get(english);
        return said == null ? english : said;
    }

    /** Another language was chosen. */
    static void forget() {
        words = null;
    }

    static String language() {
        String chosen = Core.get("language", "");
        return chosen.isEmpty() ? Locale.getDefault().getLanguage() : chosen;
    }

    private static Map<String, String> read() {
        Map<String, String> all = new HashMap<>();
        String language = language();
        boolean there = false;
        for (int i = 4; i < LANGUAGES.length; i += 2) there |= LANGUAGES[i].equals(language);
        if (!there) return all;
        try (BufferedReader english = open("en"); BufferedReader other = open(language)) {
            for (String a = english.readLine(), b = other.readLine(); a != null && b != null; a = english.readLine(), b = other.readLine()) {
                all.put(a.replace("\\n", "\n"), b.replace("\\n", "\n"));
            }
        } catch (IOException e) {
            // Half a translation is worse than none.
            all.clear();
        }
        return all;
    }

    private static BufferedReader open(String language) throws IOException {
        return new BufferedReader(new InputStreamReader(App.context.getAssets().open("words/" + language + ".txt"), StandardCharsets.UTF_8));
    }
}
