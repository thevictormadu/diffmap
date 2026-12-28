package dev.diffmap

import com.intellij.openapi.application.ReadAction
import com.intellij.testFramework.fixtures.BasePlatformTestCase
import dev.diffmap.analysis.classNamesIn
import dev.diffmap.analysis.languageFor
import dev.diffmap.analysis.onlyClassIn

/** When a file and its class are one thing. Decided from the whole file. */
class OneBoxTest : BasePlatformTestCase() {
    private fun only(path: String, text: String): String? = ReadAction.compute<String?, Throwable> {
        val language = languageFor(path)!!
        onlyClassIn(language.parse(project, text, path), path, language)
    }

    private fun assertOne(path: String, text: String) = assertNotNull("$path: $text", only(path, text))
    private fun assertTwo(path: String, text: String) = assertNull("$path: $text", only(path, text))

    fun `test java`() {
        assertEquals("shop.Order", only("shop/Order.java", "package shop;\nimport java.util.List;\n/** One. */\nclass Order { void a() {} }"))
        assertOne("Order.java", "interface Order {}")
        assertOne("Order.java", "record Order(int id) {}")
        assertTwo("Order.java", "class Order {}\nclass Line {}")
        assertTwo("Order.java", "class Line {}")
        assertTwo("Order.java", "class Order { static class Line {} }")
        assertTwo("Order.java", "")
    }

    fun `test every class of a file is named, but not the file itself`() {
        fun names(path: String, text: String) = ReadAction.compute<Map<String, String>, Throwable> {
            val language = languageFor(path)!!
            classNamesIn(language.parse(project, text, path), language)
        }
        assertEquals(mapOf("shop.Order" to "Order", "shop.Order.Line" to "Order.Line", "shop.Fee" to "Fee"), names("shop/Order.java", "package shop;\nclass Order { static class Line {} }\nclass Fee {}"))
        assertEquals(listOf("Order"), names("Order.kt", "class Order\nfun total() = 1").values.toList())
    }

    fun `test kotlin`() {
        assertEquals("shop.Order", only("shop/Order.kt", "package shop\nclass Order { fun a() = 1 }"))
        assertOne("Order.kt", "object Order")
        assertTwo("Order.kt", "class Order\nfun total() = 1")
        assertTwo("Order.kt", "class Order\ntypealias Orders = List<Order>")
        assertTwo("Order.kt", "class Order { companion object { val a = 1 } }")
        assertTwo("Order.kt", "class Line")
    }

    fun `test groovy`() {
        assertOne("Order.groovy", "class Order { def a() {} }")
        assertTwo("Order.groovy", "class Order {}\nprintln 'hello'")
        assertTwo("Order.groovy", "class Order {}\nclass Line {}")
    }

    fun `test javascript and typescript`() {
        assertOne("Order.ts", "import { a } from './a';\nexport class Order { b() { a(); } }")
        assertOne("Order.ts", "export default class Order {}")
        assertOne("Order.js", "class Order {}\nexport { Order };")
        assertTwo("Order.ts", "export class Order {}\nexport function total() {}")
        assertTwo("Order.ts", "export class Order {}\nexport type Orders = Order[];")
        assertTwo("Order.ts", "export class Order {}\nexport * from './line';")
        assertTwo("Order.ts", "export class Order {}\ndeclare module 'x' {}")
        assertTwo("order.service.ts", "export class OrderService {}")
    }

    fun `test python`() {
        assertOne("Order.py", "import os\n\nclass Order:\n    def a(self):\n        pass\n")
        assertTwo("Order.py", "class Order:\n    pass\n\ndef total():\n    pass\n")
        assertTwo("Order.py", "class Order:\n    pass\n\nLIMIT = 3\n")
        assertTwo("order.py", "class Order:\n    pass\n")
    }
}
