package app.lawnchair.flowerpot.rules

sealed class Rules {
    data object None : Rules()
    data class Version(val version: Int) : Rules()
    data class Package(val filter: String) : Rules()
    data class IntentAction(val action: String) : Rules()
    data class IntentCategory(val category: String) : Rules()
    data class CodeRule(val rule: String, val args: Array<String>) : Rules()

    companion object {
        val NONE = None
    }
}
