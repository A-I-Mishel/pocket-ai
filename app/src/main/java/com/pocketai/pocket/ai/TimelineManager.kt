package com.pocketai.pocket.ai

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import android.util.Log
import com.google.gson.annotations.SerializedName
import com.pocketai.pocket.BuildConfig
import com.pocketai.pocket.vault.EncryptionManager
import kotlinx.coroutines.*
import retrofit2.Retrofit
import retrofit2.converter.gson.GsonConverterFactory
import retrofit2.http.Body
import retrofit2.http.Header
import retrofit2.http.POST
import java.nio.ByteBuffer
import java.nio.ByteOrder

interface GeminiEmbeddingApi {
    @POST("v1beta/models/gemini-embedding-2:embedContent")
    suspend fun embedContent(
        @Header("x-goog-api-key") apiKey: String,
        @Body request: EmbeddingRequest
    ): EmbeddingResponse
}

data class EmbeddingRequest(
    @SerializedName("model")
    val model: String = "models/gemini-embedding-2",
    @SerializedName("content")
    val content: EmbeddingContent,
    /**
     * gemini-embedding-2 defaults to 3072 dimensions. 768 keeps the local
     * timeline small and is one of Google's recommended sizes.
     */
    @SerializedName("outputDimensionality")
    val outputDimensionality: Int = EMBEDDING_DIMENSIONS
)

data class EmbeddingContent(
    @SerializedName("parts")
    val parts: List<EmbeddingPart>
)

data class EmbeddingPart(
    @SerializedName("text")
    val text: String
)

data class EmbeddingResponse(
    @SerializedName("embedding")
    val embedding: ContentEmbedding
)

data class ContentEmbedding(
    @SerializedName("values")
    val values: List<Float>
)

private const val EMBEDDING_DIMENSIONS = 768
private const val TIMELINE_DB_NAME = "pocket_timeline.db"
private const val TIMELINE_DB_VERSION = 5

class TimelineManager(private val context: Context) {

    private companion object {
        const val MAX_ENTRIES = 500
        const val MAX_AGE_MILLIS = 7L * 24 * 60 * 60 * 1000
    }

    private val dbHelper = TimelineDbHelper(context)
    private val geminiKeys = listOf(
        BuildConfig.GEMINI_API_KEY,
        BuildConfig.GEMINI_API_KEY_2,
        BuildConfig.GEMINI_API_KEY_3,
        BuildConfig.GEMINI_API_KEY_4,
    ).filter { it.isNotBlank() && it != "YOUR_KEY_HERE" }

    private val api: GeminiEmbeddingApi by lazy {
        Retrofit.Builder()
            .baseUrl("https://generativelanguage.googleapis.com/")
            .addConverterFactory(GsonConverterFactory.create())
            .build()
            .create(GeminiEmbeddingApi::class.java)
    }

    private val scope = CoroutineScope(Dispatchers.IO + SupervisorJob())

    fun recordScreen(packageName: String, content: String) {
        if (content.isBlank() || content.length < 20) return

        // Defense in depth: MyAssistantService also checks this before calling.
        val prefs = context.getSharedPreferences("pocket_prefs", Context.MODE_PRIVATE)
        if (!prefs.getBoolean("timeline_enabled", false)) return

        scope.launch {
            try {
                val db = dbHelper.writableDatabase

                // Check if the last recorded content for this package is the same to avoid duplicates
                val cursor = db.query(
                    "timeline",
                    arrayOf("content"),
                    "package_name = ?",
                    arrayOf(packageName),
                    null, null, "timestamp DESC", "1"
                )

                var isDuplicate = false
                if (cursor.moveToFirst()) {
                    val lastContent = decryptContent(cursor.getString(0))
                    if (lastContent == content) isDuplicate = true
                }
                cursor.close()

                if (!isDuplicate) {
                    // gemini-embedding-2 does not support taskType; task intent
                    // is expressed with a text prefix instead.
                    val embedding = embed(
                        "title: none | text: $content"
                    )

                    val values = ContentValues().apply {
                        put("package_name", packageName)
                        // Screen text is encrypted at rest. Embeddings remain
                        // numeric vectors and cannot be reversed into text.
                        put("content", EncryptionManager.encryptMemory(content))
                        put("timestamp", System.currentTimeMillis())
                        embedding?.let { put("vector", floatListToByteArray(it)) }
                    }
                    db.insert("timeline", null, values)

                    // Retention: at most 500 entries, and never older than 7 days.
                    val cutoff = System.currentTimeMillis() - MAX_AGE_MILLIS
                    db.execSQL("DELETE FROM timeline WHERE timestamp < ?", arrayOf(cutoff))
                    db.execSQL(
                        "DELETE FROM timeline WHERE id NOT IN " +
                            "(SELECT id FROM timeline ORDER BY timestamp DESC LIMIT $MAX_ENTRIES)"
                    )
                }
            } catch (e: Exception) {
                // Never log the request/URL: it contains the API key.
                Log.e("TimelineManager", "Error recording screen (${e.javaClass.simpleName})")
            }
        }
    }

