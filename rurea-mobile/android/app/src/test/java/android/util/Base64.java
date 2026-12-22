package android.util;

/** The JVM test runtime has no Android Base64; the store stamps credentials with this one method. */
public final class Base64 {
    public static final int NO_WRAP = 2;

    private Base64() {}

    public static String encodeToString(byte[] input, int flags) {
        return java.util.Base64.getEncoder().encodeToString(input);
    }
}
