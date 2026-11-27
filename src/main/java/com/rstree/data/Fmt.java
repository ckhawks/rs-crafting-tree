package com.rstree.data;

public final class Fmt {
    private Fmt() {
    }

    public static String count(long n) {
        if (n < 10_000) {
            return Long.toString(n);
        }
        if (n < 1_000_000) {
            return trim(n / 1000.0) + "k";
        }
        if (n < 1_000_000_000) {
            return trim(n / 1_000_000.0) + "M";
        }
        return trim(n / 1_000_000_000.0) + "G";
    }

    public static String fluid(long mb) {
        if (mb < 1000) {
            return mb + " mB";
        }
        return count(mb / 1000) + (mb % 1000 == 0 ? "" : "." + (mb % 1000) / 100) + " B";
    }

    public static String duration(long ms) {
        long s = ms / 1000;
        if (s < 60) {
            return s + "s";
        }
        long m = s / 60;
        s %= 60;
        if (m < 60) {
            return m + ":" + (s < 10 ? "0" : "") + s;
        }
        long h = m / 60;
        m %= 60;
        return h + "h " + m + "m";
    }

    private static String trim(double v) {
        if (v >= 100) {
            return Long.toString((long) v);
        }
        String s = String.format(java.util.Locale.ROOT, "%.1f", v);
        return s.endsWith(".0") ? s.substring(0, s.length() - 2) : s;
    }
}
