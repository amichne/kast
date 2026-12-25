package app;

class ExtendsJavaWritten {
    static class Explicit extends JavaWritten {
        Explicit() {
            super(); //#java-written-java-super
        }
    }

    static class Added extends JavaWritten {
        Added() { //#java-written-java-added
        }
    }

    static class NoConstructor extends JavaWritten { //#java-written-java-none
    }

    Object anonymous() {
        return new JavaWritten() { //#java-written-java-anonymous
        };
    }

    Object direct() {
        return new JavaWritten(); //#java-written-java-new
    }
}
