import com.instinct.middleman.crypto.Box

/**
 * Cross-language check: proves the Kotlin side and the Python CLI derive the
 * same key, the same room id, and can read each other's frames.
 *
 *   java -jar cross.jar room  <secret>
 *   java -jar cross.jar seal  <secret> <plaintext>
 *   java -jar cross.jar open  <secret> <frame>
 */
fun main(args: Array<String>) {
    val mode = args[0]
    val secret = args[1]
    val key = Box.deriveKey(secret)
    val room = Box.roomId(secret)
    when (mode) {
        "room" -> println(room)
        "seal" -> println(Box.seal(key, args[2], room))
        "open" -> println(Box.open(key, args[2], room))
        else -> throw IllegalArgumentException("mode must be room, seal or open")
    }
}
