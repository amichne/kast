package org.jetbrains.kotlinx.ktfmt.kdoc

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class ParagraphIndentCheck {
  @Test
  fun storesTheRequestedInitialIndent() {
    val options = KDocFormattingOptions()
    val comment = "/** text */"
    val task = FormattingTask(options, comment, "")
    val builder = ParagraphListBuilder(comment, options, task)
    val create = builder.javaClass.getDeclaredMethod("newParagraph", Int::class.javaPrimitiveType)
    create.isAccessible = true
    for (indent in listOf(13, 0, 5)) {
      val paragraph = create.invoke(builder, indent) as Paragraph
      assertEquals(indent, paragraph.originalIndent)
    }
  }
}
