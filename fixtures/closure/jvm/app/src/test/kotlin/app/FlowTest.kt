package app

import legacy.twice

fun testsTested(): Int = twice { tested() } //#tests-tested

fun testsRender() = render(loadCustomer()) //#tests-render
