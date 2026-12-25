package app;

import legacy.Sized;

class ExtendsSized {
    static class Explicit extends Sized {
        Explicit() {
            super(); //#sized-java-super
        }
    }

    static class Added extends Sized {
        Added() { //#sized-java-added
        }
    }

    static class NoConstructor extends Sized { //#sized-java-none
    }

    Object anonymous() {
        return new Sized() { //#sized-java-anonymous
        };
    }

    Object direct() {
        return new Sized(); //#sized-java-new
    }
}
