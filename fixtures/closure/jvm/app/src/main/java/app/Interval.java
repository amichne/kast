package app;

public record Interval(int lower, int upper) implements Bounded { //#interval
    static int made = 0;

    public Interval { //#interval-compact
        if (lower > upper) throw new IllegalArgumentException(); //#interval-compact-read
    }

    public Interval(int only) { //#interval-only
        this(only, only); //#interval-this
    }

    @Override //#interval-upper
    public int upper() {
        return upper; //#interval-upper-field
    }

    int width() { //#interval-width
        return upper() - this.lower; //#interval-width-reads
    }

    public record Tagged<T>(T content, Interval interval) { //#tagged
    }
}
