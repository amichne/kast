package app;

import java.util.function.IntSupplier;
import legacy.AccessorsKt;

public class JavaAnonymous {
    public IntSupplier make() {
        return new IntSupplier() {
            @Override
            public int getAsInt() {
                return AccessorsKt.runAnonymous(); //#java-anonymous
            }
        };
    }
}
