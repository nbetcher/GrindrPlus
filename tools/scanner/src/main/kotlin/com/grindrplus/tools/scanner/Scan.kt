package com.grindrplus.tools.scanner

import com.grindrplus.tools.common.ApkFacts
import com.grindrplus.tools.common.BundleFile
import com.grindrplus.tools.common.BundleRejected
import com.grindrplus.tools.scanner.dex.DexIndex
import com.grindrplus.tools.scanner.fingerprint.Fingerprints
import com.grindrplus.tools.scanner.io.Catalog
import com.grindrplus.tools.scanner.io.Pins
import com.grindrplus.tools.scanner.io.TableWriter
import com.grindrplus.tools.scanner.recipe.RecipeEngine
import com.grindrplus.tools.scanner.recipe.Recipes
import com.grindrplus.tools.scanner.report.ReportWriter
import java.io.IOException
import java.nio.file.Files
import java.nio.file.Path

/** One scan: reads a bundle and writes `table.json`, `fingerprints.json` and `report.md` into a folder. */
object Scan {
    const val SCANNER_VERSION = "0.1.0"

    /**
     * Bad input ends as one plain line: a broken bundle throws [BundleRejected]; a bad catalog, recipe, pins or
     * `--previous` folder throws [IllegalArgumentException].
     */
    fun run(
        bundle: BundleFile,
        catalog: Path,
        recipesDir: Path,
        pins: Path?,
        previous: Path?,
        revision: Int,
        out: Path,
        onlyKeys: Set<String>? = null,
    ) {
        // every small input first, so a mistake there shows before the slow read of the app code
        val keys = Catalog.load(catalog)
        val either = Catalog.loadEither(catalog, keys)
        val recipes = Recipes.loadDir(recipesDir)
        val pinList = Pins.load(pins)
        val earlier = previous?.let(::readPrevious)
        RecipeEngine.validate(recipes, pinList, keys, onlyKeys)

        val facts = readFacts(bundle)
        val index = readCode(bundle)
        val result = RecipeEngine(index, recipes, pinList, earlier).run(keys, onlyKeys)

        val table = TableWriter.write(facts, revision, SCANNER_VERSION, result.entries, keys, either)
        val fingerprints = result.fingerprints.toJson()
        val report = ReportWriter.write(facts, revision, SCANNER_VERSION, keys, either, result)
        Files.createDirectories(out)
        Files.write(out.resolve("table.json"), table.toByteArray(Charsets.UTF_8))
        Files.write(out.resolve("fingerprints.json"), fingerprints.toByteArray(Charsets.UTF_8))
        Files.write(out.resolve("report.md"), report.toByteArray(Charsets.UTF_8))
    }

    private fun readPrevious(dir: Path): Fingerprints {
        val file = dir.resolve("fingerprints.json")
        if (!Files.isRegularFile(file)) throw IllegalArgumentException("The --previous folder has no fingerprints.json")
        return Fingerprints.read(file)
    }

    private fun readFacts(bundle: BundleFile): ApkFacts = try {
        ApkFacts.of(bundle.base())
    } catch (e: BundleRejected) {
        throw e
    } catch (e: IOException) {
        throw BundleRejected(APP_FILE_UNREADABLE)
    } catch (e: RuntimeException) {
        throw BundleRejected(APP_FILE_UNREADABLE)
    }

    private fun readCode(bundle: BundleFile): DexIndex {
        val index = try {
            DexIndex.fromBundle(bundle)
        } catch (e: BundleRejected) {
            throw e
        } catch (e: IOException) {
            throw BundleRejected(CODE_UNREADABLE)
        } catch (e: RuntimeException) {
            throw BundleRejected(CODE_UNREADABLE)
        } catch (e: OutOfMemoryError) {
            throw BundleRejected("Not enough memory to read this bundle; run the scanner with JAVA_OPTS=-Xmx4g")
        }
        if (index.classes.isEmpty()) throw BundleRejected("The main app file in this bundle holds no app code")
        return index
    }

    private const val APP_FILE_UNREADABLE = "The main app file in this bundle could not be read"
    private const val CODE_UNREADABLE = "The app code in this bundle could not be read"
}
