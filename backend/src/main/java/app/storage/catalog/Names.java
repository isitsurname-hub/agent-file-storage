package app.storage.catalog;

import java.text.Normalizer;

public final class Names {
    private Names() {}

    public static String normalize(String input) {
        if (input == null) throw new IllegalArgumentException();
        String name = Normalizer.normalize(input, Normalizer.Form.NFC);
        if (name.codePointCount(0, name.length()) > 120 || name.equals(".") || name.equals("..")
                || name.codePoints().allMatch(c -> Character.isSpaceChar(c) || Character.isWhitespace(c))
                || name.codePoints().anyMatch(Names::unsafe)) throw new IllegalArgumentException();
        return name;
    }

    private static boolean unsafe(int c) {
        return c == '/' || c == '\\' || Character.isISOControl(c)
                || Character.getType(c) == Character.SURROGATE || c == 0x061c
                || c == 0x200e || c == 0x200f || c >= 0x202a && c <= 0x202e
                || c >= 0x2066 && c <= 0x2069;
    }
}
