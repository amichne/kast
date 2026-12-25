package app

import legacy.Plain
import legacy.Plain as Renamed
import legacy.Sized
import legacy.Written

typealias Named = Plain

class FromAlias : Named {
    constructor() : super() //#plain-kotlin-alias
}

class FromImport : Renamed {
    constructor() : super() //#plain-kotlin-import
}

class PlainPrimary : Plain() //#plain-kotlin-primary

class PlainExplicit : Plain {
    constructor() : super() //#plain-kotlin-super
}

class PlainAdded : Plain {
    constructor() //#plain-kotlin-added
}

fun objectPlain(): Any = object : Plain() {} //#plain-kotlin-object

fun directPlain(): Any = Plain() //#plain-kotlin-new

class SizedPrimary : Sized() //#sized-kotlin-primary

class SizedExplicit : Sized {
    constructor() : super() //#sized-kotlin-super
}

class SizedAdded : Sized {
    constructor() //#sized-kotlin-added
}

fun objectSized(): Any = object : Sized() {} //#sized-kotlin-object

fun directSized(): Any = Sized() //#sized-kotlin-new

class WrittenPrimary : Written() //#written-kotlin-primary

class WrittenExplicit : Written {
    constructor() : super() //#written-kotlin-super
}

class WrittenAdded : Written {
    constructor() //#written-kotlin-added
}

fun objectWritten(): Any = object : Written() {} //#written-kotlin-object

fun directWritten(): Any = Written() //#written-kotlin-new

class JavaPlainPrimary : JavaPlain() //#java-plain-kotlin-primary

class JavaPlainExplicit : JavaPlain { //#java-plain-kotlin-explicit-type
    constructor() : super() //#java-plain-kotlin-super
}

class JavaPlainAdded : JavaPlain { //#java-plain-kotlin-added-type
    constructor() //#java-plain-kotlin-added
}

fun objectJavaPlain(): Any = object : JavaPlain() {} //#java-plain-kotlin-object

fun directJavaPlain(): Any = JavaPlain() //#java-plain-kotlin-new

class JavaWrittenPrimary : JavaWritten() //#java-written-kotlin-primary

class JavaWrittenExplicit : JavaWritten {
    constructor() : super() //#java-written-kotlin-super
}

class JavaWrittenAdded : JavaWritten {
    constructor() //#java-written-kotlin-added
}

fun objectJavaWritten(): Any = object : JavaWritten() {} //#java-written-kotlin-object

fun directJavaWritten(): Any = JavaWritten() //#java-written-kotlin-new
