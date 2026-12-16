package com.dns.sms.classify

import android.content.ContentResolver
import android.content.Context
import android.provider.Telephony
import com.dns.sms.data.MessageMetaDao
import com.dns.sms.data.SenderOverrideDao
import com.dns.sms.sms.ContactNames
import com.google.mlkit.genai.common.FeatureStatus
import com.google.mlkit.genai.embedding.*
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Google's on-device Embeddings API (EmbeddingGemma, through Android AICore) as a second teacher for
 * the sorting model, next to Gemini Nano's prompt answers.
 *
 * Once a week it turns up to [PER_FOLDER] clearly-sorted SMS per folder (the user's own moves and
 * fixed senders first, then rule-sorted ones) into meaning vectors and keeps their average per folder
 * (3 x 768 floats, ~9 KB, no text). On each visit, up to [PER_VISIT] unclear SMS get a vector too and
 * are labelled with the nearest folder when it is clearly nearest ([EmbedLabels.nearest]). The labels
 * feed the nightly training like Nano's. Runs only on phones where AICore offers the model (today:
 * the AICore developer preview), only while the app is open, and never in battery saver.
 */
@Singleton
class EmbedTeacher @Inject constructor(
    @param:ApplicationContext private val ctx: Context,
    private val resolver: ContentResolver,
    private val overrides: SenderOverrideDao,
    private val metas: MessageMetaDao,
    private val contacts: ContactNames,
    private val ai: AiAvailability,
) {
    private val centroidsFile get() = File(ctx.noBackupFilesDir, CENTROIDS_FILE)
    private val labelsFile get() = File(ctx.noBackupFilesDir, LABELS_FILE)

    /** Embedding labels (message id -> folder); Gemini Nano's own answers take priority over these. */
    fun labels(): Map<Long, Category> = runCatching {
        if (!labelsFile.exists()) return emptyMap()
        labelsFile.readLines().mapNotNull { line ->
            val (id, c) = line.split(',').takeIf { it.size == 2 } ?: return@mapNotNull null
            val cat = Category.entries.firstOrNull { it.name == c } ?: return@mapNotNull null
            id.toLongOrNull()?.let { it to cat }
        }.toMap()
    }.getOrDefault(emptyMap())

    /** One visit. [skip]: messages already labelled (by Nano). Returns quietly on any problem. */
    suspend fun teach(skip: Set<Long>) {
        if (!ai.usable()) return
        val stamp = File(ctx.noBackupFilesDir, STAMP_FILE)
        if (System.currentTimeMillis() - stamp.lastModified() < MIN_GAP_MS) return
        runCatching { stamp.writeText("") }
        val model = runCatching { EmbeddingGeneration.getEmbeddingModels().firstOrNull() }.getOrNull() ?: return
        try {
            when (model.checkStatus()) {
                FeatureStatus.AVAILABLE -> Unit
                // One-time model download by Android (AICore); used from the next visit on.
                FeatureStatus.DOWNLOADABLE -> {
                    model.download().collect { }; return
                }

                else -> return // Unavailable here: the local sorting model keeps doing the work.
            }
            val inbox = recentInbox()
            val senderOverrides = overrides.all().associate { it.address to it.category }
            val centroids =
                loadCentroids()?.takeIf { System.currentTimeMillis() - centroidsFile.lastModified() < REFRESH_MS }
                    ?: buildCentroids(model, inbox, senderOverrides)?.also { saveCentroids(it) }
                    ?: return
            val known = labels().keys + skip
            val unclear = inbox.asSequence()
                .filter {
                    it.id !in known && it.body.isNotBlank() && SenderKey.of(it.address) !in senderOverrides && !OtpDetector.isOtp(
                        it.body
                    )
                }
                .filter { RuleClassifier.decide(it.address, it.body, contacts.isSavedContact(it.address)).byDefault }
                .take(PER_VISIT).toList()
            for (m in unclear) {
                val v = embed(model, m.body) ?: return
                EmbedLabels.nearest(v, centroids)?.let { labelsFile.appendText("${m.id},${it.name}\n") }
            }
        } catch (e: Exception) {
            if (e is kotlinx.coroutines.CancellationException) throw e
            // Busy, over quota, or the app left the foreground: try on a later visit.
        } finally {
            runCatching { model.close() }
        }
    }

    private suspend fun buildCentroids(
        model: EmbeddingModel,
        inbox: List<SmartLabels.Inbox>,
        senderOverrides: Map<String, Category>
    ): Map<Category, FloatArray>? {
        val moves =
            metas.moved().filter { it.kind == "sms" }.mapNotNull { m -> m.category?.let { m.messageId to it } }.toMap()
        val examples = SmartLabels.build(inbox, senderOverrides, moves, emptyMap(), contacts::isSavedContact)
        // The user's own choices first (heavier weight), then rule-sorted messages, newest first.
        val picked = EmbedLabels.pick(examples, PER_FOLDER)
        val vectors = HashMap<Category, MutableList<FloatArray>>()
        for (e in picked) {
            val v = embed(model, e.body) ?: return null
            vectors.getOrPut(e.category) { mutableListOf() } += v
        }
        return EmbedLabels.centroids(vectors).takeIf { it.size >= 2 }
    }

    private suspend fun embed(model: EmbeddingModel, text: String): FloatArray? =
        model.generateEmbedding(EmbeddingRequest(Content(listOf(TextPart(EmbedLabels.clean(text)))))).embedding.vector.takeIf { it.isNotEmpty() }

    private fun recentInbox(): List<SmartLabels.Inbox> = runCatching {
        val out = ArrayList<SmartLabels.Inbox>()
        resolver.query(
            Telephony.Sms.Inbox.CONTENT_URI,
            arrayOf("_id", "address", "body", "date"),
            null,
            null,
            "_id DESC LIMIT $SCAN"
        )
            ?.use { c ->
                while (c.moveToNext()) out += SmartLabels.Inbox(
                    c.getLong(0),
                    c.getString(1).orEmpty(),
                    c.getString(2).orEmpty(),
                    c.getLong(3)
                )
            }
        out
    }.getOrDefault(emptyList())

    private fun saveCentroids(c: Map<Category, FloatArray>) = runCatching {
        val tmp = File(ctx.noBackupFilesDir, "$CENTROIDS_FILE.tmp")
        DataOutputStream(tmp.outputStream().buffered()).use { out ->
            out.writeInt(c.size)
            c.forEach { (cat, v) -> out.writeUTF(cat.name); out.writeInt(v.size); v.forEach(out::writeFloat) }
        }
        tmp.renameTo(centroidsFile)
    }

    private fun loadCentroids(): Map<Category, FloatArray>? = runCatching {
        if (!centroidsFile.exists()) return null
        DataInputStream(centroidsFile.inputStream().buffered()).use { inp ->
            val n = inp.readInt()
            require(n in 1..Category.entries.size)
            (0 until n).associate {
                val cat = Category.valueOf(inp.readUTF())
                val size = inp.readInt().also { s -> require(s in 1..4096) }
                cat to FloatArray(size) { inp.readFloat() }
            }
        }
    }.getOrNull()

    private companion object {
        const val CENTROIDS_FILE = "embed_centroids.bin"
        const val LABELS_FILE = "embed_labels.txt"
        const val PER_FOLDER = 20
        const val PER_VISIT = 12
        const val SCAN = 2000
        const val STAMP_FILE = "embed.stamp"
        const val MIN_GAP_MS = 60L * 60 * 1000
        const val REFRESH_MS = 7L * 24 * 60 * 60 * 1000
    }
}

