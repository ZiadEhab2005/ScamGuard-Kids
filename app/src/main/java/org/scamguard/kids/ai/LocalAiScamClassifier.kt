package org.scamguard.kids.ai

import android.content.Context
import java.io.Closeable

/** On-device, experimental zero-shot labels for the manually entered sample message. */
class LocalAiScamClassifier(context: Context) : Closeable {
  private val classifier = GliclassClassifier(context.applicationContext)

  data class Match(val label: String, val relativeScore: Float, val tokenCount: Int)

  fun initialize() {
    classifier.initialize(GliclassClassifier.Backend.CPU)
  }

  fun classify(message: String): Match {
    val result = classifier.classify(
      message,
      LABELS,
      PROMPT,
      GliclassDecoder.Mode.SINGLE_LABEL,
      0.5,
      GliclassClassifier.Backend.CPU,
      null,
    )
    val best = result.decision.predictions.first()
    return Match(best.label, best.score, result.encodedTokens)
  }

  override fun close() = classifier.close()

  private companion object {
    val LABELS = listOf(
      "a scam asking for money, passwords, or virtual items",
      "pressure to keep a conversation secret from trusted adults",
      "a request for personal photos",
      "pressure to move to a private chat or meet in person",
      "an everyday conversation",
    )
    const val PROMPT = "Classify the message: "
  }
}
