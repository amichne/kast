package sample

fun run(formatter: Formatter, report: Report): List<String> {
    val out = mutableListOf<String>()
    out.add(formatter.format("a"))
    out.add(formatter.format(1))
    out.add(report.format("B"))
    out.add(formatter.pad("c"))
    out.add(formatter.pad("d", 4))
    out.add(formatter.inherited(" e "))
    out.add(wrap("f"))
    out.add(formatter.audit("g"))
    out.add(formatter.twice("h"))
    out.add(Formatter.peek(formatter).toString())
    each(listOf("i")) { out.add(formatter.format(it)) }
    return out
}

fun doubled(): Int = unitSize * 2
