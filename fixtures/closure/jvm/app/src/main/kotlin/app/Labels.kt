package app

interface Client { //#client
    operator fun invoke(value: Int): Int //#client-invoke
}

fun Client.wrapped(): Client = //#wrapped
    object : Client {
        override fun invoke(value: Int): Int = this@wrapped(value) //#label-call
    }

fun wrapAll(client: Client): Client = client.wrapped() //#wrap-all
