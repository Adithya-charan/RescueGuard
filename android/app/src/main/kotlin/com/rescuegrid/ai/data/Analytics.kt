package com.rescuegrid.ai.data

import com.rescuegrid.mesh.SosPayload
import java.time.Instant

/** Figures computed only from the requests this phone holds. */
object Analytics {
    data class Summary(
        val byCategory: List<Pair<String, Int>>,
        /** "" means nobody has taken the request on. */
        val byState: List<Pair<String, Int>>,
        val rescued: Int,
        /** Half of the accepted requests were taken on faster than this. Null when none were. */
        val medianResponseSec: Long?,
        val reports: Int,
    )

    fun summarise(cases: List<SosCase>, reports: List<FieldReport>): Summary {
        val categories = cases.mapNotNull { it.message.body(SosPayload.serializer())?.category }
        val waits = cases.mapNotNull { case -> case.acceptedAt?.let { (it - case.message.row.createdAt).coerceAtLeast(0) } }
            .sorted()
        val median = if (waits.isEmpty()) null
        else if (waits.size % 2 == 1) waits[waits.size / 2]
        else (waits[waits.size / 2 - 1] + waits[waits.size / 2]) / 2
        return Summary(
            categories.groupingBy { it }.eachCount().toList().sortedByDescending { it.second },
            cases.groupingBy { it.status?.status.orEmpty() }.eachCount().toList().sortedByDescending { it.second },
            cases.sumOf { it.status?.rescued ?: 0 },
            median,
            reports.size,
        )
    }

    /**
     * One line per request. Names, phone numbers, notes and positions are left out on purpose: an
     * exported file travels further than the people in it agreed to.
     */
    fun csv(cases: List<SosCase>): String = buildString {
        appendLine("id,raised_utc,category,people,status,team,accepted_utc,rescued")
        cases.sortedBy { it.message.row.createdAt }.forEach { case ->
            val sos = case.message.body(SosPayload.serializer())
            appendLine(
                listOf(
                    case.message.id.take(12),
                    Instant.ofEpochSecond(case.message.row.createdAt).toString(),
                    cell(sos?.category ?: "ENCRYPTED"),
                    sos?.people?.toString().orEmpty(),
                    cell(case.status?.status ?: "NEW"),
                    cell(case.team.orEmpty()),
                    case.acceptedAt?.let { Instant.ofEpochSecond(it).toString() }.orEmpty(),
                    case.status?.rescued?.toString().orEmpty(),
                ).joinToString(","),
            )
        }
    }

    /** Quotes a value and stops a spreadsheet from running it as a formula. */
    fun cell(value: String): String {
        val safe = if (value.firstOrNull() in listOf('=', '+', '-', '@', '\t', '\r')) "'$value" else value
        return if (safe.any { it == ',' || it == '"' || it == '\n' }) "\"${safe.replace("\"", "\"\"")}\"" else safe
    }
}
