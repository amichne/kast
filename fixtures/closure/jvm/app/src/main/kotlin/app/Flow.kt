package app

class Customer(val email: String)

object Transport {
    fun send(value: String) { //#send
        println(value) //#external
    }
}

fun loadCustomer(): Customer = Customer("a@example.com") //#load-customer

fun checkout() { //#checkout
    val customer = loadCustomer() //#seed
    render(customer)
}

fun render(customer: Customer) { //#render
    val to = customer.email
    Transport.send(to) //#send-call
}

fun chargeAndRefund(): Int = checkoutStep() + refundStep() //#both-steps

fun chargeStepOnly(): Int = checkoutStep() //#checkout-only

fun checkoutStep(): Int = 1 //#checkout-step

fun refundStep(): Int = 1 //#refund-step

fun tested(): Int = 1 //#tested

fun untested(): Int = tested() //#untested
