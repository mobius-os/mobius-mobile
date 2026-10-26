package you.mobius.app

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

class SharedFoldersTest {
    private class MemoryStore : KeyValueStore {
        val values = mutableMapOf<String, String>()
        override fun getString(key: String) = values[key]
        override fun putString(key: String, value: String) {
            values[key] = value
        }

        override fun remove(key: String) {
            values.remove(key)
        }
    }

    /** A picked folder "Photos" holding a.txt and the folder trip/. */
    private class FakeAccess : FolderAccess {
        var picked: PickedFolder? = PickedFolder("tree://photos", "Photos")
        var known = setOf("tree://photos")
        val released = mutableListOf<String>()
        override var onLocationRenewed: (old: String, new: String) -> Unit = { _, _ -> }
        val reads = mutableListOf<Pair<Long, Int>>()
        val content = "hello world".encodeToByteArray()

        /** While set, the picker stays open until it's completed. */
        var open: CompletableDeferred<Unit>? = null

        /** The page goes away just as the user picks. */
        var pageLeavesWhilePicking = false

        override suspend fun pick(): PickedFolder? {
            open?.await()
            if (pageLeavesWhilePicking) currentCoroutineContext().cancel()
            return picked
        }

        override fun list(location: String, path: List<String>): List<FolderEntry> {
            if (location !in known) throw FolderException(FolderProblem.NeedsPermission)
            if (path.isNotEmpty()) throw FolderException(FolderProblem.NotFound, path)
            return listOf(
                FolderEntry(
                    "a.txt",
                    isFolder = false,
                    size = content.size.toLong(),
                    modified = 1_000,
                    type = "text/plain",
                ),
                FolderEntry("trip", isFolder = true),
            )
        }

        override fun entry(location: String, path: List<String>) = list(location, emptyList()).first {
            it.name ==
                path.last()
        }

        override fun read(location: String, path: List<String>, offset: Long, length: Int): FileBytes {
            reads += offset to length
            val from = offset.toInt().coerceAtMost(content.size)
            return FileBytes(
                content.size.toLong(),
                content.copyOfRange(from, (from + length).coerceAtMost(content.size)),
            )
        }

        override fun release(location: String) {
            released += location
        }
    }

    private object FakeTexts : FolderTexts {
        override suspend fun problem(problem: FolderProblem, path: String) = "$problem at '$path'"
        override suspend fun unnamedFolder() = "Unnamed"
    }

    private val store = MemoryStore()
    private val access = FakeAccess()

    private fun folders(scheduler: kotlinx.coroutines.test.TestCoroutineScheduler) =
        SharedFolders(access, store, StandardTestDispatcher(scheduler), FakeTexts)

    private fun parse(reply: String): JsonElement = Json.parseToJsonElement(reply)

    @Test
    fun pickedFolderIsReachedOnlyThroughItsId() = runTest {
        val folders = folders(testScheduler)
        val picked = parse(folders.handle(PICK_FOLDER, FolderMessage())).jsonObject
        assertEquals("Photos", picked["name"]!!.jsonPrimitive.content)
        val id = picked["id"]!!.jsonPrimitive.content
        assertTrue(id.matches(Regex("[A-Za-z0-9_-]{16}")))
        // The page never sees where the folder is.
        assertTrue("tree://" !in picked.toString())

        val listed = parse(folders.handle(LIST_FOLDER, FolderMessage(id = id, path = ""))).jsonObject
        val entries = listed["entries"]!!.jsonArray.map { it.jsonObject }
        assertEquals(listOf("a.txt", "trip"), entries.map { it["name"]!!.jsonPrimitive.content })
        assertEquals("file", entries[0]["kind"]!!.jsonPrimitive.content)
        assertEquals("11", entries[0]["size"]!!.jsonPrimitive.content)
        assertEquals("folder", entries[1]["kind"]!!.jsonPrimitive.content)
        assertEquals(null, entries[1]["size"])
    }

