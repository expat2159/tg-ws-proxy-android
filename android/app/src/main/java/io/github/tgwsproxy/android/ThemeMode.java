package io.github.tgwsproxy.android;

enum ThemeMode {
    AUTO, DARK, LIGHT;

    static ThemeMode fromPreference(String value) {
        if (value == null) {
            return AUTO;
        }
        return switch (value) {
            case "DARK" -> DARK;
            case "LIGHT" -> LIGHT;
            default -> AUTO;
        };
    }

    boolean isDark(boolean systemDark) {
        return this == DARK || (this == AUTO && systemDark);
    }
}
