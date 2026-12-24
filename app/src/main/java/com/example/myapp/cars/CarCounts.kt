package com.example.myapp.cars

import android.content.Context
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.addPathNodes
import androidx.compose.ui.unit.dp
import com.example.myapp.deaccented
import com.example.myapp.slugified
import com.example.myapp.writeAtomically
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

class CarBrand(val id: String, val name: String)

/** In about the order they pass on a French road, the order the grid starts in before any count. */
val CarBrands = listOf(
    CarBrand("renault", "Renault"),
    CarBrand("peugeot", "Peugeot"),
    CarBrand("citroen", "Citroën"),
    CarBrand("dacia", "Dacia"),
    CarBrand("volkswagen", "Volkswagen"),
    CarBrand("toyota", "Toyota"),
    CarBrand("ford", "Ford"),
    CarBrand("opel", "Opel"),
    CarBrand("fiat", "Fiat"),
    CarBrand("bmw", "BMW"),
    CarBrand("mercedes", "Mercedes"),
    CarBrand("audi", "Audi"),
    CarBrand("skoda", "Skoda"),
    CarBrand("kia", "Kia"),
    CarBrand("hyundai", "Hyundai"),
    CarBrand("nissan", "Nissan"),
    CarBrand("seat", "Seat"),
    CarBrand("tesla", "Tesla"),
    CarBrand("mini", "Mini"),
    CarBrand("suzuki", "Suzuki"),
    CarBrand("volvo", "Volvo"),
    CarBrand("dsautomobiles", "DS"),
    CarBrand("mg", "MG"),
    CarBrand("cupra", "Cupra"),
    CarBrand("mazda", "Mazda"),
    CarBrand("honda", "Honda"),
    CarBrand("jeep", "Jeep"),
    CarBrand("byd", "BYD"),
    CarBrand("porsche", "Porsche"),
    CarBrand("landrover", "Land Rover"),
    CarBrand("alfaromeo", "Alfa Romeo"),
    CarBrand("mitsubishi", "Mitsubishi"),
    CarBrand("lexus", "Lexus"),
    CarBrand("smart", "Smart"),
    CarBrand("jaguar", "Jaguar"),
)

/**
 * The brand logos shipped in `car_logos.txt` (Simple Icons, one 24 x 24 path each); a brand missing there shows its name.
 * Each arc flag there stands apart: Compose's parser silently drops an arc whose flags are packed, as Simple Icons writes them (`0 011.048`).
 */
fun loadCarLogos(context: Context): Map<String, ImageVector> =
    context.assets.open("car_logos.txt").bufferedReader().useLines { lines ->
        lines.filter { '\t' in it }.associate { line ->
            val (id, path) = line.split('\t', limit = 2)
            id to ImageVector.Builder(id, 24.dp, 24.dp, 24f, 24f)
                .addPath(addPathNodes(path), fill = SolidColor(Color.Black))
                .build()
        }
    }

/** The count running now and every count ever made, per brand id, and the brands added by hand. */
data class CarCounts(
    val session: Map<String, Int> = emptyMap(),
    val total: Map<String, Int> = emptyMap(),
    val custom: List<String> = emptyList()
) {
    val brands: List<CarBrand> get() = CarBrands + custom.map { CarBrand("custom-${it.slugified()}", it) }

    fun add(id: String, delta: Int): CarCounts {
        val now = session[id] ?: 0
        if (now + delta < 0) return this
        return copy(session = session + (id to now + delta), total = total + (id to (total[id] ?: 0) + delta))
    }

    fun withBrand(name: String): CarCounts {
        val trimmed = name.trim()
        if (trimmed.isEmpty() || brands.any { it.name.deaccented() == trimmed.deaccented() }) return this
        return copy(custom = custom + trimmed)
    }
}

class CarCountStore(context: Context) {
    private val file = File(context.filesDir, "car_counts.json")

    fun load(): CarCounts {
        if (!file.exists()) return CarCounts()
        val json = runCatching { JSONObject(file.readText()) }.getOrNull() ?: return CarCounts()
        fun read(key: String): Map<String, Int> {
            val obj = json.optJSONObject(key) ?: return emptyMap()
            return obj.keys().asSequence().filter { it != "other" }.associateWith { obj.getInt(it) }
        }
        val custom = json.optJSONArray("custom")
        return CarCounts(read("session"), read("total"), List(custom?.length() ?: 0) { custom!!.getString(it) })
    }

    fun save(counts: CarCounts) {
        file.writeAtomically(counts.toJson().toString())
    }
}

/** The shape of the saved file, and of the counts in the app's backup. */
fun CarCounts.toJson(): JSONObject = JSONObject()
    .put("session", JSONObject(session.filterValues { it > 0 }))
    .put("total", JSONObject(total.filterValues { it > 0 }))
    .put("custom", JSONArray(custom))
