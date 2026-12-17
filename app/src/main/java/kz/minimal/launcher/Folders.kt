package kz.minimal.launcher

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject

/** Папка: название и приложения (ключи AppEntry.key). Приложение — максимум в одной папке. */
class Folder(var name: String, val apps: MutableList<String>)

object Folders {

    fun list(c: Context): MutableList<Folder> = try {
        val arr = JSONArray(Prefs.foldersJson(c))
        MutableList(arr.length()) { i ->
            val o = arr.getJSONObject(i)
            val a = o.optJSONArray("apps") ?: JSONArray()
            Folder(o.getString("name"), MutableList(a.length()) { a.getString(it) })
        }
    } catch (_: Exception) {
        mutableListOf()
    }

    fun save(c: Context, list: List<Folder>) {
        val arr = JSONArray()
        list.forEach { f -> arr.put(JSONObject().put("name", f.name).put("apps", JSONArray(f.apps))) }
        Prefs.setFoldersJson(c, arr.toString())
    }

    fun folderOf(c: Context, key: String): String? = list(c).firstOrNull { key in it.apps }?.name

    fun create(c: Context, name: String): Boolean {
        val l = list(c)
        if (name.isBlank() || l.any { it.name.equals(name, true) }) return false
        l += Folder(name.trim(), mutableListOf())
        save(c, l)
        return true
    }

    /** Положить приложение в папку (из других папок оно убирается). folder = null — убрать из папок. */
    fun move(c: Context, key: String, folder: String?) {
        val l = list(c)
        l.forEach { it.apps.remove(key) }
        if (folder != null) l.firstOrNull { it.name == folder }?.apps?.add(key)
        save(c, l)
    }

    fun setApps(c: Context, folder: String, keys: List<String>) {
        val l = list(c)
        l.forEach { f -> if (f.name != folder) f.apps.removeAll(keys.toSet()) }
        l.firstOrNull { it.name == folder }?.let { it.apps.clear(); it.apps.addAll(keys) }
        save(c, l)
    }

    fun rename(c: Context, old: String, new: String): Boolean {
        val l = list(c)
        if (new.isBlank() || l.any { it.name.equals(new, true) && it.name != old }) return false
        l.firstOrNull { it.name == old }?.name = new.trim()
        save(c, l)
        return true
    }

    fun delete(c: Context, name: String) = save(c, list(c).filter { it.name != name })

    fun moveUp(c: Context, name: String) {
        val l = list(c)
        val i = l.indexOfFirst { it.name == name }
        if (i > 0) { val f = l.removeAt(i); l.add(i - 1, f); save(c, l) }
    }
}
