package shapes.app

import kotlin.test.Test
import kotlin.test.assertEquals
import shapes.topic.TopicKey

class KeysTest {
    @Test
    fun keysWithTheSameIdAreEqual() {
        assertEquals(TopicKey("a"), TopicKey("a")) //#test-topic-key
    }
}