/** Pure parts of [EmbedTeacher] (unit tested). */
object EmbedLabels {
    /** Nearest folder must beat the runner-up by this much cosine similarity. */
    const val MARGIN = 0.05f

    /** And be at least this similar. */
    const val MIN_SIMILARITY = 0.3f
    private const val MAX_TEXT = 600

    /** Message text as sent to the model: links, amounts, numbers and dates as placeholders, like the sorting model. */
    fun clean(body: String): String = SmartModel.normalize(body).take(MAX_TEXT)

    /** Up to [perFolder] examples per folder: the user's choices (higher weight) first, then the rest in order. */
    fun pick(examples: List<LabeledSms>, perFolder: Int): List<LabeledSms> =
        examples.withIndex()
            .sortedWith(compareByDescending<IndexedValue<LabeledSms>> { it.value.weight }.thenBy { it.index })
            .map { it.value }.groupBy { it.category }.values.flatMap { it.take(perFolder) }

    fun centroids(vectors: Map<Category, List<FloatArray>>): Map<Category, FloatArray> =
        vectors.filterValues { it.isNotEmpty() }.mapValues { (_, vs) ->
            val dim = vs.minOf { it.size }
            normalize(FloatArray(dim) { i -> vs.sumOf { it[i].toDouble() }.toFloat() / vs.size })
        }

    /** The clearly nearest folder, or null when it is too close to call. */
    fun nearest(v: FloatArray, centroids: Map<Category, FloatArray>): Category? {
        if (centroids.size < 2) return null
        val u = normalize(v)
        val scored = centroids.map { (c, w) -> c to cosine(u, w) }.sortedByDescending { it.second }
        val (best, s1) = scored[0]
        val s2 = scored[1].second
        return best.takeIf { s1 >= MIN_SIMILARITY && s1 - s2 >= MARGIN }
    }

    internal fun cosine(a: FloatArray, b: FloatArray): Float {
        val n = minOf(a.size, b.size)
        var dot = 0.0
        var na = 0.0
        var nb = 0.0
        for (i in 0 until n) {
            dot += a[i] * b[i]; na += a[i] * a[i]; nb += b[i] * b[i]
        }
        return if (na == 0.0 || nb == 0.0) 0f else (dot / (kotlin.math.sqrt(na) * kotlin.math.sqrt(nb))).toFloat()
    }

    private fun normalize(v: FloatArray): FloatArray {
        val n = kotlin.math.sqrt(v.sumOf { (it * it).toDouble() }).toFloat()
        return if (n == 0f) v else FloatArray(v.size) { v[it] / n }
    }
}
