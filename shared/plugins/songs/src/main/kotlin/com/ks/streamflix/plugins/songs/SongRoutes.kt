package com.ks.streamflix.plugins.songs

import com.ks.streamflix.api.PlaylistItems
import com.ks.streamflix.api.PlaylistList
import com.ks.streamflix.api.PlaylistName
import com.ks.streamflix.api.SongAlbumList
import com.ks.streamflix.api.SongArtistList
import com.ks.streamflix.api.SongFolderList
import com.ks.streamflix.api.SongsApi
import com.ks.streamflix.api.User
import com.ks.streamflix.server.http.SessionPrincipal
import com.ks.streamflix.server.plugin.SESSION_AUTH
import io.ktor.http.HttpStatusCode
import io.ktor.server.application.ApplicationCall
import io.ktor.server.auth.authenticate
import io.ktor.server.auth.principal
import io.ktor.server.request.receive
import io.ktor.server.response.respond
import io.ktor.server.routing.Route
import io.ktor.server.routing.delete
import io.ktor.server.routing.get
import io.ktor.server.routing.post
import io.ktor.server.routing.put
import io.ktor.server.routing.route

/** The plugin's API. */
internal fun Route.songRoutes(songs: SongService) {
    fun ApplicationCall.user(): User = principal<SessionPrincipal>()!!.user
    fun ApplicationCall.query(name: String) = request.queryParameters[name]
    fun ApplicationCall.number(name: String, code: String): Long = parameters[name]?.toLongOrNull() ?: throw songs.notFound(code)
    fun ApplicationCall.playlistId() = number("playlist", SongService.PLAYLIST_NOT_FOUND)
    suspend fun ApplicationCall.chosen() = songs.chosen(user(), query("library"))

    authenticate(SESSION_AUTH) {
        route(SongsApi.BASE) {
            get("albums") { call.respond(SongAlbumList(songs.albums(call.user(), call.chosen(), call.query("artist")))) }
            get("albums/{album}") { call.respond(songs.album(call.user(), call.parameters["album"].orEmpty())) }
            get("artists") { call.respond(SongArtistList(songs.artists(call.user(), call.chosen()))) }
            get("songs") {
                call.respond(songs.songs(call.user(), call.chosen(), call.query("artist"), call.query("folder"), call.query("offset"), call.query("limit")))
            }
            get("songs/{item}") { call.respond(songs.song(call.user(), call.number("item", "item.error.notFound"))) }
            get("folders") { call.respond(SongFolderList(songs.folders(call.user(), call.chosen()))) }
            get("playlists") { call.respond(PlaylistList(songs.playlists(call.user()))) }
            post("playlists") { call.respond(HttpStatusCode.Created, songs.create(call.user(), call.receive<PlaylistName>().name)) }
            put("playlists/{playlist}") {
                val id = call.playlistId()
                songs.rename(call.user(), id, call.receive<PlaylistName>().name)
                call.respond(songs.playlist(call.user(), id).playlist)
            }
            delete("playlists/{playlist}") {
                songs.delete(call.user(), call.playlistId())
                call.respond(HttpStatusCode.NoContent)
            }
            get("playlists/{playlist}/songs") { call.respond(songs.playlist(call.user(), call.playlistId())) }
            post("playlists/{playlist}/songs") {
                val id = call.playlistId()
                songs.put(call.user(), id, call.receive<PlaylistItems>().itemIds, replace = false)
                call.respond(songs.playlist(call.user(), id))
            }
            put("playlists/{playlist}/songs") {
                val id = call.playlistId()
                songs.put(call.user(), id, call.receive<PlaylistItems>().itemIds, replace = true)
                call.respond(songs.playlist(call.user(), id))
            }
            delete("playlists/{playlist}/songs/{item}") {
                songs.remove(call.user(), call.playlistId(), call.number("item", "item.error.notFound"))
                call.respond(HttpStatusCode.NoContent)
            }
        }
    }
}
