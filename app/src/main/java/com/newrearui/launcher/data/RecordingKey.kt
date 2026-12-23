package com.newrearui.launcher.data

/** Recording identity shared by the media producer and the rear lyric consumer. */
object RecordingKey {
    fun of(title: String, artist: String, durationSec: Long): String =
        "${title.length}:$title${artist.length}:$artist:$durationSec"
}
