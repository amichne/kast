package app;

import legacy.Basket;
import legacy.Resource;

class JavaStatements { //#java-statements
    private int kept = JavaStatements.inField(); //#java-field

    static int inField() { //#in-field
        return 1;
    }

    static JavaBox<JavaItems> boxes() {
        return new JavaBox<JavaItems>(); //#java-type-argument
    }

    static JavaStatements creates() { //#java-makes
        return new JavaStatements(); //#java-creates
    }

    static int loop(Basket basket, JavaItems items, int[] numbers) {
        int total = 0;
        for (int item : basket) { //#java-loop-basket
            total += item;
        }
        for (int item : items) { //#java-loop-items
            total += item;
        }
        for (int item : numbers) {
            total += item;
        }
        return total;
    }

    static void declares() {
        try (Resource resource = new Resource()) { //#java-try-resource
            resource.hashCode();
        }
    }

    static void names(JavaItems items, Resource resource) {
        try (items; resource) { //#java-try-names
            items.hashCode();
        }
    }
}
