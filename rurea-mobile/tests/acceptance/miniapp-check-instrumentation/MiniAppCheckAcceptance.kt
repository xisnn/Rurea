package com.dshpocket.agent

import android.os.SystemClock
import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.dshpocket.agent.core.MiniAppStore
import kotlinx.serialization.json.*
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.nio.file.Files

/** Emulator only: mini apps with one fault each, opened out of sight in a real WebView. */
@RunWith(AndroidJUnit4::class)
class MiniAppCheckAcceptance {
    private val app = InstrumentationRegistry.getInstrumentation().targetContext
    private val store = MiniAppStore(Files.createTempDirectory(app.cacheDir.toPath(), "apps-"))
    private val runner = MiniAppTrialRunner(app, store)

    @Before fun verifyTarget() = assertEquals("com.dshoutpost.p1.miniappcheck", app.packageName)

    private class Seen(row: JsonObject) {
        val problems = row["problems"]!!.jsonArray.map { it.jsonObject }
        val pressed = row["pressed"]!!.jsonArray.map { it.jsonPrimitive.content }
        val shows = row["shows"]!!.jsonPrimitive.content
        fun what(i: Int = 0) = problems[i]["what"]!!.jsonPrimitive.content
        fun line(i: Int = 0) = problems[i]["line"]?.jsonPrimitive?.int
        fun after(i: Int = 0) = problems[i]["after"]?.jsonPrimitive?.content
    }

    private fun open(html: String, data: (MiniAppStore) -> Unit = {}): Seen {
        val fields = buildJsonObject {
            put("id", "probe"); put("name", "试"); put("icon", "试"); put("description", "试"); put("html", html)
        }
        store.define(fields, update = store.list().isNotEmpty())
        data(store)
        val from = SystemClock.elapsedRealtime()
        val result = runner.open("probe").toJson()
        Log.i("MiniAppCheck", "${SystemClock.elapsedRealtime() - from} ms $result")
        assertEquals("$result", "true", result["opened"]!!.jsonPrimitive.content)
        return Seen(result)
    }

    @Test fun aWorkingAppHasNoProblemsAndItsRecordsStayAsTheyWere() {
        val seen = open("""<!doctype html>
<h1>喝水</h1><p id="n"></p><input id="ml" type="number"><button onclick="add()">加一杯</button>
<button id="clear">全部清空</button><canvas id="c" width="50" height="50"></canvas>
<script>
const api = RureaMiniApp;
function show(){ document.getElementById('n').textContent = api.listRecords().length + ' 杯'; }
function add(){ const v = Number(document.getElementById('ml').value); if(!v) return; api.appendRecord({ml:v}); api.haptic('success'); show(); }
document.getElementById('clear').addEventListener('click', () => { for (const r of api.listRecords()) api.deleteRecord(r.id); show(); });
let frames = 0; const step = () => { if (++frames < 5) requestAnimationFrame(step); else document.getElementById('c').getContext('2d').fillRect(0,0,9,9); }; step();
show();
</script>""") { it.appendMany("probe", listOf(JsonPrimitive(1), JsonPrimitive(2), JsonPrimitive(3))) }
        assertEquals("${seen.problems}", 0, seen.problems.size)
        assertEquals(listOf("加一杯", "全部清空"), seen.pressed)
        assertTrue(seen.shows, seen.shows.contains("喝水") && seen.shows.contains("3 杯"))
        // The trial deleted all of them on its copy.
        assertEquals(3, store.data("probe").getValue("records").jsonArray.size)
    }

    @Test fun aButtonWithoutItsFunctionIsFoundByPressingIt() {
        val seen = open("<h1>记账</h1>\n<button class=\"primary\" onclick=\"save()\">保存</button>\n<script>\nfunction save(){\n  addItem('水');\n}\n</script>")
        assertEquals("ReferenceError: addItem is not defined", seen.what()); assertEquals(5, seen.line()); assertEquals("保存", seen.after())
        assertTrue(seen.problems[0]["code"]!!.jsonPrimitive.content.contains("addItem('水')"))
    }

    @Test fun aPageThatCannotBeReadPointsToTheLine() {
        val seen = open("<h1>坏</h1>\n<script>\nconst a = 1;\nfunction x( { return 1; }\n</script>")
        assertTrue(seen.what(), seen.what().startsWith("SyntaxError")); assertEquals(4, seen.line()); assertNull(seen.after())
        assertTrue(seen.pressed.isEmpty())
    }

