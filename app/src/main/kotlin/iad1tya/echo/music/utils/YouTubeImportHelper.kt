package iad1tya.echo.music.utils

import com.echo.innertube.YouTube
import com.echo.innertube.models.PlaylistItem
import com.echo.innertube.models.SongItem
import com.echo.innertube.utils.completed
import iad1tya.echo.music.db.MusicDatabase
import iad1tya.echo.music.db.entities.PlaylistEntity
import iad1tya.echo.music.db.entities.PlaylistSongMap
import iad1tya.echo.music.models.toMediaMetadata
import java.time.LocalDateTime
import kotlinx.coroutines.flow.firstOrNull

object YouTubeImportHelper {
    data class ImportResult(
        val playlistName: String,
        val importedSongs: Int,
    )

    suspend fun getUserPlaylists(): List<PlaylistItem> {
        val page = YouTube.library("FEmusic_liked_playlists").completed().getOrThrow()
        return page.items
            .filterIsInstance<PlaylistItem>()
            .filterNot { it.id == "LM" || it.id == "SE" }
            .distinctBy { it.id }
    }

    suspend fun importPlaylist(
        database: MusicDatabase,
        playlist: PlaylistItem,
    ): ImportResult {
        val page = YouTube.playlist(playlist.id).completed().getOrThrow()
        val songs = page.songs

        val existingPlaylist = database.playlistByBrowseId(playlist.id).firstOrNull()?.playlist
        val playlistEntity =
            existingPlaylist?.copy(
                name = playlist.title,
                browseId = playlist.id,
                thumbnailUrl = playlist.thumbnail,
                isEditable = playlist.isEditable,
                remoteSongCount = extractSongCount(playlist.songCountText) ?: songs.size,
                playEndpointParams = playlist.playEndpoint?.params,
                shuffleEndpointParams = playlist.shuffleEndpoint?.params,
                radioEndpointParams = playlist.radioEndpoint?.params,
                bookmarkedAt = existingPlaylist.bookmarkedAt ?: LocalDateTime.now(),
                lastUpdateTime = LocalDateTime.now(),
            ) ?: PlaylistEntity(
                name = playlist.title,
                browseId = playlist.id,
                thumbnailUrl = playlist.thumbnail,
                isEditable = playlist.isEditable,
                bookmarkedAt = LocalDateTime.now(),
                remoteSongCount = extractSongCount(playlist.songCountText) ?: songs.size,
                playEndpointParams = playlist.playEndpoint?.params,
                shuffleEndpointParams = playlist.shuffleEndpoint?.params,
                radioEndpointParams = playlist.radioEndpoint?.params,
            )

        if (existingPlaylist == null) {
            database.insert(playlistEntity)
        } else {
            database.update(playlistEntity)
        }

        database.clearPlaylist(playlistEntity.id)
        songs.forEachIndexed { index, song ->
            database.upsertSong(song)
            database.insert(
                PlaylistSongMap(
                    playlistId = playlistEntity.id,
                    songId = song.id,
                    position = index,
                    setVideoId = song.setVideoId,
                )
            )
        }

        return ImportResult(playlistEntity.name, songs.size)
    }

    private fun extractSongCount(songCountText: String?): Int? =
        songCountText?.let { Regex("""\d+""").find(it)?.value?.toIntOrNull() }

    private fun MusicDatabase.upsertSong(song: SongItem) {
        val metadata = song.toMediaMetadata()
        val existingSong = getSongByIdBlocking(metadata.id)
        if (existingSong == null) {
            insert(metadata)
        } else {
            update(existingSong, metadata)
        }
    }
}
