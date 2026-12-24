package app;

import java.util.List;
import java.util.function.IntSupplier;
import legacy.AccessorsKt;

public class JavaLambdas {
    private IntSupplier kept;

    public void keep() {
        kept = () -> AccessorsKt.runLater(); //#java-stored-lambda
    }

    public int fire() {
        return kept.getAsInt();
    }

    public void each(List<Integer> values) {
        values.forEach(value -> AccessorsKt.runInline()); //#java-foreach
    }
}
