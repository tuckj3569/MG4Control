package com.mg4.control.ui.twin

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.util.Locale

/**
 * Verifies all 10 Android locales ship complete, well-formatted `spatial_*`, `hero_*`,
 * `car_color_*`, and `settings_hud_fade_*` strings without missing keys or broken placeholders.
 */
class SpatialCockpitStringsTest {

    private val locales = listOf(
        "values", "values-en", "values-de", "values-es", "values-it",
        "values-pt", "values-tr", "values-pl", "values-nb", "values-cs",
    )

    private val formattedArgs: Map<String, Array<Any>> = mapOf(
        "hero_status_charging_type" to arrayOf("DC"),
        "hero_outside_fmt" to arrayOf("14.5 °C"),
        "hero_color_picker_desc" to arrayOf("Black Pearl"),
        "spatial_wheel_oem_default" to arrayOf(286),
        "spatial_save_to_profile_fmt" to arrayOf("Daily"),
    )

    private val keyFilter = Regex("""^(spatial_|hero_|car_color_|settings_hud_fade_)""")

    private fun readKeys(folder: String): Map<String, String> {
        val file = listOf(File("src/main/res/$folder/strings.xml"), File("app/src/main/res/$folder/strings.xml"))
            .first { it.exists() }
        val rx = Regex("""<string name="([a-z0-9_]+)"[^>]*>(.*?)</string>""")
        return rx.findAll(file.readText())
            .filter { keyFilter.containsMatchIn(it.groupValues[1]) }
            .associate { m ->
                m.groupValues[1] to m.groupValues[2].replace("\\'", "'").replace("&amp;", "&")
            }
    }

    @Test
    fun `all 10 locales contain every spatial cockpit string and format cleanly`() {
        val reference = readKeys("values-en").keys
        assertTrue("Expected at least 120 spatial/hero/color keys, got ${reference.size}", reference.size >= 120)

        for (folder in locales) {
            val map = readKeys(folder)
            assertEquals("Key mismatch in $folder", reference, map.keys)
            for ((name, args) in formattedArgs) {
                val rendered = String.format(Locale.US, map.getValue(name), *args)
                assertFalse("$folder/$name left unformatted: $rendered", Regex("""%\d+\$""").containsMatchIn(rendered))
            }
        }
    }
}
