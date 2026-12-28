package dev.diffmap

import dev.diffmap.model.MapJson
import dev.diffmap.model.MapModel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** Fixed maps that the layout and drawing tests share. */
internal fun testMap(name: String): MapModel =
    MapJson.decodeFromString(File(System.getProperty("diffmap.testData"), "maps/$name.json").readText())

class SampleTest {
    @Test
    fun `order service sample matches the plan`() {
        val model = testMap("order-service")
        assertEquals(
            listOf("OrderController.java", "OrderService.java", "OrderRepository.java", "EmailSender.java"),
            model.files.map { it.name },
        )
        val service = model.files[1]
        assertEquals(listOf("OrderService", "PriceCalculator"), model.classes.filter { it.fileId == service.id }.map { it.name })
        assertEquals(6, model.members.size)
        assertEquals(5, model.edges.size)
        assertEquals(listOf("Writes to database"), model.members.single { it.signature == "save(Order)" }.attention?.reasons)
    }

    @Test
    fun `grouped sample has two groups and every file belongs to one`() {
        val model = testMap("two-groups")
        assertEquals(listOf("order", "payment"), model.groups.map { it.name })
        assertEquals(model.groups.map { it.id }.toSet(), model.files.map { it.groupId }.toSet())
        assertEquals("service", model.files.single { it.name == "OrderService.java" }.layerLabel)
    }

    @Test
    fun `large sample has 100 methods and no dangling arrows`() {
        val model = testMap("hundred-methods")
        assertEquals(100, model.members.size)
        val ids = model.members.map { it.id }.toSet()
        assertEquals("IDs are unique", 100, ids.size)
        assertTrue(model.edges.all { it.from in ids && it.to in ids })
    }
}
