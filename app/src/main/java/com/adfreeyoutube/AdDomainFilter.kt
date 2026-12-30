package com.adfreeyoutube

import android.content.Context

/**
 * Carga la lista de dominios de publicidad desde assets/ad_domains.txt
 * y hace coincidencia por sufijo (bloquea subdominios automáticamente).
 */
class AdDomainFilter(private val domains: Set<String>) {

    fun matches(host: String): Boolean {
        val h = host.lowercase().trimEnd('.')
        return domains.any { h == it || h.endsWith(".$it") }
    }

    companion object {
        fun loadFromAssets(context: Context): Set<String> {
            return context.assets.open("ad_domains.txt").bufferedReader().useLines { lines ->
                lines
                    .map { it.trim().lowercase() }
                    .filter { it.isNotEmpty() && !it.startsWith("#") }
                    .toSet()
            }
        }
    }
}