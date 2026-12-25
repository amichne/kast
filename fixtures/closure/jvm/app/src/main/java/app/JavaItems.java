package app;

import java.util.Iterator;
import java.util.List;

public class JavaItems implements Iterable<Integer>, AutoCloseable { //#java-items
    @Override
    public Iterator<Integer> iterator() { //#items-iterator
        return List.of(1).iterator();
    }

    @Override
    public void close() { //#items-close
    }

    @Override
    public boolean equals(Object other) { //#items-equals
        return other == this;
    }

    @Override
    public int hashCode() {
        return 1;
    }
}