    suspend fun searchTimeline(query: String): String = withContext(Dispatchers.IO) {
        val db = dbHelper.readableDatabase

        val queryEmbedding = embed("task: search result | query: $query")

        if (queryEmbedding == null) {
            return@withContext fallbackTextSearch(db, query)
        }

        val results = mutableListOf<Pair<Double, String>>()
        val cursor = db.query(
            "timeline",
            arrayOf("package_name", "content", "timestamp", "vector"),
            "vector IS NOT NULL",
            null, null, null, "timestamp DESC", "100"
        )

        while (cursor.moveToNext()) {
            val pkg = cursor.getString(0)
            val content = decryptContent(cursor.getString(1))
            val time = cursor.getLong(2)
            val vectorBytes = cursor.getBlob(3)

            val vector = byteArrayToFloatList(vectorBytes)
            val similarity = cosineSimilarity(queryEmbedding, vector)

            if (similarity > 0.65) { // Confidence threshold
                val date = java.text.SimpleDateFormat("MMM dd HH:mm", java.util.Locale.getDefault()).format(java.util.Date(time))
                results.add(similarity to "[$date in $pkg]: ${content.take(200)}...")
            }
        }
        cursor.close()

        val bestResults = results.sortedByDescending { it.first }.take(5).map { it.second }

        if (bestResults.isEmpty()) {
            fallbackTextSearch(db, query)
        } else {
            "Found these matching memories via vector search:\n" + bestResults.joinToString("\n")
        }
    }

    private fun fallbackTextSearch(db: SQLiteDatabase, query: String): String {
        val results = mutableListOf<String>()
        // Decrypt recent rows in memory because the on-disk text is encrypted.
        val cursor = db.query(
            "timeline",
            arrayOf("package_name", "content", "timestamp"),
            null, null, null, null, "timestamp DESC", "300"
        )
        while (cursor.moveToNext() && results.size < 5) {
            val pkg = cursor.getString(0)
            val content = decryptContent(cursor.getString(1))
            if (!content.contains(query, ignoreCase = true)) continue
            val time = cursor.getLong(2)
            val date = java.text.SimpleDateFormat("MMM dd HH:mm", java.util.Locale.getDefault()).format(java.util.Date(time))
            results.add("[$date in $pkg]: ${content.take(200)}...")
        }
        cursor.close()
        return if (results.isEmpty()) "No history found for '$query'." else "Found matching memories:\n" + results.joinToString("\n")
    }

    private suspend fun embed(text: String): List<Float>? {
        if (geminiKeys.isEmpty()) return null
        for (key in geminiKeys) {
            try {
                val response = api.embedContent(
                    key,
                    EmbeddingRequest(content = EmbeddingContent(listOf(EmbeddingPart(text))))
                )
                return response.embedding.values
            } catch (e: Exception) {
                // Try the next key. Do not log the exception: the request URL
                // contains the API key as a query parameter.
                Log.w("TimelineManager", "Embedding key failed (${e.javaClass.simpleName})")
            }
        }
        return null
    }

    /** Deletes all recorded screens. Used when the user opts out or signs out. */
    fun clearAll() {
        scope.launch {
            try {
                dbHelper.close()
                context.deleteDatabase(TIMELINE_DB_NAME)
            } catch (e: Exception) {
                Log.e("TimelineManager", "Error clearing timeline (${e.javaClass.simpleName})")
            }
        }
    }

    private fun decryptContent(stored: String): String {
        return try {
            EncryptionManager.decryptMemory(stored)
        } catch (_: Exception) {
            // Legacy rows were stored as plaintext before this version.
            stored
        }
    }

    private fun floatListToByteArray(floats: List<Float>): ByteArray {
        val buffer = ByteBuffer.allocate(floats.size * 4).order(ByteOrder.LITTLE_ENDIAN)
        floats.forEach { buffer.putFloat(it) }
        return buffer.array()
    }

    private fun byteArrayToFloatList(bytes: ByteArray): List<Float> {
        val buffer = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        val floats = mutableListOf<Float>()
        while (buffer.hasRemaining()) {
            floats.add(buffer.getFloat())
        }
        return floats
    }

    private fun cosineSimilarity(v1: List<Float>, v2: List<Float>): Double {
        if (v1.size != v2.size) return 0.0
        var dotProduct = 0.0
        var normA = 0.0
        var normB = 0.0
        for (i in v1.indices) {
            dotProduct += v1[i] * v2[i]
            normA += v1[i] * v1[i]
            normB += v2[i] * v2[i]
        }
        return dotProduct / (Math.sqrt(normA) * Math.sqrt(normB))
    }

    private class TimelineDbHelper(context: Context) : SQLiteOpenHelper(context, TIMELINE_DB_NAME, null, TIMELINE_DB_VERSION) {
        override fun onCreate(db: SQLiteDatabase) {
            createSchema(db)
        }

        override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
            // Version 5 moves to gemini-embedding-2 (incompatible embedding
            // space) and encrypts screen text at rest. Old rows are discarded.
            if (oldVersion < 5) {
                db.execSQL("DROP TABLE IF EXISTS timeline")
                createSchema(db)
            }
        }

        private fun createSchema(db: SQLiteDatabase) {
            db.execSQL("""
                CREATE TABLE timeline (
                    id INTEGER PRIMARY KEY AUTOINCREMENT,
                    package_name TEXT,
                    content TEXT,
                    timestamp INTEGER,
                    vector BLOB
                )
            """.trimIndent())
            db.execSQL("CREATE INDEX idx_timeline_pkg_time ON timeline(package_name, timestamp DESC)")
        }
    }
}
