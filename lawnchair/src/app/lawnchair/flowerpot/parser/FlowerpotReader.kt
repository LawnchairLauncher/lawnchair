package app.lawnchair.flowerpot.parser

import app.lawnchair.flowerpot.Flowerpot
import app.lawnchair.flowerpot.FlowerpotFormatException
import app.lawnchair.flowerpot.rules.Rules
import app.lawnchair.util.listWhileNotNull
import java.io.BufferedReader
import java.io.InputStream
import java.io.InputStreamReader

class FlowerpotReader(inputStream: InputStream) : BufferedReader(InputStreamReader(inputStream)) {
    private var version: Int? = null

    /**
     * Read the next rule from the stream
     * @return the parsed rule or null if the end of the file has been reached
     */
    fun readRule(): Rules? {
        val line = readLine() ?: return null
        val filter = LineParser.parse(line, version)
        if (filter is Rules.Version) {
            if (version != null) {
                throw FlowerpotFormatException("Version declaration can only appear once")
            }
            if (!Flowerpot.SUPPORTED_VERSIONS.contains(filter.version)) {
                throw FlowerpotFormatException("Unsupported version ${filter.version} (supported are ${Flowerpot.SUPPORTED_VERSIONS.joinToString()})")
            }
            version = filter.version
        }
        return filter
    }

    /**
     * Read all rules contained in the file with None and Version rules already filtered out
     */
    fun readRules(): List<Rules> = listWhileNotNull { readRule() }.filterNot { it is Rules.None || it is Rules.Version }
}
