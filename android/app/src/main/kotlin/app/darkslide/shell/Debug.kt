package app.darkslide.shell

/**
 * Commands of the modules for the debug entry (--es ui "name arg arg; …"). Call it in your init(); the release build
 * never runs them. The shell's own names win: film paper set drag reset select pick undo redo setting sheet hide show
 * note fail engine mode state.
 */
object Debug {
    private val commands = LinkedHashMap<String, (List<String>) -> Unit>()

    /** [run] gets the words after the name. */
    fun on(name: String, run: (List<String>) -> Unit) { commands[name] = run }

    /** False when nobody knows [name]. */
    internal fun run(name: String, args: List<String>): Boolean {
        val run = commands[name] ?: return false
        try { run(args) } catch (e: Exception) { Shell.fail("debug command $name failed", e) }
        return true
    }
}
