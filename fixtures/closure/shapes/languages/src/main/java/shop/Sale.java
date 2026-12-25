package shop;

class Sale implements Offer { //#sale
    @Override public int amount() { //#sale-amount
        return Price.cost() //#java-cost
            + Price.change(); //#java-change
    }
}