    @Test
    fun cancellingThePickerRepliesNull() = runTest {
        access.picked = null
        assertEquals(JsonNull, parse(folders(testScheduler).handle(PICK_FOLDER, FolderMessage())))
        assertTrue(store.values.isEmpty())
    }

    @Test
    fun readReturnsBase64AndTheWholeSize() = runTest {
        val folders = folders(testScheduler)
        val id = parse(folders.handle(PICK_FOLDER, FolderMessage())).jsonObject["id"]!!.jsonPrimitive.content
        val reply = parse(
            folders.handle(READ_FOLDER_FILE, FolderMessage(id, "a.txt", offset = 6.0, length = 5.0)),
        ).jsonObject
        assertEquals("11", reply["size"]!!.jsonPrimitive.content)
        assertEquals("d29ybGQ=", reply["data"]!!.jsonPrimitive.content) // "world"
    }

    @Test
    fun readsAreCappedAndOddNumbersIgnored() = runTest {
        val folders = folders(testScheduler)
        val id = parse(folders.handle(PICK_FOLDER, FolderMessage())).jsonObject["id"]!!.jsonPrimitive.content
        folders.handle(READ_FOLDER_FILE, FolderMessage(id, "a.txt", offset = -5.0, length = 1e12))
        folders.handle(READ_FOLDER_FILE, FolderMessage(id, "a.txt", offset = Double.NaN, length = null))
        folders.handle(READ_FOLDER_FILE, FolderMessage(id, "a.txt", offset = 3.0, length = 0.0))
        // No length reads as much as it can.
        assertEquals(listOf(0L to MAX_FOLDER_READ_BYTES, 0L to MAX_FOLDER_READ_BYTES, 3L to 0), access.reads)
    }

    @Test
    fun unknownIdAsksForThePickAgain() = runTest {
        val reply = parse(folders(testScheduler).handle(LIST_FOLDER, FolderMessage(id = "nope", path = ""))).jsonObject
        assertEquals("needs_permission", reply["error"]!!.jsonObject["code"]!!.jsonPrimitive.content)
    }

    @Test
    fun platformErrorsReachThePageAsCodes() = runTest {
        val folders = folders(testScheduler)
        val id = parse(folders.handle(PICK_FOLDER, FolderMessage())).jsonObject["id"]!!.jsonPrimitive.content
        val reply = parse(folders.handle(LIST_FOLDER, FolderMessage(id = id, path = "trip/missing"))).jsonObject
        val error = reply["error"]!!.jsonObject
        assertEquals("not_found", error["code"]!!.jsonPrimitive.content)
        assertEquals("NotFound at 'trip/missing'", error["message"]!!.jsonPrimitive.content)
    }

    @Test
    fun aFolderWithoutANameGetsOne() = runTest {
        access.picked = PickedFolder("tree://photos", null)
        val picked = parse(folders(testScheduler).handle(PICK_FOLDER, FolderMessage())).jsonObject
        assertEquals("Unnamed", picked["name"]!!.jsonPrimitive.content)
    }

    @Test
    fun forgettingReleasesTheFolder() = runTest {
        val folders = folders(testScheduler)
        val id = parse(folders.handle(PICK_FOLDER, FolderMessage())).jsonObject["id"]!!.jsonPrimitive.content
        assertEquals(JsonNull, parse(folders.handle(FORGET_FOLDER, FolderMessage(id = id))))
        assertEquals(listOf("tree://photos"), access.released)
        assertTrue(store.values.isEmpty())
        val reply = parse(folders.handle(LIST_FOLDER, FolderMessage(id = id, path = ""))).jsonObject
        assertEquals("needs_permission", reply["error"]!!.jsonObject["code"]!!.jsonPrimitive.content)
    }

