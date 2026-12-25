package app;

final class JavaLag {
    private final long lag = 1; //#lag-field

    long lag() { //#lag-method
        return lag; //#lag-read
    }

    static long latest(JavaLag from) {
        return from.lag(); //#lag-call
    }
}
