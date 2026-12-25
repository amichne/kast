package app;

public enum Operator { //#operator
    PLUS { //#operator-plus
        @Override //#operator-plus-applied
        int applied(int left, int right) {
            return left + right;
        }
    },
    TIMES { //#operator-times
        @Override //#operator-times-applied
        int applied(int left, int right) {
            return left * right;
        }
    };

    abstract int applied(int left, int right); //#operator-applied

    static int both(int left, int right) { //#operator-both
        return PLUS.applied(left, right) + parsed("TIMES").applied(left, right); //#operator-both-calls
    }

    static Operator parsed(String name) { //#operator-parsed
        return Operator.valueOf(name); //#operator-value-of
    }
}
