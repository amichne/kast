package app;

class ExtendsJavaPlain {
    static class Explicit extends JavaPlain { //#java-plain-java-explicit-type
        Explicit() {
            super(); //#java-plain-java-super
        }
    }

    static class Added extends JavaPlain { //#java-plain-java-added-type
        Added() { //#java-plain-java-added
        }
    }

    static class NoConstructor extends JavaPlain { //#java-plain-java-none
    }

    Object anonymous() {
        return new JavaPlain() { //#java-plain-java-anonymous
        };
    }

    Object direct() {
        return new JavaPlain(); //#java-plain-java-new
    }
}
