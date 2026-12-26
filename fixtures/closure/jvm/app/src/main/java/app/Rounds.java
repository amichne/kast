package app;

import java.util.Iterator;

public record Rounds(Iterator<String> iterator) implements Iterable<String> { //#rounds
    static int counted(Rounds rounds) { //#rounds-counted
        int count = 0;
        for (String round : rounds) { //#rounds-loop
            count += round.length();
        }
        return count;
    }
}
