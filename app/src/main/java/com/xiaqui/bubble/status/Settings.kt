package com.xiaqui.bubble.status

import android.content.Context

class Settings(context: Context) {
    val prefs=context.getSharedPreferences("bubble_status",Context.MODE_PRIVATE)
    internal fun mode() = StatusMode.from(bool("enabled"), bool("paused"))
    fun running() = mode().running
    fun setEnabled(enabled: Boolean) {
        prefs.edit().putBoolean("enabled", enabled).remove("paused").apply()
    }
    fun bool(key: String,default: Boolean=false)=prefs.getBoolean(key,default)
    fun number(key: String,default: Int)=prefs.getInt(key,default)
    fun offset(key: String,default: Int)=number(key,default).coerceIn(MIN_OFFSET_DP,MAX_OFFSET_DP)
    fun clockOnLeft()=bool("clock_left")
    fun batteryDirection()=number("battery_direction",if(bool("battery_reversed"))1 else 0).coerceIn(0,2)
    fun batterySize()=number("battery_size",14).coerceIn(10,40)
    fun batteryAspect()=number("battery_aspect",100).coerceIn(60,160)
    fun independentBattery()=batteryDirection()==2 || batteryAspect()!=100 ||
        batterySize()!=number("size",14) || offset("battery_x",0)!=0 || offset("battery_y",0)!=0 ||
        number("battery_base_x",4)!=offset("x",4) || number("battery_base_y",0)!=offset("y",0)
    fun set(key: String,value: Boolean) { prefs.edit().putBoolean(key,value).apply() }
    fun set(key: String,value: Int) { prefs.edit().putInt(key,value).apply() }
    fun rule(pkg: String)=Policy.mode(number("corner2:$pkg",Policy.NORMAL))
    fun setRule(pkg: String,mode: Int) {
        prefs.edit().apply {
            // Normal is the default; do not retain an explicit exception in the picker.
            if(Policy.mode(mode)==Policy.NORMAL)remove("corner2:$pkg")
            else putInt("corner2:$pkg",Policy.mode(mode))
        }.apply()
    }
    fun displayRule(pkg: String)=Policy.displayRule(number("display:$pkg",Policy.DISPLAY_AUTO))
    fun setDisplayRule(pkg: String,value: Int) {
        prefs.edit().apply {
            val rule=Policy.displayRule(value)
            if(rule==Policy.DISPLAY_AUTO)remove("display:$pkg")
            else putInt("display:$pkg",rule)
        }.apply()
    }
    fun configuredPackages()=prefs.all.keys.mapNotNull { key->
        listOf("corner2:","display:").firstOrNull { key.startsWith(it) }
            ?.let { key.removePrefix(it) }
    }.toSet()
    fun hasRules()=prefs.all.keys.any { it.startsWith("corner2:") || it.startsWith("display:") }
    fun hasDisplayRules()=prefs.all.keys.any { it.startsWith("display:") }
    fun fullscreenOnly()=bool("fullscreen",FULLSCREEN_DEFAULT)
    fun needsBars()=fullscreenOnly() || prefs.all.any { (k,v)->k.startsWith("corner2:") && v is Int && v in Policy.TOP_INSIDE..Policy.BOTH_INSIDE }
    fun defaultMask()=(if(bool("top"))1 else 0) or (if(bool("bottom"))2 else 0)
    companion object {
        const val MIN_OFFSET_DP=-64
        const val FULLSCREEN_DEFAULT=true
        const val MAX_OFFSET_DP=100
    }
}
