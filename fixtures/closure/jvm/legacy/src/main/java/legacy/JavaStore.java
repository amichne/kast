package legacy;

public class JavaStore implements Store { //#java-store
    private int count;

    @Override //#java-save
    public int save(int value) {
        return MoneyKt.charge(); //#java-charge
    }

    public int getCount() { //#get-count
        return count;
    }

    @Override //#java-close
    public void close() {
    }
}
