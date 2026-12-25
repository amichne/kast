package app;

import static legacy.InteropNames.renamedForJava;

import java.util.function.IntSupplier;
import legacy.Derived;
import legacy.InteropNames;
import legacy.Level;
import legacy.MoneyKt;
import legacy.Settings;

public class JavaClient {
    private final IntSupplier supplier = MoneyKt::stored; //#java-method-reference

    public int run(Settings settings) {
        int total = renamedForJava(); //#java-renamed
        total += InteropNames.withDefault(1); //#java-overload
        settings.setLimit(4); //#java-set-limit
        total += settings.getLimit(); //#java-get-limit
        settings.setOpen(true); //#java-set-open
        Settings created = Settings.create(); //#java-create
        total += Settings.SIZE; //#java-size
        total += new Derived().getTitle().length(); //#java-title
        total += InteropNames.generic(1); //#java-generic
        IntSupplier later = () -> new Derived().greet(); //#java-greet
        return total + later.getAsInt() + Level.LOW.ordinal() + created.getLimit(); //#java-last
    }
}
