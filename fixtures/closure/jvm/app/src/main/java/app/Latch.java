package app;

interface Latch { //#latch
    int hold(); //#latch-hold

    static Latch closed() { //#latch-closed
        return new Bolt(1); //#latch-bolt-new
    }
}

class Bolt implements Latch { //#latch-bolt
    final int width; //#latch-width

    Bolt(int width) { //#latch-bolt-made
        this.width = width; //#latch-width-written
    }

    @Override //#latch-bolt-hold
    public int hold() {
        return width; //#latch-width-read
    }
}

record Gap(int wide) { //#latch-gap-wide
    static Gap narrow() { //#latch-gap-narrow
        return new Gap(1);
    }
}
