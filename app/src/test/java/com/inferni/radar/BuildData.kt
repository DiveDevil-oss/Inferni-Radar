package com.inferni.radar

import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File

/** Not a test: tools/build_cameras.py runs this to make the camera lists with the same code the phone uses. */
class BuildData {
    @Test fun build() {
        assumeTrue(System.getenv("RADAR_BUILD") == "1")
        val borders = File("src/main/assets/borders.tsv").useLines { Borders(it) }
        for (c in Country.entries) {
            val raw = File("../tools/raw/osm_${c.name}.json")
            if (c.law == Law.BANNED || !raw.exists()) continue
            val t = System.nanoTime()
            val out = borders.clean(raw.bufferedReader().use { Builder.build(it, c.metric) })
            File("src/main/assets/${c.file}").writeText(out.joinToString("\n", postfix = "\n"))
            val cams = out.filter { it[0].isDigit() || it[0] == '-' }.map { it.split('\t') }
            println("built: ${c.name} ${cams.size} cameras, ${cams.count { it[3] == "0" }} no limit, ${cams.count { it[6].isEmpty() }} no roads, " +
                "${out.count { it[0] == 'Z' }} zone lines, ${out.sumOf { it.length } / 1024} KB, ${(System.nanoTime() - t) / 1000000} ms")
        }
    }
}
