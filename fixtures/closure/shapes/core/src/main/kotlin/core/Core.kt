package core

fun usedByTools(): Int = 1 //#used-by-tools

fun usedInside(): Int = usedByTools() //#used-inside
