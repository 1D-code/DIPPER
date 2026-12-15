package com.example.dipperproxy

/** Expands a wordlist with file extensions, the same idea as ffuf's/dirsearch's `-e`
 *  flag: for "admin" with extensions ".php,.txt", you get "admin", "admin.php",
 *  "admin.txt" -- so File Buster can hunt for specific file types (.php, .env, .bak,
 *  .txt, ...) without hand-building a separate wordlist or URL per extension. Pure
 *  Kotlin, no Android dependency, so this is directly unit-testable. */
object WordlistExtensions {

    /** Parses a comma/whitespace-separated extension list into a clean, deduped,
     *  dot-prefixed form: "php, .txt  env" -> [".php", ".txt", ".env"]. */
    fun parseExtensions(raw: String): List<String> =
        raw.split(",", " ", "\n", "\t")
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .map { if (it.startsWith(".")) it else ".$it" }
            .distinct()

    /** For each non-empty, non-comment wordlist line, emits the bare word plus the word
     *  with each extension appended, in order, with duplicates removed. An empty
     *  extension list returns the (cleaned) wordlist unchanged. */
    fun expand(wordlist: String, extensions: List<String>): String {
        val words = wordlist.lineSequence().map { it.trim() }
            .filter { it.isNotEmpty() && !it.startsWith("#") }
            .toList()
        if (extensions.isEmpty()) return words.joinToString("\n")

        val seen = LinkedHashSet<String>()
        for (w in words) {
            seen.add(w)
            for (ext in extensions) seen.add(w + ext)
        }
        return seen.joinToString("\n")
    }

    /** How many words `expand` would produce, without building the string -- for
     *  showing a live count/warning before actually running the attack. */
    fun expandedCount(wordlist: String, extensions: List<String>): Int {
        val words = wordlist.lineSequence().count { it.isNotBlank() && !it.trimStart().startsWith("#") }
        return if (extensions.isEmpty()) words else words * (extensions.size + 1)
    }
}
