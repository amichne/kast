package app;

import static app.Signal.GREEN; //#signal-green-import

public class SignalUses {
    int switched(Signal signal) { //#signal-switched
        return switch (signal) {
            case RED -> 1; //#signal-red-case
            case GREEN -> 2; //#signal-green-case
            case AMBER -> 3; //#signal-amber-case
        };
    }

    int named() { //#signal-named
        return Signal.RED.hold(1); //#signal-red-named
    }

    int imported() { //#signal-imported
        return GREEN.hold(2); //#signal-green-named
    }

    int declared(Sign sign) { //#signal-declared
        return sign.hold(3); //#sign-hold-java
    }
}
