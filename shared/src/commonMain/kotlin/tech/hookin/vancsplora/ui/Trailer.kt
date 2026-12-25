package tech.hookin.vancsplora.ui

import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import tech.hookin.vancsplora.model.Api

/**
 * Plays a trailer inside the app. YouTube allows that only in its own player, with nothing drawn over it, and when the
 * app says who it is (https://developers.google.com/youtube/terms/required-minimum-functionality). From the moment this
 * is on the page the device talks to Google, so it may only be shown after someone asked for the trailer.
 *
 * [videos] are tried one after the other, because some may not be shown in an app. When none plays, [sorry] stands
 * there with [link] to the first one at YouTube. The sound ends when this leaves the page.
 */
@Composable
internal expect fun Trailer(videos: List<String>, sorry: String, link: String, modifier: Modifier)

internal const val PLAYER = "https://www.youtube-nocookie.com"

internal fun atYouTube(video: String) = "https://www.youtube.com/watch?v=$video"

/** The page around the player in the phone apps. It is part of the app, and [videos] can be nothing but plain keys. */
internal fun trailerPage(videos: List<String>, sorry: String, link: String): String {
    val keys = videos.filter(Api.TRAILER_KEY::matches)
    fun plain(text: String) = text.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")
    return """<!DOCTYPE html>
<html lang="en"><head><meta charset="UTF-8">
<meta name="viewport" content="width=device-width, initial-scale=1">
<meta name="referrer" content="strict-origin-when-cross-origin">
<style>
html, body { margin: 0; height: 100%; overflow: hidden; background: #240403; color: #F1E6CE; font: 17px/1.5 system-ui, sans-serif; }
#player { position: absolute; top: 0; left: 0; width: 100%; height: 100%; border: 0; }
#sorry { display: none; box-sizing: border-box; height: 100%; padding: 1rem; flex-direction: column; justify-content: center; text-align: center; }
a { color: #EADBBE; padding: .7rem; }
</style></head><body>
<div id="player"></div>
<div id="sorry"><span>${plain(sorry)}</span>${keys.firstOrNull()?.let { "<a href=\"${atYouTube(it)}\">${plain(link)}</a>" }.orEmpty()}</div>
<script>
var videos = [${keys.joinToString { "\"$it\"" }}], at = 0, player;
function sorry() {
  if (player && player.destroy) player.destroy();
  document.getElementById("player").style.display = "none";
  document.getElementById("sorry").style.display = "flex";
}
function onYouTubeIframeAPIReady() {
  player = new YT.Player("player", {
    host: "$PLAYER", width: "100%", height: "100%", videoId: videos[0],
    playerVars: { autoplay: 1, playsinline: 1, rel: 0 },
    events: {
      onReady: function (e) { e.target.playVideo(); },
      onError: function () { at++; if (at < videos.length) player.loadVideoById(videos[at]); else sorry(); }
    }
  });
}
</script>
<script src="https://www.youtube.com/iframe_api" onerror="sorry()"></script>
</body></html>"""
}
