package com.dshpocket.agent.core

import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Test

class BrowserPagePartsTest {
    private class Link(val at: Int, val label: String, val href: String = "https://news.example.com/2027/01/02/$label.html?from=home")

    private fun page(text: String, links: List<Link> = emptyList(), tables: String = "[]", more: Map<String, JsonElement> = emptyMap()) = JsonObject(mapOf(
        "url" to JsonPrimitive("https://news.example.com/"), "documentId" to JsonPrimitive("d"), "title" to JsonPrimitive("要闻"), "text" to JsonPrimitive(text),
        "controls" to JsonArray(links.mapIndexed { i, it -> buildJsonObject {
            put("ref", "k3f9a2-$i"); put("kind", "a"); put("type", ""); put("isPassword", false); put("label", it.label); put("name", ""); put("filled", JsonNull)
            put("submit", false); put("payment", false); put("href", it.href); put("destination", JsonNull)
        } }),
        "places" to JsonArray(links.map { JsonPrimitive(it.at) }), "tables" to Json.parseToJsonElement(tables)) + more)

    private fun JsonObject.labels() = getValue("controls").jsonArray.map { it.jsonObject.getValue("label").jsonPrimitive.content }
    private fun JsonObject.text() = getValue("text").jsonPrimitive.content
    private fun JsonObject.number(name: String) = (this[name] as? JsonPrimitive)?.intOrNull
    private fun BrowserPageReading.at(page: JsonObject, part: Int = 1) = Json.parseToJsonElement(part(page.toString(), part)).jsonObject
    private fun BrowserPageReading.all(page: JsonObject): List<JsonObject> {
        val first = at(page)
        return listOf(first) + (2..(first.number("parts") ?: 1)).map { at(page, it) }
    }

    @Test fun `a short page comes in one piece and without empty flags`() {
        val controls = """[{"ref":"a-1","kind":"input","type":"search","isPassword":false,"label":"搜索","name":"q","filled":false,"submit":false,"payment":false,"search":true,"href":null,"destination":"https://x.example/found"},
            {"ref":"a-2","kind":"button","type":"submit","isPassword":false,"label":"立即付款","name":"go","filled":null,"submit":true,"payment":true,"href":null,"destination":"https://x.example/pay"},
            {"ref":"a-3","kind":"h2","label":"外部链接","folded":true}]"""
        val page = page("绣球 68 元", more = mapOf("controls" to Json.parseToJsonElement(controls), "places" to JsonArray(emptyList()), "unread" to JsonArray(emptyList())))
        val seen = BrowserPageReading().at(page)
        assertEquals(setOf("url", "title", "text", "controls", "whole", "source"), seen.keys)
        assertEquals("""[{"ref":"a-1","kind":"input","type":"search","label":"搜索","name":"q","filled":false,"search":true},""" +
            """{"ref":"a-2","kind":"button","type":"submit","label":"立即付款","submit":true,"payment":true,"destination":"https://x.example/pay"},{"ref":"a-3","kind":"h2","label":"外部链接","folded":true}]""", seen["controls"].toString())
    }

    /** Measured: 2901 characters of text and 121 links, of which 46 reached the model. */
    @Test fun `every link of a news page can be read`() {
        val headline = "城里开了一家新的花店，周末有活动 "
        val page = page(headline.repeat(121), List(121) { Link(it * headline.length, "第${it + 1}条") })
        val parts = BrowserPageReading().all(page)
        assertEquals((1..121).map { "第${it}条" }, parts.flatMap { it.labels() })
        assertTrue("the first part says what the page is about", parts[0].text().length > 1000 && parts[0].labels().size > 40)
        assertTrue(parts.all { it.toString().length <= AgentLoop.MAX_TOOL_RESULT_CHARS })
        assertEquals(listOf(2, null), listOf(parts.first(), parts.last()).map { it.number("nextPart") })
        assertTrue("as many headlines as links in each", parts.all { part -> Regex("花店").findAll(part.text()).count().let { kotlin.math.abs(it - part.labels().size) <= 1 } })
    }

    /** Seen with a real model: it opened the section, read the part with the button again, and its words had come in another part. */
    @Test fun `what a section opens to is in the part with its button`() {
        val text = List(400) { "这一节说到品种 $it，喜欢干燥的土。" }.joinToString("")
        val links = List(400) { Link(text.length * it / 400, "品种 $it") }
        fun page(rest: String) = page("$text 外部链接$rest", links + Link(text.length + 1, "外部链接"))
        val reading = BrowserPageReading()
        val closed = reading.all(page(""))
        val open = reading.at(page(" 深蓝色的灯"), closed.size)
        assertTrue(closed.size > 2 && "外部链接" in closed.last().labels())
        assertTrue(open.toString().takeLast(300), "深蓝色的灯" in open.text() && "外部链接" in open.labels())
    }

