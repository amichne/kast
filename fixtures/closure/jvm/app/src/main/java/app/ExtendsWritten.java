package app;

import legacy.Written;

class ExtendsWritten {
    static class Explicit extends Written {
        Explicit() {
            super(); //#written-java-super
        }
    }

    static class Added extends Written {
        Added() { //#written-java-added
        }
    }

    static class NoConstructor extends Written { //#written-java-none
    }

    Object anonymous() {
        return new Written() { //#written-java-anonymous
        };
    }

    Object direct() {
        return new Written(); //#written-java-new
    }
}
