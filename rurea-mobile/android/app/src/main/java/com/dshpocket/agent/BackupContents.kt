package com.dshpocket.agent

import android.content.Context
import android.net.Uri
import com.dshpocket.agent.core.BackupArchive
import com.dshpocket.agent.core.DayBook
import com.dshpocket.agent.core.JournalPage
import com.dshpocket.agent.core.MiniAppStore
import com.dshpocket.agent.core.SoulPersonaPolicy
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption.REPLACE_EXISTING

/** What a backup holds besides the settings document: chats with their files, partners and mini app pictures. */
internal class BackupContents(private val app: Context, private val thread: AgentThreadStore, private val miniApps: MiniAppStore,
    private val topics: BuddyTopics, private val days: DayBook, private val buddy: (String) -> BuddyFiles) {
    private val home: File get() = app.filesDir.canonicalFile
    private val clocks get() = BuddyTimers.get(app)

    /** Checked, but not applied. [root] keeps the files until they are moved into place. */
    class Prepared(val root: File, val chats: List<JSONObject>, val partners: JSONObject, val photos: List<File>) {
        val chatIds = chats.map { it.getString("id") }.toSet()
    }

    fun write(out: BackupArchive.Writer): JSONObject {
        val files = LinkedHashMap<String, File>()
        var number = 0
        var talks = 0
        thread.exportChats { chat ->
            for (item in attachments(chat)) {
                val file = File(item.getString("localPath")).canonicalFile
                val id = item.getString("id")
                val name = file.path.removePrefix(home.path + File.separator).replace(File.separatorChar, '/')
                if (ATTACHMENT.matches(name)) {
                    files["files/$name"] = file
                    files["files/" + name.substringBeforeLast('/') + "/model_$id.jpg"] = File(file.parentFile, "model_$id.jpg")
                }
                // The copy under uploads/ stays behind, so the message must not point at it.
                item.put("localPath", if (ATTACHMENT.matches(name)) name else "agent-attachments/unavailable/file").put("uri", MARK).remove("workspacePath")
            }
            if (chat.optString("avatar").startsWith("file:")) chat.put("avatar", MARK)
            if (chat.getJSONArray("messages").length() + chat.getJSONArray("archived").length() > 0) talks++
            out.document("chats/${number++}.json", chat.toString())
        }
        val partners = thread.mainlines().filter { thread.buddyOf(it) == it }.map { id ->
            val store = buddy(id)
            val persona = store.soul.read()
            files["files/buddies/$id/avatar.png"] = File(store.directory, "avatar.png")
            JSONObject().put("id", id).put("persona", JSONObject().put("enabled", persona.enabled).put("text", persona.text))
                .put("memory", store.memory.list()).put("topics", store.topics.exportJson()).put("clock", clocks.exportJson(id))
                .put("journal", journal(id, store.journal))
        }
        out.document("partners.json", JSONObject().put("topics", topics.exportJson()).put("clock", clocks.exportJson(""))
            .put("partners", JSONArray(partners)).put("days", JSONObject(days.export())).toString())
        for (id in JSONObject(miniApps.snapshot()).keys()) for (photo in miniApps.listPhotos(id)) {
            val media = JSONObject(photo.toString()).getString("id")
            miniApps.resolvePhoto(id, media)?.let { files["miniapps/$id/$media.jpg"] = it.toFile() }
        }
        val present = files.filterValues { it.isFile }
        for ((name, file) in present) out.file(name, file)
        return counts(talks, partners.size, present.keys.count { "/model_" !in it })
    }

    fun read(root: File): Prepared {
        val chats = File(root, "chats").listFiles().orEmpty().sortedBy { it.nameWithoutExtension.toInt() }.map { JSONObject(it.readText()) }
        for (chat in chats) for (item in attachments(chat)) {
            BackupArchive.name(item.getString("localPath"))
            require(ATTACHMENT.matches(item.getString("localPath"))) { "备份里有无效的附件" }
        }
        thread.checkChats(chats)
        for (file in moved(root)) require(file.second.let { ATTACHMENT.matches(it) || AVATAR.matches(it) }) { "备份里有无效的附件" }
        val partners = JSONObject(File(root, "partners.json").readText())
        BuddyTopics.checkBackup(partners.getJSONObject("topics"))
        clocks.checkBackup("", partners.getJSONObject("clock"))
        partners.optJSONObject("days")?.let { days.check(it.toString()) }
        val chatIds = chats.map { it.getString("id") }.toSet()
        for (partner in partners.getJSONArray("partners").rows()) {
            val id = partner.getString("id")
            BuddyFiles.directory(app, id)
            require(id in chatIds) { "备份里有无法识别的伙伴" }
            partner.getJSONObject("persona").let { it.getBoolean("enabled"); SoulPersonaPolicy.validate(it.getString("text")) }
            LocalConfiguration.checkNotes(partner.getJSONArray("memory").rows())
            BuddyTopics.checkBackup(partner.getJSONObject("topics"))
            clocks.checkBackup(id, partner.getJSONObject("clock"))
            partner.optJSONObject("journal")?.let(::checkJournal)
        }
        val photos = File(root, "miniapps").walkTopDown().filter { it.isFile }.toList()
        for (photo in photos) {
            MiniAppStore.id(requireNotNull(photo.parentFile).name); MiniAppStore.mediaId(photo.nameWithoutExtension)
            val start = photo.inputStream().use { input -> input.read() to input.read() }
            require(photo.length() in 3..MiniAppStore.MAX_MEDIA_BYTES && start == (0xFF to 0xD8)) { "备份里有无效的照片" }
        }
        return Prepared(root, chats, partners, photos)
    }

    /** Files first, so a chat never names one that is not there. Every step may run twice. */
    fun applyChats(saved: Prepared, knownProfile: (String) -> Boolean) {
        for ((file, name) in moved(saved.root)) {
            val target = File(home, name)
            if (target.isFile && !AVATAR.matches(name)) continue
            check(target.parentFile!!.isDirectory || target.parentFile!!.mkdirs())
            Files.move(file.toPath(), target.toPath(), REPLACE_EXISTING)
        }
        for (chat in saved.chats) {
            for (item in attachments(chat)) {
                val file = File(home, item.getString("localPath"))
                item.put("localPath", file.path).put("uri", Uri.fromFile(file).toString())
            }
            if (chat.optString("avatar") == MARK) {
                val picture = File(BuddyFiles.directory(app, chat.getString("id")), "avatar.png")
                chat.put("avatar", if (picture.isFile) Uri.fromFile(picture).toString() else "leaf")
            }
        }
        thread.importChats(saved.chats, knownProfile)
        val now = System.currentTimeMillis()
        topics.restoreJson(saved.partners.getJSONObject("topics"))
        clocks.configure("", saved.partners.getJSONObject("clock"), now)
        saved.partners.optJSONObject("days")?.let { days.restore(it.toString()) }
        for (partner in saved.partners.getJSONArray("partners").rows()) {
            val id = partner.getString("id")
            val store = buddy(id)
            partner.getJSONObject("persona").let { store.soul.save(it.getBoolean("enabled"), it.getString("text")) }
            store.memory.restoreNotes(partner.getJSONArray("memory").rows())
            store.topics.restoreJson(partner.getJSONObject("topics"))
            clocks.configure(id, partner.getJSONObject("clock"), now)
            // Pages of a day that this phone has as well stay as they are here.
            partner.optJSONObject("journal")?.let { saved ->
                val here = store.journal.days().toSet()
                checkJournal(saved).filter { it.day !in here }.forEach(store.journal::save)
                clocks.setJournal(id, saved.getBoolean("on"), saved.getInt("minutes"), now)
            }
        }
    }

    /** After the mini apps themselves: a picture belongs to an app that exists. */
    fun applyPhotos(saved: Prepared) {
        val apps = JSONObject(miniApps.snapshot())
        for (photo in saved.photos) {
            val id = photo.parentFile!!.name
            if (apps.has(id)) miniApps.savePhoto(id, photo.readBytes(), photo.nameWithoutExtension)
        }
    }

    private fun journal(id: String, pages: BuddyJournal) = clocks.journal(id).let { clock ->
        JSONObject().put("on", clock.on).put("minutes", clock.minutes).put("pages", JSONArray(pages.days().mapNotNull(pages::read).map { JSONObject(it.toJson()) }))
    }

    /** Backups from before the journal have none. */
    private fun checkJournal(saved: JSONObject): List<JournalPage> {
        saved.getBoolean("on")
        require(saved.getInt("minutes") in 0 until 24 * 60)
        return saved.getJSONArray("pages").rows().map { JournalPage.parse(it.toString()) }
    }

    fun counts(saved: Prepared) = counts(saved.chats.count { it.getJSONArray("messages").length() + it.getJSONArray("archived").length() > 0 },
        saved.partners.getJSONArray("partners").length(), saved.photos.size + moved(saved.root).count { !it.first.name.startsWith("model_") })

    private fun counts(chats: Int, partners: Int, files: Int) = JSONObject().put("chats", chats).put("partners", partners).put("files", files)

    private fun moved(root: File): List<Pair<File, String>> = File(root, "files").let { base ->
        base.walkTopDown().filter { it.isFile }.map { it to it.relativeTo(base).path.replace(File.separatorChar, '/') }.toList()
    }

    private fun attachments(chat: JSONObject): List<JSONObject> = listOf("archived", "messages").flatMap { chat.getJSONArray(it).rows() }
        .flatMap { it.optJSONArray("attachments")?.rows().orEmpty() }

    private fun JSONArray.rows() = (0 until length()).map { getJSONObject(it) }

    private companion object {
        /** Stands for a place on this phone that is filled in when the backup is restored. */
        const val MARK = "backup:"
        val ATTACHMENT = Regex("(?:agent-attachments|buddies/buddy-[0-9a-f-]{36}/attachments)/[^/]{1,200}/[^/]{1,200}")
        val AVATAR = Regex("buddies/buddy-[0-9a-f-]{36}/avatar\\.png")
    }
}
