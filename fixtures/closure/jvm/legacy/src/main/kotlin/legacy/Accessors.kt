package legacy

fun behindGetter(): Int = 1 //#behind-getter

val computedTotal: Int get() = behindGetter() //#computed-total

fun readsTotal(): Int = computedTotal //#reads-total

fun behindSetter(): Int = 1 //#behind-setter

var checked: Int = 0 //#checked
    set(value) { field = value + behindSetter() } //#checked-setter

fun writesChecked() { checked = 1 } //#writes-checked

fun readsChecked(): Int = checked //#reads-checked

val plain: Int = 1 //#plain

fun readsPlain(): Int = plain //#reads-plain

fun runLater(): Int = 1 //#run-later

fun runInline(): Int = 1 //#run-inline

fun runAnonymous(): Int = 1 //#run-anonymous
