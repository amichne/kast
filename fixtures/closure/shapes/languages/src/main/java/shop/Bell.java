package shop;

public final class Bell {
    public int call() { //#bell-call
        return 1;
    }

    public int apply(int times) { //#bell-apply
        return times;
    }

    public int ring() { //#bell-ring
        return call() //#java-bell-call
            + apply(1); //#java-bell-apply
    }
}
