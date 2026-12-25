package trees;

import lombok.Getter;

@Getter
public class Branch {
    private Leaf leaf = new Leaf(); //#branch-leaf
    private Bud bud = new Bud();
    private Leaf unused = new Leaf(); //#branch-unused
}
