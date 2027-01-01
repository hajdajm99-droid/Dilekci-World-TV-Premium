package com.dilekci.worldtv

import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.os.Bundle
import android.view.*
import android.widget.*
import androidx.media3.common.*
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.upstream.DefaultBandwidthMeter
import androidx.media3.ui.PlayerView
import com.dilekci.worldtv.databinding.ActivityMainBinding
import org.json.*
import java.net.URL
import java.text.Collator
import java.util.Locale
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.RequestBody.Companion.toRequestBody

class MainActivity : Activity() {
    // FINAL 159: AI workflows disabled; retain stored settings and backup compatibility.
    private val aiEnabled = false
    private lateinit var binding: ActivityMainBinding
    private var homeVisible = false
    private var homeGrid: GridView? = null
    private var homeMenuOpen = false
    private fun menuView(): View = binding.root.getChildAt(0)
    // Touch-only presentation; Android TV and devices without a touchscreen
    // keep the original layout and DPAD behavior.
    private val touchDevice:Boolean by lazy {
        packageManager.hasSystemFeature("android.hardware.touchscreen") &&
            (resources.configuration.uiMode and android.content.res.Configuration.UI_MODE_TYPE_MASK) !=
                android.content.res.Configuration.UI_MODE_TYPE_TELEVISION
    }
    private fun compactTouch()=touchDevice && resources.configuration.screenWidthDp in 1..719
    // Only TV navigation uses the bounded background snapshot.
    private val tvNavigation:Boolean by lazy {
        (resources.configuration.uiMode and android.content.res.Configuration.UI_MODE_TYPE_MASK) ==
            android.content.res.Configuration.UI_MODE_TYPE_TELEVISION ||
            (!touchDevice && packageManager.hasSystemFeature("android.software.leanback"))
    }

    private fun configureTouchNavigation() {
        if(!touchDevice) return
        binding.primaryAction.apply {
            text="☰ Bölümler"
            minHeight=dp(48)
            visibility=View.VISIBLE
            setOnClickListener { showTouchSections() }
        }
    }

    private fun showTouchSections() {
        val options=listOf("🏠 Ana Ekran")+categories
        AlertDialog.Builder(this).setTitle("Bölümler")
            .setItems(options.toTypedArray()) { _,i ->
                if(i==0) showHome() else select(categories[i-1])
            }.setNegativeButton("Kapat",null).show()
    }

    private fun adjustTouchColumns(row:LinearLayout) {
        if(!touchDevice || homeVisible || row.childCount!=2) return
        val compact=compactTouch()
        row.orientation=if(compact) LinearLayout.VERTICAL else LinearLayout.HORIZONTAL
        for(i in 0..1) {
            val weight=if(i==0) 1f else 1.5f
            row.getChildAt(i).layoutParams=if(compact)
                LinearLayout.LayoutParams(-1,0,weight)
            else LinearLayout.LayoutParams(0,-1,weight)
        }
    }

    override fun onConfigurationChanged(newConfig:android.content.res.Configuration) {
        super.onConfigurationChanged(newConfig)
        if(!touchDevice || !::binding.isInitialized) return
        if(!homeVisible) menuView().visibility=if(compactTouch()) View.GONE else View.VISIBLE
        content?.let { adjustTouchColumns(it) }
    }
    private fun showHome() {
        closeVideo()
        category=cinema; movieGroup=null; trialQuery=""
        homeVisible=true; homeMenuOpen=false
        menuView().visibility=View.GONE
        binding.sectionTitle.visibility=View.GONE
        binding.contentTitle.visibility=View.GONE
        binding.contentDescription.visibility=View.GONE
        render()
    }
    private fun leaveHome() {
        homeVisible=false; homeMenuOpen=false; homeGrid=null
        menuView().visibility=if(compactTouch()) View.GONE else View.VISIBLE
        binding.sectionTitle.visibility=View.VISIBLE
        binding.contentTitle.visibility=View.VISIBLE
        binding.contentDescription.visibility=View.VISIBLE
    }
    private fun toggleHomeMenu(open:Boolean) {
        homeMenuOpen=open
        menuView().visibility=if(open) View.VISIBLE else View.GONE
        if(open) binding.sectionContainer.getChildAt(0)?.requestFocus()
        else homeGrid?.requestFocus() ?: content?.requestFocus()
    }
    private var movieGroup: String? = null
    private val posterCache = object:android.util.LruCache<String,android.graphics.Bitmap>(12*1024*1024) {
        override fun sizeOf(key:String,value:android.graphics.Bitmap):Int = value.allocationByteCount
    }
    private val posterPool = java.util.concurrent.ThreadPoolExecutor(2,2,0L,java.util.concurrent.TimeUnit.MILLISECONDS,java.util.concurrent.ArrayBlockingQueue<Runnable>(32),java.util.concurrent.ThreadPoolExecutor.DiscardPolicy())
    private val cinema = "🎬 Sinema"
    private val series = "📺 Diziler"
    private val docs = "🌿 Belgeseller"
    private val sports = "⚽ Spor"
    private var sportGroup: String? = null
    private val turkey = "🇹🇷 Türkiye"
    private var turkeyGroup: String? = null
    private val news = "📰 Haber"
    private var newsGroup: String? = null
    private val favorites = "⭐ Favoriler"
    private var favoriteGroup: String? = null
    private fun playbackCategory() = if(category==favorites) playing.getOrNull(current)?.group ?: favorites else category
    private fun playbackVod() = when(playbackCategory()) { cinema,series,docs -> true; else -> false }
    private fun isVod() = category==cinema || category==series || category==docs
    private fun vodBucket() = when(category) { series->"saved_series"; docs->"saved_docs"; else->"saved_movies" }
    private fun vodName() = when(category) { series->"Dizi"; docs->"Belgesel"; else->"Film" }
    private fun vodAll() = when(category) { series->"Tüm Diziler"; docs->"Tüm Belgeseller"; else->"Tüm Filmler" }
    private val moviePrefs get() = getSharedPreferences(when(playbackCategory()) { series->"series_resume_v1"; docs->"docs_resume_v1"; else->"movie_resume_v1" },MODE_PRIVATE)
    private val world = "🌍 Dünya TV"
    private val trial = "🧪 Dünya TV Deneme"
    private val iptv = "📡 IPTV"
    private val settings = "⚙️ Ayarlar"
    private val permanentBuckets = linkedMapOf("🇹🇷 Türkiye" to "saved_tr", "🎬 Sinema" to "saved_movies", "📺 Diziler" to "saved_series", "🌿 Belgeseller" to "saved_docs", sports to "saved_sports", news to "saved_news", iptv to "saved_iptv", favorites to "saved_favorites")
    private val permanentIptvId = "sqlite-permanent-iptv"
    private fun isPermanentIptv() = source==Source.FILE && selectedFile==permanentIptvId
    private var group = "Tüm Kanallar"
    private var replacement: String? = null
    private val categories = listOf("🇹🇷 Türkiye", world, "🎬 Sinema", "📺 Diziler", "🌿 Belgeseller", "⚽ Spor", "📰 Haber", "⭐ Favoriler", trial, "🧪 IPTV Deneme", iptv, settings)
    private data class Channel(val name:String,val url:String,val country:String,val hls:Boolean=false,val group:String="Genel")
    private enum class Source(val key:String,val title:String) {
        XTREAM("xtream_channels","Xtream Codes"), URL("url_channels","M3U URL"), FILE("file_channels","M3U Dosyası"), LEGACY("channels","Eski IPTV Kayıtları")
    }
    private val lists = Source.values().associateWith { mutableListOf<Channel>() }
    private data class FileList(val id:String,val name:String,val channels:List<Channel>)
    private val files = mutableListOf<FileList>()
    private data class Connection(val id:String,val name:String,val source:Source,val channels:List<Channel>)
    private val connections=mutableListOf<Connection>()
    private var selectedConnection:String?=null
    private var connectionsReadable=true
    private var selectedFile:String? = null
    private var filesReadable = true
    private var source = Source.FILE
    private var category = world
    private var country = "DE"
    private var current = 0
    private var player:ExoPlayer? = null
    private var activePlayerView:PlayerView? = null
    private var screen:FrameLayout? = null
    private var panel:LinearLayout? = null
    private var content:LinearLayout? = null
    private var right:LinearLayout? = null
    private var playing = emptyList<Channel>()
    private var confirmed = false
    private var busy = false
    private var trialBusy = false
    private var trialRefreshed = false
    private val retryHandler = android.os.Handler(android.os.Looper.getMainLooper())
    private var retryCount = 0
    // Playback-only quality preference. Never changes channel records or access rules.
    private val qualityHandler = android.os.Handler(android.os.Looper.getMainLooper())
    private var qualityMeter:DefaultBandwidthMeter? = null
    private var qualitySession:SmartQualitySession? = null
    private var qualityMessage = "Otomatik kalite"
    private class SmartQualitySession(
        val player:ExoPlayer,
        val meter:DefaultBandwidthMeter,
        val item:MediaItem,
        val base:TrackSelectionParameters
    ) {
        val createdAt=android.os.SystemClock.elapsedRealtime()
        var firstFrame=false
        var stableSince=0L
        var attemptStarted=0L
        var bufferingSince=0L
        var lastWeakSamples=0
        var minimumBitrate=0L
        var attempted=false
        var active=false
        var group:TrackGroup?=null
    }
    // Local, read-only playback diagnostics (not a quality test or channel record).
    private val diagnosisHandler=android.os.Handler(android.os.Looper.getMainLooper())
    private var diagnosis:PlaybackDiagnosis?=null
    private class PlaybackDiagnosis(val player:ExoPlayer,val item:MediaItem) {
        val startedAt=android.os.SystemClock.elapsedRealtime()
        var attemptReadyAt=0L
        var attemptFrameAt=0L
        var firstReadyAt=0L
        var firstFrameAt=0L
        var bufferSince=0L
        var bufferTotal=0L
        var bufferLongest=0L
        var bufferCount=0
        var width=0
        var height=0
        var resolutionChanges=0
        var lastPosition=-1L
        var lastProgressAt=0L
        var positionSuspected=false
        var positionSuspicions=0
        var retries=0
        var errors=0
        var lastError=""
        var lastErrorStage=""
        var setupFailed=false
    }
    private val tr = Locale("tr","TR")
    private val codes = Locale.getISOCountries().toSet()
    private val saved = mutableListOf<Channel>()
    private val trials = mutableListOf<Channel>()
    private val channels = mutableListOf(
        Channel("DW English","https://dwamdstream102.akamaized.net/hls/live/2015525/dwstream102/index.m3u8","DE"),
        Channel("France 24 English","https://live.france24.com/hls/live/2037218/F24_EN_HI_HLS/master_2300.m3u8","FR"),
        Channel("Sky News","https://linear901-oo-hls0-prd-gtm.delivery.skycdp.com/17501/sde-fast-skynews/master.m3u8","GB"),
        Channel("CBS News 24/7","https://cbsn-us.cbsnstream.cbsnews.com/out/v1/55a8648e8f134e82a470f83d562deeca/master.m3u8","US"),
        Channel("Savoir Média","https://hls.savoir.media/live/stream.m3u8","CA"),
        Channel("ABC News Australia","https://abc-news-dmd-streams-1.akamaized.net/out/v1/abc83881886746b0802dc3e7ca2bc792/index.m3u8","AU"),
        Channel("NHK WORLD-JAPAN","https://media-tyo.hls.nhkworld.jp/hls/w/live/master.m3u8","JP"),
        Channel("Arirang TV","https://amdlive-ch01-ctnd-com.akamaized.net/arirang_1ch/smil:arirang_1ch.smil/playlist.m3u8","KR"),
        Channel("Canal Once","https://vivo.canaloncelive.tv/securepkgr3/oncemexico/playlist.m3u8","MX"),
        Channel("TVR International","https://tvr-international.lg.mncdn.com/tvrinternational/smil:tvrinternational.smil/playlist.m3u8","RO"),
        Channel("SKAI TV","https://skai-live-back.siliconweb.com/media/cambria4/index.m3u8","GR"),
        Channel("oe24 TV","https://oe24.mdn.ors.at/live/eds/oe24tv_hd/hls_nodrm/oe24tv_hd-nodrm.m3u8","AT"),
        Channel("W24","https://ms01.w24.at/W24/smil:liveevent.smil/playlist.m3u8","AT"),
        Channel("Tirol TV","https://streaming14.huberwebmedia.at/LiveApp/streams/livestream.m3u8","AT")
    )
    private val iptvTrial = "🧪 IPTV Deneme"
    private var importedIptvCount = 0
    private var trialQuery = ""
    private var trialCountry = "ALL"
    private var iptvTrialCountry = "ALL"
    // Unknown country codes are grouped visually without altering stored metadata.
    private fun iptvTrialCountryFilter(query:String):String? =
        iptvTrialCountry.takeIf { query.isBlank() && it!="ALL" }
    private fun worldTrialCount(signal:android.os.CancellationSignal?=null): Int = db.rawQuery("SELECT (SELECT count(*) FROM ch WHERE bucket=?)+(SELECT count(*) FROM ch AS c WHERE c.bucket='cache' AND NOT EXISTS (SELECT 1 FROM ch AS w WHERE w.bucket='world' AND w.url=c.url))",arrayOf("world"),signal).use { it.moveToFirst(); it.getInt(0) }
    private fun searchTrial() {
        val e=input(if(isVod()) "${vodName()} adı" else "Kanal adı"); e.setText(trialQuery)
        AlertDialog.Builder(this).setTitle(if(isVod()) "${vodName()} ara" else "Kanal ara").setView(e).setPositiveButton("Ara") { _,_ -> trialQuery=e.text.toString().trim(); renderRight() }.setNegativeButton("İptal",null).show()
    }
    private fun clearTrial(isWorld:Boolean) {
        if(busy) { toast("Liste yükleniyor"); return }
        val key=if(isWorld) "world" else "iptv"
        AlertDialog.Builder(this).setMessage("Yüklenen deneme kanalları silinsin mi? Kalıcı kanallar korunur.").setPositiveButton("Evet") { _,_ ->
            if(clearDb(key)) { refreshDb(); render() }
        }.setNegativeButton("Hayır",null).show()
    }
    private val allowed = mapOf(
        "TR" to "TRT Haber|TRT World|TRT Belgesel|TRT EBA TV", "DE" to "DW English|DW Deutsch|DW Español|tagesschau24", "FR" to "France 24 English|France 24 French|France 24 Arabic|France 24 Spanish|Franceinfo", "GB" to "Sky News|BBC News", "US" to "CBS News|CBS News 24/7|ABC News Live|NBC News NOW|NASA TV|NASA+|PBS NewsHour", "CA" to "Savoir Média|CBC News|CBC News Explore", "AU" to "ABC News|ABC News Australia", "JP" to "NHK WORLD-JAPAN|NHK World Japan", "KR" to "Arirang TV|Arirang World|KBS World", "AT" to "oe24 TV|W24|Tirol TV", "CH" to "SRF info", "IT" to "Rai News 24", "ES" to "Canal 24 Horas|24h", "PT" to "RTP Notícias|RTP Internacional", "MX" to "Canal Once|Canal 22", "RO" to "TVR International|TVR Info", "GR" to "ERT News|ERT World", "IN" to "DD News|DD India", "SG" to "CNA|Channel NewsAsia", "NZ" to "RNZ", "BR" to "TV Brasil|TV Cultura", "AR" to "Canal Encuentro", "CL" to "24 Horas", "FI" to "Yle TV1", "NO" to "NRK1", "SE" to "SVT24", "NL" to "NPO Nieuws", "BE" to "VRT NWS", "ZA" to "SABC News", "KE" to "KBC Channel 1", "ID" to "TVRI World", "TH" to "Thai PBS", "MY" to "Bernama TV"
    )
    private fun dp(n:Int) = (n*resources.displayMetrics.density).toInt()
    private fun toast(s:String) = Toast.makeText(this,s,Toast.LENGTH_SHORT).show()
    private fun countryName(c:String) = when(c) { "ZZ"->"Ülkesi Belirtilmemiş"; "US"->"ABD"; "GB"->"İngiltere"; "KR"->"Güney Kore"; else->Locale("",c).getDisplayCountry(tr) }
    private fun flag(c:String) = if(c !in codes) "🌍" else c.map { String(Character.toChars(0x1F1E6+it.code-'A'.code)) }.joinToString("")
    private fun same(a:Channel,b:Channel) = a.url==b.url || (a.country==b.country && a.name.equals(b.name,true))
    private fun read(pref:String,key:String,defaultCountry:String):List<Channel> {
        val result=mutableListOf<Channel>()
        try {
            val a=JSONArray(getSharedPreferences(pref,MODE_PRIVATE).getString(key,"[]") ?: "[]")
            for(i in 0 until a.length()) { val o=a.getJSONObject(i); result.add(Channel(o.getString("name"),o.getString("url"),o.optString("country",defaultCountry),o.optBoolean("hls",false),o.optString("group","Genel"))) }
        } catch(e:Exception) { toast("Kayıt okunamadı") }
        return result
    }
    private fun write(pref:String,key:String,items:List<Channel>):Boolean {
        val a=JSONArray(); items.forEach { a.put(JSONObject().put("name",it.name).put("url",it.url).put("country",it.country).put("hls",it.hls).put("group",it.group)) }
        return getSharedPreferences(pref,MODE_PRIVATE).edit().putString(key,a.toString()).commit()
    }
    override fun onCreate(state:Bundle?) {
        super.onCreate(state); binding=ActivityMainBinding.inflate(layoutInflater); setContentView(binding.root)
        read("world_tv_saved","channels","").filter { it.country in codes && it.url.startsWith("https://") }.forEach { c -> if(channels.none { same(it,c) }) { channels.add(c); saved.add(c) } }
        initMoviePosters()
        db.execSQL("CREATE INDEX IF NOT EXISTS ch_bucket_id_v4 ON ch(bucket,id)")
        db.execSQL("CREATE INDEX IF NOT EXISTS ch_bucket_country_v5 ON ch(bucket,country)")
        db.execSQL("CREATE INDEX IF NOT EXISTS ch_bucket_group_v5 ON ch(bucket,grp)")
        db.execSQL("CREATE TABLE IF NOT EXISTS iptv_named(bucket TEXT PRIMARY KEY, title TEXT NOT NULL)")
        db.execSQL("CREATE TABLE IF NOT EXISTS category_order(channel_id INTEGER PRIMARY KEY, rank INTEGER NOT NULL)")
        db.execSQL("CREATE TRIGGER IF NOT EXISTS category_order_cleanup AFTER DELETE ON ch BEGIN DELETE FROM category_order WHERE channel_id=OLD.id; END")
        db.execSQL("CREATE TABLE IF NOT EXISTS iptv_order(channel_id INTEGER PRIMARY KEY, rank INTEGER NOT NULL)")
        db.execSQL("CREATE TRIGGER IF NOT EXISTS iptv_order_cleanup AFTER DELETE ON ch WHEN OLD.bucket='iptv' BEGIN DELETE FROM iptv_order WHERE channel_id=OLD.id; END")
        loadWorldManagement()
        Source.values().filter { it!=Source.LEGACY }.forEach { lists.getValue(it).addAll(read("iptv_saved",it.key,"IPTV")) }
        loadConnections()
        migrateDb("world", "ZZ")
        trials.addAll(read("world_trial_cache","channels","ZZ"))
        // Avoid rewriting an unchanged cache on every cold start.
        if(!cacheMatches(trials)) syncCache()
        migrateDb("iptv", "IPTV"); refreshDb()
        loadFiles()
        source=connections.firstOrNull()?.source ?: Source.FILE
        restoreIptvSelection()
        binding.sectionContainer.removeAllViews(); binding.primaryAction.visibility=View.GONE; binding.secondaryAction.visibility=View.GONE
        categories.forEach { c -> binding.sectionContainer.addView(item(c,17f) { select(c) }) }
        binding.sectionContainer.addView(item("🏠 Ana Ekran",17f) { showHome() },0)
        configureTouchNavigation()
        showHome()
        binding.root.background=GlobeArt(false)
        if(portableRestoreState.getBoolean("pending",false)) portableInterruptedWarning()
        else if(state==null) showStartup()
    }
    private fun text(s:String)=TextView(this).apply { text=s; textSize=19f; setTextColor(-1); setPadding(dp(8),dp(8),dp(8),dp(8)) }
    private fun item(s:String,size:Float=19f,action:()->Unit)=text(s).apply { textSize=size; isFocusable=true; isClickable=true; setBackgroundResource(R.drawable.nav_item_background); setOnClickListener { action() } }
    private fun select(c:String) { leaveHome(); closeVideo(); category=c; trialQuery=""; movieGroup=null; sportGroup=null; newsGroup=null; favoriteGroup=null; turkeyGroup=null; if(c==trial) trialCountry="ALL"; if(c==iptvTrial) iptvTrialCountry="ALL"; render(c==iptv && source==Source.FILE && selectedFile==null); if(c==trial && !trialRefreshed && !busy) loadTrials() }
    private data class SectionMeta(val count:Int=0,val groups:List<String> = emptyList(),val title:String?=null,val defaultIptv:Boolean=false,val countryLabels:Map<String,String> = emptyMap())
    private val sectionWorker=java.util.concurrent.ThreadPoolExecutor(1,1,0L,java.util.concurrent.TimeUnit.MILLISECONDS,java.util.concurrent.ArrayBlockingQueue<Runnable>(1),java.util.concurrent.ThreadPoolExecutor.DiscardOldestPolicy())
    private var sectionRequest=0L
    private var sectionSignal:android.os.CancellationSignal?=null
    private var listSignal:android.os.CancellationSignal?=null
    private fun cancelSectionQueries() {
        sectionSignal?.cancel(); sectionSignal=null
        listSignal?.cancel(); listSignal=null
    }
    private fun render(defaultIptvOnEntry:Boolean=false) {
        val generation=++sectionRequest
        cancelSectionQueries()
        sectionWorker.queue.clear()
        listRequest++; listWorker.queue.clear(); trialPrefetchWorker.queue.clear()
        posterPool.queue.clear()
        content?.let { (it.parent as? LinearLayout)?.removeView(it) }; content=null; right=null
        binding.sectionTitle.text=category; binding.contentTitle.text=category
        if(category!=world && category!=trial && category!=iptv && category!=iptvTrial && category!=settings && category !in permanentBuckets) { binding.contentDescription.text="Bu kategoriye henüz yayın eklenmedi."; return }
        val row=LinearLayout(this).apply { orientation=LinearLayout.HORIZONTAL; setPadding(0,dp(16),0,0) }
        (binding.contentDescription.parent as LinearLayout).addView(row,LinearLayout.LayoutParams(-1,0,1f)); content=row
        if(homeVisible) {
            homeGrid=null
            val full=LinearLayout(this).apply { orientation=LinearLayout.VERTICAL; isFocusableInTouchMode=true }
            row.addView(full,LinearLayout.LayoutParams(-1,-1)); right=full
            renderMovies(full)
            homeGrid?.requestFocus() ?: full.requestFocus()
            return
        }
        if(category==settings) { renderSettings(row); return }
        val left=SectionMenu(); val r=LinearLayout(this).apply { orientation=LinearLayout.VERTICAL }
        row.addView(left,LinearLayout.LayoutParams(0,-1,1f))
        row.addView(r,LinearLayout.LayoutParams(0,-1,1.5f)); right=r
        adjustTouchColumns(row)
        left.action("📁 Yönetim",17f) { openManagementFolder() }
        left.action(if(isVod()) "🔍 ${vodName()} ara" else if(category==favorites) "🔍 Favori ara" else "🔍 Kanal ara",16f) { searchTrial() }
        val countryTarget=category
        if(supportsCountryReview(countryTarget)) {
            left.action("🌍 Ülke Bulma (Otomatik / Onaylı)",16f) { confirmAutoCountry(countryTarget) }
        }
        left.refresh()
        val section=category
        val loading=text("Bölüm hazırlanıyor…")
        binding.contentDescription.text="Bölüm hazırlanıyor…"
        r.addView(loading)
        val iptvBucket=if(section==iptv) namedBucket() ?: if(isPermanentIptv()) "saved_iptv" else null else null
        val iptvTitle=if(section!=iptv) null else if(isPermanentIptv()) "Kaydedilen IPTV Kanalları" else if(source==Source.FILE) files.firstOrNull { it.id==selectedFile }?.name ?: "IPTV" else connections.firstOrNull { it.id==selectedConnection }?.name ?: source.title
        val localIptv=if(section==iptv && iptvBucket==null) allIptv() else emptyList()
        val worldSnapshot=if(section==world) channels.toList() else emptyList<Channel>()
        val bucket=if(isVod()) vodBucket() else permanentBuckets[section]
        val namedId=if(section==iptv) namedBucket() else null
        val defaultIptv=defaultIptvOnEntry && section==iptv && source==Source.FILE && selectedFile==null
        if(section==iptv) rememberIptvSelection()
        val signal=android.os.CancellationSignal(); sectionSignal=signal
        sectionWorker.execute {
            // Give the UI thread priority while the TV menu metadata is prepared.
            runCatching { android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_DEFAULT + 1) }
            val result=runCatching {
                signal.throwIfCanceled()
                val collator=Collator.getInstance(tr)
                fun groupsOf(b:String):List<String> = db.rawQuery("SELECT DISTINCT ${savedGroupExpression(b)} FROM ch WHERE bucket=?",arrayOf(b),signal).use { c ->
                    mutableListOf<String>().apply { while(c.moveToNext()) add(c.getString(0)) }.sortedWith(collator)
                }
                fun countryOrder(values:List<String>)=values.map { it to countryName(it) }.sortedWith { a,b -> collator.compare(a.second,b.second) }.map { it.first }
                when(section) {
                    iptv -> if(iptvBucket!=null) {
                        val title=if(namedId!=null) db.rawQuery("SELECT title FROM iptv_named WHERE bucket=?",arrayOf(namedId),signal).use { if(it.moveToFirst()) it.getString(0) else null } else null
                        SectionMeta(bucketCount(iptvBucket,signal),listOf("Tüm Kanallar"),title ?: iptvTitle)
                    } else {
                        val count=if(defaultIptv) bucketCount("saved_iptv",signal) else 0
                        if(count>0) SectionMeta(count,listOf("Tüm Kanallar"),"Kaydedilen IPTV Kanalları",true)
                        else SectionMeta(localIptv.size,listOf("Tüm Kanallar")+localIptv.asSequence().map { it.group }.distinct().filter { it!="Tüm Kanallar" }.sorted().toList(),iptvTitle)
                    }
                    world -> SectionMeta(worldSnapshot.size,countryOrder(worldSnapshot.map { it.country }.distinct()))
                    trial -> { val cs=countryOrder(dbCountries(signal)); SectionMeta(worldTrialCount(signal),cs,countryLabels=cs.associateWith { "${flag(it)} ${countryName(it)}" }) }
                    iptvTrial -> {
                        val counts=linkedMapOf<String,Int>()
                        db.rawQuery("SELECT country,count(*) FROM ch WHERE bucket=? GROUP BY country",arrayOf("iptv"),signal).use { c ->
                            while(c.moveToNext()) {
                                signal.throwIfCanceled()
                                val code=c.getString(0).let { if(it in codes) it else "ZZ" }
                                counts[code]=(counts[code] ?: 0)+c.getInt(1)
                            }
                        }
                        val countries=countryOrder(counts.keys.filter { it!="ZZ" })+
                            (if("ZZ" in counts) listOf("ZZ") else emptyList())
                        SectionMeta(counts.values.sum(),countries,countryLabels=countries.associateWith {
                            "${flag(it)} ${countryName(it)} (${counts[it] ?: 0})"
                        })
                    }
                    favorites,sports,turkey,news -> SectionMeta(bucketCount(bucket!!,signal),groupsOf(bucket!!))
                    else -> SectionMeta(if(bucket!=null) bucketCount(bucket,signal) else 0)
                }
            }
            runOnUiThread {
                if(!isDestroyed && !isFinishing && !signal.isCanceled && sectionRequest==generation && right===r && category==section) {
                    r.removeView(loading)
                    val meta=result.getOrNull()
                    if(meta==null) { binding.contentDescription.text="Bölüm okunamadı. Tekrar seçin."; return@runOnUiThread }
                    if(meta.defaultIptv && source==Source.FILE && selectedFile==null) {
                        selectedFile=permanentIptvId; group="Tüm Kanallar"; rememberIptvSelection()
                    }
                    renderSectionMeta(left,meta)
                    if(screen==null) renderRight()
                }
            }
        }
    }
    private data class MenuRow(val label:()->String,val size:Float,val action:(()->Unit)?)
    private inner class SectionMenu:ListView(this@MainActivity) {
        private val rows=ArrayList<MenuRow>()
        private val menuAdapter=object:BaseAdapter() {
            override fun getCount()=rows.size
            override fun getItem(position:Int)=rows[position]
            override fun getItemId(position:Int)=position.toLong()
            override fun hasStableIds()=true
            override fun areAllItemsEnabled()=false
            override fun isEnabled(position:Int)=rows[position].action!=null
            override fun getViewTypeCount()=2
            override fun getItemViewType(position:Int)=if(isEnabled(position)) 0 else 1
            override fun getView(position:Int,convertView:View?,parent:ViewGroup?):View {
                val row=rows[position]
                val v=convertView as? TextView ?: this@MainActivity.text("").apply {
                    isFocusable=false; isClickable=false
                    layoutParams=AbsListView.LayoutParams(-1,-2)
                    if(row.action!=null) setBackgroundResource(R.drawable.nav_item_background)
                }
                v.text=row.label(); v.textSize=row.size
                return v
            }
        }
        init {
            divider=null; dividerHeight=0
            setSelector(android.R.color.transparent)
            isFocusable=true
            setItemsCanFocus(false)
            adapter=menuAdapter
            setOnItemClickListener { _,_,position,_ -> rows.getOrNull(position)?.action?.invoke() }
        }
        fun action(label:String,size:Float=19f,action:()->Unit) { rows.add(MenuRow({label},size,action)) }
        fun heading(label:String) { rows.add(MenuRow({label},19f,null)) }
        fun entries(values:List<String>,size:Float=19f,label:(String)->String={it},action:(String)->Unit) {
            values.forEach { value -> rows.add(MenuRow({label(value)},size,{action(value)})) }
        }
        fun refresh() { menuAdapter.notifyDataSetChanged() }
    }
    private fun renderSectionMeta(left:SectionMenu,meta:SectionMeta) {
        if(category==iptvTrial) {
            binding.contentDescription.text="${meta.count} kanal • ${meta.groups.count { it!="ZZ" }} ülke • Kaydetmek için OK uzun basın"
            if(aiEnabled) {
                left.action("🤖 AI • Canlı TV M3U ara",16f) { aiCommandMenu(false) }
                left.action("AI • Sinema ve dizi M3U ara",16f) { aiCommandMenu(true) }
                left.action("AI • Katalog / kayıt inceleme",16f) { aiMetadataMenu157() }
                left.action("AI • Onaylı M3U aktarımı",16f) { aiApprovedTransferMenu147() }
                left.action("AI arama sonucu",16f) { aiShowResult() }
            }
            left.action("JSON YÜKLE / KAYDET",16f) { showJsonInboxMenu() }
            if(aiEnabled) {
                left.action("PocketPal AI bağlantısı",16f) { aiSettings() }
                left.action("PocketPal bağlantı testi",16f) { pocketConnectionTest() }
                left.action("AI arama kaynakları",16f) { aiSourceMenu() }
                left.action("Çoklu katalog ve ülke şablonları",16f) { aiCatalogMenu() }
                left.action("Web kaynak keşfi",16f) { aiWebSettings() }
            } else {
                // Existing official live player is independent of AI and Scanner.
                left.action("📺 Resmî canlı yayınlar (EBS / EBS+)",16f) { showOfficialLiveMenu() }
            }
            left.action("Tüm Kanallar",16f) { iptvTrialCountry="ALL"; trialQuery=""; renderRight() }
            left.heading("ÜLKELER")
            if(iptvTrialCountry!="ALL" && iptvTrialCountry !in meta.groups) iptvTrialCountry="ALL"
            left.entries(meta.groups,label={ c -> meta.countryLabels[c] ?: countryName(c) }) { c ->
                iptvTrialCountry=c; trialQuery=""; renderRight()
            }

        } else if(category==iptv) {
            binding.contentTitle.text=meta.title ?: "IPTV"
            binding.contentDescription.text="${meta.count} kanal"
            left.heading("KATEGORİLER")
            val groups=meta.groups
            if(group !in groups) group="Tüm Kanallar"


            left.entries(groups,16f) { g -> group=g; renderRight() }
        } else if(category==favorites) {
            binding.contentDescription.text="${meta.count} favori"
            left.action("Tüm Favoriler",16f) { favoriteGroup=null; trialQuery=""; renderRight() }
            left.heading("KAYNAK KATEGORİLERİ")
            val groups=meta.groups
            left.entries(groups,16f) { g -> favoriteGroup=g; trialQuery=""; renderRight() }
        } else if(category==sports) {
            binding.contentDescription.text="${meta.count} spor kanalı"
            left.action("Tüm Spor Kanalları",16f) { sportGroup=null; trialQuery=""; renderRight() }

            left.heading("SPOR KATEGORİLERİ")
            val groups=meta.groups
            left.entries(groups,16f) { g -> sportGroup=g; trialQuery=""; renderRight() }
        } else if(category==turkey) {
            binding.contentDescription.text="${meta.count} Türkiye kanalı"
            left.action("Tüm Türkiye Kanalları",16f) { turkeyGroup=null; trialQuery=""; renderRight() }

            left.heading("TÜRKİYE KATEGORİLERİ")
            val groups=meta.groups
            left.entries((listOf("Ulusal", "Yerel", "Haber", "Spor", "Müzik", "Çocuk")+groups).distinct(),16f) { g -> turkeyGroup=g; trialQuery=""; renderRight() }
        } else if(category==news) {
            binding.contentDescription.text="${meta.count} haber kanalı"
            left.action("Tüm Haber Kanalları",16f) { newsGroup=null; trialQuery=""; renderRight() }

            left.heading("HABER KATEGORİLERİ")
            val groups=meta.groups
            left.entries(groups,16f) { g -> newsGroup=g; trialQuery=""; renderRight() }
        } else if(isVod()) {
            binding.contentDescription.text="${meta.count} ${vodName().lowercase(tr)}"
            left.action(vodAll(),16f) { movieGroup=null; trialQuery=""; renderRight() }
            left.action("${vodName()} türleri",16f) { chooseMovieGroup() }

        } else if(category in permanentBuckets) {
            binding.contentDescription.text="${meta.count} kanal"
            left.action("Tüm Kanallar",16f) { trialQuery=""; renderRight() }
        } else {
            val total=meta.count
            val countries=meta.groups
            binding.contentDescription.text=if(trialBusy && category==trial) "$total kanal • Liste güncelleniyor..." else "$total kanal • ${countries.size} ülke" + if(category==trial) " • Kaydetmek için OK uzun basın" else ""
            if(category==trial) {

                left.action("Tüm Kanallar",16f) { trialCountry="ALL"; trialQuery=""; renderRight() }
            }
            if(category==trial) {
                if(trialCountry !in countries) trialCountry="ALL"
                left.entries(countries,label={ c -> meta.countryLabels[c] ?: "${flag(c)} ${countryName(c)}" }) { c -> trialCountry=c; trialQuery=""; renderRight() }
            } else {
                if(country !in countries) country=countries.firstOrNull() ?: "DE"
                left.entries(countries,label={ c -> "${flag(c)} ${countryName(c)}" }) { c -> country=c; trialQuery=""; renderRight() }
            }
        }
        left.refresh()
    }
    // Independent IPTV Deneme search; existing import and permanent storage are unchanged.
    private data class AiSource(val country:String,val url:String)
    private data class AiCommand(val country:String,val groups:Set<String>)
    private data class AiScanJob(val command:AiCommand,val source:AiSource,val builtIn:Boolean)
    private fun aiScopeName(country:String)=if(country=="ALL") "Dünya geneli" else countryName(country)
    private fun aiScopeLabel(country:String)=if(country=="ALL") "🌍 Dünya geneli" else "${flag(country)} ${countryName(country)} ($country)"
    // Local, aggregate diagnostics only; no additional access or source discovery.
    private data class AiCatalogHealth(val requests:Int=0,val missingRequests:Int=0,val matchedJobs:Int=0,
        val emptyJobs:Int=0,val missingJobs:Int=0,val skippedJobs:Int=0)
    private data class AiResult(val command:AiCommand,val items:List<Channel>,val file:java.io.File?,val scanned:Int,val failed:Int,val freshSources:Int=0,val discoveryWarnings:Int=0,val downloadsSaved:Int=0,val downloadsFailed:Int=0,val newChannels:Int=0,val countries:List<String> = emptyList(),val sourceDomains:Int=0,val readCatalogs:List<String> = emptyList(),val failedCatalogs:List<String> = emptyList(),val scannerTransferReport:String="",val reviewedCandidates:Int=0,val catalogHealth:AiCatalogHealth=AiCatalogHealth())
    private val aiGroups=listOf("yerel","ulusal","belgesel","film","dizi","çocuk","spor","haber")
    private val aiPrefs get()=getSharedPreferences("iptv_ai_search_v1",MODE_PRIVATE)
    private val pocketSecretAlias="dilekci.pocketpal.aes.v1"
    private val pocketSecretPref="pocketpal_secret_v1"
    private class PocketSecretUnavailable:java.io.IOException()
    private fun pocketCryptoKey(create:Boolean):javax.crypto.SecretKey {
        val store=java.security.KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        val existing=store.getKey(pocketSecretAlias,null) as? javax.crypto.SecretKey
        if(existing!=null) return existing
        if(!create) throw PocketSecretUnavailable()
        val generator=javax.crypto.KeyGenerator.getInstance("AES","AndroidKeyStore")
        generator.init(android.security.keystore.KeyGenParameterSpec.Builder(pocketSecretAlias,
            android.security.keystore.KeyProperties.PURPOSE_ENCRYPT or android.security.keystore.KeyProperties.PURPOSE_DECRYPT)
            .setBlockModes(android.security.keystore.KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(android.security.keystore.KeyProperties.ENCRYPTION_PADDING_NONE)
            .setKeySize(256).setRandomizedEncryptionRequired(true).build())
        return generator.generateKey()
    }
    private fun pocketEncrypt(endpoint:String,secret:String):String {
        val cipher=javax.crypto.Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(javax.crypto.Cipher.ENCRYPT_MODE,pocketCryptoKey(true))
        cipher.updateAAD(endpoint.toByteArray(Charsets.UTF_8))
        val ciphertext=cipher.doFinal(secret.toByteArray(Charsets.UTF_8))
        val iv=android.util.Base64.encodeToString(cipher.iv,android.util.Base64.NO_WRAP)
        return iv+":"+android.util.Base64.encodeToString(ciphertext,android.util.Base64.NO_WRAP)
    }
    private fun pocketReadSecret(endpoint:String):String {
        val encoded=aiPrefs.getString(pocketSecretPref,null) ?: return ""
        if(aiPrefs.getString("endpoint",null)!=endpoint) throw PocketSecretUnavailable()
        return try {
            val parts=encoded.split(':',limit=2)
            if(parts.size!=2) throw PocketSecretUnavailable()
            val iv=android.util.Base64.decode(parts[0],android.util.Base64.NO_WRAP)
            val bytes=android.util.Base64.decode(parts[1],android.util.Base64.NO_WRAP)
            val cipher=javax.crypto.Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(javax.crypto.Cipher.DECRYPT_MODE,pocketCryptoKey(false),javax.crypto.spec.GCMParameterSpec(128,iv))
            cipher.updateAAD(endpoint.toByteArray(Charsets.UTF_8))
            String(cipher.doFinal(bytes),Charsets.UTF_8)
        } catch(e:Exception) { throw PocketSecretUnavailable() }
    }
    private fun pocketSaveConnection(endpoint:String,secret:String):Boolean {
        val editor=aiPrefs.edit().putString("endpoint",endpoint)
        if(secret.isNotEmpty()) editor.putString(pocketSecretPref,pocketEncrypt(endpoint,secret))
        else if(aiPrefs.contains(pocketSecretPref) && aiPrefs.getString("endpoint",null)!=endpoint) return false
        return editor.commit()
    }
    private var aiBusy=false
    private var aiResult:AiResult?=null
    private var aiExportFile:java.io.File?=null
    private val aiClient by lazy { okhttp3.OkHttpClient.Builder()
        .connectTimeout(10,java.util.concurrent.TimeUnit.SECONDS)
        .readTimeout(45,java.util.concurrent.TimeUnit.SECONDS)
        .callTimeout(60,java.util.concurrent.TimeUnit.SECONDS)
        .followRedirects(false).followSslRedirects(false).build() }
    private fun aiEndpoint(value:String):String? {
        return try {
            val u=URL(value.trim())
            val parts=u.host.split('.').mapNotNull { it.toIntOrNull() }
            val privateHost=u.host=="localhost" || (u.host.matches(Regex("[0-9]{1,3}(\\.[0-9]{1,3}){3}")) && parts.size==4 && parts.all { it in 0..255 } &&
                (parts[0]==127 || parts[0]==10 || parts[0]==192 && parts[1]==168 || parts[0]==172 && parts[1] in 16..31))
            if(!privateHost || u.protocol !in listOf("http","https") || u.userInfo!=null || u.query!=null || u.ref!=null || u.path !in listOf("","/","/v1","/v1/","/v1/chat/completions")) null
            else value.trim().trimEnd('/').removeSuffix("/v1/chat/completions").removeSuffix("/v1")+"/v1/chat/completions"
        } catch(e:Exception) { null }
    }
    private fun aiSettings() {
        if(!aiEnabled) return
        if(aiBusy) { toast("AI işlemi devam ediyor"); return }
        val box=LinearLayout(this).apply { orientation=LinearLayout.VERTICAL; setPadding(dp(16),0,dp(16),0) }
        val hasSecret=aiPrefs.contains(pocketSecretPref)
        val address=input("http://192.168.x.x:8080").apply { setText(aiPrefs.getString("endpoint","")) }
        val secret=input(if(hasSecret) "Anahtar kayıtlı • değiştirmek için gir" else "PocketPal API anahtarı (varsa)").apply {
            inputType=android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_VARIATION_PASSWORD
            isSaveEnabled=false
            if(android.os.Build.VERSION.SDK_INT>=26) importantForAutofill=View.IMPORTANT_FOR_AUTOFILL_NO
        }
        val clearConnection=Button(this).apply {
            text="IP VE ANAHTARI SİL"
            isEnabled=hasSecret || aiPrefs.contains("endpoint")
        }
        box.addView(address); box.addView(secret); box.addView(clearConnection)
        val dialog=AlertDialog.Builder(this).setTitle("PocketPal AI • Kalıcı bağlantı")
            .setView(box).setMessage("Adres ve şifreli API anahtarı bu cihazda saklanır. Aynı adres için anahtar alanını boş bırakırsanız mevcut anahtar korunur. Güvenilir yerel ağ kullanın.")
            .setPositiveButton("Kaydet") { _,_ ->
                val endpoint=aiEndpoint(address.text.toString())
                val entered=secret.text.toString().trim()
                if(endpoint==null) { toast("Yerel sunucu adresini kontrol edin"); return@setPositiveButton }
                if(entered.isEmpty() && hasSecret && aiPrefs.getString("endpoint",null)!=endpoint) { toast("Adres değişti; anahtarı yeniden girin veya önce kayıtlı anahtarı silin"); return@setPositiveButton }
                aiBusy=true
                Thread {
                    val ok=runCatching { pocketSaveConnection(endpoint,entered) }.getOrDefault(false)
                    runOnUiThread {
                        aiBusy=false
                        if(!isDestroyed && !isFinishing) toast(if(ok) "PocketPal bağlantısı kalıcı olarak kaydedildi" else "Bağlantı kaydedilemedi; eski ayarlar korundu")
                    }
                }.start()
            }.setNegativeButton("İptal",null)
        if(hasSecret) dialog.setNeutralButton("Anahtarı sil") { _,_ ->
            AlertDialog.Builder(this).setMessage("Yalnızca kayıtlı PocketPal API anahtarı kaldırılsın mı? Sunucu adresi ve kanallar korunur.")
                .setPositiveButton("Sil") { _,_ ->
                    if(aiBusy) { toast("AI işlemi devam ediyor"); return@setPositiveButton }
                    val ok=runCatching { aiPrefs.edit().remove(pocketSecretPref).commit() }.getOrDefault(false)
                    toast(if(ok) "Kayıtlı anahtar kaldırıldı" else "Anahtar silme işlemi tamamlanamadı")
                }
                .setNegativeButton("İptal",null).show()
        }
        val shown=dialog.create()
        shown.setOnDismissListener { secret.text.clear() }
        shown.show()
        shown.window?.addFlags(android.view.WindowManager.LayoutParams.FLAG_SECURE)
        clearConnection.setOnClickListener {
            if(aiBusy) { toast("AI işlemi devam ediyor"); return@setOnClickListener }
            shown.dismiss()
            AlertDialog.Builder(this).setTitle("IP ve API anahtarını sil")
                .setMessage("Yalnızca kayıtlı PocketPal sunucu adresi ve API anahtarı silinecek. Kanallar, favoriler ve diğer ayarlar korunur. Daha önce oluşturulan yedek dosyaları değişmez.")
                .setPositiveButton("Sil") { _,_ ->
                    if(aiBusy) { toast("AI işlemi devam ediyor"); return@setPositiveButton }
                    val ok=runCatching { aiPrefs.edit().remove("endpoint").remove(pocketSecretPref).commit() }.getOrDefault(false)
                    toast(if(ok) "IP adresi ve API anahtarı kaldırıldı" else "Bağlantı kaydını silme işlemi tamamlanamadı")
                }
                .setNegativeButton("İptal",null).show()
        }
    }
    private fun aiSources():List<AiSource> {
        return runCatching {
            val arr=JSONArray(aiPrefs.getString("sources","[]") ?: "[]")
            (0 until arr.length()).map { i -> arr.getJSONObject(i).let { AiSource(it.getString("country"),it.getString("url")) } }
        }.getOrDefault(emptyList())
    }
    private fun saveAiSources(items:List<AiSource>) {
        val arr=JSONArray(); items.forEach { arr.put(JSONObject().put("country",it.country).put("url",it.url)) }
        aiPrefs.edit().putString("sources",arr.toString()).apply()
    }
    private fun aiSourceMenu() {
        if(!aiEnabled) return
        val items=aiSources()
        val labels=listOf("İzinli HTTPS M3U kaynağı ekle")+items.map { "${it.country} • ${it.url.substringBefore('?')}" }
        AlertDialog.Builder(this).setTitle("AI arama kaynakları").setItems(labels.toTypedArray()) { _,i ->
            if(i==0) {
                if(items.size>=8) { toast("En fazla 8 kaynak eklenebilir"); return@setItems }
                val box=LinearLayout(this).apply { orientation=LinearLayout.VERTICAL; setPadding(dp(16),0,dp(16),0) }
                val country=input("Ülke kodu: TR, DE, US veya ALL")
                val url=input("İzinli HTTPS M3U adresi")
                box.addView(country); box.addView(url)
                AlertDialog.Builder(this).setTitle("Kaynak ekle").setView(box)
                    .setMessage("Yalnızca yayın haklarına sahip olduğunuz veya herkese açık izinli M3U listelerini ekleyin. ALL için ülkelerin liste metadatasında belirtilmesi gerekir.")
                    .setPositiveButton("İzinli kaynağı ekle") { _,_ ->
                        val c=country.text.toString().trim().uppercase(Locale.ROOT); val u=url.text.toString().trim()
                        val valid=runCatching { val parsed=URL(u); parsed.protocol=="https" && parsed.host.isNotBlank() && parsed.userInfo==null }.getOrDefault(false)
                        if((c!="ALL" && c !in codes) || !valid) toast("Ülke kodu veya HTTPS adresi geçersiz")
                        else { saveAiSources((items+AiSource(c,u)).distinct()); toast("Kaynak kaydedildi") }
                    }.setNegativeButton("İptal",null).show()
            } else AlertDialog.Builder(this).setMessage("Bu AI kaynağı kaldırılsın mı? Kanal kayıtları etkilenmez.")
                .setPositiveButton("Kaldır") { _,_ -> saveAiSources(items.filterIndexed { index,_ -> index!=i-1 }) }.setNegativeButton("İptal",null).show()
        }.setNegativeButton("Kapat",null).show()
    }
    // Only the entered search token is transmitted to the search provider; it is never stored.
    private var webSearchKey=""
    private val sourceClient by lazy { aiClient.newBuilder().connectTimeout(8,java.util.concurrent.TimeUnit.SECONDS).readTimeout(15,java.util.concurrent.TimeUnit.SECONDS).callTimeout(20,java.util.concurrent.TimeUnit.SECONDS).build() }
    private data class AiCatalog(val mode:String,val address:String)
    private fun aiCatalogs():List<AiCatalog> = runCatching {
        val a=JSONArray(aiPrefs.getString("catalogs","[]") ?: "[]")
        (0 until a.length()).map { a.getJSONObject(it).let { o -> AiCatalog(o.getString("mode"),o.getString("address")) } }
    }.getOrDefault(emptyList())
    private fun storeAiCatalogs(items:List<AiCatalog>) {
        val a=JSONArray(); items.forEach { a.put(JSONObject().put("mode",it.mode).put("address",it.address)) }
        aiPrefs.edit().putString("catalogs",a.toString()).apply()
    }
    private fun safeSourceUrl(value:String):String? = runCatching {
        val u=URL(value.trim())
        if(u.protocol!="https" || u.host.isBlank() || u.userInfo!=null || u.ref!=null || value.length>2048) null else u.toString()
    }.getOrNull()
    private fun m3uAddress(value:String):String? {
        val u=safeSourceUrl(value) ?: return null
        return u.takeIf { runCatching { URL(it).path.lowercase(Locale.ROOT).let { p -> p.endsWith(".m3u") || p.endsWith(".m3u8") } }.getOrDefault(false) }
    }
    private fun aiDomains():Set<String> = aiPrefs.getStringSet("publisher_domains",emptySet()).orEmpty().toSet()
    private fun approvedPublisher(url:String,domains:Set<String>):Boolean {
        val host=runCatching { URL(url).host.lowercase(Locale.ROOT) }.getOrNull() ?: return false
        return domains.any { host==it || host.endsWith(".$it") }
    }
    private fun aiCatalogMenu() {
        if(!aiEnabled) return
        val items=aiCatalogs()
        val labels=listOf("Ülkeye göre değişen M3U adresi ekle","JSON kaynak kataloğu ekle","🌍 Otomatik kamu yayıncısı keşfi","📺 Resmî canlı yayınlar (EBS / EBS+)","M3U katalog dizini keşfi","Ek katalog adayları (2)")+items.map { "${it.mode} • ${it.address.substringBefore('?')}" }
        AlertDialog.Builder(this).setTitle("Çoklu kaynak keşfi").setItems(labels.toTypedArray()) { _,i ->
            if(i<2) {
                if(items.size>=40) { toast("En fazla 40 katalog eklenebilir"); return@setItems }
                val field=input(if(i==0) "https://yayinci.example/{cc}.m3u" else "https://yayinci.example/sources.json")
                AlertDialog.Builder(this).setTitle(if(i==0) "Ülke bazlı adres" else "İzinli JSON katalog")
                    .setMessage(if(i==0) "{cc} küçük harfli, {CC} büyük harfli ülke koduyla değişir. Yayıncıya ait izinli adres şablonu girin." else "Yayıncının JSON kataloğu country ve url alanları içeren sources dizisi sağlamalı. Katalogdan yalnızca aynı yayıncı alanındaki veya onaylı alanlardaki M3U adresleri okunur.")
                    .setView(field).setPositiveButton("İzinli kaynak olarak kaydet") { _,_ ->
                        val v=field.text.toString().trim()
                        val resolution=v.replace("{cc}","tr").replace("{CC}","TR")
                        val valid=if(i==0) (v.contains("{cc}") || v.contains("{CC}")) && m3uAddress(resolution)!=null else safeSourceUrl(v)!=null && !v.contains('{')
                        if(!valid) toast("Geçerli HTTPS katalog adresi girin")
                        else { storeAiCatalogs((items+AiCatalog(if(i==0) "template" else "json",v)).distinct()); toast("Katalog kaydedildi") }
                    }.setNegativeButton("İptal",null).show()
            } else if(i==2) aiPublisherDiscoveryMenu()
            else if(i==3) showOfficialLiveMenu()
            else if(i==4) aiCatalogIndexMenu()
            else if(i==5) aiExtraCatalogCandidates()
            else AlertDialog.Builder(this).setMessage("Katalog kaldırılsın mı? Mevcut kanallar ve M3U dosyaları korunur.")
                .setPositiveButton("Kaldır") { _,_ -> storeAiCatalogs(items.filterIndexed { n,_ -> n!=i-6 }) }.setNegativeButton("İptal",null).show()
        }.setNeutralButton("Yayıncı rehberleri") { _,_ -> aiPublisherDirectories() }
            .setPositiveButton("Katalog envanteri") { _,_ -> aiCatalogInventoryMenu() }
            .setNegativeButton("Kapat",null).show()
    }

    // Metadata-only inventory: no channel URLs, custom addresses, credentials,
    // network requests, or authorization inferred from a configured catalog.
    private fun aiCatalogInventorySnapshot():Pair<String,String> {
        val saved=aiCatalogs()
        val builtin=listOf("TR","ES","DE","BR").flatMap { aiBuiltInSources(it) }
            .mapNotNull { aiBuiltInCatalogName(it.url) }.distinct()
        val rows=JSONArray()
        val summary=StringBuilder("Yerleşik katalog aileleri: ").append(builtin.size)
        builtin.forEach { name ->
            val scope=when(name) {
                "TDTChannels" -> "ES"
                "Kodinerds" -> "DE,AT,CH"
                "IPTV-COM" -> "BR"
                else -> "ALL"
            }
            rows.put(JSONObject().put("name",name).put("scope",scope)
                .put("state","builtin").put("rights_verified",false))
            summary.append("\n• ").append(name).append(" (").append(scope).append(")")
        }
        val extraSaved=aiExtraCandidates.count { candidate ->
            saved.any { it.mode=="approved_extra" && it.address==candidate.url }
        }
        summary.append("\n\nKayıtlı ek aday: ").append(extraSaved).append("/").append(aiExtraCandidates.size)
        aiExtraCandidates.forEach { candidate ->
            val registered=saved.any { it.mode=="approved_extra" && it.address==candidate.url }
            rows.put(JSONObject().put("name",candidate.name).put("scope",candidate.country)
                .put("state",if(registered) "registered" else "pending")
                .put("rights_verified",false))
            summary.append("\n• ").append(candidate.name).append(if(registered) " (Kayıtlı)" else " (Bekliyor)")
        }
        val otherCount=saved.count { entry ->
            aiExtraCandidates.none { entry.mode=="approved_extra" && entry.address==it.url }
        }
        summary.append("\nDiğer kayıtlı kataloglar: ").append(otherCount)
        summary.append("\n\nSadece envanter. Yayın izni veya oynatma doğrulanmış değildir. Dosya kanal adresi veya anahtar içermez.")
        val json=JSONObject().put("schema","dilekci.catalog.inventory.v1")
            .put("application","worldtv").put("catalogs",rows)
            .put("other_saved_count",otherCount).put("rights_verified",false).toString(2)
        return Pair(summary.toString(),json)
    }

    private fun aiCatalogInventoryMenu() {
        if(!aiEnabled) return
        val (summary,json)=aiCatalogInventorySnapshot()
        AlertDialog.Builder(this).setTitle("Ortak katalog envanteri").setMessage(summary)
            .setNeutralButton("Scanner karşılaştır") { _,_ -> aiScannerCompareMenu() }
            .setNegativeButton(if(aiEnabled) "Geri" else "Kapat") { _,_ -> if(aiEnabled) aiCatalogMenu() }
            .setPositiveButton("JSON dışa aktar") { _,_ ->
                Thread {
                    val name="Dilekci_WorldTV_Katalog_Envanteri_"+System.currentTimeMillis()+"_"+java.util.UUID.randomUUID().toString().substring(0,8)+".json"
                    val ok=saveAiCatalogInventory(name,json)
                    runOnUiThread {
                        if(!isDestroyed && !isFinishing) {
                            AlertDialog.Builder(this).setTitle("Katalog envanteri")
                                .setMessage(if(ok) "İndirilenler/Dilekci_AI/\n"+name+"\n\nYalnızca katalog bilgileri kaydedildi." else "JSON kaydedilemedi. Mevcut kayıtlar değiştirilmedi.")
                                .setPositiveButton("Tamam") { _,_ -> if(aiEnabled) aiCatalogMenu() }.show()
                        }
                    }
                }.start()
            }.show()
    }


    // Local metadata comparison only: never import playlists, addresses or permissions.
    private val scannerComparisonPrefs get()=getSharedPreferences("catalog_inventory_comparison_v1",MODE_PRIVATE)

    private fun aiScannerCompareMenu() {
        if(!aiEnabled) return
        AlertDialog.Builder(this).setTitle("Scanner envanteri")
            .setItems(arrayOf("Scanner envanterini karşılaştır","Son kayıtlı karşılaştırma",
                "Ek inceleme envanterini oku","Son ek envanter raporu","Ortak özet dosyasını bağla",
                "Güncel ortak özeti göster","Ortak özet bağlantısını kaldır",
                "Scanner’dan güncel özeti al (Mi Box)")) { _,i ->
                if(i==0) pickFile(521)
                else if(i==2) pickFile(522)
                else if(i==3) showSavedReviewInventory()
                else if(i==4) pickSharedReviewSummary()
                else if(i==5) showCurrentSharedReviewSummary()
                else if(i==6) disconnectSharedReviewSummary()
                else if(i==7) requestScannerReviewSummary()
                else {
                    val report=scannerComparisonPrefs.getString("last_report",null)
                    AlertDialog.Builder(this).setTitle("Kayıtlı karşılaştırma")
                        .setMessage(report ?: "Henüz kayıtlı karşılaştırma yok.")
                        .setPositiveButton("Tamam") { _,_ -> aiScannerCompareMenu() }.show()
                }
            }.setNegativeButton("Geri") { _,_ -> aiCatalogInventoryMenu() }.show()
    }

    // Read-only summary, separate from channel, source and AI settings.
    private val reviewInventoryPrefs get()=getSharedPreferences("review_inventory_summary_v1",MODE_PRIVATE)
    private var inspectingReviewInventory=false

    private fun showSavedReviewInventory() {
        AlertDialog.Builder(this).setTitle("Son ek envanter raporu")
            .setMessage(reviewInventoryPrefs.getString("report",null) ?: "Henüz ek envanter raporu kaydedilmedi.")
            .setPositiveButton("Tamam") { _,_ -> aiScannerCompareMenu() }.show()
    }

    private fun summarizeReviewInventory(raw:String):String {
        val root=JSONObject(raw)
        require(root.length()==7 && root.optString("schema")=="dilekci.catalog.review_inventory.v1"
            && root.optString("application")=="shared_review" && root.optString("purpose")=="metadata_only"
            && root.opt("rights_verified")==false && root.opt("content_verified")==false)
        val entries=root.getJSONArray("entries")
        require(entries.length()<=250 && root.opt("entry_count") is Number
            && root.getDouble("entry_count")==entries.length().toDouble())
        val names=HashSet<String>()
        var plugins=0; var addons=0; var repos=0; var duplicates=0
        for(i in 0 until entries.length()) {
            val row=entries.getJSONObject(i)
            require(row.length()==7 && row.optString("state")=="review_only"
                && row.opt("rights_verified")==false && row.opt("content_verified")==false)
            require(row.opt("name") is String && row.opt("category") is String)
            val name=row.getString("name").trim()
            val category=row.getString("category").trim()
            require(name.isNotEmpty() && name.length<=100 && category.length<=100
                && !name.contains("://") && !category.contains("://"))
            when(Pair(row.getString("platform"),row.getString("kind"))) {
                Pair("nuvio","plugin") -> plugins++
                Pair("nuvio","addon") -> addons++
                Pair("cloudstream","repository") -> repos++
                else -> error("Geçersiz kayıt türü")
            }
            if(!names.add(name.lowercase(Locale.ROOT))) duplicates++
        }
        return "Toplam inceleme kaydı: ${entries.length()}\nNuvio Plugin: $plugins\nNuvio Addon: $addons"+
            "\nCloudStream depo: $repos\nTekrarlanan ad: $duplicates"+
            "\n\nYalnızca özet envanter. Yayın izni, içerik uygunluğu veya oynatma doğrulanmadı. Hiçbir kaynak etkinleştirilmedi; kanal kayıtları değiştirilmedi."
    }

    private fun reviewInventoryResult(resultCode:Int,data:Intent?) {
        if(resultCode!=RESULT_OK || data?.data==null) { aiScannerCompareMenu(); return }
        val uri=data?.data ?: return
        if(inspectingReviewInventory) return
        inspectingReviewInventory=true
        Thread {
            val report=runCatching {
                val raw=contentResolver.openInputStream(uri)?.use { input ->
                    val out=java.io.ByteArrayOutputStream()
                    val buffer=ByteArray(4096)
                    while(true) {
                        val n=input.read(buffer)
                        if(n<0) break
                        require(out.size()+n<=65536)
                        out.write(buffer,0,n)
                    }
                    out.toString("UTF-8").removePrefix("\uFEFF")
                } ?: error("Dosya açılamadı")
                summarizeReviewInventory(raw)
            }.getOrNull()
            runOnUiThread {
                inspectingReviewInventory=false
                if(!isFinishing && !isDestroyed) {
                    val dialog=AlertDialog.Builder(this).setTitle("Ek inceleme envanteri")
                    if(report==null) {
                        dialog.setMessage("Geçersiz inceleme envanteri. Yalnızca adres ve kod içermeyen v1 dosyası kabul edilir. Kayıtlar değiştirilmedi.")
                            .setPositiveButton("Tamam") { _,_ -> aiScannerCompareMenu() }.show()
                    } else {
                        dialog.setMessage(report).setNegativeButton("Kapat") { _,_ -> aiScannerCompareMenu() }
                            .setPositiveButton("Raporu kaydet") { _,_ ->
                                val ok=reviewInventoryPrefs.edit().putString("report",report).commit()
                                toast(if(ok) "Yalnızca özet rapor kaydedildi." else "Rapor kaydedilemedi.")
                                aiScannerCompareMenu()
                            }.show()
                    }
                }
            }
        }.start()
    }

    // Read-only, explicitly selected same-device numeric summary document.
    private val sharedReviewPrefs get()=getSharedPreferences("shared_review_summary_link_v1",MODE_PRIVATE)
    private var readingSharedReviewSummary=false

    private fun parseSharedReviewSummary(raw:String,source:String="Ortak dosyadan güncel özet okundu."):String {
        val obj=JSONObject(raw)
        require(obj.length()==8 && obj.optString("schema")=="dilekci.review.summary.v1"
            && obj.opt("rights_verified")==false && obj.opt("content_verified")==false)
        val keys=listOf("total","plugins","addons","repositories","duplicates")
        val n=keys.map { key ->
            val value=obj.opt(key)
            require(value is Number)
            val d=value.toDouble()
            require(d.isFinite() && d>=0.0 && d<=250.0 && d==kotlin.math.floor(d))
            d.toInt()
        }
        require(n[1]+n[2]+n[3]==n[0] && n[4]<=n[0])
        return "Toplam inceleme kaydı: ${n[0]}\nNuvio Plugin: ${n[1]}\nNuvio Addon: ${n[2]}"+
            "\nCloudStream depo: ${n[3]}\nTekrarlanan ad: ${n[4]}"+
            "\n\n"+source+" Yalnızca sayısal özet. Yayın izni, içerik uygunluğu veya oynatma doğrulanmadı. Kanal kayıtları ve kaynak ayarları değiştirilmedi."
    }

    // Explicit local activity result; no file picker, network or channel data.
    private fun requestScannerReviewSummary() {
        if(!aiEnabled) return
        if(readingSharedReviewSummary) return
        try {
            val request=Intent("com.dilekci.scanner.ai.pro.READ_REVIEW_SUMMARY").apply {
                setClassName("com.dilekci.scanner.ai.pro",
                    "com.dilekci.scanner.ai.pro.ReviewSummaryShareActivity")
            }
            startActivityForResult(request,524)
        } catch(e:Exception) {
            AlertDialog.Builder(this).setTitle("Scanner ortak inceleme özeti")
                .setMessage("Scanner paylaşım ekranı açılamadı. Uyumlu Scanner sürümünün bu cihazda kurulu olduğunu kontrol edin. Yerel kayıtlar korundu.")
                .setPositiveButton("Tamam") { _,_ -> aiScannerCompareMenu() }.show()
        }
    }

    private fun scannerDirectSummaryResult(resultCode:Int,data:Intent?) {
        if(isFinishing || isDestroyed) return
        if(resultCode!=RESULT_OK) {
            aiScannerCompareMenu()
            return
        }
        val report=runCatching {
            val raw=data?.getStringExtra("com.dilekci.scanner.ai.pro.REVIEW_SUMMARY_JSON")
                ?: error("Özet alınamadı")
            require(raw.length<=4096 && raw.toByteArray(Charsets.UTF_8).size<=4096)
            parseSharedReviewSummary(raw,"Scanner’dan güncel sayısal özet alındı.")
        }.getOrNull()
        AlertDialog.Builder(this).setTitle("Scanner ortak inceleme özeti")
            .setMessage(report ?: "Geçersiz ortak özet. Yerel rapor ve kanal kayıtları korundu.")
            .setPositiveButton("Tamam") { _,_ -> aiScannerCompareMenu() }.show()
    }

    private fun pickSharedReviewSummary() {
        if(!aiEnabled) return
        if(readingSharedReviewSummary) return
        try {
            startActivityForResult(Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
                addCategory(Intent.CATEGORY_OPENABLE)
                type="*/*"
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION)
            },523)
        } catch(e:Exception) {
            toast("Dosya seçici bulunamadı")
            aiScannerCompareMenu()
        }
    }

    private fun sharedReviewSummaryResult(resultCode:Int,data:Intent?) {
        val uri=data?.data
        if(resultCode!=RESULT_OK || uri==null) { aiScannerCompareMenu(); return }
        readSharedReviewSummary(uri,true,data?.flags ?: 0)
    }

    private fun showCurrentSharedReviewSummary() {
        if(!aiEnabled) return
        val link=sharedReviewPrefs.getString("uri",null)
        if(link.isNullOrEmpty()) {
            AlertDialog.Builder(this).setTitle("Ortak inceleme özeti")
                .setMessage("Önce Scanner uygulamasında oluşturulan ortak özet dosyasını bağlayın.")
                .setNegativeButton("Geri") { _,_ -> aiScannerCompareMenu() }
                .setPositiveButton("Dosya seç") { _,_ -> pickSharedReviewSummary() }.show()
            return
        }
        readSharedReviewSummary(android.net.Uri.parse(link),false,0)
    }

    private fun readSharedReviewSummary(uri:android.net.Uri,bind:Boolean,flags:Int) {
        if(readingSharedReviewSummary) return
        readingSharedReviewSummary=true
        val old=sharedReviewPrefs.getString("uri",null)
        Thread {
            val readFlag=Intent.FLAG_GRANT_READ_URI_PERMISSION
            var granted=false
            val report=runCatching {
                require(uri.scheme=="content")
                val raw=contentResolver.openInputStream(uri)?.use { input ->
                    val out=java.io.ByteArrayOutputStream()
                    val buffer=ByteArray(1024)
                    while(true) {
                        val count=input.read(buffer)
                        if(count<0) break
                        require(out.size()+count<=4096)
                        out.write(buffer,0,count)
                    }
                    out.toString("UTF-8")
                } ?: error("Dosya açılamadı")
                val summary=parseSharedReviewSummary(raw)
                if(bind) {
                    require((flags and readFlag)==readFlag)
                    contentResolver.takePersistableUriPermission(uri,readFlag)
                    granted=true
                    require(sharedReviewPrefs.edit().putString("uri",uri.toString()).commit())
                    if(!old.isNullOrEmpty() && old!=uri.toString())
                        runCatching { contentResolver.releasePersistableUriPermission(android.net.Uri.parse(old),readFlag) }
                }
                summary
            }.getOrNull()
            if(report==null && bind && granted && old!=uri.toString())
                runCatching { contentResolver.releasePersistableUriPermission(uri,readFlag) }
            runOnUiThread {
                readingSharedReviewSummary=false
                if(!isFinishing && !isDestroyed) {
                    val dialog=AlertDialog.Builder(this).setTitle("Ortak inceleme özeti")
                    if(report==null) {
                        dialog.setMessage("Ortak özet okunamadı veya dosya bağlantısı geçersiz. Yerel rapor ve kanal kayıtları korundu.")
                            .setNegativeButton("Geri") { _,_ -> aiScannerCompareMenu() }
                            .setPositiveButton("Dosyayı yeniden seç") { _,_ -> pickSharedReviewSummary() }.show()
                    } else {
                        dialog.setMessage(if(bind) "Ortak dosya bağlandı.\n\n"+report else report)
                            .setPositiveButton("Tamam") { _,_ -> aiScannerCompareMenu() }.show()
                    }
                }
            }
        }.start()
    }

    private fun disconnectSharedReviewSummary() {
        if(readingSharedReviewSummary) return
        AlertDialog.Builder(this).setTitle("Ortak özet bağlantısı")
            .setMessage("Yalnızca dosya bağlantısı kaldırılacak. Dosya ve yerel raporlar silinmeyecek.")
            .setNegativeButton("İptal") { _,_ -> aiScannerCompareMenu() }
            .setPositiveButton("Bağlantıyı kaldır") { _,_ ->
                val old=sharedReviewPrefs.getString("uri",null)
                if(sharedReviewPrefs.edit().remove("uri").commit() && !old.isNullOrEmpty())
                    runCatching { contentResolver.releasePersistableUriPermission(android.net.Uri.parse(old),Intent.FLAG_GRANT_READ_URI_PERMISSION) }
                aiScannerCompareMenu()
            }.show()
    }

    private data class InventoryEntry(val name:String,val scope:String,val state:String)
    private fun parseInventory(raw:String,application:String):Map<String,InventoryEntry> {
        val root=JSONObject(raw)
        require(root.getString("schema")=="dilekci.catalog.inventory.v1" &&
            root.getString("application")==application)
        val rows=root.getJSONArray("catalogs")
        require(rows.length()<=100)
        val entries=linkedMapOf<String,InventoryEntry>()
        for(i in 0 until rows.length()) {
            val row=rows.getJSONObject(i)
            val name=row.getString("name").trim()
            val scope=row.getString("scope")
            val state=row.getString("state")
            require(name.matches(Regex("[A-Za-z0-9][A-Za-z0-9 ._-]{0,79}")))
            require(scope.matches(Regex("ALL|[A-Z]{2}(,[A-Z]{2}){0,30}")))
            require(state in setOf("builtin","registered","pending"))
            require(!entries.containsKey(name.lowercase(Locale.ROOT)))
            entries[name.lowercase(Locale.ROOT)]=InventoryEntry(name,scope,state)
        }
        return entries
    }

    private fun aiScannerInventoryResult(resultCode:Int,data:Intent?) {
        if(resultCode!=RESULT_OK) { aiScannerCompareMenu(); return }
        val uri=data?.data ?: return
        val localJson=aiCatalogInventorySnapshot().second
        Thread {
            val report=runCatching {
                val raw=contentResolver.openInputStream(uri)?.use { input ->
                    val out=java.io.ByteArrayOutputStream()
                    val buffer=ByteArray(4096)
                    while(true) {
                        val n=input.read(buffer)
                        if(n<0) break
                        require(out.size()+n<=65536)
                        out.write(buffer,0,n)
                    }
                    out.toString("UTF-8")
                } ?: error("Dosya açılamadı")
                val scannerAll=parseInventory(raw,"scanner")
                val worldAll=parseInventory(localJson,"worldtv")
                val scanner=scannerAll.filterValues { it.state!="pending" }
                val world=worldAll.filterValues { it.state!="pending" }
                val common=world.keys.intersect(scanner.keys)
                val onlyWorld=world.keys-scanner.keys
                val onlyScanner=scanner.keys-world.keys
                val summary=StringBuilder()
                summary.append("World TV kayıtlı/yerleşik aile: ").append(world.size)
                    .append("\nScanner kayıtlı/yerleşik aile: ").append(scanner.size)
                    .append("\nOrtak aile: ").append(common.size)
                    .append("\nYalnızca World TV: ").append(onlyWorld.size)
                    .append("\nYalnızca Scanner: ").append(onlyScanner.size)
                    .append("\nWorld TV bekleyen aday: ").append(worldAll.size-world.size)
                    .append("\nScanner bekleyen aday: ").append(scannerAll.size-scanner.size)
                summary.append("\n\nOrtak aileler:")
                common.forEach { key ->
                    val w=world.getValue(key); val a=scanner.getValue(key)
                    summary.append("\n• ").append(w.name)
                    if(a.scope!=w.scope) summary.append(" (World TV: ").append(w.scope)
                        .append("; Scanner: ").append(a.scope).append(")")
                }
                if(common.isEmpty()) summary.append("\n• Yok")
                summary.append("\n\nİnceleme bekleyen yalnızca World TV aileleri:")
                onlyWorld.forEach { summary.append("\n• ").append(world.getValue(it).name) }
                if(onlyWorld.isEmpty()) summary.append("\n• Yok")
                summary.append("\n\nYalnızca Scanner aileleri:")
                onlyScanner.forEach { summary.append("\n• ").append(scanner.getValue(it).name) }
                if(onlyScanner.isEmpty()) summary.append("\n• Yok")
                summary.append("\n\nYalnızca envanter karşılaştırması. Yayın izni veya oynatma doğrulanmadı. Hiçbir kaynak etkinleştirilmedi, kanal kayıtları değiştirilmedi.")
                summary.toString()
            }.getOrNull()
            runOnUiThread {
                if(!isDestroyed && !isFinishing) {
                    if(report==null) {
                        AlertDialog.Builder(this).setTitle("Scanner envanteri")
                            .setMessage("Dosya okunamadı veya Scanner envanter biçimi geçersiz. Mevcut kayıtlar değiştirilmedi.")
                            .setPositiveButton("Tamam") { _,_ -> aiScannerCompareMenu() }.show()
                    } else {
                        AlertDialog.Builder(this).setTitle("Ortak katalog karşılaştırması")
                            .setMessage(report)
                            .setNegativeButton("Kapat") { _,_ -> aiScannerCompareMenu() }
                            .setPositiveButton("Raporu kaydet") { _,_ ->
                                val ok=scannerComparisonPrefs.edit().putString("last_report",report).commit()
                                toast(if(ok) "Karşılaştırma kaydedildi" else "Rapor kaydedilemedi")
                                aiScannerCompareMenu()
                            }.show()
                    }
                }
            }
        }.start()
    }

    private fun saveAiCatalogInventory(name:String,json:String):Boolean {
        if(android.os.Build.VERSION.SDK_INT<29) return false
        val resolver=applicationContext.contentResolver
        var created:android.net.Uri?=null
        return try {
            val values=android.content.ContentValues().apply {
                put(android.provider.MediaStore.MediaColumns.DISPLAY_NAME,name)
                put(android.provider.MediaStore.MediaColumns.MIME_TYPE,"application/json")
                put(android.provider.MediaStore.MediaColumns.RELATIVE_PATH,android.os.Environment.DIRECTORY_DOWNLOADS+"/Dilekci_AI/")
                put(android.provider.MediaStore.MediaColumns.IS_PENDING,1)
            }
            val collection=android.provider.MediaStore.Downloads.getContentUri(android.provider.MediaStore.VOLUME_EXTERNAL_PRIMARY)
            val uri=resolver.insert(collection,values) ?: error("Dosya oluşturulamadı")
            created=uri
            resolver.openOutputStream(uri,"w")?.bufferedWriter(Charsets.UTF_8)?.use { it.write(json) }
                ?: error("Dosya açılamadı")
            val finished=android.content.ContentValues().apply { put(android.provider.MediaStore.MediaColumns.IS_PENDING,0) }
            check(resolver.update(uri,finished,null,null)==1)
            true
        } catch(e:Exception) {
            created?.let { uri -> runCatching { resolver.delete(uri,null,null) } }
            false
        }
    }
    // Review-only catalog suggestions. Inclusion claims are from each
    // catalog publisher; they are not independent rights verification.
    private data class ExtraCatalogCandidate(val name:String,val country:String,val url:String,val evidence:String)
    private val aiExtraCandidates=listOf(
        ExtraCatalogCandidate("ColdOpen","ALL","https://iptv.coldopen.dev/channels.m3u",
            "https://github.com/searlsco/iptv"),
        ExtraCatalogCandidate("M3UPT","PT","https://m3upt.com/iptv",
            "https://github.com/LITUATUI/M3UPT")
    )
    private fun aiExtraCatalogCandidates() {
        if(!aiEnabled) return
        val saved=aiCatalogs()
        AlertDialog.Builder(this).setTitle("Ek M3U katalog adayları")
            .setItems(aiExtraCandidates.map { c ->
                c.name+" • "+(if(c.country=="ALL") "Çok ülkeli" else countryName(c.country))+
                    (if(saved.any { it.mode=="approved_extra" && it.address==c.url }) " (Kayıtlı)" else " (Onay bekliyor)")
            }.toTypedArray()) { _,i ->
                val c=aiExtraCandidates[i]
                val registered=saved.any { it.mode=="approved_extra" && it.address==c.url }
                val dlg=AlertDialog.Builder(this).setTitle(c.name)
                    .setMessage("Katalog sağlayıcısı herkese açık yayınları listelediğini bildiriyor. Her yayının izin durumu, bölgesel erişimi ve içerik uygunluğu ayrıca doğrulanmalıdır.\n\nKaynak açıklaması: "+c.evidence+
                        "\n\nYalnızca izinli olduğu doğrulanmış bir kaynağı kaydedin. Ülke, kategori, bilinen kanal adı ve HTTPS filtreleri korunur.")
                    .setNeutralButton("Kaynak açıklaması") { _,_ ->
                        runCatching { startActivity(Intent(Intent.ACTION_VIEW,android.net.Uri.parse(c.evidence))) }
                            .onFailure { toast("Tarayıcı bulunamadı") }
                    }.setNegativeButton("Geri") { _,_ -> aiExtraCatalogCandidates() }
                if(!registered) dlg.setPositiveButton("İzni doğruladım, kaydet") { _,_ ->
                    val current=aiCatalogs()
                    if(current.size>=40) toast("En fazla 40 ek katalog kaydedilebilir")
                    else {
                        storeAiCatalogs((current+AiCatalog("approved_extra",c.url)).distinct())
                        toast("Ek katalog kaydedildi")
                    }
                }
                dlg.show()
            }.setNegativeButton(if(aiEnabled) "Geri" else "Kapat") { _,_ -> if(aiEnabled) aiCatalogMenu() }.show()
    }
    // Search only explicit published links in user-confirmed public catalog
    // indexes. No general web crawl, guessed paths, or automatic stream import.
    private val catalogueIndexClient by lazy {
        okhttp3.OkHttpClient.Builder()
            .proxy(java.net.Proxy.NO_PROXY)
            .dns(object:okhttp3.Dns {
                override fun lookup(hostname:String):List<java.net.InetAddress> {
                    val answers=okhttp3.Dns.SYSTEM.lookup(hostname)
                    // Limit discovery to ordinary public IPv4 addresses.
                    val safe=answers.filter { a ->
                        if(a !is java.net.Inet4Address || a.isAnyLocalAddress || a.isLoopbackAddress ||
                            a.isLinkLocalAddress || a.isSiteLocalAddress || a.isMulticastAddress) false
                        else {
                            val b=a.address.map { it.toInt() and 255 }
                            b[0] in 1..223 && b[0]!=127 &&
                                !(b[0]==100 && b[1] in 64..127) &&
                                !(b[0]==192 && b[1]==0) &&
                                !(b[0]==198 && b[1] in 18..19) &&
                                !(b[0]==198 && b[1]==51 && b[2]==100) &&
                                !(b[0]==203 && b[1]==0 && b[2]==113)
                        }
                    }
                    if(safe.isEmpty() || safe.size!=answers.count { it is java.net.Inet4Address })
                        throw java.net.UnknownHostException("Yalnızca herkese açık IPv4 adresleri")
                    return safe
                }
            })
            .followRedirects(false).followSslRedirects(false)
            .connectTimeout(7,java.util.concurrent.TimeUnit.SECONDS)
            .readTimeout(10,java.util.concurrent.TimeUnit.SECONDS)
            .callTimeout(12,java.util.concurrent.TimeUnit.SECONDS).build()
    }
    private fun aiIndexAddress(value:String):String? {
        val address=safeSourceUrl(value) ?: return null
        val u=URL(address)
        return address.takeIf { u.query==null && (u.port==-1 || u.port==443) &&
            u.host.matches(Regex("(?i)^[a-z0-9][a-z0-9.-]*\\.[a-z]{2,}$")) &&
            !u.host.contains("..") }
    }
    private fun aiCatalogIndexMenu() {
        if(!aiEnabled) return
        if(aiBusy) { toast("AI araması devam ediyor"); return }
        val field=input("İzinli katalog dizini HTTPS adresleri").apply {
            setSingleLine(false)
            minLines=3
            maxLines=6
            inputType=android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_FLAG_MULTI_LINE
        }
        AlertDialog.Builder(this).setTitle("M3U katalog dizini keşfi")
            .setMessage("Yayıncıların veya yetkili katalog sağlayıcılarının izinli, herkese açık liste dizini sayfalarını girin (en fazla 5, her satıra bir adres). Tek kanal oynatıcı adresi girmeyin. Yalnızca sayfalarda açıkça yayımlanan aynı alan adlı M3U bağlantıları aday olarak gösterilir. Yeni yayın eklenmez. Web arama API anahtarı gerekmez.")
            .setView(field)
            .setPositiveButton("İzinli dizinleri incele") { _,_ ->
                val entries=field.text.toString().lineSequence().map { it.trim() }.filter { it.isNotBlank() }.distinct().toList()
                val pages=entries.mapNotNull { aiIndexAddress(it) }
                if(pages.isEmpty() || entries.size>5 || entries.size!=pages.size ||
                    pages.any { m3uAddress(it)!=null }) toast("1–5 geçerli HTTPS katalog dizini adresi girin")
                else aiInspectIndexPages(pages)
            }.setNegativeButton(if(aiEnabled) "Geri" else "Kapat") { _,_ -> if(aiEnabled) aiCatalogMenu() }.show()
    }
    private fun aiInspectIndexPages(pages:List<String>) {
        if(!aiEnabled) return
        if(aiBusy) return
        aiBusy=true
        val progress=importStatus("İzinli katalog dizinleri inceleniyor…")
        Thread {
            val candidates=LinkedHashMap<String,String>()
            var failures=0
            val blocked=Regex("(?i)(18\\+|\\bxxx\\b|\\badult\\b|porn|erotik|yetiskin)")
            for(page in pages) {
                try {
                    if(blocked.containsMatchIn(aiNormalize(page))) { failures++; continue }
                    val root=URL(page)
                    val req=okhttp3.Request.Builder().url(page)
                        .header("Accept","text/html,application/xhtml+xml")
                        .header("User-Agent","DilekciWorldTVCatalogDiscovery/1.0")
                        .get().build()
                    val html=catalogueIndexClient.newCall(req).execute().use { response ->
                        val type=response.header("Content-Type").orEmpty().lowercase(Locale.ROOT)
                        if(!type.startsWith("text/html") && !type.startsWith("application/xhtml+xml"))
                            error("HTML katalog dizini değil")
                        aiReadBody(response,512*1024)
                    }
                    @Suppress("DEPRECATION")
                    val spans=android.text.Html.fromHtml(html)
                    for(link in spans.getSpans(0,spans.length,android.text.style.URLSpan::class.java)) {
                        val target=runCatching { URL(root,link.url).toString() }.getOrNull() ?: continue
                        val candidate=aiIndexAddress(target)?.let { m3uAddress(it) } ?: continue
                        if(!URL(candidate).host.equals(root.host,true)) continue
                        val label=spans.subSequence(spans.getSpanStart(link),spans.getSpanEnd(link)).toString()
                        if(blocked.containsMatchIn(aiNormalize(label+" "+candidate))) continue
                        if(candidates.size<40) candidates.putIfAbsent(candidate,page)
                    }
                } catch(e:Exception) { failures++ }
            }
            runOnUiThread {
                aiBusy=false
                if(isDestroyed || isFinishing) return@runOnUiThread
                progress.dismiss()
                aiShowIndexResults(pages.size,failures,candidates)
            }
        }.start()
    }
    private fun aiShowIndexResults(total:Int,failures:Int,candidates:Map<String,String>) {
        val rows=candidates.entries.toList()
        val message="Okunan dizin: "+(total-failures)+" / "+total+
            "\nM3U bağlantı adayı: "+rows.size+"\n"+
            "Adayların çok kanallı liste olduğu, yayın izinleri ve içerik uygunluğu ayrıca doğrulanmalı. Tek HLS yayın adresleri de bulunabilir. Hiçbir kanal veya katalog otomatik kaydedilmedi."
        val dialog=AlertDialog.Builder(this).setTitle("M3U dizin keşfi sonucu")
            .setMessage(message).setNegativeButton("Kapat",null)
        if(rows.isNotEmpty()) dialog.setPositiveButton("Adayları incele") { _,_ ->
            AlertDialog.Builder(this).setTitle("Katalog bağlantı adayları")
                .setItems(rows.map { it.key }.toTypedArray()) { _,i ->
                    val item=rows[i]
                    AlertDialog.Builder(this).setTitle("M3U bağlantı adayı")
                        .setMessage(item.key+"\n\nKaynak dizin: "+item.value+
                            "\n\nBu adres henüz izinli çoklu katalog olarak doğrulanmadı.")
                        .setPositiveButton("Geri") { _,_ -> aiShowIndexResults(total,failures,candidates) }.show()
                }.setNegativeButton("Geri") { _,_ -> aiShowIndexResults(total,failures,candidates) }.show()
        }
        dialog.show()
    }

    // Official organization directories are research references, not M3U feeds
    // and not grants of permission to access, test or redistribute streams.
    // Independent, open metadata discovery. Never treat a website as a stream
    // or authorize a third-party stream based on a directory entry.
    private data class PublisherCandidate(val country:String,val name:String,val site:String)
    // Isolated public metadata client; no credentials are sent, and the
    // existing playlist/PocketPal networking settings are not changed.
    private val publisherClient by lazy { sourceClient.newBuilder()
        .connectTimeout(12,java.util.concurrent.TimeUnit.SECONDS)
        .readTimeout(35,java.util.concurrent.TimeUnit.SECONDS)
        .callTimeout(45,java.util.concurrent.TimeUnit.SECONDS).build() }
    private fun aiPublisherError(error:Throwable?):String = when(error) {
        is HttpFailure -> when(error.status) {
            400 -> "HTTP 400 • Sorgu biçimi kabul edilmedi."
            403 -> "HTTP 403 • Sunucu erişimi reddetti."
            429 -> "HTTP 429 • Sorgu sınırı. Daha sonra tekrar deneyin."
            in 500..599 -> "HTTP "+error.status+" • Wikidata sunucu hatası."
            in 300..399 -> "HTTP "+error.status+" • Sunucu yönlendirme döndürdü."
            else -> "HTTP "+error.status+" • Beklenmeyen sunucu yanıtı."
        }
        is java.net.UnknownHostException -> "DNS • Wikidata alan adı çözülemedi."
        is javax.net.ssl.SSLException -> "TLS • Güvenli bağlantı kurulamadı."
        is java.net.SocketTimeoutException -> "Zaman aşımı • Sunucu zamanında yanıt vermedi."
        is java.io.InterruptedIOException -> "Zaman aşımı veya kesilen bağlantı."
        is org.json.JSONException -> "JSON • Sunucu yanıtı beklenen veri biçiminde değil."
        is ListLimit -> "Yanıt boyutu güvenli sınırı aştı."
        is java.io.IOException -> "Ağ • Sunucu bağlantısı kesildi veya kurulamadı."
        else -> "Yanıt işleme hatası • "+(error?.javaClass?.simpleName ?: "Bilinmiyor")
    }
    private fun aiPublisherDiscoveryMenu() {
        if(!aiEnabled) return
        if(aiBusy) { toast("AI araması devam ediyor"); return }
        val collator=Collator.getInstance(tr)
        val options=listOf("ALL")+codes.sortedWith { a,b -> collator.compare(countryName(a),countryName(b)) }
        AlertDialog.Builder(this).setTitle("Kamu yayıncısı keşfi • Ülke seç")
            .setItems(options.map { aiScopeLabel(it) }.toTypedArray()) { _,i ->
                aiDiscoverPublishers(options[i])
            }.setNegativeButton(if(aiEnabled) "Geri" else "Kapat") { _,_ -> if(aiEnabled) aiCatalogMenu() }.show()
    }
    private fun aiDiscoverPublishers(scope:String) {
        if(!aiEnabled) return
        if(aiBusy || (scope!="ALL" && scope !in codes)) return
        val world=aiWorldCountries()
        if(world.isEmpty()) return
        val cursor=aiPrefs.getInt("publisher_wikidata_cursor_v1",0).coerceIn(0,world.lastIndex)
        val countries=if(scope=="ALL") (world.drop(cursor)+world.take(cursor)).take(5) else listOf(scope)
        val progress=importStatus("Wikidata • Kamu yayıncıları araştırılıyor…")
        aiBusy=true
        Thread {
            val result=runCatching {
                val values=countries.joinToString(" ") { "\""+it+"\"" }
                val query="""
                    PREFIX wd: <http://www.wikidata.org/entity/>
                    PREFIX wdt: <http://www.wikidata.org/prop/direct/>
                    PREFIX rdfs: <http://www.w3.org/2000/01/rdf-schema#>
                    SELECT DISTINCT ?publisher ?cc ?website
                      (COALESCE(?trLabel, ?enLabel, STRAFTER(STR(?publisher),"entity/")) AS ?publisherLabel)
                    WHERE {
                      VALUES ?cc { $values }
                      ?country wdt:P297 ?cc .
                      VALUES ?kind { wd:Q1126006 wd:Q26398 }
                      ?publisher wdt:P31 ?kind ;
                                 wdt:P17 ?country ;
                                 wdt:P856 ?website .
                      FILTER NOT EXISTS { ?publisher wdt:P576 ?closed . }
                      OPTIONAL { ?publisher rdfs:label ?trLabel . FILTER(LANG(?trLabel)="tr") }
                      OPTIONAL { ?publisher rdfs:label ?enLabel . FILTER(LANG(?enLabel)="en") }
                    }
                    ORDER BY ?cc ?publisher
                    LIMIT 120
                """.trimIndent()
                val address="https://query-next.wikidata.org/sparql?timeout=25s&query="+java.net.URLEncoder.encode(query,"UTF-8")
                val request=okhttp3.Request.Builder().url(address)
                    .header("Accept","application/sparql-results+json")
                    .header("User-Agent","DilekciWorldTVPublisherDiscovery/1.0 (https://github.com/hajdajm99-droid/Dilekci-World-TV-Premium)")
                    .get().build()
                val response=publisherClient.newCall(request).execute().use { aiReadBody(it,512*1024) }
                val rows=JSONObject(response).getJSONObject("results").getJSONArray("bindings")
                val found=LinkedHashMap<String,PublisherCandidate>()
                val blocked=Regex("(?i)(18\\+|\\bxxx\\b|\\badult\\b|porn|erotik|yetiskin)")
                for(i in 0 until minOf(rows.length(),120)) {
                    val row=rows.optJSONObject(i) ?: continue
                    val country=row.optJSONObject("cc")?.optString("value").orEmpty()
                    val name=row.optJSONObject("publisherLabel")?.optString("value").orEmpty().trim()
                    val site=safeSourceUrl(row.optJSONObject("website")?.optString("value").orEmpty()) ?: continue
                    if(country !in countries || name.isBlank() || name.length>180 || name.matches(Regex("Q[0-9]+"))) continue
                    if(blocked.containsMatchIn(aiNormalize(name+" "+site))) continue
                    val parsed=URL(site)
                    if(parsed.query!=null || parsed.ref!=null ||
                        parsed.path.endsWith(".m3u",true) || parsed.path.endsWith(".m3u8",true) ||
                        parsed.path.endsWith(".mpd",true)) continue
                    val key=country+"|"+aiNormalize(name)+"|"+parsed.host.lowercase(Locale.ROOT)
                    found.putIfAbsent(key,PublisherCandidate(country,name,site))
                }
                found.values.toList()
            }
            runOnUiThread {
                aiBusy=false
                if(!isDestroyed && !isFinishing) {
                    progress.dismiss()
                    if(result.isSuccess && scope=="ALL") aiPrefs.edit()
                        .putInt("publisher_wikidata_cursor_v1",(cursor+countries.size)%world.size).apply()
                    if(result.isFailure) {
                        AlertDialog.Builder(this).setTitle("Yayıncı keşfi • Bağlantı hatası")
                            .setMessage("Wikidata v2 • "+aiPublisherError(result.exceptionOrNull())+
                                "\nTaranan: "+countries.joinToString(", ") { countryName(it) }+
                                "\nMevcut M3U katalogları ve kayıtlar etkilenmedi.")
                            .setPositiveButton("Tamam",null).show()
                    } else aiShowPublisherCandidates(scope,countries,result.getOrThrow())
                }
            }
        }.start()
    }
    private fun aiShowPublisherCandidates(scope:String,countries:List<String>,rows:List<PublisherCandidate>) {
        val summary="Taranan ülkeler: "+countries.joinToString(", ") { countryName(it) }+
            "\n"+rows.size+" kamu yayıncısı adayı • Wikidata\nTV veya radyo kuruluşları olabilir. M3U bağlantısı ya da kullanım izni değildir. Resmî site kaydı ayrıca doğrulanmalıdır."
        val dialog=AlertDialog.Builder(this).setTitle("Otomatik yayıncı keşfi")
            .setMessage(summary).setNegativeButton("Kapat",null)
        if(rows.isNotEmpty()) dialog.setPositiveButton("Adayları göster") { _,_ ->
            AlertDialog.Builder(this).setTitle("Kamu yayıncıları • "+rows.size)
                .setItems(rows.map { countryName(it.country)+" • "+it.name }.toTypedArray()) { _,i ->
                    val row=rows[i]
                    AlertDialog.Builder(this).setTitle(row.name)
                        .setMessage(countryName(row.country)+"\n"+row.site+
                            "\n\nWikidata'da kayıtlı adres. Yayın bağlantısı ve kullanma izni ayrıca doğrulanmalıdır.")
                        .setPositiveButton("Geri") { _,_ -> aiShowPublisherCandidates(scope,countries,rows) }.show()
                }.setNegativeButton("Geri") { _,_ -> aiShowPublisherCandidates(scope,countries,rows) }.show()
        }
        if(scope=="ALL") dialog.setNeutralButton("Sonraki ülkeler") { _,_ -> aiDiscoverPublishers(scope) }
        dialog.show()
    }
    // Publisher-provided embedded live players, separate from M3U and ExoPlayer.
    private var officialLiveDialog:android.app.Dialog?=null
    private fun showOfficialLiveMenu() {
        AlertDialog.Builder(this).setTitle("Resmî canlı yayınlar")
            .setItems(arrayOf("EBS • Avrupa Birliği haberleri","EBS+ • Avrupa Birliği etkinlikleri")) { _,index ->
                openOfficialLive(index==1)
            }.setNegativeButton(if(aiEnabled) "Geri" else "Kapat") { _,_ -> if(aiEnabled) aiCatalogMenu() }.show()
    }
    private fun openOfficialLive(plus:Boolean) {
        officialLiveDialog?.dismiss()
        val label=if(plus) "EBS+" else "EBS"
        // Exact publisher player destination confirmed on the tablet for both channels.
        val reference=if(plus) "ebsplus" else "ebs"
        val path="/corporateplayer/index.html"
        val address="https://audiovisual.ec.europa.eu"+path+"?reference="+reference+"&language=INT"
        val dialog=android.app.Dialog(this,android.R.style.Theme_Material_NoActionBar)
        dialog.window?.addFlags(WindowManager.LayoutParams.FLAG_HARDWARE_ACCELERATED)
        val web=try { android.webkit.WebView(this) } catch(e:Exception) {
            toast("Resmî oynatıcı açılamadı: Android WebView kullanılamıyor."); return
        }
        val layout=LinearLayout(this).apply {
            orientation=LinearLayout.VERTICAL
            setBackgroundColor(0xFF101827.toInt())
        }
        val header=LinearLayout(this).apply {
            orientation=LinearLayout.HORIZONTAL
            gravity=Gravity.CENTER_VERTICAL
            setPadding(dp(20),dp(4),dp(20),dp(4))
        }
        val title=TextView(this).apply {
            text=label+" • Avrupa Komisyonu"
            setTextColor(android.graphics.Color.WHITE)
            textSize=16f
            setPadding(dp(20),dp(6),dp(20),0)
        }
        val status=TextView(this).apply {
            text="Sayfa hazırlanıyor…"
            setTextColor(android.graphics.Color.WHITE)
            textSize=14f
            setPadding(dp(20),0,dp(20),dp(4))
            maxLines=3
        }
        var failed=false
        var finished=false
        var resourceErrors=0
        var scriptErrors=0
        var blockedTarget=""
        var disposed=false
        val timer=android.os.Handler(android.os.Looper.getMainLooper())
        val timeout=Runnable {
            if(!disposed && !finished && !failed) status.text="Sayfa yüklemesi tamamlanmadı. Yenile veya Tarayıcı."
        }
        fun fail(message:String) {
            failed=true
            timer.removeCallbacks(timeout)
            if(!disposed) status.text=message
        }
        fun loadPlayer() {
            if(disposed) return
            web.stopLoading()
            failed=false; finished=false; resourceErrors=0; scriptErrors=0; blockedTarget=""
            status.text="Resmî sayfa yükleniyor…"
            timer.removeCallbacks(timeout)
            timer.postDelayed(timeout,30000L)
            web.loadUrl(address)
        }
        val reload=Button(this).apply { text="Yenile"; setOnClickListener { loadPlayer() } }
        val browser=Button(this).apply {
            text="Tarayıcı"
            setOnClickListener {
                runCatching { startActivity(Intent(Intent.ACTION_VIEW,android.net.Uri.parse(address))) }
                    .onFailure { toast("Uygun tarayıcı bulunamadı.") }
            }
        }
        val details=Button(this).apply {
            text="Durum"
            setOnClickListener {
                AlertDialog.Builder(this@MainActivity).setTitle(label+" • Oynatıcı durumu")
                    .setMessage("Sayfa tamamlandı: "+(if(finished) "Evet" else "Hayır")+
                        "\nAna sayfa hatası: "+(if(failed) "Evet" else "Hayır")+
                        "\nYardımcı kaynak hatası: "+resourceErrors+
                        "\nJavaScript hata bildirimi: "+scriptErrors+
                        "\nDonanım hızlandırma: "+(if(web.isHardwareAccelerated) "Açık" else "Kapalı")+
                        (if(blockedTarget.isNotEmpty()) "\nEngellenen sayfa: "+blockedTarget else "")+
                        "\nSayfanın tamamlanması video akışının çalıştığını kanıtlamaz.")
                    .setPositiveButton("Tamam",null).show()
            }
        }
        val close=Button(this).apply { text="Kapat"; setOnClickListener { dialog.dismiss() } }
        val buttons=listOf(reload,browser,details,close)
        fun buttonBackground(color:Int,stroke:Int):android.graphics.drawable.GradientDrawable =
            android.graphics.drawable.GradientDrawable().apply {
                setColor(color)
                cornerRadius=dp(6).toFloat()
                setStroke(dp(2),stroke)
            }
        web.id=View.generateViewId()
        buttons.forEach { button ->
            button.id=View.generateViewId()
            button.isFocusable=true
            button.isFocusableInTouchMode=true
            button.backgroundTintList=null
            button.setTextColor(android.graphics.Color.WHITE)
            button.textSize=14f
            button.setSingleLine(true)
            button.background=android.graphics.drawable.StateListDrawable().apply {
                addState(intArrayOf(android.R.attr.state_focused),buttonBackground(0xFF1265C6.toInt(),0xFFFFD65A.toInt()))
                addState(intArrayOf(),buttonBackground(0xFF34445D.toInt(),0xFF64748B.toInt()))
            }
            header.addView(button,LinearLayout.LayoutParams(0,dp(46),1f).apply { setMargins(dp(3),0,dp(3),0) })
        }
        buttons.forEachIndexed { i,button ->
            button.nextFocusLeftId=buttons[(i+buttons.size-1)%buttons.size].id
            button.nextFocusRightId=buttons[(i+1)%buttons.size].id
            button.nextFocusUpId=button.id
            button.nextFocusDownId=web.id
        }
        web.nextFocusUpId=reload.id
        layout.addView(title,LinearLayout.LayoutParams(-1,-2))
        layout.addView(header,LinearLayout.LayoutParams(-1,-2))
        layout.addView(status,LinearLayout.LayoutParams(-1,-2))
        layout.addView(web,LinearLayout.LayoutParams(-1,0,1f))
        web.setBackgroundColor(android.graphics.Color.BLACK)
        web.settings.apply {
            javaScriptEnabled=true
            domStorageEnabled=true
            allowFileAccess=false
            allowContentAccess=false
            javaScriptCanOpenWindowsAutomatically=false
            setSupportMultipleWindows(false)
            mixedContentMode=android.webkit.WebSettings.MIXED_CONTENT_NEVER_ALLOW
            mediaPlaybackRequiresUserGesture=true
        }
        android.webkit.CookieManager.getInstance().setAcceptThirdPartyCookies(web,false)
        web.isFocusable=true
        web.isFocusableInTouchMode=true
        web.webChromeClient=object:android.webkit.WebChromeClient() {
            override fun onProgressChanged(view:android.webkit.WebView,newProgress:Int) {
                if(!disposed && !failed && !finished) status.text="Resmî sayfa yükleniyor: %"+newProgress
            }
            override fun onConsoleMessage(message:android.webkit.ConsoleMessage):Boolean {
                if(!disposed && message.messageLevel()==android.webkit.ConsoleMessage.MessageLevel.ERROR) scriptErrors++
                return true
            }
        }
        web.webViewClient=object:android.webkit.WebViewClient() {
            override fun shouldOverrideUrlLoading(view:android.webkit.WebView,request:android.webkit.WebResourceRequest):Boolean {
                if(!request.isForMainFrame) return false
                val u=request.url
                val approvedPlayer=u.isHierarchical && u.path==path &&
                    u.getQueryParameters("reference")==listOf(reference) &&
                    u.getQueryParameters("language")==listOf("INT")
                val blocked=u.scheme!="https" || u.host!="audiovisual.ec.europa.eu" ||
                    u.userInfo!=null || (u.port!=-1 && u.port!=443) || !approvedPlayer
                if(blocked) {
                    // Show host/path only; never expose query strings or credentials.
                    blockedTarget=((u.host ?: "(alan yok)")+(u.path ?: "")).take(180)
                    fail("Farklı sayfa engellendi. Durum düğmesinden adresi inceleyin.")
                }
                return blocked
            }
            override fun onPageFinished(view:android.webkit.WebView,url:String) {
                if(disposed || failed || url=="about:blank") return
                finished=true
                timer.removeCallbacks(timeout)
                status.text="Sayfa yüklendi • ↓ Oynatıcı, ↑ Menü • Görüntü yoksa Durum."
            }
            override fun onReceivedError(view:android.webkit.WebView,request:android.webkit.WebResourceRequest,error:android.webkit.WebResourceError) {
                if(disposed) return
                if(request.isForMainFrame) fail("Ana sayfa bağlantı hatası ("+error.errorCode+"). Yenile veya Tarayıcı.")
                else resourceErrors++
            }
            override fun onReceivedHttpError(view:android.webkit.WebView,request:android.webkit.WebResourceRequest,errorResponse:android.webkit.WebResourceResponse) {
                if(disposed) return
                if(request.isForMainFrame) fail("Ana sayfa HTTP "+errorResponse.statusCode+". Yenile veya Tarayıcı.")
                else resourceErrors++
            }
            override fun onReceivedSslError(view:android.webkit.WebView,handler:android.webkit.SslErrorHandler,error:android.net.http.SslError) {
                handler.cancel()
                fail("Güvenli bağlantı doğrulanamadı. Sertifika hatası.")
            }
        }
        web.setDownloadListener { _,_,_,_,_ -> toast("Bu oynatıcıda dosya indirme kapalı.") }
        dialog.setContentView(layout)
        dialog.setCancelable(true)
        // Handle TV remote navigation before the WebView can consume menu keys.
        dialog.setOnKeyListener { _,key,event ->
            val index=buttons.indexOfFirst { it.hasFocus() }
            val released=event.action==KeyEvent.ACTION_UP && !event.isCanceled
            when {
                key==KeyEvent.KEYCODE_BACK -> {
                    if(released) dialog.dismiss()
                    true
                }
                index>=0 && key in listOf(KeyEvent.KEYCODE_DPAD_LEFT,KeyEvent.KEYCODE_DPAD_RIGHT,
                    KeyEvent.KEYCODE_DPAD_UP,KeyEvent.KEYCODE_DPAD_DOWN,KeyEvent.KEYCODE_DPAD_CENTER,
                    KeyEvent.KEYCODE_ENTER,KeyEvent.KEYCODE_NUMPAD_ENTER) -> {
                    if(released) when(key) {
                        KeyEvent.KEYCODE_DPAD_LEFT -> buttons[(index+buttons.size-1)%buttons.size].requestFocus()
                        KeyEvent.KEYCODE_DPAD_RIGHT -> buttons[(index+1)%buttons.size].requestFocus()
                        KeyEvent.KEYCODE_DPAD_UP -> buttons[index].requestFocus()
                        KeyEvent.KEYCODE_DPAD_DOWN -> if(finished && !failed) web.requestFocus() else buttons[index].requestFocus()
                        else -> buttons[index].performClick()
                    }
                    true
                }
                index<0 && key==KeyEvent.KEYCODE_DPAD_UP -> {
                    if(released) reload.requestFocus()
                    true
                }
                !web.hasFocus() && index<0 && key in listOf(KeyEvent.KEYCODE_DPAD_LEFT,KeyEvent.KEYCODE_DPAD_RIGHT,
                    KeyEvent.KEYCODE_DPAD_DOWN,KeyEvent.KEYCODE_DPAD_CENTER,KeyEvent.KEYCODE_ENTER) -> {
                    if(released) reload.requestFocus()
                    true
                }
                else -> false
            }
        }
        dialog.setOnDismissListener {
            disposed=true
            timer.removeCallbacksAndMessages(null)
            if(officialLiveDialog===dialog) officialLiveDialog=null
            web.stopLoading()
            web.onPause()
            (web.parent as? ViewGroup)?.removeView(web)
            web.destroy()
            if(resumed) scheduleSaver()
        }
        officialLiveDialog=dialog
        dialog.show()
        dialog.window?.setLayout(-1,-1)
        loadPlayer()
        reload.requestFocus()
        reload.post { if(!disposed && dialog.isShowing) reload.requestFocus() }
    }
    private fun aiPublisherDirectories() {
        if(!aiEnabled) return
        val directories=listOf(
            "Avrupa • EBU" to "https://www.ebu.ch/about/members",
            "Asya ve Pasifik • ABU" to "https://www.abu.org.my/membership-2/",
            "Afrika • AUB" to "https://www.uar-aub.africa/aub-presentation/",
            "Latin Amerika • Red TAL" to "https://www.redtal.tv/en/",
            "Orta Doğu ve Kuzey Afrika • ASBU" to "https://www.asbu.net/en/34/members"
        )
        AlertDialog.Builder(this).setTitle("Resmî yayıncı rehberleri")
            .setItems(directories.map { it.first }.toTypedArray()) { _,index ->
                val (label,address)=directories[index]
                AlertDialog.Builder(this).setTitle(label)
                    .setMessage("Yayıncı kuruluşlarını tanımak için resmî başvuru sayfası. M3U kaynağı değildir ve yayın kullanım izni sağlamaz.\n\n"+address)
                    .setPositiveButton("Resmî sayfayı aç") { _,_ ->
                        runCatching {
                            startActivity(Intent(Intent.ACTION_VIEW,android.net.Uri.parse(address)))
                        }.onFailure { toast("Tarayıcı bulunamadı; adresi başka cihazda açabilirsiniz.") }
                    }.setNegativeButton("Geri") { _,_ -> aiPublisherDirectories() }.show()
            }.setNegativeButton(if(aiEnabled) "Geri" else "Kapat") { _,_ -> if(aiEnabled) aiCatalogMenu() }.show()
    }
    private fun aiWebSettings() {
        if(!aiEnabled) return
        val box=LinearLayout(this).apply { orientation=LinearLayout.VERTICAL; setPadding(dp(16),0,dp(16),0) }
        val key=input("Mevcut Brave Search API anahtarı (isteğe bağlı)").apply {
            inputType=android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_VARIATION_PASSWORD
            setText(webSearchKey)
        }
        val domains=input("İzinli yayıncı alanları: virgülle ayır").apply { setText(aiDomains().joinToString(",")) }
        box.addView(key); box.addView(domains)
        AlertDialog.Builder(this).setTitle("Web kaynak keşfi (isteğe bağlı)").setView(box)
            .setMessage("Varsa kendi web arama API anahtarınızı girin. Anahtar kaydedilmez. Yalnızca kullanım iznini doğruladığınız yayıncı alanları aranır; yeni adresler ayrıca onaylanır. Anahtar boşsa kataloglar çalışmaya devam eder.")
            .setPositiveButton("Kaydet") { _,_ ->
                val entries=domains.text.toString().split(',',';',' ').map { it.trim().lowercase(Locale.ROOT) }.filter { it.isNotEmpty() }.toSet()
                val hostPattern=Regex("^[a-z0-9](?:[a-z0-9.-]*[a-z0-9])?\\.[a-z]{2,}$")
                if(entries.size>8 || entries.any { !hostPattern.matches(it) || it.contains("..") }) toast("En fazla 8 geçerli yayıncı alanı girin")
                else { aiPrefs.edit().putStringSet("publisher_domains",entries).apply(); webSearchKey=key.text.toString().trim(); toast("Web keşif ayarı güncellendi") }
            }.setNegativeButton("İptal",null).show()
    }
    private fun aiDiscoverCatalogs(command:AiCommand,catalogs:List<AiCatalog>,domains:Set<String>):Pair<List<AiSource>,Int> {
        val out=LinkedHashMap<String,AiSource>(); var failures=0
        for(catalog in catalogs) {
            try {
                if(catalog.mode=="approved_extra") {
                    val extra=aiExtraCandidates.firstOrNull { it.url==catalog.address } ?: continue
                    if(extra.country=="ALL" || extra.country==command.country) {
                        // Use the same catalog provider's public repository file.
                        // Keep the already approved catalog identity in preferences.
                        val address=if(extra.name=="M3UPT")
                            "https://raw.githubusercontent.com/LITUATUI/M3UPT/main/M3U/M3UPT.m3u"
                            else extra.url
                        out[address]=AiSource("ALL",address)
                    }
                } else if(catalog.mode=="template") {
                    val resolved=catalog.address.replace("{cc}",command.country.lowercase(Locale.ROOT)).replace("{CC}",command.country)
                    val u=m3uAddress(resolved) ?: continue
                    out[u]=AiSource(command.country,u)
                } else if(catalog.mode=="json") {
                    val address=safeSourceUrl(catalog.address) ?: continue
                    val req=okhttp3.Request.Builder().url(address).get().build()
                    val text=sourceClient.newCall(req).execute().use { aiReadBody(it,1024*1024) }
                    val arr=if(text.trimStart().startsWith("[")) JSONArray(text) else JSONObject(text).getJSONArray("sources")
                    val originalDomain=URL(address).host.lowercase(Locale.ROOT)
                    for(i in 0 until minOf(arr.length(),1000)) {
                        val row=arr.optJSONObject(i) ?: continue
                        val cc=row.optString("country").uppercase(Locale.ROOT)
                        if(cc!=command.country && cc!="ALL") continue
                        val url=safeSourceUrl(row.optString("url")) ?: continue
                        if(!approvedPublisher(url,domains+originalDomain)) continue
                        out[url]=AiSource(cc,url)
                        if(out.size>=60) break
                    }
                }
            } catch(e:Exception) { failures++ }
            if(out.size>=60) break
        }
        return out.values.toList() to failures
    }
    private fun aiWebDiscover(command:AiCommand,key:String,domains:Set<String>,page:Int,maxDomains:Int=8):Pair<List<AiSource>,Int> {
        if(key.isBlank() || domains.isEmpty()) return emptyList<AiSource>() to 0
        val country=Locale("",command.country).getDisplayCountry(Locale.ENGLISH)
        val searchGroups=mapOf("yerel" to "local","ulusal" to "national","belgesel" to "documentary","film" to "movie","dizi" to "series","çocuk" to "children","spor" to "sports","haber" to "news")
        val categories=command.groups.mapNotNull { searchGroups[it] }.sorted()
        val group=categories.getOrNull(page%categories.size.coerceAtLeast(1)).orEmpty()
        val result=LinkedHashMap<String,AiSource>(); var errors=0
        val hosts=domains.sorted().let { all -> val start=page%all.size; (all.drop(start)+all.take(start)).take(maxDomains) }
        for(host in hosts) {
            val query="site:$host \"$country\" $group official public channel M3U playlist"
            val payload=JSONObject().put("q",query).put("country","ALL").put("count",10).put("offset",(page/categories.size.coerceAtLeast(1))%10).put("safesearch","strict")
            val req=okhttp3.Request.Builder().url("https://api.search.brave.com/res/v1/web/search")
                .header("X-Subscription-Token",key)
                .post(payload.toString().toRequestBody("application/json; charset=utf-8".toMediaType())).build()
            try {
                val json=JSONObject(sourceClient.newCall(req).execute().use { aiReadBody(it,1024*1024) })
                val rows=json.optJSONObject("web")?.optJSONArray("results") ?: continue
                for(i in 0 until rows.length()) {
                    val row=rows.optJSONObject(i) ?: continue
                    val url=m3uAddress(row.optString("url")) ?: continue
                    if(!approvedPublisher(url,domains)) continue
                    // Reject clearly adult-labeled candidates even when returned by a trusted domain.
                    val metadata=aiNormalize(row.optString("title")+" "+row.optString("description")+" "+url)
                    if(Regex("(?i)(18\\+|\\bxxx\\b|\\badult\\b|porn|erotik|yetiskin)").containsMatchIn(metadata)) continue
                    result[url]=AiSource(command.country,url)
                }
            } catch(e:Exception) { errors++ }
            if(result.size>=24) break
        }
        return result.values.take(24) to errors
    }
    private fun aiSourceHash(url:String):String {
        val digits="0123456789abcdef"
        val bytes=java.security.MessageDigest.getInstance("SHA-256").digest(url.toByteArray(Charsets.UTF_8))
        return buildString(64) { for(byte in bytes) { val v=byte.toInt() and 255; append(digits[v ushr 4]); append(digits[v and 15]) } }
    }
    private fun aiSourceHistory():MutableMap<String,Long> = runCatching {
        val j=JSONObject(aiPrefs.getString("source_history","{}") ?: "{}")
        j.keys().asSequence().associateWith { j.optLong(it,0) }.toMutableMap()
    }.getOrDefault(mutableMapOf())
    private fun aiSaveHistory(history:Map<String,Long>) {
        val j=JSONObject(); history.entries.sortedByDescending { it.value }.take(1500).forEach { j.put(it.key,it.value) }
        aiPrefs.edit().putString("source_history",j.toString()).apply()
    }

    private fun aiNormalize(s:String):String = java.text.Normalizer.normalize(s.lowercase(Locale.ROOT).replace('ı','i'),java.text.Normalizer.Form.NFD)
        .replace(Regex("\\p{M}+"),"")
    private fun aiCategory(value:String):String? {
        val normalized=aiNormalize(value)
        if(Regex("(^|[^a-z0-9])(18\\+|xxx|adult|porn|erotik|yetiskin)([^a-z0-9]|$)").containsMatchIn(normalized)) return null
        val words=normalized.split(Regex("[^a-z0-9]+")).toSet()
        return when {
            words.any { it in setOf("local","regional","yerel") } -> "yerel"
            words.any { it in setOf("documentary","documentaries","belgesel") } -> "belgesel"
            words.any { it in setOf("movies","movie","film","sinema") } -> "film"
            words.any { it in setOf("series","dizi") } -> "dizi"
            words.any { it in setOf("kids","children","cocuk") } -> "çocuk"
            words.any { it in setOf("sports","sport","spor") } -> "spor"
            words.any { it in setOf("news","haber") } -> "haber"
            words.any { it in setOf("national","general","ulusal") } -> "ulusal"
            else -> null
        }
    }
    private fun aiReadBody(response:okhttp3.Response,limit:Int):String {
        if(!response.isSuccessful) throw HttpFailure(response.code)
        val body=response.body ?: error("Boş yanıt")
        return body.charStream().use { reader ->
            val out=StringBuilder(); val buffer=CharArray(4096)
            while(true) { val n=reader.read(buffer); if(n<0) break; if(out.length+n>limit) throw ListLimit(); out.append(buffer,0,n) }
            out.toString()
        }
    }
    // Only the local PocketPal connection uses these timeouts; existing playlist clients are unchanged.
    private val pocketClient by lazy { aiClient.newBuilder()
        .proxy(java.net.Proxy.NO_PROXY)
        .connectTimeout(10,java.util.concurrent.TimeUnit.SECONDS)
        .readTimeout(120,java.util.concurrent.TimeUnit.SECONDS)
        .callTimeout(130,java.util.concurrent.TimeUnit.SECONDS).build() }
    private class PocketPhaseFailure(val phase:String,cause:Exception):java.io.IOException(cause)
    private fun <T> pocketPhase(phase:String, action:()->T):T = try { action() } catch(e:Exception) { throw PocketPhaseFailure(phase,e) }
    private class PocketModelMissing:java.io.IOException()
    private class PocketReplyInvalid:java.io.IOException()
    private class PocketAmbiguousCountry:java.io.IOException()
    private class PocketUnsupportedCommand:java.io.IOException()
    // Explicit words in the original request take precedence over small-model guesses.
    private val aiCountryAliases by lazy {
        val names=mutableListOf<Pair<String,String>>()
        for(code in codes) {
            val locale=Locale("",code)
            listOf(countryName(code),locale.getDisplayCountry(tr),locale.getDisplayCountry(Locale.ENGLISH))
                .map { aiNormalize(it).trim() }.filter { it.length>=3 }.distinct()
                .forEach { names.add(it to code) }
        }
        names.addAll(listOf("deutschland" to "DE","amerika" to "US","united states of america" to "US",
            "usa" to "US","abd" to "US","birlesik krallik" to "GB","uk" to "GB","ingiltere" to "GB",
            "turkey" to "TR","turkiye" to "TR","czech republic" to "CZ"))
        names.distinct()
    }
    private fun aiExplicitCountries(command:String):Set<String> {
        val normalized=aiNormalize(command)
        val explicit=Regex("""\(([A-Za-z]{2})\)""").findAll(command)
            .map { it.groupValues[1].uppercase(Locale.ROOT) }.filter { it in codes }.toMutableSet()
        val leading=Regex("""^([A-Z]{2})(?=\s|:|$)""").find(command.trim())?.groupValues?.get(1)
        if(leading!=null && leading in codes && leading!="VE") explicit.add(leading)
        val matches=mutableListOf<Pair<IntRange,String>>()
        for((alias,code) in aiCountryAliases) {
            val pattern=Regex("(?<![a-z0-9])"+Regex.escape(alias)+"(?:nin|nun|in|un)?(?![a-z0-9])")
            pattern.findAll(normalized).forEach { matches.add(it.range to code) }
        }
        // Prefer complete country names over overlapping shorter ones, e.g. South Korea.
        val ordered=matches.sortedByDescending { it.first.last-it.first.first }
        val accepted=mutableListOf<Pair<IntRange,String>>()
        for(match in ordered) {
            if(accepted.none { it.first.first<=match.first.first && it.first.last>=match.first.last && it.first!=match.first })
                accepted.add(match)
        }
        explicit.addAll(accepted.map { it.second })
        return explicit
    }
    private fun aiExplicitGroups(command:String):Set<String>? {
        val words=aiNormalize(command).split(Regex("[^a-z0-9]+")).filter { it.isNotEmpty() }.toSet()
        // Negative or exclusion commands are left to the model and editable confirmation.
        if(words.any { it in setOf("haric","disinda","olmasin","istemedigim","istemiyorum","degil","except","without","exclude","not") }) return null
        val allRequested=words.any { it in setOf("tum","butun","hepsi","all") }
        val allCategories=Regex("(?<![a-z0-9])(?:tum|butun|all)\\s+(?:kategoriler[a-z]*|categories)(?![a-z0-9])").containsMatchIn(aiNormalize(command))
        val groups=linkedSetOf<String>()
        val suffixes=listOf("","lar","ler","lari","leri","larini","lerini","i","u")
        val stems=mapOf("yerel" to listOf("yerel","local","regional","bolgesel"),
            "ulusal" to listOf("ulusal","national"),"belgesel" to listOf("belgesel","documentary","documentaries"),
            "film" to listOf("film","sinema","movie","movies","films"),"dizi" to listOf("dizi","series"),
            "çocuk" to listOf("cocuk","kids","children"),"spor" to listOf("spor","sport","sports"),
            "haber" to listOf("haber","news"))
        for((group,aliases) in stems) {
            if(aliases.any { alias -> suffixes.any { suffix -> alias+suffix in words } }) groups.add(group)
        }
        if(allCategories || (allRequested && groups.isEmpty())) return aiGroups.toSet()
        return groups.takeIf { it.isNotEmpty() }
    }
    private fun pocketRequest(url:String,key:String):okhttp3.Request.Builder {
        val builder=okhttp3.Request.Builder().url(url)
        if(key.isNotEmpty()) builder.header("Authorization","Bearer $key")
        return builder
    }
    private fun pocketModel(endpoint:String,key:String):String? {
        val url=endpoint.removeSuffix("/chat/completions")+"/models"
        return pocketClient.newCall(pocketRequest(url,key).get().build()).execute().use { response ->
            // Older compatible servers may not expose the optional model listing.
            if(response.code==404 || response.code==405) return@use null
            val body=aiReadBody(response,256*1024)
            val data=try { JSONObject(body).getJSONArray("data") } catch(e:org.json.JSONException) { throw PocketReplyInvalid() }
            (0 until data.length()).mapNotNull { data.optJSONObject(it)?.optString("id")?.takeIf { id -> id.isNotBlank() } }
                .firstOrNull() ?: throw PocketModelMissing()
        }
    }
    private fun pocketErrorMessage(error:Throwable?):String = when(error) {
        is PocketPhaseFailure -> error.phase+": "+pocketErrorMessage(error.cause)
        is PocketSecretUnavailable -> "Kayıtlı API anahtarı okunamadı. PocketPal bağlantı ayarından yeniden girin."
        is PocketModelMissing -> "Sunucuya ulaşıldı ancak kullanılabilir model bulunamadı. Tablette Qwen modelini etkinleştirin."
        is PocketAmbiguousCountry -> "Komutta birden fazla ülke bulundu. Bir seferde tek ülke belirtin."
        is PocketUnsupportedCommand -> "Yalnızca desteklenen genel TV kategorileri için arama yapın."
        is PocketReplyInvalid, is org.json.JSONException -> "Sunucu yanıt verdi ancak ülke ve kategori bilgileri okunamadı. Kısa bir komut deneyin: Almanya haber."
        is HttpFailure -> when(error.status) {
            401,403 -> "Sunucu API anahtarını kabul etmedi (HTTP ${error.status}). PocketPal anahtarını kontrol edin."
            400,422 -> "Sunucu isteği kabul etmedi (HTTP ${error.status}). Model veya istek biçimi kontrol edilmeli."
            404 -> "PocketPal API adresi bulunamadı (HTTP 404). Sunucu adresini kontrol edin."
            429 -> "Sunucu meşgul (HTTP 429). Diğer AI işlemi bitince tekrar deneyin."
            503 -> "PocketPal hazır değil (HTTP 503). Modelin yüklü olduğunu kontrol edin."
            else -> "PocketPal sunucu hatası: HTTP ${error.status}."
        }
        is java.net.SocketTimeoutException -> "PocketPal zamanında yanıt vermedi. Tablet modeli veya diğer AI işlemleri meşgul olabilir."
        is java.net.ConnectException, is java.net.NoRouteToHostException, is java.net.UnknownHostException -> "Mi Box, PocketPal sunucusuna ulaşamadı. IP adresini, Wi-Fi bağlantısını ve sunucuyu kontrol edin."
        is javax.net.ssl.SSLException -> "PocketPal güvenli bağlantısı doğrulanamadı."
        is ListLimit -> "PocketPal yanıtı izin verilen boyutu aştı."
        is java.io.IOException -> "PocketPal ile iletişim kesildi. Modelin ve sunucunun açık olduğunu kontrol edin."
        else -> "PocketPal isteği işlenemedi. Bağlantı ayarlarını ve modeli kontrol edin."
    }
    private fun aiGlobalRequested(command:String):Boolean {
        val normalized=aiNormalize(command)
        return Regex("(?<![a-z0-9])(?:tum dunya|butun dunya|dunya geneli[a-z]*|dunya capinda|dunya ulkeleri[a-z]*|tum ulkeler[a-z]*|butun ulkeler[a-z]*|worldwide|all countries|global)(?![a-z0-9])").containsMatchIn(normalized)
    }
    // Interpret only recognized scope, category and neutral request words locally.
    // Unrecognized qualifiers and exclusions retain the existing AI confirmation path.
    private fun aiLocalCountryCommand(command:String):AiCommand? {
        val normalized=aiNormalize(command).trim()
        val countries=aiExplicitCountries(command)
        val global=aiGlobalRequested(command)
        if(countries.size>1 || (global && countries.isNotEmpty())) return null
        val scope=if(global) "ALL" else countries.singleOrNull() ?: return null
        var rest=normalized
        if(global) {
            rest=rest.replace(Regex("(?<![a-z0-9])(?:tum dunya|butun dunya|dunya geneli[a-z]*|dunya capinda|dunya ulkeleri[a-z]*|tum ulkeler[a-z]*|butun ulkeler[a-z]*|worldwide|all countries|global)(?![a-z0-9])")," ")
        } else {
            for((alias,code) in aiCountryAliases.sortedByDescending { it.first.length }) {
                if(code==scope) rest=rest.replace(Regex("(?<![a-z0-9])"+Regex.escape(alias)+"(?:nin|nun|in|un)?(?![a-z0-9])")," ")
            }
            rest=rest.replace(Regex("(?<![a-z0-9])"+scope.lowercase(Locale.ROOT)+"(?![a-z0-9])")," ")
        }
        val words=rest.split(Regex("[^a-z0-9]+")).filter { it.isNotEmpty() }
        val neutral=setOf("simdi","bana","lutfen","bul","ara","goster","listele","getir","ve","ile","tv","televizyon","kanal","kanallar","kanallari","kanallarini","yayin","yayinlari","yayinlarini","kategori","kategoriler","kategorileri","tum","butun","hepsi","all","nin","nun","in","un","daki","deki","ulkelere","gore")
        if(words.any { it !in neutral && aiExplicitGroups(it)==null }) return null
        val groups=aiExplicitGroups(command) ?: aiGroups.toSet()
        return AiCommand(scope,groups)
    }
    // FINAL 145: new multi-scope commands are a read-only review of existing
    // exact, previously reviewed candidates. No network, download, export,
    // playback, database write or new source permission is granted here.
    private data class AiLocalReview(
        val countries:Set<String>?, val scopeLabel:String,
        val groups:Set<String>, val minHeight:Int?
    )
    private val aiReviewGroups=setOf("haber","belgesel","eğitim","yerel","ulusal")
    // Only country codes represented in the existing reviewed candidate table.
    // This is not a global country directory or a claim of coverage.
    private val aiReviewRegions=linkedMapOf(
        "kuzey amerika" to ("Kuzey Amerika" to setOf("US","CA","MX")),
        "guney amerika" to ("Güney Amerika" to emptySet<String>()),
        "avrupa" to ("Avrupa" to setOf("DE","FR","GB","AT","RO")),
        "asya" to ("Asya" to setOf("JP","KR")),
        "afrika" to ("Afrika" to emptySet<String>()),
        "okyanusya" to ("Okyanusya" to setOf("AU")),
        "antarktika" to ("Antarktika" to emptySet<String>())
    )
    private fun aiRegionPattern(alias:String)=Regex("(?<![a-z0-9])"+Regex.escape(alias)+"(?:daki|deki|nin|nun|in|un)?(?![a-z0-9])")
    private fun aiReviewRegionKeys(command:String):List<String> {
        val normalized=aiNormalize(command)
        return aiReviewRegions.keys.filter { aiRegionPattern(it).containsMatchIn(normalized) }
    }
    private fun aiReviewQuality(command:String):Set<Int> {
        var s=aiNormalize(command)
        val heights=linkedSetOf<Int>()
        val aliases=linkedMapOf(2160 to "(?:4k|uhd|2160p)",1080 to "(?:full[ -]?hd|fhd|1080p)",720 to "(?:hd|720p)")
        for((h,alias) in aliases) {
            val pattern=Regex("(?<![a-z0-9])"+alias+"(?![a-z0-9])")
            if(pattern.containsMatchIn(s)) { heights.add(h); s=s.replace(pattern," ") }
        }
        return heights
    }
    private fun aiEducationRequested(command:String)=Regex("(?<![a-z0-9])egitim(?:i|ler|leri)?(?![a-z0-9])").containsMatchIn(aiNormalize(command))
    private fun aiBlockedCommand(command:String)=Regex("(^|[^a-z0-9])(18\\+|xxx|adult|porn[a-z]*|erotik|yetiskin[a-z]*)([^a-z0-9]|$)").containsMatchIn(aiNormalize(command))
    private fun aiExclusionCommand(command:String)=Regex("(?<![a-z0-9])(?:haric|disinda|olmasin|istemiyorum|istemedigim|degil|without|except|exclude|not)(?![a-z0-9])").containsMatchIn(aiNormalize(command))
    private fun aiNeedsLocalReview(command:String):Boolean {
        val s=aiNormalize(command)
        val marked=Regex("(?<![a-z0-9])(?:kayitli[a-z]*|izinli[a-z]*|onayli[a-z]*|mevcut|olculen|dogrulanmis|kalite[a-z]*)(?![a-z0-9])").containsMatchIn(s)
        return marked || aiExplicitCountries(command).size>1 ||
            aiReviewRegionKeys(command).isNotEmpty() || aiReviewQuality(command).isNotEmpty() || aiEducationRequested(command)
    }
    private fun aiParseLocalReview(command:String):AiLocalReview {
        if(aiBlockedCommand(command) || aiExclusionCommand(command)) throw PocketUnsupportedCommand()
        var rest=aiNormalize(command)
        val regions=aiReviewRegionKeys(command)
        for(region in regions) rest=rest.replace(aiRegionPattern(region)," ")
        val countries=aiExplicitCountries(if(regions.isEmpty()) command else rest)
        val global=aiGlobalRequested(command)
        if((global && (regions.isNotEmpty() || countries.isNotEmpty())) ||
            (regions.isNotEmpty() && countries.isNotEmpty())) throw PocketAmbiguousCountry()
        if(!global && regions.isEmpty() && countries.isEmpty())
            throw IllegalArgumentException("Ülke, kıta veya tüm dünya belirtin.")
        val selected:Set<String>? = when {
            global -> null
            regions.isNotEmpty() -> regions.flatMap { aiReviewRegions.getValue(it).second }.toSet()
            else -> countries
        }
        val scope=when {
            global -> "Dünya geneli"
            regions.isNotEmpty() -> regions.joinToString(", ") { aiReviewRegions.getValue(it).first }
            else -> countries.sorted().joinToString(", ") { countryName(it) }
        }
        // Remove scope phrases before reading categories: "tüm dünya" must
        // not be interpreted as "all categories".
        val globalPattern=Regex("(?<![a-z0-9])(?:tum dunya|butun dunya|dunya geneli[a-z]*|dunya capinda|dunya ulkeleri[a-z]*|tum ulkeler[a-z]*|butun ulkeler[a-z]*|worldwide|all countries|global)(?![a-z0-9])")
        rest=rest.replace(globalPattern," ")
        for((alias,code) in aiCountryAliases.sortedByDescending { it.first.length }) {
            if(code in countries) rest=rest.replace(Regex("(?<![a-z0-9])"+Regex.escape(alias)+"(?:nin|nun|in|un)?(?![a-z0-9])")," ")
        }
        for(code in countries) rest=rest.replace(Regex("(?<![a-z0-9])"+code.lowercase(Locale.ROOT)+"(?![a-z0-9])")," ")
        val allPattern=Regex("(?<![a-z0-9])(?:tum|butun|all)\\s+(?:kategoriler[a-z]*|categories)(?![a-z0-9])")
        val allCategories=allPattern.containsMatchIn(rest)
        rest=rest.replace(allPattern," ")
        val categoryText=rest.replace(Regex("(?<![a-z0-9])(?:tum|butun|hepsi|all)(?![a-z0-9])")," ")
        val requested=aiExplicitGroups(categoryText).orEmpty().toMutableSet()
        if(aiEducationRequested(categoryText)) requested.add("eğitim")
        if(requested.any { it !in aiReviewGroups })
            throw IllegalArgumentException("Kayıt incelemesi için haber, belgesel, eğitim, yerel veya ulusal kategorilerini seçin.")
        val groups=if(allCategories || requested.isEmpty()) aiReviewGroups else requested
        val quality=aiReviewQuality(command)
        if(quality.size>1) throw IllegalArgumentException("Bir minimum görüntü kalitesi belirtin.")
        // Only recognized report words/filters may be ignored. Unknown
        // language, access, playback or other constraints fail closed.
        rest=rest.replace(Regex("(?<![a-z0-9])(?:full[ -]?hd|fhd|1080p|hd|720p|4k|uhd|2160p)(?![a-z0-9])")," ")
        rest=rest.replace(Regex("(?<![a-z0-9])(?:tekrarlanan|mukerrer)\\s+kayitlari\\s+(?:gosterme|ayikla)(?![a-z0-9])")," ")
        val neutral=setOf("simdi","bana","lutfen","bul","ara","goster","listele","getir","ve","ile","tv","televizyon","kanal","kanallar","kanallari","kanallarini","yayin","yayinlari","yayinlarini","kategori","kategoriler","kategorileri","tum","butun","hepsi","all","kayitli","izinli","onayli","mevcut","kayitlari","kayitlar","kayit","nin","nun","in","un","daki","deki","ulkeye","ulkelere","gore","olarak","en","az","uzeri","olanlari","olan","minimum","cozunurluk","kalite","kalitesinde","olculen","dogrulanmis")
        val words=rest.split(Regex("[^a-z0-9]+")).filter { it.isNotEmpty() }
        if(words.any { it !in neutral && aiExplicitGroups(it)==null && !aiEducationRequested(it) })
            throw IllegalArgumentException("Komutta desteklenmeyen ek filtre var. Ülke/kıta, kategori ve isteğe bağlı minimum çözünürlük belirtin.")
        return AiLocalReview(selected,scope,groups,quality.singleOrNull())
    }
    private fun aiLocalReviewReport(command:String) {
        if(!aiEnabled) return
        val plan=try { aiParseLocalReview(command) } catch(e:Exception) {
            val message=when(e) {
                is PocketAmbiguousCountry -> "Dünya geneli, kıta veya ülke listesinden yalnızca bir kapsam seçin."
                is PocketUnsupportedCommand -> "Bu komut desteklenen kayıt incelemesi kapsamında değil."
                else -> e.message ?: "Komut okunamadı."
            }
            AlertDialog.Builder(this).setTitle("Komut kontrolü").setMessage(message).setPositiveButton("Tamam",null).show()
            return
        }
        aiLocalReviewReport(plan)
    }
    private fun aiLocalReviewReport(plan:AiLocalReview) {
        if(!aiEnabled) return
        aiBusy=true
        val progress=importStatus("Kayıtlar yerel olarak inceleniyor…")
        Thread {
            val started=android.os.SystemClock.elapsedRealtime()
            val report=runCatching {
                val allowed=manualScannerApproved().values.filter { c ->
                    (plan.countries==null || c.country in plan.countries) && c.group in plan.groups
                }.associateBy { it.url }
                val matches=mutableListOf<Channel>()
                if(allowed.isNotEmpty()) {
                    val args=allowed.keys.toTypedArray()
                    val placeholders=args.joinToString(",") { "?" }
                    db.rawQuery("SELECT DISTINCT url FROM ch WHERE url IN ($placeholders)",args).use { rows ->
                        while(rows.moveToNext()) allowed[rows.getString(0)]?.let { matches.add(it) }
                    }
                }
                val sorted=matches.sortedWith(compareBy<Channel> { it.country }.thenBy { it.name })
                buildString {
                    append("Yöntem: Scanner tarzı hızlı yerel komut • PocketPal kullanılmadı.\n")
                    append("Kapsam: ").append(plan.scopeLabel).append("\n")
                    append("Kategori: ").append(plan.groups.sorted().joinToString(", ")).append("\n")
                    append("Önceden incelenmiş adaylarla eşleşen benzersiz kayıt: ").append(sorted.size).append("\n")
                    if(plan.minHeight!=null) {
                        append("İstenen en düşük çözünürlük: ").append(plan.minHeight).append("p\n")
                        append("Kalitesi doğrulanmış: 0\nKalitesi bilinmeyen: ").append(sorted.size).append("\n")
                        append("World TV kayıtlarında kalıcı ölçülen çözünürlük alanı bulunmadığı için bu adaylar kalite koşulunu geçmiş sayılmaz.\n")
                    } else if(sorted.isNotEmpty()) {
                        append("\n")
                        sorted.groupBy { it.country }.forEach { (cc,items) ->
                            append(countryName(cc)).append(": ").append(items.size).append("\n")
                            items.forEach { append("• ").append(it.name).append("\n") }
                        }
                    }
                    append("\nYalnızca mevcut kayıtlarla eşleşen, daha önce incelenmiş adayların özeti. Yayın izni, içerik uygunluğu veya oynatma doğrulanmadı. Yeni kaynak etkinleştirilmedi. Kanal, favori ve arşiv kayıtları değişmedi.")
                }
            }
            val elapsed=(android.os.SystemClock.elapsedRealtime()-started)/1000.0
            runOnUiThread {
                aiBusy=false
                if(!isDestroyed && !isFinishing) {
                    progress.dismiss()
                    AlertDialog.Builder(this).setTitle("Hızlı AI • Kayıt incelemesi")
                        .setMessage((report.getOrNull() ?: "Kayıtlar okunamadı. Hiçbir değişiklik yapılmadı.")+
                            "\nSüre: "+String.format(Locale.ROOT,"%.2f",elapsed)+" sn")
                        .setPositiveButton("Tamam",null).show()
                }
            }
        }.start()
    }
    // Scanner's tested country-only model contract, reused with the existing
    // World TV secure endpoint/secret handling. No model-generated URLs.
    private fun pocketShortCountry(endpoint:String,key:String,command:String,requireModel:Boolean=false):String {
        val model=pocketPhase("Model listesi") { pocketModel(endpoint,key) }
        if(requireModel && model==null) throw PocketModelMissing()
        val messages=JSONArray()
            .put(JSONObject().put("role","system").put("content","Identify the country in the user text. Return only its ISO 3166-1 alpha-2 code, or UNKNOWN. Example: Meksika -> MX."))
            .put(JSONObject().put("role","user").put("content",command))
        val payload=JSONObject().put("messages",messages).put("temperature",0).put("max_tokens",12).put("stream",false)
        if(model!=null) payload.put("model",model)
        val request=pocketRequest(endpoint,key).post(payload.toString().toRequestBody("application/json; charset=utf-8".toMediaType())).build()
        val raw=pocketPhase("Kısa model yanıtı") { pocketClient.newCall(request).execute().use { aiReadBody(it,256*1024) } }
        val code=JSONObject(raw).getJSONArray("choices").getJSONObject(0).getJSONObject("message").getString("content").trim().uppercase(Locale.ROOT)
        if(code !in codes) throw PocketReplyInvalid()
        return code
    }
    private fun aiInterpret(endpoint:String,key:String,command:String):AiCommand {
        if(aiBlockedCommand(command) || aiExclusionCommand(command)) throw PocketUnsupportedCommand()
        val explicitCountries=aiExplicitCountries(command)
        if(explicitCountries.size>1 || aiGlobalRequested(command)) throw PocketAmbiguousCountry()
        // Complex qualifiers are handled by the read-only local review path.
        // A short country reply must not silently discard an unknown category.
        val groups=aiExplicitGroups(command) ?: throw PocketReplyInvalid()
        val code=pocketShortCountry(endpoint,key,command)
        val explicit=explicitCountries.singleOrNull()
        if(explicit!=null && explicit!=code) throw PocketReplyInvalid()
        return AiCommand(code,groups)
    }
    private fun pocketConnectionTest() {
        if(!aiEnabled) return
        if(aiBusy) { toast("AI işlemi devam ediyor"); return }
        val endpoint=aiEndpoint(aiPrefs.getString("endpoint", "").orEmpty())
        if(endpoint==null) { aiSettings(); return }
        aiBusy=true
        val progress=importStatus("PocketPal kısa model testi…")
        Thread {
            val started=android.os.SystemClock.elapsedRealtime()
            val result=runCatching {
                val key=pocketReadSecret(endpoint)
                val code=pocketShortCountry(endpoint,key,"Meksika",requireModel=true)
                if(code=="MX") "AI bağlantısı başarılı. Model testi: MX." else "Model yanıt verdi ancak beklenen ülke kodu alınamadı."
            }
            val elapsed=(android.os.SystemClock.elapsedRealtime()-started)/1000.0
            runOnUiThread {
                aiBusy=false
                if(!isDestroyed && !isFinishing) {
                    progress.dismiss()
                    AlertDialog.Builder(this).setTitle("PocketPal bağlantı testi")
                        .setMessage((result.getOrNull() ?: pocketErrorMessage(result.exceptionOrNull()))+"\nSüre: "+String.format(Locale.ROOT,"%.1f",elapsed)+" sn")
                        .setPositiveButton("Tamam",null).show()
                }
            }
        }.start()
    }
    // FINAL 146: Scanner #194 shared, read-only channel-name directory.
    // This path reads channel metadata only; it never resolves or opens streams,
    // changes saved records, or invokes playlist import/export.
    private var aiDirectory146Cache:JSONArray?=null
    private var aiDirectory146CacheAt=0L

    private fun aiDirectory146Metadata():JSONArray {
        val now=android.os.SystemClock.elapsedRealtime()
        aiDirectory146Cache?.let { if(now-aiDirectory146CacheAt<300000L) return it }
        val connection=URL("https://iptv-org.github.io/api/channels.json").openConnection() as javax.net.ssl.HttpsURLConnection
        connection.connectTimeout=15000
        connection.readTimeout=20000
        connection.instanceFollowRedirects=false
        connection.useCaches=false
        try {
            if(connection.responseCode!=200) throw java.io.IOException("Katalog HTTP hatası: "+connection.responseCode)
            val raw=connection.inputStream.use { input ->
                java.io.ByteArrayOutputStream().use { out ->
                    val buffer=ByteArray(8192)
                    while(true) {
                        val n=input.read(buffer)
                        if(n<0) break
                        if(out.size()+n>32*1024*1024) throw java.io.IOException("Katalog boyutu sınırı")
                        out.write(buffer,0,n)
                    }
                    out.toString("UTF-8")
                }
            }
            val rows=JSONArray(raw)
            aiDirectory146Cache=rows
            aiDirectory146CacheAt=android.os.SystemClock.elapsedRealtime()
            return rows
        } finally {
            connection.disconnect()
        }
    }

    private fun showAiDirectory146(
        plan:CommonAiCatalog146.CommonAiCommand,
        data:CommonAiCatalog146.AiDirectoryResult,
        seconds:Double,
        initialPage:Int=0
    ) {
        if(isFinishing || isDestroyed) return
        val body=LinearLayout(this).apply {
            orientation=LinearLayout.VERTICAL
            setPadding(dp(16),dp(8),dp(16),dp(8))
        }
        val summary=TextView(this).apply {
            text=buildString {
                append("Kapsam: ").append(plan.scope)
                append("\nBenzersiz kanal adı: ").append(data.items.size)
                append(" | Ülke: ").append(data.countries.size)
                append("\nKatalog: ").append(data.sourceSize)
                append(" | Tekrar: ").append(data.duplicates)
                append(" | Eşleşmeyen/elenen: ").append(data.excluded)
                append("\nSüre: ").append(String.format(Locale.ROOT,"%.2f",seconds)).append(" sn")
                append("\nKaynak: mevcut kanal meta veri kataloğu. Yayın izni, yaş uygunluğu ve oynatma doğrulanmış değildir. Yayın adresleri yoktur; kanal kayıtları değişmez.")
            }
        }
        body.addView(summary)
        val pageLabel=TextView(this)
        body.addView(pageLabel)
        val rows=ListView(this)
        body.addView(rows,LinearLayout.LayoutParams(-1,dp(250)))
        val nav=LinearLayout(this).apply { orientation=LinearLayout.HORIZONTAL }
        val previous=Button(this).apply { text="ÖNCEKİ" }
        val next=Button(this).apply { text="SONRAKİ" }
        nav.addView(previous,LinearLayout.LayoutParams(0,-2,1f))
        nav.addView(next,LinearLayout.LayoutParams(0,-2,1f))
        body.addView(nav)
        val pageSize=100
        val pages=maxOf(1,(data.items.size+pageSize-1)/pageSize)
        var page=initialPage.coerceIn(0,pages-1)
        fun render() {
            val from=page*pageSize
            val to=minOf(from+pageSize,data.items.size)
            val labels=ArrayList<String>()
            for(i in from until to) {
                val row=data.items[i]
                labels.add((i+1).toString()+". "+CommonAiCatalog146.CommonAiCommand.countryName(row.country)+" • "+row.name+"\n"+CommonAiCatalog146.CommonAiCommand.join(row.groups))
            }
            if(labels.isEmpty()) labels.add("Uygun eşleşme bulunamadı.")
            rows.adapter=ArrayAdapter<String>(this,android.R.layout.simple_list_item_1,labels)
            val first=if(data.items.isEmpty()) 0 else from+1
            pageLabel.text="Sayfa "+(page+1)+"/"+pages+" • "+first+"–"+to+" / "+data.items.size
            previous.isEnabled=page>0
            next.isEnabled=page+1<pages
            rows.setSelection(0)
        }
        previous.setOnClickListener { if(page>0) { page--; render() } }
        next.setOnClickListener { if(page+1<pages) { page++; render() } }
        render()
        AlertDialog.Builder(this).setTitle("AI • Kanal adları kataloğu").setView(body)
            .setNeutralButton("Kategori özeti") { _,_ ->
                val report=buildString {
                    append("Benzersiz kanal adı: ").append(data.items.size)
                    append("\nBir kanal birden fazla kategori içerebilir.\n")
                    for((g,count) in data.categoryCounts) append("\n").append(g).append(": ").append(count)
                }
                AlertDialog.Builder(this).setTitle("Kategori özeti").setMessage(report)
                    .setPositiveButton("Listeye dön") { _,_ -> showAiDirectory146(plan,data,seconds,page) }.show()
            }.setPositiveButton("Tamam",null).show()
    }

    private fun aiCommonCommand146(command:String) {
        if(!aiEnabled) return
        if(aiBusy) { toast("AI araması devam ediyor"); return }
        if(command.isEmpty() || command.length>500) {
            toast("Geçerli bir ülke veya AI komutu yazın."); return
        }
        aiBusy=true
        val progress=importStatus("AI komutu inceleniyor…")
        Thread {
            val started=android.os.SystemClock.elapsedRealtime()
            val localResult=runCatching { CommonAiCatalog146.CommonAiCommand.isStoredReview(command) }
            val local=localResult.getOrDefault(false)
            val parsed=runCatching {
                localResult.getOrThrow()
                CommonAiCatalog146.CommonAiCommand.parse(command,!local)
            }
            val plan=parsed.getOrNull()
            val found=if(plan!=null && !local) runCatching {
                CommonAiCatalog146.aiDirectorySelect(aiDirectory146Metadata(),plan)
            }.getOrNull() else null
            val elapsed=(android.os.SystemClock.elapsedRealtime()-started)/1000.0
            runOnUiThread {
                aiBusy=false
                if(isDestroyed || isFinishing) return@runOnUiThread
                progress.dismiss()
                if(plan==null) {
                    val reason=parsed.exceptionOrNull()
                    val message=if(reason is IllegalArgumentException) reason.message ?: "Komut okunamadı." else "AI komutu okunamadı."
                    AlertDialog.Builder(this).setTitle("Komut kontrolü").setMessage(message).setPositiveButton("Tamam",null).show()
                } else if(local) {
                    aiLocalReviewReport(AiLocalReview(plan.countries?.toSet(),plan.scope,plan.groups.toSet(),plan.minHeight))
                } else if(found!=null) {
                    showAiDirectory146(plan,found,elapsed)
                } else {
                    AlertDialog.Builder(this).setTitle("Katalog incelemesi")
                        .setMessage("Kanal meta veri kataloğu okunamadı. İnternet bağlantısını kontrol edip yeniden deneyin. Kanal kayıtları değişmedi.")
                        .setPositiveButton("Tamam",null).show()
                }
            }
        }.start()
    }

    // FINAL 149: Automatically read selected public playlist indexes.
    // Never visit arbitrary links from an index, follow redirects, download media,
    // trust category labels from remote rows, or accept URLs outside the shared
    // exact sender/receiver registry. Metadata lookup remains available separately.
    private data class AiM3uRead157(val matched:Set<String>,val entries:Int)
    private fun aiSourceRead149(index:String,eligible:Map<String,Channel>):AiM3uRead157 {
        val connection=URL(index).openConnection() as javax.net.ssl.HttpsURLConnection
        connection.connectTimeout=8000
        connection.readTimeout=10000
        connection.instanceFollowRedirects=false
        connection.useCaches=false
        try {
            if(connection.responseCode!=200) throw java.io.IOException("Katalog HTTP hatası: "+connection.responseCode)
            // FINAL 157: process large playlists incrementally instead of buffering the whole response.
            val maxBytes=16L*1024L*1024L
            if(connection.contentLength.toLong()>maxBytes) throw java.io.IOException("Katalog boyutu sınırı")
            val selected=LinkedHashSet<String>()
            var header=false
            var pending=false
            var rows=0
            var entries=0
            fun accept(value:String) {
                val line=value.trim().removePrefix("\uFEFF")
                if(line.isEmpty()) return
                if(!header) {
                    if(line!="#EXTM3U" && !line.startsWith("#EXTM3U ")) throw java.io.IOException("M3U başlığı yok")
                    header=true
                    return
                }
                if(line.startsWith("#EXT-X-")) throw java.io.IOException("Tekil HLS listesi")
                if(line.startsWith("#EXTINF:")) { pending=true; return }
                if(!line.startsWith("#")) {
                    if(++rows>50000) throw java.io.IOException("Katalog kayıt sınırı")
                    if(pending && (line.startsWith("https://") || line.startsWith("http://"))) entries++
                    if(pending && eligible.containsKey(line)) selected.add(line)
                    pending=false
                }
                // Non-HLS comment/metadata lines do not consume the EXTINF entry.
            }
            connection.inputStream.use { raw ->
                val limited=object:java.io.FilterInputStream(raw) {
                    private var total=0L
                    override fun read():Int {
                        val n=raw.read()
                        if(n>=0 && ++total>maxBytes) throw java.io.IOException("Katalog boyutu sınırı")
                        return n
                    }
                    override fun read(b:ByteArray,off:Int,len:Int):Int {
                        val n=raw.read(b,off,len)
                        if(n>0) {
                            total+=n
                            if(total>maxBytes) throw java.io.IOException("Katalog boyutu sınırı")
                        }
                        return n
                    }
                }
                java.io.InputStreamReader(limited,Charsets.UTF_8).use { reader ->
                    val buffer=CharArray(8192)
                    val line=StringBuilder()
                    while(true) {
                        if(Thread.currentThread().isInterrupted) throw java.io.InterruptedIOException("Katalog okuması iptal edildi")
                        val count=reader.read(buffer)
                        if(count<0) break
                        for(i in 0 until count) {
                            val ch=buffer[i]
                            if(ch=='\n' || ch=='\r') {
                                accept(line.toString())
                                line.setLength(0)
                            } else {
                                if(line.length>=65536) throw java.io.IOException("Katalog satırı sınırı")
                                line.append(ch)
                            }
                        }
                    }
                    if(line.isNotEmpty()) accept(line.toString())
                }
            }
            if(!header) throw java.io.IOException("Boş katalog")
            return AiM3uRead157(selected,entries)
        } finally { connection.disconnect() }
    }

    // FINAL 153: publisher-documented public affairs broadcasts, AI-only.
    // Exact addresses are reviewed separately; an external page cannot introduce new URLs.
    private data class AiPublisher153(val channel:Channel,val proofPage:String)
    private fun aiPublisherSources153():List<AiPublisher153> = listOf(
        AiPublisher153(Channel("Çekya Parlamentosu 1 - Genel Kurul","https://pspcr-ott-live.ssl.cdn.cra.cz/channels/ps-stream1/playlist/cze.m3u8","CZ",true,"haber"),"https://www.psp.cz/stream/1"),
        AiPublisher153(Channel("Çekya Parlamentosu 2 - Basın Toplantısı","https://pspcr-ott-live.ssl.cdn.cra.cz/channels/ps-stream2/playlist/cze.m3u8","CZ",true,"haber"),"https://www.psp.cz/stream/2"),
        AiPublisher153(Channel("Çekya Parlamentosu 3 - Komisyon / Seminer","https://pspcr-ott-live.ssl.cdn.cra.cz/channels/ps-stream3/playlist/cze.m3u8","CZ",true,"haber"),"https://www.psp.cz/stream/3"),
        AiPublisher153(Channel("Çekya Parlamentosu 4 - Komisyon / Seminer","https://pspcr-ott-live.ssl.cdn.cra.cz/channels/ps-stream4/playlist/cze.m3u8","CZ",true,"haber"),"https://www.psp.cz/stream/4"),
        AiPublisher153(Channel("Çekya Parlamentosu 5 - Komisyon / Seminer","https://pspcr-ott-live.ssl.cdn.cra.cz/channels/ps-stream5/playlist/cze.m3u8","CZ",true,"haber"),"https://www.psp.cz/stream/5"),
        AiPublisher153(Channel("RBW Regionalfernsehen","https://h056.video-stream-hosting.de/medienasa-live/_definst_/rbw_high/playlist.m3u8","DE",true,"yerel"),"https://www.rbwonline.de/rbwlivestream.php"),
        AiPublisher153(Channel("RAN1 Regionalfernsehen","https://h056.video-stream-hosting.de/medienasa-live/_definst_/ran1_high/playlist.m3u8","DE",true,"yerel"),"https://www.ran1.de/ran1livestream.php"),
        AiPublisher153(Channel("ERZ TV","https://erz.maximbroadcast.net/iptv/channel/1.m3u8?mode=segmenter","MX",true,"çocuk"),"https://www.estacionkustv.com/"),
        AiPublisher153(Channel("EkusTV Junior","https://erz.maximbroadcast.net/iptv/channel/2.m3u8","MX",true,"çocuk"),"https://www.estacionkustv.com/")
    )
    private fun aiApprovedPool153():Map<String,Channel> =
        manualScannerApproved()+aiPublisherSources153().associate { it.channel.url to it.channel }

    // A current publisher page must explicitly still contain the reviewed HTTPS address.
    // Limit metadata requests; no redirects, arbitrary page navigation, or media downloads.
    private fun aiPublisherProof153(source:AiPublisher153):Boolean {
        if(source !in aiPublisherSources153()) return false
        val conn=URL(source.proofPage).openConnection() as javax.net.ssl.HttpsURLConnection
        conn.connectTimeout=6000
        conn.readTimeout=8000
        conn.instanceFollowRedirects=false
        conn.useCaches=false
        try {
            if(conn.responseCode!=200) return false
            val maxBytes=1024*1024
            if(conn.contentLength>maxBytes) return false
            val page=conn.inputStream.use { input ->
                val bytes=java.io.ByteArrayOutputStream()
                val buffer=ByteArray(8192)
                while(true) {
                    val count=input.read(buffer)
                    if(count<0) break
                    if(count==0) continue
                    if(bytes.size()+count>maxBytes) return false
                    bytes.write(buffer,0,count)
                }
                bytes.toString("UTF-8")
            }
            return page.contains(source.channel.url)
        } finally { conn.disconnect() }
    }

    // FINAL 151: bounded, silent playback proof for existing reviewed AI candidates.
    // No arbitrary addresses, catalog additions, player/record mutations, or media saving.
    private enum class AiProbe151Result { VERIFIED, UNVERIFIED, NETWORK, TIMEOUT, HTTP_ACCESS, HTTP_OTHER, CANCELLED }

    // FINAL 155: classify the observed playback error without guessing its cause.
    // Access-denied, HTTP and decoder errors are never retried or bypassed.
    @androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
    private fun aiProbeError155(error:PlaybackException):AiProbe151Result {
        var cause:Throwable?=error
        repeat(12) {
            val current=cause ?: return@repeat
            if(current is androidx.media3.datasource.HttpDataSource.InvalidResponseCodeException) {
                return if(current.responseCode in setOf(401,403,451)) AiProbe151Result.HTTP_ACCESS
                    else AiProbe151Result.HTTP_OTHER
            }
            cause=if(current.cause===current) null else current.cause
        }
        return when(error.errorCode) {
            PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED,
            PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT -> AiProbe151Result.NETWORK
            PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS -> AiProbe151Result.HTTP_OTHER
            else -> AiProbe151Result.UNVERIFIED
        }
    }

    @androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
    private fun aiVerifyPlayback151(channel:Channel,retry:Boolean=false):AiProbe151Result {
        // This method is called only from the AI worker; never block the UI.
        check(android.os.Looper.myLooper()!=android.os.Looper.getMainLooper())
        if(aiApprovedPool153()[channel.url]!=channel) return AiProbe151Result.UNVERIFIED
        val handler=android.os.Handler(android.os.Looper.getMainLooper())
        val latch=java.util.concurrent.CountDownLatch(1)
        val outcome=java.util.concurrent.atomic.AtomicReference<AiProbe151Result>(AiProbe151Result.UNVERIFIED)
        val cancel=java.util.concurrent.atomic.AtomicBoolean(false)
        var probe:ExoPlayer?=null
        var output:androidx.media3.exoplayer.video.PlaceholderSurface?=null
        var tick:Runnable?=null
        var finished=false
        // These resources and the lifecycle checks are confined to the main looper.
        fun finish(value:AiProbe151Result) {
            if(finished) return
            finished=true
            tick?.let { handler.removeCallbacks(it) }
            outcome.set(value)
            try { runCatching { probe?.release() } }
            finally {
                probe=null
                runCatching { output?.release() }
                output=null
                latch.countDown()
            }
        }
        val start=Runnable {
            if(cancel.get() || isDestroyed || isFinishing || !resumed || player!=null) {
                finish(AiProbe151Result.CANCELLED)
            } else try {
                val deadline=android.os.SystemClock.elapsedRealtime()+(if(retry) 18000L else 15000L)
                val offscreen=androidx.media3.exoplayer.video.PlaceholderSurface.newInstanceV17(applicationContext,false)
                output=offscreen
                val load=androidx.media3.exoplayer.DefaultLoadControl.Builder()
                    .setBufferDurationsMs(2500,6000,1000,1500)
                    .setTargetBufferBytes(8*1024*1024).build()
                val p=ExoPlayer.Builder(applicationContext).setLoadControl(load).build()
                probe=p
                p.volume=0f
                p.trackSelectionParameters=p.trackSelectionParameters.buildUpon()
                    .setTrackTypeDisabled(C.TRACK_TYPE_AUDIO,true).build()
                p.setVideoSurface(offscreen)
                var firstFrame=false
                var stableAt=0L
                var basePosition=0L
                var baseFrames=0
                p.addListener(object:Player.Listener {
                    override fun onRenderedFirstFrame() { firstFrame=true }
                    override fun onIsPlayingChanged(isPlaying:Boolean) {
                        if(!isPlaying) stableAt=0L
                    }
                })
                p.setMediaItem(MediaItem.fromUri(channel.url))
                p.prepare()
                p.playWhenReady=true
                tick=object:Runnable {
                    override fun run() {
                        if(finished) return
                        try {
                            val now=android.os.SystemClock.elapsedRealtime()
                            if(cancel.get() || isDestroyed || isFinishing || !resumed || player!=null) {
                                finish(AiProbe151Result.CANCELLED); return
                            }
                            val error=p.playerError
                            if(error!=null) {
                                finish(aiProbeError155(error)); return
                            }
                            if(p.playbackState==Player.STATE_ENDED) {
                                finish(AiProbe151Result.UNVERIFIED); return
                            }
                            if(now>=deadline) {
                                finish(AiProbe151Result.TIMEOUT); return
                            }
                            val counters=p.videoDecoderCounters
                            counters?.ensureUpdated()
                            val frames=counters?.renderedOutputBufferCount ?: 0
                            val position=p.currentPosition
                            val ready=firstFrame && p.isPlaying && p.playbackState==Player.STATE_READY &&
                                p.videoSize.width>0 && p.videoSize.height>0 && frames>0
                            if(!ready) stableAt=0L
                            else if(stableAt==0L || position<basePosition || frames<baseFrames) {
                                stableAt=now; basePosition=position; baseFrames=frames
                            } else if(now-stableAt>=2500L && position-basePosition>=1800L && frames-baseFrames>=3) {
                                finish(AiProbe151Result.VERIFIED); return
                            }
                            handler.postDelayed(this,250L)
                        } catch(_:Exception) { finish(AiProbe151Result.UNVERIFIED) }
                    }
                }
                handler.post(tick!!)
            } catch(_:Exception) { finish(AiProbe151Result.UNVERIFIED) }
        }
        if(!handler.post(start)) return AiProbe151Result.CANCELLED
        val completed=try { latch.await(25,java.util.concurrent.TimeUnit.SECONDS) }
        catch(_:InterruptedException) { Thread.currentThread().interrupt(); false }
        if(!completed) {
            cancel.set(true)
            handler.post { finish(AiProbe151Result.CANCELLED) }
            return AiProbe151Result.CANCELLED
        }
        return outcome.get()
    }

    // FINAL 154: bounded multi-catalog discovery. Only built-in catalog URLs
    // are requested here; stream URLs from catalogs are still never followed
    // or admitted unless they match an already reviewed eligible address.
    private data class AiCatalogBatch154(
        val requests:List<Pair<String,String>>,
        val planned:Int,
        val families:Set<String>,
        val sampledCountries:Int,
        val nextCursor:Int?,
        val countryIndexes:Map<String,String>
    )
    private fun aiCatalogBatch154(countries:Set<String>?,legacy:Map<String,String>):AiCatalogBatch154 {
        val world=aiWorldCountries().filter { it.matches(Regex("[A-Z]{2}")) }.distinct()
        val cursor=if(world.isEmpty()) 0 else aiPrefs.getInt("ai_catalog_cursor_154",0).coerceIn(0,world.lastIndex)
        // Worldwide indexes cover the whole scope. Additional country-specific
        // indexes are rotated in bounded batches, not misreported as a full census.
        val sample=if(countries==null) (world.drop(cursor)+world.take(cursor)).take(4)
            else countries.filter { it in codes }.sorted()
        val regional=if(countries==null) listOf("ES","DE","BR").flatMap { cc ->
            aiBuiltInSources(cc).filter { aiBuiltInCatalogName(it.url) in setOf("TDTChannels","Kodinerds","IPTV-COM") }
        } else emptyList()
        val built=(sample.flatMap { aiBuiltInSources(it) }+regional).distinctBy { it.url }
        val output=LinkedHashMap<String,String>()
        // Prioritize one representative of every relevant catalog family, then
        // the existing category/country indexes, then additional country indexes.
        fun add(source:AiSource) {
            val family=aiBuiltInCatalogName(source.url) ?: return
            if(safeSourceUrl(source.url)==null) return
            output.putIfAbsent(source.url,family+" • "+if(source.country=="ALL") "Dünya" else countryName(source.country))
        }
        built.groupBy { aiBuiltInCatalogName(it.url) }.values.forEach { family ->
            family.firstOrNull()?.let { add(it) }
        }
        for((label,url) in legacy) if(safeSourceUrl(url)!=null) output.putIfAbsent(url,label)
        built.forEach { add(it) }
        // FINAL 156: preserve the original multi-family batch, then schedule one
        // fixed country metadata index for every ISO code in the requested scope.
        // Index rows still cannot authorize or introduce an unreviewed stream.
        val target=if(countries==null) world.drop(cursor)+world.take(cursor)
            else countries.filter { it in codes }.sorted()
        val countryIndexes=LinkedHashMap<String,String>()
        for(cc in target) {
            val primary=aiBuiltInSources(cc).firstOrNull { aiBuiltInCatalogName(it.url)=="IPTV-ORG" } ?: continue
            if(safeSourceUrl(primary.url)!=null) countryIndexes[primary.url]=cc
        }
        val requests=LinkedHashMap<String,String>()
        output.entries.take(36).forEach { requests[it.key]=it.value }
        countryIndexes.forEach { (url,cc) -> requests.putIfAbsent(url,"Ülke dizini: "+countryName(cc)) }
        val batch=requests.entries.map { it.value to it.key }
        return AiCatalogBatch154(
            batch,(output.keys+countryIndexes.keys).toSet().size,
            batch.mapNotNull { aiBuiltInCatalogName(it.second) }.toSet(),
            sample.size,if(countries==null && world.isNotEmpty()) (cursor+sample.size)%world.size else null,
            countryIndexes
        )
    }

    private fun aiLiveSourceTransfer149(command:String,movies:Boolean) {
        if(!aiEnabled) return
        if(aiBusy || busy || trialBusy) { toast("Diğer liste işleminin tamamlanmasını bekleyin."); return }
        if(command.isEmpty() || command.length>500) { toast("Geçerli bir ülke veya AI komutu yazın."); return }
        aiBusy=true
        val progress=importStatus("M3U kaynakları okunuyor…")
        Thread {
            val result=runCatching {
                val plan=CommonAiCatalog146.CommonAiCommand.parseM3u158(command,movies)
                val requested=plan.groups
                fun inScope(c:Channel):Boolean =
                    (plan.countries==null || c.country in plan.countries) && c.group in requested
                val eligible=LinkedHashMap(manualScannerApproved().filterValues { inScope(it) })
                val publishers=aiPublisherSources153().filter { inScope(it.channel) }
                val publisherFailed=ArrayList<String>()
                var publisherConfirmed=0
                for((i,source) in publishers.withIndex()) {
                    runOnUiThread {
                        if(!isFinishing && !isDestroyed && progress.isShowing)
                            progress.setMessage("Resmî yayıncı kaynağı kontrolü • ${i+1}/${publishers.size}")
                    }
                    if(runCatching { aiPublisherProof153(source) }.getOrDefault(false)) {
                        eligible[source.channel.url]=source.channel
                        publisherConfirmed++
                    } else publisherFailed.add(source.channel.name)
                }
                val base="https://raw.githubusercontent.com/freecasthub/public-iptv/main/"
                val indexes=LinkedHashMap<String,String>()
                if(requested.isNotEmpty()) {
                    indexes["Genel kamu kataloğu"]=base+"playlist.m3u"
                    if("haber" in requested) indexes["Haber kataloğu"]=base+"news.m3u"
                    if("belgesel" in requested) indexes["Belgesel kataloğu"]=base+"documentary.m3u"
                    if("çocuk" in requested) indexes["Çocuk kataloğu"]=base+"kids.m3u"
                    if("film" in requested) indexes["Sinema kataloğu"]=base+"movies.m3u"
                    if("dizi" in requested) indexes["Dizi kataloğu"]=base+"series.m3u"
                    if("spor" in requested) indexes["Spor kataloğu"]=base+"sports.m3u"
                    // Only ISO codes from the local reviewed registry are used.
                    for(cc in eligible.values.map { it.country }.distinct().sorted()) {
                        if(!cc.matches(Regex("[A-Z]{2}"))) continue
                        val fileCode=if(cc=="GB") "uk" else cc.lowercase(Locale.ROOT)
                        indexes["Ülke kataloğu: "+countryName(cc)]="https://raw.githubusercontent.com/iptv-org/iptv/master/streams/"+fileCode+".m3u"
                    }
                }
                val batch=aiCatalogBatch154(plan.countries,indexes)
                val urls=LinkedHashSet<String>()
                val readFamilies=LinkedHashSet<String>()
                val countryProcessed=LinkedHashSet<String>()
                val countryRead=LinkedHashSet<String>()
                var success=0
                var rawM3uEntries=0L
                var processed=0
                val failed=ArrayList<String>()
                // Use at most two catalog readers. Each uses FINAL 149's strict
                // response size, timeout, no-redirect, and exact-match checks.
                val workers=java.util.concurrent.Executors.newFixedThreadPool(2)
                try {
                    val futures=batch.requests.map { (_,index) ->
                        workers.submit(java.util.concurrent.Callable<AiM3uRead157> {
                            aiSourceRead149(index,eligible)
                        })
                    }
                    // A world command queues every country index; stop on lifecycle
                    // cancellation or after five minutes of catalog work.
                    val deadline=android.os.SystemClock.elapsedRealtime()+300_000L
                    for((i,request) in batch.requests.withIndex()) {
                        if(isFinishing || isDestroyed)
                            throw java.util.concurrent.CancellationException("Kaynak araması kesildi; aktarım yapılmadı.")
                        val remaining=deadline-android.os.SystemClock.elapsedRealtime()
                        if(remaining<=0L) break
                        val (label,index)=request
                        runOnUiThread {
                            if(!isFinishing && !isDestroyed && progress.isShowing)
                                progress.setMessage("Çoklu katalog keşfi • ${i+1}/${batch.requests.size} • $label")
                        }
                        val read=runCatching { futures[i].get(minOf(25_000L,remaining),java.util.concurrent.TimeUnit.MILLISECONDS) }
                        processed++
                        batch.countryIndexes[index]?.let { countryProcessed.add(it) }
                        if(read.isSuccess) {
                            val catalog=read.getOrThrow()
                            success++; urls.addAll(catalog.matched)
                            rawM3uEntries+=catalog.entries.toLong()
                            batch.countryIndexes[index]?.let { countryRead.add(it) }
                            aiBuiltInCatalogName(index)?.let { readFamilies.add(it) }
                        } else {
                            futures[i].cancel(true)
                            failed.add(label)
                        }
                    }
                } finally { workers.shutdownNow() }
                if(success>0 && plan.countries==null) {
                    val countryTotal=aiWorldCountries().size
                    if(countryTotal>0) {
                        val cursor=aiPrefs.getInt("ai_catalog_cursor_154",0).coerceIn(0,countryTotal-1)
                        val advance=if(countryProcessed.size in 1 until countryTotal) countryProcessed.size else batch.sampledCountries
                        aiPrefs.edit().putInt("ai_catalog_cursor_154",(cursor+advance)%countryTotal).apply()
                    }
                }
                // A third-party index is only a discovery signal, not a mandatory gate.
                // Probe index matches first, then the remaining exact, previously
                // reviewed, receiver-compatible candidates. Never infer or import
                // an unreviewed URL from an index or a channel name.
                val catalogMatches=urls.mapNotNull { eligible[it] }
                val directOnly=eligible.values.filter { it.url !in urls }
                val order=compareBy<Channel> { it.country }.thenBy { it.name }
                val candidates=(catalogMatches.sortedWith(order)+directOnly.sortedWith(order)).distinctBy { it.url }
                val verified=ArrayList<Channel>()
                val outcomes=LinkedHashMap<Channel,AiProbe151Result>()
                for((i,candidate) in candidates.withIndex()) {
                    runOnUiThread {
                        if(!isFinishing && !isDestroyed && progress.isShowing)
                            progress.setMessage("Oynatma kontrolü • ${i+1}/${candidates.size} • ${candidate.name}")
                    }
                    val outcome=aiVerifyPlayback151(candidate)
                    if(outcome==AiProbe151Result.CANCELLED)
                        throw java.util.concurrent.CancellationException("Oynatma kontrolü kesildi; M3U oluşturulmadı.")
                    outcomes[candidate]=outcome
                    if(outcome==AiProbe151Result.VERIFIED) verified.add(candidate)
                }
                // One additional attempt only for normal connection or startup timeouts.
                // Bounded to six candidates on low-memory Android TV devices.
                val retryable=outcomes.filterValues {
                    it==AiProbe151Result.NETWORK || it==AiProbe151Result.TIMEOUT
                }.keys.toList()
                val retryBatch=retryable.take(6)
                var recovered=0
                for((i,candidate) in retryBatch.withIndex()) {
                    runOnUiThread {
                        if(!isFinishing && !isDestroyed && progress.isShowing)
                            progress.setMessage("Geçici hata yeniden kontrolü • ${i+1}/${retryBatch.size} • ${candidate.name}")
                    }
                    val outcome=aiVerifyPlayback151(candidate,retry=true)
                    if(outcome==AiProbe151Result.CANCELLED)
                        throw java.util.concurrent.CancellationException("Oynatma kontrolü kesildi; M3U oluşturulmadı.")
                    outcomes[candidate]=outcome
                    if(outcome==AiProbe151Result.VERIFIED) {
                        verified.add(candidate)
                        recovered++
                    }
                }
                val unverified=outcomes.values.count { it!=AiProbe151Result.VERIFIED }
                val summary=buildString {
                    append("Kapsam: ").append(plan.scope)
                    append("\nOkunan M3U kaynağı: ").append(success).append("/").append(batch.requests.size)
                    append("\nOkunabilen katalog ailesi: ").append(readFamilies.size).append("/").append(batch.families.size)
                    if(readFamilies.isNotEmpty()) append("\nOkunan aileler: ").append(readFamilies.sorted().joinToString(", "))
                    if(batch.planned>batch.requests.size) append("\nBu tur kaynak sınırı nedeniyle bekleyen: ").append(batch.planned-batch.requests.size)
                    append("\nHedef ülke/bölge dizini: ").append(batch.countryIndexes.size)
                    append("\nİşlenen ülke/bölge dizini: ").append(countryProcessed.size).append("/").append(batch.countryIndexes.size)
                    append("\nOkunabilen ülke/bölge dizini: ").append(countryRead.size).append("/").append(batch.countryIndexes.size)
                    if(processed<batch.requests.size) append("\nSüre sınırı nedeniyle bu tur işlenmeyen katalog: ").append(batch.requests.size-processed)
                    append("\nÜlke dizini okumak, o ülkede çalışan veya izinli yayın bulunduğu anlamına gelmez.")
                    append("\nResmî yayıncıda doğrulanan yeni kaynak: ").append(publisherConfirmed).append("/").append(publishers.size)
                    if(publisherFailed.isNotEmpty()) append("\nYayıncı adresi doğrulanamayan: ").append(publisherFailed.joinToString(", "))
                    append("\nArama modu: yalnızca M3U kaynakları / yayın adresleri")
                    append("\nBu kapsamda mevcut uygun adres havuzu: ").append(eligible.size)
                    append("\nOkunan M3U yayın satırı (tekrarlar dahil): ").append(rawM3uEntries)
                    append("\nDış kataloglarda eşleşen onaylı adres: ").append(catalogMatches.size)
                    append("\nDoğrudan kontrol edilen ek onaylı aday: ").append(directOnly.size)
                    append("\nToplam benzersiz aday: ").append(candidates.size)
                    append("\nOnaylı aday ülkesi: ").append(eligible.values.map { it.country }.distinct().size)
                    append("\nİlk testte doğrulanan: ").append(verified.size-recovered)
                    append("\nGeçici hata yeniden denenen: ").append(retryBatch.size)
                    append("\nYeniden denemede doğrulanan: ").append(recovered)
                    if(retryable.size>retryBatch.size) append("\nBu tur yeniden deneme sınırı nedeniyle bekleyen: ").append(retryable.size-retryBatch.size)
                    append("\nOynatması kısa testte doğrulanan: ").append(verified.size)
                    append("\nDoğrulanamayan / M3U dışında: ").append(unverified)
                    val reasonLabels=mapOf(
                        AiProbe151Result.NETWORK to "Bağlantı hatası",
                        AiProbe151Result.TIMEOUT to "Oynatma başlangıcı zaman aşımı",
                        AiProbe151Result.HTTP_ACCESS to "HTTP erişim reddi (401/403/451)",
                        AiProbe151Result.HTTP_OTHER to "Diğer HTTP hatası",
                        AiProbe151Result.UNVERIFIED to "Diğer oynatma / görüntü hatası"
                    )
                    for((reason,label) in reasonLabels) {
                        val count=outcomes.values.count { it==reason }
                        if(count>0) append("\n  ").append(label).append(": ").append(count)
                    }
                    val uncovered=requested.filter { group -> eligible.values.none { it.group==group } }
                    if(uncovered.isNotEmpty()) append("\nBu kapsamda onaylı kaynak bulunmayan kategoriler: ").append(uncovered.sorted().joinToString(", "))
                    if(failed.isNotEmpty()) {
                        append("\nOkunamayan katalog: ").append(failed.size).append(" • ").append(failed.take(12).joinToString(", "))
                        if(failed.size>12) append(" ve ").append(failed.size-12).append(" diğer.")
                    }
                    append("\nKapsam dışı veya kayıtlı olmayan adresler gönderilmez.")
                }
                if(verified.isEmpty()) summary+"\nDoğrulanmış yayın yok. M3U oluşturulmadı; gönderim yapılmadı."
                else {
                    val stamp=System.currentTimeMillis().toString()+"_"+java.util.UUID.randomUUID().toString().substring(0,8)
                    val fileName="Dilekci_AI_Dogrulanmis_"+stamp+".m3u"
                    val uri=saveAiDownload(fileName,verified)
                        ?: throw java.io.IOException("M3U dosyası oluşturulamadı.")
                    val written=runCatching { aiVerifyWrittenM3u157(uri,verified) }
                    if(written.isFailure) {
                        // Do not send a file that does not exactly match the playback-verified list.
                        val removed=runCatching { applicationContext.contentResolver.delete(uri,null,null)==1 }.getOrDefault(false)
                        summary+"\nM3U dosyası satır/adres doğrulamasını geçemedi; Scanner'a gönderilmedi."+
                            (if(removed) "\nGeçersiz geçici dosya silindi." else "\nGeçici dosya temizlenemedi.")
                    } else {
                        val receipt=transferM3uWithoutOpeningScanner(uri,deleteAfterSaved=true,expectedCount=written.getOrThrow())
                        summary+"\nM3U'ya yazılan ve yeniden doğrulanan: "+written.getOrThrow()+"/"+verified.size+
                            "\nM3U yazımında kayıp: 0"+
                            "\nDosya: "+fileName+"\n"+receipt+
                            "\nKısa oynatma kontrolü anlık sonucu gösterir. Scanner'ın mevcut kapsamlı kalite testi ayrıca uygulanabilir."
                    }
                }
            }
            runOnUiThread {
                aiBusy=false
                if(isFinishing || isDestroyed) return@runOnUiThread
                progress.dismiss()
                val error=result.exceptionOrNull()
                AlertDialog.Builder(this).setTitle("AI • M3U kaynak ve aktarım sonucu")
                    .setMessage(result.getOrElse {
                        if(error is IllegalArgumentException) error.message ?: "Komut okunamadı."
                        else if(error is java.util.concurrent.CancellationException) error.message ?: "Oynatma kontrolü kesildi."
                        else "Kaynak okuma veya aktarım tamamlanamadı. Başarı doğrulanmadı."
                    }).setPositiveButton("Tamam",null).show()
            }
        }.start()
    }

    private fun aiCommandMenu(movies:Boolean) {
        if(!aiEnabled) return
        if(aiBusy) { toast("AI araması devam ediyor"); return }
        val example=if(movies) "Örn. Türkiye sinema" else "Örn. Tayland veya Dünya geneli haber"
        val title=if(movies) "AI • Sinema ve dizi M3U ara" else "AI • Canlı TV M3U ara"
        val groups=if(movies) "Sinema ve dizi" else "Ulusal, yerel, belgesel, haber, spor ve çocuk"
        val e=input(example)
        AlertDialog.Builder(this).setTitle(title)
            .setMessage("$groups. Tek ülke, birden fazla ülke veya dünya geneli yazın. Kategori yazmazsanız bu menüdeki tüm kategoriler aranır. Kaynak izin ve oynatma kontrolleri otomatik uygulanır. Başarılı yayınlar M3U olarak Scanner'a gönderilir. Test boyunca uygulamayı açık tutun.")
            .setView(e)
            .setPositiveButton("ARA, TEST ET, GÖNDER") { _,_ -> aiLiveSourceTransfer149(e.text.toString().trim(),movies) }
            .setNegativeButton("İptal",null).show()
    }

    // FINAL 157: keep metadata review available, but out of the M3U workflow.
    private fun aiMetadataMenu157() {
        if(!aiEnabled) return
        if(aiBusy) { toast("AI araması devam ediyor"); return }
        val e=input("Örn. Dünya genelinde kanal kataloğunu incele")
        AlertDialog.Builder(this).setTitle("AI • Katalog / kayıt inceleme")
            .setMessage("Bilgi ve kayıt incelemesi; yayın adresi oluşturmaz veya Scanner'a göndermez.")
            .setView(e)
            .setPositiveButton("İncele") { _,_ -> aiCommonCommand146(e.text.toString().trim()) }
            .setNegativeButton("İptal",null).show()
    }

    // FINAL 147: separate, explicitly selected AI transfer command.
    // Only the existing reviewed sender/receiver allowlist is eligible.
    // The name directory is untouched; never infer playback addresses from names.
    private fun aiApprovedTransferMenu147() {
        if(!aiEnabled) return
        if(aiBusy || busy || trialBusy) {
            toast("Diğer liste işleminin tamamlanmasını bekleyin."); return
        }
        val e=input("Örn. Almanya haber kanallarını ara")
        AlertDialog.Builder(this).setTitle("AI • Onaylı M3U aktarımı")
            .setMessage("Yalnızca önceden incelenmiş mevcut aktarım adayları değerlendirilir. Eşleşen dosya Scanner'a gönderilir; tarama otomatik başlamaz. Katalogdaki diğer kanal adları yayın adresine dönüştürülmez.")
            .setView(e)
            .setPositiveButton("Eşleştir ve gönder") { _,_ ->
                aiApprovedTransfer147(e.text.toString().trim())
            }.setNegativeButton("İptal",null).show()
    }

    private fun aiApprovedTransfer147(command:String) {
        if(!aiEnabled) return
        if(aiBusy || busy || trialBusy) {
            toast("Diğer liste işleminin tamamlanmasını bekleyin."); return
        }
        if(command.isEmpty() || command.length>500) {
            toast("Geçerli bir ülke veya AI komutu yazın."); return
        }
        aiBusy=true
        val progress=importStatus("Mevcut onaylı aktarım adayları inceleniyor…")
        Thread {
            val result=runCatching {
                if(CommonAiCatalog146.CommonAiCommand.isStoredReview(command))
                    throw IllegalArgumentException("Kayıt ve kalite incelemesini AI kanal adı kataloğunda yapın. Bu işlem ölçülmüş görüntü kalitesi vaat etmez.")
                val plan=CommonAiCatalog146.CommonAiCommand.parse(command,true)
                val candidates=manualScannerApproved().values
                    .filter { ch -> (plan.countries==null || ch.country in plan.countries) && ch.group in plan.groups }
                    .distinctBy { it.url }
                    .sortedWith(compareBy<Channel> { it.country }.thenBy { it.name })
                if(candidates.isEmpty()) {
                    "Kapsam: "+plan.scope+"\nMevcut onaylı aktarım havuzunda eşleşme yok. Dosya oluşturulmadı, gönderim yapılmadı."
                } else {
                    val stamp=System.currentTimeMillis().toString()+"_"+java.util.UUID.randomUUID().toString().substring(0,8)
                    val fileName="Dilekci_AI_Onayli_Aktarim_"+stamp+".m3u"
                    val uri=saveAiDownload(fileName,candidates)
                        ?: throw java.io.IOException("M3U dosyası güvenli şekilde oluşturulamadı.")
                    val receipt=transferM3uWithoutOpeningScanner(uri,deleteAfterSaved=true)
                    "Kapsam: "+plan.scope+"\nMevcut havuzda eşleşen: "+candidates.size+
                        "\nDosya: "+fileName+"\n\n"+receipt+
                        "\n\nYayın izni, içerik ve oynatma sonucu ayrıca doğrulanmalıdır. Yeni yayın adresi üretilmedi."
                }
            }
            runOnUiThread {
                aiBusy=false
                if(isFinishing || isDestroyed) return@runOnUiThread
                progress.dismiss()
                val error=result.exceptionOrNull()
                val message=result.getOrElse {
                    if(error is IllegalArgumentException) error.message ?: "Komut okunamadı."
                    else "Aktarım tamamlanamadı. Mevcut kanal kayıtları değiştirilmedi."
                }
                AlertDialog.Builder(this).setTitle("AI • Scanner aktarım sonucu")
                    .setMessage(message).setPositiveButton("Tamam",null).show()
            }
        }.start()
    }

    private fun aiLegacyCommandMenu() {
        if(!aiEnabled) return
        if(aiBusy) { toast("AI araması devam ediyor"); return }
        val endpoint=aiEndpoint(aiPrefs.getString("endpoint","").orEmpty())
        val e=input("Örn. Türkiye, Almanya kayıtlı haber")
        AlertDialog.Builder(this).setTitle("PocketPal • Kanal ara").setView(e)
            .setPositiveButton("Komutu yorumla") { _,_ ->
                val command=e.text.toString().trim()
                if(command.isEmpty() || command.length>500) { toast("Kısa bir ülke ve kategori komutu yazın"); return@setPositiveButton }
                if(aiBlockedCommand(command) || aiExclusionCommand(command)) {
                    AlertDialog.Builder(this).setTitle("Komut kontrolü").setMessage("Bu komut desteklenen arama kapsamında değil.")
                        .setPositiveButton("Tamam",null).show()
                    return@setPositiveButton
                }
                if(aiNeedsLocalReview(command)) {
                    aiLocalReviewReport(command)
                    return@setPositiveButton
                }
                val local=aiLocalCountryCommand(command)
                if(local!=null) {
                    aiConfirmCommand(local,"Yerel yorumlama • PocketPal kullanılmadı. Ülke ve kategorileri onaylayın.")
                    return@setPositiveButton
                }
                if(endpoint==null) { aiSettings(); return@setPositiveButton }
                aiBusy=true
                val progress=importStatus("PocketPal komutu yorumluyor…")
                Thread {
                    val result=runCatching { aiInterpret(endpoint,pocketReadSecret(endpoint),command) }
                    runOnUiThread {
                        aiBusy=false
                        if(!isDestroyed && !isFinishing) {
                            progress.dismiss()
                            val parsed=result.getOrNull()
                            if(parsed==null) AlertDialog.Builder(this).setTitle("PocketPal bağlantı ve yanıt kontrolü")
                                .setMessage(pocketErrorMessage(result.exceptionOrNull())).setPositiveButton("Tamam",null).show()
                            else if(category==iptvTrial && screen==null) aiConfirmCommand(parsed,"PocketPal AI yanıtı")
                            else toast("IPTV Deneme bölümünden yeniden arama başlatın")
                        }
                    }
                }.start()
            }.setNegativeButton("İptal",null).show()
    }
    private fun aiConfirmCommand(command:AiCommand,method:String="") {
        if(!aiEnabled) return
        val groups=aiGroups.filter { it in command.groups }
        AlertDialog.Builder(this).setTitle("Arama onayı")
             .setMessage((if(method.isNotBlank()) method+"\n\n" else "")+aiScopeLabel(command.country)+"\n"+groups.joinToString(", ")+
                (if(command.country=="ALL") "\nHer aramada sıradaki 5 ülke taranır. Tüm ülkeler için aramayı tekrarlayabilirsiniz." else "")+
                "\n10 yerleşik katalog; ${aiCatalogs().size}/40 ek katalog kayıtlı. Ek kataloglar dönüşümlü taranır. Yayın izinleri ayrıca doğrulanmalıdır.")
            .setPositiveButton("Kaynaklarda ara") { _,_ -> aiSearch(command) }
            .setNeutralButton("Düzenle") { _,_ ->
                val collator=Collator.getInstance(tr)
                val countries=listOf("ALL")+codes.sortedWith { a,b -> collator.compare(countryName(a),countryName(b)) }
                AlertDialog.Builder(this).setTitle("Ülkeyi seç")
                    .setSingleChoiceItems(countries.map { aiScopeLabel(it) }.toTypedArray(),countries.indexOf(command.country)) { dialog,index ->
                        dialog.dismiss()
                        aiEditGroups(command.copy(country=countries[index]))
                    }.setNegativeButton("Geri") { _,_ -> aiConfirmCommand(command) }.show()
            }.setNegativeButton("İptal",null).show()
    }
    private fun aiEditGroups(command:AiCommand) {
        if(!aiEnabled) return
        val selected=BooleanArray(aiGroups.size) { aiGroups[it] in command.groups }
        val dialog=AlertDialog.Builder(this).setTitle("Kategorileri seç")
            .setMultiChoiceItems(aiGroups.toTypedArray(),selected) { _,index,checked -> selected[index]=checked }
            .setPositiveButton("Onayla",null)
            .setNeutralButton("Tümünü seç",null)
            .setNegativeButton("Geri") { _,_ -> aiConfirmCommand(command) }.create()
        dialog.show()
        dialog.getButton(AlertDialog.BUTTON_NEUTRAL).setOnClickListener {
            for(i in selected.indices) { selected[i]=true; dialog.listView.setItemChecked(i,true) }
        }
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
            val groups=aiGroups.filterIndexed { index,_ -> selected[index] }.toSet()
            if(groups.isEmpty()) toast("En az bir kategori seçin")
            else { dialog.dismiss(); aiConfirmCommand(command.copy(groups=groups)) }
        }
    }
    // Discovery indexes are not proof of permission. All built-in indexes share
    // the same exact broadcaster-name, country, category and HTTPS checks.
    private fun aiBuiltInSources(country:String):List<AiSource> {
        val cc=country.lowercase(Locale.ROOT)
        val sources=mutableListOf(
            AiSource(country,"https://iptv-org.github.io/iptv/countries/$cc.m3u"),
            AiSource(country,"https://cdn.jsdelivr.net/gh/streamline-iptv/iptv-playlists@dist/countries/$cc.m3u"),
            AiSource("ALL","https://broadcastatlas.com/official.m3u"),
            AiSource("ALL","https://teleonline.github.io/listas/tv.m3u8"),
            AiSource("ALL","https://raw.githubusercontent.com/Free-TV/IPTV/master/playlist.m3u8"),
            AiSource(country,"https://nexonic-technologies.github.io/nexonic-iptv/playlists/countries/$cc.m3u"),
            AiSource("ALL","https://raw.githubusercontent.com/freecasthub/public-iptv/main/playlist.m3u")
        )
        // Regional indexes are used only for relevant countries.
        if(country=="ES") sources.add(AiSource("ALL","https://www.tdtchannels.com/lists/tv.m3u"))
        if(country in setOf("DE","AT","CH")) sources.add(AiSource("ALL","https://raw.githubusercontent.com/jnk22/kodinerds-iptv/master/iptv/kodi/kodi_tv_main.m3u"))
        if(country=="BR") sources.add(AiSource(country,"https://raw.githubusercontent.com/iptv-com/iptv/main/lists/brazil.m3u"))
        return sources
    }
    private fun aiBuiltInCatalogName(url:String):String?=when {
        url.startsWith("https://iptv-org.github.io/iptv/countries/") -> "IPTV-ORG"
        url.startsWith("https://cdn.jsdelivr.net/gh/streamline-iptv/iptv-playlists@dist/countries/") -> "Doubo"
        url=="https://broadcastatlas.com/official.m3u" -> "Broadcast Atlas"
        url=="https://teleonline.github.io/listas/tv.m3u8" -> "Teleonline"
        url=="https://raw.githubusercontent.com/Free-TV/IPTV/master/playlist.m3u8" -> "Free-TV"
        url.startsWith("https://nexonic-technologies.github.io/nexonic-iptv/playlists/countries/") -> "Nexonic IPTV"
        url=="https://raw.githubusercontent.com/freecasthub/public-iptv/main/playlist.m3u" -> "FreecastHub"
        url=="https://www.tdtchannels.com/lists/tv.m3u" -> "TDTChannels"
        url=="https://raw.githubusercontent.com/jnk22/kodinerds-iptv/master/iptv/kodi/kodi_tv_main.m3u" -> "Kodinerds"
        url=="https://raw.githubusercontent.com/iptv-com/iptv/main/lists/brazil.m3u" -> "IPTV-COM"
        url=="https://iptv.coldopen.dev/channels.m3u" -> "ColdOpen"
        url=="https://m3upt.com/iptv" || url=="https://raw.githubusercontent.com/LITUATUI/M3UPT/main/M3U/M3UPT.m3u" -> "M3UPT"
        else -> null
    }
    // Exact names already in the permitted-name table only; no new names
    // are authorized by this category fallback.
    private val aiKnownNewsNames=setOf("trt haber","trt world","dw english","dw deutsch","dw español","tagesschau24",
        "france 24 english","france 24 french","france 24 arabic","france 24 spanish","franceinfo",
        "sky news","bbc news","cbs news","cbs news 24/7","abc news live","nbc news now","pbs newshour",
        "cbc news","cbc news explore","abc news","abc news australia","oe24 tv","rai news 24",
        "canal 24 horas","24h","rtp notícias","tvr info","ert news","dd news","cna","channel newsasia",
        "24 horas","npo nieuws","vrt nws","sabc news","bernama tv")
    // Public live-channel names verified against broadcaster websites.
    // This is a candidate allowlist, not a grant of IPTV redistribution rights.
    // Keep it separate from the original World TV name table.
    private val aiPublicCategoryNames by lazy {
        mapOf(
            // trtcocuk.net.tr/canli-yayin; trtspor.com.tr/canli-yayin-izle; trtbelgesel.com.tr
            "TR" to mapOf(
                "TRT Çocuk" to "çocuk", "TRT Spor" to "spor", "TRT Spor Yıldız" to "spor",
                "TRT Belgesel" to "belgesel"),
            // zdf.de/live-tv; hilfe.ard.de (sender and regional livestreams)
            "DE" to mapOf(
                "Das Erste" to "ulusal", "ZDF" to "ulusal", "ZDFneo" to "ulusal", "3sat" to "ulusal",
                "ZDFinfo" to "belgesel", "KiKA" to "çocuk",
                "BR Fernsehen" to "yerel", "hr-fernsehen" to "yerel", "MDR Fernsehen" to "yerel",
                "NDR Fernsehen" to "yerel", "Radio Bremen TV" to "yerel", "rbb Fernsehen" to "yerel",
                "SR Fernsehen" to "yerel", "SWR Fernsehen" to "yerel", "WDR Fernsehen" to "yerel"),
            // rtve.es/play/videos/directo/ (including dedicated Somos Cine and La Promesa)
            "ES" to mapOf(
                "La 1" to "ulusal", "La 2" to "ulusal", "Clan" to "çocuk", "Teledeporte" to "spor",
                "RTVE Somos Cine" to "film", "Play Somos Cine" to "film", "Somos Cine" to "film",
                "RTVE Play La Promesa" to "dizi", "Canal La Promesa" to "dizi"),
            // pbs.org/parents/where-to-watch-pbs-kids; PBS Help
            "US" to mapOf("PBS KIDS" to "çocuk", "PBS KIDS 24/7" to "çocuk")
        ).mapValues { (_,names) -> names.mapKeys { (name,_) -> aiNormalize(name) } }
    }
    private fun aiPublicCategory(country:String,name:String):String? {
        // Remove only known picture-quality suffixes. Match the full remaining name;
        // never match arbitrary substrings or use guessed channel names.
        val clean=aiNormalize(name).replace(Regex("\\s+(?:hd|fhd|uhd|4k|sd)$"),"").trim()
        return aiPublicCategoryNames[country]?.get(clean)
    }
    private fun aiParseSource(text:String,source:AiSource,command:AiCommand,builtIn:Boolean):List<Channel> {
        val root=URL(source.url)
        val out=ArrayList<Channel>()
        // Use canonical metadata only for exact addresses already accepted by the
        // existing Scanner sender. Do not expand the allowlist or the age filter.
        val canonicalApproved=manualScannerApproved()
        val blockedPattern=Regex("(?i)(18\\+|\\bxxx\\b|\\badult\\b|porn|erotik|yetiskin)")
        val groupAttr=Regex("group-title=\"([^\"]*)\"",RegexOption.IGNORE_CASE)
        val nameAttr=Regex("tvg-name=\"([^\"]*)\"",RegexOption.IGNORE_CASE)
        val permitted=allowed[command.country]?.split('|')?.map { it.lowercase(Locale.ROOT) }?.toSet().orEmpty()
        var name=""; var group=""; var country="ZZ"; var blocked=false
        val lines=text.lineSequence().iterator()
        if(!lines.hasNext() || !lines.next().trim().removePrefix("\uFEFF").startsWith("#EXTM3U",true)) error("M3U başlığı bulunamadı")
        while(lines.hasNext() && out.size<5000) {
            val line=lines.next().trim()
            if(line.startsWith("#EXTINF:",true)) {
                name=nameAttr.find(line)?.groupValues?.get(1)?.takeIf { it.isNotBlank() } ?: line.substringAfterLast(',').trim()
                group=groupAttr.find(line)?.groupValues?.get(1).orEmpty()
                val countryLine=if(source.url=="https://iptv.coldopen.dev/channels.m3u")
                    idAttr.replace(line) { match -> match.value.replace(match.groupValues[1],match.groupValues[1].substringBefore('@')) }
                    else line
                country=detectCountry(countryLine,group,if(source.country=="ALL") "ZZ" else source.country)
                blocked=blockedPattern.containsMatchIn(aiNormalize(name+" "+group))
            } else if(line.isNotBlank() && !line.startsWith("#")) {
                val cleanName=name.replace(Regex("\\s*\\(\\d+p\\)\\s*$"),"").trim()
                var category=aiCategory(group)
                val originalNameAllowed=cleanName.lowercase(Locale.ROOT) in permitted
                val publicCategory=if(builtIn) aiPublicCategory(command.country,cleanName) else null
                if(publicCategory!=null) category=publicCategory
                if(builtIn && originalNameAllowed &&
                    cleanName.lowercase(Locale.ROOT) in aiKnownNewsNames &&
                    (category==null || category=="ulusal")) category="haber"
                if(builtIn && category==null && originalNameAllowed) {
                    category=aiCategory(cleanName) ?: when { cleanName.contains("NASA",true) -> "belgesel"; cleanName.lowercase(Locale.ROOT) in setOf("canal once","canal 22","tv brasil","tv cultura","w24","tvr international","ert world","rai news 24") -> if(cleanName.contains("news",true)) "haber" else "ulusal"; else -> null }
                }
                val u=runCatching { URL(root,line) }.getOrNull()
                val canonical=if(u!=null && u.protocol=="https" && u.userInfo==null && u.host.isNotBlank())
                    canonicalApproved[u.toExternalForm()] else null
                if(canonical!=null && canonical.group in aiGroups) {
                    // A known approved URL can have inconsistent category labels in catalogs.
                    // Respect the requested country/category and still reject blocked entries.
                    if(!blocked && name.isNotBlank() && country==command.country &&
                        canonical.country==command.country && canonical.group in command.groups) {
                        out.add(canonical)
                    }
                } else if(!blocked && name.isNotBlank() && country==command.country && category!=null && category in command.groups &&
                    (!builtIn || originalNameAllowed || publicCategory!=null)) {
                    // Newly added candidate names must point to a direct manifest,
                    // not a web player, login page, or an invented stream URL.
                    if(u!=null && u.protocol=="https" && u.userInfo==null && u.host.isNotBlank() &&
                        (publicCategory==null || originalNameAllowed || u.path.endsWith(".m3u8",true) || u.path.endsWith(".mpd",true)))
                        out.add(Channel(cleanName,u.toString(),country,u.path.endsWith(".m3u8",true),category))
                }
                name=""; group=""; country="ZZ"; blocked=false
            }
        }
        return out
    }
    private fun aiWorldCountries():List<String> = (allowed.keys.filter { it in codes }.sorted()+codes.sorted()).distinct()
    private fun aiWorldCursorKey(command:AiCommand):String="world_cursor_v2_"+aiGroups.filter { it in command.groups }.joinToString("_")
    private fun aiSearch(command:AiCommand) {
        if(!aiEnabled) return
        if(aiBusy) return
        aiBusy=true
        val global=command.country=="ALL"
        val world=aiWorldCountries()
        val cursorKey=aiWorldCursorKey(command)
        val cursor=if(global) aiPrefs.getInt(cursorKey,0).coerceIn(0,world.lastIndex) else 0
        val countries=if(global) (world.drop(cursor)+world.take(cursor)).take(5) else listOf(command.country)
        val nextCursor=if(global) (cursor+countries.size)%world.size else null
        val catalogs=aiCatalogs()
        val configured=aiSources()
        val domains=aiDomains()
        val key=webSearchKey
        val progress=importStatus("İzinli M3U kaynakları keşfediliyor…")
        Thread {
            runCatching { android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_BACKGROUND) }
            val history=aiSourceHistory()
            val approved=mutableListOf<AiScanJob>()
            val candidates=mutableListOf<AiScanJob>()
            var warnings=0
            for(cc in countries) {
                val local=command.copy(country=cc)
                val builtIns=aiBuiltInSources(cc)
                val direct=configured.filter { it.country==cc || it.country=="ALL" }
                runOnUiThread { if(!isDestroyed && !isFinishing && progress.isShowing) progress.setMessage("Kaynak keşfi • ${countryName(cc)}") }
                val catalogPageKey="catalog_page_$cc"
                val catalogPage=aiPrefs.getInt(catalogPageKey,0).coerceIn(0,999999)
                // Bound both JSON and template lookups. Rotate per country so
                // a large approved catalog collection does not overload the TV.
                val index=if(catalogs.isEmpty()) 0 else catalogPage%catalogs.size
                val batchSize=minOf(catalogs.size,if(global) 2 else 8)
                val rotating=(catalogs.drop(index)+catalogs.take(index)).take(batchSize)
                val (discovered,catalogErrors)=aiDiscoverCatalogs(local,rotating,domains)
                if(catalogs.isNotEmpty()) aiPrefs.edit().putInt(catalogPageKey,(index+batchSize)%catalogs.size).apply()
                warnings+=catalogErrors
                val saved=(builtIns+direct+discovered).distinctBy { it.url }
                approved.addAll(saved.map { AiScanJob(local,it,aiBuiltInCatalogName(it.url)!=null) })
                val pageKey="web_page_$cc"
                val page=aiPrefs.getInt(pageKey,0).coerceIn(0,999999)
                val web=runCatching { aiWebDiscover(local,key,domains,page,if(global) 1 else 8) }
                if(key.isNotBlank() && domains.isNotEmpty()) aiPrefs.edit().putInt(pageKey,(page+1)%1000000).apply()
                warnings+=web.getOrNull()?.second ?: 1
                val savedUrls=saved.map { it.url }.toSet()
                candidates.addAll(web.getOrNull()?.first.orEmpty().filter { it.url !in savedUrls }.map { AiScanJob(local,it,aiBuiltInCatalogName(it.url)!=null) })
            }
            val options=candidates.distinctBy { it.command.country to it.source.url }
                .sortedBy { history[aiSourceHash(it.source.url)] ?: 0L }.take(30)
            runOnUiThread {
                aiBusy=false
                if(!isDestroyed && !isFinishing) {
                    progress.dismiss()
                    if(category!=iptvTrial || screen!=null) { toast("IPTV Deneme bölümünden aramayı yeniden başlatın"); return@runOnUiThread }
                    if(options.isNotEmpty()) {
                        val selected=BooleanArray(options.size)
                        AlertDialog.Builder(this).setTitle("Yeni M3U adresleri • izin onayı")
                            .setMultiChoiceItems(options.map { "${it.command.country} • ${it.source.url.substringBefore('?')}" }.toTypedArray(),selected) { _,i,checked -> selected[i]=checked }
                            .setPositiveButton("Onaylananlarla tara") { _,_ -> aiScanSources(command,options.filterIndexed { i,_ -> selected[i] }+approved,warnings,countries,nextCursor) }
                            .setNeutralButton("Sadece kayıtlı kaynaklar") { _,_ -> aiScanSources(command,approved,warnings,countries,nextCursor) }
                            .setNegativeButton("İptal",null).show()
                    } else aiScanSources(command,approved,warnings,countries,nextCursor)
                }
            }
        }.start()
    }
    private fun aiDownloadedHistory():LinkedHashSet<String> = runCatching {
        val arr=JSONArray(aiPrefs.getString("downloaded_channels_v2","[]"))
        (0 until arr.length()).mapNotNull { arr.optString(it).takeIf { hash -> hash.length==64 } }.toCollection(LinkedHashSet())
    }.getOrDefault(LinkedHashSet())
    private fun aiStoreDownloadedHistory(history:Set<String>) {
        val arr=JSONArray(); history.toList().takeLast(20000).forEach { arr.put(it) }
        aiPrefs.edit().putString("downloaded_channels_v2",arr.toString()).apply()
    }
    private fun aiOrderJobs(jobs:List<AiScanJob>,history:Map<String,Long>,countries:List<String>):List<AiScanJob> {
        val queues=jobs.distinctBy { it.command.country to it.source.url }.groupBy { it.command.country }
            .mapValues { (_,items) ->
                val byAge=compareBy<AiScanJob> { history[aiSourceHash(it.source.url)] ?: 0L }
                val custom=java.util.ArrayDeque(items.filter { !it.builtIn }.sortedWith(byAge))
                val builtIn=java.util.ArrayDeque(items.filter { it.builtIn }.sortedWith(byAge))
                val mixed=java.util.ArrayDeque<AiScanJob>()
                // Give approved extra catalogs a fair share even when built-in
                // indexes nearly fill the global job budget.
                while(custom.isNotEmpty() || builtIn.isNotEmpty()) {
                    custom.pollFirst()?.let { mixed.add(it) }
                    builtIn.pollFirst()?.let { mixed.add(it) }
                    builtIn.pollFirst()?.let { mixed.add(it) }
                }
                mixed
            }
        val ordered=mutableListOf<AiScanJob>()
        // 5 countries x up to 8 built-ins, plus room for configured sources.
        while(ordered.size<45) {
            var moved=false
            for(cc in countries) {
                if(ordered.size>=45) break
                val job=queues[cc]?.pollFirst() ?: continue
                ordered.add(job); moved=true
            }
            if(!moved) break
        }
        return ordered
    }
    private fun aiM3uExtinf157(c:Channel):String {
        fun safe(v:String)=v.replace('\r',' ').replace('\n',' ').replace('"',' ')
        return "#EXTINF:-1 tvg-country=\"${c.country}\" group-title=\"${safe(c.group)}\",${safe(c.name)}"
    }
    private fun writeAiM3u(writer:java.io.Writer,items:List<Channel>) {
        writer.write("#EXTM3U\n")
        items.forEach { c ->
            writer.write(aiM3uExtinf157(c)); writer.write("\n")
            writer.write(c.url); writer.write("\n")
        }
    }
    // FINAL 157: verify each saved M3U row, exact order and all URLs before AI transfer.
    // Stream the text; no media fetch, no external URL probing, no duplicate buffering.
    // The existing playback verification and canonical source policy remain unchanged.
    private fun aiVerifyWrittenM3u157(uri:android.net.Uri,expected:List<Channel>):Int {
        require(expected.isNotEmpty())
        val unique=HashSet<String>()
        val input=applicationContext.contentResolver.openInputStream(uri)
            ?: throw java.io.IOException("M3U yeniden açılamadı.")
        input.bufferedReader(Charsets.UTF_8).use { reader ->
            if(reader.readLine()!="#EXTM3U") throw java.io.IOException("M3U başlık hatası.")
            for(c in expected) {
                if(c.country !in codes || c.url.contains('\r') || c.url.contains('\n') ||
                    safeSourceUrl(c.url)!=c.url || !unique.add(c.url)) {
                    throw java.io.IOException("M3U adres veya tekrar hatası.")
                }
                if(reader.readLine()!=aiM3uExtinf157(c) || reader.readLine()!=c.url)
                    throw java.io.IOException("M3U kayıt eşleşme hatası.")
            }
            if(reader.readLine()!=null) throw java.io.IOException("M3U fazladan kayıt içeriyor.")
        }
        return unique.size
    }
    // Android 10+ public Downloads: publish only a fully written new file.
    private fun saveAiDownload(name:String,items:List<Channel>):android.net.Uri? {
        if(android.os.Build.VERSION.SDK_INT<29 || items.isEmpty()) return null
        val resolver=applicationContext.contentResolver
        var created:android.net.Uri?=null
        return try {
            val values=android.content.ContentValues().apply {
                put(android.provider.MediaStore.MediaColumns.DISPLAY_NAME,name)
                put(android.provider.MediaStore.MediaColumns.MIME_TYPE,android.webkit.MimeTypeMap.getSingleton().getMimeTypeFromExtension("m3u") ?: "audio/x-mpegurl")
                put(android.provider.MediaStore.MediaColumns.RELATIVE_PATH,android.os.Environment.DIRECTORY_DOWNLOADS+"/Dilekci_AI/")
                put(android.provider.MediaStore.MediaColumns.IS_PENDING,1)
            }
            val collection=android.provider.MediaStore.Downloads.getContentUri(android.provider.MediaStore.VOLUME_EXTERNAL_PRIMARY)
            val uri=resolver.insert(collection,values) ?: error("İndirilenler dosyası oluşturulamadı")
            created=uri
            resolver.openOutputStream(uri,"w")?.bufferedWriter(Charsets.UTF_8)?.use { writeAiM3u(it,items) }
                ?: error("İndirilenler dosyası açılamadı")
            val finished=android.content.ContentValues().apply { put(android.provider.MediaStore.MediaColumns.IS_PENDING,0) }
            check(resolver.update(uri,finished,null,null)==1)
            uri
        } catch(e:Exception) {
            created?.let { uri -> runCatching { resolver.delete(uri,null,null) } }
            null
        }
    }

    // Background transfer only: no Intent launches Scanner. The report is
    // based on the receiver's durable folder-storage acknowledgment.
    // FINAL 148: opt-in cleanup of this sender-created staging URI, only
    // after the Scanner acknowledges durable storage. Other callers unchanged.
    private fun transferM3uWithoutOpeningScanner(uri:android.net.Uri,deleteAfterSaved:Boolean=false,expectedCount:Int?=null):String {
        val target="com.dilekci.scanner.ai.pro"
        val flag=Intent.FLAG_GRANT_READ_URI_PERMISSION
        var granted=false
        return try {
            grantUriPermission(target,uri,flag)
            granted=true
            val extras=Bundle().apply { putParcelable("source_uri",uri) }
            val reply=contentResolver.call(
                android.net.Uri.parse("content://com.dilekci.scanner.ai.pro.worldtv.inbox"),
                "deliverApprovedM3u",null,extras)
            if(reply==null) "Scanner aktarımı doğrulanamadı. İndirilen M3U korundu."
            else if(reply.getBoolean("saved")) {
                val accepted=reply.getInt("accepted")
                val excluded=reply.getInt("excluded")
                val state=if(reply.getBoolean("already_saved")) "zaten kayıtlı" else "gönderildi ve kaydedildi"
                val fullReceipt=expectedCount==null || (accepted==expectedCount && excluded==0)
                val cleanup=if(deleteAfterSaved && accepted>0 && fullReceipt) {
                    val removed=runCatching { applicationContext.contentResolver.delete(uri,null,null)==1 }.getOrDefault(false)
                    if(removed) "\nWorld TV geçici aktarım dosyası silindi."
                    else "\nScanner kaydı tamamlandı; geçici dosya temizlenemedi ve İndirilenler'de kaldı."
                } else if(deleteAfterSaved && !fullReceipt) "\nTam aktarım doğrulanmadı; geçici M3U korundu." else ""
                "Scanner: $state • $accepted onaylı kanal • $excluded kabul edilmeyen. Tarama başlatılmadı."+cleanup
            } else {
                val reason=reply.getString("message") ?: "Alıcı kaydı tamamlamadı."
                "Scanner'a gönderilmedi: $reason İndirilen M3U korundu."
            }
        } catch(e:Exception) {
            "Scanner aktarımı doğrulanamadı. Güncel Scanner'ı kontrol edin. İndirilen M3U korundu."
        } finally {
            if(granted) runCatching { revokeUriPermission(target,uri,flag) }
        }
    }

    // Manual sender: the original SAF document is read only. The FINAL 172
    // receiver still checks its own exact allowlist and caller/URI grant.
    // Stage only canonical approved channel metadata, never arbitrary secrets.
    private data class ManualScannerBatch(val items:List<Channel>,val excluded:Int,val duplicates:Int)
    private fun manualScannerApproved():Map<String,Channel> = mapOf(
            "https://dwamdstream102.akamaized.net/hls/live/2015525/dwstream102/index.m3u8" to Channel("DW English","https://dwamdstream102.akamaized.net/hls/live/2015525/dwstream102/index.m3u8","DE",true,"haber"),
            "https://live.france24.com/hls/live/2037218/F24_EN_HI_HLS/master_2300.m3u8" to Channel("France 24 English","https://live.france24.com/hls/live/2037218/F24_EN_HI_HLS/master_2300.m3u8","FR",true,"haber"),
            "https://linear901-oo-hls0-prd-gtm.delivery.skycdp.com/17501/sde-fast-skynews/master.m3u8" to Channel("Sky News","https://linear901-oo-hls0-prd-gtm.delivery.skycdp.com/17501/sde-fast-skynews/master.m3u8","GB",true,"haber"),
            "https://cbsn-us.cbsnstream.cbsnews.com/out/v1/55a8648e8f134e82a470f83d562deeca/master.m3u8" to Channel("CBS News 24/7","https://cbsn-us.cbsnstream.cbsnews.com/out/v1/55a8648e8f134e82a470f83d562deeca/master.m3u8","US",true,"haber"),
            "https://hls.savoir.media/live/stream.m3u8" to Channel("Savoir Média","https://hls.savoir.media/live/stream.m3u8","CA",true,"belgesel"),
            "https://abc-news-dmd-streams-1.akamaized.net/out/v1/abc83881886746b0802dc3e7ca2bc792/index.m3u8" to Channel("ABC News Australia","https://abc-news-dmd-streams-1.akamaized.net/out/v1/abc83881886746b0802dc3e7ca2bc792/index.m3u8","AU",true,"haber"),
            "https://media-tyo.hls.nhkworld.jp/hls/w/live/master.m3u8" to Channel("NHK WORLD-JAPAN","https://media-tyo.hls.nhkworld.jp/hls/w/live/master.m3u8","JP",true,"haber"),
            "https://amdlive-ch01-ctnd-com.akamaized.net/arirang_1ch/smil:arirang_1ch.smil/playlist.m3u8" to Channel("Arirang TV","https://amdlive-ch01-ctnd-com.akamaized.net/arirang_1ch/smil:arirang_1ch.smil/playlist.m3u8","KR",true,"ulusal"),
            "https://vivo.canaloncelive.tv/securepkgr3/oncemexico/playlist.m3u8" to Channel("Canal Once","https://vivo.canaloncelive.tv/securepkgr3/oncemexico/playlist.m3u8","MX",true,"eğitim"),
            "https://tvr-international.lg.mncdn.com/tvrinternational/smil:tvrinternational.smil/playlist.m3u8" to Channel("TVR International","https://tvr-international.lg.mncdn.com/tvrinternational/smil:tvrinternational.smil/playlist.m3u8","RO",true,"ulusal"),
            "https://oe24.mdn.ors.at/live/eds/oe24tv_hd/hls_nodrm/oe24tv_hd-nodrm.m3u8" to Channel("oe24 TV","https://oe24.mdn.ors.at/live/eds/oe24tv_hd/hls_nodrm/oe24tv_hd-nodrm.m3u8","AT",true,"haber"),
            "https://ms01.w24.at/W24/smil:liveevent.smil/playlist.m3u8" to Channel("W24","https://ms01.w24.at/W24/smil:liveevent.smil/playlist.m3u8","AT",true,"yerel"),
            "https://streaming14.huberwebmedia.at/LiveApp/streams/livestream.m3u8" to Channel("Tirol TV","https://streaming14.huberwebmedia.at/LiveApp/streams/livestream.m3u8","AT",true,"yerel"),
            // DLTV public distance-learning broadcasts: https://dltv.ac.th/streaming
            "https://cdn-live.dltv.ac.th/dltv01.m3u8" to Channel("DLTV 1","https://cdn-live.dltv.ac.th/dltv01.m3u8","TH",true,"eğitim"),
            "https://cdn-live.dltv.ac.th/dltv02.m3u8" to Channel("DLTV 2","https://cdn-live.dltv.ac.th/dltv02.m3u8","TH",true,"eğitim"),
            "https://cdn-live.dltv.ac.th/dltv03.m3u8" to Channel("DLTV 3","https://cdn-live.dltv.ac.th/dltv03.m3u8","TH",true,"eğitim"),
            "https://cdn-live.dltv.ac.th/dltv04.m3u8" to Channel("DLTV 4","https://cdn-live.dltv.ac.th/dltv04.m3u8","TH",true,"eğitim"),
            "https://cdn-live.dltv.ac.th/dltv05.m3u8" to Channel("DLTV 5","https://cdn-live.dltv.ac.th/dltv05.m3u8","TH",true,"eğitim"),
            "https://cdn-live.dltv.ac.th/dltv06.m3u8" to Channel("DLTV 6","https://cdn-live.dltv.ac.th/dltv06.m3u8","TH",true,"eğitim"),
            "https://cdn-live.dltv.ac.th/dltv07.m3u8" to Channel("DLTV 7","https://cdn-live.dltv.ac.th/dltv07.m3u8","TH",true,"eğitim"),
            "https://cdn-live.dltv.ac.th/dltv08.m3u8" to Channel("DLTV 8","https://cdn-live.dltv.ac.th/dltv08.m3u8","TH",true,"eğitim"),
            "https://cdn-live.dltv.ac.th/dltv09.m3u8" to Channel("DLTV 9","https://cdn-live.dltv.ac.th/dltv09.m3u8","TH",true,"eğitim"),
            "https://cdn-live.dltv.ac.th/dltv10.m3u8" to Channel("DLTV 10","https://cdn-live.dltv.ac.th/dltv10.m3u8","TH",true,"eğitim"),
            "https://cdn-live.dltv.ac.th/dltv11.m3u8" to Channel("DLTV 11","https://cdn-live.dltv.ac.th/dltv11.m3u8","TH",true,"eğitim"),
            "https://cdn-live.dltv.ac.th/dltv12.m3u8" to Channel("DLTV 12","https://cdn-live.dltv.ac.th/dltv12.m3u8","TH",true,"eğitim"),
            "https://cdn-live.dltv.ac.th/dltv13.m3u8" to Channel("DLTV 13","https://cdn-live.dltv.ac.th/dltv13.m3u8","TH",true,"eğitim"),
            "https://cdn-live.dltv.ac.th/dltv14.m3u8" to Channel("DLTV 14","https://cdn-live.dltv.ac.th/dltv14.m3u8","TH",true,"eğitim"),
            "https://cdn-live.dltv.ac.th/dltv15.m3u8" to Channel("DLTV 15","https://cdn-live.dltv.ac.th/dltv15.m3u8","TH",true,"eğitim"),
            // Public news/sports candidate endpoints, fixed exact matches.
            "https://live.france24.com/hls/live/2037222-b/F24_AR_HI_HLS/master_5000.m3u8" to Channel("France 24 Arabic","https://live.france24.com/hls/live/2037222-b/F24_AR_HI_HLS/master_5000.m3u8","FR",true,"haber"),
            "https://live.france24.com/hls/live/2037220-b/F24_ES_HI_HLS/master_5000.m3u8" to Channel("France 24 Español","https://live.france24.com/hls/live/2037220-b/F24_ES_HI_HLS/master_5000.m3u8","FR",true,"haber"),
            "https://directes-tv-int.3catdirectes.cat/live-content/canal324-hls/master.m3u8" to Channel("3CatInfo","https://directes-tv-int.3catdirectes.cat/live-content/canal324-hls/master.m3u8","ES",true,"haber"),
            "https://directes-tv-int.3catdirectes.cat/live-content/esport3-hls/master.m3u8" to Channel("Esport3","https://directes-tv-int.3catdirectes.cat/live-content/esport3-hls/master.m3u8","ES",true,"spor"),
            // Publisher documents direct IPTV playback: https://tv.vectorstudios.uk/about.html
            "https://stream.vectorstudios.uk/stream/channels/ed2cdf9d-a6e6-4750-bf47-14151e113333.m3u8?mode=hls" to Channel("VectorText","https://stream.vectorstudios.uk/stream/channels/ed2cdf9d-a6e6-4750-bf47-14151e113333.m3u8?mode=hls","GB",true,"haber")
    )
    // Exact reviewed candidates only: no guessing, no catalog scraping here.
    // Playback and geographic availability are verified separately by Scanner.
    private fun reviewedDirectCandidates(command:AiCommand):List<Channel> =
        manualScannerApproved().values.filter { ch ->
            (command.country=="ALL" || ch.country==command.country) && ch.group in command.groups
        }.sortedWith(compareBy<Channel> { it.country }.thenBy { it.name })
    private fun readManualScannerBatch(uri:android.net.Uri):ManualScannerBatch {
        val bytes=contentResolver.openInputStream(uri)?.use { input ->
            val buffer=ByteArray(32768); val out=java.io.ByteArrayOutputStream()
            var total=0
            while(true) {
                val count=input.read(buffer)
                if(count<0) break
                if(count==0) continue
                total+=count
                if(total>16*1024*1024) throw java.io.IOException("M3U dosyası 16 MB sınırını aşıyor.")
                out.write(buffer,0,count)
            }
            out.toByteArray()
        } ?: throw java.io.IOException("M3U dosyası açılamadı.")
        val approved=manualScannerApproved()
        val found=LinkedHashMap<String,Channel>()
        var excluded=0; var duplicates=0; var rows=0
        java.io.BufferedReader(java.io.InputStreamReader(java.io.ByteArrayInputStream(bytes),Charsets.UTF_8)).use { reader ->
            if(reader.readLine()?.replace("\uFEFF","")?.trim()!="#EXTM3U")
                throw java.io.IOException("Geçerli M3U liste başlığı yok.")
            var pending:String?=null
            val countryAttr=Regex("(?:^|\\s)tvg-country\\s*=\\s*\"([^\"]*)\"",RegexOption.IGNORE_CASE)
            val blocked=Regex("18\\s*\\+|\\bxxx\\b|\\badult\\b|porn|erotik|erotic|yetiskin|nsfw")
            while(true) {
                val line=reader.readLine()?.trim() ?: break
                if(line.isEmpty()) continue
                if(line.startsWith("#EXT-X-")) throw java.io.IOException("Tekil HLS manifesti değil, M3U kanal listesi seçin.")
                if(line.startsWith("#EXTINF:")) {
                    if(pending!=null) excluded++
                    pending=line; continue
                }
                if(line.startsWith("#")) {
                    if(pending!=null) { excluded++; pending=null }
                    continue
                }
                if(++rows>50000) throw java.io.IOException("En fazla 50.000 kanal gönderilebilir.")
                val metadata=pending; pending=null
                val candidate=approved[line]
                val country=metadata?.let { countryAttr.find(it)?.groupValues?.get(1)?.trim() }.orEmpty()
                if(metadata==null || candidate==null || blocked.containsMatchIn(aiNormalize(metadata)) ||
                    (country.isNotEmpty() && !country.equals(candidate.country,ignoreCase=true))) { excluded++; continue }
                if(found.containsKey(line)) duplicates++ else found[line]=candidate
            }
            if(pending!=null) excluded++
        }
        return ManualScannerBatch(found.values.toList(),excluded,duplicates)
    }
    private fun manualScannerFileResult(resultCode:Int,data:Intent?) {
        if(resultCode!=RESULT_OK) return
        val uri=data?.data ?: return
        if(busy || trialBusy || aiBusy) { toast("Diğer liste işleminin tamamlanmasını bekleyin."); return }
        AlertDialog.Builder(this).setTitle("Scanner'a M3U gönder")
            .setMessage("Seçilen dosya değiştirilmez. Yalnızca erişim ve test izniniz olan, yaşa uygun onaylı yayınlar gönderilir. Scanner mevcut listelerini korur. Tarama Scanner tarafında başlatılır.")
            .setNegativeButton("İptal",null)
            .setPositiveButton("Gönder") { _,_ ->
                if(busy || trialBusy || aiBusy) { toast("Diğer liste işleminin tamamlanmasını bekleyin."); return@setPositiveButton }
                if(android.os.Build.VERSION.SDK_INT<29) { toast("Bu aktarım Android 10 ve üzerini gerektirir."); return@setPositiveButton }
                busy=true
                val progress=importStatus("M3U güvenli aktarım için hazırlanıyor…")
                Thread {
                    var staged:android.net.Uri?=null
                    val message=try {
                        val batch=readManualScannerBatch(uri)
                        if(batch.items.isEmpty()) "Onaylı yayın adresi bulunamadı. Scanner'a gönderilmedi.\nKaynak dosya korundu."
                        else {
                            val copy=saveAiDownload("Dilekci_Gecici_Aktarim_${java.util.UUID.randomUUID()}.m3u",batch.items)
                                ?: throw java.io.IOException("Geçici M3U hazırlanamadı.")
                            staged=copy
                            transferM3uWithoutOpeningScanner(copy).replace("İndirilen M3U korundu.","Kaynak dosya korundu.")+
                                "\nDosyada: ${batch.items.size} uygun • ${batch.excluded} kabul edilmeyen • ${batch.duplicates} tekrar.\nKaynak dosya değiştirilmedi."
                        }
                    } catch(e:java.io.IOException) { "M3U aktarımı tamamlanamadı. Kaynak dosya korundu." }
                      catch(e:Exception) { "M3U aktarımı doğrulanamadı. Kaynak dosya korundu." }
                    finally { staged?.let { u -> runCatching { applicationContext.contentResolver.delete(u,null,null) } } }
                    runOnUiThread {
                        busy=false
                        if(!isDestroyed && !isFinishing) {
                            progress.dismiss()
                            AlertDialog.Builder(this).setTitle("Scanner aktarım sonucu").setMessage(message).setPositiveButton("Tamam",null).show()
                        }
                    }
                }.start()
            }.show()
    }

    private fun aiScanSources(command:AiCommand,jobs:List<AiScanJob>,warnings:Int,countries:List<String>,nextCursor:Int?) {
        if(!aiEnabled) return
        if(aiBusy) return
        aiBusy=true
        val progress=importStatus("İzinli kanal kaynakları aranıyor…")
        Thread {
            runCatching { android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_BACKGROUND) }
            val result=runCatching {
                val found=LinkedHashMap<String,Channel>(); var scanned=0; var failed=0; var fresh=0
                val reviewed=reviewedDirectCandidates(command)
                reviewed.forEach { ch -> found.putIfAbsent(ch.url,ch) }
                var downloadsSaved=0; var downloadsFailed=0; var sourceIndex=0
                var singleSourceUri:android.net.Uri?=null
                var combinedTransferUri:android.net.Uri?=null
                val runStamp=System.currentTimeMillis().toString()+"_"+java.util.UUID.randomUUID().toString().substring(0,8)
                val prefix="Dilekci_AI_${command.country}_$runStamp"
                val history=aiSourceHistory()
                val downloaded=aiDownloadedHistory()
                val previous=downloaded.toHashSet()
                val ordered=aiOrderJobs(jobs,history,countries)
                val attempted=linkedSetOf<String>(); val readDomains=linkedSetOf<String>()
                val readCatalogs=linkedSetOf<String>()
                val failedCatalogs=linkedSetOf<String>()
                var catalogRequests=0; var missingRequests=0
                var matchedJobs=0; var emptyJobs=0; var missingJobs=0
                // Group identical URLs so each shared index is fetched once.
                // Only the current response is kept in memory.
                for((url,batch) in ordered.groupBy { it.source.url }) {
                    if(found.size>=5000) break
                    runOnUiThread { if(!isDestroyed && !isFinishing && progress.isShowing) progress.setMessage("Kaynak okunuyor • ${scanned+failed+1}/${ordered.size}") }
                    catalogRequests++
                    val payload=runCatching {
                        val request=okhttp3.Request.Builder().url(url).get().build()
                        sourceClient.newCall(request).execute().use { aiReadBody(it,8*1024*1024) }
                    }
                    val fetchFailure=payload.exceptionOrNull()
                    if(fetchFailure is HttpFailure && fetchFailure.status==404) missingRequests++
                    for(job in batch) {
                        val src=job.source
                        if(found.size>=5000) break
                        attempted.add(job.command.country)
                        runOnUiThread { if(!isDestroyed && !isFinishing && progress.isShowing) progress.setMessage("Kanal taraması • ${countryName(job.command.country)} • ${scanned+failed+1}/${ordered.size}") }
                        try {
                            val data=payload.getOrThrow()
                            val matched=aiParseSource(data,src,job.command,job.builtIn).distinctBy { it.url }
                            matched.forEach { if(found.size<5000) found.putIfAbsent(it.url,it) }
                            val freshItems=matched.filter { it.url in found && aiSourceHash(it.url) !in downloaded }
                            if(freshItems.isNotEmpty()) {
                                sourceIndex++
                                val savedUri=saveAiDownload("${prefix}_${job.command.country}_Kaynak_${sourceIndex.toString().padStart(2,'0')}.m3u",freshItems)
                                if(savedUri!=null) {
                                    downloadsSaved++
                                    // When exactly one source file was published it can be sent as-is.
                                    // For multiple source files use the existing combined file below.
                                    singleSourceUri=if(downloadsSaved==1) savedUri else null
                                    freshItems.forEach { downloaded.add(aiSourceHash(it.url)) }
                                    aiStoreDownloadedHistory(downloaded)
                                } else downloadsFailed++
                            }
                            val hash=aiSourceHash(src.url)
                            if(!history.containsKey(hash)) fresh++
                            scanned++
                            if(matched.isEmpty()) emptyJobs++ else matchedJobs++
                            readDomains.add(URL(src.url).host.lowercase(Locale.ROOT))
                            aiBuiltInCatalogName(src.url)?.let { readCatalogs.add(it) }
                        } catch(e:Exception) {
                            failed++
                            if(e is HttpFailure && e.status==404) missingJobs++
                            val label=aiBuiltInCatalogName(src.url) ?: runCatching { URL(src.url).host }.getOrDefault("Ek kaynak")
                            val reason=when(e) {
                                is HttpFailure -> "HTTP "+e.status
                                is ListLimit -> "Boyut sınırı"
                                is java.net.SocketTimeoutException -> "Zaman aşımı"
                                is java.net.UnknownHostException -> "DNS"
                                is javax.net.ssl.SSLException -> "TLS"
                                is java.io.IOException -> "Bağlantı/okuma hatası"
                                is IllegalStateException -> "Liste biçimi"
                                else -> "Okuma hatası"
                            }
                            failedCatalogs.add(label+" • "+job.command.country+" • "+reason)
                        }
                        finally { history[aiSourceHash(src.url)]=System.currentTimeMillis() }
                    }
                }
                aiSaveHistory(history)
                val items=found.values.toList()
                val file=if(items.isEmpty()) null else {
                    val dir=java.io.File(filesDir,"ai_search").apply { mkdirs() }
                    val path=java.io.File(dir,"${prefix}_BIRLESTIRILMIS.m3u")
                    path.bufferedWriter(Charsets.UTF_8).use { writeAiM3u(it,items) }
                    // Keep the complete current result available for manual export.
                    // Keep the existing combined-file feature, but publish only newly found
                    // channels in the automatic combined file (never re-download old results).
                    val newItems=items.filter { aiSourceHash(it.url) !in previous }
                    val pending=items.filter { aiSourceHash(it.url) !in downloaded }
                    // If both a source file and pending reviewed candidates exist,
                    // deliver their union in the one combined transfer, not just the latter.
                    val automatic=if(sourceIndex>1 || (sourceIndex==1 && pending.isNotEmpty())) newItems else pending
                    if(automatic.isNotEmpty()) {
                        val savedUri=saveAiDownload("${prefix}_Yeni_BIRLESTIRILMIS.m3u",automatic)
                        if(savedUri!=null) {
                            combinedTransferUri=savedUri
                            downloadsSaved++; automatic.forEach { downloaded.add(aiSourceHash(it.url)) }
                        } else downloadsFailed++
                    }
                    path
                }
                aiStoreDownloadedHistory(downloaded)
                if(nextCursor!=null) {
                    val total=aiWorldCountries().size
                    val advance=countries.takeWhile { it in attempted }.size
                    val current=(nextCursor-countries.size+total)%total
                    if(advance>0) aiPrefs.edit().putInt(aiWorldCursorKey(command),(current+advance)%total).apply()
                }
                val newCount=items.count { aiSourceHash(it.url) !in previous }
                // Never submit separate source files as multiple Scanner jobs.
                val scannerUri=combinedTransferUri ?: singleSourceUri
                val transferReport=when {
                    scannerUri!=null -> transferM3uWithoutOpeningScanner(scannerUri)
                    downloadsSaved>0 -> "Scanner'a gönderilmedi: tek aktarım listesi hazırlanamadı. Dosyalar İndirilenler'de korundu."
                    else -> "Scanner'a gönderilecek yeni M3U dosyası yok."
                }
                val health=AiCatalogHealth(catalogRequests,missingRequests,matchedJobs,emptyJobs,missingJobs,
                    (ordered.size-scanned-failed).coerceAtLeast(0))
                AiResult(command,items,file,scanned,failed,fresh,warnings,downloadsSaved,downloadsFailed,newCount,attempted.toList(),readDomains.size,readCatalogs.toList(),failedCatalogs.toList(),transferReport,reviewed.size,health)
            }
            runOnUiThread {
                aiBusy=false
                if(!isDestroyed && !isFinishing) {
                    progress.dismiss()
                    val value=result.getOrNull()
                    if(value==null) toast("AI arama sonucu hazırlanamadı")
                    else {
                        aiResult=value
                        if(category==iptvTrial && screen==null) aiShowResult()
                        else toast("AI araması tamamlandı • ${value.items.size} kanal")
                    }
                }
            }
        }.start()
    }
    private fun aiShowResult() {
        if(!aiEnabled) return
        val result=aiResult ?: run { toast("Henüz arama sonucu yok"); return }
        val counts=result.items.groupingBy { it.group }.eachCount()
        val details=aiGroups.joinToString("\n") { "$it: ${counts[it] ?: 0}" }
        val downloadStatus=when {
            result.items.isEmpty() -> "Eşleşen kanal bulunmadığı için dosya oluşturulmadı.\nYerleşik kaynak yalnızca izinli kanal adlarını, doğru ülkeyi, kategoriyi ve HTTPS yayınları kabul eder."+
                (if(result.failed>0 || result.catalogHealth.skippedJobs>0 || result.discoveryWarnings>0)
                    " Bazı kaynaklar incelenemedi; bu sonuç tüm yayınların yokluğunu göstermez."
                 else " Okunan kataloglarda bu koşullara uyan kayıt bulunmamış olabilir.")
            result.downloadsSaved>0 -> "${result.downloadsSaved} M3U dosyası otomatik kaydedildi: İndirilenler/Dilekci_AI" +
                if(result.downloadsFailed>0) " • ${result.downloadsFailed} kayıt başarısız; birleşik dosyayı dışa aktarabilirsiniz." else ""
            result.newChannels==0 -> "Yeni kanal yok; bu adresler önceki aramalarda otomatik kaydedilmiş. İsterseniz mevcut sonucu dışa aktarabilirsiniz."
            else -> "Otomatik indirme kullanılamadı; M3U dosyasını dışa aktar seçeneğiyle kaydedebilirsiniz."
        }
        val scope=if(result.command.country=="ALL") "Bu grup: "+result.countries.joinToString(", ") { countryName(it) }+"\nDünya geneli taramayı tekrar başlatarak sonraki gruba geçin.\n" else ""
        val h=result.catalogHealth
        val healthText="Katalog teşhisi (ülke-kaynak):\n"+
            "Eşleşme bulunan: "+h.matchedJobs+" • Eşleşmesiz okunan: "+h.emptyJobs+"\n"+
            "HTTP 404: "+h.missingJobs+" • Diğer hata: "+(result.failed-h.missingJobs).coerceAtLeast(0)+
            " • İşlenmeyen: "+h.skippedJobs+"\n"+
            "Farklı katalog adresi isteği: "+h.requests+" • HTTP 404 yanıtı: "+h.missingRequests+"\n"+
            (if(h.missingRequests>0) "HTTP 404: Sunucu adres bulunamadı yanıtı verdi; ülke için kanal olmadığı anlamına gelmez.\n" else "")
        val failuresText=if(result.failedCatalogs.isEmpty()) "" else "Başarısız kataloglar: "+result.failedCatalogs.take(8).joinToString(", ")+
            (if(result.failedCatalogs.size>8) " • "+(result.failedCatalogs.size-8)+" ek hata" else "")+"\n"
        val diversity=if(result.readCatalogs.isEmpty()) "Yerleşik kataloglar okunamadı.\n" else "Okunan kataloglar (${result.readCatalogs.size}): ${result.readCatalogs.joinToString(", ")}\n"
        val b=AlertDialog.Builder(this).setTitle("AI • ${aiScopeName(result.command.country)}")
            .setMessage("$scope${result.items.size} benzersiz aday kanal\nKayıtlı doğrudan aday: ${result.reviewedCandidates} (çalışma testi bekliyor; dünya aramasında tüm uygun kayıtlar)\n${result.newChannels} yeni • ${result.items.size-result.newChannels} önceki indirmelerde kayıtlı\n${result.scanned} ülke-kaynak taraması başarılı • ${result.failed} başarısız\n${result.sourceDomains} farklı kaynak alanı\n$diversity$healthText$failuresText${result.freshSources} ilk kez taranan kaynak • ${result.discoveryWarnings} keşif hatası\n$downloadStatus\n\n${result.scannerTransferReport}\n\n$details\nYayınların çalışması ve izin durumu ayrıca kontrol edilmelidir.")
            .setNegativeButton("Kapat",null)
        if(result.file!=null) b.setPositiveButton("IPTV Deneme'ye ekle") { _,_ -> aiImportResult(result) }
            .setNeutralButton("M3U dosyasını dışa aktar") { _,_ ->
                aiExportFile=result.file
                try { startActivityForResult(Intent(Intent.ACTION_CREATE_DOCUMENT).apply {
                    addCategory(Intent.CATEGORY_OPENABLE); type="application/x-mpegURL"; putExtra(Intent.EXTRA_TITLE,result.file.name)
                },520) } catch(e:Exception) { aiExportFile=null; toast("Dosya seçici bulunamadı") }
            }
        b.show()
    }
    private fun aiImportResult(result:AiResult) {
        if(busy || trialBusy) { toast("Liste işlemi devam ediyor"); return }
        busy=true
        val progress=importStatus("AI sonuçları IPTV Deneme'ye ekleniyor…")
        Thread {
            val added=runCatching {
                val database=db; var count=0
                database.beginTransactionNonExclusive()
                try {
                    var existing=bucketCount("iptv")
                    result.items.forEach { c ->
                        if(insertDb("iptv",c)) { count++; existing++; if(existing>150000) throw ListLimit() }
                    }
                    database.setTransactionSuccessful()
                } finally { database.endTransaction() }
                count
            }.getOrNull()
            runOnUiThread { busy=false; if(!isDestroyed && !isFinishing) {
                progress.dismiss(); if(category==iptvTrial && screen==null) render()
                toast(if(added==null) "Ekleme başarısız; eski kayıtlar korundu" else "$added yeni kanal eklendi")
            } }
        }.start()
    }
    private fun aiExportResult(resultCode:Int,data:Intent?) {
        val file=aiExportFile; aiExportFile=null
        val uri=data?.data
        if(resultCode!=RESULT_OK || file==null || uri==null) return
        Thread {
            val ok=runCatching { contentResolver.openOutputStream(uri)?.use { out -> file.inputStream().use { it.copyTo(out) } } ?: error("Dosya açılamadı") }.isSuccess
            runOnUiThread { if(!isDestroyed && !isFinishing) toast(if(ok) "AI M3U dosyası kaydedildi" else "M3U kaydedilemedi") }
        }.start()
    }

    // Research-only publisher directory; never promotes an entry to a media source.
    private var readingPublisherDirectory=false
    private fun publisherDirectoryPrefs()=getSharedPreferences("publisher_directory_reference_v1",MODE_PRIVATE)
    private fun showPublisherDirectory() {
        if(isFinishing || isDestroyed) return
        val saved=publisherDirectoryPrefs().getString("report","").orEmpty()
        AlertDialog.Builder(this).setTitle("Ortak yayıncı kaynak dizini")
            .setMessage(saved.ifEmpty { "Henüz kaynak dizini yüklenmedi. Dilekci_Ortak_Yayin_Kaynaklari.json dosyasını seçin. Bu rehber yayıncı bilgilerini gösterir; M3U listesi değildir ve tarama başlatmaz." })
            .setNeutralButton("JSON dosyası seç") { _,_ ->
                if(!readingPublisherDirectory) pickFile(534) else toast("Kaynak dizini okunuyor")
            }.setPositiveButton("Kapat",null).show()
    }
    private fun publisherDirectoryField(entry:JSONObject,key:String,max:Int):String {
        val s=(entry.opt(key) as? String ?: error("Eksik alan")).trim()
        require(s.isNotEmpty() && s.length<=max && s.none { Character.isISOControl(it) })
        return s
    }
    private fun summarizePublisherDirectory(raw:String):String {
        val root=JSONObject(raw.removePrefix("\uFEFF"))
        require(root.getInt("version")==1 && root.getInt("verified_direct_m3u_count")==0)
        val directories=root.getJSONArray("directories")
        val pages=root.getJSONArray("publisher_live_pages")
        require(directories.length()+pages.length() in 1..200)
        val report=StringBuilder()
        report.append("Kurum dizinleri: ").append(directories.length())
            .append("\nYayıncı sayfaları: ").append(pages.length())
            .append("\nM3U'ya eklenen kanal: 0\n")
        fun appendGroup(items:JSONArray,kind:String,title:String) {
            report.append("\n").append(title).append("\n")
            for(i in 0 until items.length()) {
                val item=items.getJSONObject(i)
                require(item.getString("type")==kind && item.has("stream_url") && item.isNull("stream_url"))
                require(item.opt("m3u_importable")==false)
                val name=publisherDirectoryField(item,"name",100)
                val region=publisherDirectoryField(item,"region",100)
                val website=publisherDirectoryField(item,"website",512)
                val url=java.net.URI(website)
                require(url.scheme.equals("https",ignoreCase=true) && !url.host.isNullOrEmpty() && url.userInfo==null)
                report.append("• ").append(name).append(" — ").append(region)
                    .append("\n").append(website).append("\n")
            }
        }
        appendGroup(directories,"publisher_directory","KURUM DİZİNLERİ")
        appendGroup(pages,"publisher_live_page","YAYINCI SAYFALARI")
        report.append("\nYalnızca başvuru bilgileri. Sayfalar açılmaz; kanal listesine, AI aramasına ve Scanner'a aktarılmaz.")
        return report.toString()
    }
    private fun publisherDirectoryResult(resultCode:Int,data:Intent?) {
        val uri=data?.data
        if(resultCode!=RESULT_OK || uri==null || readingPublisherDirectory) return
        readingPublisherDirectory=true
        Thread {
            val saved=runCatching {
                val raw=contentResolver.openInputStream(uri)?.use { input ->
                    val out=java.io.ByteArrayOutputStream()
                    val buffer=ByteArray(8192)
                    while(true) {
                        val n=input.read(buffer)
                        if(n<0) break
                        require(out.size()+n<=128*1024)
                        out.write(buffer,0,n)
                    }
                    String(out.toByteArray(),Charsets.UTF_8)
                } ?: error("Dosya okunamadı")
                val summary=summarizePublisherDirectory(raw)
                require(publisherDirectoryPrefs().edit().putString("report",summary).commit())
            }.isSuccess
            runOnUiThread {
                readingPublisherDirectory=false
                if(!isFinishing && !isDestroyed) {
                    toast(if(saved) "Kaynak dizini kaydedildi" else "Geçersiz veya okunamayan kaynak dizini. Kanal kayıtları değişmedi.")
                    showPublisherDirectory()
                }
            }
        }.start()
    }
    // Local JSON inbox: only validated metadata reports enter this archive.
    // No repository links, plugin code, media requests or channel writes occur here.
    // The Scanner remains the quality-test stage for authorized publisher catalogs.
    private val jsonInboxPrefs get()=getSharedPreferences("json_inbox_reports_v1",MODE_PRIVATE)
    private val jsonInboxPick=535
    private val jsonInboxCap=100
    private val jsonInboxFiles=20
    private val jsonInboxSingleLimit=8*1024*1024
    private val jsonInboxBatchLimit=64L*1024L*1024L
    private var readingJsonInbox=false
    private data class JsonInboxInfo(val kind:String,val report:String,val publisherCandidate:Boolean=false)

    private fun jsonInboxRepoReport(root:JSONObject):String {
        require(root.opt("version")==1)
        val rows=root.getJSONArray("repos")
        require(rows.length() in 1..250)
        var plugins=0; var addons=0; var repos=0; var duplicates=0
        val names=HashSet<String>()
        for(i in 0 until rows.length()) {
            val row=rows.getJSONObject(i)
            val name=row.opt("name") as? String ?: error("Ad")
            require(name.trim().isNotEmpty() && name.length<=160)
            val platform=row.optString("platform")
            require(platform==row.optString("type"))
            when {
                platform=="cloudstream" -> repos++
                platform=="nuvio" && row.optString("nuvioKind")=="plugin" -> plugins++
                platform=="nuvio" && row.optString("nuvioKind")=="addon" -> addons++
                else -> error("Tür")
            }
            if(!names.add(name.trim().lowercase(Locale.ROOT).replace(Regex("\\s+")," "))) duplicates++
        }
        return "Toplam inceleme kaydı: ${rows.length()}\nNuvio Plugin: $plugins\nNuvio Addon: $addons"+
            "\nCloudStream depo: $repos\nTekrarlanan ad: $duplicates"+
            "\n\nYalnızca sayısal inceleme. Yayın izni ve içerik doğrulanmadı. Adresler ve kod alınmadı; eklenti etkinleştirilmedi."
    }

    // These checks mirror Scanner FINAL 184's strict local publisher prefilter.
    // The result is a count only, not proof of rights, suitability or playback.
    private val jsonInboxAgeRatings=setOf("all","general","family","g","tv-g","u")
    private val jsonInboxCategories=setOf("education","egitim","documentary","documentaries","belgesel",
        "kids","children","cocuk","weather","hava durumu","culture","kultur","science","bilim","public service","kamu","news","haber")
    private val jsonInboxBlocked=Regex("(^|[^a-z0-9])(adult|xxx|porn|nsfw|18plus|18\\+|casino|gambling|betting|bahis|erotik|tobacco|vape|alcohol)([^a-z0-9]|\\z)")
    private fun jsonInboxHttps(value:String):java.net.URI? {
        if(value.length>2048 || value!=value.trim()) return null
        return runCatching {
            val u=java.net.URI(value)
            val host=u.host.orEmpty().lowercase(Locale.ROOT)
            require(u.scheme.equals("https",true) && host.isNotEmpty() && u.userInfo==null &&
                u.rawQuery==null && u.rawFragment==null && (u.port==-1 || u.port==443))
            require(host.matches(Regex("[a-z0-9](?:[a-z0-9-]*[a-z0-9])?(?:\\.[a-z0-9](?:[a-z0-9-]*[a-z0-9])?)+")) &&
                host.substringAfterLast('.').matches(Regex("[a-z][a-z0-9-]*")))
            require(listOf(".local",".localhost",".internal",".lan",".home",".test",".invalid",".onion").none { host.endsWith(it) })
            u
        }.getOrNull()
    }
    private fun jsonInboxPublisherUrl(row:JSONObject?):String? {
        if(row==null || row.opt("authorized")!=true || row.opt("is_nsfw")!=false) return null
        if(listOf("country","name","website","url","category","age_rating").any { row.opt(it) !is String }) return null
        val country=row.getString("country").trim().uppercase(Locale.ROOT)
        val name=row.getString("name").trim()
        val cat=java.text.Normalizer.normalize(row.getString("category").trim().lowercase(Locale.ROOT),java.text.Normalizer.Form.NFD)
            .replace(Regex("\\p{M}"),"").replace('ı','i')
        val age=row.getString("age_rating").trim().lowercase(Locale.ROOT)
        if(country !in codes || name.isEmpty() || name.length>160 || name.any { Character.isISOControl(it) } ||
            jsonInboxBlocked.containsMatchIn(name.lowercase(Locale.ROOT)) || cat !in jsonInboxCategories || age !in jsonInboxAgeRatings) return null
        val website=jsonInboxHttps(row.getString("website")) ?: return null
        val stream=jsonInboxHttps(row.getString("url")) ?: return null
        val root=website.host.lowercase(Locale.ROOT).removePrefix("www.")
        val child=stream.host.lowercase(Locale.ROOT)
        val path=stream.path ?: return null
        if((child!=root && !child.endsWith("."+root)) || !path.lowercase(Locale.ROOT).endsWith(".m3u8") ||
            jsonInboxBlocked.containsMatchIn((child+"/"+path).lowercase(Locale.ROOT))) return null
        return stream.normalize().toASCIIString()
    }
    private fun classifyJsonInbox(raw0:String):JsonInboxInfo {
        val raw=raw0.removePrefix("\uFEFF").trim()
        if(raw.startsWith("{")) {
            val root=JSONObject(raw)
            when(root.optString("schema")) {
                "dilekci.catalog.review_inventory.v1" -> return JsonInboxInfo("İnceleme envanteri",summarizeReviewInventory(raw))
                "dilekci.review.summary.v1" -> return JsonInboxInfo("Ortak inceleme özeti",parseSharedReviewSummary(raw,"Yerel JSON dosyası okundu."))
            }
            if(root.has("directories") && root.has("publisher_live_pages")) {
                summarizePublisherDirectory(raw) // validate but never archive directory URLs
                val directories=root.getJSONArray("directories")
                val pages=root.getJSONArray("publisher_live_pages")
                val report=StringBuilder("Kurum dizinleri: ").append(directories.length())
                    .append("\nYayıncı sayfaları: ").append(pages.length()).append("\nM3U'ya alınan kanal: 0")
                var shown=0
                for(group in listOf(directories,pages)) {
                    for(i in 0 until group.length()) {
                        if(shown>=15) break
                        val row=group.getJSONObject(i)
                        val name=row.getString("name"); val region=row.getString("region")
                        if(name.contains("://") || region.contains("://")) continue
                        report.append("\n• ").append(name).append(" — ").append(region)
                        shown++
                    }
                }
                if(directories.length()+pages.length()>shown) report.append("\nDiğer kayıt: ").append(directories.length()+pages.length()-shown)
                report.append("\n\nYalnızca başvuru raporu. Yayın adresleri arşivlenmedi; taramaya aktarılmadı.")
                return JsonInboxInfo("Yayıncı başvuru dizini",report.toString())
            }
            if(root.has("repos") && !root.has("schema"))
                return JsonInboxInfo("Depo / eklenti incelemesi",jsonInboxRepoReport(root))
            error("Desteklenmeyen JSON türü")
        }
        if(raw.startsWith("[")) {
            val rows=JSONArray(raw)
            require(rows.length() in 1..50000)
            var rejected=0; var duplicates=0; var hasPublisherFields=false
            val urls=HashSet<String>()
            for(i in 0 until rows.length()) {
                val row=rows.optJSONObject(i)
                if(row!=null && listOf("country","name","website","url").all { row.has(it) }) hasPublisherFields=true
                val candidate=jsonInboxPublisherUrl(row)
                if(candidate==null) rejected++ else if(!urls.add(candidate)) duplicates++
            }
            require(hasPublisherFields)
            // Never import untested direct streams into World TV playback through this new menu.
            return JsonInboxInfo("Yayıncı kataloğu ön kontrolü","Toplam satır: ${rows.length()}"+
                "\nBiçim ve beyan filtresini geçen: ${urls.size}\nElenen: $rejected\nTekrarlanan: $duplicates"+
                "\n\nBu yalnızca ön rapordur; yayın izni veya içerik uygunluğu doğrulanmış değildir. "+
                "İzinleri doğrulanmış kataloglar Scanner'da kalite testinden geçirilmeli. Bu menü yayın adreslerini arşivlemez veya kanal kaydetmez.",urls.isNotEmpty())
        }
        error("JSON biçimi")
    }
    private fun jsonInboxHash(bytes:ByteArray):String =
        java.security.MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { String.format(Locale.ROOT,"%02x",it.toInt() and 255) }
    private fun jsonInboxLabel(uri:android.net.Uri,index:Int):String {
        val fallback="JSON dosyası $index"
        return runCatching {
            val raw=contentResolver.query(uri,arrayOf(android.provider.OpenableColumns.DISPLAY_NAME),null,null,null)?.use { c ->
                if(c.moveToFirst()) c.getString(0) else null
            }?.trim().orEmpty()
            if(raw.isEmpty() || raw.contains("://") || raw.contains('/') || raw.contains('\\')) fallback
            else raw.replace(Regex("[\\p{Cntrl}\\p{Cf}]")," ").trim().take(96).ifEmpty { fallback }
        }.getOrDefault(fallback)
    }
    private fun jsonInboxReadArchive():JSONArray {
        val rows=JSONArray(jsonInboxPrefs.getString("reports","[]") ?: "[]")
        require(rows.length()<=jsonInboxCap)
        val ids=HashSet<String>()
        for(i in 0 until rows.length()) {
            val row=rows.getJSONObject(i)
            val id=row.getString("id")
            require(id.matches(Regex("[0-9a-f]{64}")) && ids.add(id) && row.getString("label").length<=96 &&
                row.getString("kind").length<=80 && row.getString("report").length<=4096 && row.getString("date").length<=40)
        }
        return rows
    }
    private fun jsonInboxReady():Boolean {
        if(readingJsonInbox || busy || trialBusy || aiBusy || cacheSyncing || inspectingReviewInventory ||
            readingSharedReviewSummary || readingPublisherDirectory || automaticBackupLock.get() ||
            portableRestoreState.getBoolean("pending",false)) {
            toast("Devam eden işlemin bitmesini bekleyin"); return false
        }
        return true
    }
    private fun showJsonInboxMenu() {
        if(isFinishing || isDestroyed || readingJsonInbox) return
        AlertDialog.Builder(this).setTitle("JSON yükle ve kaydet")
            .setItems(arrayOf("JSON dosyası seç (tek / çoklu)","Kayıtlı JSON raporları")) { _,i ->
                when(i) {
                    0 -> if(jsonInboxReady()) {
                        try {
                            startActivityForResult(Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
                                addCategory(Intent.CATEGORY_OPENABLE); type="*/*"
                                putExtra(Intent.EXTRA_ALLOW_MULTIPLE,true)
                            },jsonInboxPick)
                        } catch(e:Exception) { toast("Dosya seçici bulunamadı") }
                    }
                    1 -> showJsonInboxArchive()
                }
            }.setNegativeButton("Kapat",null).show()
    }
    private fun jsonInboxResult(resultCode:Int,data:Intent?) {
        if(resultCode!=RESULT_OK || data==null) return
        val files=LinkedHashSet<android.net.Uri>()
        data.data?.let { files.add(it) }
        data.clipData?.let { clip ->
            for(i in 0 until clip.itemCount) clip.getItemAt(i).uri?.let { files.add(it) }
        }
        if(files.isEmpty() || !jsonInboxReady()) return
        if(files.size>jsonInboxFiles) { toast("Tek seferde en fazla 20 JSON dosyası seçin."); return }
        readJsonInbox(files.toList())
    }
    private fun readJsonInbox(files:List<android.net.Uri>) {
        if(files.isEmpty() || !jsonInboxReady()) return
        readingJsonInbox=true; busy=true
        val stopped=java.util.concurrent.atomic.AtomicBoolean(false)
        val progress=AlertDialog.Builder(this).setTitle("JSON dosyaları okunuyor")
            .setMessage("Dosya türleri tanınıyor...").setCancelable(false).setNegativeButton("Durdur",null).create()
        progress.show()
        val stop=progress.getButton(AlertDialog.BUTTON_NEGATIVE)
        stop.setOnClickListener {
            stopped.set(true); stop.isEnabled=false; progress.setMessage("İptal ediliyor...")
        }
        Thread {
            var added=0; var repeated=0; var rejected=0; var full=0; var candidates=0; var bytesUsed=0L
            val filesReport=StringBuilder()
            var savedOk=false
            try {
                val archive=jsonInboxReadArchive()
                val ids=HashSet<String>()
                for(i in 0 until archive.length()) ids.add(archive.getJSONObject(i).getString("id"))
                files.forEachIndexed { i,uri ->
                    if(stopped.get() || isDestroyed || isFinishing) throw java.io.IOException("İptal")
                    val label=jsonInboxLabel(uri,i+1)
                    runOnUiThread {
                        if(!isDestroyed && progress.isShowing && !stopped.get()) progress.setMessage("Dosya ${i+1}/${files.size}")
                    }
                    try {
                        val remaining=jsonInboxBatchLimit-bytesUsed
                        require(remaining>0)
                        val limit=minOf(jsonInboxSingleLimit.toLong(),remaining).toInt()
                        val bytes=contentResolver.openInputStream(uri)?.use { input ->
                            val out=java.io.ByteArrayOutputStream()
                            val buffer=ByteArray(8192)
                            while(true) {
                                if(stopped.get() || isDestroyed || isFinishing) throw java.io.IOException("İptal")
                                val n=input.read(buffer)
                                if(n<0) break
                                require(out.size()+n<=limit)
                                if(n>0) out.write(buffer,0,n)
                            }
                            out.toByteArray()
                        } ?: error("Dosya okunamadı")
                        bytesUsed+=bytes.size.toLong()
                        val hash=jsonInboxHash(bytes)
                        val info=classifyJsonInbox(String(bytes,Charsets.UTF_8))
                        require(info.report.length<=4096)
                        val status=when {
                            hash in ids -> { repeated++; "Önceden kayıtlı" }
                            archive.length()>=jsonInboxCap -> { full++; "Arşiv dolu; kaydedilmedi" }
                            else -> {
                                archive.put(JSONObject().put("id",hash).put("label",label).put("kind",info.kind)
                                    .put("report",info.report).put("date",java.text.SimpleDateFormat("dd.MM.yyyy HH:mm",Locale.ROOT).format(java.util.Date())))
                                ids.add(hash); added++; "Rapor hazır"
                            }
                        }
                        if(info.publisherCandidate) candidates++
                        filesReport.append("\n• ").append(label).append("\n  ").append(info.kind).append(" — ").append(status)
                    } catch(e:Exception) {
                        if(stopped.get() || isDestroyed || isFinishing) throw e
                        rejected++; filesReport.append("\n• ").append(label).append(" — okunamadı veya desteklenmeyen biçim")
                    }
                }
                if(!stopped.get() && !isDestroyed && !isFinishing)
                    savedOk=added==0 || jsonInboxPrefs.edit().putString("reports",archive.toString()).commit()
            } catch(e:Exception) { /* An unreadable archive or canceled batch never overwrites earlier reports. */ }
            val report="Seçilen dosya: ${files.size}\nYeni kayıtlı rapor: ${if(savedOk) added else 0}"+
                "\nÖnceden kayıtlı: $repeated\nOkunamayan / desteklenmeyen: $rejected\nArşiv dolu: $full"+
                "\nYayıncı ön filtresini geçen dosya: $candidates"+
                (if(savedOk) "" else if(stopped.get()) "\nİşlem durduruldu; yeni raporlar kaydedilmedi." else "\nArşiv yazılamadı; eski raporlar değişmedi.")+
                "\n"+filesReport+
                (if(savedOk && added>0) "\n\nYalnızca raporlar kaydedildi. Kanal kayıtları değişmedi." else "\n\nKanal kayıtları değişmedi.")+
                (if(candidates>0) "\nİzinleri doğrulanmış yayıncı kataloglarını Scanner'da kalite testine alabilirsiniz." else "")
            runOnUiThread {
                readingJsonInbox=false; busy=false
                if(isDestroyed || isFinishing) return@runOnUiThread
                if(progress.isShowing) progress.dismiss()
                AlertDialog.Builder(this).setTitle("JSON yükleme sonucu").setMessage(report)
                    .setNeutralButton("Kayıtlar") { _,_ -> showJsonInboxArchive() }
                    .setNegativeButton("Kapat",null).show()
            }
        }.start()
    }
    private fun showJsonInboxArchive() {
        if(readingJsonInbox || isFinishing || isDestroyed) return
        try {
            val rows=jsonInboxReadArchive()
            if(rows.length()==0) {
                AlertDialog.Builder(this).setTitle("Kayıtlı JSON raporları")
                    .setMessage("Henüz JSON raporu kaydedilmedi.")
                    .setPositiveButton("Tamam") { _,_ -> showJsonInboxMenu() }.show()
                return
            }
            val ordered=(0 until rows.length()).reversed().map { rows.getJSONObject(it) }
            val labels=ordered.map { it.getString("label")+"\n"+it.getString("kind")+" • "+it.getString("date") }.toTypedArray()
            AlertDialog.Builder(this).setTitle("Kayıtlı JSON raporları (${rows.length()}/$jsonInboxCap)")
                .setItems(labels) { _,i -> showJsonInboxRecord(ordered[i]) }
                .setNegativeButton("Geri") { _,_ -> showJsonInboxMenu() }.show()
        } catch(e:Exception) {
            AlertDialog.Builder(this).setTitle("Kayıtlı JSON raporları")
                .setMessage("Arşiv okunamadı. Üzerine yazılmadı.").setPositiveButton("Kapat",null).show()
        }
    }
    private fun showJsonInboxRecord(row:JSONObject) {
        try {
            val label=row.getString("label")
            val kind=row.getString("kind")
            val report=row.getString("report")
            val id=row.getString("id")
            val dialog=AlertDialog.Builder(this).setTitle(label)
                .setMessage(kind+"\n"+row.getString("date")+"\n\n"+report)
                .setNegativeButton("Geri") { _,_ -> showJsonInboxArchive() }
                .setNeutralButton("Raporu sil") { _,_ ->
                    AlertDialog.Builder(this).setTitle("JSON raporunu sil")
                        .setMessage("Yalnızca bu arşiv raporu silinecek. Asıl JSON, kanallar ve diğer kayıtlar korunacak.")
                        .setNegativeButton("İptal") { _,_ -> showJsonInboxRecord(row) }
                        .setPositiveButton("Sil") { _,_ -> deleteJsonInboxReport(id) }.show()
                }
            if(kind=="İnceleme envanteri") dialog.setPositiveButton("Yerel özete seç") { _,_ ->
                AlertDialog.Builder(this).setTitle("İnceleme özeti seç")
                    .setMessage("Bu rapor son yerel inceleme özeti olacak. Diğer arşiv raporları, bağlı ortak dosya ve kanallar değişmeyecek.")
                    .setNegativeButton("İptal") { _,_ -> showJsonInboxRecord(row) }
                    .setPositiveButton("Seç") { _,_ ->
                        val ok=runCatching { reviewInventoryPrefs.edit().putString("report",report).commit() }.getOrDefault(false)
                        toast(if(ok) "Yerel inceleme özeti seçildi." else "Özet seçilemedi.")
                        showJsonInboxArchive()
                    }.show()
            }
            dialog.show()
        } catch(e:Exception) { showJsonInboxArchive() }
    }
    private fun deleteJsonInboxReport(id:String) {
        if(readingJsonInbox) return
        val ok=runCatching {
            val old=jsonInboxReadArchive()
            val next=JSONArray()
            for(i in 0 until old.length()) {
                val row=old.getJSONObject(i)
                if(id!=row.getString("id")) next.put(row)
            }
            jsonInboxPrefs.edit().putString("reports",next.toString()).commit()
        }.getOrDefault(false)
        toast(if(ok) "Rapor silindi." else "Rapor silinemedi.")
        showJsonInboxArchive()
    }

    private fun openManagementFolder() {
        if(busy || trialBusy) { toast("Liste işlemi devam ediyor"); return }
        val target=category
        val extras=mutableListOf<Pair<String,()->Unit>>()
        when(target) {
            iptvTrial -> { extras.add("Tüm deneme listesini kaydet" to { chooseDestination(null) }); extras.add("Kaydedilen kanalları yönet" to { chooseDeleteCategory() }); extras.add("Ayarlar" to { select(settings) }) }
            iptv -> { extras.add("Liste seç" to { namedIptvChoose(false) }); extras.add("Liste sil" to { namedIptvChoose(true) }); extras.add("Kaydedilen IPTV Kanalları" to { source=Source.FILE; selectedFile=permanentIptvId; group="Tüm Kanallar"; render() }) }
            sports -> extras.add("Yayın adresini değiştir" to { chooseSportEdit() })
            turkey -> extras.add("Yayın adresini değiştir" to { chooseTurkeyEdit() })
            news -> extras.add("Yayın adresini değiştir" to { chooseNewsEdit() })
            cinema,series,docs -> extras.add("${vodName()} adresini değiştir" to { chooseMovieEdit() })
            trial -> { extras.add("Kanal gönder" to { chooseWorldSend() }); extras.add("Tüm deneme listesini kaydet" to { chooseWorldDestination(null) }); extras.add("Ayarlar" to { select(settings) }) }
        }
        if(target==trial || target==iptvTrial) extras.add("JSON YÜKLE / KAYDET" to { showJsonInboxMenu() })
        if(target==iptvTrial) extras.add("Scanner'a M3U dosyası gönder" to { pickFile(533) })
        if(target==trial || target==iptvTrial) {
            extras.add(0,"Otomatik Kategori Bulma" to { chooseTrialCategoryScan(target) })
        }
        val options=(listOf("M3U URL ile yükleme", "M3U dosyadan yükleme", "Kanal silme", "Kanal taşıma", "İsim değiştirme")+extras.map { it.first }).toMutableList()
        val hasAutoCountry=supportsCountryReview(target)
        if(hasAutoCountry) options.add(2,"Ülke Bulma (Otomatik / Onaylı)")
        AlertDialog.Builder(this).setTitle("$target • Yönetim")
            .setItems(options.toTypedArray()) { _,selected ->
                if(hasAutoCountry && selected==2) {
                    confirmAutoCountry(target)
                    return@setItems
                }
                val i=if(hasAutoCountry && selected>2) selected-1 else selected
                if(i>=5) { extras[i-5].second.invoke(); return@setItems }
                when(i) {
                    0 -> when(target) {
                        world -> permanentWorldUrl()
                        trial -> m3uTrial(true)
                        iptvTrial -> m3uTrial()
                        iptv -> namedIptvUrl()
                        turkey -> turkeyUrl()
                        sports -> sportUrl()
                        news -> newsUrl()
                        favorites -> favoriteImportUrl()
                        else -> movieUrl()
                    }
                    1 -> when(target) {
                        world -> pickFile(512)
                        trial -> { pendingWorldCountry=null; pickFile(502) }
                        iptvTrial -> pickFile(503)
                        iptv -> pickFile(510)
                        turkey -> pickFile(509)
                        sports -> pickFile(507)
                        news -> pickFile(508)
                        favorites -> pickFile(511)
                        else -> pickFile(when(target) { series->505; docs->506; else->504 })
                    }
                    2 -> when(target) {
                        world,trial -> manageWorld(target==trial)
                        iptv,iptvTrial -> AlertDialog.Builder(this).setTitle("Kanal silme").setItems(arrayOf("Tek kanal sil","Çoklu kanal sil","Tüm kanalları sil")) { _,j -> if(j==2) { if(target==iptvTrial) clearTrial(false) else clearSelectedIptv() } else chooseIptvDelete(j==1) }.show()
                        else -> manageSavedCategory(target)
                    }
                    3 -> AlertDialog.Builder(this).setTitle("Kanal taşıma").setItems(arrayOf("Tek kanal taşı","Çoklu kanal taşı")) { _,j ->
                        when(target) { world,trial -> moveWorldFolder(target==trial,j==1); iptvTrial -> chooseTrialMove(j==1); else -> chooseCategoryMove(j==1) }
                    }.show()
                    4 -> if(target==world || target==trial) pickManagedCountry(target==trial) { c -> pickManagedChannel(target==trial,c,false,true) } else chooseRename()
                }
            }.setNegativeButton("Kapat",null).show()
    }
    // Metadata-only category review. Does not change the trial database or contact sources.
    private enum class TrialCategoryKind(val title:String,val bucket:String,val key:String) {
        CINEMA("Sinema","saved_movies","film"),
        SERIES("Dizi","saved_series","dizi"),
        DOCS("Belgesel","saved_docs","belgesel"),
        NEWS("Haber","saved_news","haber"),
        SPORTS("Spor","saved_sports","spor")
    }
    private val trialCategoryWords=mapOf(
        TrialCategoryKind.CINEMA to setOf("sinema","cinema","kino","film","filmler","films","movie","movies","cine","peliculas","spielfilm"),
        TrialCategoryKind.SERIES to setOf("dizi","diziler","series","serien","telenovela","telenovelas"),
        TrialCategoryKind.DOCS to setOf("belgesel","belgeseller","documentary","documentaries","documentaire","documentaires","doku","dokus","dokumentation","documental","documentales"),
        TrialCategoryKind.NEWS to setOf("haber","haberler","news","nachrichten","noticias","notizie","nouvelles","nieuws"),
        TrialCategoryKind.SPORTS to setOf("spor","sport","sports","sportif","deporte","deportes","calcio","futbol","football","soccer","basketbol","basketball","tenis","tennis","volleyball","voleybol","hockey")
    )
    private val trialCategoryTokens=Regex("[^a-z0-9]+")
    private val trialCategoryBlocked=Regex("""(?:18\s*\+|\b(?:xxx|adult|adults|adultos|adultes|porn|porno|pornography|erotik|erotic|yetiskin|erwachsene|nsfw)\b)""",RegexOption.IGNORE_CASE)
    private fun trialCategoryKind(c:Channel):TrialCategoryKind? {
        val name=aiNormalize(c.name)
        val group=aiNormalize(c.group)
        if(trialCategoryBlocked.containsMatchIn(name+" "+group)) return null
        if(!c.url.startsWith("https://")) return null
        val tokens=trialCategoryTokens.split(name+" "+group).toSet()
        val matches=TrialCategoryKind.values().filter { k -> trialCategoryWords.getValue(k).any { it in tokens } }.toMutableSet()
        val known=aiPublicCategory(c.country,c.name)
        if(known!=null) {
            val knownKind=TrialCategoryKind.values().firstOrNull { it.key==known } ?: return null
            matches.add(knownKind)
        }
        return matches.singleOrNull()
    }
    private fun chooseTrialCategoryScan(origin:String) {
        if((origin!=trial && origin!=iptvTrial) || category!=origin) return
        if(busy || trialBusy) { toast("Liste işlemi devam ediyor"); return }
        val kinds=TrialCategoryKind.values()
        val labels=kinds.map { "${it.title} kanallarını bul" }+"Tüm kategorileri otomatik belirle"
        AlertDialog.Builder(this).setTitle("Otomatik Kategori Bulma")
            .setItems(labels.toTypedArray()) { _,i -> scanTrialCategories(origin,kinds.getOrNull(i)) }
            .setNegativeButton("İptal",null).show()
    }
    private fun scanTrialCategories(origin:String,only:TrialCategoryKind?) {
        if((origin!=trial && origin!=iptvTrial) || category!=origin) return
        if(busy || trialBusy) { toast("Liste işlemi devam ediyor"); return }
        busy=true
        val progress=importStatus("Kayıtlı kanalların kategori bilgileri inceleniyor...")
        Thread {
            val found=TrialCategoryKind.values().toList().associateWith { mutableListOf<Channel>() }
            var scanned=0; var unclassified=0
            val ok=runCatching {
                val where=if(origin==trial) "(bucket='world' OR (bucket='cache' AND NOT EXISTS (SELECT 1 FROM ch AS w WHERE w.bucket='world' AND w.url=ch.url)))" else "bucket='iptv'"
                db.rawQuery("SELECT name,url,country,hls,grp FROM ch WHERE $where ORDER BY id",null).use { cursor ->
                    while(cursor.moveToNext()) {
                        val c=Channel(cursor.getString(0),cursor.getString(1),cursor.getString(2),cursor.getInt(3)!=0,cursor.getString(4))
                        scanned++
                        val k=trialCategoryKind(c)
                        if(k==null) unclassified++ else if(only==null || only==k) found.getValue(k).add(c)
                    }
                }
            }.isSuccess
            runOnUiThread {
                busy=false
                if(!isDestroyed && !isFinishing) {
                    progress.dismiss()
                    if(category==origin && screen==null && !homeVisible) {
                        if(!ok) toast("Kategori incelemesi tamamlanamadı")
                        else if(only!=null) showTrialCategoryRecords(origin,only,found.getValue(only),null)
                        else showTrialCategorySummary(origin,found,scanned,unclassified)
                    } else toast(if(ok) "Kategori incelemesi tamamlandı" else "Kategori incelemesi başarısız")
                }
            }
        }.start()
    }
    private fun showTrialCategorySummary(origin:String,found:Map<TrialCategoryKind,List<Channel>>,scanned:Int,unclassified:Int) {
        if(category!=origin || isDestroyed || isFinishing) return
        val kinds=TrialCategoryKind.values()
        val labels=kinds.map { "${it.title}: ${found.getValue(it).size} kanal" }
        AlertDialog.Builder(this).setTitle("Kategori sonucu • $scanned incelendi / $unclassified eşleşmedi")
            .setItems(labels.toTypedArray()) { _,i ->
                val k=kinds[i]
                showTrialCategoryRecords(origin,k,found.getValue(k)) { showTrialCategorySummary(origin,found,scanned,unclassified) }
            }.setNegativeButton("Kapat",null).show()
    }
    private fun showTrialCategoryRecords(origin:String,kind:TrialCategoryKind,items:List<Channel>,back:(()->Unit)?) {
        if(category!=origin || isDestroyed || isFinishing) return
        if(items.isEmpty()) {
            AlertDialog.Builder(this).setTitle(kind.title).setMessage("Bu kategoride belirgin bir eşleşme bulunamadı. Deneme kayıtları değişmedi.")
                .setPositiveButton("Tamam") { _,_ -> back?.invoke() }.show()
            return
        }
        val box=LinearLayout(this).apply { orientation=LinearLayout.VERTICAL }
        box.addView(text("Tek kanal için listede OK • Tüm kategori için Tümünü kaydet").apply { textSize=15f })
        val dialog=AlertDialog.Builder(this).setTitle("${kind.title} • ${items.size} kanal")
            .setView(box)
            .setNeutralButton("Tümünü kaydet",null)
            .setNegativeButton(if(back==null) "Kapat" else "Geri") { _,_ -> back?.invoke() }
            .create()
        val lv=channelList(items) { i ->
            dialog.dismiss()
            confirmTrialCategorySave(origin,kind,listOf(items[i])) { showTrialCategoryRecords(origin,kind,items,back) }
        }
        box.addView(lv,LinearLayout.LayoutParams(-1,dp(280)))
        dialog.show()
        dialog.getButton(AlertDialog.BUTTON_NEUTRAL).setOnClickListener {
            dialog.dismiss()
            confirmTrialCategorySave(origin,kind,items) { showTrialCategoryRecords(origin,kind,items,back) }
        }
        lv.requestFocus()
    }
    private fun confirmTrialCategorySave(origin:String,kind:TrialCategoryKind,items:List<Channel>,after:()->Unit) {
        if(category!=origin || busy || trialBusy || items.isEmpty()) return
        val description=if(items.size==1) items.first().name else "${items.size} kanal"
        AlertDialog.Builder(this).setTitle("${kind.title} • Kaydetme onayı")
            .setMessage("$description ilgili ana kategoriye kopyalansın mı? Yalnızca kullanım izniniz olan, yaşa uygun HTTPS yayınları kaydedin. Ad ve kategori eşleşmesi izin, içerik uygunluğu veya oynatma doğrulaması değildir. Orijinal deneme kayıtları korunur.")
            .setPositiveButton("Onayla ve kaydet") { _,_ -> saveTrialCategoryRecords(origin,kind,items,after) }
            .setNegativeButton("İptal") { _,_ -> after() }
            .setOnCancelListener { after() }.show()
    }
    private fun saveTrialCategoryRecords(origin:String,kind:TrialCategoryKind,items:List<Channel>,after:()->Unit) {
        if((origin!=trial && origin!=iptvTrial) || category!=origin || busy || trialBusy || items.isEmpty()) return
        busy=true
        val progress=importStatus("${kind.title} kayıtları kaydediliyor...")
        Thread {
            val message=try {
                val database=db
                var added=0; var duplicate=0; var skipped=0
                database.beginTransactionNonExclusive()
                try {
                    val before=bucketCount(kind.bucket)
                    for(c in items) {
                        if(trialCategoryKind(c)!=kind) { skipped++; continue }
                        if(insertDb(kind.bucket,c)) added++ else duplicate++
                        if(before+added>150000) throw ListLimit()
                    }
                    database.setTransactionSuccessful()
                } finally { database.endTransaction() }
                "$added yeni kayıt • $duplicate tekrar • $skipped uygun değil"
            } catch(ex:Exception) { "Kaydetme başarısız; eski kayıtlar korunuyor." }
            runOnUiThread {
                busy=false
                if(!isDestroyed && !isFinishing) {
                    progress.dismiss()
                    if(category==origin && screen==null && !homeVisible) {
                        AlertDialog.Builder(this).setTitle("${kind.title} • Kayıt sonucu").setMessage(message)
                            .setPositiveButton("Tamam") { _,_ -> after() }.setOnCancelListener { after() }.show()
                    } else toast(message)
                }
            }
        }.start()
    }
    // Automatic mode only reclassifies records without a recognized ISO country code.
    // Never delete, merge, rename, or move a record between storage buckets.
    private fun supportsCountryReview(target:String)=target==world || target==trial || target==iptvTrial
    private fun countryReviewBucket(target:String):String=when(target) {
        trial -> "world"
        iptvTrial -> "iptv"
        else -> error("Invalid country review section")
    }
    private fun confirmAutoCountry(target:String) {
        if(!supportsCountryReview(target)) return
        if(busy || trialBusy) { toast("Liste işlemi devam ediyor"); return }
        AlertDialog.Builder(this).setTitle("$target • Ülke Bulma")
            .setItems(arrayOf("Tam Otomatik Ülke Bulma","Onaylı Ülke Bulma (Tek Tek)")) { _,i ->
                if(i==0) {
                    AlertDialog.Builder(this).setTitle("Tam otomatik")
                        .setMessage("Yalnızca ülkesi belirlenmemiş kanallar incelenecek. Mevcut ülke atamaları korunacak.")
                        .setPositiveButton("Başlat") { _,_ -> autoCountry(target) }
                        .setNegativeButton("İptal",null).show()
                } else {
                    AlertDialog.Builder(this).setTitle("Onaylı ülke bulma")
                        .setItems(arrayOf("Ülkesi belirlenmemiş kanallar","Tüm kayıtlı kanallar")) { _,scope -> startCountryReview(target,scope==1) }
                        .setNegativeButton("İptal",null).show()
                }
            }.setNegativeButton("İptal",null).show()
    }
    private data class ReviewCountry(val key:Long,val name:String,val country:String,val suggestion:String)
    private class CountryReview(val target:String,val original:List<Channel>,val rows:List<ReviewCountry>) {
        var position=0
        val approved=linkedMapOf<Long,String>()
    }
    private val reviewCountryCodes by lazy { Collator.getInstance(tr).let { collator -> codes.sortedWith { a,b -> collator.compare(countryName(a),countryName(b)) } } }
    private fun startCountryReview(target:String,all:Boolean) {
        if(busy || trialBusy || !supportsCountryReview(target)) return
        busy=true
        val original=if(target==world) channels.toList() else emptyList<Channel>()
        val progress=importStatus("Ülke önerileri hazırlanıyor...")
        Thread {
            val result=runCatching {
                val rows=ArrayList<ReviewCountry>()
                fun add(key:Long,name:String,country:String,grp:String) {
                    if(!all && country in codes) return
                    val proposed=detectStoredCountry(name,grp,"ZZ")
                    rows.add(ReviewCountry(key,name,country,if(proposed in codes) proposed else if(country in codes) country else "ZZ"))
                }
                if(target==world) original.forEachIndexed { i,c -> add(i.toLong(),c.name,c.country,c.group) }
                else db.rawQuery("SELECT id,name,country,grp FROM ch WHERE bucket=? ORDER BY id",arrayOf(countryReviewBucket(target))).use { cursor ->
                    while(cursor.moveToNext()) add(cursor.getLong(0),cursor.getString(1),cursor.getString(2),cursor.getString(3))
                }
                CountryReview(target,original,rows)
            }
            runOnUiThread {
                if(!isDestroyed && !isFinishing) {
                    progress.dismiss()
                    val review=result.getOrNull()
                    if(review==null || review.rows.isEmpty()) { busy=false; toast(if(review==null) "Liste okunamadı" else "İncelenecek kanal bulunamadı") }
                    else showCountryReview(review)
                } else busy=false
            }
        }.start()
    }
    private fun showCountryReview(review:CountryReview) {
        if(isDestroyed || isFinishing) { busy=false; return }
        if(review.position>=review.rows.size) { finishCountryReview(review); return }
        val row=review.rows[review.position]
        fun advance(code:String?) {
            if(code!=null && code in codes && code!=row.country) review.approved[row.key]=code
            review.position++
            showCountryReview(review)
        }
        val options=mutableListOf<String>()
        if(row.suggestion in codes) options.add("Onayla: ${flag(row.suggestion)} ${countryName(row.suggestion)}")
        options.add("Ülkeyi değiştir / seç")
        options.add("Atla")
        options.add("Onaylananları kaydet ve bitir")
        val hasSuggestion=row.suggestion in codes
        val currentLabel=if(row.country in codes) "${flag(row.country)} ${countryName(row.country)}" else "Ülkesi Belirtilmemiş"
        val suggestedLabel=if(hasSuggestion) "${flag(row.suggestion)} ${countryName(row.suggestion)}" else "Öneri bulunamadı"
        val dialog=AlertDialog.Builder(this).setTitle("${review.position+1}/${review.rows.size} • ${row.name}\nMevcut: $currentLabel\nÖneri: $suggestedLabel")
            .setItems(options.toTypedArray()) { _,i ->
                if(hasSuggestion && i==0) advance(row.suggestion)
                else when(if(hasSuggestion) i-1 else i) {
                    0 -> {
                        val picker=AlertDialog.Builder(this).setTitle("Ülke seçin • ${row.name}")
                            .setItems(reviewCountryCodes.map { "${flag(it)} ${countryName(it)}" }.toTypedArray()) { _,j -> advance(reviewCountryCodes[j]) }
                            .setNegativeButton("Geri") { _,_ -> showCountryReview(review) }.create()
                        picker.setOnCancelListener { showCountryReview(review) }
                        picker.show()
                    }
                    1 -> advance(null)
                    2 -> finishCountryReview(review)
                }
            }.setNegativeButton("İptal") { _,_ -> cancelCountryReview(review) }.create()
        dialog.setOnCancelListener { cancelCountryReview(review) }
        dialog.show()
    }
    private fun cancelCountryReview(review:CountryReview) {
        if(review.approved.isEmpty()) { busy=false; return }
        val d=AlertDialog.Builder(this).setTitle("Onaylı ülke bulma")
            .setMessage("${review.approved.size} değişiklik henüz kaydedilmedi.")
            .setPositiveButton("Kaydet") { _,_ -> finishCountryReview(review) }
            .setNegativeButton("Vazgeç") { _,_ -> busy=false }
            .setNeutralButton("Devam et") { _,_ -> showCountryReview(review) }.create()
        d.setOnCancelListener { showCountryReview(review) }
        d.show()
    }
    private fun finishCountryReview(review:CountryReview) {
        if(review.approved.isEmpty()) { busy=false; toast("Ülke bilgisi değiştirilmedi"); return }
        val progress=importStatus("Onaylanan ülkeler kaydediliyor...")
        val changes=review.approved.toMap()
        Thread {
            var updated:List<Channel>?=null
            val ok=try {
                if(review.target==world) {
                    val next=review.original.mapIndexed { i,c -> changes[i.toLong()]?.let { c.copy(country=it) } ?: c }
                    check(write("world_management_v1","channels",next))
                    updated=next
                } else {
                    val database=db
                    database.beginTransactionNonExclusive()
                    try {
                        database.compileStatement("UPDATE ch SET country=? WHERE bucket=? AND id=? AND country=?").use { stmt ->
                            for(row in review.rows) {
                                val code=changes[row.key] ?: continue
                                stmt.clearBindings(); stmt.bindString(1,code); stmt.bindString(2,countryReviewBucket(review.target)); stmt.bindLong(3,row.key); stmt.bindString(4,row.country)
                                check(stmt.executeUpdateDelete()==1)
                            }
                        }
                        database.setTransactionSuccessful()
                    } finally { database.endTransaction() }
                }
                true
            } catch(ex:Exception) { false }
            runOnUiThread {
                updated?.let { channels.clear(); channels.addAll(it); saved.clear(); saved.addAll(it) }
                busy=false
                if(!isDestroyed && !isFinishing) {
                    progress.dismiss()
                    if(category==review.target && screen==null && !homeVisible) render()
                    toast(if(ok) "${changes.size} kanalın ülkesi güncellendi" else "Ülke kayıt işlemi başarısız")
                }
            }
        }.start()
    }
    private data class CountryScanResult(val scanned:Int,val missing:Int,val changed:Int)
    private fun autoCountry(target:String) {
        if(busy || trialBusy || !supportsCountryReview(target)) { toast("Liste işlemi devam ediyor"); return }
        busy=true
        val original=if(target==world) channels.toList() else emptyList<Channel>()
        val progress=importStatus("$target • Ülkeler inceleniyor...")
        fun report(scanned:Int,changed:Int) {
            runOnUiThread {
                if(!isDestroyed && !isFinishing && progress.isShowing) {
                    progress.setMessage("$target • $scanned kanal incelendi, $changed ülke bulundu")
                }
            }
        }
        Thread {
            var next:List<Channel>?=null
            val message=try {
                val result=if(target==world) {
                    var scanned=0; var missing=0; var changed=0
                    val updated=original.map { c ->
                        scanned++
                        val out=if(c.country in codes) c else {
                            missing++
                            val detected=detectStoredCountry(c.name,c.group,"ZZ")
                            if(detected in codes) { changed++; c.copy(country=detected) } else c
                        }
                        if(scanned%1000==0) report(scanned,changed)
                        out
                    }
                    if(changed>0) {
                        check(write("world_management_v1","channels",updated))
                        next=updated
                    }
                    CountryScanResult(scanned,missing,changed)
                } else classifyTrialCountries(countryReviewBucket(target)) { scanned,changed -> report(scanned,changed) }
                "${result.scanned} kanal incelendi • ${result.changed} ülke bulundu • ${result.missing-result.changed} belirlenemedi"
            } catch(ex:Exception) { "Ülke belirleme tamamlanamadı; kayıtlarınızı kontrol edin" }
            runOnUiThread {
                next?.let { channels.clear(); channels.addAll(it); saved.clear(); saved.addAll(it) }
                busy=false
                if(!isDestroyed && !isFinishing) {
                    progress.dismiss()
                    if(category==target && screen==null && !homeVisible) render()
                    toast(message)
                }
            }
        }.start()
    }
    private fun classifyTrialCountries(bucket:String,report:(Int,Int)->Unit):CountryScanResult {
        // Change only country metadata in the selected trial bucket.
        // The independently refreshed cache and all other buckets remain untouched.
        require(bucket=="world" || bucket=="iptv")
        val database=db
        var scanned=0; var missing=0; var changed=0; var lastId=0L
        database.beginTransactionNonExclusive()
        try {
            database.compileStatement("UPDATE ch SET country=? WHERE bucket=? AND id=? AND country=?").use { update ->
                while(true) {
                    val batch=mutableListOf<Triple<Long,String,String>>()
                    val groups=mutableListOf<String>()
                    database.rawQuery("SELECT id,name,country,grp FROM ch WHERE bucket=? AND id>? ORDER BY id LIMIT 512",arrayOf(bucket,lastId.toString())).use { cursor ->
                        while(cursor.moveToNext()) {
                            batch.add(Triple(cursor.getLong(0),cursor.getString(1),cursor.getString(2)))
                            groups.add(cursor.getString(3))
                        }
                    }
                    if(batch.isEmpty()) break
                    batch.forEachIndexed { index,row ->
                        val (id,name,country)=row
                        scanned++
                        if(country !in codes) {
                            missing++
                            val detected=detectStoredCountry(name,groups[index],"ZZ")
                            if(detected in codes) {
                                update.clearBindings()
                                update.bindString(1,detected); update.bindString(2,bucket)
                                update.bindLong(3,id); update.bindString(4,country)
                                check(update.executeUpdateDelete()==1)
                                changed++
                            }
                        }
                        if(scanned%1000==0) report(scanned,changed)
                    }
                    lastId=batch.last().first
                }
            }
            database.setTransactionSuccessful()
        } finally { database.endTransaction() }
        return CountryScanResult(scanned,missing,changed)
    }
    private fun favoriteImportUrl() {
        val e=input("İzinli M3U URL")
        AlertDialog.Builder(this).setTitle("Favori listesi yükle").setView(e).setPositiveButton("Yükle") { _,_ ->
            val u=e.text.toString().trim()
            if(busy || !(u.startsWith("https://") || u.startsWith("http://"))) return@setPositiveButton
            busy=true
            Thread {
                val msg=try { "${importRemotePlaylist(u,"saved_favorites")} kayıt eklendi" } catch(ex:Exception) { connectionError(ex) }
                runOnUiThread { busy=false; if(!isDestroyed && !isFinishing) { select(favorites); toast(msg) } }
            }.start()
        }.setNegativeButton("İptal",null).show()
    }
    private fun moveWorldFolder(isTrial:Boolean,multiple:Boolean) {
        if(busy || trialBusy) return
        pickManagedCountry(isTrial) { code ->
            val a=if(isTrial) dbList("world",countryFilter=code,includeCache=true) else channels.filter { it.country==code }
            if(a.isEmpty()) return@pickManagedCountry
            val selected=linkedSetOf<Int>()
            fun position() {
                if(selected.isEmpty()) return
                val max=a.size-selected.size+1
                val e=input("Yeni sıra (1-$max)"); e.inputType=android.text.InputType.TYPE_CLASS_NUMBER
                AlertDialog.Builder(this).setTitle("Yeni sıra").setView(e).setPositiveButton("Taşı") { _,_ ->
                    val n=e.text.toString().toIntOrNull()
                    if(n==null || n !in 1..max) { toast("Geçersiz sıra"); return@setPositiveButton }
                    val next=a.filterIndexed { i,_ -> i !in selected }.toMutableList(); next.addAll(n-1,selected.sorted().map { a[it] })
                    val ok=try {
                        if(!isTrial) { val iterator=next.iterator(); storeWorld(channels.map { if(it.country==code) iterator.next() else it }) }
                        else {
                            db.beginTransaction()
                            try {
                                next.forEachIndexed { rank,c -> db.execSQL("INSERT OR REPLACE INTO category_order(channel_id,rank) SELECT id,? FROM ch WHERE bucket IN ('world','cache') AND url=?",arrayOf<Any>(rank,c.url)) }
                                db.setTransactionSuccessful(); true
                            } finally { db.endTransaction() }
                        }
                    } catch(ex:Exception) { false }
                    toast(if(ok) "Sıralama kaydedildi" else "Sıralama kaydedilemedi"); render()
                }.setNegativeButton("İptal",null).show()
            }
            if(multiple) AlertDialog.Builder(this).setTitle("Kanalları seçin").setMultiChoiceItems(a.map { it.name }.toTypedArray(),null) { _,i,checked -> if(checked) selected.add(i) else selected.remove(i) }.setPositiveButton("Devam") { _,_ -> position() }.setNegativeButton("İptal",null).show()
            else { val d=AlertDialog.Builder(this).setTitle("Kanal seçin").setNegativeButton("İptal",null).create(); d.setView(channelList(a) { i -> selected.add(i); d.dismiss(); position() }); d.show() }
        }
    }
    private val trialOrder = "CASE WHEN (SELECT rank FROM iptv_order WHERE channel_id=ch.id) IS NULL THEN 1 ELSE 0 END, (SELECT rank FROM iptv_order WHERE channel_id=ch.id), id"
    private fun chooseTrialMove(multiple:Boolean) {
        if(busy || screen!=null || category!=iptvTrial) return
        val a=dbList("iptv")
        if(a.isEmpty()) { toast("Kanal bulunamadı"); return }
        val selected=HashSet<Int>()
        fun destination() {
            val max=a.size-selected.size+1
            val e=input("Yeni sıra (1-$max)")
            e.inputType=android.text.InputType.TYPE_CLASS_NUMBER
            val d=AlertDialog.Builder(this).setTitle("${selected.size} kanal için yeni sıra").setView(e).setPositiveButton("Taşı",null).setNegativeButton("İptal",null).create()
            d.show()
            d.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                val pos=e.text.toString().toIntOrNull()
                if(pos==null || pos !in 1..max) { toast("1-$max arasında sıra girin") }
                else { d.dismiss(); AlertDialog.Builder(this).setMessage("${selected.size} kanal $pos. sıraya taşınsın mı?").setPositiveButton("Evet") { _,_ -> moveTrial(selected.toSet(),pos,a.size) }.setNegativeButton("Hayır",null).show() }
            }
        }
        if(!multiple) {
            val d=AlertDialog.Builder(this).setTitle("Taşınacak kanal").setNegativeButton("İptal",null).create()
            val lv=channelList(a) { i -> selected.add(i); d.dismiss(); destination() }
            d.setView(lv); d.show(); lv.requestFocus(); return
        }
        val box=LinearLayout(this).apply { orientation=LinearLayout.VERTICAL }
        val count=text("0 kanal seçildi • OK ile işaretleyin"); box.addView(count)
        val lv=ListView(this).apply {
            adapter=object:BaseAdapter() {
                override fun getCount()=a.size
                override fun getItem(position:Int)=a[position]
                override fun getItemId(position:Int)=position.toLong()
                override fun getView(position:Int,convertView:View?,parent:ViewGroup?):View {
                    val v=convertView as? TextView ?: this@MainActivity.text("")
                    v.text="${if(position in selected) "☑" else "☐"} ${position+1}. ${a[position].name}"; return v
                }
            }
            setOnItemClickListener { _,_,i,_ -> if(!selected.add(i)) selected.remove(i); count.text="${selected.size} kanal seçildi"; (adapter as BaseAdapter).notifyDataSetChanged() }
        }
        box.addView(lv,LinearLayout.LayoutParams(-1,dp(280)))
        val d=AlertDialog.Builder(this).setTitle("Çoklu kanal taşı").setView(box).setPositiveButton("Devam",null).setNegativeButton("İptal",null).create()
        d.show(); d.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener { if(selected.isEmpty()) toast("Önce kanal seçin") else { d.dismiss(); destination() } }; lv.requestFocus()
    }
    private fun moveTrial(selected:Set<Int>,position:Int,expected:Int) {
        if(busy || category!=iptvTrial) return
        busy=true
        val progress=AlertDialog.Builder(this).setMessage("Sıralama kaydediliyor...").setCancelable(false).create(); progress.show()
        Thread {
            val ok=try {
                val database=db; database.beginTransaction()
                try {
                    val ids=database.rawQuery("SELECT id FROM ch WHERE bucket='iptv' ORDER BY $trialOrder",null).use { c -> LongArray(c.count).also { arr -> var i=0; while(c.moveToNext()) arr[i++]=c.getLong(0) } }
                    check(ids.size==expected)
                    val moved=LongArray(selected.size)
                    val rest=LongArray(ids.size-selected.size)
                    var m=0; var r=0
                    ids.forEachIndexed { i,id -> if(i in selected) moved[m++]=id else rest[r++]=id }
                    val reordered=LongArray(ids.size)
                    val offset=position-1
                    rest.copyInto(reordered,0,0,offset)
                    moved.copyInto(reordered,offset)
                    rest.copyInto(reordered,offset+moved.size,offset)
                    database.delete("iptv_order",null,null)
                    database.compileStatement("INSERT INTO iptv_order(channel_id,rank) VALUES(?,?)").use { stmt -> reordered.forEachIndexed { i,id -> stmt.bindLong(1,id); stmt.bindLong(2,i.toLong()); stmt.executeInsert() } }
                    database.setTransactionSuccessful()
                } finally { database.endTransaction() }; true
            } catch(e:Exception) { false }
            runOnUiThread { busy=false; if(!isDestroyed && !isFinishing) { progress.dismiss(); if(ok) { trialQuery=""; render() }; toast(if(ok) "Sıralama kaydedildi" else "Taşıma başarısız; eski sıra korundu") } }
        }.start()
    }
    private fun chooseCategoryMove(multiple:Boolean) {
        if(busy || screen!=null || category !in permanentBuckets) return
        val bucket=if(category!=iptv) permanentBuckets[category] else if(isPermanentIptv()) "saved_iptv" else namedBucket()
        val fileId=if(bucket==null && source==Source.FILE) selectedFile else null
        val connectionId=if(bucket==null && source!=Source.FILE) selectedConnection else null
        val a=if(bucket!=null) dbList(bucket) else allIptv()
        if(a.isEmpty()) { toast("Kanal bulunamadı"); return }
        val selected=HashSet<Int>()
        fun destination() {
            val max=a.size-selected.size+1
            val e=input("Yeni sıra (1-$max)")
            e.inputType=android.text.InputType.TYPE_CLASS_NUMBER
            val d=AlertDialog.Builder(this).setTitle("${selected.size} kanal için yeni sıra").setView(e).setPositiveButton("Taşı",null).setNegativeButton("İptal",null).create()
            d.show()
            d.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                val pos=e.text.toString().toIntOrNull()
                if(pos==null || pos !in 1..max) { toast("1-$max arasında sıra girin") }
                else { d.dismiss(); AlertDialog.Builder(this).setMessage("${selected.size} kanal $pos. sıraya taşınsın mı?").setPositiveButton("Evet") { _,_ -> moveCategoryOrder(bucket,fileId,connectionId,selected.toSet(),pos,a.size) }.setNegativeButton("Hayır",null).show() }
            }
        }
        if(!multiple) {
            val d=AlertDialog.Builder(this).setTitle("Taşınacak kanal").setNegativeButton("İptal",null).create()
            val lv=channelList(a) { i -> selected.add(i); d.dismiss(); destination() }
            d.setView(lv); d.show(); lv.requestFocus(); return
        }
        val box=LinearLayout(this).apply { orientation=LinearLayout.VERTICAL }
        val count=text("0 kanal seçildi • OK ile işaretleyin"); box.addView(count)
        val lv=ListView(this).apply {
            adapter=object:BaseAdapter() {
                override fun getCount()=a.size
                override fun getItem(position:Int)=a[position]
                override fun getItemId(position:Int)=position.toLong()
                override fun getView(position:Int,convertView:View?,parent:ViewGroup?):View {
                    val v=convertView as? TextView ?: this@MainActivity.text("")
                    v.text="${if(position in selected) "☑" else "☐"} ${position+1}. ${a[position].name}"; return v
                }
            }
            setOnItemClickListener { _,_,i,_ -> if(!selected.add(i)) selected.remove(i); count.text="${selected.size} kanal seçildi"; (adapter as BaseAdapter).notifyDataSetChanged() }
        }
        box.addView(lv,LinearLayout.LayoutParams(-1,dp(280)))
        val d=AlertDialog.Builder(this).setTitle("Çoklu kanal taşı").setView(box).setPositiveButton("Devam",null).setNegativeButton("İptal",null).create()
        d.show(); d.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener { if(selected.isEmpty()) toast("Önce kanal seçin") else { d.dismiss(); destination() } }; lv.requestFocus()
    }
    private val categoryOrder = "CASE WHEN (SELECT rank FROM category_order WHERE channel_id=ch.id) IS NULL THEN 1 ELSE 0 END, (SELECT rank FROM category_order WHERE channel_id=ch.id), id"
    private fun moveCategoryOrder(bucket:String?,fileId:String?,connectionId:String?,selected:Set<Int>,position:Int,expected:Int) {
        if(busy || selected.isEmpty() || selected.any { it !in 0 until expected } || position !in 1..(expected-selected.size+1)) return
        busy=true
        val oldFiles=files.toList(); val oldConnections=connections.toList()
        val progress=AlertDialog.Builder(this).setMessage("Sıralama kaydediliyor...").setCancelable(false).create(); progress.show()
        Thread {
            var nextFiles:List<FileList>?=null
            var nextConnections:List<Connection>?=null
            val ok=try {
                if(bucket!=null) {
                    val database=db; database.beginTransaction()
                    try {
                        val ids=database.rawQuery("SELECT id FROM ch WHERE bucket=? ORDER BY $categoryOrder",arrayOf(bucket)).use { c -> LongArray(c.count).also { arr -> var i=0; while(c.moveToNext()) arr[i++]=c.getLong(0) } }
                        check(ids.size==expected)
                        val moved=LongArray(selected.size); val rest=LongArray(expected-selected.size)
                        var m=0; var r=0
                        ids.forEachIndexed { i,id -> if(i in selected) moved[m++]=id else rest[r++]=id }
                        val reordered=LongArray(expected); val offset=position-1
                        rest.copyInto(reordered,0,0,offset); moved.copyInto(reordered,offset); rest.copyInto(reordered,offset+moved.size,offset)
                        database.compileStatement("INSERT OR REPLACE INTO category_order(channel_id,rank) VALUES(?,?)").use { stmt -> reordered.forEachIndexed { i,id -> stmt.bindLong(1,id); stmt.bindLong(2,i.toLong()); stmt.executeInsert() } }
                        database.setTransactionSuccessful()
                    } finally { database.endTransaction() }
                } else {
                    fun reorder(items:List<Channel>):List<Channel> {
                        check(items.size==expected)
                        val moved=selected.sorted().map { items[it] }
                        val rest=items.filterIndexed { i,_ -> i !in selected }.toMutableList()
                        rest.addAll(position-1,moved); return rest
                    }
                    if(fileId!=null) {
                        check(oldFiles.any { it.id==fileId })
                        val updated=oldFiles.map { if(it.id==fileId) it.copy(channels=reorder(it.channels)) else it }
                        check(storeFiles(updated)); nextFiles=updated
                    } else {
                        check(connectionId!=null && oldConnections.any { it.id==connectionId })
                        val updated=oldConnections.map { if(it.id==connectionId) it.copy(channels=reorder(it.channels)) else it }
                        check(storeConnections(updated)); nextConnections=updated
                    }
                }; true
            } catch(e:Exception) { false }
            runOnUiThread {
                busy=false
                if(!isDestroyed && !isFinishing) {
                    progress.dismiss()
                    if(ok) {
                        nextFiles?.let { files.clear(); files.addAll(it) }
                        nextConnections?.let { connections.clear(); connections.addAll(it) }
                        trialQuery=""; turkeyGroup=null; group="Tüm Kanallar"; render()
                    }
                    toast(if(ok) "Sıralama kaydedildi" else "Taşıma başarısız; eski sıra korundu")
                }
            }
        }.start()
    }
    private fun chooseIptvDelete(multiple:Boolean) {
        if(busy || screen!=null) { toast("İşlem devam ediyor"); return }
        if(category!=iptv && category!=iptvTrial) return
        val bucket=if(category==iptvTrial) "iptv" else if(isPermanentIptv()) "saved_iptv" else namedBucket()
        val fileId=if(bucket==null && source==Source.FILE) selectedFile else null
        val connectionId=if(bucket==null && source!=Source.FILE) selectedConnection else null
        val a=active()
        if(a.isEmpty()) { toast("Kanal bulunamadı"); return }
        val label=binding.contentTitle.text.toString()
        fun confirm(indices:Set<Int>) {
            if(indices.isEmpty()) { toast("Önce kanal seçin"); return }
            val description=if(indices.size==1) a[indices.first()].name else "${indices.size} seçili kanal"
            AlertDialog.Builder(this).setTitle("Silme onayı")
                .setMessage("$label: $description silinsin mi? Diğer listeler korunur.")
                .setPositiveButton("Evet") { _,_ -> deleteIptvSelection(a,indices,bucket,fileId,connectionId) }
                .setNegativeButton("Hayır",null).show()
        }
        if(!multiple) {
            val dialog=AlertDialog.Builder(this).setTitle("Silinecek kanal").setNegativeButton("İptal",null).create()
            val lv=channelList(a) { i -> dialog.dismiss(); confirm(setOf(i)) }
            dialog.setView(lv); dialog.show(); lv.requestFocus(); return
        }
        val selected=HashSet<Int>()
        val box=LinearLayout(this).apply { orientation=LinearLayout.VERTICAL }
        val count=text("0 kanal seçildi • OK ile işaretleyin")
        box.addView(count)
        val lv=ListView(this).apply {
            adapter=object:BaseAdapter() {
                override fun getCount()=a.size
                override fun getItem(position:Int)=a[position]
                override fun getItemId(position:Int)=position.toLong()
                override fun getView(position:Int,convertView:View?,parent:ViewGroup?):View {
                    val v=convertView as? TextView ?: this@MainActivity.text("")
                    v.text="${if(position in selected) "☑" else "☐"} ${position+1}. ${a[position].name}"
                    return v
                }
            }
            setOnItemClickListener { _,_,i,_ ->
                if(!selected.add(i)) selected.remove(i)
                count.text="${selected.size} kanal seçildi • OK ile işaretleyin"
                (adapter as BaseAdapter).notifyDataSetChanged()
            }
        }
        box.addView(lv,LinearLayout.LayoutParams(-1,dp(280)))
        val dialog=AlertDialog.Builder(this).setTitle("Çoklu kanal sil")
            .setView(box).setPositiveButton("Seçilenleri sil",null).setNegativeButton("İptal",null).create()
        dialog.show()
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
            if(selected.isEmpty()) toast("Önce kanal seçin")
            else { dialog.dismiss(); confirm(selected.toSet()) }
        }
        lv.requestFocus()
    }
    private fun deleteIptvSelection(a:List<Channel>,indices:Set<Int>,bucket:String?,fileId:String?,connectionId:String?) {
        if(busy || indices.isEmpty()) return
        if(bucket !in listOf("iptv","saved_iptv",null) && bucket!=namedBucket()) return
        if(bucket==null && fileId==null && connectionId==null) return
        closeVideo(); right?.removeAllViews(); busy=true
        val oldFiles=files.toList(); val oldConnections=connections.toList()
        val progress=AlertDialog.Builder(this).setMessage("Seçilen kanallar siliniyor...").setCancelable(false).create(); progress.show()
        Thread {
            var nextFiles:List<FileList>?=null
            var nextConnections:List<Connection>?=null
            val message=try {
                val urls=indices.mapTo(HashSet<String>()) { a[it].url }
                var removed=0
                if(bucket!=null) {
                    val database=db
                    database.beginTransaction()
                    try {
                        for(url in urls) removed+=database.delete("ch","bucket=? AND url=?",arrayOf(bucket,url))
                        database.setTransactionSuccessful()
                    } finally { database.endTransaction() }
                } else if(fileId!=null) {
                    val updated=oldFiles.map { f ->
                        if(f.id!=fileId) f else {
                            val remaining=f.channels.filterNot { it.url in urls }; removed+=f.channels.size-remaining.size
                            f.copy(channels=remaining)
                        }
                    }
                    if(!storeFiles(updated)) error("Kayıt başarısız")
                    nextFiles=updated
                } else {
                    val updated=oldConnections.map { c ->
                        if(c.id!=connectionId) c else {
                            val remaining=c.channels.filterNot { it.url in urls }; removed+=c.channels.size-remaining.size
                            c.copy(channels=remaining)
                        }
                    }
                    if(!storeConnections(updated)) error("Kayıt başarısız")
                    nextConnections=updated
                }
                "$removed kanal silindi"
            } catch(e:Exception) { "Silme işlemi başarısız" }
            runOnUiThread {
                busy=false
                if(!isDestroyed && !isFinishing) {
                    progress.dismiss()
                    nextFiles?.let { files.clear(); files.addAll(it) }
                    nextConnections?.let { connections.clear(); connections.addAll(it) }
                    refreshDb(); render(); toast(message)
                }
            }
        }.start()
    }
    private fun allIptv():List<Channel> = if(namedBucket()!=null) dbList(namedBucket()!!) else if(isPermanentIptv()) dbList("saved_iptv") else if(source==Source.FILE) files.firstOrNull { it.id==selectedFile }?.channels ?: emptyList() else connections.firstOrNull { it.id==selectedConnection && it.source==source }?.channels ?: emptyList()
    private fun active():List<Channel> = when(category) {
        cinema, series, docs -> dbList(vodBucket(),query=trialQuery,groupFilter=movieGroup)
        sports -> dbList("saved_sports",query=trialQuery,groupFilter=sportGroup)
        turkey -> dbList("saved_tr",query=trialQuery,groupFilter=turkeyGroup)
        news -> dbList("saved_news",query=trialQuery,groupFilter=newsGroup)
        favorites -> dbList("saved_favorites",query=trialQuery,groupFilter=favoriteGroup)
        iptvTrial -> dbList("iptv", query=trialQuery)
        trial -> dbList("world", query=trialQuery, countryFilter=if(trialQuery.isBlank() && trialCountry!="ALL") trialCountry else null, includeCache=true)
        iptv -> if(namedBucket()!=null || isPermanentIptv()) dbList(namedBucket() ?: "saved_iptv",query=trialQuery) else allIptv().let { a -> if(group=="Tüm Kanallar" && trialQuery.isBlank()) a else a.filter { c -> (group=="Tüm Kanallar" || c.group==group) && c.name.contains(trialQuery,true) } }
        world -> channels.filter { if(trialQuery.isBlank()) it.country==country else it.name.contains(trialQuery,true) }
        else -> permanentBuckets[category]?.let { dbList(it,query=trialQuery) } ?: emptyList()
    }
    private fun channelList(a:List<Channel>, action:(Int)->Unit)=ListView(this).apply {
        adapter=object:BaseAdapter() {
            override fun getCount()=a.size
            override fun getItem(position:Int)=a[position]
            override fun getItemId(position:Int)=position.toLong()
            override fun getView(position:Int,convertView:View?,parent:ViewGroup?):View {
                val v=convertView as? TextView ?: this@MainActivity.text("")
                val c=a[position]
                v.text="${position+1}. ${c.name}" + if(category==world && trialQuery.isNotBlank()) " • ${flag(c.country)} ${countryName(c.country)}" else ""; return v
            }
        }
        setOnItemClickListener { _,_,i,_->action(i) }
    }
    private val listWorker = java.util.concurrent.ThreadPoolExecutor(1,1,0L,java.util.concurrent.TimeUnit.MILLISECONDS,java.util.concurrent.ArrayBlockingQueue<Runnable>(1),java.util.concurrent.ThreadPoolExecutor.DiscardOldestPolicy())
    private val trialPrefetchWorker=java.util.concurrent.ThreadPoolExecutor(1,1,0L,java.util.concurrent.TimeUnit.MILLISECONDS,java.util.concurrent.ArrayBlockingQueue<Runnable>(1),java.util.concurrent.ThreadPoolExecutor.DiscardOldestPolicy())
    @Volatile private var listRequest = 0L
    private fun prefetchTrialPages(view:ListView,items:List<Channel>) {
        val generation=listRequest
        var lastPage=-1
        view.setOnScrollListener(object:AbsListView.OnScrollListener {
            override fun onScrollStateChanged(view:AbsListView?,scrollState:Int) {}
            override fun onScroll(view:AbsListView?,firstVisibleItem:Int,visibleItemCount:Int,totalItemCount:Int) {
                if(generation!=listRequest || visibleItemCount<=0 || items.isEmpty()) return
                val page=(firstVisibleItem+visibleItemCount-1)/32
                if(page==lastPage) return
                lastPage=page
                trialPrefetchWorker.queue.clear()
                trialPrefetchWorker.execute {
                    runCatching { android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_BACKGROUND) }
                    if(generation!=listRequest) return@execute
                    for(p in listOf(page+1,page+2,page-1)) {
                        val i=p*32
                        if(generation!=listRequest) break
                        if(i in items.indices) runCatching { items[i] }
                    }
                }
            }
        })
    }
    private fun prepareVisibleList(r:LinearLayout, ready:(List<Channel>)->Unit) {
        val request=++listRequest
        trialPrefetchWorker.queue.clear()
        listSignal?.cancel()
        val signal=android.os.CancellationSignal(); listSignal=signal
        val section=category
        val query=trialQuery
        val bucket=when(section) {
            cinema,series,docs -> vodBucket()
            sports -> "saved_sports"
            turkey -> "saved_tr"
            news -> "saved_news"
            favorites -> "saved_favorites"
            iptvTrial -> "iptv"
            trial -> "world"
            iptv -> namedBucket() ?: if(isPermanentIptv()) "saved_iptv" else null
            else -> permanentBuckets[section]
        }
        val countryFilter=when {
            section==iptvTrial -> iptvTrialCountryFilter(query)
            section==trial && query.isBlank() && trialCountry!="ALL" -> trialCountry
            else -> null
        }
        val groupFilter=when(section) { cinema,series,docs->movieGroup; sports->sportGroup; turkey->turkeyGroup; news->newsGroup; favorites->favoriteGroup; else->null }
        listWorker.queue.clear()
        val memoryList=if(bucket==null) {
            when(section) { world -> channels.toList(); iptv -> allIptv().toList(); else -> emptyList<Channel>() }
        } else emptyList<Channel>()
        val selectedCountry=country
        val selectedGroup=group
        val loading=text("Kanal listesi hazırlanıyor…")
        r.addView(loading)
        listWorker.execute {
            // Keep input and rendering responsive during large list preparation.
            runCatching { android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_DEFAULT + 1) }
            val result=runCatching {
                signal.throwIfCanceled()
                if(bucket!=null) dbList(bucket,query,countryFilter,section==trial,groupFilter,signal,preloadForTv=tvNavigation).also {
                    signal.throwIfCanceled()
                    if(it.isNotEmpty() && it !is TvVisibleSnapshot) {
                        it[0]
                        if(section==trial || tvNavigation) for(i in 32 until minOf(it.size,128) step 32) {
                            signal.throwIfCanceled(); it[i]
                        }
                    }
                }
                else when(section) {
                    world -> memoryList.filter { if(query.isBlank()) it.country==selectedCountry else it.name.contains(query,true) }
                    iptv -> if(selectedGroup=="Tüm Kanallar" && query.isBlank()) memoryList else memoryList.filter { (selectedGroup=="Tüm Kanallar" || it.group==selectedGroup) && it.name.contains(query,true) }
                    else -> emptyList<Channel>()
                }
            }
            runOnUiThread {
                if(!isDestroyed && !isFinishing && !signal.isCanceled && request==listRequest && right===r && category==section) {
                    r.removeView(loading)
                    result.fold(onSuccess={ ready(it) },onFailure={ r.addView(text("Liste açılamadı. Bölümü yeniden seçin.")) })
                }
            }
        }
    }
    private fun renderRight() {
        val r=right ?: return; posterPool.queue.clear(); r.removeAllViews(); if(isVod()) { renderMovies(r); return }; r.addView(text(if(category==iptvTrial) {
            when { trialQuery.isNotBlank() -> "ARAMA SONUÇLARI"; iptvTrialCountry=="ALL" -> "DENEME KANALLARI"; else -> countryName(iptvTrialCountry) }
        } else if(category==trial && trialQuery.isNotBlank()) "DENEME KANALLARI" else if(category==turkey) turkeyGroup ?: "TÜM TÜRKİYE KANALLARI" else if(category==news) newsGroup ?: "TÜM HABER KANALLARI" else if(category==sports) sportGroup ?: "TÜM SPOR KANALLARI" else if(category==iptv || category in permanentBuckets) "KANAL LİSTESİ" else if(category==trial) { if(trialCountry=="ALL") "Tüm Kanallar" else countryName(trialCountry) } else if(category==world && trialQuery.isNotBlank()) "ARAMA SONUÇLARI" else countryName(country)))
        prepareVisibleList(r) { a ->
            if(a.isEmpty()) r.addView(text("Henüz kanal bulunamadı."))
            else {
                val origin=category
                val selectedCode=when(origin) { trial->trialCountry; iptvTrial->iptvTrialCountry; else->"ALL" }
                if((origin==trial || origin==iptvTrial) && trialQuery.isBlank() && selectedCode in codes) {
                    r.addView(item("${countryName(selectedCode)} • Tümünü Dünya TV'ye aktar (${a.size})",16f) {
                        confirmTrialCountryTransfer(origin,selectedCode,a.size)
                    },LinearLayout.LayoutParams(-1,-2))
                }
                val list=channelList(a) { openVideo(it,a) }
                if((category==trial || tvNavigation) && a !is TvVisibleSnapshot) prefetchTrialPages(list,a)
                r.addView(list,LinearLayout.LayoutParams(-1,0,1f))
            }
        }
    }
    private fun renderMovies(r:LinearLayout) {
        prepareVisibleList(r) { a -> showMovieList(r,a) }
    }
    private fun showMovieList(r:LinearLayout,a:List<Channel>) {
        if(!homeVisible) r.addView(text("${when(category) { series->"DİZİLER"; docs->"BELGESELLER"; else->"FİLMLER" }} • ${a.size}"))
        if(a.isEmpty()) { homeGrid=null; r.addView(text(if(touchDevice) "Henüz film yok. Bölümler düğmesiyle Sinema bölümünü açabilirsiniz." else "Henüz film yok. Sol ok ile Sinema bölümünü açıp izinli film listenizi ekleyin.")); return }
        val grid=GridView(this).apply {
            numColumns=if(touchDevice) GridView.AUTO_FIT else if(homeVisible) 6 else 3
            if(touchDevice) columnWidth=dp(140)
            horizontalSpacing=dp(8); verticalSpacing=dp(8); stretchMode=GridView.STRETCH_COLUMN_WIDTH
            adapter=object:BaseAdapter() {
                override fun getCount()=a.size
                override fun getItem(position:Int)=a[position]
                override fun getItemId(position:Int)=position.toLong()
                override fun getView(position:Int,convertView:View?,parent:ViewGroup?):View {
                    val v=convertView as? LinearLayout ?: LinearLayout(this@MainActivity).apply {
                        orientation=LinearLayout.VERTICAL; layoutParams=AbsListView.LayoutParams(-1,dp(210))
                        setBackgroundResource(R.drawable.nav_item_background)
                        addView(ImageView(this@MainActivity).apply { scaleType=ImageView.ScaleType.FIT_CENTER },LinearLayout.LayoutParams(-1,0,1f))
                        addView(this@MainActivity.text("").apply { textSize=14f; maxLines=2; gravity=Gravity.CENTER },LinearLayout.LayoutParams(-1,dp(54)))
                    }
                    val c=a[position]; val img=v.getChildAt(0) as ImageView
                    (v.getChildAt(1) as TextView).text=c.name
                    loadPoster(img,c.url); return v
                }
            }
            setOnItemClickListener { _,_,i,_->openVideo(i,a) }
        }
        if(homeVisible) homeGrid=grid
        r.addView(grid,LinearLayout.LayoutParams(-1,0,1f))
        if(homeVisible && !homeMenuOpen) grid.requestFocus()
    }
    private fun chooseMovieGroup() {
        val groups=db.rawQuery("SELECT DISTINCT grp FROM ch WHERE bucket=? ORDER BY grp",arrayOf(vodBucket())).use { c -> mutableListOf<String>().apply { while(c.moveToNext()) add(c.getString(0)) } }
        val options=listOf(vodAll())+groups
        AlertDialog.Builder(this).setTitle("${vodName()} türleri").setItems(options.toTypedArray()) { _,i -> movieGroup=if(i==0) null else groups[i-1]; renderRight() }.show()
    }
    private fun chooseMovieEdit() {
        if(busy) return
        val a=dbList(vodBucket()); if(a.isEmpty()) { toast("${vodName()} yok"); return }
        val d=AlertDialog.Builder(this).setTitle("${vodName()} seçin").setNegativeButton("İptal",null).create()
        d.setView(channelList(a) { i -> d.dismiss(); editMovie(a[i]) }); d.show()
    }
    private fun editMovie(c:Channel) {
        val e=input("Yeni izinli ${vodName()} adresi"); e.setText(c.url)
        AlertDialog.Builder(this).setTitle(c.name).setView(e).setPositiveButton("Güncelle") { _,_ ->
            val u=e.text.toString().trim()
            val valid=try { val x=URL(u); x.host.isNotBlank() && x.protocol in listOf("http","https") } catch(ex:Exception) { false }
            if(!valid) { toast("Geçersiz adres"); return@setPositiveButton }
            if(u==c.url) return@setPositiveButton
            try {
                val v=android.content.ContentValues().apply { put("url",u); put("hls",if(u.substringBefore('?').endsWith(".m3u8",true)) 1 else 0) }
                if(db.update("ch",v,"bucket=? AND url=?",arrayOf(vodBucket(),c.url))==1) { toast("Adres güncellendi"); render() }
            } catch(ex:Exception) { toast("Adres güncellenemedi; eski kayıt korundu") }
        }.setNegativeButton("İptal",null).show()
    }
    private fun loadPoster(img:ImageView,filmUrl:String) {
        val table=when(category) { series->"series_posters"; docs->"docs_posters"; else->"movie_posters" }
        val token=Any(); img.tag=token
        val generation=listRequest
        img.setImageResource(android.R.drawable.ic_media_play)
        val target=java.lang.ref.WeakReference(img)
        posterPool.execute {
            try {
                if(tvNavigation) runCatching { android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_BACKGROUND) }
                if(generation!=listRequest || target.get()==null || Thread.currentThread().isInterrupted) return@execute
                val u=db.rawQuery("SELECT image FROM $table WHERE url=?",arrayOf(filmUrl)).use { if(it.moveToFirst()) it.getString(0) else null }
                if(u==null || !u.startsWith("https://")) return@execute
                posterCache.get(u)?.let { cached -> runOnUiThread { target.get()?.let { view -> if(!isDestroyed && generation==listRequest && view.tag===token) view.setImageBitmap(cached) } }; return@execute }
                val req=okhttp3.Request.Builder().url(u).build()
                playlistClient.newCall(req).execute().use poster@ { response ->
                    if(!response.isSuccessful) return@poster
                    val body=response.body ?: return@poster
                    val bytes=body.byteStream().use { stream ->
                        val out=java.io.ByteArrayOutputStream(); val buf=ByteArray(8192)
                        while(true) { val n=stream.read(buf); if(n<0) break; if(out.size()+n>2*1024*1024) return@poster; out.write(buf,0,n) }
                        out.toByteArray()
                    }
                    if(generation!=listRequest) return@poster
                    val opt=android.graphics.BitmapFactory.Options().apply { inJustDecodeBounds=true }
                    android.graphics.BitmapFactory.decodeByteArray(bytes,0,bytes.size,opt)
                    if(opt.outWidth<=0 || opt.outHeight<=0) return@poster
                    var sample=1; while(opt.outWidth/sample>480 || opt.outHeight/sample>640) sample*=2
                    opt.inJustDecodeBounds=false; opt.inSampleSize=sample
                    val bmp=android.graphics.BitmapFactory.decodeByteArray(bytes,0,bytes.size,opt) ?: return@poster
                    posterCache.put(u,bmp); runOnUiThread { target.get()?.let { view -> if(!isDestroyed && generation==listRequest && view.tag===token) view.setImageBitmap(bmp) } }
                }
            } catch(ex:Exception) { }
        }
    }
    private fun chooseSportEdit() {
        if(busy) return
        val a=active(); if(a.isEmpty()) { toast("Spor kanalı bulunamadı"); return }
        val d=AlertDialog.Builder(this).setTitle("Spor kanalı seçin").setNegativeButton("İptal",null).create()
        d.setView(channelList(a) { i ->
            val c=a[i]; d.dismiss()
            val e=input("Yeni izinli yayın adresi"); e.setText(c.url)
            AlertDialog.Builder(this).setTitle(c.name).setView(e).setPositiveButton("Güncelle") { _,_ ->
                val u=e.text.toString().trim()
                val valid=try { val x=URL(u); x.host.isNotBlank() && x.protocol in listOf("http","https") } catch(ex:Exception) { false }
                if(!valid) toast("Geçersiz adres")
                else if(u!=c.url && !busy) {
                    try {
                        val v=android.content.ContentValues().apply { put("url",u); put("hls",if(u.substringBefore('?').endsWith(".m3u8",true)) 1 else 0) }
                        if(db.update("ch",v,"bucket=? AND url=?",arrayOf("saved_sports",c.url))==1) { toast("Adres güncellendi"); render() }
                    } catch(ex:Exception) { toast("Adres güncellenemedi; eski kayıt korundu") }
                }
            }.setNegativeButton("İptal",null).show()
        }); d.show()
    }
    private fun sportUrl() {
        val e=input("İzinli M3U veya M3U8 URL")
        AlertDialog.Builder(this).setTitle("Spor listesi ekle").setView(e).setPositiveButton("Yükle") { _,_ ->
            val u=e.text.toString().trim()
            if(busy || (!u.startsWith("https://") && !u.startsWith("http://"))) { toast("Geçerli URL girin veya işlemin bitmesini bekleyin"); return@setPositiveButton }
            busy=true
            val progress=importStatus("Spor listesi yükleniyor...")
            Thread {
                val message=try { "${importRemotePlaylist(u,"saved_sports")} spor kanalı eklendi" } catch(ex:Exception) { connectionError(ex) }
                runOnUiThread { busy=false; if(!isDestroyed && !isFinishing) { progress.dismiss(); select(sports); toast(message) } }
            }.start()
        }.setNegativeButton("İptal",null).show()
    }
    private fun chooseTurkeyEdit() {
        if(busy) return
        val a=active(); if(a.isEmpty()) { toast("Türkiye kanalı bulunamadı"); return }
        val d=AlertDialog.Builder(this).setTitle("Türkiye kanalı seçin").setNegativeButton("İptal",null).create()
        d.setView(channelList(a) { i ->
            val c=a[i]; d.dismiss()
            val e=input("Yeni izinli yayın adresi"); e.setText(c.url)
            AlertDialog.Builder(this).setTitle(c.name).setView(e).setPositiveButton("Güncelle") { _,_ ->
                val u=e.text.toString().trim()
                val valid=try { val x=URL(u); x.host.isNotBlank() && x.protocol in listOf("http","https") } catch(ex:Exception) { false }
                if(!valid) toast("Geçersiz adres")
                else if(u!=c.url && !busy) {
                    try {
                        val v=android.content.ContentValues().apply { put("url",u); put("hls",if(u.substringBefore('?').endsWith(".m3u8",true)) 1 else 0) }
                        if(db.update("ch",v,"bucket=? AND url=?",arrayOf("saved_tr",c.url))==1) { toast("Adres güncellendi"); render() }
                    } catch(ex:Exception) { toast("Adres güncellenemedi; eski kayıt korundu") }
                }
            }.setNegativeButton("İptal",null).show()
        }); d.show()
    }
    private fun turkeyUrl() {
        val e=input("İzinli M3U veya M3U8 URL")
        AlertDialog.Builder(this).setTitle("Türkiye listesi ekle").setView(e).setPositiveButton("Yükle") { _,_ ->
            val u=e.text.toString().trim()
            if(busy || (!u.startsWith("https://") && !u.startsWith("http://"))) { toast("Geçerli URL girin veya işlemin bitmesini bekleyin"); return@setPositiveButton }
            busy=true
            val progress=importStatus("Türkiye listesi yükleniyor...")
            Thread {
                val message=try { "${importRemotePlaylist(u,"saved_tr")} Türkiye kanalı eklendi" } catch(ex:Exception) { connectionError(ex) }
                runOnUiThread { busy=false; if(!isDestroyed && !isFinishing) { progress.dismiss(); select(turkey); toast(message) } }
            }.start()
        }.setNegativeButton("İptal",null).show()
    }
    private fun chooseNewsEdit() {
        if(busy) return
        val a=active(); if(a.isEmpty()) { toast("Haber kanalı bulunamadı"); return }
        val d=AlertDialog.Builder(this).setTitle("Haber kanalı seçin").setNegativeButton("İptal",null).create()
        d.setView(channelList(a) { i ->
            val c=a[i]; d.dismiss()
            val e=input("Yeni izinli yayın adresi"); e.setText(c.url)
            AlertDialog.Builder(this).setTitle(c.name).setView(e).setPositiveButton("Güncelle") { _,_ ->
                val u=e.text.toString().trim()
                val valid=try { val x=URL(u); x.host.isNotBlank() && x.protocol in listOf("http","https") } catch(ex:Exception) { false }
                if(!valid) toast("Geçersiz adres")
                else if(u!=c.url && !busy) {
                    try {
                        val v=android.content.ContentValues().apply { put("url",u); put("hls",if(u.substringBefore('?').endsWith(".m3u8",true)) 1 else 0) }
                        if(db.update("ch",v,"bucket=? AND url=?",arrayOf("saved_news",c.url))==1) { toast("Adres güncellendi"); render() }
                    } catch(ex:Exception) { toast("Adres güncellenemedi; eski kayıt korundu") }
                }
            }.setNegativeButton("İptal",null).show()
        }); d.show()
    }
    private fun newsUrl() {
        val e=input("İzinli M3U veya M3U8 URL")
        AlertDialog.Builder(this).setTitle("Haber listesi ekle").setView(e).setPositiveButton("Yükle") { _,_ ->
            val u=e.text.toString().trim()
            if(busy || (!u.startsWith("https://") && !u.startsWith("http://"))) { toast("Geçerli URL girin veya işlemin bitmesini bekleyin"); return@setPositiveButton }
            busy=true
            val progress=importStatus("Haber listesi yükleniyor...")
            Thread {
                val message=try { "${importRemotePlaylist(u,"saved_news")} haber kanalı eklendi" } catch(ex:Exception) { connectionError(ex) }
                runOnUiThread { busy=false; if(!isDestroyed && !isFinishing) { progress.dismiss(); select(news); toast(message) } }
            }.start()
        }.setNegativeButton("İptal",null).show()
    }
    private fun movieUrl() {
        val e=input("İzinli M3U ${vodName()} listesi URL")
        AlertDialog.Builder(this).setTitle("${vodName()} listesi ekle").setView(e).setPositiveButton("Yükle") { _,_ ->
            val u=e.text.toString().trim()
            if(busy || !u.startsWith("https://") && !u.startsWith("http://")) { toast("Geçerli URL girin veya işlemin bitmesini bekleyin"); return@setPositiveButton }
            val target=category; val bucket=vodBucket(); val label=vodName()
            busy=true
            val progress=importStatus("${vodName()} listesi yükleniyor...")
            Thread {
                val message=try { "${importRemotePlaylist(u,bucket)} $label eklendi" } catch(ex:Exception) { connectionError(ex) }
                runOnUiThread { busy=false; if(!isDestroyed && !isFinishing) { progress.dismiss(); select(target); toast(message) } }
            }.start()
        }.setNegativeButton("İptal",null).show()
    }
    private fun rememberIptvSelection() {
        val id=if(source==Source.FILE) selectedFile else selectedConnection
        if(id==null) return
        getSharedPreferences("iptv_selection_v1",MODE_PRIVATE).edit().putString("source",source.name).putString("id",id).apply()
    }
    private fun restoreIptvSelection() {
        val prefs=getSharedPreferences("iptv_selection_v1",MODE_PRIVATE)
        val kind=prefs.getString("source",null)
        val id=prefs.getString("id",null)
        if(kind==Source.FILE.name && id!=null && (id==permanentIptvId || files.any { it.id==id } || db.rawQuery("SELECT 1 FROM iptv_named WHERE bucket=?",arrayOf(id)).use { it.moveToFirst() })) {
            source=Source.FILE; selectedFile=id; return
        }
        val connection=connections.firstOrNull { it.id==id && it.source.name==kind }
        if(connection!=null) { source=connection.source; selectedConnection=connection.id; return }
        val named=db.rawQuery("SELECT bucket FROM iptv_named ORDER BY title,bucket LIMIT 1",null).use { if(it.moveToFirst()) it.getString(0) else null }
        if(named!=null || files.isNotEmpty()) { source=Source.FILE; selectedFile=named ?: files.first().id }
    }
    private fun namedBucket():String? = selectedFile?.takeIf { source==Source.FILE && it.startsWith("named_iptv_") }
    private fun namedTitle():String? = namedBucket()?.let { b -> db.rawQuery("SELECT title FROM iptv_named WHERE bucket=?",arrayOf(b)).use { if(it.moveToFirst()) it.getString(0) else null } }
    private fun askNamedTitle(default:String,action:(String)->Unit) {
        val e=input("Liste adı"); e.setText(default)
        AlertDialog.Builder(this).setTitle("Listeyi isimle kaydet").setView(e).setPositiveButton("Kaydet") { _,_ ->
            val title=e.text.toString().trim(); if(title.isBlank()) toast("Liste adı girin") else action(title)
        }.setNegativeButton("İptal",null).show()
    }
    private fun namedIptvUrl() {
        if(busy) return
        val e=input("İzinli M3U veya M3U8 URL")
        AlertDialog.Builder(this).setTitle("IPTV URL yükle").setView(e).setPositiveButton("Devam") { _,_ ->
            val u=e.text.toString().trim()
            if(!u.startsWith("https://") && !u.startsWith("http://")) toast("Geçerli URL girin") else askNamedTitle("") { title -> importNamed(title,u,null) }
        }.setNegativeButton("İptal",null).show()
    }
    private fun importNamed(title:String,url:String?,uri:android.net.Uri?) {
        if(busy) return
        busy=true
        val bucket="named_iptv_"+java.util.UUID.randomUUID().toString()
        val progress=importStatus("IPTV listesi yükleniyor...")
        Thread {
            var ok=false
            val message=try {
                val n=if(url!=null) importRemotePlaylist(url,bucket) else contentResolver.openInputStream(uri!!)?.bufferedReader(Charsets.UTF_8)?.use { importDb(bucket,it,null) } ?: error("Dosya okunamadı")
                if(n==0) error("Liste boş")
                db.execSQL("INSERT INTO iptv_named(bucket,title) VALUES(?,?)",arrayOf<Any>(bucket,title)); ok=true
                "$n kanal kaydedildi"
            } catch(e:Exception) { try { db.delete("ch","bucket=?",arrayOf(bucket)) } catch(ignored:Exception) {} ; connectionError(e) }
            runOnUiThread { busy=false; if(!isDestroyed && !isFinishing) { progress.dismiss(); if(ok) { source=Source.FILE; selectedFile=bucket; group="Tüm Kanallar"; select(iptv) }; toast(message) } }
        }.start()
    }
    private fun namedIptvChoose(remove:Boolean) {
        if(busy) return
        val named=db.rawQuery("SELECT bucket,title FROM iptv_named ORDER BY title",null).use { c -> mutableListOf<Pair<String,String>>().apply { while(c.moveToNext()) add(c.getString(0) to c.getString(1)) } }
        val options=named.map { it.second }+files.map { it.name }+connections.map { it.name }
        if(options.isEmpty()) { toast("Kayıtlı liste yok"); return }
        AlertDialog.Builder(this).setTitle(if(remove) "Silinecek liste" else "Kayıtlı listeler").setItems(options.toTypedArray()) { _,i ->
            if(!remove) {
                when { i<named.size -> { source=Source.FILE; selectedFile=named[i].first }; i<named.size+files.size -> { source=Source.FILE; selectedFile=files[i-named.size].id }; else -> { val c=connections[i-named.size-files.size]; source=c.source; selectedConnection=c.id } }
                group="Tüm Kanallar"; trialQuery=""; render()
            } else AlertDialog.Builder(this).setTitle("Silme onayı").setMessage("${options[i]} silinsin mi? Diğer listeler korunur.").setPositiveButton("Evet") { _,_ ->
                if(!busy) when {
                    i<named.size -> deleteNamedList(named[i].first)
                    i<named.size+files.size -> { val id=files[i-named.size].id; persistFiles(files.filter { it.id!=id }) }
                    else -> { val id=connections[i-named.size-files.size].id; persistConnections(connections.filter { it.id!=id }) }
                }
            }.setNegativeButton("Hayır",null).show()
        }.setNegativeButton("İptal",null).show()
    }
    private fun deleteNamedList(bucket:String) {
        if(busy) return
        busy=true; right?.removeAllViews()
        Thread {
            val ok=try { db.beginTransaction(); try { db.delete("ch","bucket=?",arrayOf(bucket)); db.delete("iptv_named","bucket=?",arrayOf(bucket)); db.setTransactionSuccessful() } finally { db.endTransaction() }; true } catch(e:Exception) { false }
            runOnUiThread { busy=false; if(!isDestroyed && !isFinishing) { if(ok && selectedFile==bucket) selectedFile=null; render(); toast(if(ok) "Liste silindi" else "Liste silinemedi") } }
        }.start()
    }
    // FINAL 133: opt-in, portable encrypted backup. No changes to playback or import rules.
    // The document picker is the only destination/source; no network transfer is performed.
    private val portablePrefs = listOf(
        "world_management_v1", "world_tv_saved", "world_trial_cache", "trial_imports",
        "iptv_saved", "iptv_selection_v1", "movie_resume_v1", "series_resume_v1",
        "docs_resume_v1", "iptv_ai_search_v1", "catalog_inventory_comparison_v1",
        "review_inventory_summary_v1"
    )
    private data class PortableTable(val name:String,val columns:List<String>,val numbers:Set<Int>,val where:String?=null)
    private fun portableTables() = listOf(
        PortableTable("ch",listOf("id","bucket","name","url","country","hls","grp"),setOf(0,5),"bucket<>'world_import_staging'"),
        PortableTable("migrated",listOf("bucket"),emptySet()),
        PortableTable("iptv_named",listOf("bucket","title"),emptySet()),
        PortableTable("category_order",listOf("channel_id","rank"),setOf(0,1),"channel_id IN (SELECT id FROM ch WHERE bucket<>'world_import_staging')"),
        PortableTable("iptv_order",listOf("channel_id","rank"),setOf(0,1),"channel_id IN (SELECT id FROM ch WHERE bucket='iptv')"),
        PortableTable("movie_posters",listOf("url","image"),emptySet()),
        PortableTable("series_posters",listOf("url","image"),emptySet()),
        PortableTable("docs_posters",listOf("url","image"),emptySet())
    )
    private val portableMagic = "DWTBACK1".toByteArray(Charsets.US_ASCII)
    private val portableCipherLimit = 16 * 1024 * 1024
    private val portablePlainLimit = 64L * 1024 * 1024
    private val portableStringLimit = 16 * 1024 * 1024
    private val portableRowLimit = 250000
    private class PortableLimit : java.io.IOException()
    private class PortableNotEmpty : java.io.IOException()
    private class PortableInvalid : java.io.IOException()
    private class PortableRollbackFailed : java.io.IOException()
    private val portableRestoreState get()=getSharedPreferences("portable_restore_state_v1",MODE_PRIVATE)
    private fun portableInterruptedWarning() {
        AlertDialog.Builder(this).setTitle("Yarım kalmış yedek işlemi")
            .setMessage("Önceki geri yükleme kesintiye uğramış olabilir. Kayıtları kontrol edin ve orijinal şifreli yedeği saklayın. Hiçbir kayıt otomatik silinmez.")
            .setPositiveButton("Tamam",null).show()
    }
    private class PortableBoundedOutput(out:java.io.OutputStream,private val max:Long):java.io.FilterOutputStream(out) {
        private var count=0L
        private fun add(n:Int) { if(n<0 || count+n>max) throw PortableLimit(); count+=n }
        override fun write(b:Int) { add(1); out.write(b) }
        override fun write(b:ByteArray,off:Int,len:Int) { add(len); out.write(b,off,len) }
    }
    private class PortableBoundedInput(input:java.io.InputStream,private val max:Long):java.io.FilterInputStream(input) {
        private var count=0L
        private fun add(n:Int) { if(n>0) { count+=n; if(count>max) throw PortableLimit() } }
        override fun read():Int { val b=super.read(); if(b>=0) add(1); return b }
        override fun read(b:ByteArray,off:Int,len:Int):Int { val n=super.read(b,off,len); add(n); return n }
    }
    private fun portableText(out:java.io.DataOutputStream,value:String) {
        val bytes=value.toByteArray(Charsets.UTF_8)
        if(bytes.size>portableStringLimit) throw PortableLimit()
        out.writeInt(bytes.size); out.write(bytes)
    }
    private fun portableCount(input:java.io.DataInputStream,max:Int):Int {
        val n=input.readInt(); if(n !in 0..max) throw PortableInvalid(); return n
    }
    private fun portableText(input:java.io.DataInputStream):String {
        val bytes=ByteArray(portableCount(input,portableStringLimit))
        input.readFully(bytes)
        return String(bytes,Charsets.UTF_8)
    }
    private fun portableWriteValue(out:java.io.DataOutputStream,value:Any) {
        when(value) {
            is String -> { out.writeByte(1); portableText(out,value) }
            is Boolean -> { out.writeByte(2); out.writeBoolean(value) }
            is Int -> { out.writeByte(3); out.writeInt(value) }
            is Long -> { out.writeByte(4); out.writeLong(value) }
            is Float -> { out.writeByte(5); out.writeFloat(value) }
            is Set<*> -> {
                if(value.size>portableRowLimit) throw PortableLimit()
                out.writeByte(6); out.writeInt(value.size)
                value.forEach { portableText(out,it as? String ?: throw PortableInvalid()) }
            }
            else -> throw PortableInvalid()
        }
    }
    private fun portableReadValue(input:java.io.DataInputStream):Any=when(input.readUnsignedByte()) {
        1 -> portableText(input)
        2 -> input.readBoolean()
        3 -> input.readInt()
        4 -> input.readLong()
        5 -> input.readFloat()
        6 -> linkedSetOf<String>().apply { repeat(portableCount(input,portableRowLimit)) { add(portableText(input)) } }
        else -> throw PortableInvalid()
    }
    private fun portablePrefSnapshot():Map<String,Map<String,Any>> =
        portablePrefs.associateWith { name ->
            getSharedPreferences(name,MODE_PRIVATE).all.mapValues { (_,value) ->
                when(value) {
                    is Set<*> -> value.map { it as? String ?: throw PortableInvalid() }.toSet()
                    null -> throw PortableInvalid()
                    else -> value
                }
            }
        }
    private fun portableCommitPrefs(values:Map<String,Map<String,Any>>) {
        for(name in portablePrefs) {
            val editor=getSharedPreferences(name,MODE_PRIVATE).edit().clear()
            for((key,value) in values.getValue(name)) {
                when(value) {
                    is String -> editor.putString(key,value)
                    is Boolean -> editor.putBoolean(key,value)
                    is Int -> editor.putInt(key,value)
                    is Long -> editor.putLong(key,value)
                    is Float -> editor.putFloat(key,value)
                    is Set<*> -> editor.putStringSet(key,value.map { it as? String ?: throw PortableInvalid() }.toSet())
                    else -> throw PortableInvalid()
                }
            }
            if(!editor.commit()) throw java.io.IOException()
        }
    }
    private fun portableCipher(mode:Int,password:CharArray,header:ByteArray):javax.crypto.Cipher {
        val salt=header.copyOfRange(portableMagic.size,portableMagic.size+16)
        val iv=header.copyOfRange(portableMagic.size+16,portableMagic.size+28)
        val spec=javax.crypto.spec.PBEKeySpec(password,salt,600000,256)
        val key=try {
            javax.crypto.SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(spec).encoded
        } finally { spec.clearPassword() }
        return try {
            javax.crypto.Cipher.getInstance("AES/GCM/NoPadding").apply {
                init(mode,javax.crypto.spec.SecretKeySpec(key,"AES"),javax.crypto.spec.GCMParameterSpec(128,iv))
                updateAAD(header)
            }
        } finally { key.fill(0) }
    }
    private fun portableSnapshot():ByteArray {
        val bytes=java.io.ByteArrayOutputStream()
        val compressed=PortableBoundedOutput(bytes,portableCipherLimit.toLong())
        val store=db
        store.beginTransactionNonExclusive()
        try {
            val gzip=java.util.zip.GZIPOutputStream(compressed)
            java.io.DataOutputStream(PortableBoundedOutput(gzip,portablePlainLimit)).use { out ->
                portableText(out,"com.dilekci.worldtv.portable.1")
                val prefs=portablePrefSnapshot()
                val ai=prefs.getValue("iptv_ai_search_v1")
                // Do not export the AndroidKeyStore-wrapped value: it cannot be opened on a new install.
                val secret=if(ai.containsKey(pocketSecretPref)) {
                    val endpoint=ai["endpoint"] as? String ?: throw PocketSecretUnavailable()
                    if(aiEndpoint(endpoint)!=endpoint) throw PocketSecretUnavailable()
                    pocketReadSecret(endpoint).also { if(it.isEmpty()) throw PocketSecretUnavailable() }
                } else ""
                portableText(out,secret)
                out.writeInt(portablePrefs.size)
                for(name in portablePrefs) {
                    portableText(out,name)
                    val fields=prefs.getValue(name).filterKeys { name!="iptv_ai_search_v1" || it!=pocketSecretPref }
                    if(fields.size>portableRowLimit) throw PortableLimit()
                    out.writeInt(fields.size)
                    for((key,value) in fields) { portableText(out,key); portableWriteValue(out,value) }
                }
                val tables=portableTables()
                out.writeInt(tables.size)
                for(table in tables) {
                    portableText(out,table.name)
                    val columns=table.columns.toTypedArray()
                    store.query(table.name,columns,table.where,null,null,null,columns.first()).use { cursor ->
                        // A sentinel avoids a second count query and lets SQLite stream rows.
                        var rows=0
                        while(cursor.moveToNext()) {
                            if(++rows>portableRowLimit) throw PortableLimit()
                            out.writeBoolean(true)
                            for(i in columns.indices) {
                                if(i in table.numbers) out.writeLong(cursor.getLong(i))
                                else portableText(out,cursor.getString(i))
                            }
                        }
                        out.writeBoolean(false)
                    }
                }
                portableText(out,"DWT-END-1")
            }
            store.setTransactionSuccessful()
        } finally { store.endTransaction() }
        return bytes.toByteArray()
    }
    private fun portableExport(uri:android.net.Uri,password:CharArray) {
        val random=ByteArray(28).also { java.security.SecureRandom().nextBytes(it) }
        val header=portableMagic+random
        val cipher=portableCipher(javax.crypto.Cipher.ENCRYPT_MODE,password,header)
        val snapshot=portableSnapshot()
        val encrypted=try { cipher.doFinal(snapshot) } finally { snapshot.fill(0) }
        try {
            contentResolver.openOutputStream(uri,"wt")?.use { output ->
                output.write(header); output.write(encrypted); output.flush()
            } ?: throw java.io.IOException()
        } finally { encrypted.fill(0) }
    }
    private fun portableReadEncrypted(uri:android.net.Uri,password:CharArray):ByteArray {
        val header=ByteArray(portableMagic.size+28)
        val encrypted=contentResolver.openInputStream(uri)?.use { stream ->
            val input=java.io.DataInputStream(stream)
            input.readFully(header)
            if(!header.copyOfRange(0,portableMagic.size).contentEquals(portableMagic)) throw PortableInvalid()
            val bytes=java.io.ByteArrayOutputStream()
            val bounded=PortableBoundedOutput(bytes,portableCipherLimit.toLong()+16)
            val block=ByteArray(8192)
            while(true) {
                val n=input.read(block)
                if(n<0) break
                if(n>0) bounded.write(block,0,n)
            }
            bytes.toByteArray()
        } ?: throw java.io.IOException()
        if(encrypted.size<16) throw PortableInvalid()
        // Authenticate the entire file BEFORE parsing or making any database changes.
        return try { portableCipher(javax.crypto.Cipher.DECRYPT_MODE,password,header).doFinal(encrypted) }
        finally { encrypted.fill(0) }
    }
    private fun portableEmpty(store:android.database.sqlite.SQLiteDatabase,prefs:Map<String,Map<String,Any>>):Boolean {
        // A fresh install creates migration markers; those are not user records.
        if(prefs.any { (name,values) ->
            values.any { (key,value) ->
                !(name=="iptv_saved" && key=="named_files_migrated" && value is Boolean)
            }
        }) return false
        if(getSharedPreferences("shared_review_summary_link_v1",MODE_PRIVATE).all.isNotEmpty()) return false
        return portableTables().filter { it.name!="migrated" }.all { table ->
            !store.rawQuery("SELECT 1 FROM "+table.name+" LIMIT 1",null).use { it.moveToFirst() }
        }
    }
    private fun portableRestore(uri:android.net.Uri,password:CharArray) {
        val compressed=portableReadEncrypted(uri,password)
        try {
            val store=db
            val oldPrefs=portablePrefSnapshot()
            if(portableRestoreState.getBoolean("pending",false) || !portableEmpty(store,oldPrefs)) throw PortableNotEmpty()
            val nextPrefs=linkedMapOf<String,Map<String,Any>>()
            var prefsTouched=false
            var markerWritten=false
            try {
                store.beginTransaction()
                try {
                    // Perform the empty-target check again while holding the database write transaction.
                    if(!portableEmpty(store,portablePrefSnapshot())) throw PortableNotEmpty()
                    java.io.DataInputStream(PortableBoundedInput(
                        java.util.zip.GZIPInputStream(java.io.ByteArrayInputStream(compressed)),portablePlainLimit
                    )).use { input ->
                        if(portableText(input)!="com.dilekci.worldtv.portable.1") throw PortableInvalid()
                        val secret=portableText(input)
                        if(portableCount(input,portablePrefs.size)!=portablePrefs.size) throw PortableInvalid()
                        for(name in portablePrefs) {
                            if(portableText(input)!=name) throw PortableInvalid()
                            val values=linkedMapOf<String,Any>()
                            repeat(portableCount(input,portableRowLimit)) {
                                val key=portableText(input)
                                if(values.containsKey(key) || (name=="iptv_ai_search_v1" && key==pocketSecretPref)) throw PortableInvalid()
                                values[key]=portableReadValue(input)
                            }
                            nextPrefs[name]=values
                        }
                        val ai=nextPrefs.getValue("iptv_ai_search_v1").toMutableMap()
                        val endpoint=ai["endpoint"]
                        if(endpoint!=null && (endpoint !is String || aiEndpoint(endpoint)!=endpoint)) throw PortableInvalid()
                        if(secret.isNotEmpty()) {
                            if(endpoint !is String) throw PortableInvalid()
                            ai[pocketSecretPref]=pocketEncrypt(endpoint,secret)
                        }
                        nextPrefs["iptv_ai_search_v1"]=ai
                        val tables=portableTables()
                        if(portableCount(input,tables.size)!=tables.size) throw PortableInvalid()
                        // Only the automatically-created migration markers can exist at this point.
                        if(!portableRestoreState.edit().putBoolean("pending",true).commit()) throw java.io.IOException()
                        markerWritten=true
                        store.delete("migrated",null,null)
                        for(table in tables) {
                            if(portableText(input)!=table.name) throw PortableInvalid()
                            var rows=0
                            while(input.readBoolean()) {
                                if(++rows>portableRowLimit) throw PortableLimit()
                                val values=android.content.ContentValues()
                                for(i in table.columns.indices) {
                                    val column=table.columns[i]
                                    if(i in table.numbers) values.put(column,input.readLong())
                                    else values.put(column,portableText(input))
                                }
                                if(table.name=="ch") {
                                    val bucket=values.getAsString("bucket") ?: throw PortableInvalid()
                                    if(bucket !in permanentBuckets.values && bucket !in listOf("world","cache","iptv") &&
                                        !bucket.startsWith("named_iptv_")) throw PortableInvalid()
                                    if(values.getAsLong("id")<=0L || values.getAsLong("hls") !in 0L..1L) throw PortableInvalid()
                                }
                                if(table.name=="iptv_named" && !(values.getAsString("bucket") ?: "").startsWith("named_iptv_")) throw PortableInvalid()
                                if(store.insertOrThrow(table.name,null,values)<0L) throw PortableInvalid()
                            }
                        }
                        if(portableText(input)!="DWT-END-1" || input.read()!=-1) throw PortableInvalid()
                    }
                    // Commit prefs only after complete authenticated payload parsing.
                    prefsTouched=true
                    portableCommitPrefs(nextPrefs)
                    store.setTransactionSuccessful()
                } finally { store.endTransaction() }
            } catch(e:Exception) {
                if(prefsTouched && !runCatching { portableCommitPrefs(oldPrefs) }.isSuccess) throw PortableRollbackFailed()
                if(markerWritten && !portableRestoreState.edit().remove("pending").commit()) throw PortableRollbackFailed()
                throw e
            }
            if(markerWritten && !portableRestoreState.edit().remove("pending").commit()) throw PortableRollbackFailed()
        } finally { compressed.fill(0) }
    }
    private fun portableAvailable():Boolean {
        if(android.os.Build.VERSION.SDK_INT<26) { toast("Şifreli yedekleme Android 8 ve üzerini gerektirir"); return false }
        if(busy || trialBusy || aiBusy || cacheSyncing || inspectingReviewInventory || readingSharedReviewSummary || automaticBackupLock.get()) {
            toast("Devam eden işlemin bitmesini bekleyin"); return false
        }
        return true
    }
    private fun portablePick(export:Boolean) {
        if(!portableAvailable()) return
        val title=if(export) "Şifreli yedek oluştur" else "Şifreli yedeği geri yükle"
        val message=if(export)
            "İzinli kayıtlar, favoriler, yerel veritabanı ve ayarlar şifreli tek dosyaya kaydedilir. PocketPal adresi ve API anahtarı da dahil edilir. Parolayı unutursanız dosya açılamaz. Dosyayı uygulama dışında, özel bir konumda saklayın."
        else "Yalnızca yeni kurulmuş, kişisel kaydı olmayan uygulamaya geri yüklenebilir. Mevcut kayıtlar otomatik silinmez. Yedek dosyasını ve parolasını hazırlayın. İşlem sırasında uygulamayı kapatmayın."
        AlertDialog.Builder(this).setTitle(title).setMessage(message)
            .setPositiveButton("Devam") { _,_ ->
                if(!portableAvailable()) return@setPositiveButton
                try {
                    val intent=Intent(if(export) Intent.ACTION_CREATE_DOCUMENT else Intent.ACTION_OPEN_DOCUMENT).apply {
                        addCategory(Intent.CATEGORY_OPENABLE)
                        type=if(export) "application/octet-stream" else "*/*"
                        if(export) putExtra(Intent.EXTRA_TITLE,"Dilekci_WorldTV_"+java.text.SimpleDateFormat("yyyyMMdd_HHmmss",Locale.ROOT).format(java.util.Date())+".dwtbackup")
                    }
                    startActivityForResult(intent,if(export) 530 else 531)
                } catch(e:Exception) { toast("Dosya seçici açılamadı") }
            }.setNegativeButton("İptal",null).show()
    }
    private fun portablePassword(uri:android.net.Uri,export:Boolean) {
        if(!portableAvailable()) return
        val container=LinearLayout(this).apply { orientation=LinearLayout.VERTICAL; setPadding(dp(20),0,dp(20),0) }
        fun passwordField(label:String)=EditText(this).apply {
            hint=label
            inputType=android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_VARIATION_PASSWORD
            filters=arrayOf<android.text.InputFilter>(android.text.InputFilter.LengthFilter(128))
            setSingleLine(true); isSaveEnabled=false
            if(android.os.Build.VERSION.SDK_INT>=26) importantForAutofill=View.IMPORTANT_FOR_AUTOFILL_NO
        }
        val first=passwordField("Yedek parolası (en az 12 karakter)")
        val second=if(export) passwordField("Parolayı yeniden girin") else null
        container.addView(first); second?.let { container.addView(it) }
        val dialog=AlertDialog.Builder(this).setTitle(if(export) "Yedek parolası oluştur" else "Yedek parolasını girin")
            .setView(container).setPositiveButton(if(export) "Yedekle" else "Geri yükle",null)
            .setNegativeButton("İptal",null).create()
        dialog.setOnDismissListener { first.text.clear(); second?.text?.clear() }
        dialog.show()
        dialog.window?.addFlags(android.view.WindowManager.LayoutParams.FLAG_SECURE)
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
            val password=CharArray(first.text.length) { first.text[it] }
            val matches=second==null || (second.text.length==password.size && password.indices.all { password[it]==second.text[it] })
            if(password.size<12 || !matches) {
                password.fill('\u0000')
                first.error=if(!matches) "Parolalar eşleşmiyor" else "En az 12 karakter girin"
            } else {
                dialog.dismiss()
                if(!portableAvailable()) password.fill('\u0000') else portableRun(uri,export,password)
            }
        }
    }
    private fun portableRun(uri:android.net.Uri,export:Boolean,password:CharArray) {
        busy=true
        // A modal progress dialog blocks simultaneous user edits; work is off the UI thread.
        val progress=AlertDialog.Builder(this).setTitle(if(export) "Şifreli yedek oluşturuluyor" else "Yedek doğrulanıyor ve yükleniyor")
            .setMessage("Lütfen bekleyin. Uygulamayı kapatmayın.").setCancelable(false).show()
        Thread {
            val result=try {
                if(export) portableExport(uri,password) else portableRestore(uri,password)
                null
            } catch(e:Exception) {
                when(e) {
                    is PortableNotEmpty -> "Geri yükleme yapılmadı: hedef uygulamada kayıt veya ayar var. Mevcut veriler silinmedi."
                    is PortableLimit -> "Yedek güvenli boyut sınırını aşıyor. İşlem tamamlanmadı."
                    is PocketSecretUnavailable -> "PocketPal anahtarı bu cihazda açılamadı. Yedek oluşturulmadı."
                    is javax.crypto.AEADBadTagException -> "Parola yanlış veya yedek dosyası hasarlı. Geri yükleme yapılmadı."
                    is PortableRollbackFailed -> "Kayıt geri alma tamamlanamadı. Yedek dosyasını saklayın; uygulamayı kullanmadan önce kontrol edin."
                    else -> if(export) "Yedek tamamlanamadı. Eksik dosyayı geçerli yedek olarak kullanmayın."
                        else "Yedek okunamadı veya geri yükleme tamamlanamadı. Yedek dosyasını saklayın."
                }
            } finally { password.fill('\u0000') }
            runOnUiThread {
                busy=false
                if(!isDestroyed && !isFinishing) {
                    progress.dismiss()
                    if(result==null && !export) {
                        AlertDialog.Builder(this@MainActivity).setTitle("Geri yükleme tamamlandı")
                            .setMessage("Kayıtlar yüklendi. Uygulama ekranı yenilenecek.")
                            .setCancelable(false).setPositiveButton("Tamam") { _,_ -> recreate() }.show()
                    } else {
                        AlertDialog.Builder(this@MainActivity).setTitle(if(result==null) "Yedek oluşturuldu" else "İşlem tamamlanamadı")
                            .setMessage(result ?: "Şifreli yedek seçtiğiniz konuma kaydedildi. Parolayı ve dosyayı güvenli bir yerde saklayın.")
                            .setPositiveButton("Tamam",null).show()
                    }
                }
            }
        }.start()
    }
    private fun portableDocumentResult(requestCode:Int,resultCode:Int,data:Intent?) {
        if(resultCode!=RESULT_OK) return
        val uri=data?.data ?: return
        portablePassword(uri,requestCode==530)
    }

    // Opt-in automatic encrypted document backups. No cloud credentials or storage permissions
    // beyond a user-selected Android document tree or the app's own MediaStore Downloads files.
    // Every successful generation is a new file; no broad storage or cloud-account permission.
    private companion object {
        val automaticBackupLock=java.util.concurrent.atomic.AtomicBoolean(false)
    }
    private val automaticPrefs get()=getSharedPreferences("worldtv_automatic_backup_v1",MODE_PRIVATE)
    private val automaticDeviceFolder=android.net.Uri.parse("dilekci-backup://device/downloads")
    private val automaticDevicePath get()=android.os.Environment.DIRECTORY_DOWNLOADS+"/Dilekci_WorldTV_Yedekler/"
    private fun automaticIsDevice(folder:android.net.Uri):Boolean=folder==automaticDeviceFolder
    private val automaticHandler=android.os.Handler(android.os.Looper.getMainLooper())
    private val automaticTick=object:Runnable {
        override fun run() {
            if(!resumed || isFinishing || isDestroyed) return
            if(automaticPrefs.getBoolean("enabled",false)) automaticStart(false)
            automaticHandler.postDelayed(this,60000L)
        }
    }
    private fun automaticSchedule() {
        automaticHandler.removeCallbacks(automaticTick)
        if(resumed) automaticHandler.postDelayed(automaticTick,15000L)
    }
    private fun automaticReady():Boolean =
        android.os.Build.VERSION.SDK_INT>=26 && !busy && !trialBusy && !aiBusy &&
            !cacheSyncing && !inspectingReviewInventory && !readingSharedReviewSummary &&
            !portableRestoreState.getBoolean("pending",false)
    private fun automaticKey(create:Boolean):javax.crypto.SecretKey {
        val alias="dilekci.worldtv.automaticbackup.aes.v1"
        val store=java.security.KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        val existing=store.getKey(alias,null) as? javax.crypto.SecretKey
        if(existing!=null) return existing
        if(!create) throw java.io.IOException()
        val gen=javax.crypto.KeyGenerator.getInstance("AES","AndroidKeyStore")
        gen.init(android.security.keystore.KeyGenParameterSpec.Builder(alias,
            android.security.keystore.KeyProperties.PURPOSE_ENCRYPT or android.security.keystore.KeyProperties.PURPOSE_DECRYPT)
            .setBlockModes(android.security.keystore.KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(android.security.keystore.KeyProperties.ENCRYPTION_PADDING_NONE)
            .setKeySize(256).setRandomizedEncryptionRequired(true).build())
        return gen.generateKey()
    }
    private fun automaticSeal(password:CharArray,folder:String):String {
        val buffer=Charsets.UTF_8.encode(java.nio.CharBuffer.wrap(password))
        val plain=ByteArray(buffer.remaining()).also { buffer.get(it) }
        if(buffer.hasArray()) buffer.array().fill(0)
        try {
            val cipher=javax.crypto.Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(javax.crypto.Cipher.ENCRYPT_MODE,automaticKey(true))
            cipher.updateAAD(folder.toByteArray(Charsets.UTF_8))
            val encrypted=cipher.doFinal(plain)
            return try { android.util.Base64.encodeToString(cipher.iv,android.util.Base64.NO_WRAP)+":"+
                android.util.Base64.encodeToString(encrypted,android.util.Base64.NO_WRAP) }
            finally { encrypted.fill(0) }
        } finally { plain.fill(0) }
    }
    private fun automaticOpen(value:String,folder:String):CharArray {
        val parts=value.split(':',limit=2)
        if(parts.size!=2) throw java.io.IOException()
        val iv=android.util.Base64.decode(parts[0],android.util.Base64.NO_WRAP)
        val encrypted=android.util.Base64.decode(parts[1],android.util.Base64.NO_WRAP)
        val cipher=javax.crypto.Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(javax.crypto.Cipher.DECRYPT_MODE,automaticKey(false),javax.crypto.spec.GCMParameterSpec(128,iv))
        cipher.updateAAD(folder.toByteArray(Charsets.UTF_8))
        val plain=try { cipher.doFinal(encrypted) } finally { encrypted.fill(0) }
        return try {
            val buffer=Charsets.UTF_8.decode(java.nio.ByteBuffer.wrap(plain))
            try { CharArray(buffer.remaining()).also { buffer.get(it) } }
            finally { if(buffer.hasArray()) buffer.array().fill('\u0000') }
        } finally { plain.fill(0) }
    }
    private fun automaticDigest(bytes:ByteArray):String =
        android.util.Base64.encodeToString(java.security.MessageDigest.getInstance("SHA-256").digest(bytes),android.util.Base64.NO_WRAP)
    private fun automaticGrant(folder:android.net.Uri):Boolean =
        if(automaticIsDevice(folder)) android.os.Build.VERSION.SDK_INT>=29
        else contentResolver.persistedUriPermissions.any { it.uri==folder && it.isReadPermission && it.isWritePermission }
    private fun automaticCreateTarget(folder:android.net.Uri,filename:String):android.net.Uri {
        if(automaticIsDevice(folder)) {
            if(android.os.Build.VERSION.SDK_INT<29) throw java.io.IOException()
            val values=android.content.ContentValues().apply {
                put(android.provider.MediaStore.MediaColumns.DISPLAY_NAME,filename)
                put(android.provider.MediaStore.MediaColumns.MIME_TYPE,"application/octet-stream")
                put(android.provider.MediaStore.MediaColumns.RELATIVE_PATH,automaticDevicePath)
                put(android.provider.MediaStore.MediaColumns.IS_PENDING,1)
            }
            return contentResolver.insert(android.provider.MediaStore.Downloads.getContentUri(android.provider.MediaStore.VOLUME_EXTERNAL_PRIMARY),values)
                ?: throw java.io.IOException()
        }
        val parent=android.provider.DocumentsContract.buildDocumentUriUsingTree(folder,
            android.provider.DocumentsContract.getTreeDocumentId(folder))
        return android.provider.DocumentsContract.createDocument(contentResolver,parent,"application/octet-stream",filename)
            ?: throw java.io.IOException()
    }
    private fun automaticPublishDevice(uri:android.net.Uri) {
        if(android.os.Build.VERSION.SDK_INT<29) throw java.io.IOException()
        val values=android.content.ContentValues().apply { put(android.provider.MediaStore.MediaColumns.IS_PENDING,0) }
        if(contentResolver.update(uri,values,null,null)!=1) throw java.io.IOException()
    }
    private fun automaticOwnedDeviceFile(uri:android.net.Uri):Boolean {
        if(android.os.Build.VERSION.SDK_INT<29 || uri.authority!="media") return false
        return runCatching {
            contentResolver.query(uri,arrayOf(android.provider.MediaStore.MediaColumns.DISPLAY_NAME,
                android.provider.MediaStore.MediaColumns.RELATIVE_PATH),null,null,null)?.use { c ->
                c.moveToFirst() && c.getString(0).matches(Regex("Dilekci_WorldTV_Cihaz_[0-9]{8}_[0-9]{6}_[0-9a-f-]{12}\\.dwtbackup")) &&
                    c.getString(1)==automaticDevicePath
            } ?: false
        }.getOrDefault(false)
    }
    private fun automaticDeleteTarget(uri:android.net.Uri,device:Boolean,justCreated:Boolean=false) {
        runCatching {
            if(device) {
                // Never remove unrelated shared files. An older generation must match our dedicated path and filename.
                if(uri.authority=="media" && (justCreated || automaticOwnedDeviceFile(uri))) contentResolver.delete(uri,null,null)
            } else android.provider.DocumentsContract.deleteDocument(contentResolver,uri)
        }
    }
    private fun automaticHistory():List<String> = runCatching {
        val a=JSONArray(automaticPrefs.getString("history","[]") ?: "[]")
        (0 until minOf(a.length(),2)).map { a.getString(it) }
    }.getOrDefault(emptyList())
    private fun automaticStatus():String {
        val enabled=automaticPrefs.getBoolean("enabled",false)
        val time=automaticPrefs.getLong("last",0L)
        val date=if(time>0L) java.text.SimpleDateFormat("dd.MM.yyyy HH:mm",Locale.ROOT).format(java.util.Date(time)) else "Henüz yok"
        val state=if(automaticBackupLock.get()) "Yedekleme devam ediyor" else if(enabled) "Otomatik yedekleme açık" else "Otomatik yedekleme kapalı"
        val error=automaticPrefs.getString("error","").orEmpty()
        val destination=when(automaticPrefs.getString("folder",null)) {
            automaticDeviceFolder.toString() -> "Cihaz / İndirilenler / Dilekci_WorldTV_Yedekler"
            null -> "Henüz ayarlanmadı"
            else -> "Seçilen klasör"
        }
        return state+"\nYedek konumu: "+destination+"\nSon doğrulanan yedek: "+date+
            (if(error.isNotEmpty()) "\nSon işlem: "+error else "")+
            "\nUygulama açıkken yaklaşık dakikada bir değişiklik kontrol edilir. İki doğrulanan otomatik nesil saklanır. Uygulamayı silmeden önce Şimdi yedekle ile son kaydı doğrulayın."
    }
    private fun automaticMenu() {
        val panel=LinearLayout(this).apply { orientation=LinearLayout.VERTICAL; setPadding(dp(16),dp(8),dp(16),dp(8)) }
        panel.addView(text(automaticStatus()).apply { textSize=16f; setTextColor(android.graphics.Color.WHITE) })
        val dialog=AlertDialog.Builder(this).setTitle("Otomatik yedekleme ve geri yükleme")
            .setView(ScrollView(this).apply { addView(panel) }).setNegativeButton("Kapat",null).create()
        fun add(label:String,action:()->Unit) {
            panel.addView(Button(this).apply { text=label; isAllCaps=false; setOnClickListener { dialog.dismiss(); action() } })
        }
        if(android.os.Build.VERSION.SDK_INT>=29) add("Cihazda yedeklemeyi ayarla (Drive gerekmez)") { automaticDeviceSetup() }
        add("İsteğe bağlı başka klasör seç") { automaticPickFolder() }
        val configured=automaticPrefs.contains("folder") && automaticPrefs.contains("secret")
        if(configured) {
            add("Şimdi yedekle") { automaticStart(true) }
            if(automaticPrefs.getBoolean("enabled",false))
                add("Otomatik yedeklemeyi kapat") {
                    if(automaticBackupLock.get()) toast("Yedekleme bitince tekrar deneyin")
                    else if(automaticPrefs.edit().putBoolean("enabled",false).commit()) toast("Otomatik yedekleme kapatıldı; dosyalar korundu")
                    else toast("Ayar kaydedilemedi")
                }
            else add("Otomatik yedeklemeyi aç") { automaticStart(true,enableOnSuccess=true) }
            add("Yedek parolasını değiştir") {
                if(!portableAvailable()) return@add
                val folder=android.net.Uri.parse(automaticPrefs.getString("folder","").orEmpty())
                if(!automaticGrant(folder)) toast("Önce yedek konumunu yeniden ayarlayın")
                else automaticPassword(folder)
            }
        }
        add("Yedeği geri yükle") { automaticRestoreMenu() }
        dialog.show()
    }
    private fun automaticDeviceSetup() {
        if(!portableAvailable()) return
        if(android.os.Build.VERSION.SDK_INT<29) { toast("Cihazda otomatik yedek Android 10 ve üzerini gerektirir"); return }
        AlertDialog.Builder(this).setTitle("Cihazda kalıcı şifreli yedek")
            .setMessage("Yedekler İndirilenler / Dilekci_WorldTV_Yedekler klasöründe şifreli saklanır. Drive veya klasör seçme gerekmez. Önceki bulut ve manuel yedekler korunur. Yeni kurulumda Android dosya izinleri sıfırlanır; yedeği seçip parolanızı girmeniz gerekebilir. Başka cihaza aktarım otomatik değildir.")
            .setPositiveButton("Parolayı ayarla") { _,_ -> automaticPassword(automaticDeviceFolder) }
            .setNegativeButton("İptal",null).show()
    }
    private fun automaticRestoreMenu() {
        if(!portableAvailable()) return
        val history=automaticHistory()
        val local=automaticPrefs.getString("folder",null)==automaticDeviceFolder.toString()
        val candidates=if(local) history.mapNotNull { value ->
            val uri=android.net.Uri.parse(value)
            if(!automaticOwnedDeviceFile(uri)) null
            else {
                val name=runCatching {
                    contentResolver.query(uri,arrayOf(android.provider.MediaStore.MediaColumns.DISPLAY_NAME),null,null,null)
                        ?.use { if(it.moveToFirst()) it.getString(0) else null }
                }.getOrNull()
                if(name==null) null else uri to name
            }
        } else emptyList()
        if(candidates.isEmpty()) { portablePick(false); return }
        val labels=candidates.mapIndexed { i,pair -> (if(i==0) "Son yedek: " else "Önceki yedek: ")+pair.second }+
            listOf("Başka bir yedek dosyası seç")
        AlertDialog.Builder(this).setTitle("Şifreli yedeği seç")
            .setItems(labels.toTypedArray()) { _,index ->
                if(!portableAvailable()) return@setItems
                if(index>=candidates.size) portablePick(false)
                else AlertDialog.Builder(this).setTitle("Geri yükleme")
                    .setMessage("Yalnızca kayıt veya kişisel ayar bulunmayan uygulamaya geri yüklenir. Mevcut kayıtlar otomatik silinmez.")
                    .setPositiveButton("Devam") { _,_ -> portablePassword(candidates[index].first,false) }
                    .setNegativeButton("İptal",null).show()
            }.setNegativeButton("İptal",null).show()
    }
    private fun automaticPickFolder() {
        if(!portableAvailable()) return
        AlertDialog.Builder(this).setTitle("Kalıcı yedek klasörü")
            .setMessage("Uygulama dışındaki özel bir klasörü bir kez seçin. Dosyalar yalnızca izin verdiğiniz klasörde tutulur. Bu klasör diğer cihazda da erişilebilir olmalı; bulut klasörü dosya seçicide sunulmuyorsa mevcut manuel yedekleme kullanılabilir. Eski manuel yedekler silinmez.")
            .setPositiveButton("Klasör seç") { _,_ ->
                if(!portableAvailable()) return@setPositiveButton
                try {
                    startActivityForResult(Intent(Intent.ACTION_OPEN_DOCUMENT_TREE).apply {
                        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION or
                            Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION or Intent.FLAG_GRANT_PREFIX_URI_PERMISSION)
                    },532)
                } catch(e:Exception) { toast("Bu cihazda klasör seçici açılamadı; manuel yedek kullanılabilir") }
            }.setNegativeButton("İptal",null).show()
    }
    private fun automaticFolderResult(resultCode:Int,data:Intent?) {
        if(resultCode!=RESULT_OK) return
        val returned=data ?: return
        val folder=returned.data ?: return
        if(!portableAvailable()) return
        try {
            val flags=returned.flags and (Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
            if(flags!=(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION)) throw java.io.IOException()
            contentResolver.takePersistableUriPermission(folder,flags)
            if(!automaticGrant(folder) || !android.provider.DocumentsContract.isTreeUri(folder)) throw java.io.IOException()
            automaticPassword(folder)
        } catch(e:Exception) { toast("Kalıcı klasör izni alınamadı; manuel yedek kullanılabilir") }
    }
    private fun automaticPassword(folder:android.net.Uri) {
        if(!portableAvailable()) return
        val box=LinearLayout(this).apply { orientation=LinearLayout.VERTICAL; setPadding(dp(20),0,dp(20),0) }
        fun field(label:String)=EditText(this).apply {
            hint=label; setSingleLine(true); isSaveEnabled=false
            inputType=android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_VARIATION_PASSWORD
            filters=arrayOf<android.text.InputFilter>(android.text.InputFilter.LengthFilter(128))
            if(android.os.Build.VERSION.SDK_INT>=26) importantForAutofill=View.IMPORTANT_FOR_AUTOFILL_NO
        }
        val first=field("Yedek parolası (en az 12 karakter)")
        val second=field("Parolayı yeniden girin")
        box.addView(first); box.addView(second)
        val dialog=AlertDialog.Builder(this).setTitle("Otomatik yedekleme parolası")
            .setMessage("Parola bu cihazda anahtar kasasıyla şifreli tutulur. Yeni kurulumda yedek dosyasını seçip ilgili parolayı yeniden girin. Eski dosyalar önceki parolalarını korur.")
            .setView(box).setNegativeButton("İptal",null).setPositiveButton("Kaydet ve yedekle",null).create()
        dialog.setOnDismissListener { first.text.clear(); second.text.clear() }
        dialog.show(); dialog.window?.addFlags(android.view.WindowManager.LayoutParams.FLAG_SECURE)
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
            val password=CharArray(first.text.length) { first.text[it] }
            if(password.size<12 || second.text.length!=password.size || !password.indices.all { password[it]==second.text[it] }) {
                password.fill('\u0000'); first.error="En az 12 karakter ve eşleşen iki parola girin"
            } else {
                dialog.dismiss()
                automaticStart(true,folder,password,true)
            }
        }
    }
    private fun automaticStart(manual:Boolean,newFolder:android.net.Uri?=null,newPassword:CharArray?=null,enableOnSuccess:Boolean=false) {
        if(!automaticReady() || !automaticBackupLock.compareAndSet(false,true)) {
            newPassword?.fill('\u0000')
            if(manual) toast("Devam eden işlemin bitmesini bekleyin")
            return
        }
        if(manual) toast("Yedek hazırlanıyor...")
        Thread {
            var password:CharArray?=newPassword
            var snapshot:ByteArray?=null
            var created:android.net.Uri?=null
            var createdOnDevice=false
            var committed=false
            var result:String?=null
            try {
                val prefs=automaticPrefs
                val folder=newFolder ?: android.net.Uri.parse(prefs.getString("folder","").orEmpty())
                val folderText=folder.toString()
                val device=automaticIsDevice(folder)
                if(!automaticGrant(folder) || (!device && !android.provider.DocumentsContract.isTreeUri(folder))) throw java.io.IOException()
                val wrapped=if(newPassword!=null) automaticSeal(newPassword,folderText) else prefs.getString("secret",null) ?: throw java.io.IOException()
                val pass=password ?: automaticOpen(wrapped,folderText).also { password=it }
                val data=portableSnapshot().also { snapshot=it }
                val digest=automaticDigest(data)
                val sameFolder=prefs.getString("folder",null)==folderText
                val existing=if(sameFolder) automaticHistory() else emptyList()
                if(!manual && sameFolder && existing.isNotEmpty() && digest==prefs.getString("digest",null)) {
                    // If the newest generation vanished, create a replacement despite unchanged data.
                    val present=runCatching {
                        contentResolver.query(android.net.Uri.parse(existing.first()),
                            arrayOf(if(device) android.provider.BaseColumns._ID else android.provider.DocumentsContract.Document.COLUMN_DOCUMENT_ID),null,null,null)
                            ?.use { it.moveToFirst() } ?: false
                    }.getOrDefault(false)
                    if(present) return@Thread
                }
                val stamp=java.text.SimpleDateFormat("yyyyMMdd_HHmmss",Locale.ROOT).format(java.util.Date())
                val filename=(if(device) "Dilekci_WorldTV_Cihaz_" else "Dilekci_WorldTV_Auto_")+stamp+"_"+java.util.UUID.randomUUID().toString().take(12)+".dwtbackup"
                val header=portableMagic+ByteArray(28).also { java.security.SecureRandom().nextBytes(it) }
                val encrypted=portableCipher(javax.crypto.Cipher.ENCRYPT_MODE,pass,header).doFinal(data)
                try {
                    val target=automaticCreateTarget(folder,filename)
                    created=target
                    createdOnDevice=device
                    contentResolver.openOutputStream(target,"wt")?.use { it.write(header); it.write(encrypted); it.flush() } ?: throw java.io.IOException()
                    val check=portableReadEncrypted(target,pass)
                    try { if(!java.security.MessageDigest.isEqual(data,check)) throw PortableInvalid() }
                    finally { check.fill(0) }
                    // The local generation becomes visible to file managers only after authentication.
                    if(device) automaticPublishDevice(target)
                    val history=listOf(target.toString())+existing
                    val editor=prefs.edit().putString("folder",folderText).putString("secret",wrapped)
                        .putString("history",JSONArray(history.take(2)).toString()).putString("digest",digest)
                        .putLong("last",System.currentTimeMillis()).remove("error")
                    if(enableOnSuccess) editor.putBoolean("enabled",true)
                    if(!editor.commit()) throw java.io.IOException()
                    committed=true
                    // Prune only generations previously created by this installation, after verification.
                    for(old in history.drop(2)) {
                        automaticDeleteTarget(android.net.Uri.parse(old),device)
                    }
                    if(manual) result="Şifreli otomatik yedek oluşturuldu ve doğrulandı"
                } finally { encrypted.fill(0) }
            } catch(e:Exception) {
                if(!committed) created?.let { automaticDeleteTarget(it,createdOnDevice,true) }
                result=when(e) {
                    is PortableLimit -> "Yedek boyut sınırını aştı; önceki yedek korundu"
                    is PocketSecretUnavailable -> "AI anahtarı açılamadı; önceki yedek korundu"
                    else -> "Yedek tamamlanamadı. Klasör izni ve depolamayı kontrol edin; önceki yedek korunur."
                }
                automaticPrefs.edit().putString("error",result).apply()
            } finally {
                password?.fill('\u0000'); snapshot?.fill(0)
                automaticBackupLock.set(false)
                if(manual && result!=null) runOnUiThread { if(!isFinishing && !isDestroyed) toast(result ?: "") }
            }
        }.start()
    }

    private fun renderSettings(row:LinearLayout) {
        binding.contentTitle.text="DİLEKÇİ WORLD TV PREMIUM"; binding.contentDescription.text="Uygulama ve sistem bilgi merkezi"
        val l=LinearLayout(this).apply { orientation=LinearLayout.VERTICAL }; val r=LinearLayout(this).apply { orientation=LinearLayout.VERTICAL }
        row.addView(ScrollView(this).apply { addView(l) },LinearLayout.LayoutParams(0,-1,1f)); row.addView(ScrollView(this).apply { addView(r) },LinearLayout.LayoutParams(0,-1,1.5f))
        adjustTouchColumns(row)
        l.addView(item("Sistem bilgileri",17f) { showSystemInfo(r) })
        l.addView(item("Bilgileri yenile",16f) { showSystemInfo(r) })
        l.addView(item("IPTV liste yönetimi",16f) { showSettingsLists(r) })
        l.addView(item("JSON YÜKLE / KAYDET",16f) { showJsonInboxMenu() })
        l.addView(item("🔐 Şifreli yedek oluştur",16f) { portablePick(true) })
        l.addView(item("📂 Şifreli yedeği geri yükle",16f) { portablePick(false) })
        l.addView(item("🔄 Otomatik yedekleme ve geri yükleme",16f) { automaticMenu() })
        showSystemInfo(r)
    }
    private var settingsRequest=0L
    private fun showSystemInfo(r:LinearLayout) {
        val request=++settingsRequest
        val generation=sectionRequest
        sectionSignal?.cancel(); sectionWorker.queue.clear()
        val signal=android.os.CancellationSignal(); sectionSignal=signal
        r.removeAllViews()
        fun line(label:String,value:Any) { r.addView(text("$label: $value").apply { textSize=16f }) }
        r.addView(text("UYGULAMA BİLGİLERİ"))
        line("Uygulama", "Dilekçi World TV Premium")
        val info=packageManager.getPackageInfo(packageName,0)
        line("Sürüm",info.versionName ?: "Bilinmiyor")
        line("Son güncelleme",java.text.SimpleDateFormat("dd.MM.yyyy HH:mm",tr).format(java.util.Date(info.lastUpdateTime)))
        line("Ana ekran bölüm sayısı",categories.size)
        r.addView(text("CİHAZ VE BELLEK"))
        line("Cihaz",android.os.Build.MANUFACTURER+" "+android.os.Build.MODEL)
        line("Android",android.os.Build.VERSION.RELEASE)
        val am=getSystemService(ACTIVITY_SERVICE) as android.app.ActivityManager
        val mem=android.app.ActivityManager.MemoryInfo(); am.getMemoryInfo(mem)
        fun mb(n:Long)="${n/1048576L} MB"
        line("Toplam RAM",mb(mem.totalMem)); line("Kullanılabilir RAM",mb(mem.availMem))
        val runtime=Runtime.getRuntime()
        line("Uygulama Java bellek kullanımı",mb(runtime.totalMemory()-runtime.freeMemory()))
        line("Java bellek sınırı",mb(runtime.maxMemory()))
        line("Poster önbelleği",mb(posterCache.size().toLong()))
        val disk=android.os.StatFs(filesDir.absolutePath)
        line("Depolama toplam",mb(disk.totalBytes)); line("Depolama boş",mb(disk.availableBytes))
        r.addView(text("KANAL VE LİSTE BİLGİLERİ"))
        val snapshot=channels.toList()
        val fileCount=files.size; val connectionCount=connections.size
        val sourceTotal=files.sumOf { it.channels.size.toLong() }+connections.sumOf { it.channels.size.toLong() }
        val pending=text("Kanal bilgileri hazırlanıyor…")
        r.addView(pending)
        sectionWorker.execute {
            val lines=mutableListOf<Pair<String,Any>>()
            fun add(label:String,value:Any) { lines.add(label to value) }
            try {
                val counts=db.rawQuery("SELECT bucket,count(*) FROM ch GROUP BY bucket",null,signal).use { c -> mutableMapOf<String,Long>().apply { while(c.moveToNext()) put(c.getString(0),c.getLong(1)) } }
                add("Dünya TV",snapshot.size); add("Dünya TV ülke sayısı",snapshot.map { it.country }.distinct().size)
                add("Dünya TV Deneme",worldTrialCount(signal)); add("IPTV Deneme",counts["iptv"] ?: 0L)
                permanentBuckets.forEach { (label,bucket) -> if(label!=iptv) add(label,counts[bucket] ?: 0L) }
                val named=db.rawQuery("SELECT bucket FROM iptv_named",null,signal).use { c -> mutableListOf<String>().apply { while(c.moveToNext()) add(c.getString(0)) } }
                add("IPTV kalıcı kanallar",counts["saved_iptv"] ?: 0L)
                add("IPTV isimli listeler",named.size)
                add("IPTV dosya listeleri",fileCount); add("IPTV bağlantıları",connectionCount)
                add("IPTV toplam kayıt",(counts["saved_iptv"] ?: 0L)+named.sumOf { counts[it] ?: 0L }+sourceTotal)
            } catch(ex:Exception) { add("Kanal bilgileri","Şu anda okunamadı") }
            runOnUiThread {
                if(!isDestroyed && !isFinishing && !signal.isCanceled && category==settings && generation==sectionRequest && request==settingsRequest && r.isAttachedToWindow) {
                    r.removeView(pending)
                    lines.forEach { (label,value) -> line(label,value) }
                    line("Liste işlemi",if(busy || trialBusy) "Devam ediyor" else "Beklemede")
                    line("Bilgiler","Yenile seçeneği ile güncellenir")
                }
            }
        }
    }
    private fun showSettingsLists(r:LinearLayout) {
        settingsRequest++
        sectionSignal?.cancel(); sectionSignal=null; sectionWorker.queue.clear()
        r.removeAllViews()
        r.addView(text("YÜKLENEN LİSTELER"))
        r.addView(item("Kaydedilen IPTV Kanalları",16f) { source=Source.FILE; selectedFile=permanentIptvId; group="Tüm Kanallar"; select(iptv) })
        connections.forEach { c -> r.addView(item("${c.source.title}: ${c.name}",16f) {
            AlertDialog.Builder(this).setTitle(c.name).setItems(arrayOf("Aç","Sil")) { _,i -> when(i) {
                0 -> { source=c.source; selectedConnection=c.id; group="Tüm Kanallar"; select(iptv) }
                1 -> AlertDialog.Builder(this).setMessage("Bu bağlantı silinsin mi?").setPositiveButton("Sil") { _,_ -> persistConnections(connections.filter { it.id!=c.id }) }.setNegativeButton("İptal",null).show()
            } }.show()
        }) }
        files.forEach { f -> r.addView(item(f.name,16f) {
            AlertDialog.Builder(this).setTitle(f.name).setItems(arrayOf("Aç","Sil")) { _,i -> when(i) {
                0->{ source=Source.FILE; selectedFile=f.id; group="Tüm Kanallar"; select(iptv) }
                1->{ AlertDialog.Builder(this).setMessage("Liste silinsin mi? Orijinal dosya korunur.").setPositiveButton("Sil") { _,_-> if(!busy) persistFiles(files.filter { it.id!=f.id }) }.setNegativeButton("İptal",null).show() }
            } }.show()
        }) }
    }
    private fun persistFiles(items:List<FileList>) {
        if(busy) return; busy=true
        Thread { val ok=try { storeFiles(items) } catch(e:Exception) { false }; runOnUiThread { busy=false; if(!isDestroyed && !isFinishing) { if(ok) { files.clear(); files.addAll(items); if(screen==null) render() } else toast("Kayıt başarısız") } } }.start()
    }
    // FINAL 161: lightweight playback status, independent from player diagnostics and data.
    private val playbackStatusHandler=android.os.Handler(android.os.Looper.getMainLooper())
    private var playbackStatusView:TextView?=null
    private fun clearPlaybackStatus() {
        playbackStatusHandler.removeCallbacksAndMessages(null)
        playbackStatusView?.let { (it.parent as? FrameLayout)?.removeView(it) }
        playbackStatusView=null
    }
    private fun showPlaybackStatus(p:ExoPlayer,message:String,hideAfter:Long=0L) {
        val frame=screen ?: return
        if(player!==p || isDestroyed || isFinishing) return
        playbackStatusHandler.removeCallbacksAndMessages(null)
        val status=playbackStatusView ?: TextView(this).apply {
            textSize=16f; setTextColor(-1); gravity=Gravity.CENTER
            setPadding(dp(16),dp(10),dp(16),dp(10))
            maxLines=3; ellipsize=android.text.TextUtils.TruncateAt.END
            isFocusable=false; isClickable=false
            background=android.graphics.drawable.GradientDrawable().apply {
                setColor(0xE6192638.toInt()); cornerRadius=dp(12).toFloat()
            }
        }.also { view ->
            playbackStatusView=view
            frame.addView(view,FrameLayout.LayoutParams(-1,-2,Gravity.TOP).apply {
                setMargins(dp(16),dp(if(touchDevice) 64 else 16),dp(16),0)
            })
        }
        status.text=playing.getOrNull(current)?.name.orEmpty()+"\n"+message
        status.visibility=View.VISIBLE
        if(hideAfter>0L) playbackStatusHandler.postDelayed({
            if(player===p && playbackStatusView===status) status.visibility=View.GONE
        },hideAfter)
    }
    private fun stepPlaybackChannel(delta:Int) {
        if(playbackVod() || playing.isEmpty()) return
        val next=current+delta
        if(next !in playing.indices) { toast(if(delta<0) "İlk kanal" else "Son kanal"); return }
        if(panel!=null) hideSide()
        play(next)
    }
    private fun seekPlaybackStep(p:ExoPlayer,back:Boolean) {
        if(player!==p || !playbackVod()) return
        if(!p.isCurrentMediaItemSeekable) {
            showPlaybackOverlay("ℹ","Bu yayın sarılamıyor"); return
        }
        val next=(p.currentPosition+if(back) -10000L else 10000L).coerceAtLeast(0L)
        p.seekTo(if(p.duration>0) next.coerceAtMost(p.duration) else next)
        showPlaybackOverlay(if(back) "⏪" else "⏩",if(back) "10 saniye geri" else "10 saniye ileri")
    }
    private val overlayHandler = android.os.Handler(android.os.Looper.getMainLooper())
    private var playbackOverlay: LinearLayout? = null
    private var overlayTime: TextView? = null
    private var overlayProgress: ProgressBar? = null
    private fun hidePlaybackOverlay() {
        overlayHandler.removeCallbacksAndMessages(null)
        playbackOverlay?.let { (it.parent as? FrameLayout)?.removeView(it) }
        playbackOverlay=null; overlayTime=null; overlayProgress=null
    }
    private fun playbackTime(ms:Long):String {
        val seconds=ms.coerceAtLeast(0L)/1000L
        return String.format(Locale.ROOT,"%02d:%02d:%02d",seconds/3600,seconds/60%60,seconds%60)
    }
    private fun showPlaybackOverlay(symbol:String,message:String,durationMs:Long=3500L) {
        val f=screen ?: return
        val p=player ?: return
        hidePlaybackOverlay()
        val movie=playbackVod()
        val box=LinearLayout(this).apply {
            orientation=LinearLayout.VERTICAL; gravity=Gravity.CENTER
            setPadding(dp(24),dp(12),dp(24),dp(12)); setBackgroundColor(0xD9101827.toInt())
            isFocusable=false; isClickable=false
        }
        playbackOverlay=box
        val icons=if(movie && p.isCurrentMediaItemSeekable) "⏪ 10 sn       $symbol       10 sn ⏩" else symbol
        box.addView(text(icons).apply { textSize=28f; gravity=Gravity.CENTER })
        box.addView(text(message).apply { textSize=17f; gravity=Gravity.CENTER })
        if(movie) {
            overlayProgress=ProgressBar(this,null,android.R.attr.progressBarStyleHorizontal).apply { max=1000; isFocusable=false }
            box.addView(overlayProgress,LinearLayout.LayoutParams(-1,dp(8)))
            overlayTime=text("").apply { textSize=14f; gravity=Gravity.CENTER }
            box.addView(overlayTime)
        }
        f.addView(box,FrameLayout.LayoutParams(-1,-2,Gravity.BOTTOM).apply { setMargins(dp(24),0,dp(24),dp(24)) })
        val tick=object:Runnable {
            override fun run() {
                if(player!==p || playbackOverlay!==box) return
                val duration=p.duration; val position=p.currentPosition.coerceAtLeast(0L)
                overlayTime?.text=playbackTime(position)+" / "+if(duration>0) playbackTime(duration) else "--:--:--"
                overlayProgress?.visibility=if(duration>0 && p.isCurrentMediaItemSeekable) View.VISIBLE else View.GONE
                overlayProgress?.progress=if(duration>0) (position.toDouble()/duration*1000).toInt().coerceIn(0,1000) else 0
                overlayHandler.postDelayed(this,250L)
            }
        }
        if(movie) tick.run()
        overlayHandler.postDelayed({ hidePlaybackOverlay() },durationMs)
    }
    private fun togglePlayback(p:ExoPlayer) {
        if(p.playWhenReady) { p.pause(); showPlaybackOverlay("⏸","Duraklatıldı") }
        else { p.play(); showPlaybackOverlay("▶","Oynatılıyor") }
    }
    // Use ExoPlayer's original adaptive selection initially. Only try HD once the
    // currently playing HLS stream has been stable and has sufficient headroom.
    private fun clearSmartQuality() {
        qualityHandler.removeCallbacksAndMessages(null)
        val q=qualitySession
        qualitySession=null
        if(q!=null && q.active && player===q.player) {
            q.active=false
            try { q.player.trackSelectionParameters=q.base }
            catch(e:Exception) { android.util.Log.w("WorldTVQuality","Quality reset failed",e) }
        }
        qualityMessage="Otomatik kalite"
    }
    private fun smartQualityFallback(q:SmartQualitySession,reason:String) {
        if(qualitySession!==q || player!==q.player || !q.active) return
        q.active=false
        q.attempted=true
        qualityMessage="Otomatik kalite • "+reason
        try { q.player.trackSelectionParameters=q.base }
        catch(e:Exception) { android.util.Log.w("WorldTVQuality","Quality fallback failed",e) }
    }
    private fun playbackQualityInfo(p:ExoPlayer):String {
        val size=p.videoSize
        val dims=if(size.width>0 && size.height>0) "${size.width} × ${size.height}" else "Henüz ölçülmedi"
        val rate=qualityMeter?.bitrateEstimate ?: 0L
        val network=if(rate>0) String.format(Locale.ROOT,"%.1f Mb/sn",rate/1000000.0) else "Henüz ölçülmedi"
        return "Görüntü: $dims\nTahmini bağlantı: $network\n$qualityMessage"
    }
    private fun activeDiagnosis(p:ExoPlayer):PlaybackDiagnosis? =
        diagnosis?.takeIf { it.player===p && player===p && p.currentMediaItem==it.item }
    private fun diagnosisNow():Long=android.os.SystemClock.elapsedRealtime()
    private fun diagnosisDuration(ms:Long):String=String.format(Locale.ROOT,"%.1f sn",ms.coerceAtLeast(0L)/1000.0)
    private fun finishDiagnosisBuffer(d:PlaybackDiagnosis,now:Long) {
        if(d.bufferSince==0L) return
        val elapsed=(now-d.bufferSince).coerceAtLeast(0L)
        d.bufferTotal+=elapsed
        d.bufferLongest=maxOf(d.bufferLongest,elapsed)
        d.bufferSince=0L
    }
    private fun clearDiagnosisPosition(d:PlaybackDiagnosis) {
        d.lastPosition=-1L; d.lastProgressAt=0L; d.positionSuspected=false
    }
    private fun updateDiagnosisSize(d:PlaybackDiagnosis,size:VideoSize) {
        if(d.attemptFrameAt==0L || size.width<=0 || size.height<=0) return
        if(d.width>0 && d.height>0 && (d.width!=size.width || d.height!=size.height)) d.resolutionChanges++
        d.width=size.width; d.height=size.height
    }
    private fun updateDiagnosisState(d:PlaybackDiagnosis) {
        val p=d.player
        val now=diagnosisNow()
        if(!d.setupFailed && p.playerError==null && p.playbackState==Player.STATE_READY && d.attemptReadyAt==0L) {
            d.attemptReadyAt=now
            if(d.firstReadyAt==0L) d.firstReadyAt=now
        }
        // Only count post-first-frame buffering while playback is requested in the foreground.
        val buffering=resumed && !d.setupFailed && p.playerError==null && p.playWhenReady &&
            d.attemptFrameAt>0L && p.playbackState==Player.STATE_BUFFERING
        if(buffering) {
            if(d.bufferSince==0L) { d.bufferSince=now; d.bufferCount++ }
        } else finishDiagnosisBuffer(d,now)
        if(!resumed || !p.isPlaying || p.playerError!=null || d.attemptFrameAt==0L) clearDiagnosisPosition(d)
    }
    private val diagnosisTick=object:Runnable {
        override fun run() {
            val p=player ?: return
            val d=activeDiagnosis(p) ?: return
            if(!resumed || d.setupFailed) return
            updateDiagnosisState(d)
            // This observes only the playback clock, not decoded image pixels.
            // VOD seeks and timeline discontinuities are not treated as freezing.
            if(!playbackVod() && p.isPlaying && p.playerError==null && d.attemptFrameAt>0L) {
                val now=diagnosisNow()
                val position=p.currentPosition
                if(d.lastPosition<0L || position!=d.lastPosition) {
                    d.lastPosition=position; d.lastProgressAt=now; d.positionSuspected=false
                } else if(d.lastProgressAt>0L && now-d.lastProgressAt>=6000L && !d.positionSuspected) {
                    d.positionSuspected=true; d.positionSuspicions++
                }
            } else clearDiagnosisPosition(d)
            if(diagnosis===d && resumed) diagnosisHandler.postDelayed(this,2000L)
        }
    }
    private fun scheduleDiagnosis() {
        diagnosisHandler.removeCallbacksAndMessages(null)
        if(resumed) player?.let { p ->
            activeDiagnosis(p)?.let { d ->
                updateDiagnosisState(d)
                if(!d.setupFailed) diagnosisHandler.postDelayed(diagnosisTick,2000L)
            }
        }
    }
    private fun pauseDiagnosis() {
        diagnosisHandler.removeCallbacksAndMessages(null)
        diagnosis?.let { finishDiagnosisBuffer(it,diagnosisNow()); clearDiagnosisPosition(it) }
    }
    private fun clearDiagnosis() { pauseDiagnosis(); diagnosis=null }
    private fun diagnosisPhase(d:PlaybackDiagnosis):String = when {
        d.attemptFrameAt>0L && d.player.playbackState==Player.STATE_BUFFERING -> "Oynatma / tamponlama"
        d.attemptFrameAt>0L -> "Oynatma"
        d.attemptReadyAt>0L -> "İlk görüntü bekleniyor"
        else -> "Bağlantı ve hazırlık"
    }
    private fun diagnosisError(d:PlaybackDiagnosis,code:String) {
        d.errors++
        d.lastError=code
        d.lastErrorStage=diagnosisPhase(d)
        finishDiagnosisBuffer(d,diagnosisNow())
        clearDiagnosisPosition(d)
    }
    private fun diagnosisRetry(p:ExoPlayer) {
        activeDiagnosis(p)?.let { d ->
            finishDiagnosisBuffer(d,diagnosisNow())
            clearDiagnosisPosition(d)
            d.retries++
            d.attemptReadyAt=0L; d.attemptFrameAt=0L
        }
    }
    private fun playbackDiagnosisInfo(p:ExoPlayer):String {
        val d=diagnosis?.takeIf { it.player===p && player===p } ?: return "Henüz oynatma ölçümü yok"
        if(activeDiagnosis(p)===d) updateDiagnosisState(d)
        val now=diagnosisNow()
        val state=when {
            d.setupFailed -> "Başlatılamadı"
            p.playerError!=null -> "Oynatıcı hatası"
            p.playbackState==Player.STATE_ENDED -> "Yayın sona erdi"
            !p.playWhenReady -> "Oynatma bekliyor / duraklatıldı"
            p.playbackState==Player.STATE_BUFFERING && d.attemptFrameAt>0L -> "Tamponlanıyor"
            p.playbackState==Player.STATE_BUFFERING -> "Bağlantı / ilk görüntü bekleniyor"
            p.isPlaying && d.attemptFrameAt>0L -> "Oynatılıyor"
            p.playbackState==Player.STATE_READY -> "Hazır / ilk görüntü veya oynatma bekleniyor"
            else -> "Hazırlanıyor / boşta"
        }
        val ready=if(d.firstReadyAt>0L) diagnosisDuration(d.firstReadyAt-d.startedAt) else "Ölçülmedi"
        val frame=if(d.firstFrameAt>0L) diagnosisDuration(d.firstFrameAt-d.startedAt) else "Ölçülmedi"
        val currentBuffer=if(d.bufferSince>0L) (now-d.bufferSince).coerceAtLeast(0L) else 0L
        val total=diagnosisDuration(d.bufferTotal+currentBuffer)
        val longest=diagnosisDuration(maxOf(d.bufferLongest,currentBuffer))
        val dims=if(d.width>0 && d.height>0) "${d.width} × ${d.height}" else "Ölçülmedi"
        val suspect=if(playbackVod()) "VOD için ölçülmüyor" else "${d.positionSuspicions}" + (if(d.positionSuspected) " • en az 6 sn ilerlemedi" else "")
        val error=if(d.errors==0) "Yok" else "${d.lastError} • ${d.lastErrorStage}"
        return buildString {
            append("Durum: $state\n")
            append("İlk hazır: $ready | İlk görüntü: $frame\n")
            append("Görüntü: $dims | Değişim: ${d.resolutionChanges}\n")
            append("Tamponlama: ${d.bufferCount} | Toplam: $total | En uzun: $longest\n")
            append("Konum durması şüphesi: $suspect\n")
            append("Hata: ${d.errors} | Yeniden deneme: ${d.retries}\n")
            append("Son hata: $error")
        }
    }
    private fun showPlaybackDiagnosis(p:ExoPlayer) {
        showPlaybackOverlay("Oynatma teşhisi",playbackDiagnosisInfo(p),10000L)
    }
    private fun startSmartQuality(p:ExoPlayer,c:Channel) {
        val meter=qualityMeter ?: return
        if(playbackVod() || (!c.hls && android.net.Uri.parse(c.url).path?.endsWith(".m3u8",true)!=true)) return
        val item=p.currentMediaItem ?: return
        val base=p.trackSelectionParameters
        // Respect pre-existing track overrides and constraints.
        if(base.overrides.values.any { it.type==C.TRACK_TYPE_VIDEO }) return
        val q=SmartQualitySession(p,meter,item,base)
        qualitySession=q
        qualityMessage="Otomatik kalite • HLS"
        val check=object:Runnable {
            override fun run() {
                if(qualitySession!==q || player!==p || p.currentMediaItem!=q.item) return
                try { checkSmartQuality(q) }
                catch(e:Exception) {
                    smartQualityFallback(q,"HD tercihi uygulanamadı")
                    q.attempted=true
                    android.util.Log.w("WorldTVQuality","Quality observation failed",e)
                }
                if(qualitySession===q && (!q.attempted || q.active)) qualityHandler.postDelayed(this,2000L)
            }
        }
        qualityHandler.postDelayed(check,2000L)
    }
    private fun checkSmartQuality(q:SmartQualitySession) {
        val p=q.player
        val now=android.os.SystemClock.elapsedRealtime()
        if(!resumed || !p.playWhenReady) {
            q.stableSince=0L; q.bufferingSince=0L; q.lastWeakSamples=0
            return
        }
        val height=p.videoSize.height
        val estimate=q.meter.bitrateEstimate
        if(q.active) {
            if(p.playerError!=null || p.playbackState==Player.STATE_IDLE || p.playbackState==Player.STATE_ENDED) {
                smartQualityFallback(q,"oynatma durumu"); return
            }
            if(p.playbackState==Player.STATE_READY && p.currentTracks.groups.none { it.type==C.TRACK_TYPE_VIDEO && it.mediaTrackGroup==q.group }) {
                smartQualityFallback(q,"kalite seçenekleri değişti"); return
            }
            if(p.playbackState==Player.STATE_BUFFERING) {
                if(q.bufferingSince==0L) q.bufferingSince=now
                if(now-q.bufferingSince>=4000L) {
                    smartQualityFallback(q,"tamponlama"); return
                }
            } else q.bufferingSince=0L
            if(estimate>0L && estimate<q.minimumBitrate*3L/2L) q.lastWeakSamples++ else q.lastWeakSamples=0
            if(q.lastWeakSamples>=2) {
                smartQualityFallback(q,"bağlantı yavaşladı"); return
            }
            if(now-q.attemptStarted>=20000L && height<720) {
                smartQualityFallback(q,"HD doğrulanamadı"); return
            }
            if(p.isPlaying && height>=720) qualityMessage="HD önceliği • HD çözünürlük ölçüldü"
            return
        }
        if(q.attempted) return
        if(now-q.createdAt>=90000L) { q.attempted=true; return }
        if(!q.firstFrame || !p.isPlaying || p.playbackState!=Player.STATE_READY || height<=0) {
            q.stableSince=0L; return
        }
        if(q.stableSince==0L) q.stableSince=now
        if(now-q.stableSince<12000L) return
        if(height>=720) { q.attempted=true; return }
        if(p.totalBufferedDuration<5000L || estimate<=0L) return
        val group=p.currentTracks.groups.firstOrNull { it.type==C.TRACK_TYPE_VIDEO && it.isSelected && it.isAdaptiveSupported } ?: return
        val options=(0 until group.length).filter { i ->
            val f=group.getTrackFormat(i)
            group.isTrackSupported(i) && f.height in 720..1080 && f.width in 1..1920 &&
                f.height>=q.base.minVideoHeight && f.width>=q.base.minVideoWidth &&
                f.height<=q.base.maxVideoHeight && f.width<=q.base.maxVideoWidth &&
                f.bitrate>0 && f.bitrate in q.base.minVideoBitrate..q.base.maxVideoBitrate &&
                f.bitrate.toLong()*2L<=estimate
        }
        if(options.isEmpty()) return
        // Retain adaptive selection among eligible HD variants when available.
        q.attempted=true
        q.active=true
        q.group=group.mediaTrackGroup
        q.minimumBitrate=options.minOf { group.getTrackFormat(it).bitrate.toLong() }
        q.attemptStarted=now
        qualityMessage="HD önceliği • deneniyor"
        p.trackSelectionParameters=q.base.buildUpon()
            .setOverrideForType(TrackSelectionOverride(group.mediaTrackGroup,options)).build()
    }
    private fun addTouchPlaybackControls(frame:FrameLayout,p:ExoPlayer,vod:Boolean) {
        if(!touchDevice) return
        val buttons=LinearLayout(this).apply {
            orientation=LinearLayout.HORIZONTAL
            setPadding(dp(4),0,dp(4),0)
            setBackgroundColor(0xD9101827.toInt())
        }
        fun control(label:String,action:()->Unit) {
            buttons.addView(Button(this).apply {
                text=label
                minHeight=dp(48)
                setAllCaps(false)
                setOnClickListener { if(player===p && screen===frame) action() }
            },LinearLayout.LayoutParams(-2,-2))
        }
        control("Geri") {
            if(panel!=null) hideSide()
            else { closeVideo(); render() }
        }
        control("Oynat / Duraklat") { togglePlayback(p) }
        if(vod) {
            control("10 sn geri") { seekPlaybackStep(p,true) }
            control("10 sn ileri") { seekPlaybackStep(p,false) }
        } else {
            control("Liste") { if(panel==null) side() else hideSide() }
            control("Önceki") { stepPlaybackChannel(-1) }
            control("Sonraki") { stepPlaybackChannel(1) }
        }
        control("Kalite") { showPlaybackOverlay("ℹ",playbackQualityInfo(p)) }
        control("Teşhis") { showPlaybackDiagnosis(p) }
        control("Kaydet") { saveTrial() }
        val scroll=HorizontalScrollView(this).apply {
            isFillViewport=false
            isHorizontalScrollBarEnabled=true
            addView(buttons,FrameLayout.LayoutParams(-2,-2))
        }
        frame.addView(scroll,FrameLayout.LayoutParams(-1,-2,Gravity.TOP))
        // A separate handle restores the controls after a tap on the hide button.
        val show=Button(this).apply {
            text="Kontroller"
            minHeight=dp(48)
            setAllCaps(false)
            visibility=View.GONE
            setOnClickListener { scroll.visibility=View.VISIBLE; visibility=View.GONE }
        }
        frame.addView(show,FrameLayout.LayoutParams(-2,-2,Gravity.TOP or Gravity.END))
        control("Gizle") { scroll.visibility=View.GONE; show.visibility=View.VISIBLE }
    }

    private fun openVideo(i:Int,displayed:List<Channel>) {
        if(category==trial && cacheSyncing) { toast("Deneme listesi güncelleniyor"); return }
        val a=displayed; if(i !in a.indices) return; closeVideo(); playing=a
        val f=FrameLayout(this).apply { setBackgroundColor(0xFF000000.toInt()); isFocusable=true; isFocusableInTouchMode=true }; screen=f
        addContentView(f,FrameLayout.LayoutParams(-1,-1)); val pv=PlayerView(this).apply { useController=false }; activePlayerView=pv; f.addView(pv,FrameLayout.LayoutParams(-1,-1))
        val vod=category in listOf(cinema,series,docs) || (category==favorites && a[i].group in listOf(cinema,series,docs))
        val loadControl=androidx.media3.exoplayer.DefaultLoadControl.Builder()
            .setBufferDurationsMs(if(vod) 30000 else 20000,if(vod) 90000 else 60000,1500,if(vod) 6000 else 5000)
            .setTargetBufferBytes((if(vod) 64 else 40)*1024*1024).setPrioritizeTimeOverSizeThresholds(false).build()
        val meter=DefaultBandwidthMeter.Builder(this).build()
        qualityMeter=meter
        val p=ExoPlayer.Builder(this).setLoadControl(loadControl).setBandwidthMeter(meter).build(); player=p; pv.player=p
        p.addListener(object:Player.Listener {
            override fun onRenderedFirstFrame() {
                qualitySession?.takeIf { it.player===p && p.currentMediaItem==it.item }?.firstFrame=true
                activeDiagnosis(p)?.let { d ->
                    val now=diagnosisNow()
                    if(d.attemptFrameAt==0L) d.attemptFrameAt=now
                    if(d.firstFrameAt==0L) d.firstFrameAt=now
                    updateDiagnosisSize(d,p.videoSize)
                }
            }
            override fun onVideoSizeChanged(videoSize:VideoSize) {
                activeDiagnosis(p)?.let { updateDiagnosisSize(it,videoSize) }
            }
            override fun onEvents(eventPlayer:Player,events:Player.Events) {
                activeDiagnosis(p)?.let { d ->
                    if(events.contains(Player.EVENT_POSITION_DISCONTINUITY)) clearDiagnosisPosition(d)
                    updateDiagnosisState(d)
                }
            }
            override fun onPlaybackStateChanged(playbackState:Int) {
                if(player!==p) return
                when(playbackState) {
                    Player.STATE_BUFFERING -> if(p.playWhenReady) showPlaybackStatus(p,"Yayın hazırlanıyor / tamponlanıyor…")
                    Player.STATE_ENDED -> showPlaybackStatus(p,"Yayın sona erdi",3500L)
                    else -> Unit
                }
            }
            override fun onPlayWhenReadyChanged(playWhenReady:Boolean,reason:Int) {
                if(player!==p) return
                if(!playWhenReady) {
                    playbackStatusHandler.removeCallbacksAndMessages(null)
                    playbackStatusView?.visibility=View.GONE
                } else if(p.playbackState==Player.STATE_BUFFERING) {
                    showPlaybackStatus(p,"Yayın hazırlanıyor / tamponlanıyor…")
                }
            }
            override fun onIsPlayingChanged(isPlaying:Boolean) {
                if(player!==p) return
                if(!isPlaying) qualitySession?.takeIf { it.player===p }?.stableSince=0L
                if(isPlaying) {
                    confirmed=true
                    showPlaybackStatus(p,"Oynatılıyor",1800L)
                    val item=p.currentMediaItem
                    retryHandler.removeCallbacksAndMessages(null)
                    retryHandler.postDelayed({ if(player===p && p.currentMediaItem==item && p.isPlaying) retryCount=0 },30000L)
                }
            }
            override fun onPlayerError(error:PlaybackException) {
                if(player!==p) return
                activeDiagnosis(p)?.let { diagnosisError(it,"${error.errorCode} (${error.errorCodeName})") }
                qualitySession?.takeIf { it.player===p }?.let {
                    it.stableSince=0L
                    smartQualityFallback(it,"oynatıcı hatası")
                    it.attempted=true
                }
                confirmed=false
                retryHandler.removeCallbacksAndMessages(null)
                if((error.errorCode in 2000..2002 || error.errorCode==PlaybackException.ERROR_CODE_BEHIND_LIVE_WINDOW) && retryCount<3 && p.playWhenReady) {
                    retryCount++
                    showPlaybackStatus(p,"Bağlantı yeniden deneniyor ($retryCount/3)")
                    val failedItem=p.currentMediaItem
                    val behind=error.errorCode==PlaybackException.ERROR_CODE_BEHIND_LIVE_WINDOW
                    retryHandler.postDelayed({
                        if(player===p && p.currentMediaItem==failedItem && p.playWhenReady && p.playerError!=null) {
                            diagnosisRetry(p)
                            if(behind) p.seekToDefaultPosition()
                            p.prepare()
                        }
                    }, 2500L*retryCount)
                } else {
                    showPlaybackStatus(p,"Yayın açılamadı",5000L)
                    toast("Yayın açılamadı")
                }
            }
        })
        addTouchPlaybackControls(f,p,vod); play(i); f.requestFocus()
    }
    private fun play(i:Int) {
        val c=playing.getOrNull(i) ?: return
        val p=player ?: return
        if(i==current && p.currentMediaItem?.localConfiguration?.uri?.toString()==c.url && p.playerError==null && p.playbackState!=Player.STATE_IDLE && p.playbackState!=Player.STATE_ENDED) { p.play(); return }
        clearDiagnosis()
        clearSmartQuality()
        saveMoviePosition(); current=i; if(playbackVod() && panel!=null) hideSide(); confirmed=false; retryCount=0; retryHandler.removeCallbacksAndMessages(null)
        hidePlaybackOverlay()
        showPlaybackStatus(p,"Yayın hazırlanıyor…")
        val m=MediaItem.Builder().setUri(c.url); if(c.hls) m.setMimeType(MimeTypes.APPLICATION_M3U8)
        try {
            val media=m.build()
            diagnosis=PlaybackDiagnosis(p,media)
            p.setMediaItem(media)
            if(playbackVod()) { val pos=moviePrefs.getLong(c.url,0L); if(pos>0) p.seekTo(pos) }
            startSmartQuality(p,c)
            p.prepare(); p.playWhenReady=true
            scheduleDiagnosis()
        } catch(e:Exception) {
            diagnosis?.takeIf { it.player===p }?.let {
                it.setupFailed=true
                diagnosisError(it,"Başlatma hatası (yerel)")
            }
            clearSmartQuality(); showPlaybackStatus(p,"Yayın açılamadı",5000L); toast("Yayın açılamadı")
        }
    }
    private fun side() {
        val f=screen ?: return; if(panel!=null) return; hidePlaybackOverlay()
        val p=LinearLayout(this).apply { orientation=LinearLayout.VERTICAL; setBackgroundColor(0xEE192638.toInt()); setPadding(dp(8),dp(12),dp(8),dp(12)) }; panel=p
        val panelWidth=if(touchDevice) minOf(dp(300),(resources.displayMetrics.widthPixels*0.85f).toInt().coerceAtLeast(1)) else dp(300)
        f.addView(p,FrameLayout.LayoutParams(panelWidth,-1,Gravity.START)); p.addView(text(if(category==iptv && source==Source.FILE) namedTitle() ?: files.firstOrNull { it.id==selectedFile }?.name ?: "KANALLAR" else if(category==iptv) connections.firstOrNull { it.id==selectedConnection }?.name ?: source.title else "KANALLAR"))
        if(touchDevice) p.addView(Button(this).apply {
            text="Listeyi kapat"; setAllCaps(false); minHeight=dp(48)
            setOnClickListener { hideSide() }
        },LinearLayout.LayoutParams(-1,-2))
        val lv=channelList(playing) { i->play(i) }; p.addView(lv,LinearLayout.LayoutParams(-1,0,1f)); lv.requestFocus(); lv.setSelection(current)
    }
    private fun hideSide() { panel?.let { (it.parent as? FrameLayout)?.removeView(it) }; panel=null; screen?.requestFocus() }
    private fun closeVideo() {
        clearDiagnosis(); clearSmartQuality(); qualityMeter=null; hidePlaybackOverlay(); clearPlaybackStatus()
        if(player!=null) saveMoviePosition()
        retryHandler.removeCallbacksAndMessages(null); hideSide()
        val previous=player
        player=null
        // Detach the view before release and ignore callbacks from the previous player.
        activePlayerView?.player=null; activePlayerView=null
        previous?.release()
        screen?.let { (it.parent as? android.view.ViewGroup)?.removeView(it) }
        screen=null; playing=emptyList(); confirmed=false
    }
    private fun saveTrial() {
        if(busy) { toast("Liste işlemi devam ediyor"); return }
        if(category==favorites) { toast("Kanal zaten Favoriler bölümünde"); return }
        if(category!=trial && category!=iptvTrial) { offerFavorite(); return }
        val c=playing.getOrNull(current) ?: return
        if(!confirmed) { toast("Önce yayının açılmasını bekleyin"); return }
        if(category==trial) { chooseWorldDestination(listOf(c)); return }
        chooseDestination(c)
    }
    private fun offerFavorite() {
        val c=playing.getOrNull(current) ?: return
        val origin=category
        AlertDialog.Builder(this).setTitle(favorites).setMessage("${c.name} Favorilere eklensin mi? Orijinal kayıt korunur.")
            .setPositiveButton("Ekle") { _,_ -> savePermanent(favorites,c.copy(group=origin)) }.setNegativeButton("İptal",null).show()
    }
    private fun bucketCount(bucket:String,signal:android.os.CancellationSignal?=null):Int = db.rawQuery("SELECT count(*) FROM ch WHERE bucket=?",arrayOf(bucket),signal).use { it.moveToFirst(); it.getInt(0) }
    private fun chooseDeleteCategory() {
        if(busy) { toast("İşlem devam ediyor"); return }
        val options=permanentBuckets.keys.toList()
        AlertDialog.Builder(this).setTitle("Hangi kategori yönetilsin?")
            .setItems(options.toTypedArray()) { _,i -> manageSavedCategory(options[i]) }
            .setNegativeButton("İptal",null).show()
    }
    private fun chooseMultiDelete(target:String) {
        if(busy || trialBusy) return
        val a=when(target) { world->channels.toList(); trial->dbList("world",includeCache=true); else->dbList(permanentBuckets.getValue(target)) }
        if(a.isEmpty()) { toast("Kanal bulunamadı"); return }
        val selected=linkedSetOf<Int>()
        val box=LinearLayout(this).apply { orientation=LinearLayout.VERTICAL }
        val count=text("0 kanal seçildi • OK ile işaretleyin"); box.addView(count)
        val lv=ListView(this).apply {
            adapter=object:BaseAdapter() {
                override fun getCount()=a.size
                override fun getItem(position:Int)=a[position]
                override fun getItemId(position:Int)=position.toLong()
                override fun getView(position:Int,convertView:View?,parent:ViewGroup?):View {
                    val v=convertView as? TextView ?: this@MainActivity.text("")
                    val c=a[position]
                    v.text="${if(position in selected) "☑" else "☐"} ${position+1}. ${c.name}" + if(target==world || target==trial) " • ${countryName(c.country)}" else ""
                    return v
                }
            }
            setOnItemClickListener { _,_,i,_ -> if(!selected.add(i)) selected.remove(i); count.text="${selected.size} kanal seçildi"; (adapter as BaseAdapter).notifyDataSetChanged() }
        }
        box.addView(lv,LinearLayout.LayoutParams(-1,dp(280)))
        val d=AlertDialog.Builder(this).setTitle("$target • Çoklu kanal sil").setView(box).setPositiveButton("Seçilenleri sil",null).setNegativeButton("İptal",null).create()
        d.show(); lv.requestFocus()
        d.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
            if(selected.isEmpty()) { toast("Önce kanal seçin") }
            else {
                val urls=selected.mapTo(HashSet<String>()) { a[it].url }
                d.dismiss()
                AlertDialog.Builder(this).setTitle("Silme onayı").setMessage("$target: ${selected.size} seçili kanal silinsin mi? Diğer bölümler korunur.")
                    .setPositiveButton("Sil") { _,_ -> deleteMultiCategory(target,urls) }.setNegativeButton("İptal",null).show()
            }
        }
    }
    private fun deleteMultiCategory(target:String,urls:Set<String>) {
        if(busy || trialBusy || urls.isEmpty()) return
        if(target==world) {
            val ok=storeWorld(channels.filterNot { it.url in urls })
            toast(if(ok) "Seçilen kanallar silindi" else "Kayıt başarısız"); render(); return
        }
        val bucket=if(target==trial) "world" else permanentBuckets.getValue(target)
        busy=true
        val progress=AlertDialog.Builder(this).setMessage("Seçilen kanallar siliniyor...").setCancelable(false).create(); progress.show()
        Thread {
            val message=try {
                var n=0
                db.beginTransaction()
                try {
                    for(url in urls) n+=if(target==trial) db.delete("ch","bucket IN ('world','cache') AND url=?",arrayOf(url)) else db.delete("ch","bucket=? AND url=?",arrayOf(bucket,url))
                    if(target==trial) check(worldPrefs.edit().putStringSet("cache_urls",(worldPrefs.getStringSet("cache_urls",emptySet()) ?: emptySet())+urls).commit())
                    db.setTransactionSuccessful()
                } finally { db.endTransaction() }
                "$n kayıt silindi"
            } catch(e:Exception) { "Silme işlemi başarısız" }
            runOnUiThread { busy=false; if(!isDestroyed && !isFinishing) { progress.dismiss(); refreshDb(); render(); toast(message) } }
        }.start()
    }
    private fun manageSavedCategory(target:String) {
        if(busy) return
        val bucket=permanentBuckets.getValue(target)
        val count=bucketCount(bucket)
        if(count==0) { toast("Bu kategoride kayıt yok"); return }
        AlertDialog.Builder(this).setTitle("$target • $count kanal")
            .setItems(if(target==sports || target==news || target==turkey) arrayOf("Tek kanal sil", "Tüm kayıtları sil", "Kategori bazında sil", "Çoklu kanal sil") else arrayOf("Tek kanal sil", "Tüm kayıtları sil", "Çoklu kanal sil")) { _,i ->
                when(i) { 0 -> chooseSavedChannel(target); 1 -> confirmSavedDelete(target,null); 2 -> if(target==sports || target==news || target==turkey) chooseSavedGroupDelete(target) else chooseMultiDelete(target); 3 -> chooseMultiDelete(target) }
            }.setNegativeButton("İptal",null).show()
    }
    private fun savedGroupExpression(bucket:String):String = if(bucket!="saved_tr") "grp" else "CASE lower(trim(grp)) WHEN 'general' THEN 'Ulusal' WHEN 'ulusal' THEN 'Ulusal' WHEN 'national' THEN 'Ulusal' WHEN 'local' THEN 'Yerel' WHEN 'regional' THEN 'Yerel' WHEN 'yerel' THEN 'Yerel' WHEN 'news' THEN 'Haber' WHEN 'haber' THEN 'Haber' WHEN 'sports' THEN 'Spor' WHEN 'sport' THEN 'Spor' WHEN 'spor' THEN 'Spor' WHEN 'music' THEN 'Müzik' WHEN 'müzik' THEN 'Müzik' WHEN 'kids' THEN 'Çocuk' WHEN 'children' THEN 'Çocuk' WHEN 'çocuk' THEN 'Çocuk' ELSE grp END"
    private fun chooseSavedGroupDelete(target:String) {
        if(busy || (target!=sports && target!=news && target!=turkey)) return
        val bucket=permanentBuckets.getValue(target)
        val groups=db.rawQuery("SELECT DISTINCT ${savedGroupExpression(bucket)} FROM ch WHERE bucket=?",arrayOf(bucket)).use { c -> mutableListOf<String>().apply { while(c.moveToNext()) add(c.getString(0)) } }.sortedWith(Collator.getInstance(tr))
        if(groups.isEmpty()) { toast("Kategori bulunamadı"); return }
        AlertDialog.Builder(this).setTitle("Silinecek kategori").setItems(groups.toTypedArray()) { _,i ->
            val g=groups[i]
            val count=db.rawQuery("SELECT count(*) FROM ch WHERE bucket=? AND ${savedGroupExpression(bucket)}=?",arrayOf(bucket,g)).use { it.moveToFirst(); it.getInt(0) }
            AlertDialog.Builder(this).setTitle("Silme onayı").setMessage("$target: $g grubundaki $count kanal silinsin mi? Diğer bölümler korunur.")
                .setPositiveButton("Sil") { _,_ -> deleteSaved(target,null,g) }.setNegativeButton("İptal",null).show()
        }.setNegativeButton("İptal",null).show()
    }
    private fun chooseSavedChannel(target:String) {
        if(busy) return
        val a=dbList(permanentBuckets.getValue(target))
        if(a.isEmpty()) { toast("Bu kategoride kayıt yok"); return }
        val dialog=AlertDialog.Builder(this).setTitle("$target: Silinecek kanal")
            .setNegativeButton("İptal",null).create()
        val lv=channelList(a) { i ->
            val c=a[i]; dialog.dismiss(); confirmSavedDelete(target,c)
        }
        dialog.setView(lv)
        dialog.show()
        lv.requestFocus()
    }
    private fun confirmSavedDelete(target:String,channel:Channel?) {
        if(busy) return
        val bucket=permanentBuckets.getValue(target)
        val description=if(channel==null) "${bucketCount(bucket)} kanalın tamamı" else channel.name
        AlertDialog.Builder(this).setTitle("$target: Silme onayı")
            .setMessage("$description silinsin mi? Yalnızca bu kategorideki kayıtlar silinir. IPTV Deneme ve diğer kategoriler korunur.")
            .setPositiveButton("Sil") { _,_ -> deleteSaved(target,channel) }
            .setNegativeButton("İptal",null).show()
    }
    private fun deleteSaved(target:String,channel:Channel?,groupFilter:String?=null) {
        if(busy) return
        val bucket=permanentBuckets.getValue(target)
        busy=true
        val progress=AlertDialog.Builder(this).setMessage("Kayıtlar siliniyor...").setCancelable(false).create()
        progress.show()
        Thread {
            val message=try {
                val n=if(groupFilter!=null) db.delete("ch","bucket=? AND ${savedGroupExpression(bucket)}=?",arrayOf(bucket,groupFilter))
                    else if(channel==null) db.delete("ch","bucket=?",arrayOf(bucket))
                    else db.delete("ch","bucket=? AND url=?",arrayOf(bucket,channel.url))
                "$n kanal silindi"
            } catch(e:Exception) { "Silme işlemi başarısız" }
            runOnUiThread {
                busy=false
                if(!isDestroyed && !isFinishing) { progress.dismiss(); toast(message); if(category==sports) sportGroup=null; if(category==news) newsGroup=null; if(category==favorites) favoriteGroup=null; if(category==turkey) turkeyGroup=null; if(screen==null) render() }
            }
        }.start()
    }
    // Local transfer of the selected country only; never fetch or activate a new source.
    private fun confirmTrialCountryTransfer(origin:String,code:String,expected:Int) {
        if(origin!=trial && origin!=iptvTrial) return
        if(busy || trialBusy) { toast("Liste işlemi devam ediyor"); return }
        if(category!=origin || code !in codes || expected<=0 || trialQuery.isNotBlank() ||
            code!=(if(origin==trial) trialCountry else iptvTrialCountry)) return
        val label=countryName(code)
        AlertDialog.Builder(this).setTitle("$label • Toplu ülke aktarımı")
            .setMessage("$origin: $expected kanal kaydı. Yalnızca bu ülkenin izinli, yaşa uygun ve HTTPS yayın kayıtları Dünya TV → $label klasörüne kopyalanacaktır. Var olan kanallar ve deneme listesi korunur. Bu işlem yayınların çalıştığını veya izin durumunu doğrulamaz. Listedeki tüm yayınların kullanımına yetkiniz olduğunu doğruluyor musunuz?")
            .setPositiveButton("Onayla ve aktar") { _,_ ->
                transferTrialCountry(origin,code,expected)
            }.setNegativeButton("İptal",null).show()
    }
    private fun transferTrialCountry(origin:String,code:String,expected:Int) {
        if(origin!=trial && origin!=iptvTrial) return
        if(busy || trialBusy) { toast("Liste işlemi devam ediyor"); return }
        if(category!=origin || code !in codes || expected<=0 || trialQuery.isNotBlank() ||
            code!=(if(origin==trial) trialCountry else iptvTrialCountry)) return
        busy=true
        val old=channels.toList()
        val label=countryName(code)
        val progress=importStatus("$label kayıtları aktarılıyor...")
        Thread {
            var next:List<Channel>?=null
            val message=try {
                val candidates=dbList(if(origin==trial) "world" else "iptv",countryFilter=code,includeCache=origin==trial)
                if(candidates.size!=expected) {
                    "Ülke listesi değişti. Yeniden seçip onaylayın."
                } else {
                    val result=old.toMutableList()
                    val urls=old.mapTo(HashSet<String>()) { it.url }
                    val names=old.mapTo(HashSet<Pair<String,String>>()) { it.country to it.name.lowercase(Locale.ROOT) }
                    var skipped=0; var duplicates=0
                    for(c in candidates) {
                        val key=c.country to c.name.lowercase(Locale.ROOT)
                        if(c.country!=code || !c.url.startsWith("https://")) { skipped++; continue }
                        if(c.url in urls || key in names) { duplicates++; continue }
                        result.add(c); urls.add(c.url); names.add(key)
                        if(result.size>150000) throw ListLimit()
                    }
                    val added=result.size-old.size
                    if(added>0) {
                        check(write("world_management_v1","channels",result))
                        next=result
                    }
                    "$label: $added yeni kayıt • $duplicates tekrar • $skipped uygun değil"
                }
            } catch(ex:Exception) { "Aktarım tamamlanamadı; mevcut kayıtları kontrol edin." }
            runOnUiThread {
                next?.let { channels.clear(); channels.addAll(it); saved.clear(); saved.addAll(it) }
                busy=false
                if(!isDestroyed && !isFinishing) {
                    progress.dismiss()
                    if(category==origin && screen==null && !homeVisible &&
                        code==(if(origin==trial) trialCountry else iptvTrialCountry) && trialQuery.isBlank()) {
                        if(next!=null) { country=code; select(world) } else renderRight()
                        AlertDialog.Builder(this).setTitle("Toplu aktarım sonucu").setMessage(message)
                            .setPositiveButton("Tamam",null).show()
                    } else toast(message)
                }
            }
        }.start()
    }
    private fun chooseWorldSend() {
        if(busy || trialBusy) return
        val a=dbList("world",includeCache=true)
        if(a.isEmpty()) { toast("Kanal bulunamadı"); return }
        val selected=linkedSetOf<Int>()
        val box=LinearLayout(this).apply { orientation=LinearLayout.VERTICAL }
        val count=text("0 kanal seçildi • OK ile işaretleyin"); box.addView(count)
        val lv=ListView(this).apply {
            adapter=object:BaseAdapter() {
                override fun getCount()=a.size
                override fun getItem(position:Int)=a[position]
                override fun getItemId(position:Int)=position.toLong()
                override fun getView(position:Int,convertView:View?,parent:ViewGroup?):View {
                    val v=convertView as? TextView ?: this@MainActivity.text("")
                    val c=a[position]; v.text="${if(position in selected) "☑" else "☐"} ${c.name} • ${countryName(c.country)}"; return v
                }
            }
            setOnItemClickListener { _,_,i,_ -> if(!selected.add(i)) selected.remove(i); count.text="${selected.size} kanal seçildi"; (adapter as BaseAdapter).notifyDataSetChanged() }
        }
        box.addView(lv,LinearLayout.LayoutParams(-1,dp(280)))
        val d=AlertDialog.Builder(this).setTitle("Kanal gönder").setView(box).setPositiveButton("Devam",null).setNegativeButton("İptal",null).create()
        d.show(); d.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener { if(selected.isEmpty()) toast("Önce kanal seçin") else { d.dismiss(); chooseWorldDestination(selected.sorted().map { a[it] }) } }; lv.requestFocus()
    }
    private fun chooseWorldDestination(items:List<Channel>?) {
        if(busy || trialBusy) return
        val total=items?.size ?: worldTrialCount()
        if(total==0) { toast("Deneme listesi boş"); return }
        val options=listOf(world)+permanentBuckets.keys.toList()
        AlertDialog.Builder(this).setTitle("Nereye kaydedilsin?").setItems(options.toTypedArray()) { _,i ->
            val target=options[i]
            if(target==world && items?.size==1) { val c=items.first(); if(c.url.startsWith("https://")) chooseWorldCountry(c) else toast("Dünya TV için HTTPS gerekli"); return@setItems }
            AlertDialog.Builder(this).setTitle(target).setMessage("$total kanal kaydedilsin mi? Orijinal kayıtlar korunur. Yalnızca izinli yayınları kaydedin. Dünya TV için geçerli ülke ve HTTPS gerekir.")
                .setPositiveButton("Kaydet") { _,_ -> saveWorldDestination(target,items) }.setNegativeButton("İptal",null).show()
        }.setNegativeButton("İptal",null).show()
    }
    private fun saveWorldDestination(target:String,items:List<Channel>?) {
        if(busy || trialBusy) return
        busy=true
        val old=channels.toList()
        val progress=AlertDialog.Builder(this).setMessage("Kanallar kaydediliyor...").setCancelable(false).create(); progress.show()
        Thread {
            var next:List<Channel>?=null
            val message=try {
                if(target==world) {
                    val result=old.toMutableList(); val urls=old.mapTo(HashSet<String>()) { it.url }; val names=old.mapTo(HashSet<Pair<String,String>>()) { it.country to it.name.lowercase(Locale.ROOT) }
                    for(c in items ?: dbList("world",includeCache=true)) {
                        val key=c.country to c.name.lowercase(Locale.ROOT)
                        if(c.country in codes && c.url.startsWith("https://") && c.url !in urls && key !in names) { result.add(c); urls.add(c.url); names.add(key) }
                    }
                    if(result.size>150000) throw ListLimit()
                    check(write("world_management_v1","channels",result)); next=result
                    "${result.size-old.size} yeni kanal kaydedildi"
                } else {
                    val bucket=permanentBuckets.getValue(target); val database=db
                    database.beginTransaction()
                    try {
                        val before=bucketCount(bucket)
                        if(items==null) {
                            val grp=if(target==favorites) "?" else "grp"
                            val args=if(target==favorites) arrayOf<Any>(bucket,trial) else arrayOf<Any>(bucket)
                            database.execSQL("INSERT OR IGNORE INTO ch(bucket,name,url,country,hls,grp) SELECT ?,name,url,country,hls,$grp FROM ch WHERE bucket='world' OR (bucket='cache' AND NOT EXISTS (SELECT 1 FROM ch AS w WHERE w.bucket='world' AND w.url=ch.url))",args)
                        } else items.forEach { insertDb(bucket,if(target==favorites) it.copy(group=trial) else it) }
                        val after=bucketCount(bucket); if(after>150000) throw ListLimit(); database.setTransactionSuccessful(); "${after-before} yeni kanal kaydedildi"
                    } finally { database.endTransaction() }
                }
            } catch(e:Exception) { connectionError(e) }
            runOnUiThread { busy=false; next?.let { channels.clear(); channels.addAll(it); saved.clear(); saved.addAll(it) }; if(!isDestroyed && !isFinishing) { progress.dismiss(); toast(message); if(screen==null) render() } }
        }.start()
    }
    private fun clearSelectedIptv() {
        if(busy || category!=iptv) return
        val bucket=if(isPermanentIptv()) "saved_iptv" else namedBucket()
        val fileId=if(bucket==null && source==Source.FILE) selectedFile else null
        val connectionId=if(bucket==null && source!=Source.FILE) selectedConnection else null
        if(bucket==null && fileId==null && connectionId==null) { toast("Önce liste seçin"); return }
        val label=binding.contentTitle.text.toString()
        AlertDialog.Builder(this).setTitle("Tüm kanalları sil").setMessage("$label listesindeki TÜM kanallar silinsin mi? Arama ve kategori filtresi uygulanmaz. Diğer listeler korunur.").setPositiveButton("Evet") { _,_ ->
            if(busy) return@setPositiveButton
            busy=true; val oldFiles=files.toList(); val oldConnections=connections.toList()
            val progress=AlertDialog.Builder(this).setMessage("Liste temizleniyor...").setCancelable(false).create(); progress.show()
            Thread {
                var nf:List<FileList>?=null; var nc:List<Connection>?=null
                val ok=try {
                    if(bucket!=null) db.delete("ch","bucket=?",arrayOf(bucket))
                    else if(fileId!=null) { check(oldFiles.any { it.id==fileId }); val updated=oldFiles.map { if(it.id==fileId) it.copy(channels=emptyList()) else it }; check(storeFiles(updated)); nf=updated }
                    else { check(oldConnections.any { it.id==connectionId }); val updated=oldConnections.map { if(it.id==connectionId) it.copy(channels=emptyList()) else it }; check(storeConnections(updated)); nc=updated }; true
                } catch(e:Exception) { false }
                runOnUiThread { busy=false; nf?.let { files.clear(); files.addAll(it) }; nc?.let { connections.clear(); connections.addAll(it) }; if(!isDestroyed && !isFinishing) { progress.dismiss(); trialQuery=""; group="Tüm Kanallar"; render(); toast(if(ok) "Liste temizlendi" else "Silme başarısız") } }
            }.start()
        }.setNegativeButton("Hayır",null).show()
    }
    private fun chooseDestination(channel:Channel?) {
        if(busy) { toast("İşlem devam ediyor"); return }
        val total=if(channel==null) bucketCount("iptv") else 1
        if(total==0) { toast("Deneme listesi boş"); return }
        val options=permanentBuckets.keys.toList()
        AlertDialog.Builder(this).setTitle("Nereye kaydedilsin?").setItems(options.toTypedArray()) { _,i ->
            val target=options[i]
            val description=if(channel==null) "$total deneme kanalı (arama filtresi uygulanmaz, tüm liste)" else channel.name
            AlertDialog.Builder(this).setTitle(target).setMessage("$description kaydedilsin mi? Yalnızca kullanım izniniz olan yayınları kaydedin. Toplu kayıtta yayınlar tek tek test edilmez.")
                .setPositiveButton("Kaydet") { _,_ -> savePermanent(target,if(target==favorites) channel?.copy(group=iptvTrial) else channel) }.setNegativeButton("İptal",null).show()
        }.setNegativeButton("İptal",null).show()
    }
    private fun savePermanent(target:String,channel:Channel?) {
        if(busy) { toast("İşlem devam ediyor"); return }
        busy=true
        val bucket=permanentBuckets.getValue(target)
        val progress=AlertDialog.Builder(this).setMessage("Kanallar kaydediliyor...").setCancelable(false).create(); progress.show()
        Thread {
            val message=try {
                val database=db
                database.beginTransaction()
                try {
                    val before=bucketCount(bucket)
                    if(channel==null) {
                        if(target==favorites) database.execSQL("INSERT OR IGNORE INTO ch(bucket,name,url,country,hls,grp) SELECT ?,name,url,country,hls,? FROM ch WHERE bucket=? ORDER BY $trialOrder",arrayOf<Any>(bucket,iptvTrial,"iptv"))
                        else database.execSQL("INSERT OR IGNORE INTO ch(bucket,name,url,country,hls,grp) SELECT ?,name,url,country,hls,grp FROM ch WHERE bucket=? ORDER BY $trialOrder",arrayOf<Any>(bucket,"iptv"))
                    } else { insertDb(bucket,channel) }
                    val after=bucketCount(bucket)
                    if(after>150000) throw ListLimit()
                    database.setTransactionSuccessful()
                    "${after-before} yeni kanal kaydedildi"
                } finally { database.endTransaction() }
            } catch(e:Exception) { connectionError(e) }
            runOnUiThread { busy=false; if(!isDestroyed && !isFinishing) { progress.dismiss(); toast(message); if(screen==null) render() } }
        }.start()
    }
    private fun chooseWorldCountry(c:Channel) {
        if(channels.any { it.url==c.url }) { toast("Kanal zaten kayıtlı"); return }
        val collator=Collator.getInstance(tr)
        val sorted=codes.sortedWith { a,b -> collator.compare(countryName(a),countryName(b)) }
        val options=if(c.country in codes) listOf(c.country)+sorted.filter { it!=c.country } else sorted
        AlertDialog.Builder(this).setTitle("${c.name}: Ülke seçin")
            .setItems(options.map { "${flag(it)} ${countryName(it)}" + if(it==c.country) " (Önerilen)" else "" }.toTypedArray()) { _,i ->
                val chosen=c.copy(country=options[i])
                if(channels.any { same(it,chosen) }) toast("Kanal zaten kayıtlı")
                else askChannelName(chosen) { renamed -> AlertDialog.Builder(this).setTitle("Dünya TV'ye ekle")
                    .setMessage("${renamed.name} → ${countryName(renamed.country)}. Yayının çalıştığını ve kullanımına izin verildiğini doğruluyor musunuz?")
                    .setPositiveButton("Kaydet") { _,_ ->
                        if(channels.any { same(it,chosen) }) toast("Kanal zaten kayıtlı")
                        else if(storeWorld(channels+renamed)) { toast("Kanal kaydedildi") }
                        else toast("Kayıt başarısız")
                    }.setNegativeButton("İptal",null).show() }
            }.setNegativeButton("İptal",null).show()
    }
    private val worldPrefs get() = getSharedPreferences("world_management_v1",MODE_PRIVATE)
    private fun loadWorldManagement() {
        if(worldPrefs.contains("channels")) {
            val a=read("world_management_v1","channels","")
            channels.clear(); channels.addAll(a); saved.clear(); saved.addAll(a)
        }
    }
    private fun storeWorld(items:List<Channel>):Boolean {
        if(!write("world_management_v1","channels",items)) return false
        channels.clear(); channels.addAll(items); saved.clear(); saved.addAll(items); return true
    }
    private fun cacheBlocked(c:Channel):Boolean = worldPrefs.getBoolean("cache_all",false) || c.url in (worldPrefs.getStringSet("cache_urls",emptySet()) ?: emptySet()) || c.country in (worldPrefs.getStringSet("cache_countries",emptySet()) ?: emptySet())
    private fun manageWorld(isTrial:Boolean) {
        if(busy || (isTrial && trialBusy)) { toast("Liste işlemi devam ediyor"); return }
        val title=if(isTrial) trial else world
        AlertDialog.Builder(this).setTitle("$title: Kanal Yönetimi")
            .setItems(arrayOf("Tek kanal sil","Ülke bazında sil","Tüm kanalları sil","Yayın adresini değiştir","Yeni kanal ekle","Kanal adını değiştir","Çoklu kanal sil")) { _,i ->
                when(i) {
                    0,3 -> pickManagedCountry(isTrial) { c -> pickManagedChannel(isTrial,c,i==3) }
                    1 -> pickManagedCountry(isTrial) { c -> confirmWorldDelete(isTrial,c,null) }
                    2 -> confirmWorldDelete(isTrial,null,null)
                    4 -> if(isTrial) m3uTrial(true) else permanentWorldUrl()
                    5 -> pickManagedCountry(isTrial) { c -> pickManagedChannel(isTrial,c,false,true) }
                    6 -> chooseMultiDelete(title)
                }
            }.setNegativeButton("İptal",null).show()
    }
    private fun pickManagedCountry(isTrial:Boolean,action:(String)->Unit) {
        val collator=Collator.getInstance(tr)
        val options=(if(isTrial) dbCountries() else channels.map { it.country }.distinct()).sortedWith { a,b -> collator.compare(countryName(a),countryName(b)) }
        if(options.isEmpty()) { toast("Kanal bulunamadı"); return }
        AlertDialog.Builder(this).setTitle("Ülke seçin").setItems(options.map { "${flag(it)} ${countryName(it)}" }.toTypedArray()) { _,i -> action(options[i]) }.setNegativeButton("İptal",null).show()
    }
    private fun pickManagedChannel(isTrial:Boolean,countryCode:String,edit:Boolean,rename:Boolean=false) {
        val a=if(isTrial) dbList("world",countryFilter=countryCode,includeCache=true) else channels.filter { it.country==countryCode }
        if(a.isEmpty()) { toast("Kanal bulunamadı"); return }
        val dialog=AlertDialog.Builder(this).setTitle("Kanal seçin").setNegativeButton("İptal",null).create()
        val lv=channelList(a) { i -> val c=a[i]; dialog.dismiss(); if(rename) renameChannel(c,if(isTrial) trial else world) else if(edit) editWorldUrl(isTrial,c) else confirmWorldDelete(isTrial,null,c) }
        dialog.setView(lv); dialog.show(); lv.requestFocus()
    }
    private fun confirmWorldDelete(isTrial:Boolean,countryCode:String?,channel:Channel?) {
        val desc=channel?.name ?: countryCode?.let { countryName(it)+" kanalları" } ?: "Tüm kanallar"
        AlertDialog.Builder(this).setTitle("Silme onayı").setMessage("$desc silinsin mi? Yalnızca seçilen Dünya TV bölümü etkilenir.")
            .setPositiveButton("Sil") { _,_ -> changeWorld(isTrial,countryCode,channel,null) }.setNegativeButton("İptal",null).show()
    }
    private fun askChannelName(c:Channel, action:(Channel)->Unit) {
        val e=input("Yeni isim"); e.setText(c.name)
        AlertDialog.Builder(this).setTitle("İsim değiştir").setView(e)
            .setPositiveButton("Devam") { _,_ ->
                val name=e.text.toString().trim()
                if(name.isBlank()) toast("İsim boş olamaz") else action(c.copy(name=name))
            }.setNegativeButton("İptal",null).show()
    }
    private fun chooseRename() {
        if(busy || trialBusy) return
        val target=category
        val a=active()
        if(a.isEmpty()) { toast("Kayıt bulunamadı"); return }
        val d=AlertDialog.Builder(this).setTitle("İsmi değiştirilecek kayıt").setNegativeButton("İptal",null).create()
        d.setView(channelList(a) { i -> val c=a[i]; d.dismiss(); renameChannel(c,target) }); d.show()
    }
    private fun renameChannel(c:Channel,target:String) {
        askChannelName(c) { updated ->
            if(!busy && !trialBusy && updated.name!=c.name) {
                val ok=try {
                    when {
                        target==world -> storeWorld(channels.map { if(it.url==c.url) it.copy(name=updated.name) else it })
                        target==iptv && namedBucket()==null && !isPermanentIptv() -> {
                            if(source==Source.FILE) {
                                val next=files.map { f -> if(f.id==selectedFile) f.copy(channels=f.channels.map { if(it.url==c.url) it.copy(name=updated.name) else it }) else f }
                                if(storeFiles(next)) { files.clear(); files.addAll(next); true } else false
                            } else {
                                val next=connections.map { f -> if(f.id==selectedConnection) f.copy(channels=f.channels.map { if(it.url==c.url) it.copy(name=updated.name) else it }) else f }
                                if(storeConnections(next)) { connections.clear(); connections.addAll(next); true } else false
                            }
                        }
                        else -> {
                            val bucket=when(target) { trial->"world"; iptvTrial->"iptv"; iptv->namedBucket() ?: "saved_iptv"; else->permanentBuckets.getValue(target) }
                            val v=android.content.ContentValues().apply { put("name",updated.name) }
                            if(target==trial) db.update("ch",v,"bucket IN ('world','cache') AND url=?",arrayOf(c.url))>0
                            else db.update("ch",v,"bucket=? AND url=?",arrayOf(bucket,c.url))>0
                        }
                    }
                } catch(ex:Exception) { false }
                toast(if(ok) "İsim güncellendi" else "İsim güncellenemedi")
                if(ok) { trialQuery=""; refreshDb(); render() }
            }
        }
    }
    private fun editWorldUrl(isTrial:Boolean,c:Channel) {
        val e=input("Yeni yayın adresi"); e.setText(c.url)
        AlertDialog.Builder(this).setTitle(c.name).setView(e).setPositiveButton("Güncelle") { _,_ ->
            val u=e.text.toString().trim()
            val valid=try { val parsed=URL(u); parsed.host.isNotBlank() && (parsed.protocol=="https" || (isTrial && parsed.protocol=="http")) } catch(ex:Exception) { false }
            if(!valid) toast("Geçerli yayın adresi girin")
            else if(u!=c.url) AlertDialog.Builder(this).setMessage("Yayın adresi değiştirilsin mi? Yeni adres otomatik test edilmez. Yalnızca izinli yayın kullanın.").setPositiveButton("Onayla") { _,_ -> changeWorld(isTrial,null,c,c.copy(url=u,hls=u.substringBefore('?').endsWith(".m3u8",true))) }.setNegativeButton("İptal",null).show()
        }.setNegativeButton("İptal",null).show()
    }
    private fun changeWorld(isTrial:Boolean,countryCode:String?,channel:Channel?,updated:Channel?) {
        if(busy || (isTrial && trialBusy)) { toast("İşlem devam ediyor"); return }
        closeVideo()
        right?.removeAllViews()
        if(!isTrial) {
            if(updated!=null && channels.any { it.url==updated.url }) { toast("Adres zaten kayıtlı"); render(); return }
            val next=channels.filterNot { if(channel!=null) it.url==channel.url else countryCode==null || it.country==countryCode }.toMutableList()
            if(updated!=null) next.add(updated)
            toast(if(storeWorld(next)) "İşlem başarılı" else "Kayıt başarısız"); render(); return
        }
        busy=true
        val progress=AlertDialog.Builder(this).setMessage("İşlem yapılıyor...").setCancelable(false).create(); progress.show()
        Thread {
            val message=try {
                db.beginTransaction()
                try {
                    if(updated!=null && db.rawQuery("SELECT 1 FROM ch WHERE bucket IN ('world','cache') AND url=?",arrayOf(updated.url)).use { it.moveToFirst() }) error("Adres zaten kayıtlı")
                    val where=when { channel!=null -> "bucket IN ('world','cache') AND url=?"; countryCode!=null -> "bucket IN ('world','cache') AND country=?"; else -> "bucket IN ('world','cache')" }
                    val args=when { channel!=null -> arrayOf(channel.url); countryCode!=null -> arrayOf(countryCode); else -> emptyArray<String>() }
                    db.delete("ch",where,args)
                    if(updated!=null) { if(bucketCount("world")>=150000 || !insertDb("world",updated)) error("Kayıt sınırı") }
                    val editor=worldPrefs.edit()
                    if(channel!=null) editor.putStringSet("cache_urls",(worldPrefs.getStringSet("cache_urls",emptySet()) ?: emptySet())+channel.url)
                    else if(countryCode!=null) editor.putStringSet("cache_countries",(worldPrefs.getStringSet("cache_countries",emptySet()) ?: emptySet())+countryCode)
                    else editor.putBoolean("cache_all",true)
                    if(!editor.commit()) error("Ayar kaydedilemedi")
                    db.setTransactionSuccessful()
                } finally { db.endTransaction() }
                "İşlem başarılı"
            } catch(e:Exception) { "İşlem başarısız" }
            runOnUiThread { busy=false; if(!isDestroyed && !isFinishing) { progress.dismiss(); refreshDb(); render(); toast(message) } }
        }.start()
    }
    private class ListLimit: java.io.IOException()
    private fun parse(reader:java.io.BufferedReader,base:String?=null,requireHeader:Boolean=false):List<Channel> {
        val result=ArrayList<Channel>(); val seen=HashSet<String>()
        var name=""; var g="Genel"; var first=true; var total=0L
        val gr=Regex("group-title=\"([^\"]*)\"",RegexOption.IGNORE_CASE)
        val root=base?.let { URL(it) }
        while(true) {
            val raw=reader.readLine() ?: break
            total+=raw.length.toLong()+1
            if(total>64L*1024*1024) throw ListLimit()
            val line=raw.trim().removePrefix("\uFEFF").trim()
            if(line.isEmpty()) continue
            if(first) { first=false; if(requireHeader && !line.startsWith("#EXTM3U",true)) return emptyList() }
            if(line.startsWith("#EXT-X-TARGETDURATION") || line.startsWith("#EXT-X-STREAM-INF")) return if(base!=null) listOf(Channel("HLS Yayını",base,"IPTV",true)) else emptyList()
            if(line.startsWith("#EXTINF:")) {
                name=line.substringAfterLast(',').trim(); g=gr.find(line)?.groupValues?.get(1)?.ifBlank { "Genel" } ?: "Genel"
            } else if(!line.startsWith("#")) {
                val u=try { if(root!=null) URL(root,line).toString() else line } catch(e:Exception) { line }
                if((u.startsWith("https://") || u.startsWith("http://")) && seen.add(u)) {
                    if(result.size>=50000) throw ListLimit()
                    result.add(Channel(name.ifBlank { "Kanal ${result.size+1}" },u,"IPTV",u.substringBefore('?').endsWith(".m3u8",true),g))
                }
                name=""; g="Genel"
            }
        }
        return result
    }
    private fun mergeChannels(previous:List<Channel>,items:List<Channel>,countryCode:String?=null):List<Channel> {
        val result=ArrayList<Channel>(); val seen=HashSet<String>()
        for(c in previous) if(seen.add(c.url)) result.add(c)
        for(c in items) if(seen.add(c.url)) {
            if(result.size>=50000) throw ListLimit()
            result.add(if(countryCode!=null && c.country!=countryCode) c.copy(country=countryCode) else c)
        }
        return result
    }
    private fun loadConnections() {
        val prefs=getSharedPreferences("iptv_saved",MODE_PRIVATE)
        try {
            val raw=prefs.getString("connections_v1",null)
            if(raw==null) {
                listOf(Source.URL,Source.XTREAM).forEach { kind ->
                    val old=lists.getValue(kind)
                    if(old.isNotEmpty()) connections.add(Connection("old-${kind.name}","Mevcut ${kind.title}",kind,old.toList()))
                }
            } else {
                val arr=JSONArray(raw)
                for(i in 0 until arr.length()) {
                    val o=arr.getJSONObject(i); val entries=o.getJSONArray("channels")
                    val items=mutableListOf<Channel>()
                    for(j in 0 until entries.length()) {
                        val c=entries.getJSONObject(j)
                        items.add(Channel(c.getString("name"),c.getString("url"),"IPTV",c.optBoolean("hls",false),c.optString("group","Genel")))
                    }
                    connections.add(Connection(o.getString("id"),o.getString("name"),Source.valueOf(o.getString("source")),items))
                }
            }
            selectedConnection=connections.firstOrNull()?.id
        } catch(e:Exception) { connectionsReadable=false; toast("Bağlantı kayıtları okunamadı; kayıtlar korunuyor") }
    }
    private fun storeConnections(items:List<Connection>):Boolean {
        if(!connectionsReadable) return false
        val arr=JSONArray()
        items.forEach { c ->
            val entries=JSONArray()
            c.channels.forEach { ch -> entries.put(JSONObject().put("name",ch.name).put("url",ch.url).put("hls",ch.hls).put("group",ch.group)) }
            arr.put(JSONObject().put("id",c.id).put("name",c.name).put("source",c.source.name).put("channels",entries))
        }
        return getSharedPreferences("iptv_saved",MODE_PRIVATE).edit().putString("connections_v1",arr.toString()).commit()
    }
    private fun persistConnections(items:List<Connection>) {
        if(busy) { toast("Liste yükleniyor"); return }; busy=true
        Thread {
            val ok=try { storeConnections(items) } catch(e:Exception) { false }
            runOnUiThread { busy=false; if(!isDestroyed && !isFinishing) {
                if(ok) { connections.clear(); connections.addAll(items); if(connections.none { it.id==selectedConnection }) selectedConnection=null; if(screen==null) render(); toast("Listeler kaydedildi") }
                else toast("Kayıt başarısız; eski listeler korundu")
            } }
        }.start()
    }
    private fun readLimited(reader:java.io.Reader):String {
        val result=StringBuilder(); val buffer=CharArray(8192)
        while(true) {
            val n=reader.read(buffer); if(n<0) break
            if(result.length+n>12*1024*1024) throw java.io.IOException("Liste boyutu sınırı")
            result.append(buffer,0,n)
        }
        return result.toString()
    }
    private class HttpFailure(val status:Int):java.io.IOException()
    private fun fetch(u:String):Pair<String,String> {
        return try { fetchOnce(u) } catch(e:java.net.SocketTimeoutException) { fetchOnce(u) }
    }
    private fun openPlaylistConnection(address:String):java.net.HttpURLConnection {
        var target=URL(address)
        repeat(8) {
            if(target.protocol !in listOf("http","https")) throw java.io.IOException("Unsupported protocol")
            val c=target.openConnection() as java.net.HttpURLConnection
            try {
                c.connectTimeout=60000; c.readTimeout=180000
                c.instanceFollowRedirects=false
                c.setRequestProperty("User-Agent","DilekciWorldTV/1.0")
                val status=c.responseCode
                if(status in 200..299) return c
                if(status !in listOf(301,302,303,307,308)) throw HttpFailure(status)
                val location=c.getHeaderField("Location") ?: throw HttpFailure(status)
                val next=URL(target,location)
                if(target.protocol=="https" && next.protocol!="https") throw java.io.IOException("HTTPS downgrade blocked")
                target=next
            } catch(e:Exception) { c.disconnect(); throw e }
            c.disconnect()
        }
        throw java.io.IOException("Too many redirects")
    }
    private fun fetchOnce(u:String):Pair<String,String> {
        val c=openPlaylistConnection(u)
        try {
            val body=c.inputStream.bufferedReader(Charsets.UTF_8).use { readLimited(it) }
            return body to c.url.toString()
        } finally { c.disconnect() }
    }
    private fun fetchPlaylist(u:String):List<Channel> {
        val c=openPlaylistConnection(u)
        try {
            return c.inputStream.bufferedReader(Charsets.UTF_8).use { parse(it,c.url.toString(),true) }
        } finally { c.disconnect() }
    }
    private class PlaylistTimeout(val phase:String, cause:java.net.SocketTimeoutException):java.io.IOException(phase,cause)
    private val playlistClient by lazy {
        okhttp3.OkHttpClient.Builder()
            .connectTimeout(60, java.util.concurrent.TimeUnit.SECONDS)
            .readTimeout(180, java.util.concurrent.TimeUnit.SECONDS)
            .followRedirects(true)
            .followSslRedirects(true)
            .addNetworkInterceptor { chain ->
                val response = chain.proceed(chain.request())
                if (response.code in listOf(301,302,303,307,308)) {
                    val next = response.header("Location")?.let { response.request.url.resolve(it) }
                    if (response.request.url.isHttps && next != null && !next.isHttps) {
                        response.close()
                        throw java.io.IOException("HTTPS downgrade blocked")
                    }
                }
                response
            }
            .retryOnConnectionFailure(true)
            .build()
    }
    private fun importRemotePlaylist(u:String,bucket:String,manualCountry:String?=null):Int {
        val request = okhttp3.Request.Builder().url(u)
            .header("User-Agent", "DilekciWorldTV/1.0").get().build()
        val response = try { playlistClient.newCall(request).execute() }
        catch(e:java.net.SocketTimeoutException) {
            throw PlaylistTimeout("OkHttp sunucu bağlantısı veya yanıtı",e)
        }
        response.use { r ->
            if(!r.isSuccessful) throw HttpFailure(r.code)
            val body = r.body ?: throw java.io.IOException("Boş sunucu yanıtı")
            try {
                return body.byteStream().bufferedReader(Charsets.UTF_8).use {
                    importDb(bucket,it,r.request.url.toString(),manualCountry)
                }
            } catch(e:java.net.SocketTimeoutException) {
                throw PlaylistTimeout("OkHttp liste verisi okunurken",e)
            }
        }
    }
    private fun connectionError(e:Exception):String = when(e) {
        is PlaylistTimeout -> "${e.phase}: zaman aşımı (2 deneme)"
        is ListLimit -> "Liste güvenli boyut sınırını aşıyor; eski kayıtlar korundu"
        is HttpFailure -> "Sunucu yanıtı: HTTP ${e.status}"
        is java.net.UnknownHostException -> "Sunucu adresi bulunamadı (DNS)"
        is java.net.SocketTimeoutException -> "Bağlantı zaman aşımına uğradı"
        is javax.net.ssl.SSLException -> "HTTPS güvenlik bağlantısı başarısız"
        is java.net.ConnectException -> "Sunucuya bağlantı kurulamadı"
        is java.net.MalformedURLException -> "Sunucu adresi geçersiz"
        else -> "Liste okunamadı (${e.javaClass.simpleName})"
    }
    // Import status must not capture DPAD focus or dim the TV interface.
    private fun importStatus(message:String):AlertDialog {
        val d=AlertDialog.Builder(this).setMessage(message).setCancelable(false).create()
        d.window?.addFlags(android.view.WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or android.view.WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE)
        d.window?.clearFlags(android.view.WindowManager.LayoutParams.FLAG_DIM_BEHIND)
        d.show()
        d.window?.clearFlags(android.view.WindowManager.LayoutParams.FLAG_DIM_BEHIND)
        d.window?.setGravity(android.view.Gravity.BOTTOM)
        return d
    }
    private fun input(h:String)=EditText(this).apply { hint=h; setSingleLine(true); textSize=18f }
    private fun importTrialUrl(u:String,isWorld:Boolean,manualCountry:String?=null) {
        val bucket=if(isWorld) "world" else "iptv"
        if(!u.startsWith("https://") && !u.startsWith("http://")) { toast("Geçerli URL girin"); return }
        if(busy) { toast("Liste yükleniyor"); return }; busy=true
        val progress=importStatus("Lütfen bekleyin...")
        Thread {
            val message=try {
                val n=try { importRemotePlaylist(u,bucket,manualCountry) } catch(e:PlaylistTimeout) {
                    runOnUiThread { if(!isDestroyed && !isFinishing) progress.setMessage("Zaman aşımı: ikinci deneme yapılıyor...") }
                    importRemotePlaylist(u,bucket,manualCountry)
                }
                "$n yeni kanal eklendi"
            } catch(e:Exception) { connectionError(e) }
            runOnUiThread { busy=false; if(!isDestroyed && !isFinishing) { progress.dismiss(); refreshDb(); select(if(isWorld) trial else iptvTrial); toast(message) } }
        }.start()
    }
    private val worldImportBucket = "world_import_staging"
    private fun mergePermanentWorld(load:(String)->Int):Pair<List<Channel>,Int> {
        val old=channels.toList()
        db.delete("ch","bucket=?",arrayOf(worldImportBucket))
        try {
            load(worldImportBucket)
            val result=old.toMutableList()
            val urls=old.mapTo(HashSet<String>()) { it.url }
            val names=old.mapTo(HashSet<Pair<String,String>>()) { it.country to it.name.lowercase(Locale.ROOT) }
            for(c in dbList(worldImportBucket)) {
                val key=c.country to c.name.lowercase(Locale.ROOT)
                if(c.url !in urls && key !in names) {
                    result.add(c); urls.add(c.url); names.add(key)
                    if(result.size>150000) throw ListLimit()
                }
            }
            check(write("world_management_v1","channels",result))
            return result to (result.size-old.size)
        } finally { db.delete("ch","bucket=?",arrayOf(worldImportBucket)) }
    }
    private fun applyPermanentWorld(result:Pair<List<Channel>,Int>) {
        channels.clear(); channels.addAll(result.first)
        saved.clear(); saved.addAll(result.first)
        select(world)
    }
    private fun permanentWorldUrl() {
        val e=input("İzinli M3U veya M3U8 URL")
        AlertDialog.Builder(this).setTitle("Dünya TV listesi yükle").setView(e).setPositiveButton("Yükle") { _,_ ->
            val u=e.text.toString().trim()
            if(busy || trialBusy || !(u.startsWith("https://") || u.startsWith("http://"))) { toast("Geçerli URL girin veya işlemin bitmesini bekleyin"); return@setPositiveButton }
            busy=true
            val progress=importStatus("Dünya TV listesi yükleniyor...")
            Thread {
                var result:Pair<List<Channel>,Int>?=null
                val message=try { val next=mergePermanentWorld { bucket -> importRemotePlaylist(u,bucket) }; result=next; "${next.second} yeni kanal eklendi" } catch(ex:Exception) { connectionError(ex) }
                runOnUiThread { busy=false; if(!isDestroyed && !isFinishing) { progress.dismiss(); result?.let { applyPermanentWorld(it) }; toast(message) } }
            }.start()
        }.setNegativeButton("İptal",null).show()
    }
    private fun m3uTrial(isWorld:Boolean=false) {
        val e=input("M3U veya M3U8 URL")
        AlertDialog.Builder(this).setTitle("M3U URL ile Deneme").setView(e).setPositiveButton("Bağlan") { _,_ -> if(isWorld) { importTrialUrl(e.text.toString().trim(),true) } else importTrialUrl(e.text.toString().trim(),false) }.setNegativeButton("İptal",null).show()
    }
    private var pendingWorldCountry:String?=null
    private fun chooseImportCountry(action:(String?)->Unit) {
        val collator=Collator.getInstance(tr)
        val options=codes.sortedWith { a,b -> collator.compare(countryName(a),countryName(b)) }
        AlertDialog.Builder(this).setTitle("Ülke belirleme yöntemi")
            .setItems(arrayOf("Otomatik ülke tanıma","Elle ülke seçme")) { _,i ->
                if(i==0) action(null) else AlertDialog.Builder(this).setTitle("Ülke seçin")
                    .setItems(options.map { "${flag(it)} ${countryName(it)}" }.toTypedArray()) { _,j -> action(options[j]) }
                    .setNegativeButton("İptal",null).show()
            }.setNegativeButton("İptal",null).show()
    }
    private fun pickFile(request:Int=501) { try { startActivityForResult(Intent(Intent.ACTION_OPEN_DOCUMENT).apply { addCategory(Intent.CATEGORY_OPENABLE); type="*/*" },request) } catch(e:Exception) { toast("Dosya seçici bulunamadı") } }
    override fun onActivityResult(requestCode:Int,resultCode:Int,data:Intent?) {
        super.onActivityResult(requestCode,resultCode,data); if(requestCode==jsonInboxPick) { jsonInboxResult(resultCode,data); return }; if(requestCode==534) { publisherDirectoryResult(resultCode,data); return }; if(requestCode==533) { manualScannerFileResult(resultCode,data); return }; if(requestCode==532) { automaticFolderResult(resultCode,data); return }; if(requestCode==530 || requestCode==531) { portableDocumentResult(requestCode,resultCode,data); return }; if(requestCode==520) { if(aiEnabled) aiExportResult(resultCode,data); return }; if(requestCode==521) { if(aiEnabled) aiScannerInventoryResult(resultCode,data); return }; if(requestCode==522) { if(aiEnabled) reviewInventoryResult(resultCode,data); return }; if(requestCode==523) { if(aiEnabled) sharedReviewSummaryResult(resultCode,data); return }; if(requestCode==524) { if(aiEnabled) scannerDirectSummaryResult(resultCode,data); return }; if(requestCode !in 501..512) return; if(resultCode!=RESULT_OK) { replacement=null; return }; val uri=data?.data ?: return; if(busy || trialBusy) { toast("Liste yükleniyor"); return }; busy=true
        val manualCountry=if(requestCode==502) pendingWorldCountry else null; pendingWorldCountry=null
        val progress=importStatus("M3U dosyası yükleniyor...")
        Thread { try { val filename=contentResolver.query(uri,arrayOf(android.provider.OpenableColumns.DISPLAY_NAME),null,null,null)?.use { c -> if(c.moveToFirst()) c.getString(0) else null } ?: "M3U dosyası"
            if(requestCode==512) {
                val next=mergePermanentWorld { bucket -> contentResolver.openInputStream(uri)?.bufferedReader(Charsets.UTF_8)?.use { importDb(bucket,it,null) } ?: error("Dosya okunamadı") }
                runOnUiThread { busy=false; if(!isDestroyed && !isFinishing) { progress.dismiss(); applyPermanentWorld(next); toast("${next.second} yeni kanal: $filename") } }
            } else if(requestCode==510) {
                runOnUiThread { busy=false; if(!isDestroyed && !isFinishing) { progress.dismiss(); askNamedTitle(filename) { title -> importNamed(title,null,uri) } } }
            } else if(requestCode==501) {
                val a=contentResolver.openInputStream(uri)?.bufferedReader(Charsets.UTF_8)?.use { parse(it) } ?: error("Dosya okunamadı")
                runOnUiThread { busy=false; if(!isDestroyed && !isFinishing) { progress.dismiss(); saveFile(filename,a) } }
            } else {
                val key=when(requestCode) { 502->"world"; 504->"saved_movies"; 505->"saved_series"; 506->"saved_docs"; 507->"saved_sports"; 508->"saved_news"; 509->"saved_tr"; 511->"saved_favorites"; else->"iptv" }
                val n=contentResolver.openInputStream(uri)?.bufferedReader(Charsets.UTF_8)?.use { importDb(key,it,null,manualCountry) } ?: error("Dosya okunamadı")
                runOnUiThread { busy=false; if(!isDestroyed && !isFinishing) { progress.dismiss(); refreshDb(); select(when(requestCode) { 502->trial; 504->cinema; 505->series; 506->docs; 507->sports; 508->news; 509->turkey; 511->favorites; else->iptvTrial }); toast("$n yeni kanal: $filename") } }
            } } catch(e:Exception) { runOnUiThread { busy=false; if(!isDestroyed && !isFinishing) { progress.dismiss(); toast(connectionError(e)) } } } }.start()
    }
    private fun loadFiles() {
        val prefs=getSharedPreferences("iptv_saved",MODE_PRIVATE)
        try {
            val a=JSONArray(prefs.getString("named_files_v1","[]") ?: "[]")
            val loaded=mutableListOf<FileList>()
            for(i in 0 until a.length()) {
                val o=a.getJSONObject(i); val entries=o.getJSONArray("channels")
                val items=mutableListOf<Channel>()
                for(j in 0 until entries.length()) {
                    val c=entries.getJSONObject(j)
                    items.add(Channel(c.getString("name"),c.getString("url"),"IPTV",c.optBoolean("hls",false),c.optString("group","Genel")))
                }
                loaded.add(FileList(o.getString("id"),o.getString("name"),items))
            }
            files.addAll(loaded)
            val old=lists.getValue(Source.FILE)
            if(!prefs.getBoolean("named_files_migrated",false) && old.isNotEmpty()) {
                val migrated=files+FileList("legacy-file","Eski M3U dosya kayıtları",old.toList())
                if(storeFiles(migrated)) { files.clear(); files.addAll(migrated) }
                else { files.add(migrated.last()); filesReadable=false; toast("Eski dosya kayıtları korunuyor; kayıt yapılamadı") }
            }
        } catch(e:Exception) { filesReadable=false; toast("Dosya kayıtları okunamadı; eski kayıtlar silinmedi") }
    }
    private fun storeFiles(items:List<FileList>):Boolean {
        if(!filesReadable) return false
        val a=JSONArray()
        items.forEach { f ->
            val entries=JSONArray()
            f.channels.forEach { c -> entries.put(JSONObject().put("name",c.name).put("url",c.url).put("hls",c.hls).put("group",c.group)) }
            a.put(JSONObject().put("id",f.id).put("name",f.name).put("channels",entries))
        }
        return getSharedPreferences("iptv_saved",MODE_PRIVATE).edit().putString("named_files_v1",a.toString()).putBoolean("named_files_migrated",true).commit()
    }
    private fun saveFile(name:String,items:List<Channel>) {
        val id=replacement; replacement=null
        if(items.isEmpty()) { toast("Dosyada desteklenen kanal bulunamadı"); return }
        val f=FileList(id ?: java.util.UUID.randomUUID().toString(),name,items)
        persistFiles(files.filter { it.id!=f.id }+f)
    }
    private var cacheSyncing=false
    private fun loadTrials() {
        if(trialBusy) return; trialBusy=true; binding.contentDescription.text="Liste güncelleniyor..."
        Thread { try {
            val body=fetch("https://iptv-org.github.io/iptv/index.country.m3u").first; val result=mutableListOf<Channel>(); var name=""; var code:String?=null
            val aliases=mapOf("United States" to "US","United Kingdom" to "GB","South Korea" to "KR","Turkey" to "TR","Türkiye" to "TR","Czech Republic" to "CZ")
            val countryLookup=mutableMapOf<String,String>()
            codes.forEach { c -> listOf(c,Locale("",c).getDisplayCountry(Locale.ENGLISH),countryName(c)).forEach { countryLookup[it.lowercase(Locale.ROOT)]=c } }
            aliases.forEach { (n,c) -> countryLookup[n.lowercase(Locale.ROOT)]=c }
            val gr=Regex("group-title=\"([^\"]*)\""); val nr=Regex("tvg-name=\"([^\"]*)\"")
            body.lineSequence().forEach { raw -> val line=raw.trim(); if(line.startsWith("#EXTINF:")) { val g=gr.find(line)?.groupValues?.get(1) ?: ""; code=g.split(';').mapNotNull { part -> val n=part.trim(); countryLookup[n.lowercase(Locale.ROOT)] }.firstOrNull(); name=(nr.find(line)?.groupValues?.get(1)?.takeIf { it.isNotBlank() } ?: line.substringAfterLast(',')).replace(Regex("""\s*\(\d+p\)\s*""")," ").replace(Regex("""\s+""")," ").trim() } else if(line.startsWith("http://") || line.startsWith("https://")) { val c=code; if(c!=null && line.startsWith("https://") && allowed[c]?.split('|')?.any { it.equals(name,true) }==true) result.add(Channel(name,line,c)); code=null; name="" } }
            val fresh=result.distinctBy { it.country+"|"+it.url }
            if(fresh.isNotEmpty()) write("world_trial_cache","channels",fresh)
            runOnUiThread {
                if(isDestroyed || isFinishing) { trialBusy=false; return@runOnUiThread }
                if(fresh.isEmpty()) { trialBusy=false; if(category==trial && screen==null) render(); return@runOnUiThread }
                if(screen!=null) {
                    trials.clear(); trials.addAll(fresh); trialRefreshed=true; trialBusy=false
                    return@runOnUiThread
                }
                cacheSyncing=true
                Thread {
                    var changed=true
                    val ok=runCatching { changed=!cacheMatches(fresh); if(changed) syncCache(fresh) }.isSuccess
                    val counts=if(ok && !changed) runCatching { worldTrialCount() to dbCountries().size }.getOrNull() else null
                    runOnUiThread {
                        cacheSyncing=false; trialBusy=false
                        if(!isDestroyed && !isFinishing) {
                            if(ok) { trials.clear(); trials.addAll(fresh); trialRefreshed=true }
                            if(category==trial && screen==null) {
                                if(ok && !changed && counts!=null) binding.contentDescription.text="${counts.first} kanal • ${counts.second} ülke • Kaydetmek için OK uzun basın"
                                else render()
                                if(!ok) toast("Liste güncellenemedi")
                            }
                        }
                    }
                }.start()
            }
        } catch(e:Exception) { runOnUiThread { trialBusy=false; if(!isDestroyed && !isFinishing && category==trial) binding.contentDescription.text="Liste yüklenemedi. Tekrar seçin." } } }.start()
    }
    private fun saveMoviePosition() {
        if(!playbackVod()) return
        val p=player ?: return
        val c=playing.getOrNull(current) ?: return
        if(!p.isCurrentMediaItemSeekable || p.duration<=0) return
        val pos=if(p.playbackState==Player.STATE_ENDED || p.duration-p.currentPosition<5000) 0L else p.currentPosition
        moviePrefs.edit().putLong(c.url,pos).apply()
    }
    private val idleHandler=android.os.Handler(android.os.Looper.getMainLooper())
    private var saver:View?=null
    private var startup:View?=null
    private val startupEnd=Runnable { dismissStartup() }
    private fun showStartup() {
        val v=View(this).apply { background=GlobeArt(true); isClickable=true; isFocusableInTouchMode=true; setOnClickListener { dismissStartup() } }
        startup=v; addContentView(v,FrameLayout.LayoutParams(-1,-1)); v.requestFocus()
        idleHandler.postDelayed(startupEnd,25000L)
    }
    private fun dismissStartup() {
        idleHandler.removeCallbacks(startupEnd)
        val v=startup ?: return
        startup=null; v.background=null; (v.parent as? ViewGroup)?.removeView(v)
        if(homeVisible) { homeGrid?.requestFocus() ?: right?.requestFocus() } else binding.sectionContainer.getChildAt(1)?.requestFocus(); scheduleSaver()
    }
    private var resumed=false
    private var wakeKey=-1
    private val idleTask=Runnable {
        if(resumed && hasWindowFocus() && screen==null && !busy && !trialBusy && saver==null && startup==null) {
            val v=View(this).apply { background=GlobeArt(true); isClickable=true; setOnClickListener { dismissSaver(); scheduleSaver() } }
            saver=v; addContentView(v,FrameLayout.LayoutParams(-1,-1))
        } else if(resumed) scheduleSaver()
    }
    private fun scheduleSaver() { idleHandler.removeCallbacks(idleTask); if(resumed) idleHandler.postDelayed(idleTask,300000L) }
    private fun dismissSaver() { saver?.let { it.background=null; (it.parent as? ViewGroup)?.removeView(it) }; saver=null }
    override fun onResume() { super.onResume(); resumed=true; scheduleDiagnosis(); scheduleSaver(); automaticSchedule() }
    override fun onWindowFocusChanged(hasFocus:Boolean) { super.onWindowFocusChanged(hasFocus); if(hasFocus) scheduleSaver() else { idleHandler.removeCallbacks(idleTask); dismissSaver() } }
    override fun onUserInteraction() { super.onUserInteraction(); scheduleSaver() }
    override fun onPause() { resumed=false; pauseDiagnosis(); automaticHandler.removeCallbacks(automaticTick); officialLiveDialog?.dismiss(); dismissStartup(); idleHandler.removeCallbacks(idleTask); dismissSaver(); wakeKey=-1; saveMoviePosition(); super.onPause() }
    override fun onTrimMemory(level:Int) { super.onTrimMemory(level); if(level>=10) { posterPool.queue.clear(); posterCache.evictAll() } }
    private inner class GlobeArt(private val animated:Boolean):android.graphics.drawable.Drawable() {
        private val paint=android.graphics.Paint(3)
        private val flags=listOf("TR","DE","FR","GB","US","CA","JP","BR","AU","IN","KR","IT","ES","ZA").map { flag(it) }
        private val start=android.os.SystemClock.uptimeMillis()
        private val frame=Runnable { invalidateSelf() }
        private val globeClip=android.graphics.Path()
        override fun draw(c:android.graphics.Canvas) {
            val w=bounds.width().toFloat(); val h=bounds.height().toFloat(); if(w<=0 || h<=0) return
            c.save(); c.translate(bounds.left.toFloat(),bounds.top.toFloat())
            c.drawColor(0xFF101827.toInt())
            val x=if(animated) w*.5f else w*.73f; val y=h*.47f; val r=minOf(w,h)*.29f
            val angle=if(animated) ((android.os.SystemClock.uptimeMillis()-start)%60000L)/60000.0*2*Math.PI else 0.6
            paint.style=android.graphics.Paint.Style.FILL; paint.color=if(animated) 0xFF164568.toInt() else 0xFF15263A.toInt(); c.drawCircle(x,y,r,paint)
            c.save(); globeClip.rewind(); globeClip.addCircle(x,y,r,android.graphics.Path.Direction.CW); c.clipPath(globeClip)
            paint.color=if(animated) 0xFF58A9C5.toInt() else 0xFF20394B.toInt(); paint.style=android.graphics.Paint.Style.STROKE; paint.strokeWidth=maxOf(1f,r*.009f)
            for(j in -2..2) { val yy=y+j*r/3; c.drawOval(x-r,yy-r*.13f,x+r,yy+r*.13f,paint) }
            for(j in 0..5) { val k=kotlin.math.abs(kotlin.math.cos(angle+j*Math.PI/6)).toFloat(); c.drawOval(x-r*k,y-r,x+r*k,y+r,paint) }
            paint.style=android.graphics.Paint.Style.FILL; paint.textAlign=android.graphics.Paint.Align.CENTER; paint.textSize=r*.23f
            paint.alpha=if(animated) 255 else 45
            flags.forEachIndexed { i,f -> val lat=(i%3-1)*.55; val lon=angle+i*2.399963; if(kotlin.math.cos(lon)>0) { val xx=x+r*(kotlin.math.sin(lon)*kotlin.math.cos(lat)).toFloat(); val yy=y+r*kotlin.math.sin(lat).toFloat(); c.drawText(f,xx,yy+paint.textSize*.3f,paint) } }
            c.restore(); paint.alpha=255
            if(animated) { paint.color=0xFFEAC66D.toInt(); paint.textSize=minOf(w*.045f,h*.065f); paint.typeface=android.graphics.Typeface.DEFAULT_BOLD; c.drawText("DİLEKÇİ WORLD TV PREMIUM",w/2,h*.88f,paint); paint.typeface=android.graphics.Typeface.DEFAULT }
            c.restore(); if(animated) scheduleSelf(frame,android.os.SystemClock.uptimeMillis()+100L)
        }
        override fun setAlpha(alpha:Int) { paint.alpha=alpha }
        override fun setColorFilter(filter:android.graphics.ColorFilter?) { paint.colorFilter=filter }
        override fun getOpacity():Int = android.graphics.PixelFormat.OPAQUE
    }
    override fun dispatchKeyEvent(event:KeyEvent):Boolean {
        if(startup!=null) {
            if(event.action==KeyEvent.ACTION_DOWN && event.keyCode in listOf(KeyEvent.KEYCODE_DPAD_CENTER,KeyEvent.KEYCODE_ENTER,KeyEvent.KEYCODE_BACK)) { wakeKey=event.keyCode; dismissStartup() }
            return true
        }
        if(saver!=null) { wakeKey=if(event.action==KeyEvent.ACTION_DOWN) event.keyCode else -1; dismissSaver(); scheduleSaver(); return true }
        if(event.keyCode==wakeKey) { if(event.action==KeyEvent.ACTION_UP) wakeKey=-1; return true }
        scheduleSaver()
        if(screen==null && event.action==KeyEvent.ACTION_DOWN) {
            if(homeVisible) {
                if(homeMenuOpen && (event.keyCode==KeyEvent.KEYCODE_DPAD_RIGHT || event.keyCode==KeyEvent.KEYCODE_BACK)) { toggleHomeMenu(false); return true }
                if(!homeMenuOpen && event.keyCode==KeyEvent.KEYCODE_DPAD_LEFT && (homeGrid==null || (homeGrid?.selectedItemPosition ?: 0).coerceAtLeast(0)%6==0)) { toggleHomeMenu(true); return true }
            } else if(event.keyCode==KeyEvent.KEYCODE_BACK) { showHome(); return true }
        }
        if(screen!=null && !touchDevice && !playbackVod() && panel==null && event.keyCode==KeyEvent.KEYCODE_DPAD_DOWN) {
            if(event.action==KeyEvent.ACTION_UP && !event.isCanceled) player?.let { showPlaybackDiagnosis(it) }
            return true
        }
        if(screen!=null && (event.keyCode==KeyEvent.KEYCODE_INFO ||
                (!touchDevice && !playbackVod() && panel==null && event.keyCode==KeyEvent.KEYCODE_DPAD_UP))) {
            if(event.action==KeyEvent.ACTION_UP && !event.isCanceled) player?.let { showPlaybackOverlay("ℹ",playbackQualityInfo(it)) }
            return true
        }
        if(screen!=null && event.keyCode in listOf(KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE,KeyEvent.KEYCODE_MEDIA_PLAY,KeyEvent.KEYCODE_MEDIA_PAUSE)) {
            if(event.action==KeyEvent.ACTION_UP && !event.isCanceled) player?.let { p ->
                when(event.keyCode) {
                    KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE -> togglePlayback(p)
                    KeyEvent.KEYCODE_MEDIA_PLAY -> { p.play(); showPlaybackOverlay("▶","Oynatılıyor") }
                    KeyEvent.KEYCODE_MEDIA_PAUSE -> { p.pause(); showPlaybackOverlay("⏸","Duraklatıldı") }
                    else -> Unit
                }
            }
            return true
        }
        if(screen!=null && !playbackVod() && event.keyCode in listOf(KeyEvent.KEYCODE_CHANNEL_UP,KeyEvent.KEYCODE_CHANNEL_DOWN)) {
            if(event.action==KeyEvent.ACTION_UP && !event.isCanceled)
                stepPlaybackChannel(if(event.keyCode==KeyEvent.KEYCODE_CHANNEL_UP) 1 else -1)
            return true
        }
        if(screen!=null && !playbackVod() && event.keyCode in listOf(KeyEvent.KEYCODE_DPAD_LEFT,KeyEvent.KEYCODE_DPAD_RIGHT)) {
            // Only the first key-down toggles the live list. Holding a direction cannot reopen it.
            if(event.action==KeyEvent.ACTION_DOWN && event.repeatCount==0) {
                if(panel==null) side()
                else if(event.keyCode==KeyEvent.KEYCODE_DPAD_RIGHT) hideSide()
            }
            return true
        }
        if(screen!=null && playbackVod()) {
            val key=event.keyCode
            if(key in listOf(KeyEvent.KEYCODE_DPAD_LEFT,KeyEvent.KEYCODE_DPAD_RIGHT,KeyEvent.KEYCODE_DPAD_UP,KeyEvent.KEYCODE_DPAD_DOWN,KeyEvent.KEYCODE_DPAD_CENTER,KeyEvent.KEYCODE_ENTER)) {
                if(event.action==KeyEvent.ACTION_UP && !event.isCanceled) player?.let { p ->
                    when(key) {
                        KeyEvent.KEYCODE_DPAD_CENTER,KeyEvent.KEYCODE_ENTER -> if(event.eventTime-event.downTime>=700) saveTrial() else togglePlayback(p)
                        KeyEvent.KEYCODE_DPAD_LEFT,KeyEvent.KEYCODE_DPAD_RIGHT -> seekPlaybackStep(p,key==KeyEvent.KEYCODE_DPAD_LEFT)
                        KeyEvent.KEYCODE_DPAD_UP -> showPlaybackOverlay(if(p.playWhenReady) "▶" else "⏸",playing.getOrNull(current)?.name ?: vodName())
                        KeyEvent.KEYCODE_DPAD_DOWN -> showPlaybackOverlay(if(p.playWhenReady) "▶" else "⏸","${when(playbackCategory()) { series->"Dizi"; docs->"Belgesel"; else->"Film" }} süresi")
                    }
                }
                return true
            }
        }
        if(screen!=null) {
            val ok=event.keyCode==KeyEvent.KEYCODE_DPAD_CENTER || event.keyCode==KeyEvent.KEYCODE_ENTER
            if(ok && panel==null) { if(event.action==KeyEvent.ACTION_UP && !event.isCanceled) { if(event.eventTime-event.downTime>=700) { saveTrial() } else player?.let { togglePlayback(it) } }; return true }
            if(event.action==KeyEvent.ACTION_DOWN) when(event.keyCode) { KeyEvent.KEYCODE_DPAD_LEFT,KeyEvent.KEYCODE_DPAD_RIGHT -> { side(); return true }; KeyEvent.KEYCODE_BACK -> { if(panel!=null) hideSide() else { closeVideo(); render(); if(homeVisible) { homeGrid?.requestFocus() ?: right?.requestFocus() } else binding.sectionContainer.getChildAt(categories.indexOf(category)+1)?.requestFocus() }; return true } }
        }; return super.dispatchKeyEvent(event)
    }
    override fun onDestroy() { automaticHandler.removeCallbacksAndMessages(null); officialLiveDialog?.dismiss(); dismissStartup(); idleHandler.removeCallbacksAndMessages(null); dismissSaver(); cancelSectionQueries(); sectionWorker.shutdownNow(); listWorker.shutdownNow(); trialPrefetchWorker.shutdownNow(); posterPool.shutdownNow(); posterCache.evictAll(); closeVideo(); super.onDestroy() }

    private val dbHelper by lazy {
        object: android.database.sqlite.SQLiteOpenHelper(this, "dilekci_trial_v2.db", null, 1) {
            override fun onCreate(db:android.database.sqlite.SQLiteDatabase) {
                db.execSQL("CREATE TABLE ch(id INTEGER PRIMARY KEY AUTOINCREMENT, bucket TEXT NOT NULL, name TEXT NOT NULL, url TEXT NOT NULL, country TEXT NOT NULL, hls INTEGER NOT NULL, grp TEXT NOT NULL, UNIQUE(bucket,url))")
                db.execSQL("CREATE INDEX ch_bucket_country ON ch(bucket,country,id)")
                db.execSQL("CREATE TABLE migrated(bucket TEXT PRIMARY KEY)")
            }
            override fun onUpgrade(db:android.database.sqlite.SQLiteDatabase,oldVersion:Int,newVersion:Int) { error("Unsupported database version") }
        }.apply { setWriteAheadLoggingEnabled(true) }
    }
    private val db get() = dbHelper.writableDatabase
    private fun initMoviePosters() { db.execSQL("CREATE TABLE IF NOT EXISTS movie_posters(url TEXT PRIMARY KEY,image TEXT NOT NULL)"); db.execSQL("CREATE TABLE IF NOT EXISTS series_posters(url TEXT PRIMARY KEY,image TEXT NOT NULL)"); db.execSQL("CREATE TABLE IF NOT EXISTS docs_posters(url TEXT PRIMARY KEY,image TEXT NOT NULL)") }
    private fun insertDb(bucket:String,c:Channel):Boolean {
        val v=android.content.ContentValues().apply { put("bucket",bucket); put("name",c.name); put("url",c.url); put("country",c.country); put("hls",if(c.hls) 1 else 0); put("grp",c.group) }
        return db.insertWithOnConflict("ch",null,v,android.database.sqlite.SQLiteDatabase.CONFLICT_IGNORE)!=-1L
    }
    private fun migrateDb(bucket:String,defaultCountry:String) {
        try {
            if(db.rawQuery("SELECT 1 FROM migrated WHERE bucket=?",arrayOf(bucket)).use { it.moveToFirst() }) return
            val raw=getSharedPreferences("trial_imports",MODE_PRIVATE).getString(bucket,"[]") ?: "[]"
            db.beginTransaction()
            try {
                android.util.JsonReader(java.io.StringReader(raw)).use { r ->
                    r.beginArray(); while(r.hasNext()) {
                        var name=""; var url=""; var country=defaultCountry; var hls=false; var grp="Genel"
                        r.beginObject(); while(r.hasNext()) when(r.nextName()) {
                            "name" -> name=r.nextString(); "url" -> url=r.nextString(); "country" -> country=r.nextString(); "hls" -> hls=r.nextBoolean(); "group" -> grp=r.nextString(); else -> r.skipValue()
                        }; r.endObject(); if(url.isNotBlank()) insertDb(bucket,Channel(name,url,country,hls,grp))
                    }; r.endArray()
                }
                db.execSQL("INSERT INTO migrated(bucket) VALUES(?)",arrayOf<Any>(bucket)); db.setTransactionSuccessful()
            } finally { db.endTransaction() }
        } catch(e:Exception) { toast("Eski deneme kayıtları aktarılamadı; orijinal kayıtlar korundu") }
    }
    private fun cacheMatches(items:List<Channel>):Boolean {
        val expected=items.filter { !cacheBlocked(it) }.distinctBy { it.url }
        return db.rawQuery("SELECT name,url,country,hls,grp FROM ch WHERE bucket='cache' ORDER BY id",null).use { c ->
            var i=0
            while(c.moveToNext()) {
                if(i>=expected.size || expected[i]!=Channel(c.getString(0),c.getString(1),c.getString(2),c.getInt(3)!=0,c.getString(4))) return@use false
                i++
            }
            i==expected.size
        }
    }
    private fun syncCache(items:List<Channel> = trials) {
        db.beginTransaction(); try { db.delete("ch","bucket=?",arrayOf("cache")); items.filter { !cacheBlocked(it) }.forEach { insertDb("cache",it) }; db.setTransactionSuccessful() } finally { db.endTransaction() }
    }
    private fun clearDb(bucket:String):Boolean = try { db.delete("ch","bucket=?",arrayOf(bucket)); true } catch(e:Exception) { toast("Liste silinemedi"); false }
    private fun refreshDb() { importedIptvCount=bucketCount("iptv") }
    private fun dbCountries(signal:android.os.CancellationSignal?=null):List<String> = db.rawQuery("SELECT DISTINCT country FROM ch WHERE bucket IN ('world','cache')",null,signal).use { c -> val out=mutableListOf<String>(); while(c.moveToNext()) out.add(c.getString(0)); out }
    // Read only; bounded, ordered snapshot of the currently displayed TV list.
    // The existing SQLite paging remains the fallback and is unchanged on mobile.
    private class TvVisibleSnapshot(rows:List<Channel>):List<Channel> by rows
    private fun dbList(bucket:String,query:String="",countryFilter:String?=null,includeCache:Boolean=false,groupFilter:String?=null,signal:android.os.CancellationSignal?=null,preloadForTv:Boolean=false):List<Channel> {
        val args=mutableListOf(bucket)
        var where=if(includeCache) "(bucket=? OR (bucket='cache' AND NOT EXISTS (SELECT 1 FROM ch AS w WHERE w.bucket='world' AND w.url=ch.url)))" else "bucket=?"
        if(countryFilter!=null) {
            if(bucket=="iptv" && countryFilter=="ZZ") {
                val knownCodes=codes.sorted()
                where+=" AND country NOT IN ("+knownCodes.joinToString(",") { "?" }+")"
                args.addAll(knownCodes)
            } else { where+=" AND country=?"; args.add(countryFilter) }
        }
        if(groupFilter!=null) { where+=" AND ${savedGroupExpression(bucket)}=?"; args.add(groupFilter) }
        if(query.isNotBlank()) { where+=" AND instr(lower(name),lower(?))>0"; args.add(query) }
        val order=if(bucket=="iptv" && db.rawQuery("SELECT 1 FROM iptv_order LIMIT 1",null,signal).use { it.moveToFirst() }) trialOrder else if((bucket.startsWith("saved_") || bucket.startsWith("named_iptv_")) && db.rawQuery("SELECT 1 FROM category_order LIMIT 1",null,signal).use { it.moveToFirst() }) categoryOrder else if(includeCache) categoryOrder else "id"
        val sql=if(includeCache) "SELECT ch.id FROM ch LEFT JOIN category_order co ON co.channel_id=ch.id WHERE $where ORDER BY CASE WHEN co.rank IS NULL THEN 1 ELSE 0 END, co.rank, ch.id" else "SELECT id FROM ch WHERE $where ORDER BY $order"
        if(preloadForTv && android.os.Looper.myLooper()!=android.os.Looper.getMainLooper()) {
            val maxRows=20000
            val maxChars=8000000L
            val columns="ch.name,ch.url,ch.country,ch.hls,ch.grp"
            val snapshotSql=if(includeCache) sql.replaceFirst("SELECT ch.id FROM ch","SELECT $columns FROM ch")
                else sql.replaceFirst("SELECT id FROM ch","SELECT $columns FROM ch")
            val snapshot=db.rawQuery("$snapshotSql LIMIT ${maxRows+1}",args.toTypedArray(),signal).use { c ->
                val rows=ArrayList<Channel>()
                var chars=0L
                var tooLarge=false
                while(c.moveToNext()) {
                    if(rows.size%128==0) signal?.throwIfCanceled()
                    if(rows.size>=maxRows) { tooLarge=true; break }
                    val item=Channel(c.getString(0),c.getString(1),c.getString(2),c.getInt(3)!=0,c.getString(4))
                    chars+=item.name.length.toLong()+item.url.length+item.country.length+item.group.length
                    if(chars>maxChars) { tooLarge=true; break }
                    rows.add(item)
                }
                if(tooLarge) null else TvVisibleSnapshot(rows)
            }
            signal?.throwIfCanceled()
            if(snapshot!=null) return snapshot
        }
        val ids=db.rawQuery(sql,args.toTypedArray(),signal).use { c -> LongArray(c.count).also { a -> var i=0; while(c.moveToNext()) { if(i%256==0) signal?.throwIfCanceled(); a[i++]=c.getLong(0) } } }
        return object:AbstractList<Channel>() {
            override val size:Int get()=ids.size
            private val cache=android.util.LruCache<Long,Channel>(if(includeCache) 384 else 200)
            override fun get(index:Int):Channel {
                val id=ids[index]; cache.get(id)?.let { return it }
                val start=(index/32)*32
                val end=minOf(start+32,ids.size)
                val batch=Array(end-start) { ids[start+it].toString() }
                val placeholders=batch.joinToString(",") { "?" }
                var requested:Channel?=null
                db.rawQuery("SELECT id,name,url,country,hls,grp FROM ch WHERE id IN ($placeholders)",batch).use { c ->
                    while(c.moveToNext()) {
                        val rowId=c.getLong(0)
                        val channel=Channel(c.getString(1),c.getString(2),c.getString(3),c.getInt(4)!=0,c.getString(5))
                        cache.put(rowId,channel)
                        if(rowId==id) requested=channel
                    }
                }
                return requested ?: throw IndexOutOfBoundsException("Channel removed")
            }
        }
    }
    private val countryLookup by lazy {
        val map=mutableMapOf<String,String>()
        codes.forEach { c -> listOf(c, countryName(c), Locale("",c).getDisplayCountry(Locale.ENGLISH), Locale("",c).getDisplayCountry(tr)).forEach { map[it.lowercase(Locale.ROOT)]=c } }
        map.putAll(mapOf("uk" to "GB", "usa" to "US", "turkey" to "TR", "czech republic" to "CZ")); map
    }
    private val countryAttr=Regex("""tvg-country="([^"]*)"""" ,RegexOption.IGNORE_CASE)
    private val idAttr=Regex("""tvg-id="([^"]*)"""" ,RegexOption.IGNORE_CASE)
    private val knownCountryNames by lazy {
        val map=mutableMapOf<String,MutableSet<String>>()
        allowed.forEach { (code,names) -> names.split('|').forEach { name -> map.getOrPut(name.lowercase(Locale.ROOT)) { mutableSetOf() }.add(code) } }
        map
    }
    private fun detectCountry(line:String,grp:String,fallback:String):String {
        fun lookup(v:String):String?=countryLookup[v.trim().lowercase(Locale.ROOT)]
        val explicit=countryAttr.find(line)?.groupValues?.get(1).orEmpty()
        val matches=explicit.split(';',',','|').mapNotNull { lookup(it) }.distinct()
        if(matches.size==1) return matches[0]
        if(matches.size>1) return "ZZ"
        val id=idAttr.find(line)?.groupValues?.get(1).orEmpty()
        if(id.contains('.')) lookup(id.substringAfterLast('.'))?.let { return it }
        return detectStoredCountry(line.substringAfterLast(',').trim(),grp,fallback)
    }
    private val countryLabelPrefix=Regex("^([^:|]{1,80}?)(?:[:|]|\\s+-\\s+|\\s+–\\s+)")
    private val bracketCountryPrefix=Regex("^\\[([^\\]]{1,80})\\]")
    private val flagCountries by lazy { codes.associateBy { flag(it) } }
    private fun explicitCountryPrefix(value:String):String? {
        val v=value.trim()
        if(v.length>=4) flagCountries[v.substring(0,4)]?.let { return it }
        val label=bracketCountryPrefix.find(v)?.groupValues?.get(1)
            ?: countryLabelPrefix.find(v)?.groupValues?.get(1)
            ?: return null
        val clean=label.trim()
        // Do not interpret common picture-quality and TV labels as country codes.
        if(clean.uppercase(Locale.ROOT) in setOf("TV","SD","HD","UHD","FHD","4K")) return null
        return countryLookup[clean.lowercase(Locale.ROOT)]
    }
    private fun detectStoredCountry(name:String,grp:String,fallback:String):String {
        fun lookup(v:String):String?=countryLookup[v.trim().lowercase(Locale.ROOT)]
        val groups=grp.split(';','|').mapNotNull { lookup(it) ?: explicitCountryPrefix(it) }.distinct()
        if(groups.size>1) return "ZZ"
        val byGroup=groups.firstOrNull() ?: explicitCountryPrefix(grp)
        val known=knownCountryNames[name.trim().lowercase(Locale.ROOT)]
        val byName=if(known?.size==1) known.first() else explicitCountryPrefix(name)
        if(byGroup!=null && byName!=null && byGroup!=byName) return "ZZ"
        return byGroup ?: byName ?: fallback
    }
    private fun importDb(bucket:String,reader:java.io.BufferedReader,base:String?,manualCountry:String?=null):Int {
        val root=base?.let { URL(it) }
        val worldImport=bucket=="world" || bucket==worldImportBucket
        val fallback=if(worldImport) manualCountry ?: (root?.takeIf { it.host.equals("iptv-org.github.io",true) }?.path?.let { Regex("/iptv/countries/([a-zA-Z]{2})\\.m3u8?$").find(it)?.groupValues?.get(1)?.uppercase(Locale.ROOT) }?.takeIf { it in codes } ?: "ZZ") else "IPTV"
        var country=fallback
        val gr=Regex("group-title=\"([^\"]*)\"",RegexOption.IGNORE_CASE)
        var name=""; var grp="Genel"; var first=true; var total=0L; var added=0; var count=0; var logo=""
        val logoAttr=Regex("""tvg-logo="([^"]*)"""" ,RegexOption.IGNORE_CASE)
        val statement=db.compileStatement("INSERT OR IGNORE INTO ch(bucket,name,url,country,hls,grp) VALUES(?,?,?,?,?,?)")
        fun insert(c:Channel):Boolean {
            statement.clearBindings(); statement.bindString(1,bucket); statement.bindString(2,c.name); statement.bindString(3,c.url); statement.bindString(4,c.country); statement.bindLong(5,if(c.hls) 1L else 0L); statement.bindString(6,c.group)
            return statement.executeInsert()!=-1L
        }
        try {
        db.beginTransactionNonExclusive()
        try {
            count=db.rawQuery("SELECT count(*) FROM ch WHERE bucket=?",arrayOf(bucket)).use { it.moveToFirst(); it.getInt(0) }
            while(true) {
                val raw=reader.readLine() ?: break; total+=raw.length+1L
                if(total>256L*1024*1024 || raw.length>65536) throw ListLimit()
                val line=raw.trim().removePrefix("\uFEFF").trim(); if(line.isEmpty()) continue
                if(first) { first=false; if(base!=null && !line.startsWith("#EXTM3U",true)) error("M3U header") }
                if(line.startsWith("#EXT-X-TARGETDURATION") || line.startsWith("#EXT-X-STREAM-INF")) {
                    if(base==null || added>0) error("HLS playlist")
                    if(insert(Channel("HLS Yayını",base,country,true))) { added++; count++ }; if(count>150000) throw ListLimit(); break
                }
                if(line.startsWith("#EXTINF:")) { logo=if(bucket in listOf("saved_movies","saved_series","saved_docs")) logoAttr.find(line)?.groupValues?.get(1).orEmpty() else ""; name=line.substringAfterLast(',').trim(); grp=gr.find(line)?.groupValues?.get(1)?.ifBlank { "Genel" } ?: "Genel"; country=if(worldImport && manualCountry==null) detectCountry(line,grp,fallback) else fallback }
                else if(!line.startsWith("#")) {
                    val u=try { if(root!=null) URL(root,line).toString() else line } catch(e:Exception) { line }
                    if(u.startsWith("https://") || u.startsWith("http://")) {
                        if(insert(Channel(name.ifBlank { "Kanal ${count+1}" },u,country,u.substringBefore('?').endsWith(".m3u8",true),grp))) { count++; added++; if(count>150000) throw ListLimit() }
                        else if(worldImport && country in codes) {
                            val values=android.content.ContentValues().apply { put("country",country) }
                            if(manualCountry!=null) db.update("ch",values,"bucket=? AND url=?",arrayOf(bucket,u))
                            else db.update("ch",values,"bucket=? AND url=? AND country=?",arrayOf(bucket,u,"ZZ"))
                        }
                        if(bucket in listOf("saved_movies","saved_series","saved_docs") && logo.startsWith("https://")) { val table=when(bucket) { "saved_series"->"series_posters"; "saved_docs"->"docs_posters"; else->"movie_posters" }; db.execSQL("INSERT OR REPLACE INTO $table(url,image) VALUES(?,?)",arrayOf<Any>(u,logo)) }
                    }; name=""; grp="Genel"; country=fallback; logo=""
                }
            }
            db.setTransactionSuccessful(); return added
        } finally { db.endTransaction() }
        } finally { statement.close() }
    }

}
