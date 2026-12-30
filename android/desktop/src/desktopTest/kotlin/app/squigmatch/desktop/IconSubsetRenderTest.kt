package app.squigmatch.desktop

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Icon
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.condition.EnabledIfSystemProperty
import java.io.File
import java.net.URLClassLoader
import java.util.jar.JarFile
import javax.imageio.ImageIO

/** Run with -PiconPreview=dist/C12/Compose. The whole desktop suite uses the small JARs. */
@EnabledIfSystemProperty(named = "squigmatch.iconPreview", matches = ".+")
@OptIn(androidx.compose.ui.InternalComposeUiApi::class, androidx.compose.ui.ExperimentalComposeUiApi::class)
class IconSubsetRenderTest {
    private val prefix = "androidx.compose.material.icons."
    private fun vector(loader: ClassLoader, name: String): ImageVector {
        val type = loader.loadClass(name)
        assertSame(loader, type.classLoader, name)
        val getter = type.declaredMethods.single { it.returnType == ImageVector::class.java && it.parameterCount == 1 }
        val receiver = getter.parameterTypes.single().getField("INSTANCE").get(null)
        return getter.invoke(null, receiver) as ImageVector
    }

    private fun render(icons: List<ImageVector>, density: Float, direction: LayoutDirection): ByteArray {
        val cell = (32 * density).toInt()
        val scene = ImageComposeScene(10 * cell, ((icons.size + 9) / 10) * cell, Density(density)) {
            CompositionLocalProvider(LocalLayoutDirection provides direction) {
                Column(Modifier.fillMaxSize().background(Color.White)) {
                    icons.chunked(10).forEach { line ->
                        Row { line.forEach { Icon(it, null, Modifier.size(32.dp), tint = Color.Black) } }
                    }
                }
            }
        }
        try {
            scene.render(0L).close()
            return scene.render(16_000_000L).use { it.encodeToData()!!.use { data -> data.bytes } }
        } finally { scene.close() }
    }

    @Test fun everyRetainedVectorMatchesTheFullLibrary() {
        val folder = File(System.getProperty("squigmatch.iconPreview"))
        val jars = folder.listFiles()!!.filter { it.name.startsWith("material-icons-") && it.extension == "jar" }
        assertEquals(2, jars.size)
        val names = jars.flatMap { file ->
            JarFile(file).use { jar ->
                jar.entries().asSequence().map { it.name.removeSuffix(".class").replace('/', '.') }
                    .filter { it.startsWith(prefix) && it.removePrefix(prefix).contains('.') && it.endsWith("Kt") }.toList()
            }
        }.sorted()
        assertTrue(names.isNotEmpty())
        val runtime = javaClass.classLoader
        val urls = System.getProperty("squigmatch.iconOriginals").split(File.pathSeparator).map { File(it).toURI().toURL() }
        assertEquals(2, urls.size)
        // A parent-first lookup here would compare the subset with itself.
        val full = object : URLClassLoader(urls.toTypedArray(), runtime) {
            override fun loadClass(name: String, resolve: Boolean): Class<*> {
                if (!name.startsWith(prefix)) return super.loadClass(name, resolve)
                val cls = findLoadedClass(name) ?: findClass(name)
                if (resolve) resolveClass(cls)
                return cls
            }
        }
        full.use {
            val expected = names.map { vector(full, it) }
            val actual = names.map { name ->
                val file = File(runtime.loadClass(name).protectionDomain.codeSource.location.toURI())
                assertTrue(file in jars, "Loaded $name from outside the subset")
                vector(runtime, name)
            }
            val out = File("build/icon-comparison").apply { mkdirs() }
            for (density in listOf(1f, 1.5f, 2f)) for (direction in LayoutDirection.entries) {
                val reference = render(expected, density, direction)
                val png = render(actual, density, direction)
                File(out, "$direction-$density.png").writeBytes(png)
                assertArrayEquals(reference, png, "$direction at $density")
                val pixels = ImageIO.read(png.inputStream())
                val cell = (32 * density).toInt()
                names.forEachIndexed { i, name ->
                    val x = (if (direction == LayoutDirection.Ltr) i % 10 else 9 - i % 10) * cell
                    val y = (i / 10) * cell
                    val tile = pixels.getRGB(x, y, cell, cell, null, 0, cell)
                    assertTrue(tile.any { it == 0xff000000.toInt() }, "Blank $name at $density in $direction")
                }
            }
        }
    }
}