    @Test fun `a long article is read to its last word`() {
        val text = List(3_640) { "第 $it 天，“浇水”看盆土，干了再浇。" }.joinToString("") + "尾声 🌸"
        val page = page(text, listOf(Link(0, "目录"), Link(30_000, "中间的链接"), Link(text.length, "下一篇")))
        val parts = BrowserPageReading().all(page)
        assertEquals(text, parts.joinToString("") { it.text() })
        assertTrue("no sentence is torn apart", parts.dropLast(1).all { it.text().endsWith("。") })
        assertTrue(parts.all { it.toString().length <= AgentLoop.MAX_TOOL_RESULT_CHARS })
        assertTrue("no part is wasted", parts.dropLast(1).all { it.toString().length > 14_000 })
        assertEquals(listOf("目录"), parts.first().labels())
        assertEquals("下一篇", parts.last().labels().last())
        val at = parts.indexOfFirst { "中间的链接" in it.labels() }
        val before = parts.take(at).sumOf { it.text().length }
        assertTrue("a link stands with its text", 30_000 in before..before + parts[at].text().length)
    }

    @Test fun `words that cannot be cut at a sentence are cut all the same`() {
        for (text in listOf("花".repeat(40_000), "🌸".repeat(20_000), "\"\\".repeat(20_000))) {
            val parts = BrowserPageReading().all(page(text))
            assertEquals(text, parts.joinToString("") { it.text() })
            assertTrue(parts.all { it.toString().length <= AgentLoop.MAX_TOOL_RESULT_CHARS })
        }
    }

    @Test fun `a page is whole once all of its parts were read`() {
        val whole = mapOf("unread" to JsonArray(emptyList()))
        val page = page("浇水看盆土。".repeat(4_000), more = whole)
        val reading = BrowserPageReading()
        assertFalse("nothing was read", reading.complete)
        assertNull(reading.at(page, 2)["whole"])
        assertFalse(reading.complete)
        assertEquals("true", reading.at(page)["whole"].toString())
        assertTrue(reading.complete)
        reading.at(JsonObject(page + ("controls" to Json.parseToJsonElement("[]")) + ("places" to JsonNull)), 2)
        assertTrue("the same words", reading.complete)
        val longer = page("浇水看盆土。".repeat(4_001), more = whole)
        assertNull("another text", reading.at(longer, 2)["whole"])
        assertFalse(reading.complete)
        val rest = JsonArray(listOf("further down", "picture").map(::JsonPrimitive))
        val parts = BrowserPageReading().all(page("浇水看盆土。".repeat(4_000), more = mapOf("unread" to rest)))
        assertEquals("what was left out is said with the last part", listOf(null, rest), listOf(parts.first()["unread"], parts.last()["unread"]))
        assertTrue(parts.none { "whole" in it })
        for (wanted in listOf(7, 0, -1)) assertEquals("there is no such part any more", "短", reading.at(page("短"), wanted).text())
    }

    @Test fun `long addresses and tables leave room for the rest`() {
        val links = listOf(Link(0, "a", "https://shop.example.com/item/1?" + "utm_source=home&".repeat(40)), Link(0, "b", "https://shop.example.com/" + "x".repeat(400)), Link(0, "c", "https://shop.example.com/item/3?id=3"))
        val rows = List(80) { """["第 $it 行","${"花".repeat(150)}"]""" }.joinToString(",", "[", "]")
        val parts = BrowserPageReading().all(page("价目表", links, """[{"headers":["名","说明"],"rows":$rows,"at":0,"rowsLeft":5}]""", mapOf("moreControls" to JsonPrimitive(12), "textCut" to JsonPrimitive(true))))
        val hrefs = parts.flatMap { it.getValue("controls").jsonArray }.map { it.jsonObject.getValue("href").jsonPrimitive.content }
        assertEquals("https://shop.example.com/item/1?…", hrefs[0])
        assertTrue(hrefs[1].length == 201 && hrefs[1].endsWith("…"))
        assertEquals("https://shop.example.com/item/3?id=3", hrefs[2])
        val table = parts.first().getValue("tables").jsonArray.single().jsonObject
        assertEquals(85, table.getValue("rows").jsonArray.size + table.number("rowsLeft")!!)
        assertTrue(table.getValue("rows").jsonArray.size > 30)
        assertEquals(listOf("12", "true"), listOf(parts.last()["controlsLeft"].toString(), parts.last()["textCut"].toString()))
    }

    /** What the page script says goes through the extractor first. */
    @Test fun `the extractor keeps what the parts need`() {
        val raw = """{"url":"https://example.com/","documentId":"d","title":"t","text":"${"花".repeat(20_000)}","tables":[{"headers":[],"rows":[["a"]],"at":7,"rowsLeft":3}],
            "controls":[{"ref":"r-1","kind":"a","label":"下一篇","folded":true}],"places":[20000],"moreControls":4,"textCut":true}"""
        val page = BrowserPageExtractor.project(raw)
        assertEquals(20_000, page.text().length)
        assertEquals("true", page.getValue("controls").jsonArray.single().jsonObject["folded"].toString())
        assertEquals(listOf("[20000]", "4", "true"), listOf("places", "moreControls", "textCut").map { page[it].toString() })
        assertEquals(listOf(7, 3), page.getValue("tables").jsonArray.single().jsonObject.let { listOf(it.number("at"), it.number("rowsLeft")) })
    }
}
