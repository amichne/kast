package shop;

public final class Price {
    public static int cost() { //#price-cost
        return 1;
    }

    public static int tax() { //#price-tax
        return 1;
    }

    private static int secret() { //#price-secret
        return 1;
    }

    private static int hidden() { //#price-hidden
        return secret(); //#java-secret
    }

    static int shown() {
        return hidden(); //#java-hidden
    }

    public static int change() { //#price-change
        return 1;
    }
}
