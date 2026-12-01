package com.example.myapp.cars

import androidx.compose.ui.graphics.vector.addPathNodes
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Test

class CarLogosTest {
    private val number = Regex("""[+-]?(?:\d+\.?\d*|\.\d+)(?:[eE][+-]?\d+)?""")
    private val arity = mapOf('m' to 2, 'l' to 2, 'h' to 1, 'v' to 1, 'c' to 6, 's' to 4, 'q' to 4, 't' to 2, 'a' to 7, 'z' to 0)

    /** The path with every argument space separated, reading an arc's two flags as single digits, as SVG does. */
    private fun spacedOut(path: String): String {
        val out = mutableListOf<String>()
        var i = 0
        var command = ' '
        while (i < path.length) {
            val ch = path[i]
            when {
                ch == ' ' || ch == ',' -> i++
                ch.lowercaseChar() in arity -> { command = ch; out += ch.toString(); i++ }
                else -> {
                    repeat(arity.getValue(command.lowercaseChar())) { k ->
                        while (path[i] == ' ' || path[i] == ',') i++
                        if (command.lowercaseChar() == 'a' && (k == 3 || k == 4)) {
                            out += path[i].toString()
                            i++
                        } else {
                            val match = number.matchAt(path, i)!!
                            out += match.value
                            i = match.range.last + 1
                        }
                    }
                    if (command == 'm') command = 'l' else if (command == 'M') command = 'L'
                }
            }
        }
        return out.joinToString(" ")
    }

    @Test
    fun everyLogoPathParsesWhole() {
        File("src/main/assets/car_logos.txt").readLines().filter { '\t' in it }.forEach { line ->
            val (id, path) = line.split('\t', limit = 2)
            assertEquals(id, addPathNodes(spacedOut(path)), addPathNodes(path))
        }
    }

    @Test
    fun packedArcFlagsAreCaught() {
        val packed = "M0 0a5.265 5.265 0 011.048-3.164"
        assertNotEquals(addPathNodes(spacedOut(packed)), addPathNodes(packed))
    }
}