    @Test
    fun forgettingOneIdKeepsTheFolderForItsOtherIds() = runTest {
        val folders = folders(testScheduler)
        // Pick again, or picking the same folder twice, gives the same folder a second id.
        val first = parse(folders.handle(PICK_FOLDER, FolderMessage())).jsonObject["id"]!!.jsonPrimitive.content
        val second = parse(folders.handle(PICK_FOLDER, FolderMessage())).jsonObject["id"]!!.jsonPrimitive.content
        folders.handle(FORGET_FOLDER, FolderMessage(id = first))
        assertEquals(emptyList(), access.released)
        val listed = parse(folders.handle(LIST_FOLDER, FolderMessage(id = second, path = ""))).jsonObject
        assertEquals(2, listed["entries"]!!.jsonArray.size)

        folders.handle(FORGET_FOLDER, FolderMessage(id = second))
        assertEquals(listOf("tree://photos"), access.released)
        assertTrue(store.values.isEmpty())
    }

    @Test
    fun aRenewedLocationReplacesTheStaleOneForEveryIdOfThatFolder() = runTest {
        val folders = folders(testScheduler)
        val photos = parse(folders.handle(PICK_FOLDER, FolderMessage())).jsonObject["id"]!!.jsonPrimitive.content
        val samePhotos = parse(folders.handle(PICK_FOLDER, FolderMessage())).jsonObject["id"]!!.jsonPrimitive.content
        access.picked = PickedFolder("tree://music", "Music")
        val music = parse(folders.handle(PICK_FOLDER, FolderMessage())).jsonObject["id"]!!.jsonPrimitive.content

        access.known = setOf("bookmark://photos-renewed")
        access.onLocationRenewed("tree://photos", "bookmark://photos-renewed")
        listOf(photos, samePhotos).forEach { id ->
            val listed = parse(folders.handle(LIST_FOLDER, FolderMessage(id = id, path = ""))).jsonObject
            assertTrue("entries" in listed, "$id still opens the folder")
        }
        assertEquals("tree://music", store.values["sharedFolder.$music"])
    }

    @Test
    fun aRenewalDoesNotBringBackAForgottenFolder() = runTest {
        val folders = folders(testScheduler)
        val id = parse(folders.handle(PICK_FOLDER, FolderMessage())).jsonObject["id"]!!.jsonPrimitive.content
        // A read on the background thread renews the bookmark, and before the renewal is saved, the
        // page forgets the folder.
        folders.handle(FORGET_FOLDER, FolderMessage(id = id))
        access.onLocationRenewed("tree://photos", "bookmark://photos-renewed")
        folders.handle(LIST_FOLDER, FolderMessage(id = id, path = ""))
        assertTrue(store.values.isEmpty())
    }

    @Test
    fun forgettingAFolderWhileItIsPickedAgainKeepsIt() = runTest {
        val folders = folders(testScheduler)
        val old = parse(folders.handle(PICK_FOLDER, FolderMessage())).jsonObject["id"]!!.jsonPrimitive.content
        access.open = CompletableDeferred()
        val pickAgain = async { parse(folders.handle(PICK_FOLDER, FolderMessage())).jsonObject }
        runCurrent()
        folders.handle(FORGET_FOLDER, FolderMessage(id = old))
        access.open!!.complete(Unit)
        val new = pickAgain.await()["id"]!!.jsonPrimitive.content
        assertEquals(emptyList(), access.released)
        val listed = parse(folders.handle(LIST_FOLDER, FolderMessage(id = new, path = ""))).jsonObject
        assertTrue("entries" in listed)
    }

    @Test
    fun aPickThePageNeverHearsOfIsGivenUp() = runTest {
        val folders = folders(testScheduler)
        access.pageLeavesWhilePicking = true
        launch { folders.handle(PICK_FOLDER, FolderMessage()) }.join()
        assertEquals(listOf("tree://photos"), access.released)
        assertTrue(store.values.isEmpty())
    }

    @Test
    fun pathsCannotLeaveTheFolder() {
        assertEquals(emptyList(), folderPath(""))
        assertEquals(listOf("trip", "day 1.jpg"), folderPath("trip/day 1.jpg"))
        listOf("..", "a/../b", "./a", "a//b", "/a", "a/", "a\\b").forEach { path ->
            assertFailsWith<FolderException>(path) { folderPath(path) }
        }
    }
}
