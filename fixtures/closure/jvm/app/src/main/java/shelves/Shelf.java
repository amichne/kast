package shelves;

import java.util.AbstractCollection;
import java.util.Iterator;
import java.util.List;

/** Kotlin reads `size()` of a collection as a property. */
public class Shelf extends AbstractCollection<Price> {
    private final List<Price> prices = List.of();

    @Override public Iterator<Price> iterator() { return prices.iterator(); }

    @Override public int size() { return Labels.counted(); } //#shelf-size

    static Price cheapest() { return new Price(1); } //#shelf-cheapest
}
