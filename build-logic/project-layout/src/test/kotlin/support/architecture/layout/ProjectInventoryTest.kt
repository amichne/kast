package support.architecture.layout

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import support.architecture.ModuleRole

class ProjectInventoryTest {
    private val header = "kind\tid\tdirectory\tcapability\trole\n"
    private val parent = "parent\t:symbol\tjvm/symbol\t-\t-\n"
    private val owner = "boundary\t:symbol:api\tjvm/model\tsymbol\tCONTRACT\n"
    private val member = "member\t:symbol:service\tjvm/impl\tsymbol\tSERVICE\n"

    @Test
    fun `capability ownership is independent of location and declaration order`() {
        val inventory = ProjectInventory.parse(header + member + parent + owner)
        assertEquals(":symbol:api", inventory.boundaries.getValue("symbol").id)
        assertEquals(ModuleRole.SERVICE, inventory.modules.single { it.id == ":symbol:service" }.role)
        assertEquals("jvm/symbol", inventory.directories.getValue(":symbol"))
    }

    @Test
    fun `locations are canonical and each project has one explicit place`() {
        reject("Duplicate project", parent + owner + owner)
        reject("Duplicate directory", parent + owner + member.replace("impl", "model"))
        reject("Missing parent", owner)
        reject("Invalid project", parent + owner.replace(":symbol:api", ":symbol::api"))
        for (path in listOf("/root", "home/../model", "jvm//model", "./module", "C:\\escape", "jvm/")) {
            reject("Invalid directory", parent + owner.replace("jvm/model", path))
        }
    }

    @Test
    fun `groups require exactly one trusted boundary and known roles`() {
        reject("Expected one boundary", parent + member)
        reject("Expected one boundary", parent + owner + member.replace("member", "boundary").replace("SERVICE", "CONTRACT"))
        reject("Invalid role", parent + owner.replace("CONTRACT", "MYSTERY"))
        reject("Invalid boundary role", parent + owner.replace("CONTRACT", "SERVICE"))
        reject("Invalid kind", parent + owner.replace("boundary", "unmapped"))
        reject("Invalid capability", parent + owner.replace("\tsymbol\t", "\t-\t"))
    }

    private fun reject(message: String, rows: String) {
        val failure = assertThrows<IllegalArgumentException> { val _ = ProjectInventory.parse(header + rows) }
        assertTrue(failure.message.orEmpty().contains(message), failure.message)
    }
}
