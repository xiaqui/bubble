package com.xiaqui.bubble.status

import android.app.*
import com.xiaqui.bubble.hasUsageAccess
import android.content.Intent
import android.content.SharedPreferences
import android.os.Bundle
import android.net.Uri
import android.provider.Settings as SystemSettings
import android.view.View
import android.view.WindowManager
import android.widget.*

class StatusActivity: Activity() {
    private lateinit var settings: Settings
    private lateinit var content: LinearLayout
    private var overlaySwitch: Switch?=null
    private var pauseButton: Button? = null
    private val enabledListener=SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
        if (key == "enabled" || key == "paused") syncControls()
    }

    private fun syncControls() {
        val mode = settings.mode()
        overlaySwitch?.isChecked = mode.enabled
        pauseButton?.apply {
            isEnabled = mode.enabled
            text = if (mode == StatusMode.PAUSED) "常時表示を再開" else "常時表示を一時休止"
        }
    }
    override fun onCreate(state: Bundle?) { super.onCreate(state);settings=Settings(this) }
    override fun onResume() { super.onResume();StatusRuntime.restore(this);showSettings() }
    override fun onStart() { super.onStart();settings.prefs.registerOnSharedPreferenceChangeListener(enabledListener) }
    override fun onStop() { settings.prefs.unregisterOnSharedPreferenceChangeListener(enabledListener);super.onStop() }
    private fun text(value: String,size: Float=14f) = TextView(this).apply { text=value;textSize=size;setPadding(0,12,0,8) }
    private fun button(label: String,action: (() -> Unit)?=null)=Button(this).apply {
        text=label;action?.let { setOnClickListener { _->it() } };content.addView(this)
    }
    private fun switchRow(label: String,checked: Boolean,heading: Boolean=false,change: (Boolean)->Unit)=Switch(this).apply {
        text=label;isChecked=checked
        val density=resources.displayMetrics.density
        minHeight=(48*density).toInt()
        switchPadding=(12*density).toInt()
        if(heading) { textSize=22f;setTextColor(android.graphics.Color.BLACK) }
        setOnCheckedChangeListener { _,value->change(value) }
        content.addView(this)
    }
    private fun toggle(label: String,key: String,default: Boolean=false)=switchRow(label,settings.bool(key,default)) {
        if(settings.bool(key,default)!=it)settings.set(key,it)
    }
    private fun slider(label: String,key: String,min: Int,max: Int,default: Int,unit: String=if(key=="size")"sp" else "dp",parent: LinearLayout=content): Pair<TextView,SeekBar> {
        val current=settings.number(key,default).coerceIn(min,max)
        val title=text("$label: $current $unit");parent.addView(title)
        var dragging=false
        val bar=SeekBar(this).apply {
            this.max=max-min;progress=current-min
            setOnSeekBarChangeListener(object: SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(bar: SeekBar,value: Int,fromUser: Boolean) {
                    title.text="$label: ${value+min} $unit"
                    if(fromUser && bar.isEnabled && !dragging)settings.set(key,value+min)
                }
                override fun onStartTrackingTouch(bar: SeekBar) { dragging=true }
                override fun onStopTrackingTouch(bar: SeekBar) {
                    dragging=false
                    if(bar.isEnabled)settings.set(key,bar.progress+min)
                }
            })
        }
        parent.addView(bar)
        return title to bar
    }
    private fun choice(title: String,labels: Array<String>,selected: Int,save: (Int)->Unit) {
        AlertDialog.Builder(this).setTitle(title).setSingleChoiceItems(labels,selected) { dialog,n->
            if(n!=selected)save(n)
            dialog.dismiss()
        }.setNegativeButton("戻る",null).show()
    }
    private fun showSettings() {
        content=LinearLayout(this).apply { orientation=LinearLayout.VERTICAL;setPadding(24,18,24,24) }
        setContentView(ScrollView(this).apply {
            if (android.os.Build.VERSION.SDK_INT >= 35) setOnApplyWindowInsetsListener { view, insets ->
                val bars = insets.getInsets(android.view.WindowInsets.Type.systemBars() or android.view.WindowInsets.Type.displayCutout())
                view.setPadding(bars.left, bars.top, bars.right, bars.bottom)
                insets
            }
            addView(content)
        })
        fun section(label: String) { content.addView(text(label,22f).apply { setTextColor(android.graphics.Color.BLACK) }) }
        overlaySwitch=switchRow("常時表示",settings.bool("enabled"),heading=true) { enabled->
            if(enabled==settings.bool("enabled"))return@switchRow
            if(enabled && !SystemSettings.canDrawOverlays(this)) {
                overlaySwitch?.isChecked=false
                startActivity(Intent(SystemSettings.ACTION_MANAGE_OVERLAY_PERMISSION,Uri.parse("package:$packageName")))
            } else {
                settings.setEnabled(enabled)
                if(enabled)StatusRuntime.start(this) else StatusRuntime.stop(this)
            }
        }
        pauseButton = button("常時表示を一時休止") {
            val next = settings.mode().togglePause()
            if (next == StatusMode.OFF) return@button
            settings.set("paused", next == StatusMode.PAUSED)
            if (next == StatusMode.PAUSED) StatusRuntime.stop(this) else StatusRuntime.start(this)
        }
        syncControls()
        button(if(SystemSettings.canDrawOverlays(this))"重ねて表示：許可済み" else "重ねて表示：未許可") {
            startActivity(Intent(SystemSettings.ACTION_MANAGE_OVERLAY_PERMISSION,Uri.parse("package:$packageName")))
        }
        content.addView(text("読書を停止しても表示を続けます。旧Overlay Appsは手動で停止してください。"))
        button("確認テスト") { startActivity(Intent(this,PreviewActivity::class.java)) }
        section("ステータスバー情報補完")
        toggle("全画面のときだけ","fullscreen",Settings.FULLSCREEN_DEFAULT)
        button("時計・電池の色") {
            choice("時計・電池の色",arrayOf("白（標準）","薄い灰色","濃い灰色"),settings.number("color",0)) { settings.set("color",it) }
        }
        fun group()=LinearLayout(this).apply { orientation=LinearLayout.VERTICAL }
        val clockGroup=group()
        val clockLabels=arrayOf("右","左","なし")
        fun clockLabel(i: Int)="時計の配置："+clockLabels[i]
        var clockPosition=if(!settings.bool("clock",true))2 else if(settings.clockOnLeft())1 else 0
        val clockButton=button(clockLabel(clockPosition))
        clockButton.setOnClickListener {
            choice("時計の配置",clockLabels,clockPosition) {
                settings.prefs.edit().apply {
                    putBoolean("clock",it!=2)
                    if(it!=2)putBoolean("clock_left",it==1)
                }.apply()
                clockPosition=it
                clockButton.text=clockLabel(it);clockGroup.visibility=if(it==2)View.GONE else View.VISIBLE
            }
        }
        content.addView(clockGroup)
        slider("時計サイズ","size",10,28,14,parent=clockGroup)
        slider("時計の横位置","x",Settings.MIN_OFFSET_DP,Settings.MAX_OFFSET_DP,4,parent=clockGroup)
        slider("時計の縦位置","y",Settings.MIN_OFFSET_DP,Settings.MAX_OFFSET_DP,0,parent=clockGroup)
        clockGroup.visibility=if(clockPosition==2)View.GONE else View.VISIBLE
        val directions=arrayOf("横型・端子右","横型・端子左","縦型・端子上","なし")
        var batteryPosition=if(settings.bool("battery",true))settings.batteryDirection() else 3
        val batteryGroup=group()
        val batteryButton=button("電池の配置："+directions[batteryPosition])
        batteryButton.setOnClickListener {
            choice("電池の配置",directions,batteryPosition) {
                settings.prefs.edit().apply {
                    putBoolean("battery",it!=3)
                    if(it!=3)putInt("battery_direction",it).putBoolean("battery_reversed",it==1)
                }.apply()
                batteryPosition=it
                batteryButton.text="電池の配置："+directions[it]
                batteryGroup.visibility=if(it==3)View.GONE else View.VISIBLE
            }
        }
        content.addView(batteryGroup)
        slider("電池サイズ","battery_size",10,40,settings.batterySize(),"sp",batteryGroup)
        slider("電池の縦横比","battery_aspect",60,160,100,"%（長辺補正）",batteryGroup)
        slider("電池の横位置","battery_x",Settings.MIN_OFFSET_DP,Settings.MAX_OFFSET_DP,0,parent=batteryGroup)
        slider("電池の縦位置","battery_y",Settings.MIN_OFFSET_DP,Settings.MAX_OFFSET_DP,0,parent=batteryGroup)
        batteryGroup.visibility=if(batteryPosition==3)View.GONE else View.VISIBLE
        section("スクリーンの角丸")
        toggle("上の角丸","top")
        toggle("下の角丸","bottom")
        slider("角丸半径","radius",0,64,18)
        section("アプリ別設定")
        button(if(hasUsageAccess())"使用状況へのアクセス：許可済み" else "使用状況へのアクセス：未許可") {
            startActivity(Intent(SystemSettings.ACTION_USAGE_ACCESS_SETTINGS))
        }
        if(!hasUsageAccess())content.addView(text("使用状況アクセス未許可：アプリ別設定は編集・保存できますが、適用されません。"))
        button("アプリ別設定") { requestUsageAccess { chooseApp() } }
    }
    private var usageDialog: AlertDialog?=null
    // Both entry points explain the same optional permission; saving never grants it.
    private fun requestUsageAccess(onLater: (() -> Unit)?=null) {
        if(hasUsageAccess()) { onLater?.invoke();return }
        if(usageDialog?.isShowing==true)return
        usageDialog=AlertDialog.Builder(this)
            .setTitle("使用状況へのアクセス")
            .setMessage("前面のアプリを判定し、アプリ別設定を適用するために使用します。「許可する」でOSの設定画面を開き、Bubble Overlayを許可してください。スイッチをONにするだけでは許可されません。未許可でも編集・保存できますが、アプリ別設定は適用されません。")
            .setPositiveButton("許可する") { _,_->startActivity(Intent(SystemSettings.ACTION_USAGE_ACCESS_SETTINGS)) }
            .setNegativeButton("後で") { _,_->onLater?.invoke() }
            .create().also { dialog->
                dialog.setOnDismissListener { usageDialog=null }
                dialog.show()
            }
    }
    override fun onDestroy() { usageDialog?.dismiss();super.onDestroy() }
    internal fun configuredPackages()=settings.configuredPackages()
    internal fun appEntries(): List<Pair<String,String>> {
        val pm=packageManager
        val packages=pm.queryIntentActivities(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER),0)
            .map { it.activityInfo.packageName }.toMutableSet()
        // Home replacements (including Xperia Home) may not expose a LAUNCHER activity.
        packages.addAll(pm.queryIntentActivities(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME),0)
            .map { it.activityInfo.packageName })
        // Some Xperia builds do not return the stock home through the above query.
        for(pkg in listOf("com.sonyericsson.home","com.sonymobile.home")) {
            if(runCatching { pm.getApplicationInfo(pkg,0) }.isSuccess)packages.add(pkg)
        }
        packages.addAll(configuredPackages().filter { runCatching { pm.getApplicationInfo(it,0) }.isSuccess })
        val labels=packages.associateWith { pkg->runCatching { pm.getApplicationLabel(pm.getApplicationInfo(pkg,0)).toString() }.getOrDefault(pkg) }
        val configured=configuredPackages()
        val sorted=packages.sortedWith(compareBy<String> { if(it in configured)0 else 1 }.thenBy { labels[it] }.thenBy { it })
        return sorted.map { it to (labels[it] ?: it) }
    }
    private fun chooseApp() {
        val entries=appEntries();val configured=configuredPackages()
        AlertDialog.Builder(this).setTitle("アプリ別設定").setItems(
            entries.map { (if(it.first in configured)"設定済み： " else "")+it.second }.toTypedArray()
        ) { _,i->showAppSettings(entries[i].first,entries[i].second) }.setNegativeButton("戻る",null).show()
    }
    private val displayLabels=arrayOf("自動判定","常に表示","表示しない")
    private fun showAppSettings(pkg: String,label: String) {
        val box=LinearLayout(this).apply { orientation=LinearLayout.VERTICAL;setPadding(24,12,24,12) }
        fun row(labelText: String,action: ()->Unit) {
            box.addView(Button(this).apply { text=labelText;setOnClickListener { action() } })
        }
        val allowed=hasUsageAccess()
        if(!allowed)box.addView(text("使用状況アクセス未許可：保存・編集できますが適用されません。許可はアプリ別設定欄から設定できます。"))
        val dialog=AlertDialog.Builder(this).setTitle(label).setView(ScrollView(this).apply { addView(box) })
            .setNegativeButton("戻る") { _,_->chooseApp() }.create()
        fun edit(title: String,labels: Array<String>,selected: Int,save: (Int)->Unit) {
            AlertDialog.Builder(this).setTitle(title).setSingleChoiceItems(labels,selected) { child,n->
                save(n);child.dismiss();dialog.dismiss();showAppSettings(pkg,label)
            }.setNegativeButton("戻る",null).show()
        }
        row("上部情報の表示："+displayLabels[settings.displayRule(pkg)]) {
            edit("上部情報の表示",displayLabels,settings.displayRule(pkg)) { settings.setDisplayRule(pkg,it) }
        }
        row("スクリーンの角丸："+Policy.cornerLabels[settings.rule(pkg)]+if(settings.defaultMask()==0)"（上下OFFで未適用）" else "") {
            edit("スクリーンの角丸",Policy.cornerLabels.toTypedArray(),settings.rule(pkg)) { settings.setRule(pkg,it) }
        }
        dialog.show()
    }
}

