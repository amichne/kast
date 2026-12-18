package io.github.amichne.kast.relation.intellij

import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.util.Computable
import com.intellij.psi.search.GlobalSearchScope
import io.github.amichne.kast.workspace.intellij.read.IntellijReadCall
import io.github.amichne.kast.workspace.intellij.read.IntellijReadCallScope
import io.github.amichne.kast.workspace.intellij.read.IntellijReadContributor
import io.github.amichne.kast.workspace.intellij.read.IntellijReadCounter
import io.github.amichne.kast.workspace.intellij.read.IntellijReadObservation
import io.github.amichne.kast.workspace.intellij.read.IntellijReadTermination

/**
 * The convention inventory walks the whole syntax tree of each file that spells its syntax. A grant that expires during
 * that walk must stop it at the next element, before any site of the file reaches confirmation.
 */
class NativeConventionWalkAdmissionTest : NativeConventionFixture() {
    override val fixtureSdkName = "convention-walk-admission-jdk"

    fun testAGrantThatExpiresInsideOneFileStopsItsWalk() {
        val fixture = conventionFixture(SOURCE)
        val observation = ExpireAfterFileWalkStarts()
        val confirmed = mutableListOf<String>()
        val finished =
            ApplicationManager.getApplication()
                .runReadAction(
                    Computable {
                        ConventionSiteSearch.Inventory(
                                project,
                                ConventionSiteSyntax.IndexedRead,
                                GlobalSearchScope.fileScope(project, fixture.callerFile),
                            )
                            .forEachSite(
                                NativeRelationScopeAdmission(observation, observation::admit),
                                IntellijRelationCollector(fixture.request, { 0L }, observation),
                                observation,
                            ) { reference ->
                                confirmed += reference.element.text
                                true
                            }
                    }
                )
        assertFalse("An expired grant must stop the inventory", finished)
        assertEmpty("No site of the file may reach confirmation", confirmed)
        assertEquals("The walk stops at its second element", WALK_ADMISSIONS, observation.walkAdmissions)
    }

    /** Grants every admission until the file is read, then one element of its walk, then none. */
    private class ExpireAfterFileWalkStarts : IntellijReadObservation {
        private var fileRead = false
        var walkAdmissions = 0
            private set

        fun admit(): IntellijRelationProviderEnumerationAdmission {
            if (!fileRead) return IntellijRelationProviderEnumerationAdmission.READY
            walkAdmissions++
            return when (walkAdmissions) {
                1 -> IntellijRelationProviderEnumerationAdmission.READY
                else -> IntellijRelationProviderEnumerationAdmission.HALTED
            }
        }

        override fun enterCall(call: IntellijReadCall): IntellijReadCallScope {
            if (call == IntellijReadCall.PSI_FIND_FILE) fileRead = true
            return IntellijReadCallScope.None
        }

        override fun count(counter: IntellijReadCounter, contributor: IntellijReadContributor, amount: Int) = Unit

        override fun terminated(reason: IntellijReadTermination, contributor: IntellijReadContributor) = Unit
    }

    private companion object {
        const val WALK_ADMISSIONS = 2

        val SOURCE =
            """
            package consumer

            class Grid { operator fun get(index: Int) = index }
            fun useFirst(grid: Grid) = grid[0]
            fun useSecond(grid: Grid) = grid[1]
            """
                .trimIndent()
    }
}
