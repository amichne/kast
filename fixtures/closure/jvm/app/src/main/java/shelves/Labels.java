package shelves;

/** Kotlin reads `length()` as a property and calls `charAt` with brackets. */
public class Labels implements CharSequence {
    static int counted() { return 0; } //#labels-counted

    @Override public int length() { return counted(); } //#labels-length

    @Override public char charAt(int index) { return ' '; } //#labels-char-at

    @Override public CharSequence subSequence(int start, int end) { return this; }
}
