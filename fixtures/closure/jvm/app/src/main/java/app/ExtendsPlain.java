package app;

import legacy.Plain;

class ExtendsPlain {
    static class Explicit extends Plain {
        Explicit() {
            super(); //#plain-java-super
        }
    }

    static class Added extends Plain {
        Added() { //#plain-java-added
        }
    }

    static class NoConstructor extends Plain { //#plain-java-none
    }

    Object anonymous() {
        return new Plain() { //#plain-java-anonymous
        };
    }

    Object direct() {
        return new Plain(); //#plain-java-new
    }
}
