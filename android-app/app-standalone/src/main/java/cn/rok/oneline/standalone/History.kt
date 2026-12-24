package cn.rok.oneline.standalone

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper

internal class History(context: Context) : SQLiteOpenHelper(context, "practice.db", null, 1) {
    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL("CREATE TABLE entries(id TEXT PRIMARY KEY, original TEXT NOT NULL, recommended TEXT NOT NULL)")
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) = Unit

    fun save(id: String, result: PracticeReply) {
        writableDatabase.execSQL("INSERT OR IGNORE INTO entries VALUES(?,?,?)",
            arrayOf(id, result.originalText, result.recommendedText))
    }

    fun recent(): List<PracticeText> = readableDatabase.rawQuery(
        "SELECT original, recommended FROM entries ORDER BY rowid DESC LIMIT 50", null
    ).use { rows -> buildList {
        while (rows.moveToNext()) add(PracticeText(rows.getString(0), rows.getString(1)))
    } }
}