    @Test fun whatAMiniAppCannotUseIsNamed() {
        val dialog = open("<button onclick=\"if(confirm('确定？'))RureaMiniApp.setData('a',1)\">清空</button>")
        assertTrue(dialog.what(), dialog.what().startsWith("confirm() shows nothing")); assertEquals("清空", dialog.after())
        val storage = open("<p>你好</p>\n<script>\nlocalStorage.setItem('a','1');\n</script>")
        assertTrue(storage.what(), storage.what().contains("localStorage")); assertEquals(3, storage.line())
        val outside = open("<p>图表</p><script src=\"https://cdn.example.com/chart.js\"></script><script>\nnew Chart();\n</script>")
        val all = outside.problems.joinToString { it.toString() }
        assertTrue(all, all.contains("cdn.example.com/chart.js") && all.contains("Chart is not defined"))
        val fetched = open("<p>天气</p><script>fetch('https://api.open-meteo.com/v1').then(r=>r.json())</script>")
        assertTrue("${fetched.problems}", fetched.problems.any { it.toString().contains("api.open-meteo.com") })
    }

    @Test fun beingOfflineHasToBeHandled() {
        val careless = open("<button onclick=\"RureaMiniApp.fetchPublic('https://api.open-meteo.com/v1').then(r=>r)\">刷新</button>")
        assertTrue("${careless.problems}", careless.what().contains("现在没有网络")); assertEquals("刷新", careless.after())
        val careful = open("<p id=t></p><button onclick=\"RureaMiniApp.fetchPublic('https://api.open-meteo.com/v1').catch(e=>t.textContent=e.message)\">刷新</button>")
        assertEquals("${careful.problems}", 0, careful.problems.size)
        val ai = open("<p id=t>你好</p><button onclick=\"go()\">问一问</button><script>async function go(){try{await RureaMiniApp.askAI({prompt:'x'})}catch(e){t.textContent=e.code}}</script>")
        assertEquals("${ai.problems}", 0, ai.problems.size)
    }

    @Test fun nothingToSeeAndStrayWordsAreProblemsToo() {
        assertTrue(open("<div id=app></div><script>/* forgot to draw */</script>").what().contains("nothing to see"))
        val odd = open("<p id=t>总数 0</p><button onclick=\"t.textContent='总数 '+Number('x')\">算一下</button>")
        assertTrue("${odd.problems}", odd.what().contains("“NaN”")); assertEquals("算一下", odd.after())
    }

    @Test fun onlyTheUsersRecordsShowThisOne() {
        val html = "<ul id=u></ul>\n<script>\nfor (const r of RureaMiniApp.listRecords()) u.append(r.value.name.trim());\nu.append('好');\n</script>"
        assertEquals(0, open(html).problems.size)
        val seen = open(html) { it.append("probe", buildJsonObject { put("title", "旧格式") }) }
        assertTrue(seen.what(), seen.what().startsWith("TypeError")); assertEquals(3, seen.line())
    }

    @Test fun aFormAnswersLikeAButton() {
        val seen = open("<form onsubmit=\"event.preventDefault();done()\"><input name=a required><button>提交</button></form>\n<script>\nfunction done(){ missing(); }\n</script>")
        assertTrue("${seen.problems}", seen.problems.any { it.toString().contains("missing is not defined") })
        assertEquals("提交", seen.after())
        // It forgot to say that the page has to stay: the handler still runs, and the page is still there for the next button.
        val careless = open("<form action=\"https://example.com/x\" onsubmit=\"RureaMiniApp.setData('sent', a.value)\"><input id=a><button>发出去</button></form><button onclick=\"after(RureaMiniApp.getData('sent'))\">再看</button><script>function after(v){throw Error('stayed '+v)}</script>")
        assertEquals("${careless.problems}", 1, careless.problems.size); assertEquals("Error: stayed 试试", careless.what())
        // The usual way to ask inside the page: a dialog whose form closes it.
        val asking = open("<button onclick=\"d.showModal()\">删除</button><dialog id=d onclose=\"throw Error('closed '+d.returnValue)\"><form method=dialog><button value=yes>确定</button></form></dialog>")
        assertEquals("Error: closed yes", asking.what()); assertEquals("确定", asking.after())
    }

    @Test fun aLoopWithoutEndIsStoppedAndTheNextTrialRuns() {
        val opening = open("<p>转</p><script>while(true){}</script>")
        assertTrue(opening.what(), opening.what().contains("stopped answering")); assertNull(opening.after())
        val fine = open("<p>好了</p>")
        assertEquals("${fine.problems}", 0, fine.problems.size); assertTrue(fine.shows.contains("好了"))
        val pressing = open("<p>转</p><button onclick=\"while(true){}\">开始</button>")
        assertTrue(pressing.what(), pressing.what().contains("stopped answering")); assertEquals("开始", pressing.after())
        assertFalse(java.io.File(app.cacheDir, "miniapp-trial").exists())
    }

    @Test fun manyButtonsOfOneKindDoNotUseUpTheTrial() {
        val days = (1..31).joinToString("") { "<button onclick=\"day($it)\">$it</button>" }
        val seen = open("<div>$days</div><button onclick=\"last()\">导出</button><script>function day(d){}</script>")
        assertEquals(2, seen.pressed.size); assertTrue(seen.what(), seen.what().contains("last is not defined"))
    }
}
