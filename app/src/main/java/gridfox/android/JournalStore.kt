package gridfox.android

import android.app.Application
import com.google.gson.Gson
import com.google.gson.reflect.TypeToken
import java.io.File

class JournalStore(application: Application) {
    private val gson = Gson()
    private val file = File(application.filesDir, "gridfox-journal.json")
    private val type = object : TypeToken<List<GridFoxDecode>>() {}.type

    fun load(): List<GridFoxDecode> {
        if (!file.exists()) return emptyList()
        return runCatching {
            file.reader(Charsets.UTF_8).use { reader ->
                gson.fromJson<List<GridFoxDecode>>(reader, type).orEmpty()
            }
        }.getOrDefault(emptyList())
    }

    fun save(entries: List<GridFoxDecode>) {
        file.parentFile?.mkdirs()
        file.writer(Charsets.UTF_8).use { writer ->
            gson.toJson(entries.take(600), type, writer)
        }
    }
}
