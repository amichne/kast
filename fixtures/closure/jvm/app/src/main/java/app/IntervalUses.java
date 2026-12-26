package app;

import java.util.function.Function;

public class IntervalUses {
    int accessors(Interval interval) { //#interval-accessors
        return interval.lower() + interval.upper(); //#interval-accessor-calls
    }

    int bound(Bounded bounded) { //#interval-bound
        return bounded.lower(); //#bounded-lower-call
    }

    Function<Interval, Integer> referenced() { //#interval-referenced
        return Interval::lower; //#interval-lower-reference
    }

    int matched(Object value) { //#interval-matched
        if (value instanceof Interval(int first, var second)) { //#interval-pattern
            return first + second;
        }
        return 0;
    }

    int nested(Object value) { //#interval-nested
        return switch (value) {
            case Interval.Tagged<?>( //#tagged-pattern
                    String content, //#tagged-content-pattern
                    Interval(int lowest, _) //#tagged-interval-pattern
            ) -> content.length() + lowest;
            default -> 0;
        };
    }

    Interval canonical() { //#interval-canonical
        return new Interval(1, 2); //#interval-new
    }

    Interval only() { //#interval-single
        return new Interval(3); //#interval-new-only
    }

    Interval.Tagged<String> tagged() { //#interval-tagged
        return new Interval.Tagged<>("a", canonical()); //#tagged-new
    }
}
