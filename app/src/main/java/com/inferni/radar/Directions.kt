package com.inferni.radar

import android.content.Context
import android.location.Geocoder
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.util.Locale

class Place(val name: String, val lat: Double, val lon: Double)

/** Needs the internet. Call from a background thread. */
object Directions {
    fun find(context: Context, text: String): List<Place> {
        @Suppress("DEPRECATION") // the replacement needs Android 13
        val g = Geocoder(context, Locale.UK)
        // The UK first, then the rest of Europe, so that "Paris" finds both.
        @Suppress("DEPRECATION")
        val found = g.getFromLocationName(text, 4, 49.8, -8.7, 60.9, 1.8).orEmpty() + g.getFromLocationName(text, 4, 34.0, -11.0, 70.5, 34.8).orEmpty()
        return found.distinctBy { it.getAddressLine(0) ?: "${it.latitude},${it.longitude}" }.map { Place(it.getAddressLine(0) ?: it.featureName ?: text, it.latitude, it.longitude) }
    }

    /** The start and end of the journey go to the public OSRM server, nothing else. */
    fun route(from: Fix, to: Place): List<Point> {
        val url = String.format(Locale.US,
            "https://router.project-osrm.org/route/v1/driving/%.5f,%.5f;%.5f,%.5f?overview=full&geometries=geojson",
            from.lon, from.lat, to.lon, to.lat)
        val c = URL(url).openConnection() as HttpURLConnection
        try {
            c.connectTimeout = 10000; c.readTimeout = 20000
            c.setRequestProperty("User-Agent", AGENT)
            if (c.responseCode != 200) error("route server answered ${c.responseCode}")
            val line = JSONObject(c.inputStream.bufferedReader().readText())
                .getJSONArray("routes").getJSONObject(0).getJSONObject("geometry").getJSONArray("coordinates")
            return List(line.length()) { line.getJSONArray(it).let { p -> Point(p.getDouble(1), p.getDouble(0)) } }
        } finally { c.disconnect() }
    }
}
