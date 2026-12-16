package com.dns.sms.classify

import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.exp

/** A learned folder guess for a message the rules could not decide. Null means "not sure": keep the rules. */
fun interface SmartGuess {
    fun guess(sender: String, body: String): Category?
}

/** One spam-model example: [spam] true for spam; [weight] higher for the user's own choices. */
data class SpamExample(val sender: String, val body: String, val spam: Boolean, val weight: Float = 1f)

/** One training example: [weight] is higher for the user's own "Move To" choices than for rule labels. */
data class LabeledSms(val sender: String, val body: String, val category: Category, val weight: Float = 1f)

/**
 * On-device single-layer neural network (softmax regression) over hashed text features. Pure Kotlin,
 * no Android deps, no network: it is trained on the phone from the user's own inbox.
 *
 * Features are hashed so the model has a fixed size ([DIM] x 3 floats, about 400 KB) whatever the
 * inbox, and holds no readable text. Character n-grams cope with Hinglish, Devanagari and typos
 * better than whole words.
 */
class SmartModel private constructor(
    private val weights: FloatArray,
    private val bias: FloatArray,
    /** 3 for the folder model (one per [Category]); 2 for the spam model (not spam, spam). */
    private val classes: Int = CLASSES,
) {

    data class Prediction(val category: Category, val probability: Float)

    fun predict(sender: String, body: String): Prediction {
        check(classes == CLASSES) { "not a folder model" }
        val f = features(sender, body)
        val p = probabilities(f)
        var best = 0
        for (c in 1 until classes) if (p[c] > p[best]) best = c
        return Prediction(Category.entries[best], p[best])
    }

    /** True for a spam model ([trainSpam]), false for a folder model ([train]). */
    val isSpamModel: Boolean get() = classes == 2

    /** Spam model only: probability that the message is spam. */
    fun spamProbability(sender: String, body: String): Float {
        check(classes == 2) { "not a spam model" }
        return probabilities(features(sender, body))[1]
    }

    /** [SmartGuess] that answers only when at least [threshold] sure. */
    fun asGuess(threshold: Float = CONFIDENCE): SmartGuess = SmartGuess { sender, body ->
        predict(sender, body).takeIf { it.probability >= threshold }?.category
    }

    private fun probabilities(f: IntArray): FloatArray {
        val z = FloatArray(classes) { c -> bias[c] }
        for (i in f) for (c in 0 until classes) z[c] += weights[i * classes + c]
        val max = z.max()
        var sum = 0f
        for (c in 0 until classes) {
            z[c] = exp(z[c] - max); sum += z[c]
        }
        for (c in 0 until classes) z[c] /= sum
        return z
    }

    fun toBytes(): ByteArray {
        val buf = ByteBuffer.allocate(16 + (weights.size + bias.size) * 4).order(ByteOrder.LITTLE_ENDIAN)
        buf.putInt(MAGIC).putInt(FORMAT).putInt(DIM).putInt(classes)
        weights.forEach { buf.putFloat(it) }
        bias.forEach { buf.putFloat(it) }
        return buf.array()
    }

    companion object {
        const val DIM = 1 shl 15
        private val CLASSES = Category.entries.size
        private const val MAGIC = 0x534D4C31 // "SML1"

        /** Bump when [features] changes: older saved models are then ignored until retrained. */
        const val FORMAT = 2

        /** Probability the model needs before it overrides the rules' last-line guess. */
        const val CONFIDENCE = 0.8f

        /** Fewer examples than this in total, or fewer than two folders: no model (rules only). */
        const val MIN_EXAMPLES = 40
        private const val MIN_PER_CLASS = 10

        /** A model below this accuracy on held-out messages is not used. */
        const val MIN_ACCURACY = 0.85f

        private const val MAX_TEXT = 400

        fun fromBytes(bytes: ByteArray): SmartModel? = runCatching {
            val buf = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
            if (buf.int != MAGIC || buf.int != FORMAT || buf.int != DIM) return null
            val k = buf.int
            if (k !in 2..CLASSES) return null
            val w = FloatArray(DIM * k) { buf.float }
            val b = FloatArray(k) { buf.float }
            SmartModel(w, b, k)
        }.getOrNull()

        /** Result of [train]: the model (null when there is too little data or it isn't accurate enough). */
        data class Trained(val model: SmartModel?, val examples: Int, val accuracy: Float)

        /**
         * Trains with plain SGD. Every 10th example is held out to measure accuracy; the model is
         * returned only if it reaches [MIN_ACCURACY] there. Deterministic for the same input.
         */
        fun train(data: List<LabeledSms>, epochs: Int = 4, learningRate: Float = 0.2f, l2: Float = 1e-6f): Trained =
            trainClasses(
                data.map { Triple(it.sender, it.body, it.category.ordinal) },
                data.map { it.weight },
                CLASSES,
                epochs,
                learningRate,
                l2
            )

        /**
         * Spam model: learns spam / not spam from the user's Report spam and Not spam choices, blocked
         * senders and Gemini Nano's answers. Same rules: no model until there are enough examples of both.
         */
        fun trainSpam(
            data: List<SpamExample>,
            epochs: Int = 4,
            learningRate: Float = 0.2f,
            l2: Float = 1e-6f
        ): Trained =
            trainClasses(
                data.map { Triple(it.sender, it.body, if (it.spam) 1 else 0) },
                data.map { it.weight },
                2,
                epochs,
                learningRate,
                l2
            )

        private fun trainClasses(
            data: List<Triple<String, String, Int>>, weights: List<Float>, classes: Int,
            epochs: Int, learningRate: Float, l2: Float,
        ): Trained {
            val perClass = IntArray(classes)
            data.forEach { perClass[it.third]++ }
            if (data.size < MIN_EXAMPLES || perClass.count { it >= MIN_PER_CLASS } < 2) return Trained(
                null,
                data.size,
                0f
            )

            val feats = data.map { features(it.first, it.second) }
            val trainIdx = data.indices.filter { it % 10 != 9 }
            val testIdx = data.indices.filter { it % 10 == 9 }
            // Rare classes count more, so a mostly-bank inbox doesn't learn "everything is a transaction".
            val classWeight =
                FloatArray(classes) { c -> if (perClass[c] == 0) 0f else data.size.toFloat() / (classes * perClass[c]) }
                    .map { it.coerceIn(0.2f, 5f) }

            val model = SmartModel(FloatArray(DIM * classes), FloatArray(classes), classes)
            val rng = java.util.Random(42)
            val order = trainIdx.toMutableList()
            repeat(epochs) { epoch ->
                order.shuffle(rng)
                val lr = learningRate / (1 + epoch)
                for (i in order) model.step(feats[i], data[i].third, lr * weights[i] * classWeight[data[i].third], l2)
            }
            val correct = testIdx.count { i -> model.argmax(feats[i]) == data[i].third }
            val accuracy = if (testIdx.isEmpty()) 0f else correct.toFloat() / testIdx.size
            return Trained(model.takeIf { accuracy >= MIN_ACCURACY }, data.size, accuracy)
        }

        /** Hashed features: sender shape and brand, word unigrams/bigrams, and character 3- and 4-grams. */
        internal fun features(sender: String, body: String): IntArray {
            val out = HashSet<Int>()
            val s = sender.trim()
            val digits = s.count { it.isDigit() }
            val shape = when {
                s.isEmpty() -> "empty"
                digits == s.count { it.isLetterOrDigit() } -> if (digits >= 10) "phone" else "short"
                else -> "alpha"
            }
            out += hash("s:$shape")
            if (shape == "alpha") out += hash("b:" + SenderKey.of(s))

            val text = normalize(body.take(MAX_TEXT))
            val words = text.split(' ').filter { it.isNotEmpty() }
            var prev = "^"
            for (w in words) {
                out += hash("w:$w")
                out += hash("2:$prev $w")
                prev = w
                val padded = " $w "
                for (n in 3..4) for (i in 0..padded.length - n) out += hash("c:" + padded.substring(i, i + n))
            }
            if (words.isEmpty()) out += hash("w:<empty>")
            if (text.contains("http") || text.contains("www")) out += hash("x:link")
            return out.toIntArray()
        }

        // Placeholders (as in Vatsal et al., "On-Device Information Extraction from SMS using Hybrid
        // Hierarchical Classification", ICSC 2020): the kind of value matters, not the value itself.
        // Simple alternations on capped input: no catastrophic backtracking.
        private val placeholders = listOf(
            Regex("""(?i)\b(?:https?://|www\.)\S+|\b[a-z0-9-]+\.(?:com|in|co|ly|me|io|net|org)(?:/\S*)?""") to " zurl ",
            Regex("""(?i)(?:rs\.?|inr|₹)\s*[0-9][0-9,]*(?:\.[0-9]+)?|[0-9][0-9,]*(?:\.[0-9]+)?\s*(?:rs\b|inr\b|/-)""") to " zamt ",
            Regex("""\b[0-9]{1,2}[-/.][0-9]{1,2}[-/.][0-9]{2,4}\b|(?i)\b[0-9]{1,2}[- ]?(?:jan|feb|mar|apr|may|jun|jul|aug|sep|oct|nov|dec)[a-z]*[- ,]*(?:[0-9]{2,4})?\b""") to " zdate ",
            Regex("""(?i)\b[0-9]{1,2}:[0-9]{2}(?:\s*[ap]m)?\b""") to " ztime ",
            Regex("""\+?\b[0-9][0-9 -]{8,13}[0-9]\b""") to " zphone ",
        )

        /** Placeholders, then lowercase, other digits collapsed to 0, punctuation to spaces. */
        internal fun normalize(raw: String): String {
            var t = raw
            for ((re, tag) in placeholders) t = re.replace(t, tag)
            val sb = StringBuilder(t.length)
            for (ch in t) {
                sb.append(
                    when {
                        ch.isDigit() -> '0'
                        ch.isLetter() -> ch.lowercaseChar()
                        ch == '%' || ch == '₹' || ch == '/' -> ch
                        else -> ' '
                    },
                )
            }
            return sb.toString().replace(Regex("0+"), "0").replace(Regex(" +"), " ").trim()
        }

        /** FNV-1a, stable across runs and devices (String.hashCode is too, but spreads short strings poorly). */
        private fun hash(s: String): Int {
            var h = -0x7ee3623b // 2166136261
            for (ch in s) {
                h = h xor ch.code; h *= 16777619
            }
            return (h ushr 1) % DIM
        }
    }

    private fun argmax(f: IntArray): Int {
        val p = probabilities(f)
        var best = 0
        for (c in 1 until classes) if (p[c] > p[best]) best = c
        return best
    }

    private fun step(f: IntArray, label: Int, lr: Float, l2: Float) {
        val p = probabilities(f)
        for (c in 0 until classes) {
            val g = p[c] - (if (c == label) 1f else 0f)
            bias[c] -= lr * g
            for (i in f) {
                val k = i * classes + c
                weights[k] -= lr * (g + l2 * weights[k])
            }
        }
    }
}
