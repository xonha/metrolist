package com.metrolist.shared.api

import com.metrolist.innertubex.models.response.BrowseResponse
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

internal data class DeviceConnectAccountPlaylist(
    val title: String,
    val description: String,
)

/** Owner-only edit header, as recorded by ytmusicapi's 2024_03_get_playlist fixture. */
internal fun parseDeviceConnectAccountPlaylist(
    response: BrowseResponse,
    playlistId: String,
): DeviceConnectAccountPlaylist {
    val direct = response.header?.musicEditablePlaylistDetailHeaderRenderer
    // The same edit header is also recorded in the two-column playlist's first section.
    val column = response.contents?.twoColumnBrowseResultsRenderer
    val tab = (column?.get("tabs") as? JsonArray)?.firstOrNull().obj("tabRenderer")
    val section = tab.obj("content").obj("sectionListRenderer")
    val nested = (section?.get("contents") as? JsonArray)?.firstOrNull().obj("musicEditablePlaylistDetailHeaderRenderer")
    val edit = (direct ?: nested).obj("editHeader").obj("musicPlaylistEditHeaderRenderer")
    check(edit != null) { "Account playlist ownership cannot be verified" }
    check(edit["privacy"].text() == "PRIVATE") { "Account playlist is not private" }
    check(edit["playlistId"].text() == playlistId.removePrefix("VL")) { "Account playlist ID mismatch" }
    return DeviceConnectAccountPlaylist(
        title = edit["title"].runsText(),
        description = edit["description"]?.runsText().orEmpty(),
    )
}

private fun JsonElement?.obj(key: String): JsonObject? = (this as? JsonObject)?.get(key) as? JsonObject

private fun JsonElement?.text(): String? = (this as? JsonPrimitive)?.takeIf { it.isString }?.contentOrNull

private fun JsonElement?.runsText(): String {
    val runs = (this as? JsonObject)?.get("runs") as? JsonArray
    check(runs != null) { "Account playlist metadata is missing" }
    return runs.joinToString("") { run ->
        checkNotNull((run as? JsonObject)?.get("text").text()) { "Account playlist metadata is invalid" }
    }
}
