package com.grindrplus.manager.installation.steps

import android.content.Context
import com.grindrplus.manager.installation.BaseStep
import com.grindrplus.manager.installation.Print
import java.io.File
import java.io.IOException

/**
 * Uses this app's own installed APK as the mod: it already is the mod, so whatever GrindrPlus
 * build is installed is what goes into Grindr. Copies it to [modFile] (temp file, then rename).
 */
class OwnModStep(private val modFile: File) : BaseStep() {
    override val name = "Preparing GrindrPlus"

    override suspend fun doExecute(context: Context, print: Print) {
        val source = File(context.applicationInfo.sourceDir)
        if (!source.isFile) throw IOException("Could not find this app's own file")

        modFile.absoluteFile.parentFile?.mkdirs()
        val temp = File(modFile.absoluteFile.parentFile, "${modFile.name}.tmp")
        try {
            source.copyTo(temp, overwrite = true)
            if (modFile.exists() && !modFile.delete()) throw IOException("Could not replace ${modFile.name}")
            if (!temp.renameTo(modFile)) throw IOException("Could not save ${modFile.name}")
        } finally {
            temp.delete()
        }
        print("Using this GrindrPlus app as the mod (${modFile.length() / 1024}KB)")
    }
}
