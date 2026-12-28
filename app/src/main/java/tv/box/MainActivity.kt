package tv.box

import android.app.Activity
import android.app.AlertDialog
import android.graphics.Color
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.widget.*
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import android.text.Editable
import android.text.TextWatcher
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.ui.PlayerView
import java.net.URL

data class Channel(val name: String, val url: String, val agent: String = "", val referrer: String = "")

class MainActivity : Activity() {
    private val base = "https://iptv-org.github.io/iptv/"
    private val bouquets = listOf(
        "Algeria" to "countries/dz.m3u", "Morocco" to "countries/ma.m3u",
        "Tunisia" to "countries/tn.m3u", "Arabic" to "languages/ara.m3u",
        "Middle East + N.Africa" to "regions/mena.m3u",
        "French" to "languages/fra.m3u", "News" to "categories/news.m3u",
        "Kids" to "categories/kids.m3u", "Religious" to "categories/religious.m3u",
        "Music" to "categories/music.m3u")
    private val prefs by lazy { getSharedPreferences("box", MODE_PRIVATE) }
    private val ui = Handler(Looper.getMainLooper())
    private lateinit var player: ExoPlayer
    private lateinit var list: ListView
    private lateinit var side: LinearLayout
    private lateinit var title: TextView
    private lateinit var banner: TextView
    private var channels = listOf<Channel>()
    private var shown = listOf<Int>()
    private lateinit var search: EditText
    private var current = -1
    private var direction = 1
    private var fails = 0
    private var digits = ""
    private var request = 0
    private val hideBanner = Runnable { banner.visibility = View.GONE }
    private val typed = Runnable {
        val n = digits.toIntOrNull(); digits = ""
        if (n != null) play(n - 1)
    }
    private val watchdog = Runnable { skip() }

    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        player = ExoPlayer.Builder(this).build()
        val video = PlayerView(this).apply {
            player = this@MainActivity.player; useController = false
            keepScreenOn = true; isFocusable = false
            setOnClickListener { toggleList() }
        }
        banner = TextView(this).apply {
            setTextColor(Color.WHITE); textSize = 22f; setPadding(32, 20, 32, 20)
            setBackgroundColor(Color.parseColor("#DD080C12")); visibility = View.GONE
        }
        val stage = FrameLayout(this).apply {
            addView(video)
            addView(banner, FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM))
        }
        title = TextView(this).apply { setTextColor(Color.parseColor("#16A34A")); textSize = 18f; setPadding(20, 16, 20, 8) }
        val menu = Button(this).apply { text = "Bouquets"; isFocusable = false; setOnClickListener { chooseBouquet() } }
        list = ListView(this).apply { choiceMode = ListView.CHOICE_MODE_SINGLE }
        list.setOnItemClickListener { _, _, i, _ -> fails = 0; play(shown[i]); list.requestFocus() }
        search = EditText(this).apply { hint = "Search (press S)"; setSingleLine(); setTextColor(Color.WHITE) }
        search.addTextChangedListener(object : TextWatcher {
            override fun afterTextChanged(t: Editable?) = filter()
            override fun beforeTextChanged(t: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun onTextChanged(t: CharSequence?, a: Int, b: Int, c: Int) {}
        })
        side = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; setBackgroundColor(Color.parseColor("#080C12"))
            addView(title); addView(menu); addView(search); addView(list, LinearLayout.LayoutParams(-1, 0, 1f))
        }
        setContentView(LinearLayout(this).apply {
            setBackgroundColor(Color.BLACK)
            addView(side, LinearLayout.LayoutParams(0, -1, 1f))
            addView(stage, LinearLayout.LayoutParams(0, -1, 3f))
        })
        player.addListener(object : Player.Listener {
            override fun onPlaybackStateChanged(s: Int) {
                if (s == Player.STATE_READY) { fails = 0; ui.removeCallbacks(watchdog) }
            }
            override fun onPlayerError(e: PlaybackException) {
                if (e.errorCode == PlaybackException.ERROR_CODE_BEHIND_LIVE_WINDOW) {
                    player.seekToDefaultPosition(); player.prepare()
                } else skip()
            }
        })
        load(prefs.getString("name", "Algeria")!!, prefs.getString("src", base + bouquets[0].second)!!)
    }

    private fun load(name: String, src: String) {
        val id = ++request
        title.text = "$name…"
        Thread {
            val result = runCatching {
                if (src == "fav") parse(prefs.getString("fav", "")!!) else {
                    val c = URL(src).openConnection()
                    c.connectTimeout = 15000; c.readTimeout = 15000
                    parse(c.getInputStream().bufferedReader().use { it.readText() })
                }
            }
            runOnUiThread {
                if (id != request) return@runOnUiThread
                val found = result.getOrNull()
                if (found.isNullOrEmpty()) {
                    title.text = name
                    toast("No channels. Check internet or playlist link.")
                    return@runOnUiThread
                }
                channels = found
                title.text = "$name (${found.size})"
                prefs.edit().putString("name", name).putString("src", src).apply()
                search.setText(""); filter()
                val last = prefs.getString("last", "")
                fails = 0
                play(found.indexOfFirst { it.url == last }.coerceAtLeast(0))
                list.requestFocus()
            }
        }.start()
    }

    private fun parse(text: String): List<Channel> {
        val out = mutableListOf<Channel>()
        var name: String? = null
        var agent = ""
        var referrer = ""
        for (line in text.lines().map { it.trim() }) {
            if (line.startsWith("#EXTINF")) {
                name = line.substringAfterLast(",").replace(Regex("\\s*\\(\\d+[pi]\\)"), "")
                agent = ""; referrer = ""
            } else if (line.startsWith("#EXTVLCOPT:http-user-agent=")) agent = line.substringAfter("=")
            else if (line.startsWith("#EXTVLCOPT:http-referrer=")) referrer = line.substringAfter("=")
            else if (line.startsWith("http")) {
                out.add(Channel(name ?: "Channel", line, agent, referrer))
                name = null; agent = ""; referrer = ""
            }
        }
        return out
    }

    private fun filter() {
        val q = search.text.toString().trim()
        shown = channels.indices.filter { channels[it].name.contains(q, ignoreCase = true) }
        list.adapter = ArrayAdapter(this, android.R.layout.simple_list_item_activated_1,
            shown.map { "${it + 1}  ${channels[it].name}" })
        mark()
    }

    private fun mark() {
        list.clearChoices()
        val row = shown.indexOf(current)
        if (row >= 0) { list.setItemChecked(row, true); list.setSelection(row) }
    }

    private fun play(i: Int) {
        if (channels.isEmpty()) return
        current = Math.floorMod(i, channels.size)
        val ch = channels[current]
        ui.removeCallbacks(watchdog); ui.postDelayed(watchdog, 15000)
        val http = DefaultHttpDataSource.Factory()
            .setAllowCrossProtocolRedirects(true)
            .setUserAgent(ch.agent.ifEmpty { "Mozilla/5.0 (Linux; Android 13) VLC/3.0" })
        if (ch.referrer.isNotEmpty()) http.setDefaultRequestProperties(mapOf("Referer" to ch.referrer))
        player.setMediaSource(DefaultMediaSourceFactory(http).createMediaSource(MediaItem.fromUri(ch.url)))
        player.prepare(); player.play()
        mark()
        prefs.edit().putString("last", ch.url).apply()
        show("${current + 1}  ${ch.name}")
    }

    private fun skip() {
        ui.removeCallbacks(watchdog)
        if (++fails <= 10) play(current + direction)
        else { player.stop(); show("Several dead channels. Pick another one.") }
    }

    private fun zap(d: Int) { direction = d; fails = 0; play(current + d) }

    private fun show(s: String) {
        banner.text = s; banner.visibility = View.VISIBLE
        ui.removeCallbacks(hideBanner); ui.postDelayed(hideBanner, 4000)
    }

    private fun toast(s: String) = Toast.makeText(this, s, Toast.LENGTH_LONG).show()

    private fun toggleList() {
        side.visibility = if (side.visibility == View.VISIBLE) View.GONE else View.VISIBLE
        if (side.visibility == View.VISIBLE) list.requestFocus()
    }

    private fun chooseBouquet() {
        val names = bouquets.map { it.first } + "★ Favorites" + "My playlist (URL)"
        AlertDialog.Builder(this).setTitle("Bouquets").setItems(names.toTypedArray()) { _, i ->
            when {
                i < bouquets.size -> load(bouquets[i].first, base + bouquets[i].second)
                i == bouquets.size -> load("Favorites", "fav")
                else -> askUrl()
            }
        }.show()
    }

    private fun askUrl() {
        val box = EditText(this).apply { hint = "https://…m3u"; setSingleLine() }
        AlertDialog.Builder(this).setTitle("Playlist URL").setView(box)
            .setPositiveButton("Load") { _, _ -> load("My playlist", box.text.toString().trim()) }
            .setNegativeButton("Cancel", null).show()
    }

    private fun toggleFavorite() {
        val ch = channels.getOrNull(current) ?: return
        val favs = parse(prefs.getString("fav", "")!!).toMutableList()
        val added = !favs.removeAll { it.url == ch.url }
        if (added) favs.add(ch)
        prefs.edit().putString("fav", favs.joinToString("\n") { "#EXTINF:-1,${it.name}\n#EXTVLCOPT:http-user-agent=${it.agent}\n#EXTVLCOPT:http-referrer=${it.referrer}\n${it.url}" }).apply()
        show(if (added) "Added to favorites: ${ch.name}" else "Removed: ${ch.name}")
    }

    override fun dispatchKeyEvent(e: KeyEvent): Boolean {
        val k = e.keyCode
        val listOpen = side.visibility == View.VISIBLE
        if (search.hasFocus()) return super.dispatchKeyEvent(e)
        val action: (() -> Unit)? = when {
            k == KeyEvent.KEYCODE_S -> ({ side.visibility = View.VISIBLE; search.requestFocus(); Unit })
            k in KeyEvent.KEYCODE_0..KeyEvent.KEYCODE_9 -> ({
                digits += (k - KeyEvent.KEYCODE_0).toString()
                show(digits); ui.removeCallbacks(typed); ui.postDelayed(typed, 1500)
            })
            k == KeyEvent.KEYCODE_PAGE_UP || k == KeyEvent.KEYCODE_CHANNEL_UP || (!listOpen && k == KeyEvent.KEYCODE_DPAD_UP) -> ({ zap(-1) })
            k == KeyEvent.KEYCODE_PAGE_DOWN || k == KeyEvent.KEYCODE_CHANNEL_DOWN || (!listOpen && k == KeyEvent.KEYCODE_DPAD_DOWN) -> ({ zap(1) })
            k == KeyEvent.KEYCODE_L -> ({ toggleList() })
            k == KeyEvent.KEYCODE_B -> ({ chooseBouquet() })
            k == KeyEvent.KEYCODE_V -> ({ toggleFavorite() })
            k == KeyEvent.KEYCODE_M -> ({ player.volume = if (player.volume > 0f) 0f else 1f })
            k == KeyEvent.KEYCODE_SPACE -> ({ if (player.isPlaying) player.pause() else player.play() })
            else -> null
        }
        if (action == null) return super.dispatchKeyEvent(e)
        if (e.action == KeyEvent.ACTION_DOWN) action()
        return true
    }

    override fun onStop() { super.onStop(); ui.removeCallbacks(watchdog); player.pause() }
    override fun onStart() { super.onStart(); player.play() }
    override fun onDestroy() { ui.removeCallbacksAndMessages(null); player.release(); super.onDestroy() }
}
