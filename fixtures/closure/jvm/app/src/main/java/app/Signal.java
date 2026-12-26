package app;

public enum Signal implements Sign { //#signal
    RED(30) { //#signal-red
        @Override //#signal-red-hold
        public int hold(int cars) {
            return halved(cars); //#signal-halved-red
        }
    },
    GREEN(60), //#signal-green
    AMBER; //#signal-amber

    private final int duration; //#signal-duration

    Signal(int duration) { //#signal-made
        this.duration = duration; //#signal-duration-written
    }

    Signal() { //#signal-made-default
        this(5); //#signal-this
    }

    @Override //#signal-hold
    public int hold(int cars) {
        return duration * cars; //#signal-duration-read
    }

    static int halved(int cars) { //#signal-halved
        return cars / 2;
    }

    static Signal first() { //#signal-first
        return Signal.values()[0]; //#signal-values-java
    }
}