@Suppress("DEPRECATION")
class PreviewActivity: Activity() {
    private var stage=0
    private lateinit var preview: TextView
    fun applyBars(mode: String) {
        window.clearFlags(WindowManager.LayoutParams.FLAG_FULLSCREEN or WindowManager.LayoutParams.FLAG_TRANSLUCENT_STATUS or WindowManager.LayoutParams.FLAG_TRANSLUCENT_NAVIGATION)
        window.addFlags(WindowManager.LayoutParams.FLAG_DRAWS_SYSTEM_BAR_BACKGROUNDS)
        window.statusBarColor=android.graphics.Color.rgb(20,150,80)
        window.navigationBarColor=android.graphics.Color.rgb(30,90,180)
        window.decorView.systemUiVisibility=when(mode) {
            "normal"->0
            "transparent"->{ window.statusBarColor=android.graphics.Color.TRANSPARENT;View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN or View.SYSTEM_UI_FLAG_LAYOUT_STABLE }
            "status-hidden"->{window.addFlags(WindowManager.LayoutParams.FLAG_FULLSCREEN);View.SYSTEM_UI_FLAG_FULLSCREEN}
            else->{window.addFlags(WindowManager.LayoutParams.FLAG_FULLSCREEN);View.SYSTEM_UI_FLAG_FULLSCREEN or View.SYSTEM_UI_FLAG_HIDE_NAVIGATION or View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY}
        }
    }
    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        stage=state?.getInt("previewStage",0) ?: 0
        applyBars(intent.getStringExtra("bars") ?: "immersive")
        preview=TextView(this).apply {
            gravity=android.view.Gravity.CENTER;textSize=18f
            setOnClickListener { if(stage==0) { stage=1;renderPreview() } else finish() }
        }
        setContentView(preview);renderPreview()
    }
    override fun onSaveInstanceState(state: Bundle) { state.putInt("previewStage",stage);super.onSaveInstanceState(state) }
    private fun renderPreview() {
        val dark=stage==1
        preview.setBackgroundColor(if(dark)android.graphics.Color.BLACK else android.graphics.Color.WHITE)
        preview.setTextColor(if(dark)android.graphics.Color.WHITE else android.graphics.Color.BLACK)
        preview.text=if(dark)"黒背景を確認\n\nタップして設定へ戻る" else "白背景を確認\n\nタップして黒背景へ\n（時計・電池・四隅・タッチ透過を確認）"
    }
}
