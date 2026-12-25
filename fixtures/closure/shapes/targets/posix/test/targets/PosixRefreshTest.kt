package targets

fun refreshes(): Boolean = refresh(PosixCache()) == 2
