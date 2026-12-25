package trees;

import java.util.function.Supplier;

public class JavaTree {
    String call(Branch branch) { //#java-call
        return branch.getLeaf().describe(); //#java-describe
    }

    Supplier<String> reference(Branch branch) {
        return branch.getLeaf()::named; //#java-named
    }

    String stored(Branch branch) { //#java-stored
        var leaf = branch.getLeaf();
        return leaf.held(); //#java-held
    }

    String field(Branch branch) {
        return branch.getLeaf().label; //#java-label
    }

    Box construct(Branch branch) { //#java-construct
        Box.take(branch.getLeaf()); //#java-take
        return new Box(branch.getLeaf()); //#java-new
    }

    int kotlin(Branch branch) { //#java-kotlin
        return branch.getBud().open() //#java-open
            + branch.getBud().getPetals(); //#java-petals
    }
}
